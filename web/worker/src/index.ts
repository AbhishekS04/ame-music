export interface Env {
  ALLOWED_ORIGINS?: string;
}

const MUSIC_ORIGIN = 'https://music.youtube.com';
const YOUTUBE_ORIGIN = 'https://www.youtube.com';
const SPOTIFY_ORIGIN = 'https://open.spotify.com';

const YT_HOSTS = new Set(['www.youtube.com', 'music.youtube.com', 's.youtube.com']);

const HTTP_ALLOWED_HOSTS = new Set([
  'lrc.red',
  'lyrics-api.binimum.org',
  'lyrics-api.boidu.dev',
  'unison.boidu.dev',
  'lyrics.paxsenix.org',
  'api.paxsenix.org',
  'lyricsplus.prjktla.my.id',
  'lyricsplus.atomix.one',
  'lyricsplus.binimum.org',
  'lyricsplus.prjktla.workers.dev',
  'lyricsplus-seven.vercel.app',
  'lyrics-plus-backend.vercel.app',
  'lrclib.net',
  'mobileservice.kugou.com',
  'lyrics.kugou.com',
  'apic.musixmatch.com',
  'www.musixmatch.com',
  'genius.com',
  'music.apple.com',
  'amp-api.music.apple.com',
  'open.spotify.com',
  'open.spotifycdn.com',
  'clienttoken.spotify.com',
  'api-partner.spotify.com',
  'api.spotify.com',
  'itunes.apple.com',
]);

const SPOTIFY_COOKIE_HOSTS = new Set([
  'open.spotify.com',
  'clienttoken.spotify.com',
  'api-partner.spotify.com',
]);

const YT_ANON_PREFIXES = ['/youtubei/v1/', '/sw.js_data', '/iframe_api', '/s/player/', '/api/jnn/'];
const YT_SIGNED_PREFIXES = ['/youtubei/v1/', '/api/stats/playback', '/api/stats/watchtime', '/api/stats/atr'];

function parseTargetUrl(raw: string | null): URL | null {
  if (!raw) return null;
  try {
    const u = new URL(raw);
    if (u.protocol !== 'https:' || !u.hostname) return null;
    return u;
  } catch {
    return null;
  }
}

function isOriginAllowed(origin: string | null, env: Env): boolean {
  if (!origin) return true;
  const list = (env.ALLOWED_ORIGINS ?? '')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);
  if (list.length === 0) return true;
  return list.includes(origin);
}

function corsHeaders(origin: string | null, env: Env): Headers {
  const h = new Headers();
  if (origin && isOriginAllowed(origin, env)) {
    h.set('Access-Control-Allow-Origin', origin);
    h.set('Vary', 'Origin');
    h.set('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
    h.set(
      'Access-Control-Allow-Headers',
      'Content-Type, Authorization, Range, X-Youtube-Client-Name, X-Youtube-Client-Version, X-Goog-Visitor-Id, X-Goog-Api-Key, X-User-Agent, X-Ame-Yt-Cookie, X-Ame-Yt-AuthUser, X-Ame-Yt-PageId, X-Ame-Target-Headers, X-Ame-Sp-Dc',
    );
    h.set('Access-Control-Expose-Headers', 'Content-Range, Accept-Ranges, Content-Length, Content-Type, X-Ame-Final-Url');
  }
  return h;
}

function withCors(response: Response, origin: string | null, env: Env): Response {
  const headers = new Headers(response.headers);
  corsHeaders(origin, env).forEach((v, k) => headers.set(k, v));
  return new Response(response.body, { status: response.status, statusText: response.statusText, headers });
}

export function extractSapisid(cookieHeader: string): string | null {
  let fallback: string | null = null;
  for (const part of cookieHeader.split(';')) {
    const eq = part.indexOf('=');
    if (eq === -1) continue;
    const name = part.slice(0, eq).trim();
    const val = part.slice(eq + 1).trim();
    if (name === 'SAPISID') return val;
    if ((name === '__Secure-3PAPISID' || name === '__Secure-1PAPISID') && !fallback) {
      fallback = val;
    }
  }
  return fallback;
}

export async function computeSapisidHash(sapisid: string, origin: string, nowMs = Date.now()): Promise<string> {
  const ts = Math.floor(nowMs / 1000);
  const digest = await crypto.subtle.digest('SHA-1', new TextEncoder().encode(`${ts} ${sapisid} ${origin}`));
  const hex = [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, '0')).join('');
  return `SAPISIDHASH ${ts}_${hex}`;
}

