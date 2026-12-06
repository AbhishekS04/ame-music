import { ChevronDown, Infinity as InfinityIcon, Maximize, Minimize } from 'lucide-react';
import { lazy, Suspense, useCallback, useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore, type PointerEvent } from 'react';
import { useLocation } from 'react-router';
import {
  BackwardIcon,
  ForwardIcon,
  LyricsActiveIcon,
  LyricsIcon,
  PauseIcon,
  PlayIcon,
  RepeatIcon,
  RepeatOneIcon,
  ShuffleIcon,
  UpNextIcon,
  VolumeIcon,
} from '@/components/icons/Transport';
import { ExplicitBadge } from '@/components/music/ExplicitBadge';
import { FavoriteButton } from '@/components/music/FavoriteButton';
import { TrackMenu } from '@/components/music/TrackMenu';
import { albumHref } from '@/components/music/links';
import { MotionArtwork } from '@/components/music/MotionArtwork';
import { VideoSurface } from '@/components/music/VideoSurface';
import { useTrackMotion } from '@/data/apple/motionArt';
import { sizedArtwork } from '@/lib/artwork';
import { animateSpring, LIFT_SPRING, SHEET_SPRING, SLEEVE_SPRING } from '@/lib/spring';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { useHasVideo, useVideo } from '@/state/video';
import { ArtworkBackdrop } from './ArtworkBackdrop';
import { Credits, PageLink, pageLink } from './Lcd';
import { MixWindowHighlight, NerdStats } from './NerdStats';
import { albumPageFor } from './nowPlayingLinks';
import { usePlayerDock, type DockRect } from './playerDock';
import { useScrubber } from './useScrubber';
import { VideoQuality } from './VideoQuality';
import { nextVolumeFromWheel } from './wheelVolume';

const ImmersiveLyricsView = lazy(() =>
  import('./ImmersiveLyrics/ImmersiveLyricsView').then((m) => ({ default: m.ImmersiveLyricsView })),
);
const UpNext = lazy(() => import('./UpNext').then((m) => ({ default: m.UpNext })));

function useBrowserFullScreen(): boolean {
  return useSyncExternalStore(
    (onChange) => {
      document.addEventListener('fullscreenchange', onChange);
      return () => document.removeEventListener('fullscreenchange', onChange);
    },
    () => document.fullscreenElement !== null,
  );
}

/**
 * Mobile ThinSlider (ThinSlider.kt):
 * Capsule track with no thumb knob — 7px idle height, expands to 12px on hover/drag
 * with DampingRatioMediumBouncy, plus travelling sheen while loading/buffering.
 */
function ThinSlider() {
  const { bar, elapsed, remaining, mixLabel, dragging, handlers } = useScrubber();
  const loading = usePlayer((s) => s.status === 'loading' || s.status === 'buffering');
  return (
    <div className="group/scrub mt-3" data-dragging={dragging || undefined}>
      <div className="group/hit flex h-[34px] cursor-pointer touch-none items-center" {...handlers}>
        <div
          className="relative h-[7px] flex-1 overflow-hidden rounded-pill bg-white/26 transition-[height] duration-320 ease-[cubic-bezier(0.34,1.56,0.64,1)] group-hover/hit:h-3 group-data-dragging/scrub:h-3 motion-reduce:transition-none"
          aria-hidden="true"
        >
          <MixWindowHighlight />
          <div
            ref={bar}
            className="relative size-full origin-left scale-x-(--progress) rounded-pill bg-white/92 transition-[background-color] duration-150 ease-out [--progress:0] group-hover/hit:bg-white group-data-dragging/scrub:bg-white"
          />
          {loading && (
            <div
              className="pointer-events-none absolute inset-0 animate-shimmer bg-[linear-gradient(90deg,transparent,rgb(255_255_255/0.45),transparent)] -translate-x-full motion-reduce:hidden"
            />
          )}
        </div>
      </div>
      <div className="relative -mt-1 flex justify-between text-[11px] leading-[14px] font-semibold tracking-[0.02em] tabular-nums text-white/60">
        <span ref={elapsed} />
        <span ref={mixLabel} className="pointer-events-none absolute inset-x-0 text-center text-white/85 opacity-0" aria-hidden="true">
          Mixing
        </span>
        <span ref={remaining} />
      </div>
    </div>
  );
}

const transportBtn =
  'grid place-items-center rounded-full text-white transition-[background-color,transform] duration-150 ease-out enabled:hover:bg-white/10 enabled:active:scale-90 disabled:opacity-40';

