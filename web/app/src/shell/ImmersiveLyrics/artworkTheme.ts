import { artworkAtPixels } from '@/lib/artwork';

export interface ArtworkTheme {
  primary: string;
  secondary: string;
  accent: string;
  background: string;
  foreground: string;
  /** Raw RGB tuples for subtle radial lighting layers. */
  primaryRgb: [number, number, number];
  secondaryRgb: [number, number, number];
  accentRgb: [number, number, number];
}

export const FALLBACK_THEME: ArtworkTheme = {
  primary: 'rgb(52, 56, 68)',
  secondary: 'rgb(28, 30, 38)',
  accent: 'rgb(148, 163, 184)',
  background: 'rgb(14, 15, 20)',
  foreground: 'rgb(255, 255, 255)',
  primaryRgb: [52, 56, 68],
  secondaryRgb: [28, 30, 38],
  accentRgb: [148, 163, 184],
};

type Rgb = [number, number, number];

function clampByte(n: number): number {
  return Math.max(0, Math.min(255, Math.round(n)));
}

function rgbString([r, g, b]: Rgb): string {
  return `rgb(${clampByte(r)}, ${clampByte(g)}, ${clampByte(b)})`;
}

function rgbToHsl(r: number, g: number, b: number): [number, number, number] {
  const rn = r / 255;
  const gn = g / 255;
  const bn = b / 255;
  const max = Math.max(rn, gn, bn);
  const min = Math.min(rn, gn, bn);
  const l = (max + min) / 2;
  if (max === min) return [0, 0, l];
  const d = max - min;
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  let h = 0;
  if (max === rn) h = (gn - bn) / d + (gn < bn ? 6 : 0);
  else if (max === gn) h = (bn - rn) / d + 2;
  else h = (rn - gn) / d + 4;
  return [h / 6, s, l];
}

function hslToRgb(h: number, s: number, l: number): Rgb {
  if (s === 0) {
    const v = clampByte(l * 255);
    return [v, v, v];
  }
  const q = l < 0.5 ? l * (1 + s) : l + s - l * s;
  const p = 2 * l - q;
  const hue2rgb = (t: number) => {
    let tt = t;
    if (tt < 0) tt += 1;
    if (tt > 1) tt -= 1;
    if (tt < 1 / 6) return p + (q - p) * 6 * tt;
    if (tt < 1 / 2) return q;
    if (tt < 2 / 3) return p + (q - p) * (2 / 3 - tt) * 6;
    return p;
  };
  return [clampByte(hue2rgb(h + 1 / 3) * 255), clampByte(hue2rgb(h) * 255), clampByte(hue2rgb(h - 1 / 3) * 255)];
}

function colorDistanceSq(a: Rgb, b: Rgb): number {
  const dr = a[0] - b[0];
  const dg = a[1] - b[1];
  const db = a[2] - b[2];
  return dr * dr + dg * dg + db * db;
}

/**
 * Extracts a cohesive, atmospheric palette from raw RGBA pixel data.
 * Preserves monochrome restraint when the artwork has low saturation,
 * and avoids forcing unrelated purple/blue tints onto warm/red/yellow covers.
 */
