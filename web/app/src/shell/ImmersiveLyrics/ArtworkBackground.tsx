import { useEffect, useRef, useState } from 'react';
import { sizedArtwork } from '@/lib/artwork';
import type { ArtworkTheme } from './artworkTheme';
import type { ImmersiveBackgroundIntensity } from './immersiveSettings';

interface ArtworkBackgroundProps {
  artworkUrl: string | null;
  theme: ArtworkTheme;
  playing: boolean;
  intensity: ImmersiveBackgroundIntensity;
  reducedMotion: boolean;
}

const INTENSITY_CONFIG: Record<
  ImmersiveBackgroundIntensity,
  { blurClass: string; artworkOpacity: string; ambientOpacity: number; scrimOpacity: string }
> = {
  subtle: {
    blurClass: 'blur-[44px] saturate-125',
    artworkOpacity: 'opacity-40',
    ambientOpacity: 0.38,
    scrimOpacity: 'bg-[linear-gradient(180deg,rgb(0_0_0/0.52)_0%,rgb(0_0_0/0.46)_48%,rgb(0_0_0/0.72)_100%)]',
  },
  balanced: {
    blurClass: 'blur-[28px] saturate-140',
    artworkOpacity: 'opacity-58',
    ambientOpacity: 0.56,
    scrimOpacity: 'bg-[linear-gradient(180deg,rgb(0_0_0/0.42)_0%,rgb(0_0_0/0.34)_48%,rgb(0_0_0/0.64)_100%)]',
  },
  vivid: {
    blurClass: 'blur-[18px] saturate-160',
    artworkOpacity: 'opacity-72',
    ambientOpacity: 0.75,
    scrimOpacity: 'bg-[linear-gradient(180deg,rgb(0_0_0/0.32)_0%,rgb(0_0_0/0.24)_48%,rgb(0_0_0/0.56)_100%)]',
  },
};

function ArtworkLayer({
  url,
  live,
  blurClass,
  opacityClass,
  reducedMotion,
}: {
  url: string;
  live: boolean;
  blurClass: string;
  opacityClass: string;
  reducedMotion: boolean;
}) {
  const [loaded, setLoaded] = useState(false);
  const src = sizedArtwork(url, 800);

  return (
    <div
      className={`absolute inset-0 transition-opacity duration-700 ease-out ${loaded ? 'opacity-100' : 'opacity-0'}`}
    >
      <img
        src={src}
        alt=""
        referrerPolicy="no-referrer"
        decoding="async"
        onLoad={() => setLoaded(true)}
        className={`absolute inset-0 size-full object-cover object-center transition-[filter,opacity] duration-500 ${blurClass} ${opacityClass} ${
          !reducedMotion && live
            ? 'animate-[immersive-ken-burns_32s_ease-in-out_infinite_alternate] will-change-transform'
            : 'scale-[1.08]'
        }`}
        style={!reducedMotion && !live ? { animationPlayState: 'paused' } : undefined}
      />
    </div>
  );
}

/**
 * Multi-layer cinematic background:
 * 1. Crossfading album artwork with slow Ken Burns motion & controlled blur
 * 2. Dark variable scrim for guaranteed lyric legibility
 * 3. Ambient radial lighting derived from the track's actual color palette
 * 4. Subtle film grain & vignette
 */
export function ArtworkBackground({
  artworkUrl,
  theme,
  playing,
  intensity,
  reducedMotion,
}: ArtworkBackgroundProps) {
  const [current, setCurrent] = useState<string | null>(artworkUrl);
  const [previous, setPrevious] = useState<string | null>(null);
  const clearTimer = useRef<number | null>(null);

  useEffect(() => {
    if (artworkUrl === current) return;
    setPrevious(current);
    setCurrent(artworkUrl);
    if (clearTimer.current) window.clearTimeout(clearTimer.current);
    clearTimer.current = window.setTimeout(() => setPrevious(null), 850);
  }, [artworkUrl, current]);

  useEffect(
    () => () => {
      if (clearTimer.current) window.clearTimeout(clearTimer.current);
    },
    [],
  );

  const cfg = INTENSITY_CONFIG[intensity];
  const [pr, pg, pb] = theme.primaryRgb;
  const [sr, sg, sb] = theme.secondaryRgb;
  const [ar, ag, ab] = theme.accentRgb;

  return (
    <div
      className="pointer-events-none absolute inset-0 -z-1 overflow-hidden transition-colors duration-700 ease-out"
      style={{ backgroundColor: theme.background }}
      aria-hidden="true"
    >
      {/* Layer 1 & 4: Actual artwork with intelligent crop, slow drift, and controlled blur */}
      {previous && (
        <ArtworkLayer
          key={`prev-${previous}`}
          url={previous}
          live={false}
          blurClass={cfg.blurClass}
          opacityClass={cfg.artworkOpacity}
          reducedMotion={reducedMotion}
        />
      )}
      {current && (
        <ArtworkLayer
          key={`curr-${current}`}
          url={current}
          live={playing}
          blurClass={cfg.blurClass}
          opacityClass={cfg.artworkOpacity}
          reducedMotion={reducedMotion}
        />
      )}

      {/* Layer 3: Ambient radial lighting from extracted artwork palette */}
      <div
        className={`absolute -inset-[18%] transition-opacity duration-700 ${
          !reducedMotion && playing
            ? 'animate-[immersive-ambient-a_24s_ease-in-out_infinite_alternate] will-change-transform'
            : ''
        }`}
        style={{
          opacity: cfg.ambientOpacity,
          background: `radial-gradient(62% 56% at 24% 26%, rgba(${pr}, ${pg}, ${pb}, 0.85) 0%, transparent 70%),
            radial-gradient(58% 54% at 78% 72%, rgba(${sr}, ${sg}, ${sb}, 0.9) 0%, transparent 72%)`,
        }}
      />
      <div
        className={`absolute -inset-[15%] transition-opacity duration-700 ${
          !reducedMotion && playing
            ? 'animate-[immersive-ambient-b_30s_ease-in-out_infinite_alternate] will-change-transform'
            : ''
        }`}
        style={{
          opacity: cfg.ambientOpacity * 0.72,
          background: `radial-gradient(50% 48% at 72% 24%, rgba(${ar}, ${ag}, ${ab}, 0.55) 0%, transparent 68%)`,
        }}
      />

      {/* Layer 2: Variable dark overlay for crisp foreground contrast */}
      <div className={`absolute inset-0 transition-colors duration-500 ${cfg.scrimOpacity}`} />

      {/* Layer 6: Edge vignette */}
      <div className="absolute inset-0 bg-[radial-gradient(115%_85%_at_50%_46%,transparent_32%,rgb(0_0_0/0.58)_100%)]" />

      {/* Layer 5: Restrained film grain to eliminate gradient banding */}
      <div className="absolute inset-0 bg-grain opacity-[0.045] mix-blend-overlay" />
    </div>
  );
}
