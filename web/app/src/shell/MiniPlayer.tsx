import { Loader2 } from 'lucide-react';
import { useEffect, useRef, type CSSProperties, type PointerEvent } from 'react';
import { useShallow } from 'zustand/react/shallow';
import { GlassFilterSvg, pointerSheen, resetSheen, useLiquidGlass } from '@/components/glass/useLiquidGlass';
import { ForwardIcon, PauseIcon, PlayIcon } from '@/components/icons/Transport';
import { ExplicitBadge } from '@/components/music/ExplicitBadge';
import { VideoSurface } from '@/components/music/VideoSurface';
import { sizedArtwork } from '@/lib/artwork';
import { animateSpring, LIFT_SPRING } from '@/lib/spring';
import { useGlass } from '@/state/glass';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { useHasVideo } from '@/state/video';
import { usePlayerDock } from './playerDock';

const SWIPE_SKIP_THRESHOLD = 72;
const SWIPE_OPEN_THRESHOLD = 48;

/**
 * Floating pill mini player (MiniPlayer.kt):
 * Sits 8px above the 5-tab FloatingBottomBar, 56px tall, 40px rounded-8 artwork,
 * title + artist, and Play/Pause + Next transport buttons.
 * Supports tap or swipe-up to open NowPlayingScreen, and horizontal swipe to skip.
 */
