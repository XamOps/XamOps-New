/**
 * House style of the Accounts and Add account pages: black, white and grey, one accent (the black
 * primary button), colour only for status and provider logos, 1px borders and 4px corners. Titles
 * and numbers use Barlow Condensed, IDs JetBrains Mono, everything else the app's Plus Jakarta Sans.
 *
 * One place for the class strings so both pages match. Colour is never the only signal: every
 * status also states its meaning in text.
 */
import React, { useEffect, useRef, useState } from 'react';
import { Icon } from '@iconify/react';
import { gooeyToast } from 'goey-toast';
import type { Tone } from './accountHealth';

export const FONT_TITLE = "font-['Barlow_Condensed','Arial_Narrow',sans-serif]";
export const FONT_MONO = "font-['JetBrains_Mono',ui-monospace,SFMono-Regular,Menlo,monospace]";
/**
 * Set on headings explicitly: accountManager.css and addAccount.css are loaded app-wide and give
 * every h1 to h4 another font family.
 */
export const FONT_BODY = "font-['Plus_Jakarta_Sans',system-ui,sans-serif]";

export const INK = 'text-[#111]';
export const MUTED = 'text-[#5f5f5f]';
export const FAINT = 'text-[#8a8a8a]';

const FOCUS = 'focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1f4fd1] focus-visible:ring-offset-1';
/**
 * Cancels the lift-and-shadow every button gets on hover from app-wide stylesheets
 * (workspaceLicenses.css, invoices.css). Important, because `button:hover:not(:disabled)` outranks a
 * single utility class.
 */
const STILL = 'hover:!transform-none hover:!shadow-none active:!transform-none';
const BTN = `inline-flex items-center justify-center gap-1.5 whitespace-nowrap rounded border font-semibold transition-colors disabled:cursor-not-allowed disabled:opacity-45 ${STILL} ${FOCUS}`;

export const SIZE_MD = 'h-9 px-3.5 text-[13px]';
export const SIZE_SM = 'h-[30px] px-2.5 text-[12.5px]';
export const BTN_PRIMARY = `${BTN} border-[#111] bg-[#111] text-white hover:bg-[#2b2b2b] disabled:hover:bg-[#111]`;
export const BTN_SECONDARY = `${BTN} border-[#d4d4d4] bg-white text-[#111] hover:bg-[#f3f3f3] disabled:hover:bg-white`;
export const BTN_DANGER = `${BTN} border-[#b42318] bg-[#b42318] text-white hover:bg-[#912018] disabled:hover:bg-[#b42318]`;
export const BTN_DANGER_OUTLINE = `${BTN} border-[#e4b9b4] bg-white text-[#b42318] hover:bg-[#fdf0ef]`;
export const BTN_GHOST = `${BTN} border-transparent bg-transparent text-[#5f5f5f] hover:bg-[#f3f3f3] hover:text-[#111]`;
/** A text link styled to sit inside running copy. */
export const LINK = `rounded-sm font-semibold text-[#111] underline decoration-[#bdbdbd] underline-offset-2 hover:decoration-[#111] ${FOCUS}`;

/** An input without a width, for controls that set their own (the search box). */
export const INPUT_BASE = `rounded border border-[#d4d4d4] bg-white px-2.5 text-[#111] placeholder:text-[#a3a3a3] focus:border-[#111] focus:outline-none focus:ring-1 focus:ring-[#111] disabled:bg-[#fafafa] aria-[invalid=true]:border-[#b42318]`;
export const INPUT = `${INPUT_BASE} h-[38px] w-full text-[14px]`;
export const SELECT = `h-9 rounded border border-[#d4d4d4] bg-white px-2.5 text-[13.5px] text-[#111] focus:border-[#111] focus:outline-none focus:ring-1 focus:ring-[#111]`;
export const TEXTAREA = `w-full rounded border border-[#d4d4d4] bg-white px-2.5 py-2 text-[12.5px] leading-relaxed text-[#111] placeholder:text-[#a3a3a3] focus:border-[#111] focus:outline-none focus:ring-1 focus:ring-[#111] aria-[invalid=true]:border-[#b42318] ${FONT_MONO}`;

