import { describe, expect, it } from 'vitest';
import { extractThemeFromPixels, FALLBACK_THEME } from './artworkTheme';

function solidPixels(r: number, g: number, b: number, count = 16): Uint8ClampedArray {
  const arr = new Uint8ClampedArray(count * 4);
  for (let i = 0; i < count; i++) {
    arr[i * 4] = r;
    arr[i * 4 + 1] = g;
    arr[i * 4 + 2] = b;
    arr[i * 4 + 3] = 255;
  }
  return arr;
}

describe('extractThemeFromPixels', () => {
  it('returns fallback theme for empty or transparent pixels', () => {
    expect(extractThemeFromPixels([])).toEqual(FALLBACK_THEME);
    expect(extractThemeFromPixels(new Uint8ClampedArray([0, 0, 0, 0]))).toEqual(FALLBACK_THEME);
  });

  it('extracts warm red/burgundy tones from red artwork', () => {
    const theme = extractThemeFromPixels(solidPixels(210, 32, 48));
    expect(theme.primaryRgb[0]).toBeGreaterThan(theme.primaryRgb[2] * 2);
    expect(theme.secondaryRgb[0]).toBeGreaterThan(theme.secondaryRgb[2]);
  });

  it('extracts cool blue tones from blue artwork', () => {
    const theme = extractThemeFromPixels(solidPixels(28, 92, 220));
    expect(theme.primaryRgb[2]).toBeGreaterThan(theme.primaryRgb[0] * 2);
  });

  it('preserves restrained monochrome lighting for grayscale artwork', () => {
    const theme = extractThemeFromPixels(solidPixels(120, 120, 120));
    const [r, g, b] = theme.primaryRgb;
    expect(Math.abs(r - g)).toBeLessThanOrEqual(3);
    expect(Math.abs(g - b)).toBeLessThanOrEqual(3);
  });
});
