import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import type { KytteSpan, KytteTrace } from '../../../hooks/useKytte';
import { fetchTraceSpans } from '../../../hooks/useKytte';
import { failurePatterns, groupByAgent, isCompleted, pct, type AgentRow } from './kytteMetrics';
import { BackLink, Badge, Card, Empty, KpiStrip, SearchBox, Th, fmtAgo, fmtCost, fmtDuration, fmtPct, shortId } from './shared';

/** Agents and how reliable they are. Mirrors Kytte's Workflows page, "By agent". */
const KytteWorkflows: React.FC<{ traces: KytteTrace[]; onOpenExecution: (id: string) => void }> = ({ traces, onOpenExecution }) => {
  const [query, setQuery] = useState('');
  const [selected, setSelected] = useState<string | null>(null);
  const agents = useMemo(() => groupByAgent(traces), [traces]);
  const visible = agents.filter(a => a.agent.toLowerCase().includes(query.toLowerCase()) || a.framework.toLowerCase().includes(query.toLowerCase()));
  const failed = traces.filter(t => !isCompleted(t)).length;
  const current = agents.find(a => a.agent === selected);

  if (current) return <AgentDetail row={current} onBack={() => setSelected(null)} onOpenExecution={onOpenExecution} />;

  return (
    <div className="space-y-4">
      <KpiStrip items={[
        { label: 'Workflows', value: new Set(traces.map(t => t.name)).size, hint: 'distinct workflow names' },
        { label: 'Agents', value: agents.length },
        { label: 'Executions', value: traces.length, hint: `${fmtPct(pct(traces.length - failed, traces.length))} succeeded` },
        { label: 'Failed runs', value: failed, hint: failed ? 'need a look' : 'none', accent: failed ? 'text-red-600' : undefined },
      ]} />
      <Card>
        <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex items-center gap-3">
          <SearchBox value={query} onChange={setQuery} placeholder="Search agents or frameworks..." />
          <span className="text-xs text-[rgba(0,0,0,0.5)]">{visible.length} agent{visible.length === 1 ? '' : 's'}</span>
        </div>
        {visible.length === 0 ? <Empty title="No agents in this window" body="Runs appear here as your agents execute." /> : (
          <table className="w-full text-xs">
            <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Agent</Th><Th right>Success</Th><Th right>Executions</Th><Th right>Workflows</Th><Th right>Avg time</Th><Th right>Cost</Th><Th right>Last run</Th></tr></thead>
            <tbody>
              {visible.map(a => (
                <tr key={a.agent} onClick={() => setSelected(a.agent)} className="border-b border-[rgba(0,0,0,0.05)] hover:bg-[rgba(0,0,0,0.02)] cursor-pointer">
                  <td className="px-4 py-3">
                    <p className="font-medium text-[rgba(0,0,0,0.88)]">{a.agent}</p>
                    <p className="text-[rgba(0,0,0,0.5)]">{a.framework}</p>
                  </td>
                  <td className={`px-4 py-3 text-right tabular-nums ${a.successRate < 90 ? 'text-red-600' : ''}`}>{fmtPct(a.successRate)}</td>
                  <td className="px-4 py-3 text-right tabular-nums">{a.executions}</td>
                  <td className="px-4 py-3 text-right tabular-nums">{a.workflows}</td>
                  <td className="px-4 py-3 text-right tabular-nums">{fmtDuration(a.avgDurationNs)}</td>
                  <td className="px-4 py-3 text-right tabular-nums">{fmtCost(a.totalCost)}</td>
                  <td className="px-4 py-3 text-right"><Badge tone="gray"><Icon icon="mdi:clock-outline" width={12} />{fmtAgo(a.lastRun)}</Badge></td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Card>
    </div>
  );
};

/** Failed runs are the only ones whose steps are fetched, so the cost stays small however many runs there are. */
const MAX_FAILED_FETCH = 25;

const AgentDetail: React.FC<{ row: AgentRow; onBack: () => void; onOpenExecution: (id: string) => void }> = ({ row, onBack, onOpenExecution }) => {
  const [spans, setSpans] = useState<Record<string, KytteSpan[]> | null>(null);
  const [spanError, setSpanError] = useState(false);
  const failedRuns = useMemo(() => row.runs.filter(t => !isCompleted(t) || (t.agg_error_count ?? 0) > 0).slice(-MAX_FAILED_FETCH), [row]);

  useEffect(() => {
    let live = true;
    setSpans(null);
    setSpanError(false);
    Promise.all(failedRuns.map(async t => [t.id, await fetchTraceSpans(t.id)] as const))
      .then(entries => { if (live) setSpans(Object.fromEntries(entries)); })
      .catch(() => { if (live) setSpanError(true); });
    return () => { live = false; };
  }, [failedRuns]);

  const patterns = useMemo(() => (spans ? failurePatterns(spans) : []), [spans]);
  const recovered = row.runs.filter(t => t.agg_recovered_by_fix).length;
  const clean = row.runs.filter(t => isCompleted(t) && (t.agg_error_count ?? 0) === 0).length;

  return (
    <div className="space-y-4">
      <BackLink onClick={onBack} label="All agents" />
      <div>
        <h2 className="text-lg font-semibold text-[rgba(0,0,0,0.88)]">{row.agent}</h2>
        <p className="text-xs text-[rgba(0,0,0,0.5)]">Agent · {row.framework}</p>
      </div>
      <Card title={`Runs (${row.executions})`} action={
        <div className="flex items-center gap-3 text-[11px] text-[rgba(0,0,0,0.6)]">
          <span className="inline-flex items-center gap-1"><span className="w-2 h-2 rounded-sm bg-[rgba(0,0,0,0.18)]" />{clean} ran clean</span>
          <span className="inline-flex items-center gap-1"><span className="w-2 h-2 rounded-sm bg-blue-500" />{recovered} recovered by Kytte</span>
          <span className="inline-flex items-center gap-1"><span className="w-2 h-2 rounded-sm bg-red-500" />{row.failed} failed</span>
        </div>
      }>
        <div className="p-4 flex flex-wrap gap-1">
          {row.runs.map(t => {
            const color = !isCompleted(t) ? 'bg-red-500' : t.agg_recovered_by_fix ? 'bg-blue-500' : (t.agg_error_count ?? 0) > 0 ? 'bg-amber-400' : 'bg-[rgba(0,0,0,0.18)]';
            return (
              <button key={t.id} onClick={() => onOpenExecution(t.id)} title={`${shortId(t.id)} · ${t.status} · ${t.user_question ?? ''}`}
                className={`w-3 h-3 rounded-sm ${color} hover:ring-2 hover:ring-[rgba(0,0,0,0.3)]`} aria-label={`Open run ${shortId(t.id)}`} />
            );
          })}
        </div>
      </Card>
      <KpiStrip items={[
        { label: 'Success', value: fmtPct(row.successRate), hint: `${row.succeeded} of ${row.executions} runs` },
        { label: 'Avg time', value: fmtDuration(row.avgDurationNs) },
        { label: 'Cost', value: fmtCost(row.totalCost) },
        { label: 'Last run', value: fmtAgo(row.lastRun) },
      ]} />
      <Card title="Failure patterns" action={<span className="text-[11px] text-[rgba(0,0,0,0.5)]">Failures that repeat, by error and failing step</span>}>
        {spanError ? <Empty icon="mdi:alert-circle-outline" title="Could not load the failed runs' steps" />
          : spans == null ? <p className="p-4 text-xs text-[rgba(0,0,0,0.5)]">Reading failed runs...</p>
          : patterns.length === 0 ? <Empty icon="mdi:check-circle-outline" title="No failure patterns" body="None of this agent's runs failed in this window." />
          : (
            <table className="w-full text-xs">
              <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Pattern</Th><Th right>Runs</Th><Th right>Failures</Th><Th right>Last seen</Th></tr></thead>
              <tbody>
                {patterns.map(p => (
                  <tr key={p.key} className="border-b border-[rgba(0,0,0,0.05)]">
                    <td className="px-4 py-3">
                      <p className="font-medium"><span className="inline-block w-1.5 h-1.5 rounded-full bg-red-500 mr-2 align-middle" />{p.errorType} · <span className="font-mono">{p.step}</span></p>
                      {p.sampleMessage && <p className="mt-0.5 text-[rgba(0,0,0,0.5)] truncate max-w-[640px]">{p.sampleMessage}</p>}
                    </td>
                    <td className="px-4 py-3 text-right tabular-nums">{p.runs}</td>
                    <td className="px-4 py-3 text-right tabular-nums">{p.failures}</td>
                    <td className="px-4 py-3 text-right">{fmtAgo(p.lastSeen)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
      </Card>
    </div>
  );
};

export default KytteWorkflows;
