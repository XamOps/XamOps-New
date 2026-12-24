import React from 'react';
import type { SreInvestigation } from './sreApi';

/** Colour only for meaning: red failure/critical, amber attention, blue in progress, green done. */
export const severityClass = (severity: string, dark: boolean): string => {
  const s = (severity || '').toUpperCase();
  if (s === 'CRITICAL' || s === 'HIGH') return dark ? 'text-red-300 border-red-800' : 'text-red-700 border-red-200';
  if (s === 'WARNING' || s === 'MEDIUM') return dark ? 'text-amber-300 border-amber-800' : 'text-amber-700 border-amber-200';
  return dark ? 'text-[rgba(255,255,255,0.7)] border-[rgba(255,255,255,0.2)]' : 'text-[rgba(0,0,0,0.6)] border-[rgba(0,0,0,0.15)]';
};

export const Pill: React.FC<{ className: string; children: React.ReactNode }> = ({ className, children }) => (
  <span className={`inline-flex items-center px-2 py-0.5 rounded-full border text-[11px] font-medium ${className}`}>{children}</span>
);

/** One-line state of an investigation, for the list and the detail header. */
export const InvestigationBadge: React.FC<{ inv: SreInvestigation | null | undefined; dark: boolean; resolved?: boolean }> = ({ inv, dark, resolved }) => {
  const muted = dark ? 'text-[rgba(255,255,255,0.55)]' : 'text-[rgba(0,0,0,0.5)]';
  // Resolved incidents are investigated only on request, so no investigation is not "queued".
  if (!inv && resolved) return <span className={`text-[12px] ${muted}`}>Not investigated</span>;
  if (!inv || inv.status === 'PENDING') return <span className={`text-[12px] ${dark ? 'text-blue-300' : 'text-blue-700'}`}>Queued</span>;
  if (inv.status === 'RUNNING') return <span className={`text-[12px] ${dark ? 'text-blue-300' : 'text-blue-700'}`}>Investigating</span>;
  if (inv.status === 'FAILED') return <span className={`text-[12px] ${dark ? 'text-red-300' : 'text-red-700'}`}>Could not finish</span>;
  if (inv.status === 'SKIPPED') return <span className={`text-[12px] ${muted}`}>Skipped</span>;
  return (
    <span className={`text-[12px] ${dark ? 'text-green-300' : 'text-green-700'}`}>
      Done{inv.confidence ? `, ${inv.confidence.toLowerCase()} confidence` : ''}
    </span>
  );
};

export const formatTime = (iso?: string | null): string => {
  if (!iso) return '';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString();
};