export function MiniPlayer() {
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const status = usePlayer((s) => s.status);
  const error = usePlayer((s) => s.error);
  const track = usePlayer((s) => {
    const entry = s.queue[s.index]?.track;
    return entry && entry.videoId === s.nowPlaying?.videoId ? entry : null;
  });
  const hasNext = usePlayer((s) => s.index + 1 < s.queue.length || s.repeat !== 'off' || (s.autoplay && s.index >= 0));
  const { togglePlay, next, previous } = usePlayer.getState();
  const setFullScreen = useUi((s) => s.setFullScreen);
  const video = useHasVideo(nowPlaying?.videoId);

  const glass = useGlass(
    useShallow((s) => ({
      profile: s.profile,
      vibrancy: s.vibrancy,
      blurRadius: s.blurRadius,
      lensHeight: s.lensHeight,
      lensAmount: s.lensAmount,
      chromaticAberration: s.chromaticAberration,
      depthEffect: s.depthEffect,
    })),
  );
  const pillRef = useRef<HTMLDivElement>(null);
  const liquid = useLiquidGlass(pillRef, glass);
  const setMiniArtEl = usePlayerDock((s) => s.setMiniArtEl);
  const coversMiniArt = usePlayerDock((s) => s.coversMiniArt);

  const dragStart = useRef<{ id: number; x: number; y: number; t: number } | null>(null);
  const didDrag = useRef(false);
  const posRef = useRef<{ x: number; y: number }>({ x: 0, y: 0 });
  const cancelSpringX = useRef<(() => void) | null>(null);
  const cancelSpringY = useRef<(() => void) | null>(null);

  useEffect(() => {
    return () => {
      cancelSpringX.current?.();
      cancelSpringY.current?.();
      setMiniArtEl(null);
    };
  }, [setMiniArtEl]);

  if (!nowPlaying) return null;

  const playing = status === 'playing';
  const buffering = status === 'buffering' || status === 'loading';

  const applyTransform = (x: number, y: number) => {
    posRef.current = { x, y };
    if (pillRef.current) {
      pillRef.current.style.transform = `translate3d(${x}px, ${y}px, 0)`;
    }
  };

  const settleToZero = (vx = 0, vy = 0) => {
    cancelSpringX.current?.();
    cancelSpringY.current?.();
    cancelSpringX.current = animateSpring({
      from: posRef.current.x,
      to: 0,
      velocity: vx,
      config: LIFT_SPRING,
      onUpdate: (val) => applyTransform(val, posRef.current.y),
    });
    cancelSpringY.current = animateSpring({
      from: posRef.current.y,
      to: 0,
      velocity: vy,
      config: LIFT_SPRING,
      onUpdate: (val) => applyTransform(posRef.current.x, val),
    });
  };

  const onPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    if ((e.target as HTMLElement).closest('button[data-transport]')) return;
    cancelSpringX.current?.();
    cancelSpringY.current?.();
    dragStart.current = { id: e.pointerId, x: e.clientX, y: e.clientY, t: performance.now() };
    didDrag.current = false;
  };

  const onPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    pointerSheen(e);
    const start = dragStart.current;
    if (!start || start.id !== e.pointerId) return;
    const dx = e.clientX - start.x;
    const dy = e.clientY - start.y;
    if (!didDrag.current && Math.hypot(dx, dy) > 8) {
      didDrag.current = true;
      e.currentTarget.setPointerCapture(e.pointerId);
    }
    if (didDrag.current) {
      applyTransform(dx * 0.45, dy < 0 ? dy * 0.42 : 0);
    }
  };

  const finishDrag = (e: PointerEvent<HTMLDivElement>) => {
    const start = dragStart.current;
    if (!start || start.id !== e.pointerId) return;
    const dx = e.clientX - start.x;
    const dy = e.clientY - start.y;
    const dt = Math.max(0.016, (performance.now() - start.t) / 1000);
    dragStart.current = null;
    if (didDrag.current) {
      if ((dy <= -SWIPE_OPEN_THRESHOLD || dy / dt < -350) && Math.abs(dy) > Math.abs(dx)) {
        settleToZero(0, 0);
        setFullScreen(true);
      } else if (dx <= -SWIPE_SKIP_THRESHOLD && hasNext) {
        next();
        settleToZero(-240, 0);
      } else if (dx >= SWIPE_SKIP_THRESHOLD) {
        previous();
        settleToZero(240, 0);
      } else {
        settleToZero((dx * 0.45) / dt, (dy < 0 ? dy * 0.42 : 0) / dt);
      }
      requestAnimationFrame(() => {
        didDrag.current = false;
      });
    }
  };

  return (
    <div
      ref={pillRef}
      role="region"
      aria-label="Mini Player"
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={finishDrag}
      onPointerCancel={finishDrag}
      onPointerLeave={resetSheen}
      style={
        liquid.backdropFilter
          ? ({ backdropFilter: liquid.backdropFilter, WebkitBackdropFilter: liquid.backdropFilter } as CSSProperties)
          : undefined
      }
      className="glass-pill pointer-events-auto relative flex h-(--mini-player-height) w-[min(var(--floating-bar-max-width),100%)] shrink-0 touch-none animate-mini-in items-center gap-2.5 rounded-pill px-3 py-2 will-change-transform motion-reduce:animate-none"
    >
        <GlassFilterSvg svg={liquid.svg} />

        {/* Clickable song area: artwork + title + artist */}
        <button
          type="button"
          aria-label={`Open Now Playing: ${nowPlaying.title}`}
          onClick={() => {
            if (!didDrag.current) setFullScreen(true);
          }}
          className="flex min-w-0 flex-1 items-center gap-2.5 text-left transition-transform duration-150 ease-out active:scale-[0.985]"
        >
          <div
            ref={setMiniArtEl}
            className={`artwork-stroke relative h-10 shrink-0 overflow-hidden rounded-[8px] bg-joe transition-[width,opacity] duration-200 ease-out ${
              video ? 'w-[71px] bg-black' : 'w-10'
            } ${coversMiniArt ? 'opacity-0' : 'opacity-100'}`}
          >
            {nowPlaying.artworkUrl && (
              <img
                key={nowPlaying.artworkUrl}
                src={sizedArtwork(nowPlaying.artworkUrl, 80)}
                alt=""
                width={video ? 71 : 40}
                height={40}
                referrerPolicy="no-referrer"
                decoding="async"
                className="size-full animate-fade object-cover motion-reduce:animate-none"
              />
            )}
            {video && <VideoSurface className="absolute inset-0" />}
          </div>

          <div key={nowPlaying.videoId} className="flex min-w-0 flex-1 animate-fade flex-col motion-reduce:animate-none">
            <div className="flex min-w-0 items-center gap-1">
              <span className="truncate type-title-medium text-primary">
                {nowPlaying.title || (status === 'loading' ? 'Loading…' : 'Untitled')}
              </span>
              {track?.explicit && <ExplicitBadge size={12} />}
            </div>
            <span className={`truncate type-body-medium ${status === 'error' ? 'text-key' : 'text-secondary'}`}>
              {status === 'error' ? error : nowPlaying.artist || (status === 'loading' ? 'Loading…' : '')}
            </span>
          </div>
        </button>

        {/* Transport buttons: 40px touch targets */}
        <div className="flex shrink-0 items-center gap-1">
          <button
            type="button"
            data-transport
            className="grid size-10 place-items-center rounded-full text-primary transition-[background-color,transform] duration-150 ease-out hover:bg-quinary active:scale-90"
            aria-label={playing || buffering ? 'Pause' : 'Play'}
            onClick={togglePlay}
          >
            {buffering ? (
              <Loader2 size={22} className="animate-spin text-primary" />
            ) : playing ? (
              <PauseIcon size={30} />
            ) : (
              <PlayIcon size={30} />
            )}
          </button>
          <button
            type="button"
            data-transport
            disabled={!hasNext}
            className="grid size-10 place-items-center rounded-full text-primary transition-[background-color,transform] duration-150 ease-out hover:bg-quinary active:scale-90 disabled:opacity-40"
            aria-label="Next"
            onClick={next}
          >
            <ForwardIcon size={24} className="scale-y-[0.88]" />
          </button>
        </div>
      </div>
  );
}
