import { Settings } from 'lucide-react';
import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties, type PointerEvent } from 'react';
import { useShallow } from 'zustand/react/shallow';
import { useLocation, useNavigate } from 'react-router';
import { GlassFilterSvg, pointerSheen, resetSheen, useLiquidGlass } from '@/components/glass/useLiquidGlass';
import { AllPlaylistsIcon, HomeIcon, NewIcon, SearchIcon, type NavIconProps } from '@/components/icons/NavIcons';
import { PrefetchLink } from '@/components/PrefetchLink';
import { animateSpring, GLASS_SPRING } from '@/lib/spring';
import { useGlass } from '@/state/glass';

interface TabItem {
  to: string;
  label: string;
  match: (pathname: string) => boolean;
  Icon: (props: NavIconProps) => React.ReactNode;
}

function SettingsNavIcon({ size = 24, className }: NavIconProps) {
  return <Settings size={Math.round(size * 0.85)} strokeWidth={1.85} className={className} aria-hidden="true" />;
}

const TABS: TabItem[] = [
  {
    to: '/home',
    label: 'Home',
    match: (p) => p === '/' || p.startsWith('/home'),
    Icon: HomeIcon,
  },
  {
    to: '/new',
    label: 'Explore',
    match: (p) => p.startsWith('/new') || p.startsWith('/explore') || p.startsWith('/browse'),
    Icon: NewIcon,
  },
  {
    to: '/library',
    label: 'Library',
    match: (p) => p.startsWith('/library') || p.startsWith('/spotify'),
    Icon: AllPlaylistsIcon,
  },
  {
    to: '/search',
    label: 'Search',
    match: (p) => p.startsWith('/search'),
    Icon: SearchIcon,
  },
  {
    to: '/settings',
    label: 'Settings',
    match: (p) => p.startsWith('/settings') || p.startsWith('/extension'),
    Icon: SettingsNavIcon,
  },
];

// Mobile FloatingBottomBar.kt liquid indicator constants
const STRETCH = 0.16;
const SQUASH = 0.5;
const GAP_PX = 6;

/**
 * Mobile 5-tab floating liquid-glass bottom bar (FloatingBottomBar.kt):
 * - 5 tabs inside a 440px max-width capsule
 * - Real `GlassSpring` (dampingRatio 0.72, stiffness 320) indicator travel
 * - Velocity/lag-driven liquid stretch (`scaleX = 1 + lag*0.16`, `scaleY = 1 - lag*0.08`)
 * - Horizontal drag-to-select across tabs
 */
