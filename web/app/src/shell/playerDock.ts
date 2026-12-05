import { create } from 'zustand';

/**
 * Coordinates the shared-element artwork dock between MiniPlayer and FullScreenPlayer
 * (mirroring mobile's `PlayerDock.kt`).
 *
 * When opening or closing Now Playing, the artwork morphs smoothly in screen coordinates
 * between the mini player's 40x40 (8px radius) cover and the full-screen sleeve (12px radius),
 * while the mini player's own cover stands aside (`coversMiniArt`) so there is never a double image.
 */

export interface DockRect {
  left: number;
  top: number;
  width: number;
  height: number;
  radius: number;
}

interface PlayerDockStore {
  miniArtEl: HTMLElement | null;
  coversMiniArt: boolean;
  setMiniArtEl: (el: HTMLElement | null) => void;
  setCoversMiniArt: (covers: boolean) => void;
  measureMiniArt: () => DockRect | null;
}

export const usePlayerDock = create<PlayerDockStore>()((set, get) => ({
  miniArtEl: null,
  coversMiniArt: false,
  setMiniArtEl: (miniArtEl) => set({ miniArtEl }),
  setCoversMiniArt: (coversMiniArt) => set({ coversMiniArt }),
  measureMiniArt: () => {
    const el = get().miniArtEl;
    if (!el || !el.isConnected) return null;
    const r = el.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return null;
    return { left: r.left, top: r.top, width: r.width, height: r.height, radius: 8 };
  },
}));
