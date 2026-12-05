import { createHash } from 'node:crypto';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { Readable } from 'node:stream';
import type { Plugin } from 'vite';

const MUSIC_ORIGIN = 'https://music.youtube.com';
const YOUTUBE_ORIGIN = 'https://www.youtube.com';
const SPOTIFY_ORIGIN = 'https://open.spotify.com';
const DEFAULT_BROWSER_UA =
  'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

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
const MAX_BODY_BYTES = 2 * 1024 * 1024;
const API_TIMEOUT_MS = 20_000;
const MEDIA_TIMEOUT_MS = 30_000;
const MAX_REDIRECTS = 3;
const STRIPPED_TARGET_HEADERS = new Set([
  'cookie',
  'host',
  'connection',
  'keep-alive',
  'transfer-encoding',
  'content-length',
  'x-forwarded-for',
  'x-real-ip',
  'cf-connecting-ip',
]);

class PayloadTooLargeError extends Error {}

function parseTargetUrl(raw: string | null): URL | null {
  if (!raw) return null;
  try {
    const u = new URL(raw);
    return u.protocol === 'https:' && u.hostname && u.port === '' && u.username === '' && u.password === '' ? u : null;
  } catch {
    return null;
  }
}

function isPrivateOrLocalHostname(hostname: string): boolean {
  const h = hostname.toLowerCase();
  if (h === 'localhost' || h === '[::1]' || h === '::1' || h.endsWith('.local') || h.endsWith('.internal')) {
    return true;
  }
  const ipv4 = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(h);
  if (!ipv4) return false;
  const a = Number(ipv4[1]);
  const b = Number(ipv4[2]);
  return (
    a === 127 ||
    a === 10 ||
    a === 0 ||
    (a === 169 && b === 254) ||
    (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 168) ||
    (a === 100 && b >= 64 && b <= 127)
  );
}

async function safeFetch(
  initialUrl: URL,
  init: RequestInit,
  timeoutMs: number,
  allowRedirectTarget: (next: URL) => boolean,
): Promise<Response> {
  let current = initialUrl;
  let method = (init.method ?? 'GET').toUpperCase();
  let body = init.body;
  for (let hop = 0; hop <= MAX_REDIRECTS; hop++) {
    const res = await fetch(current.toString(), {
      ...init,
      method,
      body,
      redirect: 'manual',
      signal: AbortSignal.timeout(timeoutMs),
    });
    if (res.status < 300 || res.status >= 400) return res;
    const loc = res.headers.get('Location');
    if (!loc || hop === MAX_REDIRECTS) return res;
    let next: URL;
    try {
      next = new URL(loc, current);
    } catch {
      return new Response('invalid upstream redirect', { status: 502 });
    }
    if (next.protocol !== 'https:' || next.port !== '' || next.username !== '' || next.password !== '' || !allowRedirectTarget(next)) {
      return new Response('forbidden upstream redirect', { status: 403 });
    }
    if (res.status === 301 || res.status === 302 || res.status === 303) {
      method = 'GET';
      body = undefined;
    }
    current = next;
  }
  return new Response('too many redirects', { status: 502 });
}

function headerStr(req: IncomingMessage, name: string): string | undefined {
  const val = req.headers[name.toLowerCase()];
  if (Array.isArray(val)) return val[0];
  return val;
}

function setCorsHeaders(req: IncomingMessage, res: ServerResponse): void {
  const origin = headerStr(req, 'origin');
  if (!origin) return;
  res.setHeader('Access-Control-Allow-Origin', origin);
  res.setHeader('Vary', 'Origin');
  res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
  res.setHeader(
    'Access-Control-Allow-Headers',
    'Content-Type, Authorization, Range, X-Youtube-Client-Name, X-Youtube-Client-Version, X-Goog-Visitor-Id, X-Goog-Api-Key, X-User-Agent, X-Ame-Yt-Cookie, X-Ame-Yt-AuthUser, X-Ame-Yt-PageId, X-Ame-Target-Headers, X-Ame-Sp-Dc',
  );
  res.setHeader('Access-Control-Expose-Headers', 'Content-Range, Accept-Ranges, Content-Length, Content-Type, X-Ame-Final-Url');
}

async function readBody(req: IncomingMessage): Promise<Uint8Array<ArrayBuffer> | undefined> {
  if (req.method !== 'POST') return undefined;
  const chunks: Buffer[] = [];
  let total = 0;
  for await (const chunk of req) {
    const buf = typeof chunk === 'string' ? Buffer.from(chunk) : chunk;
    total += buf.byteLength;
    if (total > MAX_BODY_BYTES) throw new PayloadTooLargeError('payload too large');
    chunks.push(buf);
  }
  if (!chunks.length) return undefined;
  const buf = Buffer.concat(chunks);
  return new Uint8Array(buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.byteLength));
}