export function FloatingBottomBar() {
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const glass = useGlass(
    useShallow((s) => ({
      profile: s.profile,
      vibrancy: s.vibrancy,
      blurRadius: s.blurRadius,
      lensHeight: s.lensHeight,
      lensAmount: s.lensAmount,
      chromaticAberration: s.chromaticAberration,
      depthEffect: s.depthEffect,
    })),
  );
  const barRef = useRef<HTMLElement>(null);
  const pillRef = useRef<HTMLDivElement>(null);
  const liquid = useLiquidGlass(barRef, glass);

  const activeIndex = Math.max(
    0,
    TABS.findIndex((tab) => tab.match(pathname)),
  );

  const [rowWidth, setRowWidth] = useState(0);
  const [dragIndex, setDragIndex] = useState<number | null>(null);
  const dragOffsetRef = useRef(0);
  const currentPxRef = useRef(0);
  const velocityRef = useRef(0);
  const targetPxRef = useRef(0);
  const cancelSpringRef = useRef<(() => void) | null>(null);
  const dragStartRef = useRef<{ id: number; x: number; startOffset: number } | null>(null);
  const didDragRef = useRef(false);
  const hasPositionedRef = useRef(false);

  const n = TABS.length;
  const innerWidth = Math.max(0, rowWidth - 8); // p-1 (4px each side)
  const tabWidth = innerWidth > 0 ? (innerWidth - GAP_PX * (n - 1)) / n : 0;
  const tabStep = innerWidth > 0 ? (innerWidth + GAP_PX) / n : 0;

  useLayoutEffect(() => {
    const el = barRef.current;
    if (!el) return;
    const measure = () => setRowWidth(el.clientWidth);
    measure();
    const ro = new ResizeObserver(measure);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);

  const applyPillTransform = (px: number, target: number) => {
    const pill = pillRef.current;
    if (!pill || tabStep <= 0) return;
    const lag = Math.min(1, Math.abs(target - px) / tabStep);
    const sx = 1 + lag * STRETCH;
    const sy = 1 - lag * STRETCH * SQUASH;
    pill.style.transform = `translate3d(${px}px, 0, 0) scaleX(${sx}) scaleY(${sy})`;
  };

  // Drive indicator to activeIndex on route change
  useEffect(() => {
    if (tabStep <= 0) return;
    dragOffsetRef.current = 0;
    const to = activeIndex * tabStep;
    targetPxRef.current = to;
    cancelSpringRef.current?.();

    // First layout: snap immediately without flying from 0
    if (!hasPositionedRef.current) {
      hasPositionedRef.current = true;
      currentPxRef.current = to;
      applyPillTransform(to, to);
      return;
    }

    cancelSpringRef.current = animateSpring({
      from: currentPxRef.current,
      to,
      velocity: velocityRef.current,
      config: GLASS_SPRING,
      onUpdate: (val, vel) => {
        currentPxRef.current = val;
        velocityRef.current = vel;
        applyPillTransform(val, targetPxRef.current);
      },
    });
    return () => cancelSpringRef.current?.();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeIndex, tabStep]);

  const onPointerDown = (e: PointerEvent<HTMLElement>) => {
    if (tabStep <= 0) return;
    dragStartRef.current = { id: e.pointerId, x: e.clientX, startOffset: currentPxRef.current };
    didDragRef.current = false;
  };

  const onPointerMove = (e: PointerEvent<HTMLElement>) => {
    pointerSheen(e);
    const start = dragStartRef.current;
    if (!start || start.id !== e.pointerId || tabStep <= 0) return;
    const dx = e.clientX - start.x;
    if (!didDragRef.current && Math.abs(dx) > 8) {
      didDragRef.current = true;
      e.currentTarget.setPointerCapture(e.pointerId);
      cancelSpringRef.current?.();
    }
    if (didDragRef.current) {
      const clamped = Math.max(0, Math.min((n - 1) * tabStep, start.startOffset + dx));
      targetPxRef.current = clamped;
      currentPxRef.current = clamped;
      // Show subtle stretch proportional to drag delta
      const lag = Math.min(0.85, Math.abs(dx) / (tabStep * 1.5));
      const pill = pillRef.current;
      if (pill) {
        pill.style.transform = `translate3d(${clamped}px, 0, 0) scaleX(${1 + lag * STRETCH}) scaleY(${1 - lag * STRETCH * SQUASH})`;
      }
      const hoverIdx = Math.max(0, Math.min(n - 1, Math.round(clamped / tabStep)));
      setDragIndex(hoverIdx);
    }
  };

  const finishDrag = (e: PointerEvent<HTMLElement>) => {
    const start = dragStartRef.current;
    if (!start || start.id !== e.pointerId) return;
    dragStartRef.current = null;
    if (didDragRef.current && tabStep > 0) {
      const snapped = Math.max(0, Math.min(n - 1, Math.round(currentPxRef.current / tabStep)));
      setDragIndex(null);
      const to = snapped * tabStep;
      targetPxRef.current = to;
      cancelSpringRef.current = animateSpring({
        from: currentPxRef.current,
        to,
        config: GLASS_SPRING,
        onUpdate: (val, vel) => {
          currentPxRef.current = val;
          velocityRef.current = vel;
          applyPillTransform(val, to);
        },
      });
      if (snapped !== activeIndex) {
        navigate(TABS[snapped]!.to);
      }
      // Clear didDrag after click event phase
      requestAnimationFrame(() => {
        didDragRef.current = false;
      });
    }
  };

  const visualActive = dragIndex ?? activeIndex;

  return (
    <nav
      ref={barRef}
      aria-label="Main"
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={finishDrag}
      onPointerCancel={finishDrag}
      onPointerLeave={resetSheen}
      style={
        liquid.backdropFilter
          ? ({ backdropFilter: liquid.backdropFilter, WebkitBackdropFilter: liquid.backdropFilter } as CSSProperties)
          : undefined
      }
      className="glass-pill pointer-events-auto relative grid h-(--bottom-bar-height) w-[min(var(--floating-bar-max-width),100%)] shrink-0 touch-none grid-cols-5 items-center gap-[6px] rounded-pill p-1 select-none"
    >
      <GlassFilterSvg svg={liquid.svg} />

      {/* Liquid spring-driven selection pill */}
      <div
        ref={pillRef}
        aria-hidden="true"
        className="pointer-events-none absolute inset-y-1 left-1 rounded-pill bg-[linear-gradient(180deg,rgb(255_255_255/0.55),rgb(255_255_255/0.22))] ring-1 ring-black/6 shadow-[inset_0_1px_0_rgb(255_255_255/0.75),inset_0_-0.5px_0_rgb(255_255_255/0.25),0_2px_10px_rgb(0_0_0/0.08)] will-change-transform dark:bg-[linear-gradient(180deg,rgb(255_255_255/0.16),rgb(255_255_255/0.06))] dark:ring-white/12 dark:shadow-[inset_0_1px_0_rgb(255_255_255/0.28),inset_0_-0.5px_0_rgb(255_255_255/0.08),0_2px_10px_rgb(0_0_0/0.25)]"
        style={{
          width: tabWidth > 0 ? `${tabWidth}px` : `calc((100% - 8px - ${GAP_PX * (n - 1)}px) / ${n})`,
        }}
      />

      {TABS.map(({ to, label, Icon }, i) => {
        const active = i === visualActive;
        return (
          <PrefetchLink
            key={to}
            to={to}
            draggable={false}
            aria-current={i === activeIndex ? 'page' : undefined}
            onClick={(e) => {
              if (didDragRef.current) e.preventDefault();
            }}
            className={`relative z-1 flex h-full flex-col items-center justify-center gap-[1px] rounded-pill py-1.5 transition-[color,transform] duration-150 ease-out active:scale-[0.94] ${
              active ? 'text-key' : 'text-primary/65 hover:text-primary'
            }`}
          >
            <Icon
              size={24}
              className={`transition-transform duration-280 ease-(--ease-spring) motion-reduce:transition-none ${
                active ? 'scale-[1.08]' : 'scale-100'
              }`}
            />
            <span className="text-[10px] leading-[12px] font-semibold tracking-[0.04em]">{label}</span>
          </PrefetchLink>
        );
      })}
    </nav>
  );
}