async function handleYouTube(request: Request): Promise<Response> {
  if (request.method !== 'GET' && request.method !== 'POST') {
    return new Response('method not allowed', { status: 405 });
  }
  const target = parseTargetUrl(new URL(request.url).searchParams.get('url'));
  if (!target || !YT_HOSTS.has(target.hostname)) {
    return new Response('forbidden target url', { status: 403 });
  }

  const cookieHeader = request.headers.get('X-Ame-Yt-Cookie')?.trim() ?? '';
  const signed = cookieHeader.length > 0;
  const prefixes = signed ? YT_SIGNED_PREFIXES : YT_ANON_PREFIXES;
  if (!prefixes.some((p) => target.pathname.startsWith(p))) {
    return new Response(signed ? 'forbidden signed path' : 'forbidden anonymous path', { status: 403 });
  }

  const headers = new Headers();
  for (const h of ['Content-Type', 'Accept', 'Accept-Language', 'X-Youtube-Client-Name', 'X-Youtube-Client-Version', 'X-Goog-Visitor-Id', 'X-Goog-Api-Key', 'X-User-Agent']) {
    const val = request.headers.get(h);
    if (val) headers.set(h, val);
  }
  if (!headers.has('Content-Type') && request.method === 'POST') {
    headers.set('Content-Type', 'application/json');
  }

  let impersonateOrigin = '';
  if (!target.pathname.startsWith('/api/jnn/')) {
    impersonateOrigin = target.hostname === 'music.youtube.com' || target.hostname === 's.youtube.com' ? MUSIC_ORIGIN : YOUTUBE_ORIGIN;
    headers.set('Origin', impersonateOrigin);
    headers.set('Referer', `${impersonateOrigin}/`);
    headers.set('X-Origin', impersonateOrigin);
  }

  if (signed) {
    const sapisid = extractSapisid(cookieHeader);
    if (!sapisid) {
      return new Response('missing SAPISID in X-Ame-Yt-Cookie', { status: 401 });
    }
    const signOrigin = impersonateOrigin || MUSIC_ORIGIN;
    headers.set('Authorization', await computeSapisidHash(sapisid, signOrigin));
    headers.set('Cookie', cookieHeader);
    const authUser = request.headers.get('X-Ame-Yt-AuthUser');
    if (authUser) headers.set('X-Goog-AuthUser', authUser);
    const pageId = request.headers.get('X-Ame-Yt-PageId');
    if (pageId) headers.set('X-Goog-PageId', pageId);
  }

  const upstream = await fetch(target.toString(), {
    method: request.method,
    headers,
    body: request.method === 'POST' ? request.body : undefined,
  });

  const outHeaders = new Headers();
  for (const h of ['Content-Type', 'Cache-Control', 'Retry-After']) {
    const v = upstream.headers.get(h);
    if (v) outHeaders.set(h, v);
  }
  outHeaders.set('X-Ame-Final-Url', upstream.url || target.toString());
  return new Response(upstream.body, { status: upstream.status, headers: outHeaders });
}

