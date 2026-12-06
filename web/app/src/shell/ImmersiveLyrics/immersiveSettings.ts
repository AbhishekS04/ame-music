import { create } from 'zustand';
import { safeStorageGet, safeStorageSet } from '@/lib/safe';

export type ImmersiveTextSize = 'compact' | 'standard' | 'large' | 'editorial';
export type ImmersiveAnimationIntensity = 'subtle' | 'fluid' | 'cinematic';
export type ImmersiveBackgroundIntensity = 'subtle' | 'balanced' | 'vivid';

export interface ImmersiveSettingsState {
  textSize: ImmersiveTextSize;
  animationIntensity: ImmersiveAnimationIntensity;
  backgroundIntensity: ImmersiveBackgroundIntensity;
  showClock: boolean;
  reducedMotion: boolean;
  setTextSize: (textSize: ImmersiveTextSize) => void;
  setAnimationIntensity: (animationIntensity: ImmersiveAnimationIntensity) => void;
  setBackgroundIntensity: (backgroundIntensity: ImmersiveBackgroundIntensity) => void;
  setShowClock: (showClock: boolean) => void;
  setReducedMotion: (reducedMotion: boolean) => void;
  reset: () => void;
}

type Saved = Pick<
  ImmersiveSettingsState,
  'textSize' | 'animationIntensity' | 'backgroundIntensity' | 'showClock' | 'reducedMotion'
>;

const STORAGE_KEY = 'ame:immersive-lyrics';

const DEFAULTS: Saved = {
  textSize: 'standard',
  animationIntensity: 'fluid',
  backgroundIntensity: 'balanced',
  showClock: true,
  reducedMotion: false,
};

function load(): Saved {
  try {
    const raw = safeStorageGet(localStorage, STORAGE_KEY);
    if (!raw) return DEFAULTS;
    const parsed = JSON.parse(raw) as Partial<Saved>;
    return {
      textSize:
        parsed.textSize && ['compact', 'standard', 'large', 'editorial'].includes(parsed.textSize)
          ? parsed.textSize
          : DEFAULTS.textSize,
      animationIntensity:
        parsed.animationIntensity && ['subtle', 'fluid', 'cinematic'].includes(parsed.animationIntensity)
          ? parsed.animationIntensity
          : DEFAULTS.animationIntensity,
      backgroundIntensity:
        parsed.backgroundIntensity && ['subtle', 'balanced', 'vivid'].includes(parsed.backgroundIntensity)
          ? parsed.backgroundIntensity
          : DEFAULTS.backgroundIntensity,
      showClock: typeof parsed.showClock === 'boolean' ? parsed.showClock : DEFAULTS.showClock,
      reducedMotion: typeof parsed.reducedMotion === 'boolean' ? parsed.reducedMotion : DEFAULTS.reducedMotion,
    };
  } catch {
    return DEFAULTS;
  }
}

export const useImmersiveSettings = create<ImmersiveSettingsState>()((set, get) => {
  const save = (patch: Partial<Saved>) => {
    set(patch);
    const { textSize, animationIntensity, backgroundIntensity, showClock, reducedMotion } = get();
    safeStorageSet(
      localStorage,
      STORAGE_KEY,
      JSON.stringify({ textSize, animationIntensity, backgroundIntensity, showClock, reducedMotion }),
    );
  };

  return {
    ...load(),
    setTextSize: (textSize) => save({ textSize }),
    setAnimationIntensity: (animationIntensity) => save({ animationIntensity }),
    setBackgroundIntensity: (backgroundIntensity) => save({ backgroundIntensity }),
    setShowClock: (showClock) => save({ showClock }),
    setReducedMotion: (reducedMotion) => save({ reducedMotion }),
    reset: () => save(DEFAULTS),
  };
});
