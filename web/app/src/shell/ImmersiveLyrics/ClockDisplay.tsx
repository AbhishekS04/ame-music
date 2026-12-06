import { useEffect, useMemo, useState } from 'react';

interface ClockDisplayProps {
  visible: boolean;
}

/**
 * Minimalist editorial date and live device time at the upper center.
 * Respects the user's locale and updates cleanly on minute boundaries.
 */
export function ClockDisplay({ visible }: ClockDisplayProps) {
  const [now, setNow] = useState(() => new Date());

  useEffect(() => {
    if (!visible) return;
    setNow(new Date());
    let timeoutId: number | null = null;
    let intervalId: number | null = null;

    const msUntilNextMinute = 60_000 - (Date.now() % 60_000) + 50;
    timeoutId = window.setTimeout(() => {
      setNow(new Date());
      intervalId = window.setInterval(() => setNow(new Date()), 60_000);
    }, msUntilNextMinute);

    return () => {
      if (timeoutId !== null) window.clearTimeout(timeoutId);
      if (intervalId !== null) window.clearInterval(intervalId);
    };
  }, [visible]);

  const { dateText, timeText } = useMemo(() => {
    const dateFmt = new Intl.DateTimeFormat(undefined, {
      weekday: 'long',
      month: 'long',
      day: 'numeric',
    });
    const timeFmt = new Intl.DateTimeFormat(undefined, {
      hour: 'numeric',
      minute: '2-digit',
    });
    return {
      dateText: dateFmt.format(now),
      timeText: timeFmt.format(now),
    };
  }, [now]);

  if (!visible) return null;

  return (
    <div
      className="pointer-events-none flex select-none flex-col items-center text-center text-white"
      aria-label={`Current time ${timeText}, ${dateText}`}
    >
      <span className="text-[11px] font-medium tracking-[0.06em] text-white/62 uppercase sm:text-[12px]">
        {dateText}
      </span>
      <time
        dateTime={now.toISOString()}
        className="mt-0.5 font-['Ame_SF_Pro_Display','DM_Sans',system-ui,sans-serif] text-[34px] leading-none font-semibold tracking-[-0.03em] text-white/90 tabular-nums drop-shadow-[0_2px_16px_rgba(0,0,0,0.35)] sm:text-[42px] md:text-[48px] [@media(max-height:540px)]:text-[24px]"
      >
        {timeText}
      </time>
    </div>
  );
}
