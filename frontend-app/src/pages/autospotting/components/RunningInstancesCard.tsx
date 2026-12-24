/**
 * Groups dashboard capacity panel: how much of what runs is on Spot, over the last 24 hours, 7, 30 or 92 days.
 * A stacked area (Spot under On-Demand, so the green share is the Spot share) with the share as a headline
 * figure. Time-weighted averages per bucket from the analytics insights. AWS accounts only; the page decides
 * whether to render it. It has no card of its own: GroupsOverview frames it.
 */
import React, { useState } from 'react';
import { useAnalyticsInsights } from '../../../hooks/autospotting/useAnalyticsInsights';
import { lastDays } from '../views/dateRange';
import CapacityAreaChart, { type CapacityPoint } from './charts/CapacityAreaChart';
import { BTN_SECONDARY, CARD_TITLE, MUTED, rangeButtonClass } from './theme';

const RANGES = [
  { id: '24h', label: '24 hours', days: 2 },
  { id: '7d', label: '7 days', days: 7 },
  { id: '30d', label: '30 days', days: 30 },
  { id: '92d', label: '92 days', days: 92 },
] as const;
type RangeId = (typeof RANGES)[number]['id'];

const RunningInstancesCard: React.FC<{ accountId: number | null; now?: Date }> = ({ accountId, now }) => {
  const [range, setRange] = useState<RangeId>('24h');
  const def = RANGES.find(r => r.id === range) ?? RANGES[0];
  const { from, to } = lastDays(def.days, now);
  const q = useAnalyticsInsights(accountId, from, to);
  let points: CapacityPoint[] = [];
  if (q.data) {
    const cutoff = (now ?? new Date()).getTime() - 24 * 3_600_000;
    const all = q.data.buckets ?? [];
    const kept = range === '24h' ? all.filter(b => Date.parse(b.at) >= cutoff) : all;
    points = kept.map(b => ({ at: b.at, spot: b.spot, onDemand: b.onDemand }));
  }
  const spotSum = points.reduce((s, p) => s + p.spot, 0);
  const total = spotSum + points.reduce((s, p) => s + p.onDemand, 0);
  const share = total > 0 ? Math.round((spotSum / total) * 100) : null;
  return (
    <section aria-label="Running instances" className="min-w-0">
      <div className="flex flex-wrap items-center gap-3">
        <p className={CARD_TITLE}>Running instances</p>
        <ul className={`flex items-center gap-3 text-[11px] ${MUTED}`} aria-label="Legend">
          <li className="inline-flex items-center gap-1"><span aria-hidden="true" className="inline-block h-2 w-2 rounded-sm bg-emerald-600" />Spot</li>
          <li className="inline-flex items-center gap-1"><span aria-hidden="true" className="inline-block h-2 w-2 rounded-sm bg-indigo-600" />On-Demand (stacked on top)</li>
        </ul>
        <div role="group" aria-label="Range" className="ml-auto flex gap-1.5">
          {RANGES.map(r => (
            <button key={r.id} type="button" aria-pressed={range === r.id} onClick={() => setRange(r.id)} className={rangeButtonClass(range === r.id)}>
              {r.label}
            </button>
          ))}
        </div>
      </div>
      <p className="mt-2 flex items-baseline gap-2" data-testid="spot-share">
        <span className="text-[26px] font-semibold leading-none tabular-nums text-emerald-800">{share === null ? '--' : `${share}%`}</span>
        <span className={`text-[12px] ${MUTED}`}>{share === null ? 'No instances in this range' : `of running capacity on Spot, last ${def.label}`}</span>
      </p>
      <p className={`mb-2 mt-0.5 text-[11px] ${MUTED}`}>Average running instances per bucket across your managed groups. Times are IST.</p>
      {q.isLoading && <div role="status" aria-label="Loading running instances" className="h-[210px] animate-pulse rounded-lg bg-[rgba(0,0,0,0.06)]" />}
      {q.isError && (
        <div role="alert" className="flex items-center gap-3 text-[12px]">
          <span>Couldn't load the running instances graph.</span>
          <button type="button" onClick={() => void q.refetch()} className={BTN_SECONDARY}>
            Retry graph
          </button>
        </div>
      )}
      {q.data && (
        <CapacityAreaChart
          points={points}
          ariaLabel={`Running Spot and On-Demand instances, last ${def.label}`}
          emptyText="No instances recorded in this range yet"
        />
      )}
    </section>
  );
};
export default RunningInstancesCard;
