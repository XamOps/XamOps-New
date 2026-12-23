/**
 * The Analytics tab's insight panel (FEAT-002 addendum): KPI cards, running instances (Spot vs On-Demand),
 * interruptions per day, the interruption heatmap by instance type and zone, the instance-hour mix, the
 * per-group summary and the received events. Charts are plain SVG and CSS so they follow the palette rules.
 * Event times are shown in IST. Money is the range's ESTIMATE (never 0 when a price is unknown).
 */
import React from 'react';
import type { AnalyticsInsights, InsightsCost, InsightsDay, InsightsHeatCell } from '../../../api/autospottingApi';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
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
const W = 600;
const H = 140;
/** Stacked area of average running instances per day: Spot on the bottom, On-Demand above it. */
type RunningDay = { day: string; spot: number; onDemand: number };
export const RunningChart: React.FC<{ days: RunningDay[]; label?: string }> = ({ days, label }) => {
  const max = Math.max(1, ...days.map(d => d.spot + d.onDemand));
  const x = (i: number) => (days.length <= 1 ? W / 2 : (i * W) / (days.length - 1));
  const y = (v: number) => H - (v / max) * (H - 8);
  const area = (lower: (d: RunningDay) => number, upper: (d: RunningDay) => number) =>
    [...days.map((d, i) => `${x(i)},${y(upper(d))}`), ...[...days.keys()].reverse().map(i => `${x(i)},${y(lower(days[i]))}`)].join(' ');
  return (
    <svg role="img" aria-label={`Running instances per day, Spot and On-Demand${label ? `, ${label}` : ''}`} viewBox={`0 0 ${W} ${H}`} className="w-full">
      <polygon className="fill-emerald-500" fillOpacity={0.7} points={area(() => 0, d => d.spot)}>
        <title>Spot instances</title>
      </polygon>
      <polygon className="fill-indigo-500" fillOpacity={0.55} points={area(d => d.spot, d => d.spot + d.onDemand)}>
        <title>On-Demand instances</title>
      </polygon>
    </svg>
  );
};
const DayBars: React.FC<{ days: InsightsDay[] }> = ({ days }) => {
  const max = Math.max(1, ...days.map(d => Math.max(d.interruptions, d.rebalance)));
  return (
    <div role="img" aria-label="Interruptions and rebalance recommendations per day" className="flex h-32 items-end gap-0.5">
      {days.map(d => (
        <div key={d.day} className="flex h-full flex-1 items-end gap-px" title={`${d.day}: ${d.interruptions} interruptions, ${d.rebalance} rebalance`}>
          <div className="w-1/2 rounded-t bg-red-500" style={{ height: `${(d.interruptions / max) * 100}%` }} />
          <div className="w-1/2 rounded-t bg-amber-400" style={{ height: `${(d.rebalance / max) * 100}%` }} />
        </div>
      ))}
    </div>
  );
};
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
/** Heatmap: rows are instance types, columns are zones, a cell is interruptions (rebalance in the tooltip). */
export const Heatmap: React.FC<{ cells: InsightsHeatCell[] }> = ({ cells }) => {
  const types = [...new Set(cells.map(c => c.instanceType))].sort();
  const zones = [...new Set(cells.map(c => c.zone))].sort();
  const max = Math.max(1, ...cells.map(c => c.interruptions));
  const at = (t: string, z: string) => cells.find(c => c.instanceType === t && c.zone === z);
  return (
    <table className="text-[12px]" aria-label="Interruptions by instance type and zone">
      <thead>
        <tr>
          <th className="px-2 py-1" />
          {zones.map(z => <th key={z} scope="col" className={`px-2 py-1 font-semibold ${MUTED}`}>{z}</th>)}
        </tr>
      </thead>
      <tbody>
        {types.map(t => (
          <tr key={t}>
            <th scope="row" className="px-2 py-1 text-left font-semibold">{t}</th>
            {zones.map(z => {
              const c = at(t, z);
              const n = c?.interruptions ?? 0;
              return (
                <td key={z} className="p-0.5">
                  <div
                    className={`rounded px-3 py-2 text-center tabular-nums ${level(n, max)}`}
                    title={heatTitle(t, z, n, c)}
                  >
                    {n}
                  </div>
                </td>
              );
            })}
          </tr>
        ))}
      </tbody>
    </table>
  );
};
const money = (m: { amount: string } | null | undefined, currency: string): string =>
  m ? formatMoney(Number(m.amount), currency) : NOT_PRICED;
