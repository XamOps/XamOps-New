import React from 'react';
import { MUTED } from './theme';

/** What the savings figure is based on: the share of the recorded instance-hours that could be priced. */
export const NO_HOURS_TEXT = 'No instance-hours recorded yet';

interface Coverage {
  status?: string;
  coveragePercent?: number | null;
  totalHours?: number | null;
  reason?: string | null;
}

/** "Based on 75% of recorded hours" under a priced estimate; nothing when no coverage is known. */
export const coverageText = (fig: Coverage | undefined | null): string | null => {
  if (!fig || fig.status !== 'PRICED' || fig.coveragePercent === null || fig.coveragePercent === undefined) return null;
  const pct = Math.round(fig.coveragePercent * 10) / 10;
  return `Based on ${pct}% of recorded hours`;
};

/** True when a priced figure covers no recorded hours at all (a zero that means "nothing ran yet", not "no savings"). */
export const hasNoHours = (fig: Coverage | undefined | null): boolean =>
  !!fig && fig.status === 'PRICED' && (fig.totalHours === 0 || fig.reason === NO_HOURS_TEXT);

export const CoverageNote: React.FC<{ fig: Coverage | undefined | null; className?: string }> = ({ fig, className = '' }) => {
  const text = coverageText(fig);
  if (!text) return null;
  return (
    <p className={`text-[11px] ${MUTED} ${className}`} data-testid="coverage-note">
      {text}
    </p>
  );
};

export default CoverageNote;
