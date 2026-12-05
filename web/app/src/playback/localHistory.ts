import { create } from 'zustand';
import { persist } from 'zustand/middleware';
import type { Track } from '@/data/music/types';

const MAX_LOCAL_HISTORY = 50;

interface LocalHistoryState {
  tracks: Track[];
  recordPlay: (track: Track) => void;
  clear: () => void;
}

/**
 * Client-side listening history persisted in localStorage so Home's Recents
 * and Quick picks work and adapt to what you play even when signed out.
 */
export const useLocalHistory = create<LocalHistoryState>()(
  persist(
    (set) => ({
      tracks: [],
      recordPlay(track) {
        if (!track.videoId || !track.title) return;
        set((state) => ({
          tracks: [track, ...state.tracks.filter((t) => t.videoId !== track.videoId)].slice(0, MAX_LOCAL_HISTORY),
        }));
      },
      clear() {
        set({ tracks: [] });
      },
    }),
    { name: 'ame:local-history', version: 1 },
  ),
);
