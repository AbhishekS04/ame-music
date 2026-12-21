import { endMs, isGap, type LyricLine, type LyricWord } from '@/lyrics/model';

export interface LyricContextWindow {
  prev2: LyricLine | null;
  prev1: LyricLine | null;
  current: LyricLine | null;
  next1: LyricLine | null;
  next2: LyricLine | null;
  activeIndex: number;
}

/**
 * Binary-searches [lines] for the active line at [timeMs].
 * Returns `-1` when [lines] is empty or [timeMs] precedes the first line.
 * When multiple lines share the exact same [timeMs], prefers the last non-gap
 * line at or before [timeMs] so simultaneous/repeated timestamps resolve deterministically.
 */
export function findActiveLineIndex(lines: readonly LyricLine[], timeMs: number): number {
  if (lines.length === 0 || !Number.isFinite(timeMs)) return -1;
  if (timeMs < lines[0]!.timeMs) return -1;

  let low = 0;
  let high = lines.length - 1;
  let match = 0;

  while (low <= high) {
    const mid = (low + high) >>> 1;
    const midTime = lines[mid]!.timeMs;
    if (midTime <= timeMs) {
      match = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }

  return match;
}

/**
 * Binary-searches [line.words] for the active word at [timeMs].
 * Returns `-1` when the line has no word timestamps or [timeMs] is before the first word.
 * If [timeMs] falls in a brief gap between two words of the same line, returns the
 * most recently started word so emphasis does not flicker off mid-phrase.
 */
export function findActiveWordIndex(line: LyricLine | null | undefined, timeMs: number): number {
  if (!line || line.words.length === 0 || !Number.isFinite(timeMs)) return -1;
  const words = line.words;
  if (timeMs < words[0]!.startMs) return -1;

  let low = 0;
  let high = words.length - 1;
  let match = 0;

  while (low <= high) {
    const mid = (low + high) >>> 1;
    if (words[mid]!.startMs <= timeMs) {
      match = mid;
      low = mid + 1;
    } else {
      high = mid - 1;
    }
  }

  return match;
}

/**
 * Returns the 5-line contextual window centered on [activeIndex].
 * When [activeIndex] is `-1` (intro before first lyric), `current` is `null`
 * and `next1`/`next2` preview the opening lines.
 */
export function getContextWindow(lines: readonly LyricLine[], activeIndex: number): LyricContextWindow {
  if (lines.length === 0) {
    return { prev2: null, prev1: null, current: null, next1: null, next2: null, activeIndex: -1 };
  }
  if (activeIndex < 0) {
    return {
      prev2: null,
      prev1: null,
      current: null,
      next1: lines[0] ?? null,
      next2: lines[1] ?? null,
      activeIndex: -1,
    };
  }
  const idx = Math.min(activeIndex, lines.length - 1);
  return {
    prev2: lines[idx - 2] ?? null,
    prev1: lines[idx - 1] ?? null,
    current: lines[idx] ?? null,
    next1: lines[idx + 1] ?? null,
    next2: lines[idx + 2] ?? null,
    activeIndex: idx,
  };
}

/**
 * Computes normalized 0..1 progress through [line] at [timeMs], using its known
 * end timestamp or the next line's start time as the upper bound.
 */
export function getLineProgress(line: LyricLine, nextLine: LyricLine | null, timeMs: number): number {
  const start = line.timeMs;
  const knownEnd = endMs(line);
  const end = knownEnd > start ? knownEnd : nextLine && nextLine.timeMs > start ? nextLine.timeMs : start + 4000;
  if (end <= start) return 1;
  return Math.max(0, Math.min(1, (timeMs - start) / (end - start)));
}

/** Whether a word is upcoming, currently active, or already sung at [timeMs]. */
export type WordPhase = 'upcoming' | 'active' | 'sung';

export function getWordPhase(word: LyricWord, index: number, activeWordIndex: number, timeMs: number): WordPhase {
  if (activeWordIndex < 0) return 'upcoming';
  if (index < activeWordIndex) return 'sung';
  if (index > activeWordIndex) return 'upcoming';
  // Inside the active word index: if it has a strict endMs well past and another word hasn't started,
  // keep it active until the next word starts or slightly past endMs.
  if (word.endMs > word.startMs && timeMs > word.endMs + 280) return 'sung';
  return 'active';
}

/**
 * Computes a responsive font-size scale factor for long lyric lines so they wrap
 * cleanly without overflowing the viewport.
 */
export function lineLengthScale(text: string): number {
  const len = text.trim().length;
  if (len <= 28) return 1;
  if (len <= 48) return 0.9;
  if (len <= 72) return 0.78;
  return 0.68;
}

/** True when [line] represents an instrumental interlude/gap. */
export { isGap };
