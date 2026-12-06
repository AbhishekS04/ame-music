import { Check, Plus, Shuffle } from 'lucide-react';
import { useState } from 'react';
import { PrefetchLink } from '@/components/PrefetchLink';
import { PlayIcon } from '@/components/icons/Transport';
import { useSetListSaved, useSignedIn } from '@/data/music/queries';
import type { AppleMotion } from '@/data/apple/motionArt';
import type { HeaderInfo } from '@/data/music/types';
import { Artwork } from './Artwork';
import { ExplicitBadge } from './ExplicitBadge';
import { MotionArtwork } from './MotionArtwork';
import { artistHref } from './links';

interface DetailHeaderProps {
  info: HeaderInfo;
  onPlay: () => void;
  onShuffle: () => void;
  canPlay: boolean;
  /** More actions after the library toggle (a Spotify playlist's Import). */
  extra?: React.ReactNode;
  /** Apple's motion artwork for an album, over the cover once it plays. */
  motion?: AppleMotion | null;
}

/** Mobile ReleaseHeader actions: 50px tall white Play pill + 50px circular Shuffle & Save buttons. */
export const detailButton = {
  pill: 'inline-flex h-[50px] flex-1 max-w-[200px] items-center justify-center gap-2 rounded-pill bg-pill-bg px-5 type-title-medium text-pill shadow-[0_6px_18px_rgba(0,0,0,0.18)] transition-[opacity,transform] duration-150 ease-out active:scale-[0.97] disabled:opacity-40 enabled:hover:opacity-90',
  circle:
    'grid size-[50px] shrink-0 place-items-center rounded-full bg-quinary text-primary transition-[background-color,transform] duration-150 ease-out active:scale-92 disabled:opacity-40 enabled:hover:bg-quaternary',
};

/**
 * Mobile ReleaseHeader (DetailScreen.kt):
 * Centered framed artwork (12px radius, 18px shadow + radiosity glow),
 * headlineMedium title, titleLarge artist, labelMedium metadata, and 50px action row.
 */
export function DetailHeader({ info, onPlay, onShuffle, canPlay, extra, motion }: DetailHeaderProps) {
  const [expanded, setExpanded] = useState(false);
  const signedIn = useSignedIn();
  const setSaved = useSetListSaved();
  const library = signedIn ? info.library : null;
  return (
    <div className="mx-auto mb-8 flex w-full max-w-[1160px] flex-col items-center px-(--body-gutter) pt-2 text-center md:grid md:grid-cols-[240px_minmax(0,1fr)] md:grid-rows-[auto_auto_1fr] md:items-start md:gap-x-8 md:pt-4 md:text-left">
      <div className="relative w-[min(74vw,300px)] rounded-[12px] shadow-[0_18px_36px_0_var(--radiosityShadowColor)] md:row-span-3 md:w-[240px]">
        {info.thumbnail && (
          <div className="absolute inset-0 -z-1 scale-90 opacity-35 blur-[22px] saturate-200" aria-hidden="true">
            <Artwork src={info.thumbnail} displayWidth={80} radius="12px" />
          </div>
        )}
        <Artwork src={info.thumbnail} displayWidth={300} radius="12px" eager />
        {motion && (
          <MotionArtwork
            key={motion.url}
            motion={motion}
            className="absolute inset-0 size-full rounded-[12px] object-cover opacity-0 transition-opacity duration-500 ease-out data-ready:opacity-100"
          />
        )}
      </div>

      <div className="mt-5 flex max-w-[680px] flex-col items-center md:mt-2 md:items-start">
        <h1 className="flex items-center justify-center type-headline-medium tracking-[-0.25px] text-balance text-primary md:justify-start md:type-headline-large md:tracking-[-0.4px]">
          {info.title}
          {info.explicit && <ExplicitBadge size={16} />}
        </h1>
        {info.artists.length > 0 && (
          <div className="mt-0.5 text-[19px] leading-[24px] font-normal text-primary/90">
            {info.artists.map((artist, i) => {
              const href = artistHref(artist.id);
              return (
                <span key={`${artist.name}-${i}`}>
                  {i > 0 && ', '}
                  {href ? (
                    <PrefetchLink to={href} className="hover:underline">
                      {artist.name}
                    </PrefetchLink>
                  ) : (
                    artist.name
                  )}
                </span>
              );
            })}
          </div>
        )}
        <div className="mt-1 type-label-medium tracking-[0.25px] text-secondary">
          {[info.subtitle, info.meta].filter(Boolean).join(' · ')}
        </div>
      </div>

      <div className="mt-4 flex w-full max-w-[420px] items-center justify-center gap-3.5 md:justify-start">
        <button type="button" className={detailButton.circle} aria-label="Shuffle" onClick={onShuffle} disabled={!canPlay}>
          <Shuffle size={20} strokeWidth={2.2} />
        </button>
        <button type="button" className={detailButton.pill} onClick={onPlay} disabled={!canPlay}>
          <PlayIcon size={20} />
          <span>Play</span>
        </button>
        {library && (
          <button
            type="button"
            className={detailButton.circle}
            aria-label={library.saved ? 'Remove from Library' : 'Add to Library'}
            aria-pressed={library.saved}
            title={library.saved ? 'In your library' : 'Add to Library'}
            disabled={setSaved.isPending}
            onClick={() => setSaved.mutate({ playlistId: library.playlistId, saved: !library.saved })}
          >
            {library.saved ? <Check size={20} strokeWidth={2.4} /> : <Plus size={20} strokeWidth={2.4} />}
          </button>
        )}
        {extra}
      </div>

      {info.description && (
        <div className="mt-4 flex max-w-[680px] items-end type-body-medium text-secondary">
          <p className={expanded ? 'min-w-0' : 'min-w-0 line-clamp-3'}>{info.description}</p>
          {!expanded && info.description.length > 180 && (
            <button type="button" className="shrink-0 ps-1.5 type-label-small text-primary" onClick={() => setExpanded(true)}>
              MORE
            </button>
          )}
        </div>
      )}
    </div>
  );
}
