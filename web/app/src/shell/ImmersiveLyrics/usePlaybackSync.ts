import { useCallback, useEffect, useRef, useState } from 'react';
import { LyricClock } from '@/lyrics/clock';
import type { LyricLine } from '@/lyrics/model';
import { getAudio, getPlayhead, usePlayer } from '@/state/player';
import { findActiveLineIndex, findActiveWordIndex } from './lyricTimeline';

export interface PlaybackSyncState {
  activeLineIndex: number;
  activeWordIndex: number;
  /** Latest playhead time in milliseconds (updated synchronously on line/word transitions). */
  timeMs: number;
}

/**
 * Synchronizes lyric line and word indices against the single source-of-truth
 * playback engine (`getAudio()` / `getPlayhead()`) via `LyricClock`.
 *
 * Performance: runs rAF only while actively playing and only triggers React
 * re-renders when `activeLineIndex` or `activeWordIndex` actually changes.
 */
export function usePlaybackSync(lines: readonly LyricLine[], synced: boolean): PlaybackSyncState {
  const deck = usePlayer((s) => s.deck);
  const mixing = usePlayer((s) => s.mixing);
  const videoId = usePlayer((s) => s.nowPlaying?.videoId ?? null);

  const [state, setState] = useState<PlaybackSyncState>({
    activeLineIndex: -1,
    activeWordIndex: -1,
    timeMs: 0,
  });

  const lastLineRef = useRef(-2);
  const lastWordRef = useRef(-2);
  const linesRef = useRef(lines);
  linesRef.current = lines;

  const commitAt = useCallback((ms: number) => {
    const currentLines = linesRef.current;
    const lineIdx = findActiveLineIndex(currentLines, ms);
    const activeLine = lineIdx >= 0 ? currentLines[lineIdx] : null;
    const wordIdx = findActiveWordIndex(activeLine, ms);

    if (lineIdx !== lastLineRef.current || wordIdx !== lastWordRef.current) {
      lastLineRef.current = lineIdx;
      lastWordRef.current = wordIdx;
      setState({ activeLineIndex: lineIdx, activeWordIndex: wordIdx, timeMs: ms });
    }
  }, []);

  // Reset indices immediately when track or lyrics change.
  useEffect(() => {
    lastLineRef.current = -2;
    lastWordRef.current = -2;
    if (!synced || lines.length === 0) {
      setState({ activeLineIndex: -1, activeWordIndex: -1, timeMs: 0 });
      return;
    }
    const sec = mixing ? getPlayhead()?.sec : getAudio()?.currentTime;
    commitAt(Math.max(0, Math.trunc((sec ?? 0) * 1000)));
  }, [lines, synced, videoId, mixing, commitAt]);

  useEffect(() => {
    if (!synced || lines.length === 0) return;

    const audio = getAudio();
    if (!audio && !mixing) return;

    if (mixing) {
      const startSec = getPlayhead()?.sec ?? audio?.currentTime ?? 0;
      const clock = new LyricClock(startSec * 1000);
      let discontinuity = 0;
      let lastSec = startSec;
      let rafId = 0;

      const tick = () => {
        if (document.hidden) {
          rafId = 0;
          return;
        }
        const now = performance.now();
        const playhead = getPlayhead();
        const sec = playhead?.sec ?? lastSec;
        if (sec < lastSec - 0.15 || sec > lastSec + 1) discontinuity++;
        lastSec = sec;
        const ms = clock.frame(now, Math.trunc(sec * 1000), now, discontinuity);
        commitAt(ms);
        if (!playhead?.paused) {
          rafId = requestAnimationFrame(tick);
        } else {
          rafId = 0;
        }
      };

      const onVisibility = () => {
        if (!document.hidden && !rafId) {
          clock.restart();
          rafId = requestAnimationFrame(tick);
        }
      };

      document.addEventListener('visibilitychange', onVisibility);
      rafId = requestAnimationFrame(tick);
      return () => {
        if (rafId) cancelAnimationFrame(rafId);
        document.removeEventListener('visibilitychange', onVisibility);
      };
    }

    if (!audio) return;

    const clock = new LyricClock(audio.currentTime * 1000);
    let discontinuity = 0;
    let rafId = 0;

    const tick = () => {
      if (document.hidden || audio.paused) {
        rafId = 0;
        return;
      }
      const now = performance.now();
      const ms = clock.frame(now, Math.trunc(audio.currentTime * 1000), now, discontinuity);
      commitAt(ms);
      rafId = requestAnimationFrame(tick);
    };

    const hold = () => {
      if (rafId) {
        cancelAnimationFrame(rafId);
        rafId = 0;
      }
      const ms = Math.trunc(audio.currentTime * 1000);
      clock.hold(ms, performance.now());
      commitAt(ms);
    };

    const resume = () => {
      if (rafId) cancelAnimationFrame(rafId);
      clock.restart();
      if (!document.hidden) rafId = requestAnimationFrame(tick);
    };

    const onSeeking = () => {
      discontinuity++;
      const ms = Math.trunc(audio.currentTime * 1000);
      if (audio.paused) {
        clock.hold(ms, performance.now());
      }
      commitAt(ms);
    };

    const onRateChange = () => {
      discontinuity++;
      clock.restart();
    };

    const onVisibility = () => {
      if (!document.hidden && !audio.paused) {
        resume();
      }
    };

    audio.addEventListener('seeking', onSeeking);
    audio.addEventListener('seeked', onSeeking);
    audio.addEventListener('pause', hold);
    audio.addEventListener('play', resume);
    audio.addEventListener('ratechange', onRateChange);
    document.addEventListener('visibilitychange', onVisibility);

    if (audio.paused) hold();
    else resume();

    return () => {
      if (rafId) cancelAnimationFrame(rafId);
      audio.removeEventListener('seeking', onSeeking);
      audio.removeEventListener('seeked', onSeeking);
      audio.removeEventListener('pause', hold);
      audio.removeEventListener('play', resume);
      audio.removeEventListener('ratechange', onRateChange);
      document.removeEventListener('visibilitychange', onVisibility);
    };
  }, [deck, videoId, lines, synced, mixing, commitAt]);

  return state;
}