const TONE_TEXT: Record<Tone, string> = {
  ok: 'text-[#157a3c]',
  warn: 'text-[#a35a00]',
  bad: 'text-[#b42318]',
  info: 'text-[#1f4fd1]',
  neutral: 'text-[#8a8a8a]',
};
const TONE_DOT: Record<Tone, string> = {
  ok: 'bg-[#157a3c]',
  warn: 'bg-[#a35a00]',
  bad: 'bg-[#b42318]',
  info: 'bg-[#1f4fd1]',
  neutral: 'bg-[#a3a3a3]',
};
const TONE_BOX: Record<Tone, string> = {
  ok: 'border-[#bfdcc9] bg-[#eef7f1]',
  warn: 'border-[#ecd5ab] bg-[#fdf5e8]',
  bad: 'border-[#efc4bf] bg-[#fdf0ef]',
  info: 'border-[#c6d4f5] bg-[#eef3fe]',
  neutral: 'border-[#e4e4e4] bg-[#fafafa]',
};
export const TONE_STRIPE: Record<Tone, string> = TONE_DOT;

/* ── Glyphs ─────────────────────────────────────────────────────────────────────────────── */

const svg = (className: string, children: React.ReactNode) => (
  <svg className={className} viewBox="0 0 16 16" fill="none" stroke="currentColor" strokeWidth={1.6} aria-hidden="true">
    {children}
  </svg>
);

/** The status glyph for a tone: a tick, a cross, an exclamation mark, an i, or an open circle. */
export const ToneIcon: React.FC<{ tone: Tone; className?: string }> = ({ tone, className = '' }) => {
  const cls = `h-4 w-4 shrink-0 ${TONE_TEXT[tone]} ${className}`;
  switch (tone) {
    case 'ok':
      return svg(cls, <path d="M3.5 8.5l3 3 6-7" />);
    case 'bad':
      return svg(cls, <path d="M4 4l8 8M12 4l-8 8" />);
    case 'warn':
      return svg(cls, <path d="M8 3v6M8 11.5v1" />);
    case 'info':
      return svg(cls, <><circle cx="8" cy="8" r="6" /><path d="M8 7v4M8 5v.5" /></>);
    default:
      return svg(cls, <circle cx="8" cy="8" r="5" />);
  }
};

export const ExternalIcon: React.FC = () =>
  svg('h-3.5 w-3.5 shrink-0', <path d="M6 3H3v10h10v-3M9 3h4v4M13 3L7 9" />);

export const ChevronIcon: React.FC<{ className?: string }> = ({ className = '' }) =>
  svg(`h-4 w-4 shrink-0 ${className}`, <path d="M6 3.5L10.5 8 6 12.5" />);

export const PlusIcon: React.FC = () => svg('h-3.5 w-3.5 shrink-0', <path d="M8 3v10M3 8h10" />);

export const Spinner: React.FC<{ className?: string; label?: string }> = ({ className = '', label }) => (
  <span
    role={label ? 'status' : undefined}
    aria-label={label}
    className={`inline-block h-3.5 w-3.5 shrink-0 animate-spin rounded-full border-2 border-[#d4d4d4] border-t-[#111] motion-reduce:animate-none ${className}`}
  />
);

/* ── Status and identity ───────────────────────────────────────────────────────────────── */

/** A coloured dot and the status in words. */
export const StatusLabel: React.FC<{ tone: Tone; children: React.ReactNode; className?: string }> = ({
  tone, children, className = '',
}) => (
  <span className={`inline-flex items-center gap-1.5 whitespace-nowrap text-[13px] ${INK} ${className}`}>
    <span aria-hidden="true" className={`h-[7px] w-[7px] shrink-0 rounded-full ${TONE_DOT[tone]}`} />
    {children}
  </span>
);

export type LogoKey = 'AWS' | 'GCP' | 'Azure' | 'GitHub' | 'Jenkins' | 'Slack' | 'GoogleChat' | 'Teams';

/** The logos the rest of the app already uses (public/icons, or the bundled Iconify brand icons). */
const LOGOS: Record<LogoKey, { src?: string; icon?: string; color?: string }> = {
  AWS: { src: '/icons/aws-icon.png' },
  GCP: { src: '/icons/gcp-icon.png' },
  Azure: { src: '/icons/azure-icon.png' },
  GitHub: { icon: 'mdi:github', color: '#181717' },
  Jenkins: { src: '/icons/jenkins-icon.png' },
  Slack: { icon: 'mdi:slack', color: '#4A154B' },
  GoogleChat: { src: '/icons/gchat-icon.png' },
  Teams: { icon: 'mdi:microsoft-teams', color: '#464EB8' },
};

/**
 * The provider's logo in a small white bordered square. Decorative: the provider's name is always
 * written next to it, so screen readers skip it.
 */
