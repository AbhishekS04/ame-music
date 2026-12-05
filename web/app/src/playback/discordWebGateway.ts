import type { DiscordNowPlaying, DiscordPresenceOptions, DiscordState } from '@ame/shared/bridge';
import { getDiscordToken, setDiscordToken } from '@/extension/transport';

const GATEWAY_URL = 'wss://gateway.discord.gg/?v=10&encoding=json';
const ACTIVITY_TYPE_MAP: Record<DiscordPresenceOptions['activityType'], number> = {
  playing: 0,
  listening: 2,
  watching: 3,
  competing: 5,
};

let ws: WebSocket | null = null;
let heartbeatTimer: ReturnType<typeof setInterval> | null = null;
let seq: number | null = null;
let enabled = true;
let gatewayStatus: DiscordState['gateway'] = 'off';
let user: DiscordState['user'] = null;
let problem: string | null = null;
const listeners = new Set<(state: DiscordState) => void>();

export function getWebDiscordState(): DiscordState {
  const connected = Boolean(getDiscordToken());
  return {
    available: true,
    connected,
    enabled: connected && enabled,
    user,
    gateway: connected ? gatewayStatus : 'off',
    problem,
  };
}

function notify() {
  const s = getWebDiscordState();
  listeners.forEach((l) => l(s));
}

export function subscribeWebDiscord(listener: (state: DiscordState) => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function stopSocket() {
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer);
    heartbeatTimer = null;
  }
  if (ws) {
    ws.onopen = ws.onmessage = ws.onerror = ws.onclose = null;
    ws.close();
    ws = null;
  }
  seq = null;
  gatewayStatus = 'off';
}

function ensureSocket(): void {
  const token = getDiscordToken();
  if (!token || !enabled) {
    stopSocket();
    notify();
    return;
  }
  if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return;

  stopSocket();
  gatewayStatus = 'connecting';
  problem = null;
  notify();

  const socket = new WebSocket(GATEWAY_URL);
  ws = socket;

  socket.onmessage = (event) => {
    try {
      const payload = JSON.parse(String(event.data)) as { op: number; s?: number | null; t?: string | null; d?: any };
      if (payload.s != null) seq = payload.s;

      if (payload.op === 10 && payload.d?.heartbeat_interval) {
        if (heartbeatTimer) clearInterval(heartbeatTimer);
        const interval = Number(payload.d.heartbeat_interval);
        heartbeatTimer = setInterval(() => {
          if (socket.readyState === WebSocket.OPEN) {
            socket.send(JSON.stringify({ op: 1, d: seq }));
          }
        }, interval);
        socket.send(
          JSON.stringify({
            op: 2,
            d: {
              token,
              properties: { os: 'Linux', browser: 'Chrome', device: '' },
            },
          }),
        );
      } else if (payload.op === 0 && payload.t === 'READY' && payload.d?.user) {
        const u = payload.d.user as { id: string; username: string; global_name?: string; avatar?: string };
        user = {
          name: u.global_name || u.username,
          username: u.username,
          avatarUrl: u.avatar ? `https://cdn.discordapp.com/avatars/${u.id}/${u.avatar}.png?size=128` : null,
        };
        gatewayStatus = 'ready';
        problem = null;
        notify();
      }
    } catch {
      // ignore malformed gateway frames
    }
  };

  socket.onerror = () => {
    gatewayStatus = 'error';
    problem = 'Discord gateway connection failed';
    notify();
  };

  socket.onclose = (ev) => {
    if (heartbeatTimer) {
      clearInterval(heartbeatTimer);
      heartbeatTimer = null;
    }
    if (ws === socket) ws = null;
    if (ev.code === 4004) {
      gatewayStatus = 'error';
      problem = 'Invalid Discord token';
      user = null;
    } else if (gatewayStatus !== 'error') {
      gatewayStatus = 'off';
    }
    notify();
  };
}

export function setWebDiscordToken(token: string | null): DiscordState {
  setDiscordToken(token);
  user = null;
  problem = null;
  stopSocket();
  if (token) ensureSocket();
  else notify();
  return getWebDiscordState();
}

export function setWebDiscordEnabled(on: boolean): DiscordState {
  enabled = on;
  if (!on) stopSocket();
  else ensureSocket();
  notify();
  return getWebDiscordState();
}

export function pushWebDiscordPresence(track: DiscordNowPlaying | null, options: DiscordPresenceOptions): void {
  if (!getDiscordToken() || !enabled) return;
  ensureSocket();
  if (!ws || ws.readyState !== WebSocket.OPEN) return;

  const activities = track
    ? [
        {
          name: options.activityName.trim() || 'Ame',
          type: ACTIVITY_TYPE_MAP[options.activityType] ?? 2,
          details: options.useDetails ? track.title : track.artist,
          state: options.useDetails ? track.artist : track.title,
          timestamps: {
            start: Date.now() - Math.max(0, track.positionMs),
            ...(track.durationMs > 0 && {
              end: Date.now() + Math.max(0, track.durationMs - track.positionMs) / (track.playbackRate || 1),
            }),
          },
          assets: {
            ...(track.artworkUrl && { large_image: track.artworkUrl }),
            ...(track.album && { large_text: track.album }),
          },
        },
      ]
    : [];

  ws.send(
    JSON.stringify({
      op: 3,
      d: {
        since: 0,
        activities,
        status: options.status,
        afk: false,
      },
    }),
  );
}
