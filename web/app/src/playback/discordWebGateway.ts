import type { DiscordNowPlaying, DiscordPresenceOptions, DiscordState } from '@ame/shared/bridge';
import { getDiscordToken, setDiscordToken } from '@/extension/transport';

const GATEWAY_URL = 'wss://gateway.discord.gg/?v=10&encoding=json';
const CONNECT_TIMEOUT_MS = 15_000;
const INITIAL_BACKOFF_MS = 1_500;
const MAX_BACKOFF_MS = 30_000;
const FATAL_CLOSE_CODES = new Set([4004, 4010, 4011, 4012, 4013, 4014]);
const ACTIVITY_TYPE_MAP: Record<DiscordPresenceOptions['activityType'], number> = {
  playing: 0,
  listening: 2,
  watching: 3,
  competing: 5,
};

let ws: WebSocket | null = null;
let heartbeatTimer: ReturnType<typeof setInterval> | null = null;
let connectTimer: ReturnType<typeof setTimeout> | null = null;
let reconnectTimer: ReturnType<typeof setTimeout> | null = null;
let awaitingHeartbeatAck = false;
let backoffMs = INITIAL_BACKOFF_MS;
let seq: number | null = null;
let enabled = true;
let gatewayStatus: DiscordState['gateway'] = 'off';
let user: DiscordState['user'] = null;
let problem: string | null = null;
let pendingPresence: { track: DiscordNowPlaying | null; options: DiscordPresenceOptions } | null = null;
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
  for (const listener of listeners) {
    try {
      listener(s);
    } catch {
      // isolate subscriber errors
    }
  }
}

export function subscribeWebDiscord(listener: (state: DiscordState) => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function clearTimers() {
  if (heartbeatTimer) {
    clearInterval(heartbeatTimer);
    heartbeatTimer = null;
  }
  if (connectTimer) {
    clearTimeout(connectTimer);
    connectTimer = null;
  }
  if (reconnectTimer) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  awaitingHeartbeatAck = false;
}

function stopSocket() {
  clearTimers();
  if (ws) {
    ws.onopen = ws.onmessage = ws.onerror = ws.onclose = null;
    try {
      ws.close();
    } catch {
      // ignore close errors
    }
    ws = null;
  }
  seq = null;
  gatewayStatus = 'off';
}

function scheduleReconnect() {
  if (reconnectTimer || !getDiscordToken() || !enabled) return;
  const jitter = Math.random() * 0.4 * backoffMs;
  const delay = Math.round(backoffMs + jitter);
  backoffMs = Math.min(backoffMs * 2, MAX_BACKOFF_MS);
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null;
    ensureSocket();
  }, delay);
}