export const ProviderLogo: React.FC<{ provider: string; size?: 'sm' | 'lg' }> = ({ provider, size = 'sm' }) => {
  const logo = LOGOS[provider as LogoKey];
  const lg = size === 'lg';
  const px = lg ? 26 : 20;
  return (
    <span
      aria-hidden="true"
      // Large: a bordered tile (panel headers, picker cards). Small: the bare logo, as table rows always had it.
      className={`inline-grid shrink-0 place-items-center ${lg ? 'h-11 w-11 rounded border border-[#e4e4e4] bg-white' : 'h-6 w-6'}`}
    >
      {logo?.src ? (
        // Bounded, not fixed: the AWS mark is a wide wordmark and would shrink to a sliver in a square.
        <img src={logo.src} alt="" style={{ maxWidth: lg ? 36 : 24, maxHeight: px, width: 'auto', height: 'auto' }} />
      ) : logo?.icon ? (
        <Icon icon={logo.icon} width={px} height={px} style={{ color: logo.color }} />
      ) : (
        <span className={`text-[10px] font-medium ${MUTED} ${FONT_MONO}`}>{provider.slice(0, 3).toUpperCase()}</span>
      )}
    </span>
  );
};

/* ── Copy ──────────────────────────────────────────────────────────────────────────────── */

export async function copyText(value: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(value);
    return true;
  } catch {
    gooeyToast.error('Could not copy. Select the text and copy it yourself.');
    return false;
  }
}

export const CopyButton: React.FC<{ value: string; what: string; className?: string }> = ({ value, what, className = '' }) => {
  const [copied, setCopied] = useState(false);
  const timer = useRef<ReturnType<typeof setTimeout> | null>(null);
  useEffect(() => () => { if (timer.current) clearTimeout(timer.current); }, []);
  return (
    <button
      type="button"
      onClick={async (e) => {
        e.stopPropagation();
        if (await copyText(value)) {
          setCopied(true);
          if (timer.current) clearTimeout(timer.current);
          timer.current = setTimeout(() => setCopied(false), 1500);
        }
      }}
      aria-label={`Copy ${what}`}
      className={`inline-flex h-[22px] shrink-0 items-center rounded-[3px] border border-[#e4e4e4] bg-white px-1.5 text-[11px] font-medium ${MUTED} transition-colors hover:text-[#111] ${STILL} ${FOCUS} ${className}`}
    >
      {copied ? 'Copied' : 'Copy'}
    </button>
  );
};

/* ── Notices ───────────────────────────────────────────────────────────────────────────── */

export const Banner: React.FC<{
  tone: Tone;
  title?: React.ReactNode;
  children?: React.ReactNode;
  action?: React.ReactNode;
  /** Announce it: for a result the user just caused, not for a state shown on load. */
  live?: boolean;
  className?: string;
}> = ({ tone, title, children, action, live, className = '' }) => (
  <div
    role={live ? (tone === 'bad' ? 'alert' : 'status') : undefined}
    className={`grid grid-cols-[16px_minmax(0,1fr)] gap-2.5 rounded border px-3 py-2.5 text-[13px] ${TONE_BOX[tone]} ${className}`}
  >
    {/* A neutral notice is information, so it gets the i in grey rather than the open circle that
        means "not checked yet" in a check list. */}
    {tone === 'neutral'
      ? svg(`mt-0.5 h-4 w-4 shrink-0 ${FAINT}`, <><circle cx="8" cy="8" r="6" /><path d="M8 7v4M8 5v.5" /></>)
      : <ToneIcon tone={tone} className="mt-0.5" />}
    <div className="min-w-0">
      {title && <p className={`font-semibold ${INK}`}>{title}</p>}
      {children && <div className={`${title ? 'mt-0.5' : ''} ${MUTED} [&_p+p]:mt-1`}>{children}</div>}
      {action && <div className="mt-2 flex flex-wrap gap-2">{action}</div>}
    </div>
  </div>
);

/* ── Numbers ───────────────────────────────────────────────────────────────────────────── */

export interface Kpi {
  label: string;
  value: React.ReactNode;
  /** "of 8", set smaller beside the value. */
  of?: React.ReactNode;
  note?: React.ReactNode;
  warn?: boolean;
}

