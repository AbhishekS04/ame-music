import { lazy, Suspense } from 'react';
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
  if (!panel || fullScreen) return null;

  return (
    <aside
      className="absolute inset-y-0 right-0 z-(--z-web-chrome) flex w-(--side-panel-width) animate-slide-in flex-col glass-material shadow-glass max-sm:w-full"
      aria-label={panel === 'up-next' ? 'Up Next' : 'Lyrics'}
    >
      <Suspense fallback={null}>
        {panel === 'up-next' ? <UpNext /> : <LyricsPanel />}
      </Suspense>
    </aside>
  );
}
