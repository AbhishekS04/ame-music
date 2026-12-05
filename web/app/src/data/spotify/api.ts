import type { SpotifyPlaylist, SpotifyTrack } from '@ame/shared/bridge';
import { best, type MatchCandidate } from '@/data/match/trackMatcher';
import { searchSongs } from '@/data/music/api';
import type { Track } from '@/data/music/types';
import { getBridge } from '@/extension/bridge';
import { hasProxy } from '@/extension/transport';
import {
  webSpotifyCanvas,
  webSpotifyPlaylistInfo,
  webSpotifyPlaylists,
  webSpotifySearchTracks,
  webSpotifyTracks,
} from './webSpotify';

/**
 * Spotify through the extension (prompt §7.1): the library, a playlist's
 * tracks, and matching each one to its YouTube Music song. Ports
 * SpotifyLibrary.kt's paging and SpotifyImporter.matchTrack.
 */

export const LIKED_ID = 'liked';

/** Every playlist in the library, Liked Songs first, however many pages it takes. */
export async function fetchSpotifyPlaylists(): Promise<SpotifyPlaylist[]> {
  const b = getBridge();
  const out: SpotifyPlaylist[] = [];
  for (let offset = 0; ; ) {
    const page = b
      ? await b.call('spotify.playlists', { offset }, { timeoutMs: 30_000 })
      : hasProxy()
        ? await webSpotifyPlaylists(offset)
        : (() => {
            throw new Error('The Ame extension or backend proxy is not configured');
          })();
    out.push(...page.items);
    offset += page.raw;
    if (page.raw === 0 || offset >= page.total) break;
  }
  return out;
}

export function fetchSpotifyPlaylistInfo(playlistId: string) {
  const b = getBridge();
  if (b) return b.call('spotify.playlist', { playlistId }, { timeoutMs: 30_000 });
  if (hasProxy()) return webSpotifyPlaylistInfo(playlistId);
  return Promise.reject(new Error('The Ame extension or backend proxy is not configured'));
}

/** Every track of a playlist; [onPage] gets the running list after each page, so a long one fills in. */
export async function fetchSpotifyTracks(playlistId: string, onPage: (soFar: SpotifyTrack[], total: number) => void): Promise<SpotifyTrack[]> {
  const b = getBridge();
  const out: SpotifyTrack[] = [];
  for (let offset = 0; ; ) {
    const page = b
      ? await b.call('spotify.tracks', { playlistId, offset }, { timeoutMs: 30_000 })
      : hasProxy()
        ? await webSpotifyTracks(playlistId, offset)
        : (() => {
            throw new Error('The Ame extension or backend proxy is not configured');
          })();
    out.push(...page.items);
    offset += page.raw;
    onPage([...out], page.total);
    if (page.raw === 0 || offset >= page.total) break;
  }
  return out;
}

/** A Spotify row as a list row, before its YouTube Music version is known. */
export function pendingTrack(track: SpotifyTrack, unavailable: 'matching' | 'missing' = 'matching'): Track {
  return {
    videoId: `spotify:${track.id}`,
    title: track.title,
    artists: track.artist ? track.artist.split(', ').map((name) => ({ name, id: null })) : [],
    album: track.album ? { name: track.album, id: null } : null,
    durationSec: track.durationMs > 0 ? Math.round(track.durationMs / 1000) : null,
    explicit: false,
    thumbnail: track.imageUrl,
    index: null,
    plays: null,
    unavailable,
  };
}

export function candidateOf(track: Track): MatchCandidate {
  return {
    title: track.title,
    artist: track.artists.map((a) => a.name).join(', '),
    durationSec: track.durationSec,
    album: track.album?.name ?? null,
    explicit: track.explicit,
  };
}

const matched = new Map<string, Track | null>();

/**
 * The YouTube Music song that is [track], or null if there is none:
 * the best candidate by title, artist, length and album, and failing that
 * the search's first hit (SpotifyImporter.matchTrack).
 */
export async function matchToYouTube(track: SpotifyTrack): Promise<Track | null> {
  if (matched.has(track.id)) return matched.get(track.id)!;
  const query = [track.title, track.artist].filter((s) => s.trim()).join(' ');
  const candidates = await searchSongs(query);
  const target = {
    title: track.title,
    artist: track.artist,
    durationSec: track.durationMs > 0 ? Math.round(track.durationMs / 1000) : null,
    album: track.album,
  };
  const scored = best(candidates.map((c) => ({ ...candidateOf(c), track: c })), target);
  const found = scored?.track ?? candidates[0] ?? null;
  const result = found && { ...found, thumbnail: found.thumbnail ?? track.imageUrl };
  matched.set(track.id, result);
  return result;
}

// ---- Canvas (SpotifyCanvas / DesktopSpotifyCanvas) ---------------------------------

const canvases = new Map<string, string | null>();

/**
 * The looping clip Spotify shows behind [track], or null. The Spotify
 * counterpart is found with the same matcher, so a cover or a remix never
 * lends its canvas to the original.
 */
export async function fetchCanvas(track: { videoId: string; title: string; artist: string; durationSec: number }): Promise<string | null> {
  if (canvases.has(track.videoId)) return canvases.get(track.videoId)!;
  const b = getBridge();
  const hits = b
    ? await b.call('spotify.searchTracks', { query: `${track.title} ${track.artist}` }, { timeoutMs: 20_000 })
    : hasProxy()
      ? await webSpotifySearchTracks(`${track.title} ${track.artist}`)
      : [];
  const pick = best(
    hits.map((h) => ({
      title: h.title,
      artist: h.artist,
      durationSec: h.durationMs > 0 ? Math.round(h.durationMs / 1000) : null,
      album: h.album,
      id: h.id,
    })),
    { title: track.title, artist: track.artist, durationSec: track.durationSec > 0 ? Math.round(track.durationSec) : null },
  );
  const url = pick
    ? b
      ? (await b.call('spotify.canvas', { trackId: pick.id }, { timeoutMs: 20_000 })).url
      : hasProxy()
        ? await webSpotifyCanvas(pick.id)
        : null
    : null;
  canvases.set(track.videoId, url);
  if (canvases.size > 200) canvases.delete(canvases.keys().next().value!);
  return url;
}
