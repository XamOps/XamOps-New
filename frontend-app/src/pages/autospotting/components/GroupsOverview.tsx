import React from 'react';
import type { CostPeriod, CostView, GroupRow } from '../../../api/autospottingApi';
import KpiStrip from './KpiStrip';
import RunningInstancesCard from './RunningInstancesCard';
import { CARD } from './theme';
interface Props {
  rows: GroupRow[];
  partial: boolean;
  accruingNotFinal?: number | null;
  cost?: { data?: CostView; isLoading?: boolean } | null;
  /** AWS accounts only: the Spot share graph. */
  accountId?: number | null;
  /** The one Today / Month / Projected choice, shared with the group table. */
  period?: CostPeriod;
  onPeriodChange?: (p: CostPeriod) => void;
}
/** The one card at the top of the Groups tab: the savings summary beside the Spot share graph. */
const GroupsOverview: React.FC<Props> = ({ rows, partial, accruingNotFinal, cost, accountId, period, onPeriodChange }) => (
  <div className={`${CARD} mb-5 grid gap-6 p-5 ${accountId ? 'lg:grid-cols-[minmax(0,330px)_minmax(0,1fr)] lg:gap-8' : ''}`}>
    <KpiStrip rows={rows} partial={partial} accruingNotFinal={accruingNotFinal} cost={cost} period={period} onPeriodChange={onPeriodChange} />
    {accountId ? (
      <div className="min-w-0 lg:border-l lg:border-[rgba(0,0,0,0.08)] lg:pl-8">
        <RunningInstancesCard accountId={accountId} />
      </div>
    ) : null}
  </div>
);
export default GroupsOverview;
