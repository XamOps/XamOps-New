/**
 * The Insights tab's panel (FEAT-002 addendum, redesign): four headline KPIs (launch success, interruptions, time on
 * fallback, hours tracked), more figures, one chart with a switcher (running instances, daily cost, interruptions),
 * Spot share per group, the interruption heatmap by instance type and zone (in greys) beside the instance types. The
 * group status table is on the Groups tab. The received
 * events list is on the Events sub-tab. Charts are plain SVG and CSS. Times and days are IST. Money is the range's
 * ESTIMATE (never 0 when a price is unknown).
 */
import React from 'react';
import type { AnalyticsInsights, InsightsBucket, InsightsCost, InsightsDay, InsightsHeatCell } from '../../../api/autospottingApi';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
import TimeSeriesChart, { type ChartPoint, type ChartSeries } from './charts/TimeSeriesChart';
import ChartLegend from './charts/ChartLegend';
import { RUNNING_SERIES } from './charts/series';
import { savingsPauseLabel } from './savingsPause';
import { coverageText, hasNoHours, NO_HOURS_TEXT } from './CoverageNote';
import { CARD, CARD_TITLE, EmptyState, MUTED, Notice } from './theme';
const NOT_TRACKED = 'Not tracked';
const IST = new Intl.DateTimeFormat('en-IN', {
  timeZone: 'Asia/Kolkata', day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', hour12: false,
});
/** A UTC instant as IST text; kept local to this panel. */
export const istText = (iso: string | null): string => (iso ? `${IST.format(new Date(iso))} IST` : 'None');
const Card: React.FC<{ label: string; value: string; hint: string }> = ({ label, value, hint }) => (
  <div className={`${CARD} p-4`} title={hint}>
    <p className={`text-[11px] font-semibold uppercase tracking-wide ${MUTED}`}>{label}</p>
    <p className="mt-1 text-[20px] font-semibold tabular-nums text-neutral-900">{value}</p>
    <p className={`mt-1 text-[11px] ${MUTED}`}>{hint}</p>
  </div>
);
const Kpi: React.FC<{ label: string; value: string; sub: string }> = ({ label, value, sub }) => (
  <div className="min-w-0 px-5 py-4">
    <p className="text-[12px] font-medium text-neutral-600">{label}</p>
    <p className="mt-2 font-['Barlow_Condensed',sans-serif] text-[30px] font-semibold leading-none tabular-nums text-neutral-900">{value}</p>
    <p className={`mt-1.5 text-[12px] ${MUTED}`}>{sub}</p>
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
  { label: 'Interruptions', line: 'stroke-neutral-900', fill: 'fill-neutral-900' },
  { label: 'Rebalance', line: 'stroke-neutral-400', fill: 'fill-neutral-400' },
];
const COST_SERIES: ChartSeries[] = [
  { label: 'On-Demand', line: 'stroke-neutral-400', fill: 'fill-neutral-300' },
  { label: 'You paid', line: 'stroke-neutral-900', fill: 'fill-neutral-900' },
];
const INTERRUPTION_DOTS: Record<string, string> = { Interruptions: 'bg-neutral-900', Rebalance: 'bg-neutral-400' };
const COST_DOTS: Record<string, string> = { 'On-Demand': 'bg-neutral-300', 'You paid': 'bg-neutral-900' };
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
  if (n === 0) return 'bg-neutral-50 text-neutral-500';
  const r = n / max;
  if (r > 0.66) return 'bg-neutral-900 text-white';
  if (r > 0.33) return 'bg-neutral-600 text-white';
  return 'bg-neutral-200 text-neutral-900';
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
    {[['0', 'bg-neutral-50'], ['low', 'bg-neutral-200'], ['medium', 'bg-neutral-600'], ['high', 'bg-neutral-900']].map(([t, c]) => (
      <span key={t} className="inline-flex items-center gap-1">
        <span aria-hidden="true" className={`inline-block h-3 w-3 rounded border border-neutral-200 ${c}`} />
        {t}
      </span>
    ))}
    <span>. +n is rebalance recommendations. Click a cell to list its events.</span>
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
              {zones.map(z => <th key={z} scope="col" className={`whitespace-nowrap px-2 py-1 font-semibold ${MUTED} ${labelClass(z)}`}>{z}</th>)}
            </tr>
          </thead>
          <tbody>
            {types.map(t => (
              <tr key={t}>
                <th scope="row" className={`whitespace-nowrap px-2 py-1 text-left font-semibold ${labelClass(t)}`}>{t}</th>
                {zones.map(z => {
                  const c = at(t, z);
                  const n = c?.interruptions ?? 0;
                  const rb = c?.rebalance ?? 0;
                  const body = (
                    <>
                      {n}
                      {rb > 0 && <span className="ml-1 text-[10px] font-normal opacity-80" aria-label={`${rb} rebalance`}>{`+${rb}`}</span>}
                    </>
                  );
                  const cls = `block w-full rounded px-2 py-1 text-center tabular-nums ${level(n, max)}`;
                  return (
                    <td key={z} className="p-0.5">
                      {n + rb > 0 ? (
                        <button
                          type="button"
                          aria-pressed={picked?.t === t && picked?.z === z}
                          onClick={() => setPicked(picked?.t === t && picked?.z === z ? null : { t, z })}
                          className={`${cls} focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900`}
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
        <div role="region" aria-label="Cell events" className="mt-3 rounded-lg border border-neutral-200 p-3 text-[12px]">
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
/** Daily cost: what On-Demand would have cost (grey) against what you paid (black); the gap is the saving. */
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
type ChartId = 'running' | 'cost' | 'interruptions';
const CHARTS: [ChartId, string][] = [['running', 'Running instances'], ['cost', 'Daily cost'], ['interruptions', 'Interruptions and rebalance']];
const TYPE_ROWS = 8;
type GroupSeries = NonNullable<AnalyticsInsights['groupSeries']>[number];
/** Spot share per group over the range: Spot divided by Spot plus On-Demand of the average running instances. No instances reads Not tracked. */
export const SpotShareBars: React.FC<{ series: GroupSeries[] }> = ({ series }) =>
  series.length === 0 ? (
    <p className={`text-[12px] ${MUTED}`}>{NO_RUNNING}</p>
  ) : (
    <ul className="space-y-2.5" aria-label="Spot share by group">
      {series.map(g => {
        const pts = runningPoints(g.buckets, g.days);
        const spot = pts.reduce((a, p) => a + (p.values[0] ?? 0), 0);
        const all = pts.reduce((a, p) => a + (p.values[0] ?? 0) + (p.values[1] ?? 0), 0);
        const pct = all > 0 ? Math.round((spot / all) * 100) : null;
        return (
          <li key={g.groupId} data-testid="insights-spot-share">
            <div className="flex items-center justify-between gap-3 text-[12px]">
              <span className="min-w-0 truncate font-mono font-semibold" title={g.groupKey}>{g.groupKey}</span>
              <span className="shrink-0 font-semibold tabular-nums">{pct === null ? <span className={MUTED}>{NOT_TRACKED}</span> : `${pct}%`}</span>
            </div>
            <div className="mt-1 h-1 w-full rounded-sm bg-neutral-200" role="img" aria-label={pct === null ? `${g.groupKey}: not tracked` : `${g.groupKey}: ${pct} percent on Spot`}>
              <div className="h-1 rounded-sm bg-neutral-900" style={{ width: `${pct ?? 0}%` }} />
            </div>
          </li>
        );
      })}
    </ul>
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
  const [chart, setChart] = React.useState<ChartId>('running');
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
  const typeRows = (() => {
    const m = new Map<string, { type: string; spot: number; onDemand: number; interruptions: number }>();
    const row = (type: string) => {
      if (!m.has(type)) m.set(type, { type, spot: 0, onDemand: 0, interruptions: 0 });
      return m.get(type) as { type: string; spot: number; onDemand: number; interruptions: number };
    };
    for (const x of mix) {
      const r = row(x.instanceType);
      if (/spot/i.test(x.lifecycle)) r.spot += x.instanceHours;
      else if (/demand/i.test(x.lifecycle)) r.onDemand += x.instanceHours;
    }
    for (const c of heatmap) row(c.instanceType).interruptions += c.interruptions;
    return [...m.values()].sort((a, b) => b.spot + b.onDemand - (a.spot + a.onDemand));
  })();
  const launches = (data.spotLaunches ?? 0) + (data.launchFailures ?? 0);
  const capacity = data.launchFailuresCapacity ?? 0;
  const other = (data.launchFailuresSetup ?? 0) + (data.launchFailuresUnknown ?? 0);
  const launchSub =
    launches === 0
      ? 'No Spot launches in this range.'
      : data.launchFailures === 0
        ? `${data.spotLaunches} of ${launches} launches. No failures.`
        : data.launchFailuresCapacity === undefined
          ? `${data.spotLaunches} of ${launches} launches. ${data.launchFailures} failed.`
          : other === 0
            ? `${data.spotLaunches} of ${launches} launches. All ${data.launchFailures} failures: AWS had no capacity.`
            : `${data.spotLaunches} of ${launches} launches. ${capacity} had no AWS capacity, ${other} were setup errors.`;
  const trackedTotal = data.spotHours + data.onDemandHours + unclassified;
  const trackedSub =
    unclassified > 0 && trackedTotal > 0
      ? `${Math.round((unclassified / trackedTotal) * 100)}% had no launch record, left out of savings.`
      : 'Every recorded hour has a launch record.';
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
      <section aria-label="Headline figures" className={`${CARD} grid divide-neutral-100 overflow-hidden sm:grid-cols-2 sm:divide-x lg:grid-cols-4`} data-testid="insights-kpis">
        <Kpi label="Spot launch success" value={data.successRate == null ? NOT_TRACKED : `${data.successRate}%`} sub={launchSub} />
        <Kpi label="Interruptions" value={String(interruptionTotal || interruptions)} sub="AWS took back a Spot instance." />
        <Kpi label="Time on fallback" value={hours(fallback.hours)} sub={`${fallback.count} ${fallback.count === 1 ? 'time' : 'times'} in this range`} />
        <Kpi label="Hours tracked" value={hours(data.spotHours + data.onDemandHours)} sub={trackedSub} />
      </section>
      <details className="group">
        <summary className="cursor-pointer text-[13px] font-semibold text-neutral-900 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900">More figures</summary>
      <div className="mt-3 grid grid-cols-2 gap-3 lg:grid-cols-4">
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
      </details>
      <div className="grid gap-4 lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
        <div className={`${CARD} p-4`} data-testid="insights-chart">
          <div role="tablist" aria-label="Chart" className="mb-2 flex flex-wrap gap-1">
            {CHARTS.map(([id, label]) => (
              <button
                key={id}
                type="button"
                role="tab"
                aria-selected={chart === id}
                onClick={() => setChart(id)}
                className={`rounded-md px-3 py-1.5 text-[12px] font-semibold focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900 ${
                  chart === id ? 'bg-neutral-900 text-white' : 'text-neutral-600 hover:bg-neutral-100 hover:text-neutral-900'
                }`}
              >
                {label}
              </button>
            ))}
          </div>
          <div role="tabpanel" aria-label={CHARTS.find(c => c[0] === chart)?.[1]}>
            {chart === 'running' && (
              <>
                <p className={`mb-2 text-[11px] ${MUTED}`}>Average running instances over time (IST).</p>
                <ChartLegend series={RUNNING_SERIES} />
                <RunningChart buckets={data.buckets} days={days} />
              </>
            )}
            {chart === 'cost' && (
              <>
                <p className={`mb-2 text-[11px] ${MUTED}`}>Grey is what On-Demand would have cost, black is what you paid. The gap is your saving (estimate).</p>
                <ChartLegend series={COST_SERIES} dots={COST_DOTS} />
                {costPriced && cost && cost.days.length > 0
                  ? <CostChart cost={cost} />
                  : <p className={`text-[12px] ${MUTED}`}>{cost?.reason ?? 'No cost estimate in this range.'}</p>}
              </>
            )}
            {chart === 'interruptions' && (
              <>
                <p className={`mb-2 text-[11px] ${MUTED}`}>Counts per IST day.</p>
                <ChartLegend series={INTERRUPTION_SERIES} dots={INTERRUPTION_DOTS} />
                <DayBars days={days} />
              </>
            )}
          </div>
        </div>
        <ChartCard title="Spot share by group" note="Spot share of the average running instances in this range.">
          <SpotShareBars series={series} />
        </ChartCard>
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <ChartCard title="Interruption heatmap" note="Instance type by zone. Darker means more interruptions; click a cell to list its events.">
          <Heatmap cells={heatmap} />
        </ChartCard>
        <ChartCard title="Instance types" note="Hours by type and what AWS took back, in this range.">
          {mix.length === 0 ? <p className={`text-[12px] ${MUTED}`}>No instance-hours in this range.</p> : (
            <>
              <table className="w-full text-left text-[12px]" aria-label="Instance types">
                <thead>
                  <tr className="border-b border-neutral-100">
                    <th scope="col" className={`py-1 ${MUTED}`}>Type</th>
                    <th scope="col" className={`py-1 text-right ${MUTED}`}>Spot hours</th>
                    <th scope="col" className={`py-1 text-right ${MUTED}`}>On-Demand hours</th>
                    <th scope="col" className={`py-1 text-right ${MUTED}`}>Interruptions</th>
                  </tr>
                </thead>
                <tbody>
                  {typeRows.slice(0, TYPE_ROWS).map(t => (
                    <tr key={t.type} className="border-b border-neutral-100 last:border-0">
                      <td className={`py-1 font-mono ${labelClass(t.type)}`}>{t.type}</td>
                      <td className="py-1 text-right tabular-nums">{hours(t.spot)}</td>
                      <td className="py-1 text-right tabular-nums">{hours(t.onDemand)}</td>
                      <td className="py-1 text-right tabular-nums">{t.interruptions}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {typeRows.length > TYPE_ROWS && (
                <p className={`mt-2 text-[11px] ${MUTED}`}>{`Top ${TYPE_ROWS} of ${typeRows.length} types by hours.`}</p>
              )}
            </>
          )}
        </ChartCard>
      </div>
    </div>
  );
};
export default AnalyticsInsightsPanel;
