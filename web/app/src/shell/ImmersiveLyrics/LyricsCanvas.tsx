import { Loader2 } from 'lucide-react';
import { getBridge } from '@/extension/bridge';
import type { LyricLine } from '@/lyrics/model';
import { sourceById, type LyricsSourceId } from '@/lyrics/sources';
import type { ImmersiveAnimationIntensity, ImmersiveTextSize } from './immersiveSettings';
import { AnimatedLyricLine } from './AnimatedLyricLine';
import { getContextWindow } from './lyricTimeline';

interface LyricsCanvasProps {
  lines: LyricLine[];
  synced: boolean;
  loading: boolean;
  pickedSource: LyricsSourceId | undefined;
  ungrantedOrigins: string[];
  activeLineIndex: number;
  activeWordIndex: number;
  timeMs: number;
  textSize: ImmersiveTextSize;
  intensity: ImmersiveAnimationIntensity;
  reducedMotion: boolean;
  onSeekMs: (ms: number) => void;
  onOpenSettings: () => void;
}

const UNSYNCED_SIZE: Record<ImmersiveTextSize, string> = {
  compact: 'text-[17px] sm:text-[19px]',
  standard: 'text-[20px] sm:text-[23px]',
  large: 'text-[23px] sm:text-[27px]',
  editorial: 'text-[26px] sm:text-[31px]',
};

/**
 * Central editorial lyric stage.
 * - Synced: 5-tier contextual hierarchy (prev2, prev1, current, next1, next2)
 *   centered vertically so the active line never causes layout jumps.
 * - Unsynced: clean, scrollable editorial lyrics with subtle top/bottom fade.
 * - Loading / Missing / Permission: graceful fallback preserving the immersive canvas.
 */
