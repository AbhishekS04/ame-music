import { ChevronDown } from 'lucide-react';
import { useCallback, useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { onUngrantedChange, ungrantedOrigins } from '@/lyrics/http';
import type { SourceState } from '@/lyrics/repository';
import type { LyricsSourceId } from '@/lyrics/sources';
import { useLyrics, useLyricsUi } from '@/lyrics/useLyrics';
import { getAudio, getPlayhead, usePlayer } from '@/state/player';
import { LyricsSettings } from '../LyricsSettings';
import { ArtworkBackground } from './ArtworkBackground';
import { ClockDisplay } from './ClockDisplay';
import { FloatingArtwork } from './FloatingArtwork';
import { ImmersiveControls } from './ImmersiveControls';
import { ImmersiveSettings } from './ImmersiveSettings';
import { useImmersiveSettings } from './immersiveSettings';
import { LyricsCanvas } from './LyricsCanvas';
import { useArtworkTheme } from './useArtworkTheme';
import { usePlaybackSync } from './usePlaybackSync';

const NO_STATES: Partial<Record<LyricsSourceId, SourceState>> = {};
const IDLE_HIDE_MS = 4000;

function useReducedMotionSystem(): boolean {
  return useSyncExternalStore(
    (onChange) => {
      const mql = typeof matchMedia === 'function' ? matchMedia('(prefers-reduced-motion: reduce)') : null;
      mql?.addEventListener('change', onChange);
      return () => mql?.removeEventListener('change', onChange);
    },
    () => (typeof matchMedia === 'function' ? matchMedia('(prefers-reduced-motion: reduce)').matches : false),
    () => false,
  );
}

function useUngranted(): string[] {
  return useSyncExternalStore(
    onUngrantedChange,
    () => [...ungrantedOrigins].join(','),
    () => '',
  )
    .split(',')
    .filter(Boolean);
}

function useBrowserFullScreen(): boolean {
  return useSyncExternalStore(
    (onChange) => {
      document.addEventListener('fullscreenchange', onChange);
      return () => document.removeEventListener('fullscreenchange', onChange);
    },
    () => document.fullscreenElement !== null,
    () => false,
  );
}

interface ImmersiveLyricsViewProps {
  onExit: () => void;
}

/**
 * Meowify Immersive Lyrics — full-screen cinematic lyrics & Now Playing experience.
 * Driven by the existing `usePlayer` playback engine and `useLyrics` provider pipeline.
 */
export function ImmersiveLyricsView({ onExit }: ImmersiveLyricsViewProps) {
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  const videoId = nowPlaying?.videoId ?? '';

  const lyrics = useLyrics();
  const result = lyrics.data;
  const lines = result?.lines ?? [];
  const synced = result?.synced ?? false;

  const pickedSource = useLyricsUi((s) => (videoId ? s.picked[videoId] : undefined));
  const sourceStates = useLyricsUi((s) => (videoId ? s.states[videoId] : undefined)) ?? NO_STATES;
  const pickSource = useLyricsUi((s) => s.pick);
  const ungranted = useUngranted();

  const settings = useImmersiveSettings();
  const systemReduced = useReducedMotionSystem();
  const reducedMotion = settings.reducedMotion || systemReduced;

  const theme = useArtworkTheme(nowPlaying?.artworkUrl);
  const { activeLineIndex, activeWordIndex, timeMs } = usePlaybackSync(lines, synced);

  const [aaOpen, setAaOpen] = useState(false);
  const [providerSettingsOpen, setProviderSettingsOpen] = useState(false);
  const [idle, setIdle] = useState(false);
  const [isTouch, setIsTouch] = useState(false);
  const idleTimer = useRef<number | null>(null);
  const dialogRef = useRef<HTMLDivElement>(null);
  const browserFullScreen = useBrowserFullScreen();

  const wake = useCallback(() => {
    setIdle(false);
    if (idleTimer.current) window.clearTimeout(idleTimer.current);
    idleTimer.current = window.setTimeout(() => setIdle(true), IDLE_HIDE_MS);
  }, []);

  useEffect(() => {
    wake();
    return () => {
      if (idleTimer.current) window.clearTimeout(idleTimer.current);
    };
  }, [wake]);

  useEffect(() => {
    const opener = document.activeElement as HTMLElement | null;
    dialogRef.current?.focus({ preventScroll: true });
    return () => {
      opener?.focus({ preventScroll: true });
    };
  }, []);

  // Keyboard navigation: Escape exits immersive mode; Left/Right seeks 5s.
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.defaultPrevented || e.altKey) return;
      const target = e.target as HTMLElement | null;
      if (target && (target.isContentEditable || /^(INPUT|TEXTAREA|SELECT)$/.test(target.tagName))) return;

      if (e.key === 'Escape') {
        if (aaOpen || providerSettingsOpen) return;
        e.preventDefault();
        e.stopPropagation();
        onExit();
        return;
      }

      if (!e.metaKey && !e.ctrlKey && (e.key === 'ArrowLeft' || e.key === 'ArrowRight')) {
        if (target?.closest('[role="slider"]')) return;
        e.preventDefault();
        const player = usePlayer.getState();
        const currentSec = (player.mixing ? getPlayhead()?.sec : getAudio()?.currentTime) ?? 0;
        const delta = e.key === 'ArrowRight' ? 5 : -5;
        player.seek(Math.max(0, currentSec + delta));
        wake();
      }
    };

    window.addEventListener('keydown', onKeyDown, true);
    return () => window.removeEventListener('keydown', onKeyDown, true);
  }, [aaOpen, providerSettingsOpen, onExit, wake]);

  const handleSeekMs = useCallback((ms: number) => {
    usePlayer.getState().seek(Math.max(0, ms / 1000));
  }, []);

  const toggleBrowserFullScreen = useCallback(() => {
    if (document.fullscreenElement) {
      void document.exitFullscreen();
    } else {
      void document.documentElement.requestFullscreen().catch(() => undefined);
    }
  }, []);

  if (!nowPlaying) return null;

  const controlsVisible = !idle || !playing || aaOpen || isTouch;

  return (
    <div
      ref={dialogRef}
      tabIndex={-1}
      role="dialog"
      aria-modal="true"
      aria-label="Immersive Lyrics"
      data-immersive-lyrics
      onPointerMove={(e) => {
        if (e.pointerType === 'touch') setIsTouch(true);
        else setIsTouch(false);
        wake();
      }}
      onPointerDown={(e) => {
        if (e.pointerType === 'touch') setIsTouch(true);
        wake();
      }}
      className={`fixed inset-0 z-[calc(var(--z-contextual-menus)-1)] isolate flex flex-col overflow-hidden overscroll-none text-white outline-none select-none ${
        reducedMotion ? '' : 'animate-fade-in'
      }`}
      style={!controlsVisible && playing ? { cursor: 'none' } : undefined}
    >
      {/* Dynamic album-art & ambient-light background */}
      <ArtworkBackground
        artworkUrl={nowPlaying.artworkUrl}
        theme={theme}
        playing={playing}
        intensity={settings.backgroundIntensity}
        reducedMotion={reducedMotion}
      />

      {/* Top bar: Dismiss button + centered Clock & Date */}
      <header className="relative z-10 flex shrink-0 items-start justify-between px-4 pt-[max(16px,env(safe-area-inset-top))] sm:px-6">
        <button
          type="button"
          onClick={onExit}
          aria-label="Return to player"
          title="Return to player (Esc)"
          className={`grid size-10 place-items-center rounded-full border border-white/12 bg-black/24 text-white/85 backdrop-blur-xl transition-[opacity,background-color,transform] duration-250 hover:bg-black/40 hover:text-white active:scale-90 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white ${
            controlsVisible ? 'opacity-100' : 'pointer-events-none opacity-0'
          }`}
        >
          <ChevronDown size={20} strokeWidth={2.2} />
        </button>

        <div className="pt-1">
          <ClockDisplay visible={settings.showClock} />
        </div>

        {/* Right spacer to keep clock centered */}
        <div className="size-10" aria-hidden="true" />
      </header>

      {/* Center stage: Live synchronized lyrics */}
      <main className="relative z-10 flex min-h-0 flex-1 flex-col">
        <LyricsCanvas
          lines={lines}
          synced={synced}
          loading={lyrics.isPending && lyrics.fetchStatus !== 'idle'}
          pickedSource={pickedSource}
          ungrantedOrigins={ungranted}
          activeLineIndex={activeLineIndex}
          activeWordIndex={activeWordIndex}
          timeMs={timeMs}
          textSize={settings.textSize}
          intensity={settings.animationIntensity}
          reducedMotion={reducedMotion}
          onSeekMs={handleSeekMs}
          onOpenSettings={() => setAaOpen(true)}
        />
      </main>

      {/* Bottom dock: Controls (dead-center on md+) + Floating miniature artwork */}
      <footer className="relative z-20 flex shrink-0 items-end gap-3 px-4 pb-[max(16px,env(safe-area-inset-bottom))] sm:px-6 sm:pb-[max(22px,env(safe-area-inset-bottom))] md:grid md:grid-cols-[minmax(0,1fr)_min(460px,54vw)_minmax(0,1fr)] md:gap-4">
        <div className="hidden md:block" aria-hidden="true" />

        <div className="flex min-w-0 flex-1 justify-center">
          <ImmersiveControls
            visible={controlsVisible}
            aaOpen={aaOpen}
            browserFullScreen={browserFullScreen}
            onToggleAa={() => setAaOpen((v) => !v)}
            onToggleBrowserFullScreen={toggleBrowserFullScreen}
            onExit={onExit}
          />
        </div>

        <div className="flex shrink-0 justify-end">
          <FloatingArtwork
            artworkUrl={nowPlaying.artworkUrl}
            title={nowPlaying.title}
            artist={nowPlaying.artist}
            theme={theme}
            onClick={() => {
              wake();
              if (idle) return;
              setAaOpen(false);
            }}
          />
        </div>
      </footer>

      {/* Aa Appearance & Source Popover */}
      <ImmersiveSettings
        open={aaOpen}
        onClose={() => setAaOpen(false)}
        currentSource={result?.source ?? null}
        pickedSource={pickedSource}
        sourceStates={sourceStates}
        onPickSource={(src) => pickSource(videoId, src)}
        onOpenProviderSettings={() => setProviderSettingsOpen(true)}
      />

      {providerSettingsOpen && <LyricsSettings onClose={() => setProviderSettingsOpen(false)} />}
    </div>
  );
}
