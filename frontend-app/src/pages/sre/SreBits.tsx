import React from 'react';
import type { SreInvestigation } from './sreApi';
import { ChipTone, stateChip } from './sreModel';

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

const TONE: Record<ChipTone, [string, string]> = {
  red: ['text-red-700 border-red-200 bg-red-50', 'text-red-300 border-red-800 bg-[rgba(248,113,113,0.1)]'],
  blue: ['text-blue-700 border-blue-200 bg-blue-50', 'text-blue-300 border-blue-800 bg-[rgba(96,165,250,0.1)]'],
  green: ['text-green-700 border-green-200 bg-green-50', 'text-green-300 border-green-800 bg-[rgba(74,222,128,0.1)]'],
  amber: ['text-amber-700 border-amber-200 bg-amber-50', 'text-amber-300 border-amber-800 bg-[rgba(251,191,36,0.1)]'],
  grey: ['text-[rgba(0,0,0,0.6)] border-[rgba(0,0,0,0.15)]', 'text-[rgba(255,255,255,0.7)] border-[rgba(255,255,255,0.2)]'],
};

/** The incident's state as one coloured chip. */
export const StateChip: React.FC<{ state: string | null | undefined; dark: boolean }> = ({ state, dark }) => {
  const { label, tone } = stateChip(state);
  return <Pill className={TONE[tone][dark ? 1 : 0]}>{label}</Pill>;
};