/** Four key numbers in one bordered strip; two by two on narrow screens. */
export const KpiStrip: React.FC<{ items: Kpi[]; loading?: boolean }> = ({ items, loading }) => {
  const cell = ['border-r border-b lg:border-b-0', 'border-b lg:border-b-0 lg:border-r', 'border-r', ''];
  return (
    <div className="grid grid-cols-2 rounded border border-[#e4e4e4] lg:grid-cols-4">
      {items.map((k, i) => (
        <div key={k.label} className={`border-[#e4e4e4] px-4 py-3.5 ${cell[i] ?? ''}`}>
          <span className={`block text-[12px] ${MUTED}`}>{k.label}</span>
          {loading ? (
            <span className="mt-2 block h-7 w-14 animate-pulse rounded bg-[#f3f3f3] motion-reduce:animate-none" />
          ) : (
            <strong className={`mt-0.5 block text-[32px] font-semibold leading-[1.1] ${FONT_TITLE} ${k.warn ? 'text-[#a35a00]' : INK}`}>
              {k.value}
              {k.of != null && <small className={`ml-1 text-[13px] font-normal ${FAINT} ${FONT_BODY}`}>{k.of}</small>}
            </strong>
          )}
          {!loading && k.note && <span className={`block text-[12px] ${FAINT}`}>{k.note}</span>}
        </div>
      ))}
    </div>
  );
};

/* ── Tabs ──────────────────────────────────────────────────────────────────────────────── */

export interface TabItem<T extends string> {
  id: T;
  label: string;
  count?: number;
}

export function Tabs<T extends string>({ items, value, onChange, label, idPrefix }: {
  items: TabItem<T>[];
  value: T;
  onChange: (id: T) => void;
  label: string;
  idPrefix: string;
}) {
  const refs = useRef<(HTMLButtonElement | null)[]>([]);
  const onKeyDown = (e: React.KeyboardEvent, index: number) => {
    const step = e.key === 'ArrowRight' ? 1 : e.key === 'ArrowLeft' ? -1 : 0;
    if (!step) return;
    e.preventDefault();
    const next = (index + step + items.length) % items.length;
    onChange(items[next].id);
    refs.current[next]?.focus();
  };
  return (
    // The grey rule is an inset shadow rather than a border the tabs overlap with a negative margin:
    // that overlap overflowed the scrolling row by a pixel and showed a scrollbar.
    <div role="tablist" aria-label={label} className="flex overflow-x-auto shadow-[inset_0_-1px_0_#e4e4e4]">
      {items.map((t, i) => {
        const on = t.id === value;
        return (
          <button
            key={t.id}
            ref={(el) => { refs.current[i] = el; }}
            type="button"
            role="tab"
            id={`${idPrefix}-tab-${t.id}`}
            aria-selected={on}
            aria-controls={`${idPrefix}-panel`}
            tabIndex={on ? 0 : -1}
            onClick={() => onChange(t.id)}
            onKeyDown={(e) => onKeyDown(e, i)}
            className={`whitespace-nowrap border-b-2 px-3.5 py-2.5 text-[13px] font-semibold transition-colors ${STILL} ${FOCUS} ${
              on ? 'border-[#111] text-[#111]' : 'border-transparent text-[#5f5f5f] hover:text-[#111]'
            }`}
          >
            {t.label}
            {t.count != null && <span className={`ml-1 font-medium ${FAINT}`}>{t.count}</span>}
          </button>
        );
      })}
    </div>
  );
}

/* ── Forms ─────────────────────────────────────────────────────────────────────────────── */

interface FieldProps {
  id: string;
  label: React.ReactNode;
  hint?: React.ReactNode;
  error?: string | null;
  optional?: boolean;
  className?: string;
  children: (describedBy: string | undefined, invalid: boolean) => React.ReactNode;
}

/** A label, the control, then the error when there is one or the hint when there is not. */
export const Field: React.FC<FieldProps> = ({ id, label, hint, error, optional, className = 'mb-4', children }) => {
  const describedBy = error ? `${id}-error` : hint ? `${id}-hint` : undefined;
  return (
    <div className={className}>
      <label htmlFor={id} className={`mb-1.5 block text-[13px] font-semibold ${INK}`}>
        {label}
        {optional && <span className={`ml-1 font-normal ${FAINT}`}>(optional)</span>}
      </label>
      {children(describedBy, !!error)}
      {error ? (
        <p id={`${id}-error`} className="mt-1 text-[12px] text-[#b42318]">{error}</p>
      ) : hint ? (
        <p id={`${id}-hint`} className={`mt-1 text-[12px] ${FAINT}`}>{hint}</p>
      ) : null}
    </div>
  );
};

