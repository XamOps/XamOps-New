import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { fetchTraceSpans, useKytteUpstream, type KytteSpan, type KytteTrace } from '../../../../hooks/useKytte';
import { agentOf, failurePatterns, frameworkOf, groupByAgent, inWindow, isCompleted, parseTs, pct, traceCost, type TimeWindow } from '../kytteMetrics';
import { fmtCost, fmtDuration, fmtNum, fmtTokens, shortId } from '../shared';
import { HOURS, listOf, useKytteData } from './data';
import {
  Ago, BASE, C, CardTitle, EmptyState, FilterBar, FilterSelect, FrameworkIcon, KpiRow, Loading, PageHeader, Panel, Pill,
  RangeSelect, RunStrip, SearchField, Segmented, Sparkline, SubTabs, TableHead, Th, rowClass,
} from './ui';

/* ------------------------------------------------------------------ shapes (Kytte's, as read) */

interface AgentApiRow {
  agent: string; label?: string; framework?: string; runs: number; successful_count?: number; failed_count?: number;
  success_rate?: number; routes?: number; workflows?: number; top_workflow?: string; last_seen_at?: string; avg_duration_seconds?: number;
}

export interface WorkflowDef {
  id: string; display_name?: string; presented_name?: string; agent_name?: string; route_name?: string;
  execution_count?: number; successful_count?: number; failed_count?: number; success_rate?: number;
  avg_duration_seconds?: number; total_cost?: number; total_tokens?: number; last_seen_at?: string; first_seen_at?: string;
  frameworks?: string[]; node_sequence?: string[]; autonomous_enabled?: boolean;
}

interface WfExecution {
  id: string; name?: string; status: string; start_time: string; duration_seconds?: number; total_cost?: number; total_tokens?: number;
  span_error_count?: number; interventions_recovered?: number;
}

interface Pattern {
  key: string; error_type?: string; node_name?: string; problem_type?: string; occurrences?: number; affected_runs?: number;
  sandbox_fixed?: number; sandbox_fix_rate?: number | null; fix?: string; issue_id?: string; issue_title?: string; error_sample?: string; last_seen?: string;
}

interface InventoryTool {
  name: string; kind?: string; effect?: string; description?: string; calls?: number; failed_calls?: number; offered_runs?: number; removed_at?: string | null;
}
interface Inventory { entries?: { name: string; runs?: number; tools?: InventoryTool[] }[] }
interface ToolCalls { runs?: number; tools?: { name: string; calls: number; runs: number; errored_calls?: number; judge_flagged_calls?: number; last_called_at?: string }[] }
interface RequestTypes { total_runs?: number; unclassified_runs?: number; request_types?: { name?: string; label?: string; runs?: number; runs_count?: number }[] }

/* ------------------------------------------------------------------ helpers */

const health = (rate: number) => (rate >= 95 ? 'healthy' : rate >= 80 ? 'degraded' : 'failing');
const HEALTH_OPTIONS = [
  { key: 'any', label: 'Any health' }, { key: 'healthy', label: 'Healthy' }, { key: 'degraded', label: 'Degraded' }, { key: 'failing', label: 'Failing' },
];

/** Failed runs whose steps are read when Kytte's patterns endpoint is out of reach. */
const MAX_FAILED_FETCH = 25;

/** A workflow known only from the traces (Kytte's definitions list not reachable): keyed by name. */
const localId = (name: string) => `name:${encodeURIComponent(name)}`;

const outcome = (t: KytteTrace): 'clean' | 'recovered' | 'failed' => (t.agg_recovered_by_fix ? 'recovered' : isCompleted(t) ? 'clean' : 'failed');

/** Runs per day over the window, oldest first, for a sparkline. */
const dailyRates = (runs: KytteTrace[]) => {
  const byDay = new Map<string, { ok: number; n: number }>();
  for (const t of runs) {
    const ms = parseTs(t.start_time);
    if (ms == null) continue;
    const k = new Date(ms).toISOString().slice(0, 10);
    const cur = byDay.get(k) ?? { ok: 0, n: 0 };
    cur.n += 1;
    if (isCompleted(t)) cur.ok += 1;
    byDay.set(k, cur);
  }
  return [...byDay.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([, v]) => pct(v.ok, v.n));
};

