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
import { rewriteMediaUrl } from '@/playback/youtube/shakaHelpers';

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
});
