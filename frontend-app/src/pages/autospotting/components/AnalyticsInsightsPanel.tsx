/**
 * The Analytics tab's insight panel (FEAT-002 addendum): KPI cards, running instances (Spot vs On-Demand),
 * interruptions per day, the interruption heatmap by instance type and zone, the instance-hour mix, the
 * per-group summary. The received events list is on the Analytics Events sub-tab. Charts are plain SVG and CSS so they follow the palette rules.
 * Event times are shown in IST. Money is the range's ESTIMATE (never 0 when a price is unknown).
 */
import React from 'react';
import type { AnalyticsInsights, InsightsBucket, InsightsCost, InsightsDay, InsightsGroupRow, InsightsHeatCell } from '../../../api/autospottingApi';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
import TimeSeriesChart, { type ChartPoint, type ChartSeries } from './charts/TimeSeriesChart';
import ChartLegend from './charts/ChartLegend';
import { RUNNING_SERIES } from './charts/series';
import { savingsPauseLabel } from './savingsPause';
import { describeState } from './groupState';
import { coverageText, hasNoHours, NO_HOURS_TEXT } from './CoverageNote';
import { CARD, CARD_TITLE, EmptyState, MUTED, Notice, TABLE, TD, TH, THEAD_ROW, TR } from './theme';
const NOT_TRACKED = 'Not tracked';
const IST = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata', day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', hour12: false,
});
/** A UTC instant as IST text; kept local to this panel. */
export const istText = (iso: string | null): string => (iso ? `${IST.format(new Date(iso))} IST` : 'None');
const Card: React.FC<{ label: string; value: string; hint: string }> = ({ label, value, hint }) => (
  <div className={`${CARD} p-4`} title={hint}>
    <p className={`text-[11px] font-semibold uppercase tracking-wide ${MUTED}`}>{label}</p>
    <p className="mt-1 text-[20px] font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">{value}</p>
    <p className={`mt-1 text-[11px] ${MUTED}`}>{hint}</p>
  </div>
);
const ChartCard: React.FC<{ title: string; note: string; children: React.ReactNode }> = ({ title, note, children }) => (
  <div className={`${CARD} p-4`}>
    <p className={CARD_TITLE}>{title}</p>
    <p className={`mb-3 text-[11px] ${MUTED}`}>{note}</p>
    {children}
  </div>
);
const INTERRUPTION_SERIES: ChartSeries[] = [
  { label: 'Interruptions', line: 'stroke-red-600', fill: 'fill-red-500' },
  { label: 'Rebalance', line: 'stroke-amber-500', fill: 'fill-amber-400' },
];
const COST_SERIES: ChartSeries[] = [
  { label: 'On-Demand', line: 'stroke-[rgba(0,0,0,0.4)]', fill: 'fill-[rgba(0,0,0,0.3)]' },
  { label: 'You paid', line: 'stroke-indigo-600', fill: 'fill-indigo-500' },
];
const INTERRUPTION_DOTS: Record<string, string> = { Interruptions: 'bg-red-500', Rebalance: 'bg-amber-400' };
const COST_DOTS: Record<string, string> = { 'On-Demand': 'bg-[rgba(0,0,0,0.3)]', 'You paid': 'bg-indigo-500' };
const NO_RUNNING = 'No instances recorded in this range yet';
type RunningDay = { day: string; spot: number; onDemand: number };
/** Running-instance points: the time buckets when the server sent them, else one point per day. */
const runningPoints = (buckets: InsightsBucket[] | undefined, days: RunningDay[]): ChartPoint[] =>
  buckets && buckets.length > 0
    ? buckets.map(b => ({ at: b.at, values: [b.spot, b.onDemand] }))
    : days.map(d => ({ at: d.day, values: [d.spot, d.onDemand] }));
