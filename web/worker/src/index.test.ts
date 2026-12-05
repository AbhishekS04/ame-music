import { afterEach, describe, expect, it, vi } from 'vitest';
import worker, { computeSapisidHash, extractSapisid } from './index';

const ENV = { ALLOWED_ORIGINS: 'https://amemusic.vercel.app,http://localhost:5173' };

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('ame-proxy Cloudflare Worker', () => {
  it('extracts SAPISID and computes SAPISIDHASH', async () => {
    expect(extractSapisid('SID=1; __Secure-3PAPISID=fb; SAPISID=prim;')).toBe('prim');
    expect(extractSapisid('SID=1; __Secure-3PAPISID=fb;')).toBe('fb');
    const hash = await computeSapisidHash('secret', 'https://music.youtube.com', 1700000000_000);
    expect(hash).toMatch(/^SAPISIDHASH 1700000000_[0-9a-f]{40}$/);
  });

  it('enforces CORS origin allowlist and handles OPTIONS preflight', async () => {
    const okPreflight = await worker.fetch(
      new Request('https://proxy.workers.dev/api/proxy/yt', {
        method: 'OPTIONS',
        headers: { Origin: 'https://amemusic.vercel.app' },
      }),
      ENV,
    );
    expect(okPreflight.status).toBe(204);
    expect(okPreflight.headers.get('Access-Control-Allow-Origin')).toBe('https://amemusic.vercel.app');
    expect(okPreflight.headers.get('Access-Control-Allow-Headers')).toContain('X-Goog-Api-Key');
    expect(okPreflight.headers.get('Access-Control-Allow-Headers')).toContain('X-User-Agent');

    const badOrigin = await worker.fetch(
      new Request('https://proxy.workers.dev/healthz', {
        headers: { Origin: 'https://evil.example.com' },
      }),
      ENV,
    );
    expect(badOrigin.status).toBe(403);
  });

  it('rejects disallowed hosts and paths with 403', async () => {
    const badYtHost = await worker.fetch(
      new Request('https://proxy.workers.dev/api/proxy/yt?url=https://evil.com/youtubei/v1/browse'),
      ENV,
    );
    expect(badYtHost.status).toBe(403);

    const badYtPath = await worker.fetch(
      new Request('https://proxy.workers.dev/api/proxy/yt?url=https://music.youtube.com/account'),
      ENV,
    );
    expect(badYtPath.status).toBe(403);

    const badMedia = await worker.fetch(
      new Request('https://proxy.workers.dev/api/proxy/media?url=https://example.com/videoplayback'),
      ENV,
    );
    expect(badMedia.status).toBe(403);

    const badHttp = await worker.fetch(
      new Request('https://proxy.workers.dev/api/proxy/http?url=http://169.254.169.254/latest'),
      ENV,
    );
    expect(badHttp.status).toBe(403);
  });

  it('rewrites YouTube, BotGuard, and VISIONOS media headers accurately', async () => {
    const calls: { url: string; headers: Headers }[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        calls.push({ url: String(input), headers: new Headers(init?.headers) });
        return new Response('ok', { status: 200 });
      }),
    );

    await worker.fetch(
      new Request(
        `https://proxy.workers.dev/api/proxy/yt?url=${encodeURIComponent('https://music.youtube.com/youtubei/v1/browse')}`,
        { method: 'POST', body: '{}', headers: { Origin: 'http://localhost:5173' } },
      ),
      ENV,
    );
    expect(calls[0]?.headers.get('Origin')).toBe('https://music.youtube.com');

    await worker.fetch(
      new Request(
        `https://proxy.workers.dev/api/proxy/yt?url=${encodeURIComponent('https://www.youtube.com/api/jnn/v1/GenerateIT')}`,
        {
          method: 'POST',
          body: '[]',
          headers: {
            Origin: 'http://localhost:5173',
            'X-Goog-Api-Key': 'test-key',
            'X-User-Agent': 'grpc-web-javascript/0.1',
          },
        },
      ),
      ENV,
    );
    expect(calls[1]?.headers.get('Origin')).toBeNull();
    expect(calls[1]?.headers.get('X-Goog-Api-Key')).toBe('test-key');
    expect(calls[1]?.headers.get('X-User-Agent')).toBe('grpc-web-javascript/0.1');

    await worker.fetch(
      new Request(
        `https://proxy.workers.dev/api/proxy/media?url=${encodeURIComponent('https://rr1.googlevideo.com/videoplayback?c=VISIONOS')}`,
        { headers: { Range: 'bytes=0-100', Origin: 'http://localhost:5173' } },
      ),
      ENV,
    );
    expect(calls[2]?.headers.get('Origin')).toBeNull();
    expect(calls[2]?.headers.get('Range')).toBe('bytes=0-100');
  });

  it('rejects ports, embedded credentials, malformed custom headers, and oversized payloads', async () => {
    const portRes = await worker.fetch(
      new Request(`https://proxy.workers.dev/api/proxy/yt?url=${encodeURIComponent('https://music.youtube.com:8443/youtubei/v1/browse')}`, {
        headers: { Origin: 'http://localhost:5173' },
      }),
      ENV,
    );
    expect(portRes.status).toBe(403);

    const credRes = await worker.fetch(
      new Request(`https://proxy.workers.dev/api/proxy/yt?url=${encodeURIComponent('https://user:pass@music.youtube.com/youtubei/v1/browse')}`, {
        headers: { Origin: 'http://localhost:5173' },
      }),
      ENV,
    );
    expect(credRes.status).toBe(403);

    const badHeadersRes = await worker.fetch(
      new Request(`https://proxy.workers.dev/api/proxy/http?url=${encodeURIComponent('https://lrclib.net/api/get')}`, {
        headers: { Origin: 'http://localhost:5173', 'X-Ame-Target-Headers': '{not-json' },
      }),
      ENV,
    );
    expect(badHeadersRes.status).toBe(400);

    const bigBodyRes = await worker.fetch(
      new Request(`https://proxy.workers.dev/api/proxy/yt?url=${encodeURIComponent('https://music.youtube.com/youtubei/v1/browse')}`, {
        method: 'POST',
        body: '{}',
        headers: { Origin: 'http://localhost:5173', 'Content-Length': String(10 * 1024 * 1024) },
      }),
      ENV,
    );
    expect(bigBodyRes.status).toBe(413);
  });

  it('blocks SSRF redirects and returns 502/504 with CORS headers on upstream failure', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response(null, { status: 302, headers: { Location: 'http://169.254.169.254/latest/meta-data/' } })),
    );
    const ssrfRes = await worker.fetch(
      new Request(`https://proxy.workers.dev/api/proxy/http?url=${encodeURIComponent('https://lrclib.net/api/get')}`, {
        headers: { Origin: 'http://localhost:5173' },
      }),
      ENV,
    );
    expect(ssrfRes.status).toBe(403);
    expect(ssrfRes.headers.get('Access-Control-Allow-Origin')).toBe('http://localhost:5173');

    vi.stubGlobal(
      'fetch',
      vi.fn(async () => {
        const err = new Error('timed out');
        err.name = 'TimeoutError';
        throw err;
      }),
    );
    const timeoutRes = await worker.fetch(
      new Request(`https://proxy.workers.dev/api/proxy/yt?url=${encodeURIComponent('https://music.youtube.com/youtubei/v1/browse')}`, {
        headers: { Origin: 'http://localhost:5173' },
      }),
      ENV,
    );
    expect(timeoutRes.status).toBe(504);
    expect(timeoutRes.headers.get('Access-Control-Allow-Origin')).toBe('http://localhost:5173');
  });
});