/** Mobile TransportRow (PlayerControls.kt): large centered Play/Pause flanked by squashed Skip buttons. */
function TransportRow() {
  const hasTrack = usePlayer((s) => s.nowPlaying !== null);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  const hasNext = usePlayer((s) => s.index + 1 < s.queue.length || s.repeat !== 'off' || (s.autoplay && s.index >= 0));
  const { togglePlay, next, previous } = usePlayer.getState();

  return (
    <div className="mx-auto mt-3 flex w-[min(100%,300px)] items-center justify-between">
      <button type="button" className={`${transportBtn} size-14`} disabled={!hasTrack} aria-label="Previous" onClick={previous}>
        <BackwardIcon size={40} className="scale-y-[0.86]" />
      </button>
      <button
        type="button"
        className={`${transportBtn} size-[76px]`}
        disabled={!hasTrack}
        aria-label={playing ? 'Pause' : 'Play'}
        onClick={togglePlay}
      >
        {playing ? <PauseIcon size={58} /> : <PlayIcon size={58} />}
      </button>
      <button type="button" className={`${transportBtn} size-14`} disabled={!hasTrack || !hasNext} aria-label="Next" onClick={next}>
        <ForwardIcon size={40} className="scale-y-[0.86]" />
      </button>
    </div>
  );
}

/**
 * Mobile VolumeRow (PlayerControls.kt):
 * Low speaker (left) · full-width ThinSlider capsule (6px idle -> 10px active) · High speaker (right).
 * Same width as the player timeline above it.
 */
function VolumeRow() {
  const volume = usePlayer((s) => s.volume);
  const muted = usePlayer((s) => s.muted);
  const { setVolume, toggleMute } = usePlayer.getState();
  const level = muted ? 0 : volume;
  const [dragging, setDragging] = useState(false);
  const rowRef = useRef<HTMLDivElement>(null);
  const trackRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const el = rowRef.current;
    if (!el) return;
    const onWheel = (e: WheelEvent) => {
      const state = usePlayer.getState();
      const next = nextVolumeFromWheel(state.muted ? 0 : state.volume, e.deltaY);
      if (next === (state.muted ? 0 : state.volume)) return;
      e.preventDefault();
      state.setVolume(next);
    };
    el.addEventListener('wheel', onWheel, { passive: false });
    return () => el.removeEventListener('wheel', onWheel);
  }, []);

  const updateFromClientX = (clientX: number) => {
    const rect = trackRef.current?.getBoundingClientRect();
    if (!rect || rect.width <= 0) return;
    setVolume(Math.max(0, Math.min(1, (clientX - rect.left) / rect.width)));
  };

  return (
    <div ref={rowRef} className="group/vol mt-3 flex h-8 items-center gap-2.5" data-dragging={dragging || undefined}>
      <button
        type="button"
        className="grid size-6 shrink-0 place-items-center text-white/50 transition-colors hover:text-white/85 active:scale-90"
        aria-label={muted ? 'Unmute' : 'Mute'}
        onClick={toggleMute}
      >
        <VolumeIcon level={0} size={18} />
      </button>

      <div
        ref={trackRef}
        role="slider"
        tabIndex={0}
        aria-label="Volume"
        aria-valuemin={0}
        aria-valuemax={100}
        aria-valuenow={Math.round(level * 100)}
        className="group/hit flex h-8 flex-1 cursor-pointer touch-none items-center"
        onPointerDown={(e) => {
          setDragging(true);
          e.currentTarget.setPointerCapture(e.pointerId);
          updateFromClientX(e.clientX);
        }}
        onPointerMove={(e) => {
          if (dragging) updateFromClientX(e.clientX);
        }}
        onPointerUp={() => setDragging(false)}
        onPointerCancel={() => setDragging(false)}
        onKeyDown={(e) => {
          if (e.key === 'ArrowRight' || e.key === 'ArrowUp') {
            e.preventDefault();
            setVolume(Math.min(1, level + 0.05));
          } else if (e.key === 'ArrowLeft' || e.key === 'ArrowDown') {
            e.preventDefault();
            setVolume(Math.max(0, level - 0.05));
          }
        }}
      >
        <div
          className="relative h-[6px] flex-1 overflow-hidden rounded-pill bg-white/26 transition-[height] duration-320 ease-[cubic-bezier(0.34,1.56,0.64,1)] group-hover/hit:h-[10px] group-data-dragging/vol:h-[10px] motion-reduce:transition-none"
          aria-hidden="true"
        >
          <div
            className="size-full origin-left rounded-pill bg-white/92 transition-[background-color] duration-150 ease-out group-hover/hit:bg-white group-data-dragging/vol:bg-white"
            style={{ transform: `scaleX(${level})` }}
          />
        </div>
      </div>

      <button
        type="button"
        className="grid size-6 shrink-0 place-items-center text-white/50 transition-colors hover:text-white/85 active:scale-90"
        aria-label="Max volume"
        onClick={() => setVolume(1)}
      >
        <VolumeIcon level={1} size={18} />
      </button>
    </div>
  );
}

