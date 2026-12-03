import React, { useMemo } from 'react';
import { Bar, BarChart, CartesianGrid, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis, Legend } from 'recharts';
import type { KytteIssue, KytteTrace } from '../../../hooks/useKytte';
import { dailySeries, issueSummary, modelBreakdown, summarizeExecutions, type TimeWindow } from './kytteMetrics';
import { Card, Empty, KpiStrip, Th, fmtCost, fmtDuration, fmtPct, fmtTokens } from './shared';

const AXIS = { fontSize: 10, fill: 'rgba(0,0,0,0.45)' };
/** Points stay visible when a window has only one day with runs, where a line alone draws nothing. */
const DOT = { r: 2.5 };
const dayLabel = (d: string) => new Date(`${d}T00:00:00Z`).toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });

const ChartCard: React.FC<{ title: string; subtitle: string; empty: boolean; children: React.ReactElement }> = ({ title, subtitle, empty, children }) => (
  <Card title={<span>{title}<span className="block text-[11px] font-normal text-[rgba(0,0,0,0.5)]">{subtitle}</span></span>}>
    <div className="p-3 h-[220px]">
      {empty ? <Empty icon="mdi:chart-line-variant" title="No runs yet" body="Runs appear here as your agents execute." />
        : <ResponsiveContainer width="100%" height="100%" initialDimension={{ width: 1, height: 1 }}>{children}</ResponsiveContainer>}
    </div>
  </Card>
);

