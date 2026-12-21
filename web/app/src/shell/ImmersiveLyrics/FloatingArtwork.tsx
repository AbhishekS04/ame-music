import { useEffect, useRef, useState } from 'react';
import { sizedArtwork } from '@/lib/artwork';
import type { ArtworkTheme } from './artworkTheme';

interface FloatingArtworkProps {
  artworkUrl: string | null;
  title: string;
  artist: string;
  theme: ArtworkTheme;
  onClick?: () => void;
}

/**
 * Miniature floating album artwork in the bottom-right corner.
 * Crossfades smoothly on track change and serves as a quiet anchor to track details / player controls.
 */
export function FloatingArtwork({ artworkUrl, title, artist, theme, onClick }: FloatingArtworkProps) {
  const [current, setCurrent] = useState<string | null>(artworkUrl);
  const [previous, setPrevious] = useState<string | null>(null);
  const timer = useRef<number | null>(null);

  useEffect(() => {
    if (artworkUrl === current) return;
    setPrevious(current);
    setCurrent(artworkUrl);
    if (timer.current) window.clearTimeout(timer.current);
    timer.current = window.setTimeout(() => setPrevious(null), 700);
  }, [artworkUrl, current]);

  useEffect(
    () => () => {
      if (timer.current) window.clearTimeout(timer.current);
    },
    [],
  );

  const [pr, pg, pb] = theme.primaryRgb;

  return (
    <button
      type="button"
      onClick={onClick}
      aria-label={`Now playing: ${title} by ${artist}. Show player controls`}
      className="group relative flex items-center gap-3 rounded-[14px] border border-white/12 bg-black/28 p-1.5 pr-3 text-left backdrop-blur-xl transition-[transform,background-color,border-color] duration-200 ease-out hover:border-white/24 hover:bg-black/42 active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white"
      style={{
        boxShadow: `0 12px 32px rgba(0,0,0,0.45), 0 0 28px rgba(${pr}, ${pg}, ${pb}, 0.28)`,
      }}
    >
      <div className="relative size-11 shrink-0 overflow-hidden rounded-[9px] bg-white/10 sm:size-13">
        {previous && (
          <img
            key={`prev-${previous}`}
            src={sizedArtwork(previous, 160)}
            alt=""
            referrerPolicy="no-referrer"
            className="absolute inset-0 size-full object-cover"
          />
        )}
        {current && (
          <img
            key={`curr-${current}`}
            src={sizedArtwork(current, 160)}
            alt=""
            referrerPolicy="no-referrer"
            className="absolute inset-0 size-full animate-fade-in object-cover transition-transform duration-300 group-hover:scale-105"
          />
        )}
      </div>
      <div className="hidden min-w-0 max-w-[140px] flex-col md:flex">
        <span className="truncate text-[13px] leading-tight font-semibold text-white/95">{title}</span>
        <span className="mt-0.5 truncate text-[11px] leading-tight text-white/65">{artist}</span>
      </div>
    </button>
  );
}
