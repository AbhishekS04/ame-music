import { Check, ChevronRight, RotateCcw, SlidersHorizontal, X } from 'lucide-react';
import { useEffect, useRef } from 'react';
import { enabledSources } from '@/lyrics/settings';
import { sourceById, type LyricsSourceId } from '@/lyrics/sources';
import type { SourceState } from '@/lyrics/repository';
import {
  useImmersiveSettings,
  type ImmersiveAnimationIntensity,
  type ImmersiveBackgroundIntensity,
  type ImmersiveTextSize,
} from './immersiveSettings';

interface ImmersiveSettingsProps {
  open: boolean;
  onClose: () => void;
  currentSource: LyricsSourceId | null;
  pickedSource: LyricsSourceId | undefined;
  sourceStates: Partial<Record<LyricsSourceId, SourceState>>;
  onPickSource: (source: LyricsSourceId | null) => void;
  onOpenProviderSettings: () => void;
}

const TEXT_SIZES: Array<{ value: ImmersiveTextSize; label: string }> = [
  { value: 'compact', label: 'S' },
  { value: 'standard', label: 'M' },
  { value: 'large', label: 'L' },
  { value: 'editorial', label: 'XL' },
];

const ANIMATION_LEVELS: Array<{ value: ImmersiveAnimationIntensity; label: string }> = [
  { value: 'subtle', label: 'Subtle' },
  { value: 'fluid', label: 'Fluid' },
  { value: 'cinematic', label: 'Cinematic' },
];

const BACKGROUND_LEVELS: Array<{ value: ImmersiveBackgroundIntensity; label: string }> = [
  { value: 'subtle', label: 'Subtle' },
  { value: 'balanced', label: 'Balanced' },
  { value: 'vivid', label: 'Vivid' },
];

function SegmentedRow<T extends string>({
  label,
  value,
  options,
  onChange,
}: {
  label: string;
  value: T;
  options: Array<{ value: T; label: string }>;
  onChange: (next: T) => void;
}) {
  return (
    <div className="flex flex-col gap-1.5">
      <span className="text-[11px] font-medium tracking-wide text-white/60 uppercase">{label}</span>
      <div className="grid auto-cols-fr grid-flow-col gap-1 rounded-[10px] bg-white/8 p-1">
        {options.map((opt) => {
          const active = opt.value === value;
          return (
            <button
              key={opt.value}
              type="button"
              aria-pressed={active}
              onClick={() => onChange(opt.value)}
              className={`rounded-[7px] px-2 py-1.5 text-[12px] font-medium transition-colors duration-150 ${
                active ? 'bg-white/24 text-white shadow-sm' : 'text-white/65 hover:bg-white/8 hover:text-white'
              }`}
            >
              {opt.label}
            </button>
          );
        })}
      </div>
    </div>
  );
}

function ToggleRow({
  label,
  description,
  checked,
  onChange,
}: {
  label: string;
  description?: string;
  checked: boolean;
  onChange: (next: boolean) => void;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      onClick={() => onChange(!checked)}
      className="flex w-full items-center justify-between gap-3 rounded-[10px] px-2 py-1.5 text-left transition-colors hover:bg-white/8"
    >
      <div className="min-w-0 flex-1">
        <div className="text-[13px] font-medium text-white/90">{label}</div>
        {description && <div className="text-[11px] text-white/55">{description}</div>}
      </div>
      <span
        aria-hidden="true"
        className={`relative inline-flex h-5 w-9 shrink-0 items-center rounded-full transition-colors duration-200 ${
          checked ? 'bg-white/85' : 'bg-white/20'
        }`}
      >
        <span
          className={`inline-block size-4 rounded-full transition-transform duration-200 ${
            checked ? 'translate-x-[18px] bg-black' : 'translate-x-0.5 bg-white'
          }`}
        />
      </span>
    </button>
  );
}

/**
 * Minimal glass appearance & provider popover triggered by the `Aa` button.
 */