function extractSapisid(cookieHeader: string): string | null {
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

function computeSapisidHash(sapisid: string, origin: string): string {
  const ts = Math.floor(Date.now() / 1000);
  const hex = createHash('sha1').update(`${ts} ${sapisid} ${origin}`).digest('hex');
  return `SAPISIDHASH ${ts}_${hex}`;
}

async function sendUpstream(res: ServerResponse, upstream: Response, forwardHeaders: string[], extra?: Record<string, string>): Promise<void> {
  res.statusCode = upstream.status;
  for (const h of forwardHeaders) {
    const v = upstream.headers.get(h);
    if (v) res.setHeader(h, v);
  }
  if (extra) {
    for (const [k, v] of Object.entries(extra)) {
      res.setHeader(k, v);
    }
  }
  if (!upstream.body) {
    res.end();
    return;
  }
  const readable = Readable.fromWeb(upstream.body as Parameters<typeof Readable.fromWeb>[0]);
  readable.on('error', () => {
    if (!res.writableEnded) res.end();
  });
  res.on('close', () => {
    if (!readable.destroyed) readable.destroy();
  });
  readable.pipe(res);
}

async function handleYouTube(req: IncomingMessage, res: ServerResponse, reqUrl: URL): Promise<void> {
  if (req.method !== 'GET' && req.method !== 'POST') {
    res.statusCode = 405;
    res.end('method not allowed');
    return;
  }
  const target = parseTargetUrl(reqUrl.searchParams.get('url'));
  if (!target || !YT_HOSTS.has(target.hostname)) {
    res.statusCode = 403;
    res.end('forbidden target url');
    return;
  }

  const cookieHeader = (headerStr(req, 'x-ame-yt-cookie') ?? '').trim();
  const signed = cookieHeader.length > 0;
  const prefixes = signed ? YT_SIGNED_PREFIXES : YT_ANON_PREFIXES;
  if (!prefixes.some((p) => target.pathname.startsWith(p))) {
    res.statusCode = 403;
    res.end(signed ? 'forbidden signed path' : 'forbidden anonymous path');
    return;
  }

  const headers = new Headers();
  for (const h of ['Content-Type', 'Accept', 'Accept-Language', 'X-Youtube-Client-Name', 'X-Youtube-Client-Version', 'X-Goog-Visitor-Id', 'X-Goog-Api-Key', 'X-User-Agent']) {
    const val = headerStr(req, h);
    if (val) headers.set(h, val);
  }
  const ua = headerStr(req, 'user-agent');
  headers.set('User-Agent', ua && !ua.startsWith('node') ? ua : DEFAULT_BROWSER_UA);
  if (!headers.has('Content-Type') && req.method === 'POST') {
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
      res.statusCode = 401;
      res.end('missing SAPISID in X-Ame-Yt-Cookie');
      return;
    }
    const signOrigin = impersonateOrigin || MUSIC_ORIGIN;
    headers.set('Authorization', computeSapisidHash(sapisid, signOrigin));
    headers.set('Cookie', cookieHeader);
    const authUser = headerStr(req, 'x-ame-yt-authuser');
    if (authUser) headers.set('X-Goog-AuthUser', authUser);
    const pageId = headerStr(req, 'x-ame-yt-pageid');
    if (pageId) headers.set('X-Goog-PageId', pageId);
  }

  const body = await readBody(req);
  const upstream = await safeFetch(
    target,
    { method: req.method, headers, body },
    API_TIMEOUT_MS,
    (next) => YT_HOSTS.has(next.hostname),
  );
  await sendUpstream(res, upstream, ['Content-Type', 'Cache-Control', 'Retry-After'], {
    'X-Ame-Final-Url': upstream.url || target.toString(),
  });
}

