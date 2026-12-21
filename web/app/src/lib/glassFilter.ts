/*
 * SVG displacement-map liquid glass, ported directly from the AGSL shaders in
 * LIQUID_GLASS_COMPONENT.md (`Shaders.kt`):
 *   1. Saturation (`feColorMatrix type="saturate"`)
 *   2. Gaussian blur (`feGaussianBlur`) BEFORE refraction so lens edges stay crisp
 *   3. Rounded-rect SDF lens refraction using `circleMap(1 - -sd / refractionHeight)`
 *      with `gradRadius = min(radius * 1.5, halfW, halfH)` and optional `depthEffect`
 *   4. Optional 3-channel RGB chromatic dispersion
 */

export interface DisplacementOptions {
  width: number;
  height: number;
  radius: number;
  bevelDepth: number;
  depthEffect?: boolean;
  dpr?: number;
}

function sdRoundedBox(px: number, py: number, halfW: number, halfH: number, r: number): number {
  const qx = Math.abs(px) - halfW + r;
  const qy = Math.abs(py) - halfH + r;
  const outside = Math.hypot(Math.max(qx, 0), Math.max(qy, 0));
  const inside = Math.min(Math.max(qx, qy), 0);
  return inside + outside - r;
}

function gradSdRoundedBox(px: number, py: number, halfW: number, halfH: number, r: number): [number, number] {
  const qx = Math.abs(px) - halfW + r;
  const qy = Math.abs(py) - halfH + r;
  const sx = px >= 0 ? 1 : -1;
  const sy = py >= 0 ? 1 : -1;
  if (qx >= 0 || qy >= 0) {
    const cx = Math.max(qx, 0);
    const cy = Math.max(qy, 0);
    const len = Math.hypot(cx, cy) || 1;
    return [(sx * cx) / len, (sy * cy) / len];
  }
  const gradX = qy <= qx ? 1 : 0;
  return [sx * gradX, sy * (1 - gradX)];
}

/** Exact AGSL `circleMap(x) = 1.0 - sqrt(1.0 - x * x)` from `Shaders.kt`. */
function circleMap(x: number): number {
  const clamped = Math.min(1, Math.max(0, x));
  return 1 - Math.sqrt(1 - clamped * clamped);
}

/** RGBA bytes of the displacement map; pure, so it is cheap to unit-test. */
export function computeDisplacementData(options: DisplacementOptions): {
  data: Uint8ClampedArray<ArrayBuffer>;
  width: number;
  height: number;
} {
  const dpr = options.dpr ?? 1;
  const width = Math.max(1, Math.round(options.width * dpr));
  const height = Math.max(1, Math.round(options.height * dpr));
  const halfW = width / 2;
  const halfH = height / 2;
  const radius = Math.min(options.radius * dpr, halfW, halfH);
  const gradRadius = Math.min(radius * 1.5, halfW, halfH);
  const bevel = Math.max(1, options.bevelDepth * dpr);
  const depth = options.depthEffect ? 1 : 0;
  const data = new Uint8ClampedArray(new ArrayBuffer(width * height * 4));

  for (let y = 0; y < height; y += 1) {
    const py = y - halfH + 0.5;
    for (let x = 0; x < width; x += 1) {
      const px = x - halfW + 0.5;
      const i = (y * width + x) << 2;
      const sd = sdRoundedBox(px, py, halfW, halfH, radius);
      let nx = 0;
      let ny = 0;
      if (sd <= 0 && -sd < bevel) {
        const magnitude = circleMap(1 - -sd / bevel);
        const [gx, gy] = gradSdRoundedBox(px, py, halfW, halfH, gradRadius);
        let dx = gx;
        let dy = gy;
        if (depth > 0) {
          const cLen = Math.hypot(px, py) || 1;
          dx += depth * (px / cLen);
          dy += depth * (py / cLen);
        }
        const dLen = Math.hypot(dx, dy) || 1;
        nx = (-dx / dLen) * magnitude;
        ny = (-dy / dLen) * magnitude;
      }
      data[i] = 128 + Math.max(-1, Math.min(1, nx)) * 127;
      data[i + 1] = 128 + Math.max(-1, Math.min(1, ny)) * 127;
      data[i + 2] = 128;
      data[i + 3] = 255;
    }
  }
  return { data, width, height };
}

const DISPLACEMENT_CACHE_MAX = 16;
const displacementCache = new Map<string, string>();

