import type { SpotifyAuthState, SpotifyPage, SpotifyPlaylist, SpotifyTrack } from '@ame/shared/bridge';
import { getSpDc, hasProxy, proxyHttpUrl, setSpDc } from '@/extension/transport';

const WEB_PLAYER = 'https://open.spotify.com';
const PATHFINDER = 'https://api-partner.spotify.com/pathfinder/v2/query';
const CLIENT_TOKEN = 'https://clienttoken.spotify.com/v1/clienttoken';
const LIKED_ID = 'liked';
const LIKED_COVER = 'https://misc.scdn.co/liked-songs/liked-songs-640.png';

type Operation = 'libraryV3' | 'fetchPlaylist' | 'fetchLibraryTracks' | 'canvas' | 'searchTracks' | 'profileAttributes';

const KNOWN_HASHES: Record<Operation, string> = {
  libraryV3: '390c78e5b951029bad359785e69b07b536a509c581cbcd0aded5e5067f187455',
  fetchPlaylist: '21ea11a6ac75a5f3e01fd365d29c18e0a4a8b7dc09f89bbb5d73910190c6acaf',
  fetchLibraryTracks: '087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240',
  canvas: '575138ab27cd5c1b3e54da54d0a7cc8d85485402de26340c2145f0f6bb5e7a9f',
  searchTracks: 'b02683192a98dde7966b5e6655a79eeb62713eab703eda9902c932818dd52751',
  profileAttributes: '08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0',
};

const KNOWN_SECRET = { version: 12, codes: [107, 81, 49, 57, 67, 93, 87, 81, 69, 67, 40, 93, 48, 50, 46, 91, 94, 113, 41, 47] };

async function totp(codes: number[], nowMs: number): Promise<string> {
  const xored = codes.map((c, i) => c ^ ((i % 33) + 9));
  const secret = new TextEncoder().encode(xored.map((c) => String(c)).join(''));
  const counter = Math.floor(nowMs / 30_000);
  const buf = new ArrayBuffer(8);
  new DataView(buf).setUint32(4, counter, false);
  const key = await crypto.subtle.importKey('raw', secret, { name: 'HMAC', hash: 'SHA-1' }, false, ['sign']);
  const sig = new Uint8Array(await crypto.subtle.sign('HMAC', key, buf));
  const offset = sig[sig.length - 1]! & 0x0f;
  const bin = ((sig[offset]! & 0x7f) << 24) | ((sig[offset + 1]! & 0xff) << 16) | ((sig[offset + 2]! & 0xff) << 8) | (sig[offset + 3]! & 0xff);
  return String(bin % 1_000_000).padStart(6, '0');
}

async function proxyFetch(url: string, init: { method?: string; headers?: Record<string, string>; body?: string; spDc?: string } = {}) {
  const headers: Record<string, string> = {};
  if (init.spDc) headers['X-Ame-Sp-Dc'] = init.spDc;
  if (init.headers && Object.keys(init.headers).length > 0) {
    headers['X-Ame-Target-Headers'] = JSON.stringify(init.headers);
  }
  if (init.body) headers['Content-Type'] = 'application/json';
  return fetch(proxyHttpUrl(url), {
    method: init.method ?? 'GET',
    headers,
    ...(init.body !== undefined && { body: init.body }),
  });
}

let cachedAccess: { token: string; expiresAt: number; clientId: string | null; spDc: string } | null = null;
let cachedClientToken: { token: string; expiresAt: number } | null = null;

export function invalidateWebSpotify(): void {
  cachedAccess = null;
  cachedClientToken = null;
}

