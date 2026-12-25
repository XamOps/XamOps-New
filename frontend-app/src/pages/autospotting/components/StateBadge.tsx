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
  neutral: 'bg-neutral-400',
  notSupported: 'bg-neutral-200',
  danger: 'bg-red-700',
};
export const StateDot: React.FC<{ dot: Dot; pulse?: boolean }> = ({ dot, pulse }) => (
  <span aria-hidden="true" className={`inline-block h-2 w-2 shrink-0 rounded-sm ${DOT_CLASS[dot]} ${pulse ? 'animate-pulse' : ''}`} />
);
export const StateBadge: React.FC<{ row: BadgeRow }> = ({ row }) => {
  const plain = plainStateOf(row);
  return (
    <span title={describeState(row).sentence} className="inline-flex items-center gap-1.5 whitespace-nowrap text-[13px] font-semibold text-neutral-900">
      <StateDot dot={plain.dot} pulse={plain.bucket === 'starting'} />
      {plain.label}
    </span>
  );
};
export default StateBadge;
