import { describe, expect, it } from 'vitest';
import { line, type LyricLine } from '@/lyrics/model';
import {
  findActiveLineIndex,
  findActiveWordIndex,
  getContextWindow,
  getLineProgress,
  getWordPhase,
  lineLengthScale,
} from './lyricTimeline';

function wordLine(timeMs: number, words: Array<[string, number, number]>): LyricLine {
  return line(
    timeMs,
    words.map(([text]) => text).join(' '),
    {
      words: words.map(([text, startMs, endMs]) => ({ text, startMs, endMs, syllables: [] })),
    },
  );
}

describe('findActiveLineIndex', () => {
  const lines: LyricLine[] = [
    line(0, ''), // intro gap
    line(5000, 'First line'),
    line(10000, 'Second line'),
    line(15000, 'Repeated timestamp A'),
    line(15000, 'Repeated timestamp B'),
    line(22000, ''), // instrumental gap
    line(30000, 'Final line'),
  ];

  it('returns -1 for empty lines or invalid time', () => {
    expect(findActiveLineIndex([], 1000)).toBe(-1);
    expect(findActiveLineIndex(lines, Number.NaN)).toBe(-1);
  });

  it('returns -1 before the first line starts', () => {
    const delayed = [line(4000, 'Starts later'), line(9000, 'Next')];
    expect(findActiveLineIndex(delayed, 0)).toBe(-1);
    expect(findActiveLineIndex(delayed, 3999)).toBe(-1);
    expect(findActiveLineIndex(delayed, 4000)).toBe(0);
  });

  it('finds exact and intermediate timestamps via binary search', () => {
    expect(findActiveLineIndex(lines, 0)).toBe(0);
    expect(findActiveLineIndex(lines, 4999)).toBe(0);
    expect(findActiveLineIndex(lines, 5000)).toBe(1);
    expect(findActiveLineIndex(lines, 8500)).toBe(1);
    expect(findActiveLineIndex(lines, 10000)).toBe(2);
    expect(findActiveLineIndex(lines, 25000)).toBe(5);
    expect(findActiveLineIndex(lines, 999999)).toBe(6);
  });

  it('handles duplicate timestamps deterministically', () => {
    expect(findActiveLineIndex(lines, 15000)).toBe(4);
    expect(findActiveLineIndex(lines, 16000)).toBe(4);
  });
});

describe('findActiveWordIndex', () => {
  const sample = wordLine(5000, [
    ['Hello', 5000, 5400],
    ['cinematic', 5450, 6100],
    ['world', 6200, 6900],
  ]);

  it('returns -1 for missing words, null line, or before first word', () => {
    expect(findActiveWordIndex(null, 5000)).toBe(-1);
    expect(findActiveWordIndex(line(5000, 'Plain line'), 5500)).toBe(-1);
    expect(findActiveWordIndex(sample, 4999)).toBe(-1);
  });

  it('tracks active word across timestamps and brief inter-word gaps', () => {
    expect(findActiveWordIndex(sample, 5000)).toBe(0);
    expect(findActiveWordIndex(sample, 5420)).toBe(0); // brief gap between word 0 and 1
    expect(findActiveWordIndex(sample, 5450)).toBe(1);
    expect(findActiveWordIndex(sample, 6050)).toBe(1);
    expect(findActiveWordIndex(sample, 6200)).toBe(2);
    expect(findActiveWordIndex(sample, 7500)).toBe(2);
  });
});

describe('getContextWindow', () => {
  const lines = [line(1000, 'One'), line(2000, 'Two'), line(3000, 'Three'), line(4000, 'Four')];

  it('returns empty window for empty lines', () => {
    expect(getContextWindow([], 0)).toEqual({
      prev2: null,
      prev1: null,
      current: null,
      next1: null,
      next2: null,
      activeIndex: -1,
    });
  });

  it('previews upcoming lines when activeIndex is -1', () => {
    const win = getContextWindow(lines, -1);
    expect(win.current).toBeNull();
    expect(win.next1?.text).toBe('One');
    expect(win.next2?.text).toBe('Two');
  });

  it('centers on activeIndex with boundary clamping', () => {
    const middle = getContextWindow(lines, 1);
    expect(middle.prev2).toBeNull();
    expect(middle.prev1?.text).toBe('One');
    expect(middle.current?.text).toBe('Two');
    expect(middle.next1?.text).toBe('Three');
    expect(middle.next2?.text).toBe('Four');

    const end = getContextWindow(lines, 3);
    expect(end.prev2?.text).toBe('Two');
    expect(end.prev1?.text).toBe('Three');
    expect(end.current?.text).toBe('Four');
    expect(end.next1).toBeNull();
  });
});

describe('getLineProgress, getWordPhase, and lineLengthScale', () => {
  it('calculates normalized line progress', () => {
    const a = line(1000, 'A', { sungUntilMs: 3000 });
    expect(getLineProgress(a, null, 1000)).toBe(0);
    expect(getLineProgress(a, null, 2000)).toBe(0.5);
    expect(getLineProgress(a, null, 5000)).toBe(1);
  });

  it('computes word phases cleanly', () => {
    const w = { text: 'word', startMs: 1000, endMs: 1400, syllables: [] };
    expect(getWordPhase(w, 0, -1, 1000)).toBe('upcoming');
    expect(getWordPhase(w, 0, 1, 1500)).toBe('sung');
    expect(getWordPhase(w, 2, 1, 1500)).toBe('upcoming');
    expect(getWordPhase(w, 1, 1, 1200)).toBe('active');
    expect(getWordPhase(w, 1, 1, 1800)).toBe('sung');
  });

  it('scales down long lines to avoid clipping', () => {
    expect(lineLengthScale('Short line')).toBe(1);
    expect(lineLengthScale('A moderately long lyric line that wraps')).toBeLessThan(1);
    expect(lineLengthScale('An extraordinarily long lyric line with many words that should scale down cleanly')).toBeLessThan(0.75);
  });
});
