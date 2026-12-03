import React from 'react';
import { Icon } from '@iconify/react';
import { parseTs } from './kytteMetrics';

export const fmtDuration = (ns: number | null | undefined) => {
  if (ns == null) return '-';
  const s = ns / 1e9;
  if (s >= 60) return `${Math.floor(s / 60)}m ${Math.round(s % 60)}s`;
  return s >= 1 ? `${s.toFixed(1)}s` : `${Math.round(s * 1000)}ms`;
};
export const fmtCost = (v: number | null | undefined, digits = 3) => (v == null ? '-' : `$${v.toFixed(digits)}`);
export const fmtNum = (v: number | null | undefined) => (v == null ? '-' : Math.round(v).toLocaleString());
export const fmtPct = (v: number | null | undefined) => (v == null ? '-' : `${v.toFixed(1)}%`);
export const fmtTokens = (v: number | null | undefined) => {
  if (v == null) return '-';
  return v >= 1000 ? `${(v / 1000).toFixed(1)}k` : `${Math.round(v)}`;
};
export const fmtDateTime = (iso: string | number | null | undefined) => {
  const ms = typeof iso === 'number' ? iso : parseTs(iso);
  return ms == null ? '-' : new Date(ms).toLocaleString();
};
export const fmtAgo = (iso: string | number | null | undefined, now = Date.now()) => {
  const ms = typeof iso === 'number' ? iso : parseTs(iso);
  if (ms == null) return '-';
  const s = Math.max(0, (now - ms) / 1000);
  if (s < 60) return 'just now';
  if (s < 3600) return `${Math.floor(s / 60)}m ago`;
  if (s < 86400) return `${Math.floor(s / 3600)}h ago`;
  if (s < 7 * 86400) return `${Math.floor(s / 86400)}d ago`;
  if (s < 30 * 86400) return `${Math.floor(s / (7 * 86400))}w ago`;
  return `${Math.floor(s / (30 * 86400))}mo ago`;
};
export const shortId = (id: string) => id.slice(0, 8);

export const Card: React.FC<{ title?: React.ReactNode; action?: React.ReactNode; className?: string; children: React.ReactNode }> = ({ title, action, className = '', children }) => (
  <section className={`bg-white border border-[rgba(0,0,0,0.12)] rounded-xl ${className}`}>
    {(title || action) && (
      <header className="px-4 py-3 border-b border-[rgba(0,0,0,0.08)] flex items-center justify-between gap-3">
        <h3 className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">{title}</h3>
        {action}
      </header>
    )}
    {children}
  </section>
);

export const KpiStrip: React.FC<{ items: { label: string; value: React.ReactNode; hint?: React.ReactNode; accent?: string }[] }> = ({ items }) => (
  <div className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl grid divide-x divide-[rgba(0,0,0,0.08)]"
    style={{ gridTemplateColumns: `repeat(${items.length}, minmax(0, 1fr))` }}>
    {items.map(k => (
      <div key={k.label} className="p-4 min-w-0">
        <p className="text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.5)] font-medium truncate">{k.label}</p>
        <p className={`mt-1 text-2xl font-semibold tabular-nums ${k.accent ?? 'text-[rgba(0,0,0,0.88)]'}`}>{k.value}</p>
        {k.hint && <p className="mt-0.5 text-[11px] text-[rgba(0,0,0,0.5)] truncate">{k.hint}</p>}
      </div>
    ))}
  </div>
);

type Tone = 'green' | 'red' | 'amber' | 'blue' | 'gray' | 'purple';
const TONES: Record<Tone, string> = {
  green: 'bg-emerald-50 text-emerald-700 border-emerald-200',
  red: 'bg-red-50 text-red-700 border-red-200',
  amber: 'bg-amber-50 text-amber-700 border-amber-200',
  blue: 'bg-blue-50 text-blue-700 border-blue-200',
  gray: 'bg-[rgba(0,0,0,0.04)] text-[rgba(0,0,0,0.6)] border-[rgba(0,0,0,0.1)]',
  purple: 'bg-violet-50 text-violet-700 border-violet-200',
};
export const Badge: React.FC<{ tone: Tone; children: React.ReactNode; title?: string }> = ({ tone, children, title }) => (
  <span title={title} className={`inline-flex items-center gap-1 px-2 py-0.5 rounded-md border text-[11px] font-medium whitespace-nowrap ${TONES[tone]}`}>{children}</span>
);

