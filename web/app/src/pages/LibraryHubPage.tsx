import { ChevronRight } from 'lucide-react';
import {
  AlbumsIcon,
  AllPlaylistsIcon,
  ArtistsIcon,
  MadeForYouIcon,
  RecentlyAddedIcon,
  SongsIcon,
  type NavIconProps,
} from '@/components/icons/NavIcons';
import { PageHeader } from '@/components/PageHeader';
import { PrefetchLink } from '@/components/PrefetchLink';
import { SquareLockup, CircleLockup } from '@/components/music/Lockups';
import { EmptyState, NeedsExtension } from '@/components/music/States';
import { LIBRARY_SECTIONS, type LibrarySection } from '@/data/music/library';
import { useLibrary, useLibraryPlaylists, useSignedIn, useYouTubeReady } from '@/data/music/queries';
import { useSpotifySignedIn } from '@/extension/useSpotifyAuth';
import { useYtAuth } from '@/extension/useYtAuth';

interface LibraryRow {
  to: string;
  label: string;
  Icon: (props: NavIconProps) => React.ReactNode;
}

const ROWS: LibraryRow[] = [
  { to: '/library/recent', label: LIBRARY_SECTIONS.recent.title, Icon: RecentlyAddedIcon },
  { to: '/library/playlists', label: LIBRARY_SECTIONS.playlists.title, Icon: AllPlaylistsIcon },
  { to: '/library/albums', label: LIBRARY_SECTIONS.albums.title, Icon: AlbumsIcon },
  { to: '/library/artists', label: LIBRARY_SECTIONS.artists.title, Icon: ArtistsIcon },
  { to: '/library/songs', label: LIBRARY_SECTIONS.songs.title, Icon: SongsIcon },
  { to: '/library/made-for-you', label: LIBRARY_SECTIONS['made-for-you'].title, Icon: MadeForYouIcon },
];

function PreviewShelf({ section, title }: { section: LibrarySection; title: string }) {
  const query = useLibrary(section);
  const items = (query.data?.pages[0]?.data.grid ?? []).slice(0, 8);
  if (!items.length) return null;

  return (
    <section className="pt-6" aria-label={title}>
      <div className="mx-(--body-gutter) mb-3 flex items-center justify-between">
        <h2 className="type-headline-medium tracking-[-0.25px] text-primary">{title}</h2>
        <PrefetchLink to={`/library/${section}`} className="type-body-medium font-semibold text-key hover:underline">
          Show all
        </PrefetchLink>
      </div>
      <ul className="grid auto-cols-[150px] grid-flow-col gap-3.5 overflow-x-auto px-(--body-gutter) [scrollbar-width:none] [&::-webkit-scrollbar]:hidden">
        {items.map((item, i) => (
          <li key={`${item.id}-${i}`}>
            {item.kind === 'artist' ? <CircleLockup item={item} width={150} /> : <SquareLockup item={item} width={150} />}
          </li>
        ))}
      </ul>
    </section>
  );
}

/**
 * Mobile Library hub (LibraryScreen.kt):
 * - displayLarge "Library" header
 * - LibraryLinkList rows (54px height, 24px key-colored icon, 56px inset divider)
 * - Horizontal preview shelves with "Show all" links
 */
export default function LibraryHubPage() {
  const { missing } = useYouTubeReady();
  const auth = useYtAuth();
  const signedIn = useSignedIn();
  const spotifySignedIn = useSpotifySignedIn();
  const playlists = useLibraryPlaylists();

  const rows: LibraryRow[] = spotifySignedIn
    ? [...ROWS, { to: '/spotify', label: 'Spotify Playlists', Icon: AllPlaylistsIcon }]
    : ROWS;

  if (missing) {
    return (
      <>
        <PageHeader title="Library" />
        <NeedsExtension what="your library" />
      </>
    );
  }

  if (auth.state === 'ready' && !signedIn) {
    return (
      <>
        <PageHeader title="Library" />
        <EmptyState
          title="Sign in to see your library"
          detail="Ame uses the YouTube Music account this browser is signed in to. Sign in on music.youtube.com, then come back."
        />
      </>
    );
  }

  return (
    <>
      <PageHeader title="Library" />

      <ul className="mx-(--body-gutter) mt-1 max-w-[960px] md:grid md:grid-cols-2 md:gap-x-6">
        {rows.map(({ to, label, Icon }) => (
          <li key={to} className="relative hairline-[40px] md:before:hidden md:border-b-[0.5px] md:border-b-divider">
            <PrefetchLink
              to={to}
              className="flex min-h-[54px] items-center gap-4 rounded-[10px] py-2 transition-[background-color,transform] duration-150 ease-out hover:bg-quinary active:scale-[0.99]"
            >
              <Icon size={24} className="shrink-0 text-key" />
              <span className="min-w-0 flex-1 truncate type-body-large text-primary">{label}</span>
              <ChevronRight size={20} strokeWidth={2} className="shrink-0 text-primary/60" aria-hidden="true" />
            </PrefetchLink>
          </li>
        ))}
      </ul>

      {playlists.data && playlists.data.length > 0 && (
        <PreviewShelf section="playlists" title="Playlists" />
      )}
      <PreviewShelf section="albums" title="Albums" />
      <PreviewShelf section="artists" title="Artists" />
    </>
  );
}
