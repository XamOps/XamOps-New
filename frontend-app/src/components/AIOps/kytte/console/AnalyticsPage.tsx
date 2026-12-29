import React, { useMemo, useState } from 'react';
import {
  Bar, BarChart, CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis,
} from 'recharts';
import { useKytteUpstream, type KytteTrace } from '../../../../hooks/useKytte';
import { agentOf, inWindow, isCompleted, isFlagged, issueSummary, parseTs, pct, percentile, runtimeErrors, traceCost, traceTokens, type TimeWindow } from '../kytteMetrics';
import { fmtCost, fmtTokens } from '../shared';
import { HOURS, useKytteData } from './data';
import { C, CardTitle, EmptyState, KpiRow, PageHeader, Panel, RangeSelect, SectionTitle, TableHead, Th } from './ui';

/* ------------------------------------------------------------------ Kytte analytics shapes (API reference v0.4.44) */

interface TsBucket { timestamp: string; total: number; successful: number; failed: number; completed?: number; runtime_issues?: number; quality_issues?: number; evaluated?: number; total_cost?: number }
interface LatencyBucket { timestamp: string; p50_seconds: number; p90_seconds: number; p99_seconds: number }
interface StepsBucket { timestamp: string; total_steps: number }
interface VerdictBucket { timestamp: string; total: number; per_judge: Record<string, number> }
interface CostBucket { timestamp: string; total_tokens: number; total_cost: number }
interface CostModel { model_name: string; total_cost: number; total_tokens: number }
interface AgentStat { agent_name: string; agent_label?: string; total_executions: number; failed_executions: number; success_rate: number }
interface ToolStat { name: string; span_type: string; total_executions: number; failed_executions: number; most_common_error_type?: string | null }

/* ------------------------------------------------------------------ chart plumbing */

const dayKey = (ms: number) => new Date(ms).toISOString().slice(0, 10);
const label = (k: string) => new Date(`${k}T00:00:00Z`).toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' });
const keyOf = (iso: string) => dayKey(parseTs(iso) ?? 0);

/** Every day of the window, so empty days show as gaps rather than disappearing. */
const daysOf = (range: TimeWindow, traces: KytteTrace[], now = Date.now()) => {
  const starts = traces.map(t => parseTs(t.start_time)).filter((x): x is number => x != null);
  const from = range === 'all' ? (starts.length ? Math.min(...starts) : now) : now - HOURS[range] * 36e5;
  const out: string[] = [];
  for (let d = Date.parse(`${dayKey(from)}T00:00:00Z`); d <= now; d += 864e5) out.push(dayKey(d));
  return out.slice(-90);
};

const GRID = '#EFEDE9';
const AXIS = { fontSize: 11, fill: '#8A857C' };
const PALETTE = ['#57534E', '#1D62D7', '#10B981', '#F59E0B', '#EF4444', '#8B5CF6', '#0EA5E9', '#D946EF'];

const ChartCard: React.FC<{ title: string; sub: string; empty?: { title: string; body: string } | null; children: React.ReactNode; wide?: boolean }> = ({ title, sub, empty, children, wide }) => (
  <Panel className={`overflow-hidden ${wide ? 'lg:col-span-2' : ''}`}>
    <CardTitle title={title} sub={sub} />
    {empty ? <EmptyState title={empty.title} body={empty.body} /> : <div className="h-[230px] px-2 py-3">{children}</div>}
  </Panel>
);

const tip = { contentStyle: { fontSize: 12, borderRadius: 6, borderColor: '#E6E4E0' } };

/* ------------------------------------------------------------------ page */

/**
 * Analytics: Kytte's charts, from its analytics endpoints where the proxy reaches them, otherwise
 * worked out from the shared traces. Each chart falls back on its own.
 */
