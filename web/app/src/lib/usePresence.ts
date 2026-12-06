import { useEffect, useState } from 'react';
import { prefersReducedMotion } from '@/lib/spring';

/**
 * Keeps an element mounted long enough for its CSS exit animation to finish,
 * while remaining immediately interruptible if `present` flips back to `true`.
 * Under `prefers-reduced-motion`, unmounts immediately.
 */
export function usePresence(present: boolean, exitDurationMs: number): { mounted: boolean; exiting: boolean } {
  const [mounted, setMounted] = useState(present);

  useEffect(() => {
    if (present) {
      setMounted(true);
      return;
    }
    if (!mounted) return;
    if (prefersReducedMotion() || exitDurationMs <= 0) {
      setMounted(false);
      return;
    }
    const timer = window.setTimeout(() => setMounted(false), exitDurationMs);
    return () => window.clearTimeout(timer);
  }, [present, mounted, exitDurationMs]);

  return {
    mounted: present || mounted,
    exiting: !present && mounted,
  };
}