/**
 * Mobile PlayerActionRow (PlayerControls.kt):
 * Lyrics toggle (left) · Frosted Pill [Shuffle | Autoplay | Repeat] (center) · Queue toggle (right).
 */
function PlayerActionRow({
  showLyrics,
  showQueue,
  onToggleLyrics,
  onToggleQueue,
}: {
  showLyrics: boolean;
  showQueue: boolean;
  onToggleLyrics: () => void;
  onToggleQueue: () => void;
}) {
  const shuffle = usePlayer((s) => s.shuffle);
  const repeat = usePlayer((s) => s.repeat);
  const autoplay = usePlayer((s) => s.autoplay);
  const { toggleShuffle, cycleRepeat, setAutoplay } = usePlayer.getState();

  const actionBtn =
    'grid size-11 place-items-center rounded-full text-white/75 transition-[color,transform] duration-150 ease-out hover:text-white active:scale-90';
  const activeTile = 'grid size-9 place-items-center rounded-[7px] bg-white/24 text-white';

  return (
    <div className="mt-2 flex items-center justify-between">
      <button
        type="button"
        className={actionBtn}
        aria-label="Lyrics"
        aria-pressed={showLyrics}
        onClick={onToggleLyrics}
      >
        <span className={showLyrics ? activeTile : undefined}>
          {showLyrics ? <LyricsActiveIcon size={22} /> : <LyricsIcon size={22} />}
        </span>
      </button>

      <div className="relative flex h-11 items-center rounded-pill bg-white/12 px-1 [backdrop-filter:blur(16px)]">
        <button
          type="button"
          className="grid h-full w-13 place-items-center rounded-pill text-white/65 transition-[color,transform] duration-150 ease-out hover:text-white active:scale-90 aria-pressed:text-white"
          aria-label="Shuffle"
          aria-pressed={shuffle}
          onClick={toggleShuffle}
        >
          <ShuffleIcon size={22} />
        </button>

        <span className="h-5 w-px bg-white/20" aria-hidden="true" />

        <button
          type="button"
          className="grid h-full w-13 place-items-center rounded-pill text-white/65 transition-[color,transform] duration-150 ease-out hover:text-white active:scale-90 aria-pressed:text-white"
          aria-label="Autoplay"
          aria-pressed={autoplay}
          onClick={() => setAutoplay(!autoplay)}
        >
          <InfinityIcon size={20} strokeWidth={2.2} />
        </button>

        <span className="h-5 w-px bg-white/20" aria-hidden="true" />

        <button
          type="button"
          className="grid h-full w-13 place-items-center rounded-pill text-white/65 transition-[color,transform] duration-150 ease-out hover:text-white active:scale-90 aria-pressed:text-white"
          aria-label={repeat === 'one' ? 'Repeat one' : repeat === 'all' ? 'Repeat all' : 'Repeat'}
          aria-pressed={repeat !== 'off'}
          onClick={cycleRepeat}
        >
          {repeat === 'one' ? <RepeatOneIcon size={22} /> : <RepeatIcon size={22} />}
        </button>
      </div>

      <button
        type="button"
        className={actionBtn}
        aria-label="Up Next"
        aria-pressed={showQueue}
        onClick={onToggleQueue}
      >
        <span className={showQueue ? activeTile : undefined}>
          <UpNextIcon size={22} />
        </span>
      </button>
    </div>
  );
}

const chromeButton =
  'grid size-9 place-items-center rounded-full bg-white/10 text-white/80 transition-[background-color,color,transform] duration-150 ease-out hover:bg-white/20 hover:text-white active:scale-90';
const artworkLayer = 'absolute inset-0 size-full rounded-[inherit] object-cover opacity-0 transition-opacity duration-300 ease-out';

const IDLE_MS = 3500;
const DISMISS_THRESHOLD = 110;
const SWIPE_SKIP_THRESHOLD = 72;