export function ImmersiveSettings({
  open,
  onClose,
  currentSource,
  pickedSource,
  sourceStates,
  onPickSource,
  onOpenProviderSettings,
}: ImmersiveSettingsProps) {
  const panelRef = useRef<HTMLDivElement>(null);
  const {
    textSize,
    animationIntensity,
    backgroundIntensity,
    showClock,
    reducedMotion,
    setTextSize,
    setAnimationIntensity,
    setBackgroundIntensity,
    setShowClock,
    setReducedMotion,
    reset,
  } = useImmersiveSettings();

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: globalThis.PointerEvent) => {
      const target = e.target as HTMLElement | null;
      if (panelRef.current && !panelRef.current.contains(target) && !target?.closest('[data-aa-trigger]')) {
        onClose();
      }
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault();
        e.stopPropagation();
        onClose();
      }
    };
    window.addEventListener('pointerdown', onPointerDown);
    window.addEventListener('keydown', onKeyDown, true);
    return () => {
      window.removeEventListener('pointerdown', onPointerDown);
      window.removeEventListener('keydown', onKeyDown, true);
    };
  }, [open, onClose]);

  if (!open) return null;

  const sources = enabledSources();

  return (
    <div
      ref={panelRef}
      role="dialog"
      aria-label="Lyrics appearance settings"
      className="absolute right-4 bottom-20 z-30 max-h-[calc(100dvh-110px)] w-[min(320px,calc(100vw-32px))] animate-menu-in overflow-y-auto rounded-[18px] border border-white/16 bg-black/70 p-4 text-white shadow-[0_24px_64px_rgba(0,0,0,0.65)] backdrop-blur-2xl sm:right-6"
    >
      <div className="mb-3 flex items-center justify-between">
        <div className="flex items-center gap-2">
          <span className="grid size-6 place-items-center rounded-[7px] bg-white/14 text-[12px] font-bold">Aa</span>
          <h2 className="text-[14px] font-semibold text-white">Lyrics Appearance</h2>
        </div>
        <div className="flex items-center gap-1">
          <button
            type="button"
            onClick={reset}
            aria-label="Reset appearance settings"
            title="Reset to defaults"
            className="grid size-7 place-items-center rounded-full text-white/60 transition-colors hover:bg-white/12 hover:text-white"
          >
            <RotateCcw size={14} />
          </button>
          <button
            type="button"
            onClick={onClose}
            aria-label="Close appearance settings"
            className="grid size-7 place-items-center rounded-full text-white/60 transition-colors hover:bg-white/12 hover:text-white"
          >
            <X size={15} />
          </button>
        </div>
      </div>

      <div className="flex flex-col gap-3">
        <SegmentedRow label="Text size" value={textSize} options={TEXT_SIZES} onChange={setTextSize} />
        <SegmentedRow
          label="Animation intensity"
          value={animationIntensity}
          options={ANIMATION_LEVELS}
          onChange={setAnimationIntensity}
        />
        <SegmentedRow
          label="Background intensity"
          value={backgroundIntensity}
          options={BACKGROUND_LEVELS}
          onChange={setBackgroundIntensity}
        />

        <div className="my-0.5 h-px bg-white/10" />

        <ToggleRow label="Show clock & date" checked={showClock} onChange={setShowClock} />
        <ToggleRow
          label="Reduced motion"
          description="Minimize kinetic transforms"
          checked={reducedMotion}
          onChange={setReducedMotion}
        />

        <div className="my-0.5 h-px bg-white/10" />

        <div className="flex flex-col gap-1">
          <div className="flex items-center justify-between">
            <span className="text-[11px] font-medium tracking-wide text-white/60 uppercase">
              Source {currentSource ? `· ${sourceById(currentSource)?.label ?? currentSource}` : ''}
            </span>
            <button
              type="button"
              onClick={() => {
                onClose();
                onOpenProviderSettings();
              }}
              className="inline-flex items-center gap-1 rounded-[6px] px-1.5 py-0.5 text-[11px] font-medium text-white/75 hover:bg-white/10 hover:text-white"
            >
              <SlidersHorizontal size={11} />
              Providers
              <ChevronRight size={11} />
            </button>
          </div>
          <div className="flex flex-wrap gap-1 pt-1">
            <button
              type="button"
              onClick={() => onPickSource(null)}
              className={`inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[11px] font-medium transition-colors ${
                !pickedSource ? 'bg-white text-black' : 'bg-white/10 text-white/75 hover:bg-white/18'
              }`}
            >
              {!pickedSource && <Check size={11} />}
              Auto
            </button>
            {sources.map((id) => {
              const active = pickedSource === id;
              const state = sourceStates[id];
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => onPickSource(id)}
                  className={`inline-flex items-center gap-1 rounded-full px-2.5 py-1 text-[11px] font-medium transition-colors ${
                    active
                      ? 'bg-white text-black'
                      : state === 'missing'
                        ? 'bg-white/5 text-white/40 hover:bg-white/12 hover:text-white/75'
                        : 'bg-white/10 text-white/75 hover:bg-white/18'
                  }`}
                >
                  {active && <Check size={11} />}
                  {sourceById(id)?.label ?? id}
                </button>
              );
            })}
          </div>
        </div>
      </div>
    </div>
  );
}
