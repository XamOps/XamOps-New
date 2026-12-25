import React from 'react';
import type { GroupRow } from '../../../api/autospottingApi';
import { describeState } from './groupState';
import { plainStateOf, type Dot } from './plainState';
/**
 * The plain state of a group: an 8px square dot in the state colour and the label in words (mockup-spec.md). The label
 * always says the state, so meaning never depends on colour. The title carries the one-sentence description.
 */
type BadgeRow = Pick<GroupRow, 'state' | 'enableAllowed' | 'externalSpot'> &
  Partial<Pick<GroupRow, 'stateView' | 'removedFromAws' | 'blockers' | 'monthlySavings' | 'savingsUnknown'>>;
export const DOT_CLASS: Record<Dot, string> = {
  saving: 'bg-green-600',
  attention: 'bg-amber-600',
  starting: 'bg-blue-600',
  neutral: 'bg-slate-500',
  notSupported: 'bg-slate-400',
  danger: 'bg-red-700',
};
/** The tinted pill behind each state: text is the 800/900 shade on a 100 tint (7:1 or better). The label still says the state. */
export const PILL_CLASS: Record<Dot, string> = {
  saving: 'border-green-200 bg-green-100 text-green-800',
  attention: 'border-amber-200 bg-amber-100 text-amber-900',
  starting: 'border-blue-200 bg-blue-100 text-blue-800',
  neutral: 'border-slate-200 bg-slate-100 text-slate-700',
  notSupported: 'border-slate-200 bg-slate-100 text-slate-700',
  danger: 'border-red-200 bg-red-100 text-red-800',
};
export const StateDot: React.FC<{ dot: Dot; pulse?: boolean }> = ({ dot, pulse }) => (
  <span aria-hidden="true" className={`inline-block h-2 w-2 shrink-0 rounded-sm ${DOT_CLASS[dot]} ${pulse ? 'animate-pulse' : ''}`} />
);
export const StateBadge: React.FC<{ row: BadgeRow }> = ({ row }) => {
  const plain = plainStateOf(row);
  return (
    <span title={describeState(row).sentence} className={`inline-flex items-center gap-1.5 whitespace-nowrap rounded-full border px-2.5 py-0.5 text-[12px] font-semibold ${PILL_CLASS[plain.dot]}`}>
      <StateDot dot={plain.dot} pulse={plain.bucket === 'starting'} />
      {plain.label}
    </span>
  );
};
export default StateBadge;