export const TextField: React.FC<{
  id: string;
  label: React.ReactNode;
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  hint?: React.ReactNode;
  error?: string | null;
  optional?: boolean;
  mono?: boolean;
  type?: 'text' | 'password' | 'url';
  autoFocus?: boolean;
  inputMode?: React.HTMLAttributes<HTMLInputElement>['inputMode'];
  maxLength?: number;
}> = ({ id, label, value, onChange, placeholder, hint, error, optional, mono, type = 'text', autoFocus, inputMode, maxLength }) => (
  <Field id={id} label={label} hint={hint} error={error} optional={optional}>
    {(describedBy, invalid) => (
      <input
        id={id}
        type={type}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        placeholder={placeholder}
        aria-describedby={describedBy}
        aria-invalid={invalid || undefined}
        autoComplete="off"
        spellCheck={false}
        autoFocus={autoFocus}
        inputMode={inputMode}
        maxLength={maxLength}
        className={`${INPUT} ${mono ? `${FONT_MONO} text-[13px]` : ''}`}
      />
    )}
  </Field>
);

/** A bordered radio card: the selected one gets a black border. */
export const OptionCard: React.FC<{
  name: string;
  value: string;
  checked: boolean;
  onSelect: () => void;
  title: React.ReactNode;
  tag?: string;
  description?: React.ReactNode;
  disabled?: boolean;
  children?: React.ReactNode;
}> = ({ name, value, checked, onSelect, title, tag, description, disabled, children }) => (
  <label
    className={`grid grid-cols-[18px_minmax(0,1fr)] gap-2.5 rounded border p-3 transition-colors ${
      checked ? 'border-[#111]' : 'border-[#e4e4e4] hover:border-[#bdbdbd]'
    } ${disabled ? 'cursor-not-allowed opacity-50 hover:border-[#e4e4e4]' : 'cursor-pointer'}`}
  >
    <input
      type="radio"
      name={name}
      value={value}
      checked={checked}
      disabled={disabled}
      onChange={onSelect}
      className="mt-[3px] h-4 w-4 accent-[#111]"
    />
    <div className="min-w-0 text-[13.5px]">
      <span className={`font-semibold ${INK}`}>{title}</span>
      {tag && (
        <span className={`ml-1.5 rounded-[3px] border border-[#d4d4d4] px-1.5 py-px text-[11px] font-medium ${MUTED}`}>{tag}</span>
      )}
      {description && <p className={`mt-0.5 text-[12.5px] ${MUTED}`}>{description}</p>}
      {children}
    </div>
  </label>
);

/** The small Edit button on a review row, jumping back to the step that set it. */
export const EditButton: React.FC<{ onClick: () => void; what?: string }> = ({ onClick, what }) => (
  <button
    type="button"
    onClick={onClick}
    aria-label={what ? `Edit ${what}` : undefined}
    className={`inline-flex h-[22px] shrink-0 items-center rounded-[3px] border border-[#e4e4e4] bg-white px-1.5 text-[11px] font-medium ${MUTED} transition-colors hover:text-[#111] ${STILL} ${FOCUS}`}
  >
    Edit
  </button>
);

/** A command or file to copy, with its title and a Copy button. */
export const CodeBlock: React.FC<{ title: string; code: string; className?: string }> = ({ title, code, className = 'mb-3' }) => (
  <div className={`rounded border border-[#e4e4e4] bg-[#fafafa] ${className}`}>
    <div className={`flex items-center justify-between gap-3 border-b border-[#e4e4e4] px-2.5 py-1.5 text-[12px] ${MUTED}`}>
      <span className="min-w-0 truncate">{title}</span>
      <CopyButton value={code} what={title} />
    </div>
    <pre className={`m-0 overflow-x-auto whitespace-pre px-3 py-2.5 text-[12.5px] leading-[1.6] ${INK} ${FONT_MONO}`}>{code}</pre>
  </div>
);

export interface KeyValueRow {
  label: string;
  value: React.ReactNode;
  mono?: boolean;
  /** Adds a Copy button for this value. */
  copy?: string;
  /** Any other control for the row's right edge (an Edit button). */
  action?: React.ReactNode;
}