async function handleMedia(request: Request): Promise<Response> {
  if (request.method !== 'GET' && request.method !== 'POST') {
    return new Response('method not allowed', { status: 405 });
  }
  const target = parseTargetUrl(new URL(request.url).searchParams.get('url'));
  if (!target || !target.hostname.endsWith('.googlevideo.com')) {
    return new Response('forbidden media host', { status: 403 });
  }

  const headers = new Headers();
  for (const h of ['Range', 'Content-Type', 'Accept']) {
    const v = request.headers.get(h);
    if (v) headers.set(h, v);
  }
  if (target.searchParams.get('c') !== 'VISIONOS') {
    headers.set('Origin', YOUTUBE_ORIGIN);
    headers.set('Referer', `${YOUTUBE_ORIGIN}/`);
  }

  const upstream = await fetch(target.toString(), {
    method: request.method,
    headers,
    body: request.method === 'POST' ? request.body : undefined,
  });

  const outHeaders = new Headers();
  for (const h of ['Content-Type', 'Content-Length', 'Content-Range', 'Accept-Ranges', 'Cache-Control']) {
    const v = upstream.headers.get(h);
    if (v) outHeaders.set(h, v);
  }
  return new Response(upstream.body, { status: upstream.status, headers: outHeaders });
}

async function handleHttp(request: Request): Promise<Response> {
  if (request.method !== 'GET' && request.method !== 'POST') {
    return new Response('method not allowed', { status: 405 });
  }
  const target = parseTargetUrl(new URL(request.url).searchParams.get('url'));
  if (!target || !HTTP_ALLOWED_HOSTS.has(target.hostname)) {
    return new Response('forbidden target host', { status: 403 });
  }

  const headers = new Headers();
  const rawCustom = request.headers.get('X-Ame-Target-Headers');
  if (rawCustom) {
    try {
      const parsed = JSON.parse(rawCustom) as Record<string, string>;
      for (const [k, v] of Object.entries(parsed)) {
        const lk = k.toLowerCase();
        if (lk === 'cookie' || lk === 'host') continue;
        headers.set(k, v);
      }
    } catch {
      // ignore malformed custom headers
    }
  }
  const ct = request.headers.get('Content-Type');
  if (ct && !headers.has('Content-Type')) headers.set('Content-Type', ct);
  if (!headers.has('Accept')) headers.set('Accept', 'application/json, text/plain, */*');

  if (SPOTIFY_COOKIE_HOSTS.has(target.hostname)) {
    const spDc = request.headers.get('X-Ame-Sp-Dc')?.trim();
    if (spDc) headers.set('Cookie', `sp_dc=${spDc}`);
    if (!headers.has('Origin')) {
      headers.set('Origin', SPOTIFY_ORIGIN);
      headers.set('Referer', `${SPOTIFY_ORIGIN}/`);
    }
  }

  const upstream = await fetch(target.toString(), {
    method: request.method,
    headers,
    body: request.method === 'POST' ? request.body : undefined,
  });

  const outHeaders = new Headers();
  for (const h of ['Content-Type', 'Cache-Control', 'Retry-After']) {
    const v = upstream.headers.get(h);
    if (v) outHeaders.set(h, v);
  }
  outHeaders.set('X-Ame-Final-Url', upstream.url || target.toString());
  return new Response(upstream.body, { status: upstream.status, headers: outHeaders });
}

export default {
  async fetch(request: Request, env: Env = {}): Promise<Response> {
    const origin = request.headers.get('Origin');
    if (request.method === 'OPTIONS') {
      if (origin && !isOriginAllowed(origin, env)) {
        return new Response('origin not allowed', { status: 403 });
      }
      return new Response(null, { status: 204, headers: corsHeaders(origin, env) });
    }
    if (origin && !isOriginAllowed(origin, env)) {
      return new Response('origin not allowed', { status: 403 });
    }

    const { pathname } = new URL(request.url);
    let response: Response;
    if (pathname === '/healthz') {
      response = new Response('ok', { status: 200 });
    } else if (pathname === '/api/presence') {
      response = new Response(JSON.stringify({ ok: true, intervalSec: 3600 }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      });
    } else if (pathname === '/api/proxy/yt') {
      response = await handleYouTube(request);
    } else if (pathname === '/api/proxy/media') {
      response = await handleMedia(request);
    } else if (pathname === '/api/proxy/http') {
      response = await handleHttp(request);
    } else {
      response = new Response('not found', { status: 404 });
    }
    return withCors(response, origin, env);
  },
};