/** Performance over time. Mirrors Kytte's Analytics page. */
const KytteAnalytics: React.FC<{ traces: KytteTrace[]; issues: KytteIssue[]; window: TimeWindow }> = ({ traces, issues, window }) => {
  const series = useMemo(() => dailySeries(traces, window).map(p => ({ ...p, label: dayLabel(p.day) })), [traces, window]);
  const s = useMemo(() => summarizeExecutions(traces), [traces]);
  const iss = useMemo(() => issueSummary(issues), [issues]);
  const models = useMemo(() => modelBreakdown(traces), [traces]);
  const empty = traces.length === 0;

  return (
    <div className="space-y-4">
      <KpiStrip items={[
        { label: 'Flagged', value: s.flagged, hint: 'runs a judge or rule flagged' },
        { label: 'Success rate', value: fmtPct(s.completionRate), hint: `${s.executions} runs` },
        { label: 'p95 latency', value: fmtDuration(s.p95DurationNs), hint: `avg ${fmtDuration(s.avgDurationNs)}` },
        { label: 'Issues solved', value: `${iss.solved} of ${iss.total}` },
        { label: 'Waiting on you', value: iss.needsYou, hint: 'fixes that need your call', accent: iss.needsYou ? 'text-amber-600' : undefined },
      ]} />
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        <ChartCard title="Success rate" subtitle="Runs per day that finished, and the ones that failed" empty={empty}>
          <BarChart data={series}>
            <CartesianGrid strokeDasharray="3 3" stroke="rgba(0,0,0,0.06)" vertical={false} />
            <XAxis dataKey="label" tick={AXIS} tickLine={false} axisLine={false} minTickGap={16} />
            <YAxis tick={AXIS} tickLine={false} axisLine={false} allowDecimals={false} width={28} />
            <Tooltip />
            <Legend wrapperStyle={{ fontSize: 11 }} />
            <Bar dataKey="succeeded" name="Succeeded" stackId="r" fill="#10B981" isAnimationActive={false} />
            <Bar dataKey="failed" name="Failed" stackId="r" fill="#EF4444" isAnimationActive={false} />
          </BarChart>
        </ChartCard>
        <ChartCard title="Executions" subtitle="Runs per day" empty={empty}>
          <LineChart data={series}>
            <CartesianGrid strokeDasharray="3 3" stroke="rgba(0,0,0,0.06)" vertical={false} />
            <XAxis dataKey="label" tick={AXIS} tickLine={false} axisLine={false} minTickGap={16} />
            <YAxis tick={AXIS} tickLine={false} axisLine={false} allowDecimals={false} width={28} />
            <Tooltip />
            <Line type="monotone" dataKey="executions" name="Executions" stroke="#2563EB" strokeWidth={2} dot={false} isAnimationActive={false} />
          </LineChart>
        </ChartCard>
        <ChartCard title="Latency" subtitle="Run duration percentiles per day, in seconds" empty={empty}>
          <LineChart data={series}>
            <CartesianGrid strokeDasharray="3 3" stroke="rgba(0,0,0,0.06)" vertical={false} />
            <XAxis dataKey="label" tick={AXIS} tickLine={false} axisLine={false} minTickGap={16} />
            <YAxis tick={AXIS} tickLine={false} axisLine={false} width={32} />
            <Tooltip formatter={(v) => (typeof v === 'number' ? `${v.toFixed(1)}s` : v)} />
            <Legend wrapperStyle={{ fontSize: 11 }} />
            <Line type="monotone" dataKey="p50s" name="p50" stroke="#2563EB" strokeWidth={2} dot={DOT} connectNulls isAnimationActive={false} />
            <Line type="monotone" dataKey="p95s" name="p95" stroke="#F59E0B" strokeWidth={2} dot={DOT} connectNulls isAnimationActive={false} />
          </LineChart>
        </ChartCard>
        <ChartCard title="Cost" subtitle="Spend per day across all agents, in USD" empty={empty}>
          <BarChart data={series}>
            <CartesianGrid strokeDasharray="3 3" stroke="rgba(0,0,0,0.06)" vertical={false} />
            <XAxis dataKey="label" tick={AXIS} tickLine={false} axisLine={false} minTickGap={16} />
            <YAxis tick={AXIS} tickLine={false} axisLine={false} width={40} tickFormatter={(v: number) => `$${v.toFixed(2)}`} />
            <Tooltip formatter={(v) => (typeof v === 'number' ? fmtCost(v, 4) : v)} />
            <Bar dataKey="cost" name="Cost" fill="#6366F1" isAnimationActive={false} />
          </BarChart>
        </ChartCard>
        <ChartCard title="Execution steps" subtitle="Average spans per run, per day" empty={empty}>
          <LineChart data={series}>
            <CartesianGrid strokeDasharray="3 3" stroke="rgba(0,0,0,0.06)" vertical={false} />
            <XAxis dataKey="label" tick={AXIS} tickLine={false} axisLine={false} minTickGap={16} />
            <YAxis tick={AXIS} tickLine={false} axisLine={false} width={28} />
            <Tooltip formatter={(v) => (typeof v === 'number' ? v.toFixed(1) : v)} />
            <Line type="monotone" dataKey="avgSteps" name="Avg steps" stroke="#8B5CF6" strokeWidth={2} dot={DOT} connectNulls isAnimationActive={false} />
          </LineChart>
        </ChartCard>
        <ChartCard title="Tokens" subtitle="Tokens per day across all agents" empty={empty}>
          <BarChart data={series}>
            <CartesianGrid strokeDasharray="3 3" stroke="rgba(0,0,0,0.06)" vertical={false} />
            <XAxis dataKey="label" tick={AXIS} tickLine={false} axisLine={false} minTickGap={16} />
            <YAxis tick={AXIS} tickLine={false} axisLine={false} width={36} tickFormatter={(v: number) => fmtTokens(v)} />
            <Tooltip formatter={(v) => (typeof v === 'number' ? v.toLocaleString() : v)} />
            <Bar dataKey="tokens" name="Tokens" fill="#0EA5E9" isAnimationActive={false} />
          </BarChart>
        </ChartCard>
      </div>
      <Card title="Models">
        {models.length === 0 ? <Empty title="No model usage in this window" /> : (
          <table className="w-full text-xs">
            <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Model</Th><Th right>Runs</Th><Th right>Tokens</Th><Th right>Cost</Th><Th right>Share of cost</Th></tr></thead>
            <tbody>
              {models.map(m => (
                <tr key={m.model} className="border-b border-[rgba(0,0,0,0.05)]">
                  <td className="px-4 py-2.5 font-mono">{m.model}</td>
                  <td className="px-4 py-2.5 text-right tabular-nums">{m.executions}</td>
                  <td className="px-4 py-2.5 text-right tabular-nums">{fmtTokens(m.tokens)}</td>
                  <td className="px-4 py-2.5 text-right tabular-nums">{fmtCost(m.cost)}</td>
                  <td className="px-4 py-2.5 text-right tabular-nums">{fmtPct(s.totalCost ? (m.cost / s.totalCost) * 100 : 0)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Card>
    </div>
  );
};

export default KytteAnalytics;
