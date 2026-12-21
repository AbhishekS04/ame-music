import { useEffect, useState } from 'react';
import { FALLBACK_THEME, getCachedArtworkTheme, loadArtworkTheme, type ArtworkTheme } from './artworkTheme';

export function useArtworkTheme(artworkUrl: string | null | undefined): ArtworkTheme {
  const [theme, setTheme] = useState<ArtworkTheme>(() => getCachedArtworkTheme(artworkUrl) ?? FALLBACK_THEME);

  useEffect(() => {
    if (!artworkUrl) {
      setTheme(FALLBACK_THEME);
      return;
    }
    const cached = getCachedArtworkTheme(artworkUrl);
    if (cached) {
      setTheme(cached);
      return;
    }

    const controller = new AbortController();
    void loadArtworkTheme(artworkUrl, controller.signal)
      .then((extracted) => {
        if (!controller.signal.aborted) setTheme(extracted);
      })
      .catch(() => {
        if (!controller.signal.aborted) setTheme(FALLBACK_THEME);
      });

    return () => controller.abort();
  }, [artworkUrl]);

  return theme;
}
