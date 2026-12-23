/**
 * Groups dashboard graph: running Spot and On-Demand instances over the last 24 hours, 7 days or 30 days, as
 * two lines (time-weighted averages per bucket from the analytics insights). AWS accounts only; the page
 * decides whether to render it.
 */
import React, { useState } from 'react';
import { useAnalyticsInsights } from '../../../hooks/autospotting/useAnalyticsInsights';
import { lastDays } from '../views/dateRange';
import TimeSeriesChart, { type ChartPoint } from './charts/TimeSeriesChart';
import { RUNNING_SERIES } from './charts/series';
import ChartLegend from './charts/ChartLegend';
import { BTN_SECONDARY, CARD, CARD_TITLE, MUTED, rangeButtonClass } from './theme';

const RANGES = [
  { id: '24h', label: '24 hours', days: 2 },
  { id: '7d', label: '7 days', days: 7 },
  { id: '30d', label: '30 days', days: 30 },
] as const;
type RangeId = (typeof RANGES)[number]['id'];

const RunningInstancesCard: React.FC<{ accountId: number | null; now?: Date }> = ({ accountId, now }) => {
  const [range, setRange] = useState<RangeId>('24h');
  const def = RANGES.find(r => r.id === range) ?? RANGES[0];
  const { from, to } = lastDays(def.days, now);
  const q = useAnalyticsInsights(accountId, from, to);
  let points: ChartPoint[] = [];
  if (q.data) {
    const cutoff = (now ?? new Date()).getTime() - 24 * 3_600_000;
    const all = q.data.buckets ?? [];
    const kept = range === '24h' ? all.filter(b => Date.parse(b.at) >= cutoff) : all;
    points = kept.map(b => ({ at: b.at, values: [b.spot, b.onDemand] }));
  }
  return (
    <section aria-label="Running instances" className={`${CARD} mb-5 p-5`}>
      <div className="flex flex-wrap items-center gap-3">
        <p className={CARD_TITLE}>Running instances</p>
        <ChartLegend series={RUNNING_SERIES} />
        <div className="ml-auto flex gap-1.5">
          {RANGES.map(r => (
            <button key={r.id} type="button" aria-pressed={range === r.id} onClick={() => setRange(r.id)} className={rangeButtonClass(range === r.id)}>
              {r.label}
            </button>
          ))}
        </div>
      </div>
      <p className={`mb-3 mt-0.5 text-[11px] ${MUTED}`}>Average running instances per bucket across your managed groups. Times are IST.</p>
      {q.isLoading && <div role="status" aria-label="Loading running instances" className="h-[180px] animate-pulse rounded-lg bg-[rgba(0,0,0,0.06)]" />}
      {q.isError && (
        <div role="alert" className="flex items-center gap-3 text-[12px]">
          <span>Couldn't load the running instances graph.</span>
          <button type="button" onClick={() => void q.refetch()} className={BTN_SECONDARY}>
            Retry graph
          </button>
        </div>
      )}
      {q.data && (
        <TimeSeriesChart
          variant="lines"
          series={RUNNING_SERIES}
          points={points}
          ariaLabel={`Running Spot and On-Demand instances, last ${def.label}`}
          emptyText="No instances recorded in this range yet"
          formatValue={v => String(Math.round(v * 10) / 10)}
        />
      )}
    </section>
  );
};
export default RunningInstancesCard;
