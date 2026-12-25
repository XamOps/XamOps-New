/**
 * Overview (the default tab): the five KPIs, the daily cost chart and the groups that need the customer. Every figure
 * is read from the account's own data (groups, cost estimate, insights, analytics); nothing is typed in.
 */
import React from 'react';
import type { CostView, GroupRow } from '../../../api/autospottingApi';
import { useAnalytics } from '../../../hooks/autospotting/useAnalytics';
import { useAnalyticsInsights } from '../../../hooks/autospotting/useAnalyticsInsights';
import KpiRow from '../components/KpiRow';
import DailyCostChart from '../components/DailyCostChart';
import AttentionList from '../components/AttentionList';
import SpotShareList from '../components/SpotShareList';
import type { RowAction } from '../components/plainState';
import { lastDays, monthSoFar } from './dateRange';
interface Props {
  accountId: number | null;
  rows: GroupRow[];
  /** AWS: the cost estimate query. Not given for a cloud without one. */
  cost?: { data?: CostView; isLoading?: boolean; isError?: boolean } | null;
  accruingNotFinal?: number | null;
  partial: boolean;
  onAction: RowAction;
  onOpen: (row: GroupRow) => void;
  /** Today, for the tests. */
  now?: Date;
}
const OverviewView: React.FC<Props> = ({ accountId, rows, cost, accruingNotFinal, partial, onAction, onOpen, now }) => {
  const aws = cost !== null && cost !== undefined;
  const month = monthSoFar(now);
  const week = lastDays(7, now);
  const insights = useAnalyticsInsights(aws ? accountId : null, month.from, month.to);
  const analytics = useAnalytics(aws ? accountId : null, week.from, week.to);
  const missing = analytics.data?.notTracked ?? [];
  const interruptions7d: number | null | undefined = !aws
    ? null
    : analytics.isLoading
      ? undefined
      : analytics.data && !missing.includes('interruptions')
        ? analytics.data.totals.interruptions ?? null
        : null;
  const costData: CostView | null | undefined = !aws ? null : cost.data;
  return (
    <div className="space-y-5" data-testid="overview">
      <KpiRow
        rows={rows}
        cost={costData}
        accruingNotFinal={accruingNotFinal}
        month={month}
        insights={insights.data ?? null}
        interruptions7d={interruptions7d}
        partial={partial}
        costError={aws && !cost.data && !!cost.isError}
      />
      {/* Chart and attention list share a row and stretch to the same height; Spot share runs full width under
          both, in two columns, so neither column leaves an empty block. */}
      <div className="grid gap-5 lg:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
        {aws ? (
          <DailyCostChart title={`Daily cost, ${month.monthName}`} cost={insights.data?.cost} days={insights.data?.days} />
        ) : (
          <section aria-label="Daily cost" className="h-full rounded-lg border border-neutral-200 bg-white p-5 text-[13px] text-neutral-600">
            Daily cost is not available for this cloud yet.
          </section>
        )}
        <AttentionList rows={rows} onAction={onAction} onOpen={onOpen} />
      </div>
      <SpotShareList rows={rows} insights={insights.data} />
    </div>
  );
};
export default OverviewView;
