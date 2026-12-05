// Ported from googlevideo's sabr-shaka-example (src/helpers.ts),
// https://github.com/LuanRT/googlevideo, MIT License, Copyright (c) LuanRT.
// The ytc-bridge proxy helpers are dropped: Ame's extension supplies
// headers through declarativeNetRequest rules instead.

import shaka from 'shaka-player/dist/shaka-player.compiled';
import { hasProxy, isExtensionActive, isGooglevideoUrl, proxyMediaUrl } from '@/extension/transport';

const mediaProxyDisabled = new WeakSet<shaka.Player>();

export function setMediaProxyEnabled(player: shaka.Player, enabled: boolean): void {
  if (enabled) mediaProxyDisabled.delete(player);
  else mediaProxyDisabled.add(player);
}

export function encodeBase64Utf8(text: string): string {
  const bytes = new TextEncoder().encode(text);
  let binary = '';
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]!);
  return btoa(binary);
}

export function rewriteMediaUrl(uri: string): string {
  if (!isExtensionActive() && hasProxy() && isGooglevideoUrl(uri)) {
    return proxyMediaUrl(uri);
  }
  return uri;
}

export function registerMediaProxyFilter(player: shaka.Player): void {
  const networking = player.getNetworkingEngine();
  if (!networking) return;
  networking.registerRequestFilter((_type, request) => {
    if (!mediaProxyDisabled.has(player) && !isExtensionActive() && hasProxy()) {
      request.uris = request.uris.map(rewriteMediaUrl);
    }
  });
}

export function asMap<K, V>(object: Record<string, V>): Map<K, V> {
  const map = new Map<K, V>();
  for (const key of Object.keys(object)) {
    map.set(key as K, object[key] as V);
  }
  return map;
}

export function createRecoverableError(message: string, info?: Record<string, unknown> | object) {
  return new shaka.util.Error(
    shaka.util.Error.Severity.RECOVERABLE,
    shaka.util.Error.Category.NETWORK,
    shaka.util.Error.Code.HTTP_ERROR,
    message,
    { info },
  );
}

export function headersToGenericObject(headers: Headers): Record<string, string> {
  const headersObj: Record<string, string> = {};
  headers.forEach((value, key) => {
    // Since Edge incorrectly returns the header with a leading new line
    // character ('\n'), we trim the header here.
    headersObj[key.trim()] = value;
  });
  return headersObj;
}

export function makeResponse(
  headers: Record<string, string>,
  data: BufferSource,
  status: number,
  uri: string,
  responseURL: string,
  request: shaka.extern.Request,
  requestType: shaka.net.NetworkingEngine.RequestType,
): shaka.extern.Response & { originalRequest: shaka.extern.Request } {
  if (status >= 200 && status <= 299 && status !== 202) {
    return {
      uri: responseURL || uri,
      originalUri: uri,
      data,
      status,
      headers,
      originalRequest: request,
      fromCache: !!headers['x-shaka-from-cache'],
    };
  }

  let responseText: string | null = null;
  try {
    responseText = shaka.util.StringUtils.fromBytesAutoDetect(data);
  } catch {
    /* no-op */
  }

  const severity =
    status === 401 || status === 403 ? shaka.util.Error.Severity.CRITICAL : shaka.util.Error.Severity.RECOVERABLE;

  throw new shaka.util.Error(
    severity,
    shaka.util.Error.Category.NETWORK,
    shaka.util.Error.Code.BAD_HTTP_STATUS,
    uri,
    status,
    responseText,
    headers,
    requestType,
    responseURL || uri,
  );
}
