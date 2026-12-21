import markSvg from '@/assets/logo-mark.svg?raw';
import wordmarkSvg from '@/assets/ame-logo.svg?raw';

// Ame's mascot mark, the same mascot the Android app ships.
const markup = markSvg.replace(/width="\d+" height="\d+"/, 'width="100%" height="100%"');

export function LogoMark({ size = 20, className }: { size?: number; className?: string }) {
  return (
    <span
      aria-hidden="true"
      className={className}
      style={{ display: 'inline-flex', width: size, height: size }}
      dangerouslySetInnerHTML={{ __html: markup }}
    />
  );
}

/** The cursive "ame" wordmark from Android's `ic_logo.xml` (860×320). */
export function AmeWordmark({ height = 38, className }: { height?: number; className?: string }) {
  const width = Math.round((height * 860) / 320);
  return (
    <span
      aria-hidden="true"
      className={className}
      style={{ display: 'inline-flex', width, height }}
      dangerouslySetInnerHTML={{ __html: wordmarkSvg }}
    />
  );
}
