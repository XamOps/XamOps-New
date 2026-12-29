import React, { useContext, useEffect } from 'react';
import { Icon } from '@iconify/react';
import { Link } from 'react-router-dom';
import { fmtAgo } from '../shared';
import { useOptionalTopbarDispatch } from '../../../../contexts/TopbarContext';
import { KytteDataContext } from './data';

/**
 * The building blocks of the Agent Observability console, styled after the Kytte console so the two
 * read the same: warm paper surfaces, hairline borders, small uppercase labels, mono figures and one
 * blue accent. Colours live here only.
 */
export const C = {
  // White, like every other XamOps page: the console is part of XamOps, not a framed app inside it.
  paper: 'bg-white',
  surface: 'bg-[#F7F6F2]',
  border: 'border-[#E6E4E0]',
  divide: 'divide-[#E6E4E0]',
  text: 'text-[#23211F]',
  strong: 'text-[#121715]',
  muted: 'text-[#6B665D]',
  quiet: 'text-[#8A857C]',
  brand: 'text-[#1D62D7]',
  brandBg: 'bg-[#1D62D7]',
  brandSoft: 'bg-[#F0F5FF]',
};

export const BASE = '/aiops/agent-observability';

export type Crumb = { label: string; to?: string; icon?: string };

/** "Updated 2m ago" and Refresh, for the XamOps top bar. Rendered by the top bar, so it takes its data as props. */
const TopbarStatus: React.FC<{ actions?: React.ReactNode; loadedAt: Date | null; loading: boolean; reload?: () => void }> = ({ actions, loadedAt, loading, reload }) => (
  <div className="flex items-center gap-3">
    {actions}
    {reload && (
      <>
        <span className="text-[11px] text-[rgba(0,0,0,0.45)] whitespace-nowrap" title={loadedAt?.toLocaleString()}>
          Updated {loadedAt ? fmtAgo(loadedAt.getTime()) : '-'}
        </span>
        <button onClick={reload} disabled={loading} title="Refresh" aria-label="Refresh agent data"
          className="flex items-center gap-1.5 px-2 py-1.5 text-xs font-medium text-[rgba(0,0,0,0.6)] bg-[rgba(0,0,0,0.04)] border border-[rgba(0,0,0,0.08)] rounded-md hover:bg-[rgba(0,0,0,0.06)] transition-colors disabled:opacity-50">
          <Icon icon="lucide:refresh-cw" width={13} className={loading ? 'animate-spin' : ''} />
        </button>
      </>
    )}
  </div>
);

/**
 * A console page's header, shown in the XamOps top bar rather than as a header of its own: the title and a
 * plain-text subtitle become the top bar's title and subtitle, the badge sits beside the title, and the page's
 * controls join "Updated" and Refresh on the right. The page list is in the XamOps sidebar, so list pages
 * render nothing here. A detail page keeps a slim line above its content: a link back to its list, and any
 * detail that is more than text (ids, pills, links).
 */
export const PageHeader: React.FC<{
  crumbs: Crumb[];
  title: React.ReactNode;
  /** The top bar's title when `title` is not plain text. Defaults to the last crumb. */
  titleText?: string;
  subtitle?: React.ReactNode;
  badge?: React.ReactNode;
  actions?: React.ReactNode;
  above?: React.ReactNode;
}> = ({ crumbs, title, titleText, subtitle, badge, actions, above }) => {
  const topbar = useOptionalTopbarDispatch();
  const data = useContext(KytteDataContext);
  const text = typeof title === 'string' ? title : (titleText ?? crumbs[crumbs.length - 1]?.label ?? 'Agent Observability');
  const subtitleText = typeof subtitle === 'string' ? subtitle : null;

  useEffect(() => {
    topbar?.setTitle(text);
    topbar?.setSubtitle(subtitleText);
  }, [topbar, text, subtitleText]);
  // Nodes are new on every render (their handlers close over page state), so they are pushed each time. The
  // dispatch-only hook means the page never re-renders when the bar does, so this cannot loop.
  useEffect(() => {
    topbar?.setTitleAdornment(badge ?? null);
    topbar?.setActions(<TopbarStatus actions={actions} loadedAt={data?.loadedAt ?? null} loading={!!data?.loading} reload={data?.reload} />);
  });
  useEffect(() => () => {
    topbar?.setTitle(null);
    topbar?.setSubtitle(null);
    topbar?.setTitleAdornment(null);
    topbar?.clearActions();
  }, [topbar]);

  const parent = crumbs.length > 1 ? crumbs[crumbs.length - 2] : null;
  const richSubtitle = subtitle != null && typeof subtitle !== 'string' ? subtitle : null;
  // Outside a TopbarProvider (a page rendered on its own) there is no bar to carry the title, so it stays here.
  const ownTitle = !topbar;
  if (!parent && !above && !richSubtitle && !ownTitle) return null;
  return (
    <div className={`px-6 pt-4 text-[12px] ${C.muted}`}>
      {(parent || above) && (
        <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
          {parent?.to && (
            <Link to={parent.to} className={`inline-flex items-center gap-1 ${C.brand} hover:underline`}>
              <Icon icon="lucide:arrow-left" width={13} />{parent.label}
            </Link>
          )}
          {above && <span className="text-[11px]">{above}</span>}
        </div>
      )}
      {ownTitle && (
        <div className="mt-1 flex items-center gap-2">
          <h1 className={`text-[20px] font-semibold ${C.strong} truncate`}>{title}</h1>
          {badge}
          {actions && <div className="ml-auto flex items-center gap-2">{actions}</div>}
        </div>
      )}
      {(richSubtitle || (ownTitle && subtitleText)) && <div className="mt-1.5">{richSubtitle ?? subtitleText}</div>}
    </div>
  );
};