/** Label, value and an optional control per row, in one bordered box. */
export const KeyValueList: React.FC<{ rows: KeyValueRow[]; className?: string }> = ({ rows, className = 'mb-4' }) => (
  <div className={`rounded border border-[#e4e4e4] ${className}`}>
    {rows.map((r) => (
      <div
        key={r.label}
        className="grid grid-cols-1 items-center gap-x-2.5 gap-y-0.5 border-b border-[#e4e4e4] px-3 py-2 text-[13px] last:border-b-0 sm:grid-cols-[150px_minmax(0,1fr)_auto]"
      >
        <span className={MUTED}>{r.label}</span>
        <span className={`min-w-0 break-words ${INK} ${r.mono ? `${FONT_MONO} text-[12.5px]` : ''}`}>{r.value}</span>
        {r.copy ? <CopyButton value={r.copy} what={r.label} className="justify-self-start sm:justify-self-auto" /> : r.action ?? <span />}
      </div>
    ))}
  </div>
);

export interface DetailItem {
  term: string;
  value: React.ReactNode;
  mono?: boolean;
  copy?: string;
}

/** The term/value grid of the details panel. */
export const DetailList: React.FC<{ items: DetailItem[] }> = ({ items }) => (
  <dl className="m-0 grid grid-cols-1 gap-x-3 gap-y-1.5 text-[13px] sm:grid-cols-[140px_minmax(0,1fr)]">
    {items.map((it) => (
      <React.Fragment key={it.term}>
        <dt className={MUTED}>{it.term}</dt>
        <dd className={`m-0 mb-1.5 flex min-w-0 items-start gap-1.5 sm:mb-0 ${INK}`}>
          <span className={`min-w-0 break-all ${it.mono ? `${FONT_MONO} text-[12.5px]` : 'break-words'}`}>{it.value}</span>
          {it.copy && <CopyButton value={it.copy} what={it.term} />}
        </dd>
      </React.Fragment>
    ))}
  </dl>
);

/** The small grey heading over each block of the details panel. */
export const PanelHeading: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <h4 className={`mb-2 mt-5 text-[12px] font-semibold ${MUTED} ${FONT_BODY}`}>{children}</h4>
);

/* ── Steps ─────────────────────────────────────────────────────────────────────────────── */

export interface StepItem {
  title: string;
  hint?: string;
}

/**
 * A vertical list of steps that ticks only finished ones. Horizontal and without hints below the
 * lg breakpoint. Steps are not links: the flow decides when a step is done.
 */
export const Stepper: React.FC<{ steps: StepItem[]; current: number; label: string }> = ({ steps, current, label }) => (
  <ol
    aria-label={label}
    className="m-0 flex list-none gap-5 overflow-x-auto p-0 pb-1 lg:block lg:overflow-visible lg:border-l lg:border-[#e4e4e4] lg:pb-0"
  >
    {steps.map((s, i) => {
      const done = i < current;
      const on = i === current;
      return (
        <li
          key={s.title}
          aria-current={on ? 'step' : undefined}
          className={`relative flex shrink-0 items-center gap-2 whitespace-nowrap text-[13px] lg:block lg:whitespace-normal lg:py-2 lg:pl-4 ${
            on ? `font-semibold ${INK}` : done ? MUTED : FAINT
          }`}
        >
          <span
            aria-hidden="true"
            className={`grid h-5 w-5 shrink-0 place-items-center rounded-full border text-[11px] font-medium lg:absolute lg:left-[-11px] lg:top-2 ${FONT_MONO} ${
              on
                ? 'border-[#111] bg-[#111] text-white'
                : done
                  ? 'border-[#157a3c] bg-white text-[#157a3c]'
                  : 'border-[#d4d4d4] bg-white text-[#8a8a8a]'
            }`}
          >
            {done ? '✓' : i + 1}
          </span>
          <span className="sr-only">{done ? 'Done: ' : on ? 'Current step: ' : 'Not started: '}</span>
          <span>
            {s.title}
            {s.hint && <small className={`hidden text-[12px] font-normal lg:block ${FAINT}`}>{s.hint}</small>}
          </span>
        </li>
      );
    })}
  </ol>
);

/* ── Empty ─────────────────────────────────────────────────────────────────────────────── */

export const EmptyState: React.FC<{ title: string; children?: React.ReactNode; action?: React.ReactNode }> = ({ title, children, action }) => (
  <div className="px-6 py-10 text-center">
    <p className={`text-[14px] font-semibold ${INK}`}>{title}</p>
    {children && <p className={`mx-auto mt-1 max-w-md text-[13px] ${MUTED}`}>{children}</p>}
    {action && <div className="mt-4 flex justify-center gap-2">{action}</div>}
  </div>
);