/** The map as a PNG data URL (needs a DOM canvas), LRU-cached by geometry. */
export function generateDisplacementMap(options: DisplacementOptions): string {
  const key = `${options.width}x${options.height}-${options.radius.toFixed(1)}-${options.bevelDepth.toFixed(1)}-${Boolean(options.depthEffect)}-${options.dpr ?? 1}`;
  const cached = displacementCache.get(key);
  if (cached !== undefined) {
    displacementCache.delete(key);
    displacementCache.set(key, cached);
    return cached;
  }
  const { data, width, height } = computeDisplacementData(options);
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const context = canvas.getContext('2d');
  if (!context) return '';
  context.putImageData(new ImageData(data, width, height), 0, 0);
  const url = canvas.toDataURL('image/png');
  displacementCache.set(key, url);
  if (displacementCache.size > DISPLACEMENT_CACHE_MAX) {
    displacementCache.delete(displacementCache.keys().next().value!);
  }
  return url;
}

export interface GlassFilterOptions {
  id: string;
  mapUrl: string;
  width: number;
  height: number;
  /** Base displacement strength, px. */
  scale: number;
  /** Per-channel spread, px (the chromatic fringe). */
  aberration: number;
  /** Frosting blur before refraction, px. */
  frost: number;
  /** Backdrop saturation multiplier (1 + 0.5 * vibrancy). */
  saturation?: number;
}

/**
 * The inner `<filter>` markup matching Android's exact effect chain:
 *   saturate -> gaussian blur -> lens refraction (single pass or RGB dispersion).
 */
export function buildFilterMarkup(options: GlassFilterOptions): string {
  const { id, mapUrl, width, height, scale, aberration, frost, saturation = 1 } = options;
  const sR = scale + aberration;
  const sG = scale;
  const sB = Math.max(0, scale - aberration);
  const pad = Math.ceil(sR + frost * 2 + 4);
  const px = ((pad / Math.max(1, width)) * 100).toFixed(3);
  const py = ((pad / Math.max(1, height)) * 100).toFixed(3);
  const w = (100 + 2 * Number(px)).toFixed(3);
  const h = (100 + 2 * Number(py)).toFixed(3);

  const preSteps = `<feColorMatrix in="SourceGraphic" type="saturate" values="${saturation.toFixed(3)}" result="sat"/>
    <feGaussianBlur in="sat" stdDeviation="${Math.max(0, frost).toFixed(2)}" result="blurred"/>`;

  if (aberration <= 0.01) {
    return `<filter id="${id}" color-interpolation-filters="sRGB" x="-${px}%" y="-${py}%" width="${w}%" height="${h}%">
    ${preSteps}
    <feImage href="${mapUrl}" x="0" y="0" width="${width}" height="${height}" result="map" preserveAspectRatio="none"/>
    <feDisplacementMap in="blurred" in2="map" scale="${sG.toFixed(2)}" xChannelSelector="R" yChannelSelector="G"/>
  </filter>`;
  }

  return `<filter id="${id}" color-interpolation-filters="sRGB" x="-${px}%" y="-${py}%" width="${w}%" height="${h}%">
    ${preSteps}
    <feImage href="${mapUrl}" x="0" y="0" width="${width}" height="${height}" result="map" preserveAspectRatio="none"/>
    <feDisplacementMap in="blurred" in2="map" scale="${sR.toFixed(2)}" xChannelSelector="R" yChannelSelector="G" result="dispR"/>
    <feColorMatrix in="dispR" type="matrix" values="1 0 0 0 0  0 0 0 0 0  0 0 0 0 0  0 0 0 1 0" result="red"/>
    <feDisplacementMap in="blurred" in2="map" scale="${sG.toFixed(2)}" xChannelSelector="R" yChannelSelector="G" result="dispG"/>
    <feColorMatrix in="dispG" type="matrix" values="0 0 0 0 0  0 1 0 0 0  0 0 0 0 0  0 0 0 1 0" result="green"/>
    <feDisplacementMap in="blurred" in2="map" scale="${sB.toFixed(2)}" xChannelSelector="R" yChannelSelector="G" result="dispB"/>
    <feColorMatrix in="dispB" type="matrix" values="0 0 0 0 0  0 0 0 0 0  0 0 1 0 0  0 0 0 1 0" result="blue"/>
    <feBlend in="red" in2="green" mode="screen" result="rg"/>
    <feBlend in="rg" in2="blue" mode="screen" result="displaced"/>
    <feGaussianBlur in="displaced" stdDeviation="0.5"/>
  </filter>`;
}

/** A zero-sized `<svg>` holding the filter, for injecting into the DOM. */
export function buildFilterSvg(options: GlassFilterOptions): string {
  return `<svg width="0" height="0" aria-hidden="true" style="position:absolute;width:0;height:0;overflow:hidden">${buildFilterMarkup(options)}</svg>`;
}
