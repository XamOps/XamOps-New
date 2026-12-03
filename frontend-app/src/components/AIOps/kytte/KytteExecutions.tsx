import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import type { KytteSpan, KytteTrace } from '../../../hooks/useKytte';
import { fetchTraceSpans } from '../../../hooks/useKytte';
import { agentOf, frameworkOf, isCompleted, isFlagged, parseTs, runtimeErrors, summarizeExecutions, traceCost, traceTokens } from './kytteMetrics';
import { BackLink, Badge, Card, Empty, KpiStrip, SearchBox, Select, Th, fmtAgo, fmtCost, fmtDateTime, fmtDuration, fmtPct, fmtTokens, readableText, shortId } from './shared';

const PAGE = 25;

/** Every run, with completion, runtime errors and quality. Mirrors Kytte's Executions page. */
export const KytteExecutionsList: React.FC<{ traces: KytteTrace[]; onOpen: (id: string) => void }> = ({ traces, onOpen }) => {
  const [query, setQuery] = useState('');
  const [completion, setCompletion] = useState('any');
  const [runtime, setRuntime] = useState('any');
  const [quality, setQuality] = useState('any');
  const [agent, setAgent] = useState('any');
  const [page, setPage] = useState(0);

  const s = useMemo(() => summarizeExecutions(traces), [traces]);
  const agents = useMemo(() => [...new Set(traces.map(agentOf))].sort(), [traces]);
  const rows = useMemo(() => {
    const q = query.toLowerCase();
    return [...traces]
      .filter(t => !q || (t.user_question ?? '').toLowerCase().includes(q) || t.id.includes(q) || agentOf(t).toLowerCase().includes(q))
      .filter(t => completion === 'any' || (completion === 'completed') === isCompleted(t))
      .filter(t => runtime === 'any' || (runtime === 'clean') === (runtimeErrors(t) === 0))
      .filter(t => quality === 'any' || (quality === 'flagged') === isFlagged(t))
      .filter(t => agent === 'any' || agentOf(t) === agent)
      .sort((a, b) => (parseTs(b.start_time) ?? 0) - (parseTs(a.start_time) ?? 0));
  }, [traces, query, completion, runtime, quality, agent]);
  useEffect(() => setPage(0), [query, completion, runtime, quality, agent, traces]);
  const pageRows = rows.slice(page * PAGE, page * PAGE + PAGE);
  const pages = Math.max(1, Math.ceil(rows.length / PAGE));

  return (
    <div className="space-y-4">
      <KpiStrip items={[
        { label: 'Executions', value: s.executions },
        { label: 'Faced an issue', value: s.facedIssue, hint: `${fmtPct(s.executions ? (s.facedIssue / s.executions) * 100 : 0)} of runs`, accent: s.facedIssue ? 'text-amber-600' : undefined },
        { label: 'Completion rate', value: fmtPct(s.completionRate), hint: 'the run finished' },
        { label: 'Error-free rate', value: fmtPct(s.errorFreeRate), hint: 'nothing broke while it ran' },
        { label: 'Avg duration', value: fmtDuration(s.avgDurationNs), hint: `p95 ${fmtDuration(s.p95DurationNs)}` },
        { label: 'Total cost', value: fmtCost(s.totalCost), hint: `${fmtTokens(s.totalTokens)} tokens` },
      ]} />
      <Card>
        <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex flex-wrap items-end gap-3">
          <SearchBox value={query} onChange={setQuery} placeholder="Search questions, agents or run ids..." />
          <Select label="Completion" value={completion} onChange={setCompletion} options={[{ key: 'any', label: 'Any completion' }, { key: 'completed', label: 'Completed' }, { key: 'failed', label: 'Failed' }]} />
          <Select label="Runtime" value={runtime} onChange={setRuntime} options={[{ key: 'any', label: 'Any runtime' }, { key: 'clean', label: 'Clean' }, { key: 'errors', label: 'Had errors' }]} />
          <Select label="Quality" value={quality} onChange={setQuality} options={[{ key: 'any', label: 'Any quality' }, { key: 'passed', label: 'Passed' }, { key: 'flagged', label: 'Flagged' }]} />
          <Select label="Agent" value={agent} onChange={setAgent} options={[{ key: 'any', label: 'Any agent' }, ...agents.map(a => ({ key: a, label: a }))]} />
        </div>
        {rows.length === 0 ? <Empty title="No executions match" body="Change the filters or the time window." /> : (
          <>
            <div className="overflow-x-auto">
              <table className="w-full text-xs">
                <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Execution</Th><Th>Completion</Th><Th>Runtime errors</Th><Th>Quality</Th><Th right>Duration</Th><Th right>Tokens</Th><Th right>Cost</Th><Th right>Started</Th></tr></thead>
                <tbody>
                  {pageRows.map(t => {
                    const errs = runtimeErrors(t);
                    return (
                      <tr key={t.id} onClick={() => onOpen(t.id)} className="border-b border-[rgba(0,0,0,0.05)] hover:bg-[rgba(0,0,0,0.02)] cursor-pointer">
                        <td className="px-4 py-2.5 max-w-[420px]">
                          <p className="font-medium text-blue-700 truncate">{t.user_question || t.name}</p>
                          <p className="text-[rgba(0,0,0,0.5)]">{agentOf(t)} · <span className="font-mono">{shortId(t.id)}</span></p>
                        </td>
                        <td className="px-4 py-2.5">
                          <Badge tone={isCompleted(t) ? 'green' : 'red'}>{isCompleted(t) ? 'Completed' : 'Failed'}</Badge>
                          <p className="mt-0.5 text-[10px] text-[rgba(0,0,0,0.45)]">{t.agg_span_count ?? '-'} spans</p>
                        </td>
                        <td className="px-4 py-2.5">{errs === 0 ? <Badge tone="gray">Clean</Badge> : <Badge tone="red">{errs} error{errs === 1 ? '' : 's'}</Badge>}</td>
                        <td className="px-4 py-2.5">{isFlagged(t) ? <Badge tone="amber">Flagged</Badge> : <Badge tone="green">Passed</Badge>}</td>
                        <td className="px-4 py-2.5 text-right tabular-nums">{fmtDuration(t.duration_ns)}</td>
                        <td className="px-4 py-2.5 text-right tabular-nums">{fmtTokens(traceTokens(t))}</td>
                        <td className="px-4 py-2.5 text-right tabular-nums">{fmtCost(traceCost(t))}</td>
                        <td className="px-4 py-2.5 text-right whitespace-nowrap" title={fmtDateTime(t.start_time)}>{fmtAgo(t.start_time)}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
            <div className="px-4 py-2.5 flex items-center justify-between text-xs text-[rgba(0,0,0,0.5)]">
              <span>{rows.length} execution{rows.length === 1 ? '' : 's'}</span>
              {pages > 1 && (
                <span className="flex items-center gap-2">
                  <button disabled={page === 0} onClick={() => setPage(p => p - 1)} className="px-2 py-1 border rounded disabled:opacity-40">Prev</button>
                  {page + 1} / {pages}
                  <button disabled={page >= pages - 1} onClick={() => setPage(p => p + 1)} className="px-2 py-1 border rounded disabled:opacity-40">Next</button>
                </span>
              )}
            </div>
          </>
        )}
      </Card>
    </div>
  );
};

const TYPE_ICON: Record<string, string> = { workflow: 'mdi:sitemap-outline', llm: 'mdi:creation-outline', tool: 'mdi:wrench-outline', agent: 'mdi:robot-outline' };
const spanCost = (s: KytteSpan) => s.total_cost ?? s.calculated_total_cost ?? null;

/** One run's steps on a timeline, with the selected step's details. Mirrors Kytte's execution page. */
export const KytteExecutionDetail: React.FC<{ trace: KytteTrace | undefined; traceId: string; onBack: () => void }> = ({ trace, traceId, onBack }) => {
  const [spans, setSpans] = useState<KytteSpan[] | null>(null);
  const [error, setError] = useState(false);
  const [typeFilter, setTypeFilter] = useState<string>('all');
  const [selectedId, setSelectedId] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    setSpans(null);
    setError(false);
    fetchTraceSpans(traceId)
      .then(items => { if (live) { setSpans(items); setSelectedId(items[0]?.id ?? null); } })
      .catch(() => { if (live) setError(true); });
    return () => { live = false; };
  }, [traceId]);

  const ordered = useMemo(() => {
    if (!spans) return [];
    const depth = new Map<string, number>();
    const byId = new Map(spans.map(s => [s.id, s]));
    const depthOf = (s: KytteSpan, guard = 0): number => {
      if (depth.has(s.id)) return depth.get(s.id)!;
      const parent = s.parent_id ? byId.get(s.parent_id) : undefined;
      const d = parent && parent.id !== s.id && guard < 50 ? depthOf(parent, guard + 1) + 1 : 0;
      depth.set(s.id, d);
      return d;
    };
    return [...spans]
      .sort((a, b) => (parseTs(a.start_time) ?? 0) - (parseTs(b.start_time) ?? 0) || depthOf(a) - depthOf(b))
      .map(s => ({ span: s, depth: depthOf(s) }));
  }, [spans]);

  const t0 = Math.min(...ordered.map(o => parseTs(o.span.start_time) ?? Infinity));
  const tEnd = Math.max(...ordered.map(o => (parseTs(o.span.start_time) ?? 0) + (o.span.duration_ns ?? 0) / 1e6));
  const total = Math.max(1, tEnd - t0);
  const types = [...new Set(ordered.map(o => o.span.type))];
  const visible = ordered.filter(o => typeFilter === 'all' || o.span.type === typeFilter);
  const selected = spans?.find(s => s.id === selectedId) ?? null;

  return (
    <div className="space-y-4">
      <BackLink onClick={onBack} label="All executions" />
      <div className="flex flex-wrap items-center gap-3">
        <h2 className="text-lg font-semibold text-[rgba(0,0,0,0.88)]">{trace ? agentOf(trace) : 'Execution'}</h2>
        {trace && <Badge tone={isCompleted(trace) ? 'green' : 'red'}>{isCompleted(trace) ? 'Completed' : 'Failed'}</Badge>}
        {trace && (runtimeErrors(trace) === 0 ? <Badge tone="gray">Clean</Badge> : <Badge tone="red">{runtimeErrors(trace)} runtime errors</Badge>)}
        {trace && (isFlagged(trace) ? <Badge tone="amber">Flagged</Badge> : <Badge tone="green">Passed</Badge>)}
        <span className="ml-auto text-xs text-[rgba(0,0,0,0.55)] tabular-nums">
          {trace && <>{fmtDuration(trace.duration_ns)} · {spans?.length ?? trace.agg_span_count ?? '-'} spans · {fmtTokens(traceTokens(trace))} tokens · {fmtCost(traceCost(trace), 4)}</>}
        </span>
      </div>
      {trace?.user_question && <p className="text-sm text-[rgba(0,0,0,0.7)]">"{trace.user_question}"</p>}
      <p className="text-[11px] text-[rgba(0,0,0,0.45)] font-mono">{traceId}{trace && ` · ${frameworkOf(trace)} · started ${fmtDateTime(trace.start_time)}`}</p>

      {error ? <Card><Empty icon="mdi:alert-circle-outline" title="Could not load this run's steps" /></Card>
        : spans == null ? <Card><p className="p-4 text-xs text-[rgba(0,0,0,0.5)]">Loading steps...</p></Card>
        : (
          <div className="grid grid-cols-1 xl:grid-cols-[minmax(0,1fr)_380px] gap-4">
            <Card title="Timeline" action={
              <div className="flex gap-1">
                {['all', ...types].map(ty => (
                  <button key={ty} onClick={() => setTypeFilter(ty)}
                    className={`px-2 py-0.5 rounded text-[11px] border ${typeFilter === ty ? 'bg-[rgba(0,0,0,0.88)] text-white border-transparent' : 'border-[rgba(0,0,0,0.12)] text-[rgba(0,0,0,0.6)]'}`}>{ty}</button>
                ))}
              </div>
            }>
              <div className="overflow-x-auto">
                <table className="w-full text-xs">
                  <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Span</Th><Th>
                    <span className="flex justify-between font-normal normal-case tracking-normal"><span>0s</span><span>{(total / 2000).toFixed(1)}s</span><span>{(total / 1000).toFixed(1)}s</span></span>
                  </Th><Th right>Duration</Th><Th right>Tokens</Th></tr></thead>
                  <tbody>
                    {visible.map(({ span: s, depth }) => {
                      const start = ((parseTs(s.start_time) ?? t0) - t0) / total * 100;
                      const width = Math.max(0.6, ((s.duration_ns ?? 0) / 1e6) / total * 100);
                      const err = s.status === 'error';
                      return (
                        <tr key={s.id} onClick={() => setSelectedId(s.id)}
                          className={`border-b border-[rgba(0,0,0,0.05)] cursor-pointer ${selectedId === s.id ? 'bg-blue-50/60' : 'hover:bg-[rgba(0,0,0,0.02)]'}`}>
                          <td className="px-4 py-2 whitespace-nowrap" style={{ paddingLeft: 16 + depth * 16 }}>
                            <Icon icon={TYPE_ICON[s.type] ?? 'mdi:circle-small'} width={13} className={`inline mr-1.5 ${err ? 'text-red-600' : 'text-[rgba(0,0,0,0.45)]'}`} />
                            <span className={err ? 'text-red-700 font-medium' : ''}>{s.name}</span>
                          </td>
                          <td className="px-4 py-2 w-[45%] min-w-[220px]">
                            <div className="relative h-2.5 bg-[rgba(0,0,0,0.04)] rounded">
                              <div className={`absolute top-0 h-2.5 rounded ${err ? 'bg-red-500' : s.type === 'tool' ? 'bg-violet-500' : 'bg-blue-600'}`} style={{ left: `${start}%`, width: `${Math.min(width, 100 - start)}%` }} />
                            </div>
                          </td>
                          <td className="px-4 py-2 text-right tabular-nums">{fmtDuration(s.duration_ns)}</td>
                          <td className="px-4 py-2 text-right tabular-nums">{s.total_tokens ? fmtTokens(s.total_tokens) : '-'}</td>
                        </tr>
                      );
                    })}
                  </tbody>
                </table>
              </div>
            </Card>
            <Card title="Span details">{selected ? <SpanDetails span={selected} /> : <Empty title="Select a span" />}</Card>
          </div>
        )}
    </div>
  );
};

const Field: React.FC<{ label: string; children: React.ReactNode }> = ({ label, children }) => (
  <div className="flex justify-between gap-3 py-1"><dt className="text-[rgba(0,0,0,0.5)]">{label}</dt><dd className="text-right tabular-nums break-all">{children}</dd></div>
);

const Payload: React.FC<{ label: string; value: unknown }> = ({ label, value }) => {
  const [raw, setRaw] = useState(false);
  const [more, setMore] = useState(false);
  const text = raw ? JSON.stringify(value, null, 2) : readableText(value);
  if (!text) return null;
  const long = text.length > 1200;
  return (
    <div className="mt-3">
      <div className="flex items-center justify-between mb-1">
        <p className="text-[10px] uppercase tracking-wider font-medium text-[rgba(0,0,0,0.5)]">{label}</p>
        <div className="flex gap-2 text-[11px]">
          <button onClick={() => setRaw(r => !r)} className="text-[rgba(0,0,0,0.55)] hover:text-black">{raw ? 'Readable' : 'Raw'}</button>
          <button onClick={() => void navigator.clipboard?.writeText(text)} className="text-[rgba(0,0,0,0.55)] hover:text-black">Copy</button>
        </div>
      </div>
      <pre className="whitespace-pre-wrap break-words text-[11px] leading-relaxed bg-[rgba(0,0,0,0.03)] border border-[rgba(0,0,0,0.06)] rounded-md p-2.5 max-h-[420px] overflow-auto">
        {long && !more ? `${text.slice(0, 1200)}…` : text}
      </pre>
      {long && <button onClick={() => setMore(m => !m)} className="mt-1 text-[11px] text-blue-700">{more ? 'Show less' : 'Show more'}</button>}
    </div>
  );
};

const SpanDetails: React.FC<{ span: KytteSpan }> = ({ span }) => {
  // Tool spans carry zero token counts; only show tokens where a model actually ran.
  const showTokens = span.type === 'llm' || (span.total_tokens ?? 0) > 0;
  return (
  <div className="p-4 text-xs">
    <p className="text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.45)]">{span.type}</p>
    <p className="text-sm font-semibold text-[rgba(0,0,0,0.88)] mb-2 break-all">{span.name}</p>
    <dl className="divide-y divide-[rgba(0,0,0,0.05)]">
      <Field label="Status">{span.status === 'error' ? <Badge tone="red">error</Badge> : <Badge tone="green">{span.status}</Badge>}</Field>
      <Field label="Duration">{fmtDuration(span.duration_ns)}</Field>
      <Field label="Started">{fmtDateTime(span.start_time)}</Field>
      {span.model && <Field label="Model">{span.model}</Field>}
      {showTokens && span.prompt_tokens != null && <Field label="Prompt">{span.prompt_tokens.toLocaleString()} tokens</Field>}
      {showTokens && span.completion_tokens != null && <Field label="Completion">{span.completion_tokens.toLocaleString()} tokens</Field>}
      {showTokens && span.total_tokens != null && <Field label="Total tokens">{span.total_tokens.toLocaleString()}</Field>}
      {spanCost(span) != null && <Field label="Cost">{fmtCost(spanCost(span), 4)}</Field>}
    </dl>
    {span.status === 'error' && (
      <div className="mt-3 p-2.5 rounded-md bg-red-50 border border-red-200 text-red-800">
        <p className="font-medium">{span.error_type ?? 'Error'}</p>
        {span.error && <p className="mt-0.5 break-words">{span.error}</p>}
      </div>
    )}
    <Payload label="Input" value={span.input} />
    <Payload label="Output" value={span.output} />
  </div>
  );
};
