import { memo } from 'react';
import type { LyricLine } from '@/lyrics/model';
import { AnimatedLyricWord } from './AnimatedLyricWord';
import type { ImmersiveAnimationIntensity, ImmersiveTextSize } from './immersiveSettings';
import { getWordPhase, isGap, lineLengthScale } from './lyricTimeline';

export type LineRole = 'prev2' | 'prev1' | 'current' | 'next1' | 'next2';

interface AnimatedLyricLineProps {
  line: LyricLine;
  role: LineRole;
  activeWordIndex: number;
  timeMs: number;
  textSize: ImmersiveTextSize;
  intensity: ImmersiveAnimationIntensity;
  reducedMotion: boolean;
  onSeekLine: (timeMs: number) => void;
  onSeekWord: (startMs: number) => void;
}

const CURRENT_SIZE: Record<ImmersiveTextSize, string> = {
  compact: 'text-[clamp(22px,3.2vw,34px)]',
  standard: 'text-[clamp(26px,4vw,44px)]',
  large: 'text-[clamp(30px,4.8vw,54px)]',
  editorial: 'text-[clamp(34px,5.6vw,64px)]',
};

const SECONDARY_SIZE: Record<ImmersiveTextSize, string> = {
  compact: 'text-[clamp(15px,1.9vw,21px)]',
  standard: 'text-[clamp(17px,2.2vw,24px)]',
  large: 'text-[clamp(19px,2.6vw,28px)]',
  editorial: 'text-[clamp(21px,3vw,32px)]',
};

const ROLE_STYLES: Record<LineRole, string> = {
  prev2: 'opacity-22 -translate-y-1.5 scale-[0.95] text-white/75',
  prev1: 'opacity-42 -translate-y-0.5 scale-[0.98] text-white/85',
  current: 'opacity-100 translate-y-0 scale-100 text-white',
  next1: 'opacity-48 translate-y-0.5 scale-[0.98] text-white/85',
  next2: 'opacity-24 translate-y-1.5 scale-[0.95] text-white/75',
};

/**
 * Renders one lyric line in the contextual hierarchy (previous, current, upcoming).
 * Supports word-synchronized kinetic typography when `line.words` is present,
 * smooth line-level transitions when only line timestamps exist, duet alignment,
 * answering background vocals, and instrumental interlude indicators.
 */
export const AnimatedLyricLine = memo(function AnimatedLyricLine({
  line,
  role,
  activeWordIndex,
  timeMs,
  textSize,
  intensity,
  reducedMotion,
  onSeekLine,
  onSeekWord,
}: AnimatedLyricLineProps) {
  const isCurrent = role === 'current';
  const gap = isGap(line);
  const wordSynced = isCurrent && line.words.length > 0;
  const lengthScale = isCurrent && !gap ? lineLengthScale(line.text) : 1;

  const transitionClass = reducedMotion
    ? 'transition-opacity duration-200'
    : intensity === 'cinematic'
      ? 'transition-[transform,opacity] duration-480 ease-[cubic-bezier(0.22,1,0.36,1)]'
      : intensity === 'fluid'
        ? 'transition-[transform,opacity] duration-380 ease-[cubic-bezier(0.22,1,0.36,1)]'
        : 'transition-[transform,opacity] duration-260 ease-out';

  const entranceClass = reducedMotion
    ? ''
    : isCurrent
      ? intensity === 'cinematic'
        ? 'animate-[immersive-line-in_460ms_cubic-bezier(0.22,1,0.36,1)_both]'
        : intensity === 'fluid'
          ? 'animate-[immersive-line-in_360ms_cubic-bezier(0.22,1,0.36,1)_both]'
          : 'animate-[immersive-line-in_240ms_ease-out_both]'
      : role === 'prev1'
        ? 'animate-[immersive-line-prev_340ms_cubic-bezier(0.22,1,0.36,1)_both]'
        : '';

  if (gap) {
    if (!isCurrent) return <div className="h-6" aria-hidden="true" />;
    return (
      <div
        className="flex items-center justify-center gap-2.5 py-3"
        aria-label="Instrumental interlude"
      >
        {[0, 1, 2].map((dot) => (
          <span
            key={dot}
            className={`size-2.5 rounded-full bg-white/75 ${
              reducedMotion ? '' : 'animate-[matching_1.1s_ease-in-out_infinite_alternate]'
            }`}
            style={!reducedMotion ? { animationDelay: `${dot * 180}ms` } : undefined}
          />
        ))}
      </div>
    );
  }

  return (
    <button
      type="button"
      onClick={() => onSeekLine(line.timeMs)}
      aria-current={isCurrent ? 'true' : undefined}
      className={`group/line w-full max-w-[min(860px,100%)] cursor-pointer rounded-[14px] px-3 py-1.5 text-center font-['Ame_SF_Pro_Display','DM_Sans',system-ui,sans-serif] leading-[1.22] tracking-[-0.02em] text-balance break-words focus-visible:outline-2 focus-visible:outline-offset-4 focus-visible:outline-white ${transitionClass} ${entranceClass} ${
        ROLE_STYLES[role]
      } ${
        isCurrent
          ? `${CURRENT_SIZE[textSize]} font-bold drop-shadow-[0_4px_24px_rgba(0,0,0,0.4)]`
          : `${SECONDARY_SIZE[textSize]} font-semibold hover:opacity-80`
      }`}
    >
      <span
        className={line.alignment === 'end' ? 'block italic' : 'block'}
        style={lengthScale < 1 ? { fontSize: `${lengthScale}em` } : undefined}
      >
        {wordSynced
          ? line.words.map((word, idx) => (
              <span key={`${word.startMs}-${idx}`}>
                {idx > 0 && ' '}
                <AnimatedLyricWord
                  word={word}
                  phase={getWordPhase(word, idx, activeWordIndex, timeMs)}
                  intensity={intensity}
                  reducedMotion={reducedMotion}
                  onSeekWord={onSeekWord}
                />
              </span>
            ))
          : line.text}
      </span>

      {line.background && (
        <span
          className={`mt-1.5 block font-medium text-white/65 ${
            isCurrent ? 'text-[0.62em]' : 'text-[0.78em]'
          }`}
        >
          {line.background.text}
        </span>
      )}
    </button>
  );
});
