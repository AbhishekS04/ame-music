import { lazy, Suspense, useEffect } from 'react';
import { resumeSession } from '@/party/listenTogether';
import { startPartySync } from '@/party/partySync';
import { useDiscordPresence } from '@/playback/discordPresence';
import { startHistoryReporting } from '@/playback/historyReporting';
import { startLivePresence } from '@/playback/livePresence';
import { Outlet, useLocation } from 'react-router';
import { PrefetchLink } from '@/components/PrefetchLink';
import { config } from '@/config';
import { hasProxy } from '@/extension/transport';
import { useExtension } from '@/extension/useExtension';
import { isMobileBrowser } from '@/lib/platform';
import { usePresence } from '@/lib/usePresence';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { useKeyboardShortcuts } from './useKeyboardShortcuts';
import { Banner, bannerButtonClass } from './Banner';
import { FloatingBottomBar } from './FloatingBottomBar';
import { FrostedTopBar } from './FrostedTopBar';
import { MiniPlayer } from './MiniPlayer';
import { SidePanel } from './SidePanel';

const mobile = isMobileBrowser();

// Loaded the first time Now Playing opens.
const FullScreenPlayer = lazy(() => import('./FullScreenPlayer').then((m) => ({ default: m.FullScreenPlayer })));

/**
 * Mobile-matched app frame:
 * - Floating frosted top bar (back button on subpages + account avatar)
 * - Full-width scrolling content with bottom fade scrim
 * - Floating pill MiniPlayer above the 5-tab FloatingBottomBar
 * - Full-screen NowPlayingScreen sheet
 */
export function AppShell() {
  useKeyboardShortcuts();
  useDiscordPresence();

  useEffect(() => {
    resumeSession();
    return startPartySync();
  }, []);
  useEffect(() => startHistoryReporting(), []);
  useEffect(() => startLivePresence(), []);

  const { pathname } = useLocation();
  const extension = useExtension();
  const bannerDismissed = useUi((s) => s.installBannerDismissed);
  const dismissBanner = useUi((s) => s.dismissInstallBanner);
  const fullScreen = useUi((s) => s.fullScreen);
  const hasNowPlaying = usePlayer((s) => s.nowPlaying !== null);

  const showExtensionBanner = !mobile && extension.state === 'missing' && !hasProxy() && !bannerDismissed;
  const bannerPresence = usePresence(mobile || showExtensionBanner, 180);

  let banner = null;
  if (mobile) {
    banner = (
      <Banner
        title="Ame is better in the app."
        detail="Phone browsers can’t run the Ame extension. The Android app has everything."
        action={
          <a className={bannerButtonClass} href={config.androidAppUrl} target="_blank" rel="noreferrer">
            Get the App
          </a>
        }
      />
    );
  } else if (bannerPresence.mounted) {
    banner = (
      <Banner
        exiting={bannerPresence.exiting}
        title="Play YouTube Music with the Ame extension."
        detail="Playback, YouTube Music sign-in, Spotify and Discord need the extension. Addons and lyrics work without it."
        action={
          <PrefetchLink className={bannerButtonClass} to="/extension">
            Get the Extension
          </PrefetchLink>
        }
        onDismiss={dismissBanner}
      />
    );
  }

  return (
    <div className="grid h-full grid-rows-[minmax(0,1fr)_auto]">
      <div className="relative min-h-0 overflow-hidden">
        <FrostedTopBar />

        <main
          id="scrollable-page"
          className="absolute inset-0 overflow-x-hidden overflow-y-auto [scrollbar-gutter:stable] data-tint:bg-(--page-tint) data-tint:transition-[background-color] data-tint:duration-300 data-tint:ease-out"
        >
          <div
            key={pathname}
            className={`min-h-full animate-route-enter motion-reduce:animate-none pt-[calc(var(--top-bar-height)+8px+env(safe-area-inset-top))] ${
              hasNowPlaying
                ? 'pb-[calc(var(--bottom-bar-height)+var(--mini-player-height)+var(--player-bottom-offset)+36px+env(safe-area-inset-bottom))]'
                : 'pb-[calc(var(--bottom-bar-height)+var(--player-bottom-offset)+28px+env(safe-area-inset-bottom))]'
            }`}
          >
            <Outlet />
          </div>
        </main>

        {/* Soft top fade scrim behind the floating FrostedTopBar */}
        <div
          aria-hidden="true"
          className="pointer-events-none fixed inset-x-0 top-0 z-[calc(var(--z-web-chrome)-2)] h-[calc(var(--top-bar-height)+18px+env(safe-area-inset-top))] bg-[linear-gradient(to_bottom,var(--page-tint,var(--pageBG))_20%,color-mix(in_srgb,var(--page-tint,var(--pageBG))_60%,transparent)_62%,transparent)]"
        />

        {/* Soft bottom fade scrim behind the floating MiniPlayer & FloatingBottomBar (BottomFadeScrim.kt) */}
        <div
          aria-hidden="true"
          className="pointer-events-none fixed inset-x-0 bottom-0 z-[calc(var(--z-web-chrome)-2)] h-32 bg-[linear-gradient(to_top,var(--page-tint,var(--pageBG))_18%,color-mix(in_srgb,var(--page-tint,var(--pageBG))_65%,transparent)_58%,transparent)]"
        />

        <div className="pointer-events-none fixed inset-x-0 bottom-[calc(var(--player-bottom-offset)+env(safe-area-inset-bottom))] z-(--z-web-chrome) flex flex-col items-center gap-2 px-4">
          <MiniPlayer />
          <FloatingBottomBar />
        </div>
        <SidePanel />
      </div>

      {banner}

      {fullScreen && (
        <Suspense fallback={null}>
          <FullScreenPlayer />
        </Suspense>
      )}
    </div>
  );
}
