import { lazy, Suspense, useEffect, useRef } from 'react';
import { usePresence } from '@/lib/usePresence';
import { useUi } from '@/state/ui';

// Loaded the first time the panel opens.
const UpNext = lazy(() => import('./UpNext').then((m) => ({ default: m.UpNext })));
// am-lyrics is large; it loads the first time the panel opens (prompt §3).
const LyricsPanel = lazy(() => import('./LyricsPanel').then((m) => ({ default: m.LyricsPanel })));

/** Up Next / Lyrics glass panel (report §7). */
export function SidePanel() {
  const panel = useUi((s) => s.sidePanel);
  // Hidden under the full-screen player, which has its own lyrics: one am-lyrics at a time.
  const fullScreen = useUi((s) => s.fullScreen);
  const toggleSidePanel = useUi((s) => s.toggleSidePanel);
  const open = Boolean(panel && !fullScreen);
  const lastPanelRef = useRef<'up-next' | 'lyrics'>('up-next');
  if (panel) lastPanelRef.current = panel;

  const { mounted, exiting } = usePresence(open, 260);

  useEffect(() => {
    if (!open) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !e.defaultPrevented) {
        toggleSidePanel(lastPanelRef.current);
      }
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [open, toggleSidePanel]);

  if (!mounted) return null;

  const activePanel = panel ?? lastPanelRef.current;

  return (
    <aside
      className={`absolute inset-y-0 right-0 z-(--z-web-chrome) flex w-(--side-panel-width) flex-col glass-material shadow-glass max-sm:w-full motion-reduce:animate-none ${
        exiting ? 'pointer-events-none animate-slide-out' : 'animate-slide-in'
      }`}
      aria-label={activePanel === 'up-next' ? 'Up Next' : 'Lyrics'}
      aria-hidden={exiting || undefined}
    >
      <Suspense fallback={null}>
        {activePanel === 'up-next' ? <UpNext /> : <LyricsPanel />}
      </Suspense>
    </aside>
  );
}
