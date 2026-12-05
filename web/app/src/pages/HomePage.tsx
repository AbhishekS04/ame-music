import { useQuery } from '@tanstack/react-query';
import { useEffect, useMemo, useRef } from 'react';
import { AmeWordmark } from '@/components/icons/LogoMark';
import { Shelves, TrackShelf } from '@/components/music/ShelfView';
import { LoadError, LoadMoreError, NeedsExtension } from '@/components/music/States';
import { fetchRadio } from '@/data/music/api';
import { useExplore, useHome, useLibrary, useYouTubeReady } from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { useLocalHistory } from '@/playback/localHistory';
import { HomeSkeleton } from '@/skeletons/PageSkeletons';
import { ShelfSkeleton } from '@/skeletons/ShelfSkeleton';

const RECENT_TITLE = 'Recents';
const QUICK_PICKS_TITLE = 'Quick picks';
const RECENT_LIMIT = 20;
const QUICK_PICKS_LIMIT = 20;
const RECENT_SOURCE = { title: RECENT_TITLE, type: 'home' as const };
const QUICK_PICKS_SOURCE = { title: QUICK_PICKS_TITLE, type: 'home' as const };

function HomeTitle() {
  return (
    <div className="mx-(--body-gutter) pt-2 pb-3.5">
      <h1 className="sr-only">Ame</h1>
      <AmeWordmark height={39} className="text-primary" />
    </div>
  );
}

/**
 * Listening history, newest first: merges locally played tracks (works signed
 * out too) with the signed-in account's YouTube Music history.
 */
function useRecentlyPlayed(): Track[] {
  const local = useLocalHistory((s) => s.tracks);
  const history = useLibrary('recent');
  const remote = history.data?.pages[0]?.data.tracks ?? [];
  return useMemo(() => {
    const seen = new Set<string>();
    const merged: Track[] = [];
    for (const track of [...local, ...remote]) {
      if (seen.has(track.videoId)) continue;
      seen.add(track.videoId);
      merged.push(track);
      if (merged.length >= RECENT_LIMIT) break;
    }
    return merged;
  }, [local, remote]);
}

/**
 * Quick picks for signed-out (or sparse) feeds: seeded from the latest played
 * track's YouTube Music radio, falling back to Explore's trending tracks when
 * nothing has been played yet.
 */
function useQuickPicks(seedVideoId: string | undefined, enabled: boolean): Track[] {
  const { ready } = useYouTubeReady();
  const radio = useQuery({
    queryKey: ['music', 'quick-picks', seedVideoId],
    queryFn: () => fetchRadio(seedVideoId!),
    enabled: enabled && ready && Boolean(seedVideoId),
    staleTime: 10 * 60_000,
  });
  const fromRadio = useMemo(
    () => (radio.data?.candidates ?? []).map((c) => c.track).filter((t) => t.videoId !== seedVideoId),
    [radio.data, seedVideoId],
  );
  const needsExploreFallback = enabled && (!seedVideoId || (radio.isFetched && fromRadio.length === 0));
  const explore = useExplore(needsExploreFallback);

  return useMemo(() => {
    if (!enabled) return [];
    if (fromRadio.length > 0) return fromRadio.slice(0, QUICK_PICKS_LIMIT);

    if (explore.data) {
      const trackShelf = explore.data.find((s) => s.layout === 'tracks');
      if (trackShelf) {
        return trackShelf.items
          .filter((i) => i.kind === 'song' || i.kind === 'video')
          .slice(0, QUICK_PICKS_LIMIT)
          .map((item) => ({
            videoId: item.id,
            title: item.title,
            artists: item.artists,
            album: item.album,
            durationSec: item.durationSec,
            explicit: item.explicit,
            thumbnail: item.thumbnail,
            index: null,
            plays: null,
          }));
      }
    }
    return [];
  }, [enabled, fromRadio, explore.data]);
}

/** YouTube Music's home feed, as Apple's Home: shelf after shelf, more as you scroll. */
export default function HomePage() {
  const { missing } = useYouTubeReady();
  const home = useHome();
  const recent = useRecentlyPlayed();
  const sentinel = useRef<HTMLDivElement>(null);

  const rawShelves = useMemo(
    () =>
      (home.data?.pages ?? [])
        .flatMap((page) => page.data)
        .filter((shelf) => !(recent.length > 0 && shelf.title.trim().toLowerCase() === 'recently played')),
    [home.data, recent.length],
  );
  const hasTracksShelf = rawShelves.some((s) => s.layout === 'tracks');
  const quickPicks = useQuickPicks(recent[0]?.videoId, Boolean(home.data) && !hasTracksShelf);

  // Loads the next shelves before the bottom comes into view; after a failed
  // page it waits for Try Again rather than retrying on every scroll.
  useEffect(() => {
    const el = sentinel.current;
    if (!el || !home.hasNextPage || home.isFetchNextPageError) return;
    const observer = new IntersectionObserver(
      ([entry]) => {
        if (entry?.isIntersecting && !home.isFetchingNextPage) void home.fetchNextPage();
      },
      { root: document.getElementById('scrollable-page'), rootMargin: '600px' },
    );
    observer.observe(el);
    return () => observer.disconnect();
  }, [home.hasNextPage, home.isFetchingNextPage, home.isFetchNextPageError, home.fetchNextPage]);

  if (missing) {
    return (
      <>
        <HomeTitle />
        <NeedsExtension />
      </>
    );
  }
  // Only a failed first page replaces the feed; a later one is shown under it.
  if (home.isError && !home.data) {
    return (
      <>
        <HomeTitle />
        <LoadError error={home.error} onRetry={() => void home.refetch()} />
      </>
    );
  }
  if (!home.data) return <HomeSkeleton />;

  return (
    <>
      <HomeTitle />
      {recent.length > 0 && <TrackShelf title={RECENT_TITLE} to="/library/recent" tracks={recent} source={RECENT_SOURCE} />}
      {quickPicks.length > 0 && <TrackShelf title={QUICK_PICKS_TITLE} tracks={quickPicks} source={QUICK_PICKS_SOURCE} />}
      <Shelves shelves={rawShelves} />
      <div ref={sentinel} />
      {home.isFetchingNextPage && <ShelfSkeleton kind="square" />}
      {home.isFetchNextPageError && <LoadMoreError onRetry={() => void home.fetchNextPage()} />}
    </>
  );
}
