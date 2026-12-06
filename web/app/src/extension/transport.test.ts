// @vitest-environment happy-dom
import { describe, expect, it, vi, beforeEach } from 'vitest';
import {
  getDiscordToken,
  getSpDc,
  getYtSessionCookie,
  isGooglevideoUrl,
  isYouTubeProxyableUrl,
  proxyHttpUrl,
  proxyMediaUrl,
  proxyYtUrl,
  setDiscordToken,
  setSpDc,
  setYtSessionCookie,
} from './transport';
import { ytAuthSnapshot } from './useYtAuth';
import { encodeBase64Utf8, registerMediaProxyFilter, rewriteMediaUrl, setMediaProxyEnabled } from '@/playback/youtube/shakaHelpers';

vi.mock('@/config', () => ({
  config: {
    chromiumExtensionId: 'test',
    extensionChromeUrl: '',
    extensionFirefoxUrl: '',
    extensionManifestUrl: '',
    androidAppUrl: '',
    partyServerUrl: 'https://proxy.example.com',
    proxyUrl: 'https://proxy.example.com',
  },
}));

describe('extensionless transport', () => {
  beforeEach(() => {
    localStorage.clear();
  });

  it('identifies YouTube and googlevideo URLs accurately', () => {
    expect(isYouTubeProxyableUrl('https://music.youtube.com/youtubei/v1/browse')).toBe(true);
    expect(isYouTubeProxyableUrl('https://www.youtube.com/api/jnn/v1/GenerateIT')).toBe(true);
    expect(isYouTubeProxyableUrl('https://s.youtube.com/api/stats/playback')).toBe(true);
    expect(isYouTubeProxyableUrl('https://evil.example.com/youtubei/v1/browse')).toBe(false);

    expect(isGooglevideoUrl('https://rr1---sn-abc.googlevideo.com/videoplayback?id=1')).toBe(true);
    expect(isGooglevideoUrl('https://googlevideo.com.evil.com/videoplayback')).toBe(false);
  });

  it('builds encoded proxy URLs and rewrites googlevideo URLs for Shaka', () => {
    const yt = 'https://music.youtube.com/youtubei/v1/player?prettyPrint=false';
    expect(proxyYtUrl(yt)).toBe(`https://proxy.example.com/api/proxy/yt?url=${encodeURIComponent(yt)}`);

    const media = 'https://rr2---sn-xyz.googlevideo.com/videoplayback?c=VISIONOS';
    expect(proxyMediaUrl(media)).toBe(`https://proxy.example.com/api/proxy/media?url=${encodeURIComponent(media)}`);
    expect(rewriteMediaUrl(media)).toBe(proxyMediaUrl(media));
    expect(rewriteMediaUrl('https://example.com/other')).toBe('https://example.com/other');

    const lyric = 'https://lrclib.net/api/get?id=1';
    expect(proxyHttpUrl(lyric)).toBe(`https://proxy.example.com/api/proxy/http?url=${encodeURIComponent(lyric)}`);
  });

  it('stores and clears optional extensionless credentials in localStorage', () => {
    setYtSessionCookie('  SAPISID=abc  ');
    expect(getYtSessionCookie()).toBe('SAPISID=abc');
    setYtSessionCookie(null);
    expect(getYtSessionCookie()).toBeNull();

    setSpDc('spdc-val');
    expect(getSpDc()).toBe('spdc-val');
    setSpDc('');
    expect(getSpDc()).toBeNull();

    setDiscordToken('disc-tok');
    expect(getDiscordToken()).toBe('disc-tok');
    setDiscordToken(null);
    expect(getDiscordToken()).toBeNull();
  });

  it('encodes UTF-8 DASH manifests without throwing on non-Latin1 characters', () => {
    const manifest = '<MPD><Label>日本語テスト 🎵</Label></MPD>';
    const encoded = encodeBase64Utf8(manifest);
    const decoded = new TextDecoder().decode(Uint8Array.from(atob(encoded), (c) => c.charCodeAt(0)));
    expect(decoded).toBe(manifest);
  });

  it('skips media proxy request filter when disabled for SABR', () => {
    let filterFn: ((type: number, req: { uris: string[] }) => void) | null = null;
    const fakePlayer = {
      getNetworkingEngine: () => ({
        registerRequestFilter: (fn: (type: number, req: { uris: string[] }) => void) => {
          filterFn = fn;
        },
      }),
    };
    registerMediaProxyFilter(fakePlayer as never);
    const media = 'https://rr2---sn-xyz.googlevideo.com/videoplayback?c=WEB_REMIX';

    setMediaProxyEnabled(fakePlayer as never, false);
    const sabrReq = { uris: [media] };
    filterFn!(0, sabrReq);
    expect(sabrReq.uris[0]).toBe(media);

    setMediaProxyEnabled(fakePlayer as never, true);
    const directReq = { uris: [media] };
    filterFn!(0, directReq);
    expect(directReq.uris[0]).toBe(proxyMediaUrl(media));
  });

  it('validates SAPISID presence in extensionless proxy YouTube auth snapshot', () => {
    setYtSessionCookie('SID=only_sid; HSID=abc');
    const missing = ytAuthSnapshot();
    expect(missing.signedIn).toBe(false);
    expect(missing.problem).toContain('SAPISID');

    setYtSessionCookie('SID=1; SAPISID=valid_secret');
    const valid = ytAuthSnapshot();
    expect(valid.signedIn).toBe(true);
    expect(valid.active?.id).toBe('proxy');
  });
});
