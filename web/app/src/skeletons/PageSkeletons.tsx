import { AmeWordmark } from '@/components/icons/LogoMark';
import { PageHeader } from '@/components/PageHeader';
import { SkeletonBlock, SkeletonLine } from '@/components/Skeleton';
import { DetailSkeleton } from './DetailSkeleton';
import { ShelfSkeleton } from './ShelfSkeleton';

// Route fallbacks. They live in the main bundle, so a route's skeleton shows
// before its own chunk has loaded. The title is real text: it's known up front.

const sectionTitle = 'mx-(--body-gutter) mt-3';

export function HomeSkeleton() {
  return (
    <div aria-busy="true">
      <div className="mx-(--body-gutter) pt-2 pb-3.5">
        <AmeWordmark height={39} className="text-primary" />
      </div>
      <ShelfSkeleton kind="tracks" titleWidth={150} />
      <ShelfSkeleton kind="tracks" titleWidth={120} />
      <ShelfSkeleton kind="square" titleWidth={130} />
      <ShelfSkeleton kind="square" titleWidth={160} />
    </div>
  );
}

export function NewSkeleton() {
  return (
    <div aria-busy="true">
      <PageHeader title="Explore" />
      <ShelfSkeleton kind="editorial" title={false} />
      <ShelfSkeleton kind="tracks" />
      <ShelfSkeleton kind="square" />
      <ShelfSkeleton kind="square" />
    </div>
  );
}

export function SearchSkeleton() {
  return (
    <div aria-busy="true">
      <PageHeader title="Search" />
      <div className="mx-(--body-gutter) mb-3 max-w-[560px] pt-1 pb-2" aria-hidden="true">
        <SkeletonBlock width="100%" height={46} radius={11} />
      </div>
      <div className={sectionTitle} aria-hidden="true">
        <SkeletonLine lineHeight={22} fontSize={17} width={160} />
      </div>
      <div
        className="mx-(--body-gutter) mt-3 mb-8 grid grid-cols-4 gap-5 max-lg:grid-cols-3 max-[607px]:grid-cols-2 max-[607px]:gap-2.5"
        aria-hidden="true"
      >
        {Array.from({ length: 16 }, (_, i) => (
          <SkeletonBlock key={i} aspectRatio="1.72" radius={18} />
        ))}
      </div>
    </div>
  );
}

export function AlbumSkeleton() {
  return <DetailSkeleton />;
}

export function PlaylistSkeleton() {
  return <DetailSkeleton rowArtwork rows={10} />;
}

export function ArtistSkeleton() {
  return (
    <div aria-busy="true">
      {/* The artist hero is ~1.93:1 of the content column (604px tall at 1165px). */}
      <SkeletonBlock className="aspect-[1165/604] max-h-[70vh] w-full" radius={0} />
      <ShelfSkeleton kind="tracks" />
      <ShelfSkeleton kind="square" />
      <ShelfSkeleton kind="square" />
      <ShelfSkeleton kind="circle" />
    </div>
  );
}

export function PlainSkeleton() {
  return (
    <div aria-busy="true" className={sectionTitle}>
      <SkeletonLine lineHeight={40} fontSize={34} width={220} style={{ marginTop: 32 }} />
    </div>
  );
}