interface WorkflowRow { id: string; name: string; agent: string; framework: string; runs: number; successRate: number; avgSeconds: number | null; avgCost: number | null; trend: number[]; lastSeen: string | number | null }

/* ------------------------------------------------------------------ list */

export const WorkflowsPage: React.FC = () => {
  const { traces } = useKytteData();
  const navigate = useNavigate();
  const [view, setView] = useState<'agent' | 'all'>('agent');
  const [range, setRange] = useState<TimeWindow>('30d');
  const [q, setQ] = useState('');
  const [healthF, setHealthF] = useState('any');
  const [framework, setFramework] = useState('any');
  const [agentF, setAgentF] = useState('any');

  const windowed = useMemo(() => inWindow(traces, range), [traces, range]);
  const hours = HOURS[range];
  const agentsApi = useKytteUpstream<{ agents: AgentApiRow[] }>('/v2/workflows/agents', { hours, limit: 200, offset: 0 });
  const defsApi = useKytteUpstream<unknown>('/v1/workflows/definitions', { hours, limit: 200 });

  const agentRows = useMemo(() => {
    const local = groupByAgent(windowed);
    const fromApi = agentsApi.data?.agents;
    if (fromApi?.length) {
      return fromApi.map(a => {
        const name = a.label || a.agent;
        const loc = local.find(l => l.agent === name);
        return {
          key: a.agent, name, framework: a.framework || loc?.framework || '-', runs: a.runs,
          successRate: a.success_rate ?? pct(a.successful_count ?? 0, a.runs), routes: a.routes ?? a.workflows ?? 1,
          avgSeconds: a.avg_duration_seconds ?? (loc?.avgDurationNs != null ? loc.avgDurationNs / 1e9 : null),
          lastSeen: a.last_seen_at ?? loc?.lastRun ?? null, topWorkflow: a.top_workflow ?? null,
        };
      });
    }
    return local.map(a => ({
      key: a.agent, name: a.agent, framework: a.framework, runs: a.executions, successRate: a.successRate, routes: a.workflows,
      avgSeconds: a.avgDurationNs != null ? a.avgDurationNs / 1e9 : null, lastSeen: a.lastRun, topWorkflow: a.runs[0]?.name ?? null,
    }));
  }, [agentsApi.data, windowed]);

  const workflowRows: WorkflowRow[] = useMemo(() => {
    const byName = new Map<string, KytteTrace[]>();
    for (const t of windowed) byName.set(t.name, [...(byName.get(t.name) ?? []), t]);
    const defs = listOf<WorkflowDef>(defsApi.data, 'workflow_definitions', 'definitions', 'workflows', 'items');
    if (defs?.length) {
      return defs.map(d => {
        const name = d.display_name || d.route_name || d.agent_name || shortId(d.id);
        const runs = byName.get(d.agent_name ?? name) ?? byName.get(name) ?? [];
        const n = d.execution_count ?? runs.length;
        return {
          id: d.id, name, agent: runs[0] ? agentOf(runs[0]) : d.agent_name ?? '-', framework: d.frameworks?.[0] ?? (runs[0] ? frameworkOf(runs[0]) : '-'),
          runs: n, successRate: d.success_rate ?? pct(d.successful_count ?? 0, n), avgSeconds: d.avg_duration_seconds ?? null,
          avgCost: d.total_cost != null && n ? d.total_cost / n : null, trend: dailyRates(runs), lastSeen: d.last_seen_at ?? null,
        };
      });
    }
    return [...byName.entries()].map(([name, runs]) => {
      const ok = runs.filter(isCompleted).length;
      const durs = runs.map(t => t.duration_ns).filter((d): d is number => d != null);
      const cost = runs.reduce((a, t) => a + (traceCost(t) ?? 0), 0);
      return {
        id: localId(name), name, agent: agentOf(runs[0]), framework: frameworkOf(runs[0]), runs: runs.length, successRate: pct(ok, runs.length),
        avgSeconds: durs.length ? durs.reduce((a, b) => a + b, 0) / durs.length / 1e9 : null, avgCost: runs.length ? cost / runs.length : null,
        trend: dailyRates(runs), lastSeen: Math.max(...runs.map(t => parseTs(t.start_time) ?? 0)),
      };
    }).sort((a, b) => b.runs - a.runs);
  }, [defsApi.data, windowed]);

  const frameworks = [...new Set([...agentRows.map(a => a.framework), ...workflowRows.map(w => w.framework)])].filter(f => f && f !== '-');
  const agents = [...new Set(workflowRows.map(w => w.agent))];
  const ql = q.toLowerCase();
  const visibleAgents = agentRows.filter(a => (!ql || a.name.toLowerCase().includes(ql) || (a.topWorkflow ?? '').toLowerCase().includes(ql))
    && (healthF === 'any' || health(a.successRate) === healthF) && (framework === 'any' || a.framework === framework));
  const visibleWfs = workflowRows.filter(w => (!ql || w.name.toLowerCase().includes(ql))
    && (healthF === 'any' || health(w.successRate) === healthF) && (framework === 'any' || w.framework === framework) && (agentF === 'any' || w.agent === agentF));

  const failed = windowed.filter(t => !isCompleted(t)).length;
  const recovered = windowed.filter(t => t.agg_recovered_by_fix).length;
  const opened = (id: string) => navigate(`${BASE}/workflows/${encodeURIComponent(id)}`);

  return (
    <>
      <PageHeader crumbs={[{ label: 'Workflows', icon: 'lucide:workflow' }]} title="Workflows"
        subtitle="Recurring agent paths grouped by XamOps - compare reliability, cost, and latency across runs."
        actions={<>
          <Segmented label="Group workflows" value={view} onChange={v => setView(v as 'agent' | 'all')} options={[{ key: 'agent', label: 'By agent' }, { key: 'all', label: 'All workflows' }]} />
          <RangeSelect value={range} onChange={v => setRange(v as TimeWindow)} />
        </>} />
      <div className="p-6">
        <Panel className="overflow-hidden">
          <div className="p-4 pb-0">
            <KpiRow items={[
              { label: 'Workflows', value: workflowRows.length, hint: rangeLabel(range) },
              { label: 'Agents', value: agentRows.length, hint: rangeLabel(range) },
              { label: 'Executions', value: windowed.length, hint: `${pct(windowed.length - failed, windowed.length).toFixed(1)}% succeeded` },
              { label: 'Failed runs', value: failed, hint: failed ? 'need a look' : 'none in this window' },
              { label: 'Success with autonomous', icon: 'lucide:zap', accent: true, value: `${pct(windowed.length - failed + recovered, windowed.length).toFixed(1)}%`, hint: 'each fix is proven in the sandbox first' },
            ]} />
          </div>
          <FilterBar count={view === 'agent' ? `${visibleAgents.length} agent${visibleAgents.length === 1 ? '' : 's'}` : `${visibleWfs.length} workflow${visibleWfs.length === 1 ? '' : 's'}`}>
            <SearchField value={q} onChange={setQ} placeholder={view === 'agent' ? 'Search agents or workflows...' : 'Search workflows by name...'} />
            <FilterSelect label="Health" value={healthF} onChange={setHealthF} options={HEALTH_OPTIONS} />
            {view === 'all' && <FilterSelect label="Agent" value={agentF} onChange={setAgentF} options={[{ key: 'any', label: 'Any agent' }, ...agents.map(a => ({ key: a, label: a }))]} />}
            <FilterSelect label="Framework" value={framework} onChange={setFramework} options={[{ key: 'any', label: 'Any framework' }, ...frameworks.map(f => ({ key: f, label: f }))]} />
          </FilterBar>
          {view === 'agent' ? (
            visibleAgents.length === 0 ? <EmptyState title="No agents in this window" body="Agents appear here as they send runs." /> : (
              <table className="w-full text-[13px]">
                <TableHead><Th>Agent</Th><Th right>Success</Th><Th right>Executions</Th><Th right>Routes</Th><Th right>Avg time</Th><Th right>Last run</Th></TableHead>
                <tbody>
                  {visibleAgents.map(a => (
                    <tr key={a.key} className={rowClass} onClick={() => {
                      const wf = workflowRows.find(w => w.agent === a.name) ?? workflowRows.find(w => w.name === a.topWorkflow);
                      if (wf) opened(wf.id);
                    }}>
                      <td className="px-3 py-3">
                        <div className="flex items-center gap-2"><FrameworkIcon framework={a.framework} />
                          <div><p className={`font-medium ${C.strong}`}>{a.name}</p><p className={`text-[11px] ${C.muted}`}>{a.topWorkflow ?? a.framework}</p></div>
                        </div>
                      </td>
                      <td className={`px-3 py-3 text-right font-mono ${a.successRate < 90 ? 'text-[#B91C1C]' : ''}`}>{Math.round(a.successRate)}%</td>
                      <td className="px-3 py-3 text-right font-mono">{fmtNum(a.runs)}</td>
                      <td className="px-3 py-3 text-right font-mono">{a.routes}</td>
                      <td className="px-3 py-3 text-right font-mono">{a.avgSeconds != null ? `${Math.round(a.avgSeconds)}s` : '-'}</td>
                      <td className="px-3 py-3 text-right"><Ago at={a.lastSeen} /></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )
          ) : (
            visibleWfs.length === 0 ? <EmptyState title="No workflows in this window" body="Workflows form as runs repeat the same path." /> : (
              <table className="w-full text-[13px]">
                <TableHead><Th>Workflow</Th><Th right>Success</Th><Th right>Executions</Th><Th right>Avg time</Th><Th right>Avg cost</Th></TableHead>
                <tbody>
                  {visibleWfs.map(w => (
                    <tr key={w.id} className={rowClass} onClick={() => opened(w.id)}>
                      <td className="px-3 py-3">
                        <div className="flex items-center gap-2"><FrameworkIcon framework={w.framework} />
                          <div><p className={`font-medium ${C.strong}`}>{w.name}</p><p className={`text-[11px] ${C.muted}`}>{w.agent}</p></div>
                        </div>
                      </td>
                      <td className="px-3 py-3 text-right" title={`${w.successRate.toFixed(1)}% succeeded`}><Sparkline values={w.trend} tone={w.successRate >= 95 ? 'green' : 'gray'} /></td>
                      <td className="px-3 py-3 text-right font-mono">{fmtNum(w.runs)}</td>
                      <td className="px-3 py-3 text-right font-mono">{w.avgSeconds != null ? `${Math.round(w.avgSeconds)}s` : '-'}</td>
                      <td className="px-3 py-3 text-right font-mono">{fmtCost(w.avgCost)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )
          )}
        </Panel>
      </div>
    </>
  );
};

export const rangeLabel = (r: TimeWindow) => ({ '24h': 'Last 24 hours', '7d': 'Last 7 days', '30d': 'Last 30 days', '60d': 'Last 60 days', all: 'All time' }[r]);

/* ------------------------------------------------------------------ detail */

const FlowNode: React.FC<{ icon: string; title: string; sub?: React.ReactNode; body?: string }> = ({ icon, title, sub, body }) => (
  <div className={`w-[186px] rounded-lg border ${C.border} bg-white px-3 py-2 shadow-sm`}>
    <p className={`flex items-center gap-1.5 text-[13px] font-semibold ${C.strong}`}><Icon icon={icon} width={13} className={C.muted} />{title}</p>
    {sub && <p className={`mt-0.5 font-mono text-[10px] uppercase ${C.muted}`}>{sub}</p>}
    {body && <p className={`mt-1 text-[11px] ${C.text} line-clamp-3`}>{body}</p>}
  </div>
);

const Arrow = () => <span className={`flex-1 max-w-[60px] border-t border-dashed border-[#A8A29E]`} aria-hidden />;

export const WorkflowDetail: React.FC = () => {
  const { id = '' } = useParams();
  const { traces } = useKytteData();
  const isLocal = id.startsWith('name:');
  const localName = isLocal ? decodeURIComponent(id.slice(5)) : null;
  const remote = isLocal ? null : id;
  const defApi = useKytteUpstream<{ workflow_definition: WorkflowDef }>(remote && `/v1/workflows/definitions/${remote}`);
  const execApi = useKytteUpstream<{ executions: WfExecution[] }>(remote && `/v1/workflows/definitions/${remote}/executions`, { limit: 200, slim: true });
  const patternsApi = useKytteUpstream<{ patterns: Pattern[] }>(remote && `/v1/workflows/definitions/${remote}/patterns`);
  const inventoryApi = useKytteUpstream<Inventory>(remote && `/v1/workflows/definitions/${remote}/inventory`);
  const toolsApi = useKytteUpstream<ToolCalls>(remote && `/v2/workflows/${remote}/tool-calls`);
  const typesApi = useKytteUpstream<RequestTypes>(remote && `/v2/workflows/${remote}/request-types`);
  const [tab, setTab] = useState('overview');
  const [patternQ, setPatternQ] = useState('');

  const def = defApi.data?.workflow_definition ?? null;
  const name = def?.display_name || def?.route_name || localName || 'Workflow';
  const byId = useMemo(() => new Map(traces.map(t => [t.id, t])), [traces]);
  const runs: KytteTrace[] = useMemo(() => {
    const ex = execApi.data?.executions;
    if (ex?.length) return ex.map(e => byId.get(e.id) ?? ({ id: e.id, name: e.name ?? name, status: e.status, start_time: e.start_time, end_time: null,
      duration_ns: e.duration_seconds != null ? e.duration_seconds * 1e9 : null, total_cost: e.total_cost ?? null, total_tokens: e.total_tokens ?? null,
      agg_error_count: e.span_error_count ?? 0, agg_recovered_by_fix: (e.interventions_recovered ?? 0) > 0, error_type: null, error_message: null } as KytteTrace));
    return traces.filter(t => t.name === (def?.agent_name ?? name));
  }, [execApi.data, byId, traces, def, name]);
  const ordered = useMemo(() => [...runs].sort((a, b) => (parseTs(a.start_time) ?? 0) - (parseTs(b.start_time) ?? 0)), [runs]);

  // Without Kytte's patterns endpoint, read the failed runs' steps and group their errors here.
  const [localPatterns, setLocalPatterns] = useState<Pattern[] | null>(null);
  const failedIds = useMemo(() => runs.filter(t => !isCompleted(t) || (t.agg_error_count ?? 0) > 0).slice(-MAX_FAILED_FETCH).map(t => t.id).join(','), [runs]);
  useEffect(() => {
    if (patternsApi.loading || patternsApi.data) return;
    let live = true;
    const ids = failedIds ? failedIds.split(',') : [];
    Promise.all(ids.map(async tid => [tid, await fetchTraceSpans(tid)] as const))
      .then(entries => {
        if (!live) return;
        const found = failurePatterns(Object.fromEntries(entries) as Record<string, KytteSpan[]>);
        setLocalPatterns(found.map(p => ({ key: p.key, error_type: p.errorType, node_name: p.step, occurrences: p.failures, affected_runs: p.runs,
          error_sample: p.sampleMessage ?? undefined, last_seen: p.lastSeen != null ? new Date(p.lastSeen).toISOString() : undefined })));
      })
      .catch(() => { if (live) setLocalPatterns([]); });
    return () => { live = false; };
  }, [patternsApi.loading, patternsApi.data, failedIds]);

  if (!isLocal && defApi.loading && !def && runs.length === 0) return <Loading />;

  const outcomes = ordered.map(outcome);
  const clean = outcomes.filter(o => o === 'clean').length;
  const recovered = outcomes.filter(o => o === 'recovered').length;
  const failed = outcomes.filter(o => o === 'failed').length;
  const latest = ordered[ordered.length - 1];
  const tokensPerRun = runs.length ? runs.reduce((a, t) => a + (t.agg_total_tokens ?? t.total_tokens ?? 0), 0) / runs.length : null;
  const costPerRun = runs.length ? runs.reduce((a, t) => a + (traceCost(t) ?? 0), 0) / runs.length : null;
  const failed24h = runs.filter(t => !isCompleted(t) && (parseTs(t.start_time) ?? 0) > Date.now() - 864e5).length;
  const durs = runs.map(t => t.duration_ns).filter((d): d is number => d != null).sort((a, b) => a - b);
  const p50 = durs.length ? durs[Math.floor(durs.length / 2)] : null;
  const patterns = (patternsApi.data?.patterns ?? localPatterns ?? []).filter(p => !patternQ || `${p.error_type} ${p.node_name}`.toLowerCase().includes(patternQ.toLowerCase()));
  const status = failed > 0 ? <Pill tone="orange">Learning</Pill> : <Pill tone="green">Healthy</Pill>;

  return (
    <>
      <PageHeader crumbs={[{ label: 'Workflows', to: `${BASE}/workflows` }, { label: name }]} titleText={name} title={<span className="flex items-center gap-2"><FrameworkIcon framework={def?.frameworks?.[0] ?? (latest ? frameworkOf(latest) : null)} />{name}</span>}
        badge={status}
        actions={<span className={`flex items-center gap-3 font-mono text-[11px] ${C.muted}`}>
          <span><Icon icon="lucide:layers" width={11} className="inline mr-1" />{def?.node_sequence?.length ?? 1} step</span>
          <span># ~{fmtTokens(tokensPerRun)}/run</span>
          <span>$ ~{fmtCost(costPerRun)}/run</span>
          <span>{failed24h} in 24h</span>
        </span>} />
      <div className="max-w-[1000px] mx-auto p-6 space-y-4">
        <Panel className="px-4 py-3">
          <div className="flex items-center justify-between mb-2">
            <p className={`text-[11px] font-semibold uppercase tracking-wider ${C.muted}`}>Runs <span className={`ml-2 normal-case font-normal ${C.muted}`}><Icon icon="lucide:history" width={11} className="inline" /> All time</span></p>
            <p className={`flex items-center gap-3 text-[11px] ${C.muted}`}>
              <span><span className="inline-block w-2 h-2 rounded-sm bg-[#6B7280] mr-1" /><b className={C.strong}>{clean}</b> ran clean</span>
              <span><span className="inline-block w-2 h-2 rounded-sm bg-[#3B82F6] mr-1" /><b className={C.strong}>{recovered}</b> recovered</span>
              <span><span className="inline-block w-2 h-2 rounded-sm bg-[#F87171] mr-1" /><b className={C.strong}>{failed}</b> still failed</span>
              {(patternsApi.data || localPatterns) && <Pill>{(patternsApi.data?.patterns ?? localPatterns ?? []).length} pattern{(patternsApi.data?.patterns ?? localPatterns ?? []).length === 1 ? '' : 's'}</Pill>}
            </p>
          </div>
          {outcomes.length ? <RunStrip runs={outcomes} /> : <p className={`text-[12px] ${C.muted}`}>No runs yet.</p>}
        </Panel>

        <Panel className="h-[200px] flex items-center justify-center gap-3 px-6 bg-[radial-gradient(circle,#ECEAE5_1px,transparent_1px)] [background-size:16px_16px]">
          <FlowNode icon="lucide:play" title="Question" body={latest?.user_question ?? undefined} />
          <Arrow />
          <FlowNode icon="lucide:workflow" title={name} sub={<>Workflow {p50 != null ? fmtDuration(p50) : ''}</>} />
          <Arrow />
          <FlowNode icon="lucide:circle-check" title="Response" body={latest ? (isCompleted(latest) ? 'Answered' : latest.error_message ?? 'Failed') : undefined} />
        </Panel>

        <SubTabs value={tab} onChange={setTab} tabs={[{ key: 'overview', label: 'Overview' }, { key: 'history', label: 'Execution history' }, { key: 'inventory', label: 'Inventory' }]} />

        {tab === 'overview' && (
          <>
            <Panel className="overflow-hidden">
              <CardTitle title="Clusters" sub={`${typesApi.data?.total_runs ?? runs.length} runs`} />
              <table className="w-full text-[13px]">
                <TableHead><Th>Cluster</Th><Th right>Runs</Th><Th right>Share</Th></TableHead>
                <tbody>
                  {(typesApi.data?.request_types ?? []).map((r, i) => {
                    const n = r.runs ?? r.runs_count ?? 0;
                    const total = typesApi.data?.total_runs || runs.length || 1;
                    return <ShareRow key={i} label={r.label ?? r.name ?? 'Cluster'} n={n} total={total} />;
                  })}
                  <ShareRow label="Unclassified" n={typesApi.data?.unclassified_runs ?? runs.length} total={typesApi.data?.total_runs || runs.length || 1} />
                </tbody>
              </table>
            </Panel>
            <Panel className="overflow-hidden">
              <CardTitle title="Failure patterns" sub="Failures that repeat, and what the fix does about each" />
              <FilterBar count={`${patterns.length} pattern${patterns.length === 1 ? '' : 's'}`}>
                <SearchField value={patternQ} onChange={setPatternQ} placeholder="Find a pattern or step..." />
              </FilterBar>
              {patterns.length === 0 ? <EmptyState title={patternsApi.loading || (!patternsApi.data && localPatterns === null) ? 'Loading patterns' : 'No failure patterns'} body="Failures that repeat on a step appear here." /> : (
                <table className="w-full text-[13px]">
                  <TableHead><Th>Pattern</Th><Th right>Runs</Th><Th right>Failures</Th><Th right>Fixed in sandbox</Th><Th>Status</Th><Th right>Last seen</Th></TableHead>
                  <tbody>
                    {patterns.map(p => (
                      <tr key={p.key} className="border-b border-[#EFEDE9] last:border-0">
                        <td className="px-3 py-3" title={p.error_sample}>
                          <span className="inline-flex items-center gap-1.5"><span className="w-1.5 h-1.5 rounded-full bg-[#F97316]" /><b className={C.strong}>{p.error_type}</b><span className={C.muted}>·</span><span>{p.node_name}</span></span>
                          {p.error_sample && <p className={`mt-0.5 pl-3 text-[11px] ${C.muted} truncate max-w-[420px]`}>{p.error_sample}</p>}
                        </td>
                        <td className="px-3 py-3 text-right font-mono">{p.affected_runs ?? '-'}</td>
                        <td className="px-3 py-3 text-right font-mono">{p.occurrences ?? '-'}</td>
                        <td className="px-3 py-3 text-right font-mono">{p.sandbox_fix_rate != null ? `${Math.round(p.sandbox_fix_rate * 100)}%` : '-'}</td>
                        <td className="px-3 py-3">{p.issue_id
                          ? <Link to={`${BASE}/issues/${encodeURIComponent(p.issue_id)}`}><FixPill fix={p.fix} /></Link>
                          : <FixPill fix={p.fix} />}</td>
                        <td className="px-3 py-3 text-right"><Ago at={p.last_seen} /></td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </Panel>
          </>
        )}

        {tab === 'history' && (
          <Panel className="overflow-hidden">
            <ExecutionTableLite runs={[...ordered].reverse()} />
          </Panel>
        )}

        {tab === 'inventory' && <InventoryPanel inventory={inventoryApi.data} calls={toolsApi.data} loading={inventoryApi.loading || toolsApi.loading} />}
      </div>
    </>
  );
};

const ShareRow: React.FC<{ label: string; n: number; total: number }> = ({ label, n, total }) => {
  const share = pct(n, total);
  return (
    <tr className="border-b border-[#EFEDE9] last:border-0">
      <td className="px-3 py-3">{label}</td>
      <td className="px-3 py-3 text-right font-mono">
        <span className="inline-flex items-center gap-3"><span className="w-[126px] h-1 rounded bg-[#ECEAE5] overflow-hidden"><span className="block h-1 bg-[#57534E]" style={{ width: `${share}%` }} /></span>{n}</span>
      </td>
      <td className="px-3 py-3 text-right font-mono">{Math.round(share)}%</td>
    </tr>
  );
};

export const FixPill: React.FC<{ fix?: string | null }> = ({ fix }) => {
  if (fix === 'ready') return <Pill tone="green">Ready</Pill>;
  if (fix === 'needs-you') return <Pill tone="orange" dot>Needs your call</Pill>;
  if (fix === 'learning') return <Pill>Learning</Pill>;
  if (fix === 'not-started') return <Pill>Not started</Pill>;
  return <Pill>{fix ?? '-'}</Pill>;
};

/** The execution history inside a workflow: question, outcome, duration, cost, when. */
const ExecutionTableLite: React.FC<{ runs: KytteTrace[] }> = ({ runs }) => {
  const navigate = useNavigate();
  if (runs.length === 0) return <EmptyState title="No executions" />;
  return (
    <table className="w-full text-[13px]">
      <TableHead><Th>Execution</Th><Th>Completion</Th><Th>Runtime errors</Th><Th right>Duration</Th><Th right>Cost</Th><Th right>Started</Th></TableHead>
      <tbody>
        {runs.map(t => (
          <tr key={t.id} className={rowClass} onClick={() => navigate(`${BASE}/executions/${encodeURIComponent(t.id)}`)}>
            <td className="px-3 py-2.5"><p className={`font-medium ${C.strong} truncate max-w-[420px]`}>{t.user_question || t.name}</p><p className={`text-[11px] ${C.muted}`}>{t.name} <span className="font-mono">{shortId(t.id)}</span></p></td>
            <td className="px-3 py-2.5">{isCompleted(t) ? <Pill tone="green">Completed</Pill> : <Pill tone="red">Failed</Pill>}</td>
            <td className="px-3 py-2.5">{(t.agg_error_count ?? 0) > 0 ? <Pill tone="red">{t.agg_error_count} errors</Pill> : <Pill>Clean</Pill>}</td>
            <td className="px-3 py-2.5 text-right font-mono">{fmtDuration(t.duration_ns)}</td>
            <td className="px-3 py-2.5 text-right font-mono">{fmtCost(traceCost(t))}</td>
            <td className="px-3 py-2.5 text-right"><Ago at={t.start_time} /></td>
          </tr>
        ))}
      </tbody>
    </table>
  );
};

const InventoryPanel: React.FC<{ inventory: Inventory | null; calls: ToolCalls | null; loading: boolean }> = ({ inventory, calls, loading }) => {
  const [q, setQ] = useState('');
  const [show, setShow] = useState<'all' | 'failing' | 'never'>('all');
  const entry = inventory?.entries?.[0];
  const totalRuns = calls?.runs ?? entry?.runs ?? 0;
  const names = new Set([...(entry?.tools ?? []).map(t => t.name), ...(calls?.tools ?? []).map(t => t.name)]);
  const rows = [...names].map(n => {
    const inv = entry?.tools?.find(t => t.name === n);
    const c = calls?.tools?.find(t => t.name === n);
    const callsN = c?.calls ?? inv?.calls ?? 0;
    const failing = (c?.errored_calls ?? inv?.failed_calls ?? 0) > 0;
    return { name: n, kind: inv?.kind ?? 'tool', effect: inv?.effect, removed: !!inv?.removed_at, calls: callsN, runs: c?.runs ?? 0, failing, issues: (c?.judge_flagged_calls ?? 0) + (c?.errored_calls ?? 0), last: c?.last_called_at ?? null };
  }).sort((a, b) => b.calls - a.calls);
  const visible = rows.filter(r => (!q || r.name.toLowerCase().includes(q.toLowerCase())) && (show === 'all' || (show === 'failing' ? r.failing : r.calls === 0)));
  if (loading && rows.length === 0) return <Loading />;
  return (
    <Panel className="overflow-hidden">
      <CardTitle title="Inventory" sub={`${rows.length} tools · ${rows.filter(r => r.calls > 0).length} called · ${rows.filter(r => r.calls === 0).length} never called · ${rows.filter(r => r.failing).length} failing · last ${totalRuns} runs`} />
      <FilterBar count={`${visible.length} tools`}>
        <SearchField value={q} onChange={setQ} placeholder="Find a tool..." />
        <Segmented label="Show tools" value={show} onChange={v => setShow(v as 'all' | 'failing' | 'never')} options={[{ key: 'all', label: 'All' }, { key: 'failing', label: 'Failing' }, { key: 'never', label: 'Never called' }]} />
      </FilterBar>
      {visible.length === 0 ? <EmptyState title="No tools" body="Tools the agent can call appear here once it has run." /> : (
        <table className="w-full text-[13px]">
          <TableHead><Th>Tool</Th><Th>Runs</Th><Th right>Calls</Th><Th right>Issues</Th><Th right>Last called</Th></TableHead>
          <tbody>
            {visible.map(r => {
              const share = pct(r.runs, totalRuns);
              return (
                <tr key={r.name} className="border-b border-[#EFEDE9] last:border-0">
                  <td className="px-3 py-2.5">
                    <span className="font-mono text-[12px]">{r.name}</span>
                    <span className="ml-2 inline-flex gap-1"><Pill>{r.kind}</Pill>{r.effect && r.effect !== 'none' && <Pill>{r.effect}</Pill>}{r.removed && <Pill tone="amber">removed</Pill>}</span>
                  </td>
                  <td className="px-3 py-2.5"><span className="inline-flex items-center gap-2"><span className="w-[70px] h-1 rounded bg-[#ECEAE5] overflow-hidden"><span className="block h-1 bg-[#3B82F6]" style={{ width: `${share}%` }} /></span><span className="font-mono text-[12px]">{Math.round(share)}%</span></span></td>
                  <td className="px-3 py-2.5 text-right font-mono">{r.calls}</td>
                  <td className="px-3 py-2.5 text-right font-mono">{r.issues || '-'}</td>
                  <td className="px-3 py-2.5 text-right">{r.last ? <Ago at={r.last} /> : '-'}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      )}
    </Panel>
  );
};
