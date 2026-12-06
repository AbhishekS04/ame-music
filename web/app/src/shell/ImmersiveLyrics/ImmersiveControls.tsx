import { Maximize, Minimize, X } from 'lucide-react';
import {
  BackwardIcon,
  ForwardIcon,
  PauseIcon,
  PlayIcon,
  VolumeIcon,
} from '@/components/icons/Transport';
import { usePlayer } from '@/state/player';
import { useScrubber } from '../useScrubber';

interface ImmersiveControlsProps {
  visible: boolean;
  aaOpen: boolean;
  browserFullScreen: boolean;
  onToggleAa: () => void;
  onToggleBrowserFullScreen: () => void;
  onExit: () => void;
}

/**
 * Unobtrusive glass playback bar for Immersive Lyrics mode.
 * Reuses `useScrubber` and `usePlayer` directly as the single source of truth.
 */
export function ImmersiveControls({
  visible,
  aaOpen,
  browserFullScreen,
  onToggleAa,
  onToggleBrowserFullScreen,
  onExit,
}: ImmersiveControlsProps) {
  const { bar, elapsed, remaining, dragging, handlers } = useScrubber();
  const hasTrack = usePlayer((s) => s.nowPlaying !== null);
  const playing = usePlayer((s) => s.status === 'playing' || s.status === 'buffering');
  const hasNext = usePlayer((s) => s.index + 1 < s.queue.length || s.repeat !== 'off' || (s.autoplay && s.index >= 0));
  const volume = usePlayer((s) => s.volume);
  const muted = usePlayer((s) => s.muted);
  const { togglePlay, next, previous, toggleMute } = usePlayer.getState();

  const level = muted ? 0 : volume;

  return (
    <div
      className={`flex w-full max-w-[460px] flex-col gap-2 rounded-[20px] border border-white/14 bg-black/32 px-4 py-3 text-white shadow-[0_16px_48px_rgba(0,0,0,0.45)] backdrop-blur-2xl transition-opacity duration-300 ${
        visible ? 'opacity-100' : 'pointer-events-none opacity-0'
      }`}
      data-dragging={dragging || undefined}
    >
      {/* Scrubber */}
      <div className="group/scrub flex flex-col">
        <div className="group/hit flex h-6 cursor-pointer touch-none items-center" {...handlers}>
          <div
            className="relative h-[5px] flex-1 overflow-hidden rounded-pill bg-white/24 transition-[height] duration-200 group-hover/hit:h-[7px] group-data-dragging/scrub:h-[7px]"
            aria-hidden="true"
          >
            <div
              ref={bar}
              className="size-full origin-left scale-x-(--progress) rounded-pill bg-white/92 [--progress:0]"
            />
          </div>
        </div>
        <div className="flex justify-between text-[11px] font-medium text-white/58 tabular-nums">
          <span ref={elapsed} />
          <span ref={remaining} />
        </div>
      </div>

      {/* Transport + Utility row */}
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1">
          <button
            type="button"
            onClick={toggleMute}
            aria-label={muted ? 'Unmute' : 'Mute'}
            className="grid size-8 place-items-center rounded-full text-white/70 transition-colors hover:bg-white/12 hover:text-white active:scale-90"
          >
            <VolumeIcon level={level} size={17} />
          </button>
          <button
            type="button"
            onClick={onExit}
            aria-label="Exit immersive lyrics"
            title="Exit immersive lyrics (Esc)"
            className="grid size-8 place-items-center rounded-full text-white/70 transition-colors hover:bg-white/12 hover:text-white active:scale-90"
          >
            <X size={16} />
          </button>
        </div>

        <div className="flex items-center gap-2">
          <button
            type="button"
            disabled={!hasTrack}
            onClick={previous}
            aria-label="Previous"
            className="grid size-9 place-items-center rounded-full text-white/85 transition-[background-color,transform] hover:bg-white/12 hover:text-white active:scale-90 disabled:opacity-40"
          >
            <BackwardIcon size={26} />
          </button>
          <button
            type="button"
            disabled={!hasTrack}
            onClick={togglePlay}
            aria-label={playing ? 'Pause' : 'Play'}
            className="grid size-11 place-items-center rounded-full bg-white/16 text-white transition-[background-color,transform] hover:bg-white/24 active:scale-90 disabled:opacity-40"
          >
            {playing ? <PauseIcon size={28} /> : <PlayIcon size={28} />}
          </button>
          <button
            type="button"
            disabled={!hasTrack || !hasNext}
            onClick={next}
            aria-label="Next"
            className="grid size-9 place-items-center rounded-full text-white/85 transition-[background-color,transform] hover:bg-white/12 hover:text-white active:scale-90 disabled:opacity-40"
          >
            <ForwardIcon size={26} />
          </button>
        </div>

        <div className="flex items-center gap-1">
          <button
            type="button"
            data-aa-trigger
            aria-label="Lyrics appearance settings"
            aria-expanded={aaOpen}
            onClick={onToggleAa}
            className={`grid h-8 px-2.5 place-items-center rounded-full text-[13px] font-bold tracking-tight transition-colors active:scale-90 ${
              aaOpen ? 'bg-white text-black' : 'bg-white/10 text-white/85 hover:bg-white/20 hover:text-white'
            }`}
          >
            Aa
          </button>
          {document.fullscreenEnabled && (
            <button
              type="button"
              onClick={onToggleBrowserFullScreen}
              aria-label={browserFullScreen ? 'Exit full screen' : 'Enter full screen'}
              className="grid size-8 place-items-center rounded-full text-white/70 transition-colors hover:bg-white/12 hover:text-white active:scale-90"
            >
              {browserFullScreen ? <Minimize size={15} /> : <Maximize size={15} />}
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