export function LyricsCanvas({
  lines,
  synced,
  loading,
  pickedSource,
  ungrantedOrigins,
  activeLineIndex,
  activeWordIndex,
  timeMs,
  textSize,
  intensity,
  reducedMotion,
  onSeekMs,
  onOpenSettings,
}: LyricsCanvasProps) {
  if (loading && lines.length === 0) {
    return (
      <div className="flex flex-1 flex-col items-center justify-center gap-3 text-white/70">
        <Loader2 size={24} className="animate-spin" />
        <span className="text-[13px] font-medium tracking-wide text-white/55">Finding lyrics…</span>
      </div>
    );
  }

  if (lines.length === 0) {
    return (
      <div className="flex flex-1 flex-col items-center justify-center gap-3 px-6 text-center">
        <p className="font-['Ame_SF_Pro_Display','DM_Sans',system-ui,sans-serif] text-[22px] font-semibold text-white/88 sm:text-[26px]">
          {pickedSource ? `Not on ${sourceById(pickedSource)?.label ?? 'this provider'}` : 'Lyrics unavailable'}
        </p>
        <p className="max-w-[380px] text-[14px] leading-relaxed text-white/58">
          {pickedSource
            ? 'This provider did not return lyrics for this track. Try switching to Auto or another source.'
            : 'No synchronized or plain lyrics were found for this track.'}
        </p>
        {ungrantedOrigins.length > 0 && (
          <button
            type="button"
            onClick={() => void getBridge()?.call('lyrics.requestPermissions', { origins: ungrantedOrigins })}
            className="mt-1 rounded-full bg-white/16 px-4 py-2 text-[13px] font-medium text-white transition-colors hover:bg-white/24"
          >
            Allow extension lyric sources
          </button>
        )}
        <button
          type="button"
          onClick={onOpenSettings}
          className="mt-1 rounded-full border border-white/18 bg-white/8 px-4 py-1.5 text-[12px] font-medium text-white/80 transition-colors hover:bg-white/16 hover:text-white"
        >
          Switch lyric source
        </button>
      </div>
    );
  }

  if (!synced) {
    return (
      <div className="flex min-h-0 w-full flex-1 flex-col items-center overflow-y-auto px-6 py-8 [mask-image:linear-gradient(180deg,transparent,black_12%,black_88%,transparent)]">
        <span className="mb-5 rounded-full border border-white/14 bg-white/8 px-3 py-1 text-[11px] font-medium tracking-wide text-white/60 uppercase">
          Unsynced lyrics
        </span>
        <div className="flex w-full max-w-[720px] flex-col items-center gap-3.5 pb-12 text-center">
          {lines.map((l, idx) => (
            <p
              key={idx}
              className={`font-['Ame_SF_Pro_Display','DM_Sans',system-ui,sans-serif] leading-[1.35] font-semibold text-white/86 ${UNSYNCED_SIZE[textSize]}`}
            >
              {l.text || '\u00A0'}
            </p>
          ))}
        </div>
      </div>
    );
  }

  const win = getContextWindow(lines, activeLineIndex);

  return (
    <div
      className="flex min-h-0 w-full flex-1 flex-col items-center justify-center px-4 sm:px-8"
      aria-live="polite"
      aria-atomic="false"
    >
      <div className="flex w-full max-w-[920px] flex-col items-center justify-center gap-2.5 sm:gap-3.5">
        {/* Previous 2 */}
        <div className="hidden min-h-[34px] w-full items-center justify-center md:flex">
          {win.prev2 && (
            <AnimatedLyricLine
              key={`p2-${win.activeIndex - 2}-${win.prev2.timeMs}`}
              line={win.prev2}
              role="prev2"
              activeWordIndex={-1}
              timeMs={timeMs}
              textSize={textSize}
              intensity={intensity}
              reducedMotion={reducedMotion}
              onSeekLine={onSeekMs}
              onSeekWord={onSeekMs}
            />
          )}
        </div>

        {/* Previous 1 */}
        <div className="flex min-h-[42px] w-full items-center justify-center sm:min-h-[48px]">
          {win.prev1 && (
            <AnimatedLyricLine
              key={`p1-${win.activeIndex - 1}-${win.prev1.timeMs}`}
              line={win.prev1}
              role="prev1"
              activeWordIndex={-1}
              timeMs={timeMs}
              textSize={textSize}
              intensity={intensity}
              reducedMotion={reducedMotion}
              onSeekLine={onSeekMs}
              onSeekWord={onSeekMs}
            />
          )}
        </div>

        {/* Current active lyric */}
        <div className="flex min-h-[76px] w-full items-center justify-center py-1 sm:min-h-[96px]">
          {win.current ? (
            <AnimatedLyricLine
              key={`curr-${win.activeIndex}-${win.current.timeMs}`}
              line={win.current}
              role="current"
              activeWordIndex={activeWordIndex}
              timeMs={timeMs}
              textSize={textSize}
              intensity={intensity}
              reducedMotion={reducedMotion}
              onSeekLine={onSeekMs}
              onSeekWord={onSeekMs}
            />
          ) : (
            <div className="flex items-center gap-2.5 py-3" aria-label="Intro">
              {[0, 1, 2].map((dot) => (
                <span
                  key={dot}
                  className={`size-2 rounded-full bg-white/55 ${
                    reducedMotion ? '' : 'animate-[matching_1.1s_ease-in-out_infinite_alternate]'
                  }`}
                  style={!reducedMotion ? { animationDelay: `${dot * 180}ms` } : undefined}
                />
              ))}
            </div>
          )}
        </div>

        {/* Upcoming 1 */}
        <div className="flex min-h-[42px] w-full items-center justify-center sm:min-h-[48px]">
          {win.next1 && (
            <AnimatedLyricLine
              key={`n1-${win.activeIndex + 1}-${win.next1.timeMs}`}
              line={win.next1}
              role="next1"
              activeWordIndex={-1}
              timeMs={timeMs}
              textSize={textSize}
              intensity={intensity}
              reducedMotion={reducedMotion}
              onSeekLine={onSeekMs}
              onSeekWord={onSeekMs}
            />
          )}
        </div>

        {/* Upcoming 2 */}
        <div className="hidden min-h-[34px] w-full items-center justify-center md:flex">
          {win.next2 && (
            <AnimatedLyricLine
              key={`n2-${win.activeIndex + 2}-${win.next2.timeMs}`}
              line={win.next2}
              role="next2"
              activeWordIndex={-1}
              timeMs={timeMs}
              textSize={textSize}
              intensity={intensity}
              reducedMotion={reducedMotion}
              onSeekLine={onSeekMs}
              onSeekWord={onSeekMs}
            />
          )}
        </div>
      </div>
    </div>
  );
}