export function extractThemeFromPixels(data: Uint8ClampedArray | number[]): ArtworkTheme {
  interface Bucket {
    rSum: number;
    gSum: number;
    bSum: number;
    count: number;
    scoreSum: number;
  }

  const buckets = new Map<number, Bucket>();
  let totalR = 0;
  let totalG = 0;
  let totalB = 0;
  let totalPixels = 0;

  for (let i = 0; i + 3 < data.length; i += 4) {
    const alpha = data[i + 3]!;
    if (alpha < 128) continue;
    const r = data[i]!;
    const g = data[i + 1]!;
    const b = data[i + 2]!;
    totalR += r;
    totalG += g;
    totalB += b;
    totalPixels++;

    const [, s, l] = rgbToHsl(r, g, b);
    // Quantize into 5-bit per channel buckets (32x32x32)
    const key = ((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3);
    // Favor saturated mid-tones while still counting dark/bright regions
    const midtoneWeight = 1 - Math.abs(l - 0.45) * 1.1;
    const weight = Math.max(0.15, 0.35 + s * 1.9 + midtoneWeight * 0.6);

    const existing = buckets.get(key);
    if (existing) {
      existing.rSum += r;
      existing.gSum += g;
      existing.bSum += b;
      existing.count++;
      existing.scoreSum += weight;
    } else {
      buckets.set(key, { rSum: r, gSum: g, bSum: b, count: 1, scoreSum: weight });
    }
  }

  if (totalPixels === 0 || buckets.size === 0) return FALLBACK_THEME;

  const avg: Rgb = [totalR / totalPixels, totalG / totalPixels, totalB / totalPixels];
  const candidates = [...buckets.values()]
    .map((b) => ({
      rgb: [b.rSum / b.count, b.gSum / b.count, b.bSum / b.count] as Rgb,
      score: b.scoreSum,
    }))
    .sort((a, b) => b.score - a.score);

  const primaryRaw = candidates[0]!.rgb;
  const [pH, pS, pL] = rgbToHsl(primaryRaw[0], primaryRaw[1], primaryRaw[2]);

  // Pick a distinct secondary color (at least some perceptual distance from primary)
  let secondaryRaw = candidates.find((c) => colorDistanceSq(c.rgb, primaryRaw) > 2200)?.rgb;
  if (!secondaryRaw) {
    // Deepen primary for secondary ambient depth
    secondaryRaw = hslToRgb(pH, pS * 0.85, Math.max(0.1, pL * 0.55));
  }

  // Pick an accent color for subtle highlights
  let accentRaw = candidates.find(
    (c) => colorDistanceSq(c.rgb, primaryRaw) > 3600 && colorDistanceSq(c.rgb, secondaryRaw!) > 2000,
  )?.rgb;
  if (!accentRaw) {
    accentRaw = hslToRgb(pH, Math.min(1, pS * 1.15), Math.min(0.72, Math.max(0.42, pL + 0.16)));
  }

  // Shape primary & secondary so they work cleanly behind white typography
  const shapedPrimary = hslToRgb(pH, Math.min(0.88, pS * 1.08), Math.min(0.46, Math.max(0.16, pL)));
  const [sH, sS, sL] = rgbToHsl(secondaryRaw[0], secondaryRaw[1], secondaryRaw[2]);
  const shapedSecondary = hslToRgb(sH, Math.min(0.82, sS * 1.05), Math.min(0.32, Math.max(0.1, sL * 0.85)));

  const [aH, aS, aL] = rgbToHsl(accentRaw[0], accentRaw[1], accentRaw[2]);
  const shapedAccent = hslToRgb(aH, pS < 0.08 ? aS : Math.min(0.92, Math.max(0.35, aS)), Math.min(0.76, Math.max(0.48, aL)));

  const [bgH, bgS] = rgbToHsl(avg[0], avg[1], avg[2]);
  const bgRgb = hslToRgb(bgH, Math.min(0.55, bgS * 0.7), 0.07);

  return {
    primary: rgbString(shapedPrimary),
    secondary: rgbString(shapedSecondary),
    accent: rgbString(shapedAccent),
    background: rgbString(bgRgb),
    foreground: 'rgb(255, 255, 255)',
    primaryRgb: shapedPrimary,
    secondaryRgb: shapedSecondary,
    accentRgb: shapedAccent,
  };
}

const themeCache = new Map<string, ArtworkTheme>();
const MAX_CACHE = 80;

function rememberTheme(url: string, theme: ArtworkTheme) {
  themeCache.delete(url);
  themeCache.set(url, theme);
  if (themeCache.size > MAX_CACHE) {
    const oldest = themeCache.keys().next().value;
    if (oldest) themeCache.delete(oldest);
  }
}

export function getCachedArtworkTheme(url: string | null | undefined): ArtworkTheme | null {
  if (!url) return null;
  return themeCache.get(url) ?? null;
}

export async function loadArtworkTheme(url: string, signal?: AbortSignal): Promise<ArtworkTheme> {
  const cached = themeCache.get(url);
  if (cached) return cached;

  const image = new Image();
  image.crossOrigin = 'anonymous';
  image.referrerPolicy = 'no-referrer';
  image.decoding = 'async';
  image.src = artworkAtPixels(url, 80);

  await image.decode();
  if (signal?.aborted) throw new DOMException('Aborted', 'AbortError');

  const size = 24;
  const canvas = document.createElement('canvas');
  canvas.width = size;
  canvas.height = size;
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) return FALLBACK_THEME;

  ctx.drawImage(image, 0, 0, size, size);
  const { data } = ctx.getImageData(0, 0, size, size);
  const theme = extractThemeFromPixels(data);
  rememberTheme(url, theme);
  return theme;
}
