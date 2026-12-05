/**
 * Critically/under-damped spring solver matching Jetpack Compose's
 * `spring(dampingRatio, stiffness, visibilityThreshold)` physics.
 */

export interface SpringConfig {
  stiffness: number;
  dampingRatio: number;
  /** Threshold below which the spring snaps to rest (default 0.001). */
  threshold?: number;
}

/** Compose's `GlassSpring` (FloatingBottomBar.kt): 1 soft overshoot, ~330ms. */
export const GLASS_SPRING: SpringConfig = {
  stiffness: 320,
  dampingRatio: 0.72,
  threshold: 0.2,
};

/** Compose's `PlayerSheetMotion` (PlayerSheetMotion.kt): critically damped, ~450ms. */
export const SHEET_SPRING: SpringConfig = {
  stiffness: 195,
  dampingRatio: 1.0,
  threshold: 0.5,
};

/** Compose's paused sleeve scale (`DampingRatioLowBouncy`, `StiffnessLow`). */
export const SLEEVE_SPRING: SpringConfig = {
  stiffness: 200,
  dampingRatio: 0.75,
  threshold: 0.001,
};

/** Compose's MiniPlayer lift settle (`dampingRatio = 0.65f, StiffnessMediumLow`). */
export const LIFT_SPRING: SpringConfig = {
  stiffness: 400,
  dampingRatio: 0.65,
  threshold: 0.2,
};

export function prefersReducedMotion(): boolean {
  return typeof window !== 'undefined' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

/**
 * Runs a rAF spring simulation from `from` to `to` with optional `initialVelocity` (units/sec).
 * Returns a cancel function. Calls `onUpdate(value, velocity)` each frame and `onComplete()` at rest.
 */
export function animateSpring({
  from,
  to,
  velocity = 0,
  config,
  onUpdate,
  onComplete,
}: {
  from: number;
  to: number;
  velocity?: number;
  config: SpringConfig;
  onUpdate: (value: number, velocity: number) => void;
  onComplete?: () => void;
}): () => void {
  const threshold = config.threshold ?? 0.001;
  if (prefersReducedMotion() || (Math.abs(to - from) <= threshold && Math.abs(velocity) <= threshold)) {
    onUpdate(to, 0);
    onComplete?.();
    return () => {};
  }

  let x = from;
  let v = velocity;
  let lastTime = performance.now();
  let rafId = 0;
  let cancelled = false;

  const { stiffness: k, dampingRatio: zeta } = config;
  // c = 2 * zeta * sqrt(k) (unit mass m = 1)
  const c = 2 * zeta * Math.sqrt(k);

  const step = (now: number) => {
    if (cancelled) return;
    // Clamp dt to 32ms so tab-switches never explode the integration.
    const dt = Math.min((now - lastTime) / 1000, 0.032);
    lastTime = now;

    // Sub-step 2x for high-stiffness stability
    const subDt = dt / 2;
    for (let i = 0; i < 2; i++) {
      const displacement = x - to;
      const force = -k * displacement - c * v;
      v += force * subDt;
      x += v * subDt;
    }

    if (Math.abs(x - to) <= threshold && Math.abs(v) <= threshold * 10) {
      onUpdate(to, 0);
      onComplete?.();
      return;
    }

    onUpdate(x, v);
    rafId = requestAnimationFrame(step);
  };

  rafId = requestAnimationFrame(step);
  return () => {
    cancelled = true;
    cancelAnimationFrame(rafId);
  };
}
