// @vitest-environment happy-dom
import { beforeEach, describe, expect, it } from 'vitest';
import { useImmersiveSettings } from './immersiveSettings';

describe('useImmersiveSettings', () => {
  beforeEach(() => {
    localStorage.clear();
    useImmersiveSettings.getState().reset();
  });

  it('persists settings updates to localStorage', () => {
    const store = useImmersiveSettings.getState();
    store.setTextSize('editorial');
    store.setAnimationIntensity('cinematic');
    store.setBackgroundIntensity('vivid');
    store.setShowClock(false);
    store.setReducedMotion(true);

    const saved = JSON.parse(localStorage.getItem('ame:immersive-lyrics') ?? '{}');
    expect(saved).toEqual({
      textSize: 'editorial',
      animationIntensity: 'cinematic',
      backgroundIntensity: 'vivid',
      showClock: false,
      reducedMotion: true,
    });
  });

  it('resets all settings back to defaults', () => {
    const store = useImmersiveSettings.getState();
    store.setTextSize('large');
    store.setShowClock(false);
    store.reset();

    const state = useImmersiveSettings.getState();
    expect(state.textSize).toBe('standard');
    expect(state.animationIntensity).toBe('fluid');
    expect(state.backgroundIntensity).toBe('balanced');
    expect(state.showClock).toBe(true);
    expect(state.reducedMotion).toBe(false);
  });
});