function sendFrame(socket: WebSocket, payload: unknown): boolean {
  if (socket.readyState !== WebSocket.OPEN) return false;
  try {
    socket.send(JSON.stringify(payload));
    return true;
  } catch {
    return false;
  }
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

  let socket: WebSocket;
  try {
    socket = new WebSocket(GATEWAY_URL);
  } catch {
    gatewayStatus = 'error';
    problem = 'Discord gateway connection failed';
    notify();
    scheduleReconnect();
    return;
  }
  ws = socket;

  connectTimer = setTimeout(() => {
    connectTimer = null;
    if (ws !== socket || socket.readyState === WebSocket.OPEN) return;
    gatewayStatus = 'error';
    problem = 'Discord gateway connection timed out';
    try {
      socket.close();
    } catch {
      // ignore
    }
    notify();
    scheduleReconnect();
  }, CONNECT_TIMEOUT_MS);

  socket.onmessage = (event) => {
    if (ws !== socket) return;
    try {
      const payload = JSON.parse(String(event.data)) as { op: number; s?: number | null; t?: string | null; d?: any };
      if (payload.s != null) seq = payload.s;

      if (payload.op === 10 && payload.d?.heartbeat_interval) {
        if (connectTimer) {
          clearTimeout(connectTimer);
          connectTimer = null;
        }
        if (heartbeatTimer) clearInterval(heartbeatTimer);
        awaitingHeartbeatAck = false;
        const interval = Math.max(5_000, Number(payload.d.heartbeat_interval));
        heartbeatTimer = setInterval(() => {
          if (ws !== socket || socket.readyState !== WebSocket.OPEN) return;
          if (awaitingHeartbeatAck) {
            // Zombie connection: no ACK received since previous heartbeat.
            try {
              socket.close(4000, 'heartbeat ack timeout');
            } catch {
              // ignore
            }
            return;
          }
          awaitingHeartbeatAck = true;
          sendFrame(socket, { op: 1, d: seq });
        }, interval);
        sendFrame(socket, {
          op: 2,
          d: {
            token,
            properties: { os: 'Linux', browser: 'Chrome', device: '' },
          },
        });
      } else if (payload.op === 11) {
        awaitingHeartbeatAck = false;
      } else if (payload.op === 1) {
        sendFrame(socket, { op: 1, d: seq });
      } else if (payload.op === 7 || payload.op === 9) {
        if (payload.op === 9) seq = null;
        try {
          socket.close(4000, payload.op === 7 ? 'gateway reconnect' : 'invalid session');
        } catch {
          // ignore
        }
      } else if (payload.op === 0 && payload.t === 'READY' && payload.d?.user) {
        const u = payload.d.user as { id: string; username: string; global_name?: string; avatar?: string };
        user = {
          name: u.global_name || u.username,
          username: u.username,
          avatarUrl: u.avatar ? `https://cdn.discordapp.com/avatars/${u.id}/${u.avatar}.png?size=128` : null,
        };
        gatewayStatus = 'ready';
        problem = null;
        backoffMs = INITIAL_BACKOFF_MS;
        notify();
        if (pendingPresence) {
          const queued = pendingPresence;
          pendingPresence = null;
          sendPresence(socket, queued.track, queued.options);
        }
      }
    } catch {
      // ignore malformed gateway frames
    }
  };

  socket.onerror = () => {
    if (ws !== socket) return;
    gatewayStatus = 'error';
    problem = 'Discord gateway connection failed';
    notify();
  };

  socket.onclose = (ev) => {
    if (ws !== socket) return;
    clearTimers();
    ws = null;
    if (FATAL_CLOSE_CODES.has(ev.code)) {
      gatewayStatus = 'error';
      problem = ev.code === 4004 ? 'Invalid Discord token' : `Discord gateway closed (${ev.code})`;
      user = null;
      notify();
      return;
    }
    if (gatewayStatus !== 'error') {
      gatewayStatus = 'off';
    }
    notify();
    scheduleReconnect();
  };
}

export function setWebDiscordToken(token: string | null): DiscordState {
  setDiscordToken(token);
  user = null;
  problem = null;
  pendingPresence = null;
  backoffMs = INITIAL_BACKOFF_MS;
  stopSocket();
  if (token) ensureSocket();
  else notify();
  return getWebDiscordState();
}

export function setWebDiscordEnabled(on: boolean): DiscordState {
  enabled = on;
  if (!on) {
    pendingPresence = null;
    stopSocket();
  } else {
    ensureSocket();
  }
  notify();
  return getWebDiscordState();
}

function sendPresence(socket: WebSocket, track: DiscordNowPlaying | null, options: DiscordPresenceOptions): void {
  const now = Date.now();
  const rate = track && track.playbackRate > 0 ? track.playbackRate : 1;
  const activities = track
    ? [
        {
          name: options.activityName.trim() || 'Ame',
          type: ACTIVITY_TYPE_MAP[options.activityType] ?? 2,
          details: rate !== 1 ? `${track.title} [${rate.toFixed(2)}x]` : track.title,
          state: track.artist,
          status_display_type: options.useDetails ? 2 : 1,
          timestamps: {
            start: Math.round(now - Math.max(0, track.positionMs) / rate),
            ...(track.durationMs > 0 && {
              end: Math.round(now + Math.max(0, track.durationMs - track.positionMs) / rate),
            }),
          },
          assets: {
            ...(track.artworkUrl && { large_image: track.artworkUrl }),
            ...(track.album && { large_text: track.album }),
          },
        },
      ]
    : [];

  sendFrame(socket, {
    op: 3,
    d: {
      since: 0,
      activities,
      status: options.status,
      afk: false,
    },
  });
}

export function pushWebDiscordPresence(track: DiscordNowPlaying | null, options: DiscordPresenceOptions): void {
  if (!getDiscordToken() || !enabled) return;
  ensureSocket();
  if (!ws || ws.readyState !== WebSocket.OPEN || gatewayStatus !== 'ready') {
    pendingPresence = { track, options };
    return;
  }
  pendingPresence = null;
  sendPresence(ws, track, options);
}