async function handleMedia(req: IncomingMessage, res: ServerResponse, reqUrl: URL): Promise<void> {
  if (req.method !== 'GET' && req.method !== 'POST') {
    res.statusCode = 405;
    res.end('method not allowed');
    return;
  }
  const target = parseTargetUrl(reqUrl.searchParams.get('url'));
  if (!target || !target.hostname.endsWith('.googlevideo.com')) {
    res.statusCode = 403;
    res.end('forbidden media host');
    return;
  }

  const headers = new Headers();
  for (const h of ['Range', 'Content-Type', 'Accept']) {
    const v = headerStr(req, h);
    if (v) headers.set(h, v);
  }
  const ua = headerStr(req, 'user-agent');
  headers.set('User-Agent', ua && !ua.startsWith('node') ? ua : DEFAULT_BROWSER_UA);
  if (target.searchParams.get('c') !== 'VISIONOS') {
    headers.set('Origin', YOUTUBE_ORIGIN);
    headers.set('Referer', `${YOUTUBE_ORIGIN}/`);
  }

  const body = await readBody(req);
  const upstream = await safeFetch(
    target,
    { method: req.method, headers, body },
    MEDIA_TIMEOUT_MS,
    (next) => next.hostname.endsWith('.googlevideo.com'),
  );
  await sendUpstream(res, upstream, ['Content-Type', 'Content-Length', 'Content-Range', 'Accept-Ranges', 'Cache-Control']);
}

async function handleHttp(req: IncomingMessage, res: ServerResponse, reqUrl: URL): Promise<void> {
  if (req.method !== 'GET' && req.method !== 'POST') {
    res.statusCode = 405;
    res.end('method not allowed');
    return;
  }
  const target = parseTargetUrl(reqUrl.searchParams.get('url'));
  if (!target || !HTTP_ALLOWED_HOSTS.has(target.hostname)) {
    res.statusCode = 403;
    res.end('forbidden target host');
    return;
  }

  const headers = new Headers();
  const rawCustom = headerStr(req, 'x-ame-target-headers');
  if (rawCustom) {
    let parsed: unknown;
    try {
      parsed = JSON.parse(rawCustom);
    } catch {
      res.statusCode = 400;
      res.end('invalid X-Ame-Target-Headers JSON');
      return;
    }
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      res.statusCode = 400;
      res.end('X-Ame-Target-Headers must be a JSON object');
      return;
    }
    for (const [k, v] of Object.entries(parsed as Record<string, unknown>)) {
      if (typeof v !== 'string') continue;
      const lk = k.toLowerCase();
      if (STRIPPED_TARGET_HEADERS.has(lk) || lk.startsWith('cf-')) continue;
      headers.set(k, v);
    }
  }
  const ct = headerStr(req, 'content-type');
  if (ct && !headers.has('Content-Type')) headers.set('Content-Type', ct);
  if (!headers.has('Accept')) headers.set('Accept', 'application/json, text/plain, */*');

  if (SPOTIFY_COOKIE_HOSTS.has(target.hostname)) {
    const spDc = (headerStr(req, 'x-ame-sp-dc') ?? '').trim();
    if (spDc) headers.set('Cookie', `sp_dc=${spDc}`);
    if (!headers.has('Origin')) {
      headers.set('Origin', SPOTIFY_ORIGIN);
      headers.set('Referer', `${SPOTIFY_ORIGIN}/`);
    }
  }

  const body = await readBody(req);
  const upstream = await safeFetch(
    target,
    { method: req.method, headers, body },
    API_TIMEOUT_MS,
    (next) => !isPrivateOrLocalHostname(next.hostname),
  );
  await sendUpstream(res, upstream, ['Content-Type', 'Cache-Control', 'Retry-After'], {
    'X-Ame-Final-Url': upstream.url || target.toString(),
  });
}

/** Local dev proxy so extensionless playback runs from the developer's own IP instead of a bot-blocked datacenter worker. */
export function devProxyPlugin(): Plugin {
  return {
    name: 'ame-dev-proxy',
    configureServer(server) {
      server.middlewares.use((req, res, next) => {
        const rawUrl = req.url ?? '';
        if (!rawUrl.startsWith('/api/proxy/')) return next();

        setCorsHeaders(req, res);
        if (req.method === 'OPTIONS') {
          res.statusCode = 204;
          res.end();
          return;
        }

        const reqUrl = new URL(rawUrl, 'http://localhost:5173');
        const handler =
          reqUrl.pathname === '/api/proxy/yt'
            ? handleYouTube
            : reqUrl.pathname === '/api/proxy/media'
              ? handleMedia
              : reqUrl.pathname === '/api/proxy/http'
                ? handleHttp
                : null;

        if (!handler) {
          res.statusCode = 404;
          res.end('not found');
          return;
        }

        void handler(req, res, reqUrl).catch((error: unknown) => {
          if (!res.headersSent) {
            const isTooLarge = error instanceof PayloadTooLargeError;
            const isTimeout = error instanceof Error && (error.name === 'TimeoutError' || error.name === 'AbortError');
            res.statusCode = isTooLarge ? 413 : isTimeout ? 504 : 502;
            res.end(error instanceof Error ? error.message : String(error));
          } else if (!res.writableEnded) {
            res.end();
          }
        });
      });
    },
  };
}