/**
 * Mobile-matched NowPlayingScreen with PlayerDock shared-element flight & Compose springs:
 * - Critically damped `SHEET_SPRING` (stiffness 195, damping 1.0) open/close
 * - Shared-element artwork flight between MiniPlayer's 40x40 cover and full sleeve
 * - `SLEEVE_SPRING` (stiffness 200, damping 0.75) for 0.86x paused artwork scale
 * - Swipe-down to dismiss (live dock flight!) + horizontal sleeve swipe-to-skip
 */
export function FullScreenPlayer() {
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const track = usePlayer((s) => {
    const entry = s.queue[s.index]?.track;
    return entry && entry.videoId === s.nowPlaying?.videoId ? entry : null;
  });
  const motion = useTrackMotion(nowPlaying?.title, nowPlaying?.artist, track?.album?.name);
  const { pathname } = useLocation();
  const openedAt = useRef(pathname);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  const hasNext = usePlayer((s) => s.index + 1 < s.queue.length || s.repeat !== 'off' || (s.autoplay && s.index >= 0));
  const { next, previous } = usePlayer.getState();
  const setFullScreen = useUi((s) => s.setFullScreen);
  const video = useHasVideo(nowPlaying?.videoId);

  const [panel, setPanel] = useState<'lyrics' | 'queue' | null>(null);
  const panelRef = useRef(panel);
  panelRef.current = panel;
  const picked = useRef(false);
  const [idle, setIdle] = useState(false);
  const idleTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const browserFullScreen = useBrowserFullScreen();
  const closeRef = useRef<HTMLButtonElement>(null);
  const enteredBrowserFullScreen = useRef(false);

  // DOM refs for PlayerDock FLIP flight & spring-driven transforms
  const rootRef = useRef<HTMLDivElement>(null);
  const backdropWrapRef = useRef<HTMLDivElement>(null);
  const chromeWrapRef = useRef<HTMLDivElement>(null);
  const sleeveRef = useRef<HTMLDivElement>(null);
  const sleeveInnerRef = useRef<HTMLDivElement>(null);

  const openFractionRef = useRef(0);
  const cancelSheetSpring = useRef<(() => void) | null>(null);
  const closingRef = useRef(false);
  const miniRectRef = useRef<DockRect | null>(null);
  const fullRectRef = useRef<DockRect | null>(null);

  const sleeveScaleRef = useRef(playing ? 1 : 0.86);
  const artXRef = useRef(0);
  const cancelScaleSpring = useRef<(() => void) | null>(null);
  const cancelArtXSpring = useRef<(() => void) | null>(null);

  const sheetDragStart = useRef<{ id: number; y: number; t: number } | null>(null);
  const artDragStart = useRef<{ id: number; x: number; t: number } | null>(null);

  const showLyrics = panel === 'lyrics';
  const showQueue = panel === 'queue';
  const column = showQueue;
  const theater = video && !column && !showLyrics;

  const togglePanel = (p: 'lyrics' | 'queue') => {
    picked.current = true;
    setPanel((on) => (on === p ? null : p));
  };

  useEffect(() => {
    if (video && !picked.current) setPanel(null);
  }, [video]);

  // Apply current openFraction (0..1) to backdrop, chrome, and sleeve dock flight
  const applyOpenFraction = useCallback((f: number) => {
    openFractionRef.current = f;
    const clamped = Math.max(0, Math.min(1, f));
    usePlayerDock.getState().setCoversMiniArt(clamped > 0.005);

    if (backdropWrapRef.current) {
      backdropWrapRef.current.style.opacity = String(clamped);
    }
    if (chromeWrapRef.current) {
      const chromeAlpha = Math.max(0, (clamped - 0.25) / 0.75);
      chromeWrapRef.current.style.opacity = String(chromeAlpha);
      chromeWrapRef.current.style.transform = `translate3d(0, ${(1 - clamped) * 48}px, 0)`;
    }

    const sleeve = sleeveRef.current;
    const mini = miniRectRef.current;
    const full = fullRectRef.current;
    if (sleeve && mini && full) {
      const inv = 1 - clamped;
      const sx = 1 + (mini.width / full.width - 1) * inv;
      const sy = 1 + (mini.height / full.height - 1) * inv;
      const miniCx = mini.left + mini.width / 2;
      const miniCy = mini.top + mini.height / 2;
      const fullCx = full.left + full.width / 2;
      const fullCy = full.top + full.height / 2;
      const dx = (miniCx - fullCx) * inv;
      const dy = (miniCy - fullCy) * inv;
      sleeve.style.transform = `translate3d(${dx}px, ${dy}px, 0) scale(${sx}, ${sy})`;
      sleeve.style.borderRadius = `${12 + (8 - 12) * inv}px`;
    } else if (rootRef.current) {
      // Fallback slide when mini art isn't available (e.g. theater video or column open)
      rootRef.current.style.transform = `translate3d(0, ${(1 - clamped) * 100}%, 0)`;
    }
  }, []);

  const applySleeveInnerTransform = useCallback((x: number, scale: number) => {
    artXRef.current = x;
    sleeveScaleRef.current = scale;
    if (sleeveInnerRef.current) {
      sleeveInnerRef.current.style.transform = `translate3d(${x}px, 0, 0) scale(${scale})`;
    }
  }, []);

  // Measure mini + full rects and run critically damped SHEET_SPRING open
  useLayoutEffect(() => {
    miniRectRef.current = usePlayerDock.getState().measureMiniArt();
    if (sleeveRef.current && !column && !theater) {
      const r = sleeveRef.current.getBoundingClientRect();
      if (r.width > 0 && r.height > 0) {
        fullRectRef.current = { left: r.left, top: r.top, width: r.width, height: r.height, radius: 12 };
      }
    }
    applyOpenFraction(0);
    cancelSheetSpring.current = animateSpring({
      from: 0,
      to: 1,
      config: SHEET_SPRING,
      onUpdate: (val) => applyOpenFraction(val),
    });
    return () => {
      cancelSheetSpring.current?.();
      usePlayerDock.getState().setCoversMiniArt(false);
    };
    // Run once on sheet mount
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Paused artwork scale (0.86 <-> 1.0) on SLEEVE_SPRING
  useEffect(() => {
    const target = playing ? 1 : 0.86;
    cancelScaleSpring.current?.();
    cancelScaleSpring.current = animateSpring({
      from: sleeveScaleRef.current,
      to: target,
      config: SLEEVE_SPRING,
      onUpdate: (val) => applySleeveInnerTransform(artXRef.current, val),
    });
    return () => cancelScaleSpring.current?.();
  }, [playing, applySleeveInnerTransform]);

  const dismiss = useCallback(
    (velocityFraction = 0) => {
      if (closingRef.current) return;
      closingRef.current = true;
      // Re-measure mini & full rects before flying back
      miniRectRef.current = usePlayerDock.getState().measureMiniArt();
      if (sleeveRef.current && !column && !theater) {
        sleeveRef.current.style.transform = '';
        const r = sleeveRef.current.getBoundingClientRect();
        if (r.width > 0 && r.height > 0) {
          fullRectRef.current = { left: r.left, top: r.top, width: r.width, height: r.height, radius: 12 };
        }
      } else {
        fullRectRef.current = null;
      }
      cancelSheetSpring.current?.();
      cancelSheetSpring.current = animateSpring({
        from: openFractionRef.current,
        to: 0,
        velocity: velocityFraction,
        config: SHEET_SPRING,
        onUpdate: (val) => applyOpenFraction(val),
        onComplete: () => {
          usePlayerDock.getState().setCoversMiniArt(false);
          setFullScreen(false);
        },
      });
    },
    [applyOpenFraction, column, setFullScreen, theater],
  );

  const wake = () => {
    setIdle(false);
    if (idleTimer.current) clearTimeout(idleTimer.current);
    idleTimer.current = setTimeout(() => setIdle(true), IDLE_MS);
  };
  useEffect(() => {
    wake();
    return () => {
      if (idleTimer.current) clearTimeout(idleTimer.current);
    };
  }, []);

  useEffect(() => {
    const opener = document.activeElement as HTMLElement | null;
    closeRef.current?.focus({ preventScroll: true });
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        if (panelRef.current === 'lyrics') return;
        if ((e.target as HTMLElement | null)?.closest('[role="menu"], [role="dialog"]:not([data-full-screen])')) return;
        e.preventDefault();
        e.stopPropagation();
        dismiss();
      }
    };
    window.addEventListener('keydown', onKey, true);
    return () => {
      window.removeEventListener('keydown', onKey, true);
      if (enteredBrowserFullScreen.current && document.fullscreenElement) void document.exitFullscreen();
      opener?.focus({ preventScroll: true });
    };
  }, [dismiss]);

  useEffect(() => {
    if (pathname !== openedAt.current) setFullScreen(false);
  }, [pathname, setFullScreen]);

  useEffect(() => {
    if (!nowPlaying) setFullScreen(false);
  }, [nowPlaying, setFullScreen]);

  const toggleBrowserFullScreen = () => {
    if (document.fullscreenElement) {
      void document.exitFullscreen();
    } else {
      void document.documentElement.requestFullscreen().then(
        () => (enteredBrowserFullScreen.current = true),
        () => undefined,
      );
    }
  };

  // Drag down on top handle -> live PlayerDock shrink & fly!
  const onHandlePointerDown = (e: PointerEvent<HTMLDivElement>) => {
    if ((e.target as HTMLElement).closest('button')) return;
    cancelSheetSpring.current?.();
    miniRectRef.current = usePlayerDock.getState().measureMiniArt();
    if (sleeveRef.current && !column && !theater) {
      const r = sleeveRef.current.getBoundingClientRect();
      fullRectRef.current = r.width > 0 && r.height > 0 ? { left: r.left, top: r.top, width: r.width, height: r.height, radius: 12 } : null;
    } else {
      fullRectRef.current = null;
    }
    sheetDragStart.current = { id: e.pointerId, y: e.clientY, t: performance.now() };
    e.currentTarget.setPointerCapture(e.pointerId);
  };
  const onHandlePointerMove = (e: PointerEvent<HTMLDivElement>) => {
    const start = sheetDragStart.current;
    if (!start || start.id !== e.pointerId) return;
    const dy = Math.max(0, e.clientY - start.y);
    const travel = Math.max(300, window.innerHeight * 0.65);
    applyOpenFraction(Math.max(0, 1 - dy / travel));
  };
  const onHandlePointerUp = (e: PointerEvent<HTMLDivElement>) => {
    const start = sheetDragStart.current;
    if (!start || start.id !== e.pointerId) return;
    const dy = Math.max(0, e.clientY - start.y);
    const dt = Math.max(0.016, (performance.now() - start.t) / 1000);
    const travel = Math.max(300, window.innerHeight * 0.65);
    sheetDragStart.current = null;
    if (dy > DISMISS_THRESHOLD || dy / dt > 450) {
      dismiss(-(dy / travel) / dt);
    } else {
      cancelSheetSpring.current = animateSpring({
        from: openFractionRef.current,
        to: 1,
        config: SHEET_SPRING,
        onUpdate: (val) => applyOpenFraction(val),
      });
    }
  };

  // Horizontal sleeve swipe -> skip track with LIFT_SPRING snapback
  const onArtPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    cancelArtXSpring.current?.();
    artDragStart.current = { id: e.pointerId, x: e.clientX, t: performance.now() };
    e.currentTarget.setPointerCapture(e.pointerId);
  };
  const onArtPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    const start = artDragStart.current;
    if (!start || start.id !== e.pointerId) return;
    applySleeveInnerTransform((e.clientX - start.x) * 0.35, sleeveScaleRef.current);
  };
  const onArtPointerUp = (e: PointerEvent<HTMLDivElement>) => {
    const start = artDragStart.current;
    if (!start || start.id !== e.pointerId) return;
    const dx = e.clientX - start.x;
    const dt = Math.max(0.016, (performance.now() - start.t) / 1000);
    artDragStart.current = null;
    if (dx <= -SWIPE_SKIP_THRESHOLD && hasNext) next();
    else if (dx >= SWIPE_SKIP_THRESHOLD) previous();
    cancelArtXSpring.current = animateSpring({
      from: artXRef.current,
      to: 0,
      velocity: (dx * 0.35) / dt,
      config: LIFT_SPRING,
      onUpdate: (val) => applySleeveInnerTransform(val, sleeveScaleRef.current),
    });
  };

  if (!nowPlaying) return null;
  const { videoId, title, artist } = nowPlaying;
  const album = track?.album ?? null;
  const hidden = theater && playing && idle ? ' pointer-events-none opacity-0' : '';

  return (
    <div
      ref={rootRef}
      className="fixed inset-0 z-[calc(var(--z-contextual-menus)-2)] isolate flex flex-col overflow-hidden overscroll-contain text-primary"
      role="dialog"
      aria-modal="true"
      aria-label="Now Playing"
      data-full-screen
      data-paused={!playing || undefined}
      onPointerMove={wake}
      onPointerDown={wake}
      onKeyDown={wake}
      style={theater && playing && idle ? { cursor: 'none' } : undefined}
    >
      {/* Backdrop fades in/out with openFraction */}
      <div ref={backdropWrapRef} className="pointer-events-none absolute inset-0 will-change-[opacity]">
        <ArtworkBackdrop artworkUrl={nowPlaying.artworkUrl} playing={playing} />
        <div
          aria-hidden="true"
          className="absolute inset-0 bg-[linear-gradient(180deg,rgb(0_0_0/0.34)_0%,rgb(0_0_0/0.48)_50%,rgb(0_0_0/0.64)_100%)]"
        />
      </div>

      {theater && (
        <div className="absolute inset-0 animate-fade-in bg-black">
          <VideoSurface fit="contain" className="size-full" />
        </div>
      )}

      {/* Top dismiss strip (32px) with drag pill + corner controls */}
      <div
        className={`relative z-2 flex h-12 shrink-0 items-center justify-between px-5 pt-[env(safe-area-inset-top)] transition-opacity duration-300${hidden}${showLyrics ? ' invisible pointer-events-none' : ''}`}
        aria-hidden={showLyrics || undefined}
        onPointerDown={onHandlePointerDown}
        onPointerMove={onHandlePointerMove}
        onPointerUp={onHandlePointerUp}
        onPointerCancel={onHandlePointerUp}
      >
        <button
          ref={closeRef}
          type="button"
          className={chromeButton}
          aria-label="Dismiss player"
          onClick={() => dismiss()}
        >
          <ChevronDown size={20} strokeWidth={2.2} />
        </button>

        <div className="h-[5px] w-9 rounded-pill bg-white/32" aria-hidden="true" />

        <div className="flex items-center gap-2">
          {video && <VideoQuality />}
          {document.fullscreenEnabled && (
            <button
              type="button"
              className={chromeButton}
              aria-label={browserFullScreen ? 'Exit full screen' : 'Enter full screen'}
              onClick={toggleBrowserFullScreen}
            >
              {browserFullScreen ? <Minimize size={17} /> : <Maximize size={17} />}
            </button>
          )}
        </div>
      </div>

      {/* Main content area */}
      <div
        aria-hidden={showLyrics || undefined}
        className={
          `${showLyrics ? 'invisible pointer-events-none ' : ''}` +
          (theater
            ? `relative z-1 mt-auto flex w-full justify-center bg-[linear-gradient(to_top,rgb(0_0_0/0.78),rgb(0_0_0/0.35)_60%,transparent)] px-[30px] pt-24 pb-10 transition-opacity duration-300${hidden}`
            : `relative z-1 mx-auto flex min-h-0 w-full flex-1 flex-col justify-between px-[30px] pb-[calc(24px+env(safe-area-inset-bottom))] ${
                column
                  ? 'max-w-[1120px] min-[900px]:grid min-[900px]:grid-cols-[minmax(0,min(42dvh,420px))_minmax(0,1fr)] min-[900px]:items-center min-[900px]:gap-14'
                  : 'max-w-[560px]'
              }`)
        }
      >
        {/* Left / Main Player Column */}
        <section
          className={`flex min-h-0 flex-col ${
            theater
              ? 'w-[min(640px,100%)]'
              : column
                ? 'contents min-[900px]:flex min-[900px]:h-[min(76dvh,700px)] min-[900px]:flex-col min-[900px]:justify-between'
                : 'h-full justify-between pt-2'
          }`}
          aria-label="Player"
        >
          {column && !theater && (
            <div className="flex h-[60px] shrink-0 items-center gap-3 min-[900px]:hidden">
              <div className="relative size-[54px] shrink-0 overflow-hidden rounded-[8px] bg-white/10 shadow-[0_4px_12px_rgba(0,0,0,0.35)]">
                {nowPlaying.artworkUrl && (
                  <img
                    src={sizedArtwork(nowPlaying.artworkUrl, 120)}
                    alt=""
                    width={54}
                    height={54}
                    referrerPolicy="no-referrer"
                    className="size-full object-cover"
                  />
                )}
              </div>
              <div className="flex min-w-0 flex-1 flex-col">
                <div className="flex min-w-0 items-center gap-1">
                  <span className="truncate type-title-medium text-white">{title}</span>
                  {track?.explicit && <ExplicitBadge size={12} />}
                </div>
                <span className="truncate type-body-medium text-white/70">{artist}</span>
              </div>
              <FavoriteButton
                videoId={nowPlaying.videoId}
                className="grid size-9 shrink-0 place-items-center rounded-full bg-white/12 text-white hover:bg-white/20"
                size={18}
              />
              {track && (
                <TrackMenu
                  track={track}
                  className="grid size-9 shrink-0 place-items-center rounded-full bg-white/12 text-white hover:bg-white/20"
                  placement="below-end"
                />
              )}
            </div>
          )}

          {/* Large Album Artwork with PlayerDock FLIP flight + SLEEVE_SPRING paused scale */}
          {!theater && (
            <div
              onPointerDown={onArtPointerDown}
              onPointerMove={onArtPointerMove}
              onPointerUp={onArtPointerUp}
              onPointerCancel={onArtPointerUp}
              className={`my-auto flex w-full touch-pan-y items-center justify-center ${column ? 'hidden min-[900px]:my-0 min-[900px]:flex' : ''}`}
            >
              <div
                ref={sleeveInnerRef}
                className="flex w-full justify-center will-change-transform"
              >
                <div
                  ref={sleeveRef}
                  className={`relative w-full overflow-hidden rounded-[12px] shadow-[0_18px_44px_rgba(0,0,0,0.5)] will-change-transform ${
                    video ? 'aspect-video bg-black' : 'aspect-square max-h-[min(42dvh,420px)] max-w-[min(42dvh,420px)]'
                  }`}
                >
                  {nowPlaying.artworkUrl && (
                    <img
                      key={nowPlaying.artworkUrl}
                      className={`${artworkLayer} bg-white/10 data-loaded:opacity-100`}
                      src={sizedArtwork(nowPlaying.artworkUrl, 800)}
                      alt=""
                      referrerPolicy="no-referrer"
                      decoding="async"
                      onLoad={(e) => e.currentTarget.setAttribute('data-loaded', '')}
                    />
                  )}
                  {motion && (
                    <MotionArtwork
                      key={motion.url}
                      motion={motion}
                      className="absolute inset-0 size-full rounded-[inherit] object-cover opacity-0 transition-opacity duration-500 ease-out data-ready:opacity-100"
                      playing={playing}
                    />
                  )}
                  {video && <VideoSurface className="absolute inset-0" />}
                </div>
              </div>
            </div>
          )}

          {/* Track Info + Controls Block (fades/slides with openFraction) */}
          <div
            ref={chromeWrapRef}
            className={`shrink-0 will-change-[transform,opacity] ${
              column
                ? 'order-3 min-[900px]:order-none min-[900px]:mt-4'
                : theater
                  ? ''
                  : 'mx-auto w-full max-w-[min(42dvh,420px)]'
            }`}
          >
            <div className={`flex items-center gap-3 ${column ? 'hidden min-[900px]:flex' : ''}`}>
              <div className="flex min-w-0 flex-1 flex-col gap-0.5">
                <div className="flex min-w-0 items-center gap-1.5">
                  <PageLink
                    className={`min-w-0 max-w-full self-start truncate type-title-large text-white ${pageLink}`}
                    href={albumHref(album?.id ?? null)}
                    resolve={() => albumPageFor(videoId, album, [title, artist].filter(Boolean).join(' '))}
                  >
                    {title}
                  </PageLink>
                  {track?.explicit && <ExplicitBadge size={14} />}
                </div>
                <span className="truncate type-body-large text-white/72">
                  {artist && <Credits videoId={videoId} line={artist} artists={track?.artists ?? []} className={pageLink} />}
                  {artist && album?.name && ' — '}
                  {album?.name && (
                    <PageLink
                      className={pageLink}
                      href={albumHref(album.id ?? null)}
                      resolve={() => albumPageFor(videoId, album, [title, artist].filter(Boolean).join(' '))}
                    >
                      {album.name}
                    </PageLink>
                  )}
                </span>
                <NerdStats />
              </div>

              <FavoriteButton
                videoId={nowPlaying.videoId}
                className="grid size-9 shrink-0 place-items-center rounded-full bg-white/12 text-white transition-[background-color,transform] duration-150 ease-out hover:bg-white/20 active:scale-90"
                size={18}
              />
              {track && (
                <TrackMenu
                  track={track}
                  className="grid size-9 shrink-0 place-items-center rounded-full bg-white/12 text-white transition-[background-color,transform] duration-150 ease-out hover:bg-white/20 active:scale-90"
                  placement="above-end"
                />
              )}
            </div>

            <ThinSlider />
            <TransportRow />
            <VolumeRow />
            <PlayerActionRow
              showLyrics={showLyrics}
              showQueue={showQueue}
              onToggleLyrics={() => togglePanel('lyrics')}
              onToggleQueue={() => togglePanel('queue')}
            />
          </div>
        </section>

        {showQueue && (
          <section
            className="my-3 flex min-h-0 flex-1 animate-fade-in flex-col self-stretch [mask-image:linear-gradient(180deg,#000_calc(100%-36px),transparent)] min-[900px]:my-0 min-[900px]:h-[min(76dvh,700px)]"
            aria-label="Up Next"
          >
            <Suspense fallback={null}>
              <UpNext />
            </Suspense>
          </section>
        )}
      </div>

      {showLyrics && (
        <Suspense fallback={null}>
          <ImmersiveLyricsView onExit={() => setPanel(null)} />
        </Suspense>
      )}
    </div>
  );
}