const oneDecimal = (v: number): string => String(Math.round(v * 10) / 10);
/** Two step lines (Spot, On-Demand) of average running instances. */
export const RunningChart: React.FC<{ buckets?: InsightsBucket[]; days: RunningDay[]; label?: string; yMax?: number; height?: number }> = ({
  buckets, days, label, yMax, height,
}) => (
  <TimeSeriesChart
    variant="lines"
    series={RUNNING_SERIES}
    points={runningPoints(buckets, days)}
    ariaLabel={`Running instances, Spot and On-Demand${label ? `, ${label}` : ''}`}
    emptyText={NO_RUNNING}
    formatValue={oneDecimal}
    yMax={yMax}
    height={height}
  />
);
const DayBars: React.FC<{ days: InsightsDay[] }> = ({ days }) => (
  <TimeSeriesChart
    variant="bars"
    series={INTERRUPTION_SERIES}
    points={days.map(d => ({ at: d.day, values: [d.interruptions, d.rebalance] }))}
    ariaLabel="Interruptions and rebalance recommendations per day"
    emptyText="No interruptions or rebalance recommendations in this range"
  />
);
const level = (n: number, max: number): string => {
  if (n === 0) return 'bg-[rgba(0,0,0,0.03)] text-[rgba(0,0,0,0.45)]';
  const r = n / max;
  if (r > 0.66) return 'bg-red-600 text-white';
  if (r > 0.33) return 'bg-red-400 text-white';
  return 'bg-red-200 text-red-900';
};
const heatTitle = (t: string, z: string, n: number, c: InsightsHeatCell | undefined): string => {
  const head = `${t} in ${z}: ${n} interruptions, ${c?.rebalance ?? 0} rebalance recommendations`;
  const lines = (c?.events ?? []).map(e => `${istText(e.occurredAt)} ${e.outcome}${e.instanceId ? ` (${e.instanceId})` : ''}`);
  return lines.length === 0 ? head : `${head}\n${lines.join('\n')}`;
};
/** Labels the server uses when no value was recorded; shown muted and italic so they read as "unknown", not as a type. */
const NOT_RECORDED = new Set(['Type not recorded', 'Zone not recorded', 'No instance (launch failed)']);
const labelClass = (v: string): string => (NOT_RECORDED.has(v) ? `italic font-normal ${MUTED}` : '');
const HeatLegend: React.FC = () => (
  <div className={`mt-3 flex flex-wrap items-center gap-2 text-[11px] ${MUTED}`} aria-label="Heatmap legend">
    <span>Interruptions:</span>
    {[['0', 'bg-[rgba(0,0,0,0.03)]'], ['low', 'bg-red-200'], ['medium', 'bg-red-400'], ['high', 'bg-red-600']].map(([t, c]) => (
      <span key={t} className="inline-flex items-center gap-1">
        <span aria-hidden="true" className={`inline-block h-3 w-3 rounded border border-[rgba(0,0,0,0.12)] ${c}`} />
        {t}
      </span>
    ))}
    <span>. Click a cell to list its events.</span>
  </div>
);
/** Heatmap: rows are instance types, columns are zones, a cell is interruptions (rebalance in the tooltip); a cell with events opens them. */
export const Heatmap: React.FC<{ cells: InsightsHeatCell[] }> = ({ cells }) => {
  const [picked, setPicked] = React.useState<{ t: string; z: string } | null>(null);
  const types = [...new Set(cells.map(c => c.instanceType))].sort();
  const zones = [...new Set(cells.map(c => c.zone))].sort();
  const max = Math.max(1, ...cells.map(c => c.interruptions));
  const at = (t: string, z: string) => cells.find(c => c.instanceType === t && c.zone === z);
  if (cells.length === 0) {
    return <p className={`text-[12px] ${MUTED}`}>No interruptions or rebalance recommendations in this range.</p>;
  }
  const open = picked ? at(picked.t, picked.z) : undefined;
  return (
    <div>
      <div className="overflow-x-auto">
        <table className="text-[12px]" aria-label="Interruptions by instance type and zone">
          <thead>
            <tr>
              <th className="px-2 py-1" />
              {zones.map(z => <th key={z} scope="col" className={`px-2 py-1 font-semibold ${MUTED} ${labelClass(z)}`}>{z}</th>)}
            </tr>
          </thead>
          <tbody>
            {types.map(t => (
              <tr key={t}>
                <th scope="row" className={`px-2 py-1 text-left font-semibold ${labelClass(t)}`}>{t}</th>
                {zones.map(z => {
                  const c = at(t, z);
                  const n = c?.interruptions ?? 0;
                  const rb = c?.rebalance ?? 0;
                  const body = (
                    <>
                      {n}
                      {rb > 0 && <span className="ml-1 text-[10px] font-normal opacity-80">{`+${rb} rebalance`}</span>}
                    </>
                  );
                  const cls = `block w-full rounded px-3 py-2 text-center tabular-nums ${level(n, max)}`;
                  return (
                    <td key={z} className="p-0.5">
                      {n + rb > 0 ? (
                        <button
                          type="button"
                          aria-pressed={picked?.t === t && picked?.z === z}
                          onClick={() => setPicked(picked?.t === t && picked?.z === z ? null : { t, z })}
                          className={`${cls} focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300`}
                          title={heatTitle(t, z, n, c)}
                        >
                          {body}
                        </button>
                      ) : (
                        <div className={cls} title={heatTitle(t, z, n, c)}>{body}</div>
                      )}
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <HeatLegend />
      {picked && (
        <div role="region" aria-label="Cell events" className="mt-3 rounded-lg border border-[rgba(0,0,0,0.12)] p-3 text-[12px]">
          <p className="font-semibold">{`${picked.t} in ${picked.z}`}</p>
          {(open?.events ?? []).length === 0 ? (
            <p className={MUTED}>{`${open?.interruptions ?? 0} interruptions and ${open?.rebalance ?? 0} rebalance recommendations. The event details are in the Events tab.`}</p>
          ) : (
            <ul className="mt-1 space-y-0.5">
              {(open?.events ?? []).map((e, i) => (
                <li key={`${e.occurredAt}-${e.instanceId ?? i}`}>
                  {istText(e.occurredAt)} {e.outcome}
                  {e.instanceId && <span className={MUTED}>{` (${e.instanceId})`}</span>}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </div>
  );
};
const money = (m: { amount: string } | null | undefined, currency: string): string =>
  m ? formatMoney(Number(m.amount), currency) : NOT_PRICED;
/** Daily cost: what On-Demand would have cost (grey) against what you paid (indigo); the gap is the saving. */
export const CostChart: React.FC<{ cost: InsightsCost }> = ({ cost }) => {
  const days = cost.days ?? [];
  const cur = cost.onDemandCost?.currency ?? 'USD';
  return (
    <TimeSeriesChart
      variant="bars"
      series={COST_SERIES}
      points={days.map(d => ({ at: d.day, values: [Number(d.onDemandCost.amount), Number(d.youPay.amount)] }))}
      ariaLabel="Daily cost: actual against On-Demand"
      emptyText={cost.reason ?? 'No cost in this range'}
      formatValue={v => formatMoney(v, cur)}
      integerTicks={false}
    />
  );
};
const hours = (n: number): string => `${Math.round(n * 10) / 10} h`;
const stateReason = (state: string | null): string =>
  state === 'GONE' ? 'Group deleted, no live count' : state === 'REVERTED' ? 'Reverted, no longer managed' : 'No recent reading';
/** A live count, or "Not tracked" with the reason by state; never 0 for an unknown. */
const LiveCount: React.FC<{ g: InsightsGroupRow; value: number | null }> = ({ g, value }) =>
  value === null || value === undefined ? (
    <span className={MUTED} title={stateReason(g.state)}>{NOT_TRACKED}</span>
  ) : (
    <>
      {value}
      {g.capacityAsOf && <span className={`ml-1 text-[11px] ${MUTED}`}>{`as of ${istText(g.capacityAsOf)}`}</span>}
    </>
  );
const AnalyticsInsightsPanel: React.FC<{ data: AnalyticsInsights }> = ({ data }) => {
  const days = data.days ?? [];
  const heatmap = data.heatmap ?? [];
  const mix = data.mix ?? [];
  const groups = data.groups ?? [];
  const fallback = data.fallback ?? { count: 0, hours: 0 };
  const series = data.groupSeries ?? [];
  const cost = data.cost ?? null;
  const costPriced = cost?.status === 'PRICED';
  const cur = cost?.saved?.currency ?? 'USD';
  const unclassified = data.unclassifiedHours ?? 0;
  const pausedGroups = (data.groups ?? []).filter(g => g.inFallback || savingsPauseLabel(g.state)).map(g => g.groupKey);
  if (groups.length === 0 && !data.hasEvents) {
    return (
      <EmptyState icon="mdi:chart-areaspline" title="No managed groups yet.">
        Charts appear here once a group is managed: running Spot and On-Demand instances, interruptions and a risk heatmap.
      </EmptyState>
    );
  }
  const interruptions = days.reduce((a, d) => a + d.interruptions, 0);
  const rebalance = days.reduce((a, d) => a + d.rebalance, 0);
  const interruptionTotal = heatmap.reduce((a, c) => a + c.interruptions, 0);
  const rebalanceTotal = heatmap.reduce((a, c) => a + c.rebalance, 0);
  const groupPoints = (g: (typeof series)[number]) => runningPoints(g.buckets, g.days);
  const sharedMax = Math.max(0, ...series.flatMap(g => groupPoints(g).flatMap(p => p.values)));
  return (
    <div className="space-y-4">
      {!data.hasEvents && (
        <Notice tone="info" role="status">
          No events recorded yet. Launches appear after the next reconciler sweep. Interruption warnings and rebalance
          recommendations arrive from the event pipeline; if none ever arrive, check the <a className="font-semibold underline" href="#coverage">Event coverage</a> list.
        </Notice>
      )}
      {data.hasEvents && !data.eventsDelivered && (
        <Notice tone="warning" role="status">
          No events have been delivered by AWS in this range, so interruptions can be undercounted. Check Event coverage.
        </Notice>
      )}
      {data.truncated && <Notice tone="warning" role="status">Very large range: only the newest records are included.</Notice>}
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <Card label="Spot share" value={data.spotShare === null ? NOT_TRACKED : `${data.spotShare}%`}
          hint="Spot instance-hours divided by all instance-hours recorded in the range." />
        <Card label="Spot / On-Demand hours" value={`${hours(data.spotHours)} / ${hours(data.onDemandHours)}`}
          hint={unclassified > 0
            ? `Instance-hours from launches and terminations XamOps recorded. ${hours(unclassified)} more ran with no recorded lifecycle and are counted in neither.`
            : 'Instance-hours from launches and terminations XamOps recorded.'} />
        <Card label="Interruptions / rebalance" value={`${interruptionTotal || interruptions} / ${rebalanceTotal || rebalance}`}
          hint="Interruption warnings and rebalance recommendations received." />
        <Card label="Fallback" value={`${fallback.count} times, ${hours(fallback.hours)}`}
          hint="Times a group fell back to On-Demand and how long it stayed there. The table lists each group's count." />
        <Card label="Estimated savings"
          value={costPriced ? `${money(cost?.saved, cur)}${cost?.savedPercent == null ? '' : ` (${cost.savedPercent.toFixed(1)}%)`}` : NOT_PRICED}
          hint={`${costPriced
            ? `Estimate: what On-Demand would have cost minus what you paid in this range.${cost?.reason && cost.reason !== NO_HOURS_TEXT ? ` ${cost.reason}.` : ''}${coverageText(cost) ? ` ${coverageText(cost)}.` : ''}${hasNoHours(cost) ? ` ${NO_HOURS_TEXT}.` : ''}`
            : (cost?.reason ?? 'The cost estimate is not available.')}${pausedGroups.length > 0
            ? ` Paused: in fallback or reverted: ${pausedGroups.join(', ')}, saving USD 0 now.` : ''}`} />
        <Card label="Spot launches" value={String(data.spotLaunches ?? 0)}
          hint="Spot instances launched in this range, from the recorded launch events." />
        <Card label="Launch success rate" value={data.successRate == null ? NOT_TRACKED : `${data.successRate}%`}
          hint="Spot launches divided by Spot launches plus every failed launch." />
        {data.launchFailuresCapacity !== undefined && (
          <>
            <Card label="AWS had no capacity" value={String(data.launchFailuresCapacity)}
              hint="Launches that failed because AWS had nothing to give. There is nothing to fix on your side." />
            <Card label="Setup errors" value={String((data.launchFailuresSetup ?? 0) + (data.launchFailuresUnknown ?? 0))}
              hint={`Launches that failed on configuration, permissions or quotas${(data.launchFailuresUnknown ?? 0) > 0 ? `, including ${data.launchFailuresUnknown} with no recorded reason` : ''}.`} />
            <Card label="Success rate without AWS capacity" value={data.setupSuccessRate == null ? 'No outcomes' : `${data.setupSuccessRate}%`}
              hint="Spot launches divided by Spot launches plus failed launches, leaving out the ones where AWS had no capacity." />
          </>
        )}
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <ChartCard title="Running instances" note="Average running instances over time (IST).">
          <ChartLegend series={RUNNING_SERIES} />
          <RunningChart buckets={data.buckets} days={days} />
        </ChartCard>
        <ChartCard title="Interruptions and rebalance per day" note="Counts per UTC day.">
          <ChartLegend series={INTERRUPTION_SERIES} dots={INTERRUPTION_DOTS} />
          <DayBars days={days} />
        </ChartCard>
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <ChartCard title="Daily cost: actual vs On-Demand" note="Grey is what On-Demand would have cost, indigo is what you paid. The gap is your saving (estimate).">
          <ChartLegend series={COST_SERIES} dots={COST_DOTS} />
          {costPriced && cost && cost.days.length > 0
            ? <CostChart cost={cost} />
            : <p className={`text-[12px] ${MUTED}`}>{cost?.reason ?? 'No cost estimate in this range.'}</p>}
        </ChartCard>
        <ChartCard title="Running instances per group" note="Average running instances for each group, on one shared scale.">
          <ChartLegend series={RUNNING_SERIES} />
          {series.length === 0 ? <p className={`text-[12px] ${MUTED}`}>No instances recorded in this range yet</p> : (
            <div className="space-y-3">
              {series.map(g => (
                <div key={g.groupId}>
                  <p className="text-[12px] font-semibold">{g.groupKey}</p>
                  <RunningChart buckets={g.buckets} days={g.days} label={g.groupKey} yMax={sharedMax} height={120} />
                </div>
              ))}
            </div>
          )}
        </ChartCard>
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <ChartCard title="Interruption heatmap" note="Instance type by zone. Darker means more interruptions; click a cell to list its events.">
          <Heatmap cells={heatmap} />
        </ChartCard>
        <ChartCard title="Instance type mix" note="Instance-hours by type and lifecycle.">
          {mix.length === 0 ? <p className={`text-[12px] ${MUTED}`}>No instance-hours in this range.</p> : (
            <ul className="space-y-1 text-[12px]">
              {mix.slice(0, 10).map(m => (
                <li key={`${m.instanceType}-${m.lifecycle}`} className="flex justify-between">
                  <span><span className={labelClass(m.instanceType)}>{m.instanceType}</span> <span className={MUTED}>{m.lifecycle}</span></span>
                  <span className="tabular-nums">{hours(m.instanceHours)}</span>
                </li>
              ))}
            </ul>
          )}
          {unclassified > 0 && (
            <p className={`mt-2 text-[11px] ${MUTED}`}>{`${hours(unclassified)} of instance-time has no recorded lifecycle and is not in this list.`}</p>
          )}
        </ChartCard>
      </div>
      {groups.length > 0 && (
        <div className={`${CARD} overflow-x-auto`}>
          <table className={TABLE} aria-label="Groups">
            <thead>
              <tr className={THEAD_ROW}>
                <th scope="col" className={TH}>Group</th>
                <th scope="col" className={TH}>State</th>
                <th scope="col" className={TH}>Instance types</th>
                <th scope="col" className={TH}>Spot now</th>
                <th scope="col" className={TH}>On-Demand now</th>
                <th scope="col" className={TH}>Last interruption</th>
                <th scope="col" className={TH}>In fallback now</th>
                <th scope="col" className={TH}>Fallbacks in range</th>
              </tr>
            </thead>
            <tbody>
              {groups.map(g => (
                <tr key={g.groupId} className={TR}>
                  <td className={`${TD} font-semibold`}>{g.groupKey}</td>
                  <td className={TD} title={describeState({ state: g.state ?? '', stateView: g.stateView }).sentence}>
                    {describeState({ state: g.state ?? '', stateView: g.stateView }).label}
                  </td>
                  <td className={TD}>{(g.instanceTypes ?? []).length ? (g.instanceTypes ?? []).join(', ') : NOT_TRACKED}</td>
                  <td className={`${TD} tabular-nums`}><LiveCount g={g} value={g.spotNow} /></td>
                  <td className={`${TD} tabular-nums`}><LiveCount g={g} value={g.onDemandNow} /></td>
                  <td className={TD}>{istText(g.lastInterruptionAt)}</td>
                  <td className={TD}>{g.stateView?.inFallback ?? g.inFallback ? 'Yes' : 'No'}</td>
                  <td className={`${TD} tabular-nums`}>{g.fallbacksInRange ?? 0}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  );
};
export default AnalyticsInsightsPanel;
