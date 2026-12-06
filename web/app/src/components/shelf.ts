/*
 * Horizontal shelves, matched to mobile (HomeScreen.kt / Common.kt):
 * 150px square cards (rounded-12px, 14px gap), 248px 16:9 video cards,
 * and 4-row track columns (48px art, rounded-7px).
 */

export type ShelfKind = 'editorial' | 'square' | 'tracks' | 'horizontal' | 'video' | 'circle';

export const shelfSection = 'pt-6';

export const shelfHeader = 'mx-(--body-gutter) mb-3 flex min-h-[28px] items-center type-headline-medium tracking-[-0.25px]';

export const shelfList = [
  'grid grid-flow-col grid-rows-[repeat(var(--rows),max-content)] auto-cols-(--xs-width) gap-x-3.5 gap-y-(--row-gap)',
  '-my-[12px] px-(--body-gutter) py-[12px] scroll-px-(--body-gutter)',
  'overflow-x-auto overflow-y-hidden overscroll-x-none snap-x snap-mandatory scroll-smooth motion-reduce:scroll-auto',
  '[scrollbar-width:none] [&::-webkit-scrollbar]:hidden *:min-w-0 *:snap-start',
  '[--gap:14px] [--n:var(--cols-s)] min-[1260px]:[--n:var(--cols-m)] min-[1580px]:[--n:var(--cols-l)] min-[1940px]:[--n:var(--cols-xl)]',
  'lg:auto-cols-[calc((100%-(var(--n)-1)*var(--gap))/var(--n))] lg:gap-x-(--gap)',
].join(' ');

export const shelfKinds: Record<ShelfKind, string> = {
  // Hero / Editorial cards (0.92 portrait/hero feel, 18px radius)
  editorial: '[--rows:1] [--row-gap:16px] [--xs-width:min(70vw,320px)] [--cols-s:2] [--cols-m:3] [--cols-l:3] [--cols-xl:4]',
  // Standard 150px square cards
  square: '[--rows:1] [--row-gap:16px] [--xs-width:150px] [--cols-s:4] [--cols-m:5] [--cols-l:6] [--cols-xl:7]',
  // 4-row compact track columns (trackColumnWidth = min(88vw, 400px))
  tracks: '[--rows:4] [--row-gap:2px] [--xs-width:min(84vw,360px)] [--cols-s:2] [--cols-m:3] [--cols-l:3] [--cols-xl:4]',
  // 2-row horizontal cards
  horizontal: '[--rows:2] [--row-gap:16px] [--xs-width:300px] [--cols-s:2] [--cols-m:3] [--cols-l:4] [--cols-xl:4]',
  // 248px 16:9 video cards
  video: '[--rows:1] [--row-gap:16px] [--xs-width:248px] [--cols-s:3] [--cols-m:4] [--cols-l:5] [--cols-xl:5]',
  // Circular artist cards
  circle: '[--rows:1] [--row-gap:16px] [--xs-width:132px] [--cols-s:5] [--cols-m:7] [--cols-l:9] [--cols-xl:10]',
};
