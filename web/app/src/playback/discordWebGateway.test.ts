// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { DiscordNowPlaying, DiscordPresenceOptions } from '@ame/shared/bridge';
import { pushWebDiscordPresence, setWebDiscordToken } from './discordWebGateway';

class MockWebSocket {
  static readonly CONNECTING = 0;
  static readonly OPEN = 1;
  static readonly CLOSING = 2;
  static readonly CLOSED = 3;
  static instances: MockWebSocket[] = [];

  readyState = MockWebSocket.CONNECTING;
  sent: string[] = [];
  onopen: (() => void) | null = null;
  onmessage: ((ev: { data: string }) => void) | null = null;
  onerror: (() => void) | null = null;
  onclose: ((ev: { code: number }) => void) | null = null;

  constructor(public url: string) {
    MockWebSocket.instances.push(this);
  }

  send(data: string) {
    this.sent.push(data);
  }

  close() {
    this.readyState = MockWebSocket.CLOSED;
  }
}

const OPTIONS: DiscordPresenceOptions = {
  activityType: 'listening',
  status: 'online',
  useDetails: false,
  activityName: 'Ame',
  button1Text: '',
  button1Visible: false,
  button2Text: '',
  button2Visible: false,
};

const TRACK: DiscordNowPlaying = {
  videoId: 'dQw4w9WgXcQ',
  title: 'Song Title',
  artist: 'Artist Name',
  album: 'Album Name',
  artworkUrl: 'https://example.com/art.jpg',
  positionMs: 12_345,
  durationMs: 200_000,
  playbackRate: 1,
};

describe('discordWebGateway', () => {
  beforeEach(() => {
    localStorage.clear();
    MockWebSocket.instances = [];
    vi.stubGlobal('WebSocket', MockWebSocket);
  });

  afterEach(() => {
    setWebDiscordToken(null);
    vi.unstubAllGlobals();
  });

  it('queues presence pushed while connecting and sends it on READY with proper fields', () => {
    setWebDiscordToken('fake-token');
    const sock = MockWebSocket.instances[0]!;
    expect(sock).toBeDefined();

    // Pushed before READY
    pushWebDiscordPresence(TRACK, OPTIONS);
    expect(sock.sent).toHaveLength(0);

    // Simulate OPEN + HELLO + READY
    sock.readyState = MockWebSocket.OPEN;
    sock.onmessage?.({ data: JSON.stringify({ op: 10, d: { heartbeat_interval: 45_000 } }) });
    // IDENTIFY was sent
    expect(JSON.parse(sock.sent[0]!).op).toBe(2);

    sock.onmessage?.({
      data: JSON.stringify({
        op: 0,
        t: 'READY',
        s: 1,
        d: { user: { id: '1', username: 'tester', global_name: 'Tester' } },
      }),
    });

    // Queued op 3 presence should now be sent
    const presenceFrame = sock.sent.map((s) => JSON.parse(s)).find((f) => f.op === 3);
    expect(presenceFrame).toBeDefined();
    const activity = presenceFrame.d.activities[0];
    expect(activity.details).toBe('Song Title');
    expect(activity.state).toBe('Artist Name');
    expect(activity.status_display_type).toBe(1);
    expect(Number.isInteger(activity.timestamps.start)).toBe(true);
    expect(Number.isInteger(activity.timestamps.end)).toBe(true);
  });

  it('reconnects on transient close and stops on fatal 4004 close', () => {
    vi.useFakeTimers();
    try {
      setWebDiscordToken('fake-token');
      const first = MockWebSocket.instances[0]!;
      expect(first).toBeDefined();

      // Transient close (1006) should schedule a reconnect
      first.onclose?.({ code: 1006 });
      vi.advanceTimersByTime(3_000);
      expect(MockWebSocket.instances.length).toBeGreaterThanOrEqual(2);

      // Fatal 4004 should not schedule another reconnect
      const countBeforeFatal = MockWebSocket.instances.length;
      const latest = MockWebSocket.instances[countBeforeFatal - 1]!;
      latest.onclose?.({ code: 4004 });
      vi.advanceTimersByTime(60_000);
      expect(MockWebSocket.instances).toHaveLength(countBeforeFatal);
    } finally {
      vi.useRealTimers();
    }
  });
});