/** Daily cost: what On-Demand would have cost (grey) against what you paid (indigo); the gap is the saving. */
export const CostChart: React.FC<{ cost: InsightsCost }> = ({ cost }) => {
  const days = cost.days ?? [];
  const max = Math.max(0.0001, ...days.map(d => Number(d.onDemandCost.amount)));
  const cur = cost.onDemandCost?.currency ?? 'USD';
  return (
    <div role="img" aria-label="Daily cost: actual against On-Demand" className="flex h-32 items-end gap-0.5">
      {days.map(d => (
        <div
          key={d.day}
          className="flex h-full flex-1 items-end gap-px"
          title={`${d.day}: On-Demand ${money(d.onDemandCost, cur)}, you paid ${money(d.youPay, cur)}, saved ${money(d.saved, cur)} (estimate)`}
        >
          <div className="w-1/2 rounded-t bg-[rgba(0,0,0,0.25)]" style={{ height: `${(Number(d.onDemandCost.amount) / max) * 100}%` }} />
          <div className="w-1/2 rounded-t bg-indigo-500" style={{ height: `${(Number(d.youPay.amount) / max) * 100}%` }} />
        </div>
      ))}
    </div>
  );
};
const hours = (n: number): string => `${Math.round(n * 10) / 10} h`;
const AnalyticsInsightsPanel: React.FC<{ data: AnalyticsInsights }> = ({ data }) => {
  const days = data.days ?? [];
  const heatmap = data.heatmap ?? [];
  const mix = data.mix ?? [];
  const groups = data.groups ?? [];
  const events = data.events ?? [];
  const fallback = data.fallback ?? { count: 0, hours: 0 };
  const series = data.groupSeries ?? [];
  const cost = data.cost ?? null;
  const costPriced = cost?.status === 'PRICED';
  const cur = cost?.saved?.currency ?? 'USD';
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
          hint="Instance-hours from launches and terminations XamOps recorded." />
        <Card label="Interruptions / rebalance" value={`${interruptionTotal || interruptions} / ${rebalanceTotal || rebalance}`}
          hint="Interruption warnings and rebalance recommendations received." />
        <Card label="Fallback" value={`${fallback.count} times, ${hours(fallback.hours)}`}
          hint="Times a group fell back to On-Demand and how long it stayed there." />
        <Card label="Estimated savings"
          value={costPriced ? `${money(cost?.saved, cur)}${cost?.savedPercent == null ? '' : ` (${cost.savedPercent.toFixed(1)}%)`}` : NOT_PRICED}
          hint={costPriced
            ? `Estimate: what On-Demand would have cost minus what you paid in this range.${cost?.reason ? ` ${cost.reason}.` : ''}`
            : (cost?.reason ?? 'The cost estimate is not available.')} />
        <Card label="Spot launches" value={String(data.spotLaunches ?? 0)}
          hint="Spot instances launched in this range, from the recorded launch events." />
        <Card label="Launch success rate" value={data.successRate == null ? NOT_TRACKED : `${data.successRate}%`}
          hint="Spot launches divided by Spot launches plus failed launches." />
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <ChartCard title="Running instances" note="Average per day. Green is Spot, indigo is On-Demand.">
          {days.length === 0 ? <p className={`text-[12px] ${MUTED}`}>No instance-hours in this range.</p> : <RunningChart days={days} />}
        </ChartCard>
        <ChartCard title="Interruptions and rebalance per day" note="Red is interruptions, amber is rebalance recommendations.">
          <DayBars days={days} />
        </ChartCard>
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <ChartCard title="Daily cost: actual vs On-Demand" note="Grey is what On-Demand would have cost, indigo is what you paid. The gap is your saving (estimate).">
          {costPriced && cost && cost.days.length > 0
            ? <CostChart cost={cost} />
            : <p className={`text-[12px] ${MUTED}`}>{cost?.reason ?? 'No cost estimate in this range.'}</p>}
        </ChartCard>
        <ChartCard title="Running instances per group" note="Average per day for each group. Green is Spot, indigo is On-Demand.">
          {series.length === 0 ? <p className={`text-[12px] ${MUTED}`}>No instance-hours in this range.</p> : (
            <div className="space-y-3">
              {series.map(g => (
                <div key={g.groupId}>
                  <p className="text-[12px] font-semibold">{g.groupKey}</p>
                  <RunningChart days={g.days} label={g.groupKey} />
                </div>
              ))}
            </div>
          )}
        </ChartCard>
      </div>
      <div className="grid gap-4 lg:grid-cols-2">
        <ChartCard title="Interruption heatmap" note="Instance type by zone. Darker means more interruptions; hover for rebalance counts.">
          {heatmap.length === 0
            ? <p className={`text-[12px] ${MUTED}`}>No interruptions or rebalance recommendations in this range.</p>
            : <Heatmap cells={heatmap} />}
        </ChartCard>
        <ChartCard title="Instance type mix" note="Instance-hours by type and lifecycle.">
          {mix.length === 0 ? <p className={`text-[12px] ${MUTED}`}>No instance-hours in this range.</p> : (
            <ul className="space-y-1 text-[12px]">
              {mix.slice(0, 10).map(m => (
                <li key={`${m.instanceType}-${m.lifecycle}`} className="flex justify-between">
                  <span>{m.instanceType} <span className={MUTED}>{m.lifecycle}</span></span>
                  <span className="tabular-nums">{hours(m.instanceHours)}</span>
                </li>
              ))}
            </ul>
          )}
        </ChartCard>
      </div>
      {groups.length > 0 && (
        <div className={`${CARD} overflow-x-auto`}>
          <table className={TABLE} aria-label="Groups">
            <thead>
              <tr className={THEAD_ROW}>
                <th scope="col" className={TH}>Group</th>
                <th scope="col" className={TH}>Instance types</th>
                <th scope="col" className={TH}>Spot now</th>
                <th scope="col" className={TH}>On-Demand now</th>
                <th scope="col" className={TH}>Last interruption</th>
                <th scope="col" className={TH}>Fallback</th>
              </tr>
            </thead>
            <tbody>
              {groups.map(g => (
                <tr key={g.groupId} className={TR}>
                  <td className={`${TD} font-semibold`}>{g.groupKey}</td>
                  <td className={TD}>{(g.instanceTypes ?? []).length ? (g.instanceTypes ?? []).join(', ') : NOT_TRACKED}</td>
                  <td className={`${TD} tabular-nums`}>{g.spotNow ?? NOT_TRACKED}</td>
                  <td className={`${TD} tabular-nums`}>{g.onDemandNow ?? NOT_TRACKED}</td>
                  <td className={TD}>{istText(g.lastInterruptionAt)}</td>
                  <td className={TD}>{g.inFallback ? 'In fallback' : 'No'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <div className={`${CARD} overflow-x-auto`}>
        <p className={`px-5 pt-4 ${CARD_TITLE}`}>Received events</p>
        {events.length === 0 ? (
          <p className={`px-5 py-4 text-[12px] ${MUTED}`}>No events in this range.</p>
        ) : (
          <table className={TABLE} aria-label="Received events">
            <thead>
              <tr className={THEAD_ROW}>
                <th scope="col" className={TH}>Time</th>
                <th scope="col" className={TH}>Group</th>
                <th scope="col" className={TH}>Event</th>
                <th scope="col" className={TH}>Instance</th>
                <th scope="col" className={TH}>Type</th>
                <th scope="col" className={TH}>Zone</th>
              </tr>
            </thead>
            <tbody>
              {events.map(e => (
                <tr key={e.id} className={TR}>
                  <td className={TD}>{istText(e.occurredAt)}</td>
                  <td className={TD}>{e.groupKey}</td>
                  <td className={TD}>{e.outcome}</td>
                  <td className={TD}>{e.instanceId ?? ''}</td>
                  <td className={TD}>{e.instanceType ?? ''}</td>
                  <td className={TD}>{e.zone ?? ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </div>
  );
};
export default AnalyticsInsightsPanel;