async function mintAccess(): Promise<{ token: string; clientId: string | null }> {
  const spDc = getSpDc();
  if (!spDc) throw new Error('Spotify session cookie (sp_dc) is not set');
  if (!hasProxy()) throw new Error('Backend proxy URL is not configured');
  if (cachedAccess && cachedAccess.spDc === spDc && Date.now() < cachedAccess.expiresAt - 60_000) {
    return { token: cachedAccess.token, clientId: cachedAccess.clientId };
  }
  const code = await totp(KNOWN_SECRET.codes, Date.now());
  const query = new URLSearchParams({
    reason: 'init',
    productType: 'web-player',
    totp: code,
    totpServer: code,
    totpVer: String(KNOWN_SECRET.version),
  });
  const res = await proxyFetch(`${WEB_PLAYER}/api/token?${query}`, { spDc });
  if (res.status === 401) throw new Error('Your Spotify sp_dc cookie has expired');
  const body = (await res.json().catch(() => ({}))) as {
    accessToken?: string;
    accessTokenExpirationTimestampMs?: number;
    clientId?: string;
    isAnonymous?: boolean;
  };
  if (body.isAnonymous || !body.accessToken) throw new Error('Invalid Spotify sp_dc cookie');
  cachedAccess = {
    token: body.accessToken,
    expiresAt: body.accessTokenExpirationTimestampMs ?? Date.now() + 3_600_000,
    clientId: body.clientId ?? null,
    spDc,
  };
  return { token: cachedAccess.token, clientId: cachedAccess.clientId };
}

async function getClientToken(clientId: string | null): Promise<string | null> {
  if (!clientId) return null;
  if (cachedClientToken && Date.now() < cachedClientToken.expiresAt - 60_000) return cachedClientToken.token;
  const res = await proxyFetch(CLIENT_TOKEN, {
    method: 'POST',
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
    body: JSON.stringify({
      client_data: { client_version: '1.2.46.25.g7f189073', client_id: clientId, js_sdk_data: { device_brand: 'unknown', device_model: 'unknown', os: 'linux', os_version: 'unknown', device_id: 'ame-web', device_type: 'computer' } },
    }),
  });
  if (!res.ok) return null;
  const data = (await res.json().catch(() => ({}))) as { granted_token?: { token?: string; expires_after_seconds?: number } };
  const token = data.granted_token?.token;
  if (!token) return null;
  cachedClientToken = { token, expiresAt: Date.now() + (data.granted_token?.expires_after_seconds ?? 1200) * 1000 };
  return token;
}

async function gql(operationName: Operation, variables: Record<string, unknown>): Promise<any> {
  const { token, clientId } = await mintAccess();
  const cToken = await getClientToken(clientId);
  const res = await proxyFetch(PATHFINDER, {
    method: 'POST',
    headers: {
      Authorization: `Bearer ${token}`,
      'Content-Type': 'application/json',
      Accept: 'application/json',
      'app-platform': 'WebPlayer',
      ...(cToken && { 'client-token': cToken }),
    },
    body: JSON.stringify({
      variables,
      operationName,
      extensions: { persistedQuery: { version: 1, sha256Hash: KNOWN_HASHES[operationName] } },
    }),
  });
  if (!res.ok) throw new Error(`Spotify Pathfinder HTTP ${res.status}`);
  return res.json();
}

export async function webSpotifyAuthState(): Promise<SpotifyAuthState> {
  const spDc = getSpDc();
  if (!spDc) return { browserSignedIn: false, connected: true, signedIn: false, user: null, problem: null };
  try {
    const res = await gql('profileAttributes', {});
    const profile = res?.data?.me?.profile;
    return {
      browserSignedIn: true,
      connected: true,
      signedIn: true,
      user: {
        name: profile?.name || profile?.username || 'Spotify User',
        avatarUrl: profile?.avatar?.sources?.[0]?.url ?? null,
      },
      problem: null,
    };
  } catch (error) {
    return {
      browserSignedIn: true,
      connected: true,
      signedIn: false,
      user: null,
      problem: error instanceof Error ? error.message : String(error),
    };
  }
}

export async function webSetSpDc(spDc: string | null): Promise<SpotifyAuthState> {
  setSpDc(spDc);
  invalidateWebSpotify();
  return webSpotifyAuthState();
}

