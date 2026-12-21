import { memo } from 'react';
import type { LyricWord } from '@/lyrics/model';
import type { ImmersiveAnimationIntensity } from './immersiveSettings';
import type { WordPhase } from './lyricTimeline';

interface AnimatedLyricWordProps {
  word: LyricWord;
  phase: WordPhase;
  intensity: ImmersiveAnimationIntensity;
  reducedMotion: boolean;
  onSeekWord?: (startMs: number) => void;
}

const TIMING_BY_INTENSITY: Record<ImmersiveAnimationIntensity, string> = {
  subtle: 'duration-220 ease-out',
  fluid: 'duration-320 ease-[cubic-bezier(0.22,1,0.36,1)]',
  cinematic: 'duration-420 ease-[cubic-bezier(0.2,1.15,0.36,1)]',
};

/**
 * Single kinetic word for word-synchronized lyrics.
 * Uses GPU-composited opacity and transform transitions rather than per-frame JS blur.
 */
export const AnimatedLyricWord = memo(function AnimatedLyricWord({
  word,
  phase,
  intensity,
  reducedMotion,
  onSeekWord,
}: AnimatedLyricWordProps) {
  const isActive = phase === 'active';
  const isSung = phase === 'sung';

  const motionClass = reducedMotion
    ? 'transition-opacity duration-150'
    : `transition-[transform,opacity,color] ${TIMING_BY_INTENSITY[intensity]}`;

  const transformStyle = reducedMotion
    ? undefined
    : isActive
      ? intensity === 'cinematic'
        ? 'translate3d(0, -1.5px, 0) scale(1.045)'
        : intensity === 'fluid'
          ? 'translate3d(0, -1px, 0) scale(1.028)'
          : 'translate3d(0, 0, 0) scale(1.012)'
      : isSung
        ? 'translate3d(0, 0, 0) scale(1)'
        : 'translate3d(0, 2px, 0) scale(0.985)';

  return (
    <span
      role={onSeekWord ? 'button' : undefined}
      tabIndex={onSeekWord ? -1 : undefined}
      onClick={
        onSeekWord
          ? (e) => {
              e.stopPropagation();
              onSeekWord(word.startMs);
            }
          : undefined
      }
      className={`inline-block origin-center will-change-[transform,opacity] ${motionClass} ${
        onSeekWord ? 'cursor-pointer hover:text-white' : ''
      } ${
        isActive
          ? 'text-white drop-shadow-[0_0_18px_rgba(255,255,255,0.32)]'
          : isSung
            ? 'text-white/84'
            : 'text-white/40'
      }`}
      style={{ transform: transformStyle }}
    >
      {word.text}
    </span>
  );
});
