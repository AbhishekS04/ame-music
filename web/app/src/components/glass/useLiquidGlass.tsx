import { useEffect, useId, useMemo, useState, type PointerEvent as ReactPointerEvent, type RefObject } from 'react';
import { buildFilterSvg, generateDisplacementMap } from '@/lib/glassFilter';
import type { GlassConfig } from '@/state/glass';

function hash(value: string): string {
  let h = 0;
  for (let i = 0; i < value.length; i += 1) h = (Math.imul(31, h) + value.charCodeAt(i)) | 0;
  return (h >>> 0).toString(36);
}

// Constants from GlassEffect.kt
const LENS_MAX_PX = 48;
const LENS_MAX_SHARE = 0.45;
const MIN_PANE_PX = 24;

let cachedSvgBackdropSupport: boolean | null = null;

/**
 * Chromium supports `backdrop-filter: url(#id)` for live DOM refraction;
 * Safari and Firefox ignore it and would drop the blur if applied inline.
 */
function supportsSvgBackdropFilter(): boolean {
  if (cachedSvgBackdropSupport !== null) return cachedSvgBackdropSupport;
  if (typeof window === 'undefined' || typeof document === 'undefined') return false;
  const ua = navigator.userAgent;
  const isWebkit = /Safari/.test(ua) && !/Chrome/.test(ua);
  const isFirefox = /Firefox/.test(ua);
  if (isWebkit || isFirefox) {
    cachedSvgBackdropSupport = false;
    return false;
  }
  const probe = document.createElement('div');
  probe.style.backdropFilter = 'url(#glass-probe)';
  cachedSvgBackdropSupport = probe.style.backdropFilter !== '';
  return cachedSvgBackdropSupport;
}

/**
 * Builds the displacement map + SVG filter for one glass element and returns
 * the inline `backdrop-filter` that makes Chromium refract the live page.
 *
 * Matches Android's `GlassEffect.kt` 4-layer pipeline:
 * `colorControls(saturation)` -> `blur(blurPx)` -> `lens(refractionHeight, refractionAmount, depthEffect, chromaticAberration)`.
 */
export type LiquidGlassConfig = Pick<
  GlassConfig,
  'profile' | 'vibrancy' | 'blurRadius' | 'lensHeight' | 'lensAmount' | 'chromaticAberration' | 'depthEffect'
>;

export function useLiquidGlass(ref: RefObject<HTMLElement | null>, config: LiquidGlassConfig): {
  svg: string;
  backdropFilter: string | undefined;
} {
  const [size, setSize] = useState({ width: 0, height: 0 });

  useEffect(() => {
    const element = ref.current;
    if (!element) return;
    const measure = () => {
      const rect = element.getBoundingClientRect();
      const width = Math.round(rect.width);
      const height = Math.round(rect.height);
      setSize((previous) => (previous.width === width && previous.height === height ? previous : { width, height }));
    };
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    return () => observer.disconnect();
  }, [ref]);

  const svgSupported = supportsSvgBackdropFilter();
  const flat = config.profile === 'performance';
  const minDim = Math.min(size.width, size.height);
  const canLens = svgSupported && !flat && minDim > MIN_PANE_PX;
  const radius = Math.max(1, size.height / 2);
  const reach = minDim * LENS_MAX_SHARE;
  const bevel = canLens ? Math.min(reach, Math.max(2, config.lensHeight * LENS_MAX_PX)) : 0;
  const scale = canLens ? Math.min(reach * 1.5, config.lensAmount * LENS_MAX_PX * 1.6) : 0;
  const aberration = canLens && config.chromaticAberration ? Math.max(3, config.lensAmount * 10) : 0;
  const frost = flat ? 0 : config.blurRadius * 1.25;
  const saturation = 1 + 0.5 * Math.min(2, Math.max(0, config.vibrancy));

  const mapUrl = useMemo(() => {
    if (!canLens || size.width < 2 || size.height < 2) return '';
    return generateDisplacementMap({
      width: size.width,
      height: size.height,
      radius,
      bevelDepth: bevel,
      depthEffect: config.depthEffect,
      // Downsample displacement map (matches LIQUID_GLASS_COMPONENT.md §1 resolution scaling)
      dpr: 0.5,
    });
  }, [canLens, size.width, size.height, radius, bevel, config.depthEffect]);

  const base = useId().replace(/:/g, '');
  const filterId = useMemo(
    () =>
      `glass-${base}-${hash(
        `${size.width}x${size.height}-${radius}-${bevel.toFixed(1)}-${scale.toFixed(1)}-${aberration.toFixed(1)}-${frost.toFixed(1)}-${saturation.toFixed(2)}-${config.depthEffect}`,
      )}`,
    [base, size.width, size.height, radius, bevel, scale, aberration, frost, saturation, config.depthEffect],
  );

  const svg = useMemo(() => {
    if (!mapUrl) return '';
    return buildFilterSvg({
      id: filterId,
      mapUrl,
      width: size.width,
      height: size.height,
      scale,
      aberration,
      frost,
      saturation,
    });
  }, [filterId, mapUrl, size.width, size.height, scale, aberration, frost, saturation]);

  const backdropFilter = mapUrl ? `url(#${filterId})` : undefined;
  return { svg, backdropFilter };
}

/** Moves the glossy sheen to the pointer, matching InteractiveHighlight. */
export function pointerSheen(event: ReactPointerEvent<HTMLElement>): void {
  const rect = event.currentTarget.getBoundingClientRect();
  event.currentTarget.style.setProperty('--glass-pointer-x', `${((event.clientX - rect.left) / (rect.width || 1)) * 100}%`);
  event.currentTarget.style.setProperty('--glass-pointer-y', `${((event.clientY - rect.top) / (rect.height || 1)) * 100}%`);
  event.currentTarget.style.setProperty('--glass-pointer-alpha', '0.26');
}

export function resetSheen(event: ReactPointerEvent<HTMLElement>): void {
  event.currentTarget.style.setProperty('--glass-pointer-x', '18%');
  event.currentTarget.style.setProperty('--glass-pointer-y', '0%');
  event.currentTarget.style.setProperty('--glass-pointer-alpha', '0.14');
}

/** Injects the filter markup; zero-sized and out of flow, so grids ignore it. */
export function GlassFilterSvg({ svg }: { svg: string }) {
  if (!svg) return null;
  return (
    <div
      aria-hidden="true"
      style={{ position: 'absolute', width: 0, height: 0, overflow: 'hidden', pointerEvents: 'none' }}
      dangerouslySetInnerHTML={{ __html: svg }}
    />
  );
}
