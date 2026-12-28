import React from 'react';
import { TonePill } from '../../components/XamPulse/ui/ui';
import type { SreInvestigation } from './sreApi';
import { ChipTone, stateChip } from './sreModel';

type XpTone = 'ok' | 'warn' | 'crit' | 'nodata';

/** Colour only for meaning: red critical, amber needs attention, grey anything else. */
export const severityTone = (severity: string): 'crit' | 'warn' | 'nodata' => {
  const s = (severity || '').toUpperCase();
  if (s === 'CRITICAL' || s === 'HIGH') return 'crit';
  if (s === 'WARNING' || s === 'MEDIUM') return 'warn';
  return 'nodata';
};

export const Pill: React.FC<{ className: string; children: React.ReactNode }> = ({ className, children }) => (
  <span className={`xp-pill ${className}`}>{children}</span>
);

/** One-line state of an investigation, for the list and the detail header. */
export const InvestigationBadge: React.FC<{ inv: SreInvestigation | null | undefined; dark?: boolean; resolved?: boolean }> = ({ inv, resolved }) => {
  const muted = 'xp-muted xp-t-sm';
  // Resolved incidents are investigated only on request, so no investigation is not "queued".
  if (!inv && resolved) return <span className={muted}>Not investigated</span>;
  if (!inv || inv.status === 'PENDING') return <span className={muted}>Queued</span>;
  if (inv.status === 'RUNNING') return <span className={muted}>Investigating</span>;
  if (inv.status === 'FAILED') return <span className="xp-crit-text xp-t-sm">Could not finish</span>;
  if (inv.status === 'SKIPPED') return <span className={muted}>Skipped</span>;
  return (
    <span className="xp-ok-text xp-t-sm">
      Done{inv.confidence ? `, ${inv.confidence.toLowerCase()} confidence` : ''}
    </span>
  );
};

export const formatTime = (iso?: string | null): string => {
  if (!iso) return '';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString();
};

const TONE: Record<ChipTone, XpTone> = { red: 'crit', amber: 'warn', green: 'ok', grey: 'nodata' };

/** The incident's state as one coloured chip. */
export const StateChip: React.FC<{ state: string | null | undefined; dark?: boolean }> = ({ state }) => {
  const { label, tone } = stateChip(state);
  return <TonePill tone={TONE[tone]}>{label}</TonePill>;
};