export async function webSpotifyPlaylists(offset = 0): Promise<SpotifyPage<SpotifyPlaylist>> {
  const res = await gql('libraryV3', {
    filters: ['Playlists'],
    order: null,
    textFilter: '',
    features: ['LIKED_SONGS'],
    limit: 50,
    offset,
    flatten: false,
    expandedFolders: [],
    folderUri: null,
    includeFoldersWhenFlattening: true,
  });
  const lib = res?.data?.me?.libraryV3;
  const rawItems = (lib?.items ?? []) as any[];
  const items: SpotifyPlaylist[] = [];
  if (offset === 0) {
    items.push({ id: LIKED_ID, name: 'Liked Songs', owner: 'You', imageUrl: LIKED_COVER });
  }
  for (const entry of rawItems) {
    const data = entry?.item?.data;
    if (!data || data.__typename !== 'Playlist') continue;
    const id = String(data.uri ?? '').split(':').pop();
    if (!id) continue;
    items.push({
      id,
      name: data.name ?? 'Playlist',
      owner: data.ownerV2?.data?.name ?? null,
      imageUrl: data.images?.items?.[0]?.sources?.[0]?.url ?? null,
    });
  }
  return { items, total: lib?.totalCount ?? items.length, raw: rawItems.length };
}

export async function webSpotifyPlaylistInfo(
  playlistId: string,
): Promise<{ name: string; owner: string | null; imageUrl: string | null; total: number }> {
  if (playlistId === LIKED_ID) return { name: 'Liked Songs', owner: 'You', imageUrl: LIKED_COVER, total: 0 };
  const res = await gql('fetchPlaylist', { uri: `spotify:playlist:${playlistId}`, offset: 0, limit: 1, enableWatchFeedEntrypoint: false });
  const p = res?.data?.playlistV2;
  return {
    name: p?.name ?? 'Playlist',
    owner: p?.ownerV2?.data?.name ?? null,
    imageUrl: p?.images?.items?.[0]?.sources?.[0]?.url ?? null,
    total: Number(p?.content?.totalCount ?? 0),
  };
}

function mapTrackNode(track: any): SpotifyTrack | null {
  if (!track || track.__typename === 'RestrictedContent') return null;
  const id = String(track.uri ?? '').split(':').pop();
  if (!id) return null;
  const artists = (track.artists?.items ?? []).map((a: any) => a?.profile?.name).filter(Boolean).join(', ');
  const sources = track.albumOfTrack?.coverArt?.sources ?? [];
  return {
    id,
    title: track.name ?? '',
    artist: artists,
    album: track.albumOfTrack?.name ?? null,
    durationMs: Number(track.duration?.totalMilliseconds ?? track.trackDuration?.totalMilliseconds ?? 0),
    imageUrl: sources[sources.length - 1]?.url ?? sources[0]?.url ?? null,
  };
}

export async function webSpotifyTracks(playlistId: string, offset = 0): Promise<SpotifyPage<SpotifyTrack>> {
  if (playlistId === LIKED_ID) {
    const res = await gql('fetchLibraryTracks', { offset, limit: 50 });
    const lib = res?.data?.me?.library?.tracks;
    const rawItems = (lib?.items ?? []) as any[];
    const items = rawItems.map((e) => mapTrackNode(e?.track?.data)).filter((x): x is SpotifyTrack => x !== null);
    return { items, total: lib?.totalCount ?? items.length, raw: rawItems.length };
  }
  const res = await gql('fetchPlaylist', { uri: `spotify:playlist:${playlistId}`, offset, limit: 50, enableWatchFeedEntrypoint: false });
  const content = res?.data?.playlistV2?.content;
  const rawItems = (content?.items ?? []) as any[];
  const items = rawItems.map((e) => mapTrackNode(e?.itemV2?.data)).filter((x): x is SpotifyTrack => x !== null);
  return { items, total: content?.totalCount ?? items.length, raw: rawItems.length };
}

export async function webSpotifySearchTracks(query: string): Promise<SpotifyTrack[]> {
  const res = await gql('searchTracks', { searchTerm: query, offset: 0, limit: 10, numberOfTopResults: 10, includeAudiobooks: false });
  const rawItems = (res?.data?.searchV2?.tracksV2?.items ?? []) as any[];
  return rawItems.map((e) => mapTrackNode(e?.item?.data)).filter((x): x is SpotifyTrack => x !== null);
}

export async function webSpotifyCanvas(trackId: string): Promise<string | null> {
  const res = await gql('canvas', { trackUri: `spotify:track:${trackId}` });
  return res?.data?.trackUnion?.canvas?.url ?? null;
}