export const FIX_BADGE: Record<string, { tone: Tone; label: string }> = {
  ready: { tone: 'green', label: 'Ready' },
  'needs-you': { tone: 'amber', label: 'Needs your call' },
  learning: { tone: 'blue', label: 'Learning' },
  'not-started': { tone: 'gray', label: 'Not started' },
};

export const SearchBox: React.FC<{ value: string; onChange: (v: string) => void; placeholder: string }> = ({ value, onChange, placeholder }) => (
  <label className="relative flex-1 min-w-[220px]">
    <Icon icon="mdi:magnify" width={15} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-[rgba(0,0,0,0.4)]" />
    <input value={value} onChange={e => onChange(e.target.value)} placeholder={placeholder} aria-label={placeholder}
      className="w-full pl-8 pr-3 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md focus:outline-none focus:border-[rgba(0,0,0,0.35)]" />
  </label>
);

export const Select: React.FC<{ label: string; value: string; onChange: (v: string) => void; options: { key: string; label: string }[] }> = ({ label, value, onChange, options }) => (
  <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">
    {label}
    <select value={value} onChange={e => onChange(e.target.value)}
      className="min-w-[140px] px-2 py-1.5 text-xs text-[rgba(0,0,0,0.88)] border border-[rgba(0,0,0,0.12)] rounded-md bg-white">
      {options.map(o => <option key={o.key} value={o.key}>{o.label}</option>)}
    </select>
  </label>
);

export const Empty: React.FC<{ icon?: string; title: string; body?: string }> = ({ icon = 'mdi:tray-remove', title, body }) => (
  <div className="py-14 text-center">
    <Icon icon={icon} width={26} className="mx-auto mb-2 text-[rgba(0,0,0,0.3)]" />
    <p className="text-sm font-medium text-[rgba(0,0,0,0.7)]">{title}</p>
    {body && <p className="mt-1 text-xs text-[rgba(0,0,0,0.5)] max-w-md mx-auto">{body}</p>}
  </div>
);

export const BackLink: React.FC<{ onClick: () => void; label: string }> = ({ onClick, label }) => (
  <button onClick={onClick} className="inline-flex items-center gap-1 text-xs text-[rgba(0,0,0,0.55)] hover:text-black">
    <Icon icon="mdi:arrow-left" width={14} /> {label}
  </button>
);

export const Th: React.FC<{ children?: React.ReactNode; right?: boolean }> = ({ children, right }) => (
  <th className={`px-4 py-2 text-[10px] uppercase tracking-wider font-medium text-[rgba(0,0,0,0.5)] ${right ? 'text-right' : 'text-left'}`}>{children}</th>
);

/** Pulls readable text out of a Kytte span input/output (chat messages, content blocks, or plain values). */
export const readableText = (v: unknown): string => {
  if (v == null) return '';
  if (typeof v === 'string') return v;
  if (Array.isArray(v)) return v.map(readableText).filter(Boolean).join('\n\n');
  if (typeof v === 'object') {
    const o = v as Record<string, unknown>;
    if (typeof o.text === 'string') return o.text;
    if ('messages' in o) return readableText(o.messages);
    if ('content' in o) {
      const role = typeof o.role === 'string' ? `[${o.role}] ` : '';
      return role + readableText(o.content);
    }
    if ('toolResult' in o) return readableText(o.toolResult);
    if ('toolUse' in o) return `tool call: ${JSON.stringify(o.toolUse)}`;
  }
  return JSON.stringify(v, null, 2);
};