export const Segmented: React.FC<{ options: { key: string; label: string }[]; value: string; onChange: (k: string) => void; label: string }> = ({ options, value, onChange, label }) => (
  <div role="radiogroup" aria-label={label} className={`inline-flex p-0.5 rounded-md border ${C.border} ${C.surface}`}>
    {options.map(o => (
      <button key={o.key} role="radio" aria-checked={value === o.key} onClick={() => onChange(o.key)}
        className={`px-2.5 py-1 text-[12px] rounded ${value === o.key ? `bg-white shadow-sm font-medium ${C.text}` : `${C.muted} hover:text-[#23211F]`}`}>
        {o.label}
      </button>
    ))}
  </div>
);

export const RANGE_OPTIONS = [
  { key: '24h', label: 'Last 24 hours' },
  { key: '7d', label: 'Last 7 days' },
  { key: '30d', label: 'Last 30 days' },
  { key: '60d', label: 'Last 60 days' },
  { key: 'all', label: 'All time' },
] as const;

export const RangeSelect: React.FC<{ value: string; onChange: (v: string) => void }> = ({ value, onChange }) => (
  <label className={`relative inline-flex items-center h-8 pl-8 pr-2 rounded-md border ${C.border} bg-white text-[13px] ${C.text}`}>
    <Icon icon="lucide:calendar" width={13} className={`absolute left-2.5 ${C.muted}`} />
    <select aria-label="Time range" value={value} onChange={e => onChange(e.target.value)} className="bg-transparent pr-1 focus:outline-none cursor-pointer">
      {RANGE_OPTIONS.map(o => <option key={o.key} value={o.key}>{o.label}</option>)}
    </select>
  </label>
);

export const Panel: React.FC<{ className?: string; children: React.ReactNode }> = ({ className = '', children }) => (
  <section className={`rounded-lg border ${C.border} ${C.paper} ${className}`}>{children}</section>
);

export type Kpi = { label: string; value: React.ReactNode; unit?: React.ReactNode; hint?: React.ReactNode; accent?: boolean; icon?: string };

/** The bordered strip of figures that opens most pages. */
export const KpiRow: React.FC<{ items: Kpi[] }> = ({ items }) => (
  <div className={`grid rounded-md border ${C.border} divide-x ${C.divide} bg-white/40`} style={{ gridTemplateColumns: `repeat(${items.length}, minmax(0, 1fr))` }}>
    {items.map(k => (
      <div key={k.label} className="px-4 py-3 min-w-0">
        <p className={`flex items-center gap-1 text-[10px] font-semibold uppercase tracking-wider ${C.muted} truncate`}>
          {k.icon && <Icon icon={k.icon} width={11} className={k.accent ? C.brand : ''} />}{k.label}
        </p>
        <p className={`mt-1 font-mono text-[22px] leading-7 font-semibold tabular-nums ${k.accent ? C.brand : C.strong}`}>
          {k.value}{k.unit && <span className={`ml-1 text-[12px] font-normal ${C.muted}`}>{k.unit}</span>}
        </p>
        {k.hint && <p className={`mt-0.5 text-[11px] ${C.muted} truncate`}>{k.hint}</p>}
      </div>
    ))}
  </div>
);

export const FilterSelect: React.FC<{ label: string; value: string; onChange: (v: string) => void; options: { key: string; label: string }[]; width?: string }> = ({ label, value, onChange, options, width = 'w-[126px]' }) => (
  <label className={`flex flex-col gap-1 text-[11px] ${C.text}`}>
    {label}
    <select value={value} onChange={e => onChange(e.target.value)}
      className={`${width} h-8 px-2 rounded-md border ${C.border} bg-white text-[13px] ${C.text} focus:outline-none focus:border-[#1D62D7]`}>
      {options.map(o => <option key={o.key} value={o.key}>{o.label}</option>)}
    </select>
  </label>
);

export const SearchField: React.FC<{ value: string; onChange: (v: string) => void; placeholder: string; label?: string }> = ({ value, onChange, placeholder, label = 'Search' }) => (
  <label className={`flex flex-col gap-1 text-[11px] ${C.text}`}>
    {label}
    <span className="relative">
      <Icon icon="lucide:search" width={13} className={`absolute left-2.5 top-1/2 -translate-y-1/2 ${C.quiet}`} />
      <input value={value} onChange={e => onChange(e.target.value)} placeholder={placeholder} aria-label={placeholder}
        className={`w-[226px] h-8 pl-8 pr-2 rounded-md border ${C.border} bg-white text-[13px] ${C.text} placeholder:text-[#8A857C] focus:outline-none focus:border-[#1D62D7]`} />
    </span>
  </label>
);

/** The filter row above a table: filters on the left, a count on the right. */
export const FilterBar: React.FC<{ count?: React.ReactNode; children: React.ReactNode }> = ({ count, children }) => (
  <div className="flex flex-wrap items-end gap-2.5 px-4 py-3">
    {children}
    {count != null && <span className={`ml-auto pb-2 text-[12px] ${C.muted}`}>{count}</span>}
  </div>
);

export const Th: React.FC<{ children?: React.ReactNode; right?: boolean; className?: string }> = ({ children, right, className = '' }) => (
  <th className={`px-3 py-2.5 text-[10px] font-semibold uppercase tracking-wider ${C.muted} ${right ? 'text-right' : 'text-left'} ${className}`}>{children}</th>
);

export const TableHead: React.FC<{ children: React.ReactNode }> = ({ children }) => (
  <thead className={`${C.surface} border-y ${C.border}`}><tr>{children}</tr></thead>
);

export const rowClass = `border-b border-[#EFEDE9] last:border-0 hover:bg-[#F7F6F2] cursor-pointer`;

type Tone = 'green' | 'red' | 'amber' | 'orange' | 'blue' | 'gray';
const PILL: Record<Tone, string> = {
  green: 'bg-[#ECFDF5] text-[#047857] border-[#A7F3D0]',
  red: 'bg-[#FEF2F2] text-[#B91C1C] border-[#FECACA]',
  amber: 'bg-[#FFFBEB] text-[#B45309] border-[#FDE68A]',
  orange: 'bg-[#FFF7ED] text-[#C2410C] border-[#FED7AA]',
  blue: 'bg-[#EFF6FF] text-[#1D4ED8] border-[#BFDBFE]',
  gray: 'bg-white text-[#5B5750] border-[#E6E4E0]',
};
const DOT: Record<Tone, string> = { green: 'bg-[#10B981]', red: 'bg-[#EF4444]', amber: 'bg-[#F59E0B]', orange: 'bg-[#F97316]', blue: 'bg-[#3B82F6]', gray: 'bg-[#A8A29E]' };

export const Pill: React.FC<{ tone?: Tone; dot?: boolean; children: React.ReactNode; title?: string }> = ({ tone = 'gray', dot, children, title }) => (
  <span title={title} className={`inline-flex items-center gap-1 px-1.5 py-px rounded border text-[11px] font-medium whitespace-nowrap ${PILL[tone]}`}>
    {dot && <span className={`w-1.5 h-1.5 rounded-full ${DOT[tone]}`} />}{children}
  </span>
);

export const Dot: React.FC<{ tone: Tone }> = ({ tone }) => <span className={`inline-block w-1.5 h-1.5 rounded-full ${DOT[tone]}`} />;

export const Ago: React.FC<{ at: string | number | null | undefined }> = ({ at }) => (
  <span className={`inline-flex items-center gap-1 px-1.5 py-px rounded border ${C.border} bg-white text-[11px] ${C.muted} whitespace-nowrap`}>
    <Icon icon="lucide:clock" width={11} />{fmtAgo(at)}
  </span>
);

export const SectionTitle: React.FC<{ icon?: string; children: React.ReactNode }> = ({ icon, children }) => (
  <div className="flex items-center gap-2 mt-2">
    {icon && <Icon icon={icon} width={15} className={C.muted} />}
    <h2 className={`text-[14px] font-semibold ${C.strong} whitespace-nowrap`}>{children}</h2>
    <span className={`flex-1 border-t ${C.border}`} />
  </div>
);

export const CardTitle: React.FC<{ title: React.ReactNode; sub?: React.ReactNode; right?: React.ReactNode }> = ({ title, sub, right }) => (
  <div className={`flex items-start justify-between gap-3 px-4 py-3 border-b ${C.border}`}>
    <div>
      <h3 className={`text-[14px] font-semibold ${C.strong}`}>{title}</h3>
      {sub && <p className={`text-[12px] ${C.muted}`}>{sub}</p>}
    </div>
    {right}
  </div>
);

/** A numbered step card, as on an issue's page (1 Source, 2 How Kytte detects it, 3 Fix). */
export const StepCard: React.FC<{ n: number; title: string; right?: React.ReactNode; children: React.ReactNode }> = ({ n, title, right, children }) => (
  <Panel className="overflow-hidden">
    <div className="flex items-center justify-between px-4 pt-3.5 pb-2">
      <h3 className={`flex items-center gap-2 text-[15px] font-semibold ${C.strong}`}>
        <span className={`text-[11px] font-mono ${C.muted}`}>{n}</span>{title}
      </h3>
      {right}
    </div>
    {children}
  </Panel>
);

export const EmptyState: React.FC<{ title: string; body?: string; icon?: string }> = ({ title, body, icon }) => (
  <div className="py-12 text-center">
    {icon ? <Icon icon={icon} width={22} className={`mx-auto mb-2 ${C.quiet}`} /> : <p className={`mb-2 tracking-[0.3em] ${C.quiet}`}>- - - - -</p>}
    <p className={`text-[14px] font-semibold ${C.strong}`}>{title}</p>
    {body && <p className={`mt-1 text-[12px] ${C.muted} max-w-md mx-auto`}>{body}</p>}
  </div>
);

export const Loading: React.FC<{ label?: string }> = ({ label = 'Loading...' }) => (
  <div className={`py-12 text-center text-[13px] ${C.muted}`}>{label}</div>
);

/** A tiny line chart for a table cell. */
export const Sparkline: React.FC<{ values: number[]; width?: number; height?: number; tone?: 'gray' | 'green' }> = ({ values, width = 104, height = 22, tone = 'gray' }) => {
  if (values.length === 0) return <span className={`text-[11px] ${C.quiet}`}>-</span>;
  const max = Math.max(1, ...values);
  const step = values.length > 1 ? width / (values.length - 1) : 0;
  const pts = values.map((v, i) => `${(i * step).toFixed(1)},${(height - (v / max) * (height - 2) - 1).toFixed(1)}`).join(' ');
  return (
    <svg width={width} height={height} aria-hidden className="inline-block">
      <polyline points={pts} fill="none" stroke={tone === 'green' ? '#10B981' : '#57534E'} strokeWidth="1.2" />
    </svg>
  );
};

/** The row of squares that shows each run oldest first: grey clean, blue recovered, red failed. */
export const RunStrip: React.FC<{ runs: ('clean' | 'recovered' | 'failed')[]; onPick?: (i: number) => void }> = ({ runs, onPick }) => (
  <div className="flex flex-wrap gap-[3px]">
    {runs.map((r, i) => (
      <button key={i} onClick={onPick ? () => onPick(i) : undefined} aria-label={`Run ${i + 1}: ${r}`}
        className={`w-[9px] h-[9px] rounded-[2px] ${r === 'failed' ? 'bg-[#F87171]' : r === 'recovered' ? 'bg-[#3B82F6]' : 'bg-[#6B7280]'} ${onPick ? 'hover:opacity-70' : 'cursor-default'}`} />
    ))}
  </div>
);

export const SubTabs: React.FC<{ tabs: { key: string; label: string }[]; value: string; onChange: (k: string) => void; className?: string }> = ({ tabs, value, onChange, className = '' }) => (
  <div role="tablist" className={`flex gap-1 border-b ${C.border} ${className}`}>
    {tabs.map(t => (
      <button key={t.key} role="tab" aria-selected={value === t.key} onClick={() => onChange(t.key)}
        className={`px-3 py-2 -mb-px text-[13px] border-b-2 ${value === t.key ? `border-[#1D62D7] ${C.strong} font-medium` : `border-transparent ${C.muted} hover:text-[#23211F]`}`}>
        {t.label}
      </button>
    ))}
  </div>
);

export const Field: React.FC<{ label: string; children: React.ReactNode }> = ({ label, children }) => (
  <div className="flex justify-between gap-3 py-1.5 text-[12px]">
    <dt className={C.muted}>{label}</dt>
    <dd className={`text-right ${C.text} break-all`}>{children}</dd>
  </div>
);

export const FrameworkIcon: React.FC<{ framework?: string | null }> = ({ framework }) => (
  <Icon icon={framework === 'strands' ? 'lucide:dna' : 'lucide:bot'} width={14} className="text-[#16A34A] shrink-0" />
);

export const inAll = (value: string) => value === 'any' || value === 'all';
