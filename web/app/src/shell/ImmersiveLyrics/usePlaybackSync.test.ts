// @vitest-environment happy-dom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { line, type LyricLine } from '@/lyrics/model';

const mockAudio = document.createElement('audio');
let mockTimeSec = 0;
let mockPaused = true;

Object.defineProperty(mockAudio, 'currentTime', {
  get: () => mockTimeSec,
  set: (v: number) => {
    mockTimeSec = v;
  },
  configurable: true,
});

Object.defineProperty(mockAudio, 'paused', {
  get: () => mockPaused,
  configurable: true,
});

vi.mock('@/state/player', () => ({
  getAudio: () => mockAudio,
  getPlayhead: () => ({ sec: mockTimeSec, paused: mockPaused }),
  usePlayer: (selector: (s: { deck: number; mixing: boolean; nowPlaying: { videoId: string } | null }) => unknown) =>
    selector({ deck: 0, mixing: false, nowPlaying: { videoId: 'track-1' } }),
}));

import { usePlaybackSync, type PlaybackSyncState } from './usePlaybackSync';

const LINES: LyricLine[] = [
  line(1000, 'First line', {
    words: [
      { text: 'First', startMs: 1000, endMs: 1400, syllables: [] },
      { text: 'line', startMs: 1500, endMs: 2200, syllables: [] },
    ],
  }),
  line(4000, 'Second line'),
  line(8000, 'Third line'),
];

function mountSync(lines: LyricLine[], synced: boolean) {
  let latest: PlaybackSyncState = { activeLineIndex: -1, activeWordIndex: -1, timeMs: 0 };
  function Harness() {
    latest = usePlaybackSync(lines, synced);
    return null;
  }
  const container = document.createElement('div');
  const root: Root = createRoot(container);
  act(() => {
    root.render(createElement(Harness));
  });
  return {
    get current() {
      return latest;
    },
    unmount: () => {
      act(() => root.unmount());
    },
  };
}

describe('usePlaybackSync', () => {
  beforeEach(() => {
    (globalThis as Record<string, unknown>).IS_REACT_ACT_ENVIRONMENT = true;
    mockTimeSec = 0;
    mockPaused = true;
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('initializes at the current audio position and updates immediately on seek', () => {
    mockTimeSec = 1.6;
    const hook = mountSync(LINES, true);

    expect(hook.current.activeLineIndex).toBe(0);
    expect(hook.current.activeWordIndex).toBe(1);

    act(() => {
      mockTimeSec = 8.5;
      mockAudio.dispatchEvent(new Event('seeked'));
    });

    expect(hook.current.activeLineIndex).toBe(2);
    expect(hook.current.activeWordIndex).toBe(-1);

    act(() => {
      mockTimeSec = 0.2;
      mockAudio.dispatchEvent(new Event('seeked'));
    });

    expect(hook.current.activeLineIndex).toBe(-1);
    expect(hook.current.activeWordIndex).toBe(-1);

    hook.unmount();
  });

  it('returns -1 indices when lyrics are unsynced or empty', () => {
    mockTimeSec = 5;
    const hook = mountSync(LINES, false);
    expect(hook.current.activeLineIndex).toBe(-1);
    expect(hook.current.activeWordIndex).toBe(-1);
    hook.unmount();
  });
});
