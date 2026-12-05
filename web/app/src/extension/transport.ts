import { config } from '@/config';
import { getBridge } from './bridge';

const YT_COOKIE_KEY = 'ame:yt-cookie';
const SP_DC_KEY = 'ame:sp-dc';
const DISCORD_TOKEN_KEY = 'ame:discord-token';

/** Base URL of the backend proxy (empty when neither VITE_PROXY_URL nor VITE_PARTY_SERVER_URL is set). */
export function getProxyBase(): string {
  return config.proxyUrl;
}

export function hasProxy(): boolean {
  return getProxyBase().length > 0;
}

export function isExtensionActive(): boolean {
  return getBridge() !== null;
}

export function proxyYtUrl(targetUrl: string): string {
  return `${getProxyBase()}/api/proxy/yt?url=${encodeURIComponent(targetUrl)}`;
}

export function proxyMediaUrl(targetUrl: string): string {
  return `${getProxyBase()}/api/proxy/media?url=${encodeURIComponent(targetUrl)}`;
}

export function proxyHttpUrl(targetUrl: string): string {
  return `${getProxyBase()}/api/proxy/http?url=${encodeURIComponent(targetUrl)}`;
}

export function isGooglevideoUrl(url: string): boolean {
  try {
    return new URL(url).hostname.endsWith('.googlevideo.com');
  } catch {
    return false;
  }
}

export function isYouTubeProxyableUrl(url: string): boolean {
  try {
    const u = new URL(url);
    return (
      u.hostname === 'www.youtube.com' ||
      u.hostname === 'music.youtube.com' ||
      u.hostname === 's.youtube.com'
    );
  } catch {
    return false;
  }
}

function readStorage(key: string): string | null {
  try {
    const val = localStorage.getItem(key)?.trim();
    return val ? val : null;
  } catch {
    return null;
  }
}

function writeStorage(key: string, value: string | null): void {
  try {
    const trimmed = value?.trim();
    if (trimmed) localStorage.setItem(key, trimmed);
    else localStorage.removeItem(key);
  } catch {
    // ignore storage errors
  }
}

export function getYtSessionCookie(): string | null {
  return readStorage(YT_COOKIE_KEY);
}

export function hasSapisidCookie(cookie: string): boolean {
  return cookie.split(';').some((part) => {
    const eq = part.indexOf('=');
    if (eq === -1) return false;
    const name = part.slice(0, eq).trim();
    const val = part.slice(eq + 1).trim();
    return Boolean(val) && (name === 'SAPISID' || name === '__Secure-3PAPISID' || name === '__Secure-1PAPISID');
  });
}

export function setYtSessionCookie(cookie: string | null): void {
  writeStorage(YT_COOKIE_KEY, cookie);
}

export function getSpDc(): string | null {
  return readStorage(SP_DC_KEY);
}

export function setSpDc(spDc: string | null): void {
  writeStorage(SP_DC_KEY, spDc);
}

export function getDiscordToken(): string | null {
  return readStorage(DISCORD_TOKEN_KEY);
}

export function setDiscordToken(token: string | null): void {
  writeStorage(DISCORD_TOKEN_KEY, token);
}
