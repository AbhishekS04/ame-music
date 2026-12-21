import { EventEmitter } from 'node:events';
import type { IncomingMessage, ServerResponse } from 'node:http';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { devProxyPlugin } from './devProxy';

type Middleware = (req: IncomingMessage, res: ServerResponse, next: () => void) => void;

function getMiddleware(): Middleware {
  let registered: Middleware | null = null;
  const plugin = devProxyPlugin();
  const configureServer = plugin.configureServer as (server: { middlewares: { use: (fn: Middleware) => void } }) => void;
  configureServer({
    middlewares: {
      use(fn: Middleware) {
        registered = fn;
      },
    },
  });
  return registered!;
}

function invokeMiddleware(
  mw: Middleware,
  options: { url: string; method?: string; headers?: Record<string, string>; body?: string },
): Promise<{ status: number; headers: Record<string, string>; body: string }> {
  return new Promise((resolve) => {
    const req = new EventEmitter() as unknown as IncomingMessage & AsyncIterable<Buffer>;
    req.url = options.url;
    req.method = options.method ?? 'GET';
    req.headers = Object.fromEntries(Object.entries(options.headers ?? {}).map(([k, v]) => [k.toLowerCase(), v]));
    (req as unknown as Record<symbol, unknown>)[Symbol.asyncIterator] = async function* () {
      if (options.body !== undefined) {
        yield Buffer.from(options.body);
      }
    };

    const resHeaders: Record<string, string> = {};
    const chunks: Buffer[] = [];
    const res = new EventEmitter() as unknown as ServerResponse & {
      statusCode: number;
      headersSent: boolean;
      writableEnded: boolean;
      write: (chunk: Buffer | string) => boolean;
    };
    res.statusCode = 200;
    res.headersSent = false;
    res.writableEnded = false;
    res.setHeader = (name: string, value: string | number | readonly string[]) => {
      resHeaders[name.toLowerCase()] = Array.isArray(value) ? value.join(', ') : String(value);
      return res;
    };
    res.write = (chunk: Buffer | string) => {
      res.headersSent = true;
      chunks.push(typeof chunk === 'string' ? Buffer.from(chunk) : chunk);
      return true;
    };
    res.end = ((chunk?: Buffer | string) => {
      if (chunk !== undefined) chunks.push(typeof chunk === 'string' ? Buffer.from(chunk) : chunk);
      res.headersSent = true;
      res.writableEnded = true;
      resolve({ status: res.statusCode, headers: resHeaders, body: Buffer.concat(chunks).toString('utf8') });
      return res;
    }) as ServerResponse['end'];

    mw(req, res, () => resolve({ status: 404, headers: resHeaders, body: 'next' }));
  });
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('devProxyPlugin', () => {
  it('rejects disallowed hosts, ports, and malformed custom headers', async () => {
    const mw = getMiddleware();

    const badHost = await invokeMiddleware(mw, {
      url: `/api/proxy/http?url=${encodeURIComponent('https://evil.example.com/secret')}`,
    });
    expect(badHost.status).toBe(403);

    const badPort = await invokeMiddleware(mw, {
      url: `/api/proxy/yt?url=${encodeURIComponent('https://music.youtube.com:8443/youtubei/v1/browse')}`,
    });
    expect(badPort.status).toBe(403);

    const badHeaders = await invokeMiddleware(mw, {
      url: `/api/proxy/http?url=${encodeURIComponent('https://lrclib.net/api/get')}`,
      headers: { 'X-Ame-Target-Headers': '["not-an-object"]' },
    });
    expect(badHeaders.status).toBe(400);
  });

  it('rejects oversized POST payloads with 413 and blocks SSRF redirects', async () => {
    const mw = getMiddleware();

    const oversized = await invokeMiddleware(mw, {
      url: `/api/proxy/yt?url=${encodeURIComponent('https://music.youtube.com/youtubei/v1/browse')}`,
      method: 'POST',
      body: 'x'.repeat(2 * 1024 * 1024 + 1),
    });
    expect(oversized.status).toBe(413);

    vi.stubGlobal(
      'fetch',
      vi.fn(async () => new Response(null, { status: 302, headers: { Location: 'https://127.0.0.1/admin' } })),
    );
    const ssrf = await invokeMiddleware(mw, {
      url: `/api/proxy/http?url=${encodeURIComponent('https://lrclib.net/api/get')}`,
    });
    expect(ssrf.status).toBe(403);
  });
});