const AnalyticsPage: React.FC = () => {
  const { traces, issues } = useKytteData();
  const [range, setRange] = useState<TimeWindow>('7d');
  const hours = HOURS[range];
  const q = { hours, bucket_hours: 24 };
  const ts = useKytteUpstream<{ buckets: TsBucket[] }>('/v1/analytics/time-series', q);
  const latency = useKytteUpstream<{ time_series: LatencyBucket[] }>('/v1/analytics/latency', q);
  const steps = useKytteUpstream<{ buckets: StepsBucket[] }>('/v1/analytics/execution-steps', q);
  const verdicts = useKytteUpstream<{ buckets: VerdictBucket[]; judges: string[] }>('/v1/analytics/verdicts/timeseries', q);
  const cost = useKytteUpstream<{ time_series: CostBucket[]; models: CostModel[] }>('/v1/analytics/cost/tokens', q);
  const efficiency = useKytteUpstream<{ totals: { wasted_spend: number; successful_cost: number; wasted_pct: number } }>('/v1/analytics/cost/efficiency', q);
  const agentStats = useKytteUpstream<{ agents: AgentStat[] }>('/v1/analytics/agents/stats', { hours });
  const toolStats = useKytteUpstream<{ tools: ToolStat[] }>('/v1/analytics/tools/stats', { hours });
  const coverage = useKytteUpstream<{ checked_pct?: number }>('/v2/evaluations/coverage', { window_hours: hours, limit: 4 });
  const overview = useKytteUpstream<{ rule_findings?: number; verdicts_error?: number }>('/v2/evaluations/overview', { window_hours: hours });

  const windowed = useMemo(() => inWindow(traces, range), [traces, range]);
  const days = useMemo(() => daysOf(range, windowed), [range, windowed]);
  const byDay = useMemo(() => {
    const m = new Map<string, KytteTrace[]>();
    for (const t of windowed) {
      const ms = parseTs(t.start_time);
      if (ms == null) continue;
      const k = dayKey(ms);
      m.set(k, [...(m.get(k) ?? []), t]);
    }
    return m;
  }, [windowed]);

  /* Performance */
  const perf = days.map(k => {
    const api = ts.data?.buckets?.find(b => keyOf(b.timestamp) === k);
    const runs = byDay.get(k) ?? [];
    if (api) {
      const n = api.total || 0;
      return { day: label(k), succeeded: api.successful, failed: api.failed,
        completed: n ? pct(api.completed ?? api.successful, n) : null, clean: n ? pct(n - (api.runtime_issues ?? 0), n) : null,
        passed: api.evaluated ? pct((api.evaluated ?? 0) - (api.quality_issues ?? 0), api.evaluated) : n ? 0 : null };
    }
    const n = runs.length;
    const checkedRuns = runs.filter(t => (t.agg_evaluated_spans ?? 0) > 0 || isFlagged(t));
    return { day: label(k), succeeded: runs.filter(isCompleted).length, failed: runs.filter(t => !isCompleted(t)).length,
      completed: n ? pct(runs.filter(isCompleted).length, n) : null, clean: n ? pct(runs.filter(t => runtimeErrors(t) === 0).length, n) : null,
      passed: checkedRuns.length ? pct(checkedRuns.filter(t => !isFlagged(t)).length, checkedRuns.length) : n ? 0 : null };
  });
  const lat = days.map(k => {
    const api = latency.data?.time_series?.find(b => keyOf(b.timestamp) === k);
    if (api) return { day: label(k), p50: api.p50_seconds, p90: api.p90_seconds, p99: api.p99_seconds };
    const d = (byDay.get(k) ?? []).map(t => t.duration_ns).filter((x): x is number => x != null).map(x => x / 1e9);
    return { day: label(k), p50: percentile(d, 50), p90: percentile(d, 90), p99: percentile(d, 99) };
  });
  const stepRows = days.map(k => {
    const api = steps.data?.buckets?.find(b => keyOf(b.timestamp) === k);
    return { day: label(k), steps: api ? api.total_steps : (byDay.get(k) ?? []).reduce((a, t) => a + (t.agg_span_count ?? 0), 0) };
  });
  const active = days.map(k => ({ day: label(k), workflows: new Set((byDay.get(k) ?? []).map(t => t.name)).size }));

  /* Errors and reliability */
  const errorTypes = [...new Set(windowed.filter(t => !isCompleted(t) || runtimeErrors(t) > 0).map(t => t.error_type || 'Error'))];
  const errs = days.map(k => {
    const row: Record<string, string | number> = { day: label(k) };
    for (const e of errorTypes) row[e] = (byDay.get(k) ?? []).filter(t => (!isCompleted(t) || runtimeErrors(t) > 0) && (t.error_type || 'Error') === e).length;
    return row;
  });
  const judges = verdicts.data?.judges?.length ? verdicts.data.judges : ['Flagged'];
  const verdictRows = days.map(k => {
    const api = verdicts.data?.buckets?.find(b => keyOf(b.timestamp) === k);
    const row: Record<string, string | number> = { day: label(k) };
    if (verdicts.data?.judges?.length) for (const j of judges) row[j] = api?.per_judge?.[j] ?? 0;
    else row.Flagged = (byDay.get(k) ?? []).filter(isFlagged).length;
    return row;
  });

  /* Cost and tokens */
  const models = cost.data?.models?.length ? cost.data.models.map(m => m.model_name) : [...new Set(windowed.flatMap(t => t.agg_models ?? ['unknown']))];
  const costRows = days.map(k => {
    const row: Record<string, string | number> = { day: label(k) };
    const runs = byDay.get(k) ?? [];
    const api = cost.data?.time_series?.find(b => keyOf(b.timestamp) === k);
    if (api && models.length === 1) row[models[0]] = api.total_cost;
    else for (const m of models) row[m] = runs.filter(t => (t.agg_models ?? ['unknown']).includes(m)).reduce((a, t) => a + (traceCost(t) ?? 0) / Math.max(1, t.agg_models?.length ?? 1), 0);
    row.tokens = api ? api.total_tokens : runs.reduce((a, t) => a + (traceTokens(t) ?? 0), 0);
    return row;
  });
  const wasted = efficiency.data?.totals?.wasted_spend ?? windowed.filter(t => !isCompleted(t)).reduce((a, t) => a + (traceCost(t) ?? 0), 0);
  const productive = efficiency.data?.totals?.successful_cost ?? windowed.filter(isCompleted).reduce((a, t) => a + (traceCost(t) ?? 0), 0);

  /* Usage */
  const failingAgents = (agentStats.data?.agents ?? []).length
    ? agentStats.data!.agents.filter(a => a.failed_executions > 0).map(a => ({ name: a.agent_label || a.agent_name, kind: 'Agent', failed: a.failed_executions, of: a.total_executions }))
    : Object.entries(windowed.reduce<Record<string, { failed: number; of: number }>>((m, t) => {
      const a = agentOf(t);
      m[a] = m[a] ?? { failed: 0, of: 0 };
      m[a].of += 1;
      if (!isCompleted(t)) m[a].failed += 1;
      return m;
    }, {})).filter(([, v]) => v.failed > 0).map(([name, v]) => ({ name, kind: 'Agent', ...v }));
  const failingTools = (toolStats.data?.tools ?? []).filter(t => t.failed_executions > 0).map(t => ({ name: t.name, kind: t.span_type === 'llm' ? 'Model' : 'Tool', failed: t.failed_executions, of: t.total_executions }));
  const failures = [...failingAgents, ...failingTools].sort((a, b) => b.failed - a.failed);

  /* KPIs */
  const sum = issueSummary(issues);
  const flaggedRuns = windowed.filter(isFlagged).length;
  const checkedRuns = windowed.filter(t => (t.agg_evaluated_spans ?? 0) > 0 || isFlagged(t)).length;
  const failed = windowed.filter(t => !isCompleted(t)).length;
  const recovered = windowed.filter(t => t.agg_recovered_by_fix).length;
  const hasRuns = windowed.length > 0;

  return (
    <>
      <PageHeader crumbs={[{ label: 'Analytics', icon: 'lucide:chart-column' }]} title="Analytics" subtitle="Performance metrics and insights"
        actions={<RangeSelect value={range} onChange={v => setRange(v as TimeWindow)} />} />
      <div className="max-w-[1080px] mx-auto p-6 space-y-4">
        <KpiRow items={[
          { label: 'Flagged', value: overview.data?.rule_findings != null ? (overview.data.rule_findings + (overview.data.verdicts_error ?? 0)) : flaggedRuns,
            hint: overview.data ? `${overview.data.verdicts_error ?? 0} by judges, ${overview.data.rule_findings ?? 0} by rules` : 'runs a detector flagged' },
          { label: 'Coverage', value: `${Math.round(coverage.data?.checked_pct ?? pct(checkedRuns, windowed.length))}%`, hint: 'of steps checked' },
          { label: 'Issues solved', value: sum.solved, unit: `of ${sum.total}`, hint: `${Math.round(pct(sum.solved, sum.total))}% · change applied, or no finding in 7 days` },
          { label: 'Waiting on you', value: sum.needsYou, hint: 'code changes and fixes to promote' },
          { label: 'Success with autonomous', icon: 'lucide:zap', accent: true, value: `${pct(windowed.length - failed + recovered, windowed.length).toFixed(1)}%`, hint: `${recovered} recovered by a fix` },
        ]} />

        <SectionTitle icon="lucide:gauge">Performance</SectionTitle>
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
          <ChartCard title="Success rate" sub="Each day's share of runs that succeeded, three ways" empty={hasRuns ? null : { title: 'No runs yet', body: 'Runs in this window appear here.' }}>
            <ResponsiveContainer><LineChart data={perf}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} domain={[0, 100]} unit="%" width={44} /><Tooltip {...tip} />
              <Legend wrapperStyle={{ fontSize: 11 }} iconType="square" />
              <Line dataKey="completed" name="Completed" stroke="#1D62D7" dot={false} connectNulls={false} />
              <Line dataKey="clean" name="No runtime errors" stroke="#14B8A6" dot={false} />
              <Line dataKey="passed" name="Passed checks" stroke="#A855F7" dot={false} />
            </LineChart></ResponsiveContainer>
          </ChartCard>
          <ChartCard title="Executions" sub="Runs per day" empty={hasRuns ? null : { title: 'No runs yet', body: 'Runs in this window appear here.' }}>
            <ResponsiveContainer><BarChart data={perf}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} width={36} allowDecimals={false} /><Tooltip {...tip} />
              <Legend wrapperStyle={{ fontSize: 11 }} iconType="square" />
              <Bar dataKey="succeeded" name="Succeeded" stackId="a" fill="#57534E" radius={[0, 0, 0, 0]} />
              <Bar dataKey="failed" name="Failed" stackId="a" fill="#DC2626" radius={[3, 3, 0, 0]} />
            </BarChart></ResponsiveContainer>
          </ChartCard>
          <ChartCard title="Latency" sub="Run duration percentiles, per period" empty={hasRuns ? null : { title: 'No runs yet', body: 'Durations appear here.' }}>
            <ResponsiveContainer><LineChart data={lat}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} unit=" s" width={44} /><Tooltip {...tip} />
              <Legend wrapperStyle={{ fontSize: 11 }} iconType="square" />
              <Line dataKey="p50" name="P50" stroke="#A8A29E" dot={false} /><Line dataKey="p90" name="P90" stroke="#57534E" dot={false} /><Line dataKey="p99" name="P99" stroke="#1C1917" dot={false} />
            </LineChart></ResponsiveContainer>
          </ChartCard>
          <ChartCard title="Execution steps" sub="Steps the runs took, per period" empty={hasRuns ? null : { title: 'No runs yet', body: 'Steps appear here.' }}>
            <ResponsiveContainer><BarChart data={stepRows}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} width={36} allowDecimals={false} /><Tooltip {...tip} />
              <Bar dataKey="steps" name="Steps" fill="#1C1917" radius={[3, 3, 0, 0]} />
            </BarChart></ResponsiveContainer>
          </ChartCard>
          <ChartCard wide title="Active workflows" sub="Distinct workflows that ran, per day" empty={hasRuns ? null : { title: 'No runs yet', body: 'Workflows appear here.' }}>
            <ResponsiveContainer><BarChart data={active}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} width={36} allowDecimals={false} /><Tooltip {...tip} />
              <Bar dataKey="workflows" name="Workflows" fill="#1C1917" radius={[3, 3, 0, 0]} maxBarSize={22} />
            </BarChart></ResponsiveContainer>
          </ChartCard>
        </div>

        <SectionTitle icon="lucide:triangle-alert">Errors &amp; reliability</SectionTitle>
        <div className="grid grid-cols-1 gap-4">
          <ChartCard title="Errors by type" sub="Failed runs per period, by what went wrong" empty={errorTypes.length ? null : { title: 'No errors', body: 'Failed steps appear here grouped by their error type.' }}>
            <ResponsiveContainer><BarChart data={errs}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} width={36} allowDecimals={false} /><Tooltip {...tip} /><Legend wrapperStyle={{ fontSize: 11 }} iconType="square" />
              {errorTypes.map((e, i) => <Bar key={e} dataKey={e} stackId="e" fill={PALETTE[(i + 4) % PALETTE.length]} />)}
            </BarChart></ResponsiveContainer>
          </ChartCard>
          <ChartCard title="Verdicts by detector" sub="Steps each detector flagged, per period" empty={verdictRows.some(r => judges.some(j => Number(r[j]) > 0)) ? null : { title: 'No verdicts yet', body: 'Steps your detectors check appear here.' }}>
            <ResponsiveContainer><BarChart data={verdictRows}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} width={36} allowDecimals={false} /><Tooltip {...tip} />
              {judges.map((j, i) => <Bar key={j} dataKey={j} stackId="v" fill={i === 0 ? '#16A34A' : PALETTE[i % PALETTE.length]} maxBarSize={22} />)}
            </BarChart></ResponsiveContainer>
          </ChartCard>
        </div>

        <SectionTitle icon="lucide:coins">Cost &amp; tokens</SectionTitle>
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
          <ChartCard wide title="Cost by model" sub="Spend per day; each bar is the day's total, split by model" empty={hasRuns ? null : { title: 'No spend yet', body: 'Spend appears here.' }}>
            <ResponsiveContainer><BarChart data={costRows}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} width={48} tickFormatter={v => `$${Number(v).toFixed(2)}`} />
              <Tooltip {...tip} formatter={(v: unknown) => fmtCost(Number(v))} /><Legend wrapperStyle={{ fontSize: 11 }} iconType="square" />
              {models.map((m, i) => <Bar key={m} dataKey={m} stackId="c" fill={PALETTE[i % PALETTE.length]} maxBarSize={28} />)}
            </BarChart></ResponsiveContainer>
          </ChartCard>
          <Panel className="overflow-hidden">
            <CardTitle title="Wasted spend" sub="Spend on runs that failed against the rest" />
            <div className="p-4 space-y-3">
              <p className={`font-mono text-[22px] font-semibold ${C.strong}`}>{fmtCost(wasted, 2)} <span className={`text-[12px] font-normal ${C.muted}`}>wasted</span></p>
              <div className="h-2 rounded bg-[#ECEAE5] overflow-hidden flex">
                <span className="h-2 bg-[#DC2626]" style={{ width: `${pct(wasted, wasted + productive)}%` }} />
              </div>
              <p className={`text-[12px] ${C.muted}`}>{fmtCost(productive, 2)} on runs that succeeded · {pct(wasted, wasted + productive).toFixed(1)}% wasted</p>
            </div>
          </Panel>
          <ChartCard title="Tokens" sub="Your agents' tokens per day" empty={hasRuns ? null : { title: 'No tokens yet', body: 'Tokens appear here.' }}>
            <ResponsiveContainer><BarChart data={costRows}>
              <CartesianGrid stroke={GRID} vertical={false} /><XAxis dataKey="day" tick={AXIS} axisLine={false} tickLine={false} />
              <YAxis tick={AXIS} axisLine={false} tickLine={false} width={44} tickFormatter={v => fmtTokens(Number(v))} /><Tooltip {...tip} formatter={(v: unknown) => fmtTokens(Number(v))} />
              <Bar dataKey="tokens" name="Tokens" fill="#57534E" radius={[3, 3, 0, 0]} maxBarSize={28} />
            </BarChart></ResponsiveContainer>
          </ChartCard>
        </div>

        <SectionTitle icon="lucide:users">Usage</SectionTitle>
        <Panel className="overflow-hidden">
          <CardTitle title="Failures by agent and tool" sub="Failed runs and tool calls in this window" />
          {failures.length === 0 ? <EmptyState title="Nothing failed" body="Agents and tools that fail appear here." /> : (
            <table className="w-full text-[13px]">
              <TableHead><Th>Name</Th><Th>Kind</Th><Th right>Failed</Th><Th right>Of</Th><Th right>Failure rate</Th></TableHead>
              <tbody>
                {failures.map(f => (
                  <tr key={`${f.kind}-${f.name}`} className="border-b border-[#EFEDE9] last:border-0">
                    <td className={`px-3 py-2.5 font-medium ${C.strong}`}>{f.name}</td>
                    <td className={`px-3 py-2.5 ${C.muted}`}>{f.kind}</td>
                    <td className="px-3 py-2.5 text-right font-mono text-[#B91C1C]">{f.failed}</td>
                    <td className="px-3 py-2.5 text-right font-mono">{f.of}</td>
                    <td className="px-3 py-2.5 text-right font-mono">{pct(f.failed, f.of).toFixed(1)}%</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </Panel>
      </div>
    </>
  );
};

export default AnalyticsPage;
