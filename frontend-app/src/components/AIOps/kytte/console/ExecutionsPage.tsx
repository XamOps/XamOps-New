import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { fetchTraceSpans, useKytteUpstream, type KytteSpan, type KytteTrace } from '../../../../hooks/useKytte';
import {
  agentOf, frameworkOf, inWindow, isCompleted, isFlagged, parseTs, percentile, runtimeErrors, summarizeExecutions, traceCost, traceTokens, type TimeWindow,
} from '../kytteMetrics';
import { fmtCost, fmtDateTime, fmtDuration, fmtTokens, readableText, shortId } from '../shared';
import { HOURS, useKytteData } from './data';
import {
  Ago, BASE, C, EmptyState, Field, FilterBar, FilterSelect, FrameworkIcon, KpiRow, Loading, PageHeader, Panel, Pill, RangeSelect,
  SearchField, SubTabs, TableHead, Th, rowClass,
} from './ui';

const PAGE = 50;

const COMPLETION = [{ key: 'any', label: 'Any completion' }, { key: 'completed', label: 'Completed' }, { key: 'failed', label: 'Failed' }];
const RUNTIME = [{ key: 'any', label: 'Any runtime' }, { key: 'clean', label: 'Clean' }, { key: 'errors', label: 'Had errors' }];
const QUALITY = [{ key: 'any', label: 'Any quality' }, { key: 'passed', label: 'Passed' }, { key: 'flagged', label: 'Flagged' }, { key: 'unchecked', label: 'Not checked' }];

const checked = (t: KytteTrace) => (t.agg_evaluated_spans ?? 0) > 0 || isFlagged(t);

export const QualityCell: React.FC<{ t: KytteTrace }> = ({ t }) => {
  if (isFlagged(t)) return <Pill tone="red">{t.agg_judge_finding_count ?? 1} Flagged</Pill>;
  if (checked(t)) return <span className="inline-flex flex-col items-center"><Pill>Passed</Pill><span className={`text-[10px] ${C.muted}`}>{t.agg_evaluated_spans} spans checked</span></span>;
  return <Pill>Not checked</Pill>;
};

/** Executions: every run, with whether it finished, broke, and held up. */
export const ExecutionsPage: React.FC = () => {
  const { traces } = useKytteData();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const [range, setRange] = useState<TimeWindow>('7d');
  const [q, setQ] = useState(params.get('q') ?? '');
  const [completion, setCompletion] = useState('any');
  const [runtime, setRuntime] = useState('any');
  const [quality, setQuality] = useState('any');
  const [framework, setFramework] = useState('any');
  const [limit, setLimit] = useState(PAGE);
  const coverage = useKytteUpstream<{ checked_pct?: number; steps_checked?: number }>('/v2/evaluations/coverage', { window_hours: HOURS[range], limit: 6 });

  const windowed = useMemo(() => inWindow(traces, range).sort((a, b) => (parseTs(b.start_time) ?? 0) - (parseTs(a.start_time) ?? 0)), [traces, range]);
  const s = summarizeExecutions(windowed);
  const frameworks = [...new Set(windowed.map(frameworkOf))].filter(f => f !== '-');
  const ql = q.trim().toLowerCase();
  const visible = windowed.filter(t =>
    (!ql || `${t.user_question ?? ''} ${t.name} ${agentOf(t)} ${t.id}`.toLowerCase().includes(ql))
    && (completion === 'any' || (completion === 'completed') === isCompleted(t))
    && (runtime === 'any' || (runtime === 'clean') === (runtimeErrors(t) === 0))
    && (quality === 'any' || (quality === 'flagged' ? isFlagged(t) : quality === 'passed' ? checked(t) && !isFlagged(t) : !checked(t)))
    && (framework === 'any' || frameworkOf(t) === framework));
  const durations = windowed.map(t => t.duration_ns).filter((d): d is number => d != null);
  const slow = percentile(durations, 90);
  const checkedRuns = windowed.filter(checked).length;
  const coveragePct = coverage.data?.checked_pct ?? (windowed.length ? (checkedRuns / windowed.length) * 100 : 0);

  return (
    <>
      <PageHeader crumbs={[{ label: 'Executions', icon: 'lucide:activity' }]} title="Executions"
        subtitle="Completion - did the run finish. Runtime errors - did anything break while it ran. Quality - did the work hold up."
        actions={<RangeSelect value={range} onChange={v => { setRange(v as TimeWindow); setLimit(PAGE); }} />} />
      <div className="p-6">
        <Panel className="overflow-hidden">
          <div className="p-4 pb-0">
            <KpiRow items={[
              { label: 'Executions', value: s.executions, hint: rangeHint(range) },
              { label: 'Faced an issue', value: s.facedIssue, hint: `${s.executions ? Math.round((s.facedIssue / s.executions) * 100) : 0}% of runs` },
              { label: 'Completion rate', value: `${s.completionRate.toFixed(1)}%`, hint: 'the run finished' },
              { label: 'Error-free rate', value: `${s.errorFreeRate.toFixed(1)}%`, hint: 'nothing broke while it ran' },
              { label: 'Coverage', value: `${coveragePct.toFixed(1)}%`, hint: `${checkedRuns} runs checked` },
              { label: 'Total cost', value: fmtCost(s.totalCost, 2), hint: 'across these runs' },
            ]} />
          </div>
          <FilterBar count={`${visible.length} execution${visible.length === 1 ? '' : 's'}`}>
            <SearchField value={q} onChange={setQ} placeholder="Search and filter executions" />
            <FilterSelect label="Completion" value={completion} onChange={setCompletion} options={COMPLETION} />
            <FilterSelect label="Runtime" value={runtime} onChange={setRuntime} options={RUNTIME} />
            <FilterSelect label="Quality" value={quality} onChange={setQuality} options={QUALITY} />
            <FilterSelect label="Framework" value={framework} onChange={setFramework} options={[{ key: 'any', label: 'Any framework' }, ...frameworks.map(f => ({ key: f, label: f }))]} />
          </FilterBar>
          {visible.length === 0 ? <EmptyState title="No executions match" body="Change the filters or the time range." /> : (
            <>
              <table className="w-full text-[13px]">
                <TableHead>
                  <Th>Execution</Th><Th className="text-center">Completion</Th><Th className="text-center">Runtime errors</Th><Th className="text-center">Quality</Th>
                  <Th right>Turns</Th><Th right>Duration</Th><Th right>Cost</Th><Th right>Started</Th>
                </TableHead>
                <tbody>
                  {visible.slice(0, limit).map(t => (
                    <tr key={t.id} className={rowClass} onClick={() => navigate(`${BASE}/executions/${encodeURIComponent(t.id)}`)}>
                      <td className="px-3 py-2.5 max-w-[460px]">
                        <div className="flex items-start gap-2"><FrameworkIcon framework={frameworkOf(t)} />
                          <div className="min-w-0"><p className={`font-medium ${C.strong} truncate`}>{t.user_question || t.name}</p>
                            <p className={`text-[11px] ${C.muted}`}>{t.name} <span className="font-mono">{shortId(t.id)}</span></p></div>
                        </div>
                      </td>
                      <td className="px-3 py-2.5 text-center">
                        <span className="inline-flex flex-col items-center">{isCompleted(t) ? <Pill tone="green">Completed</Pill> : <Pill tone="red">Failed</Pill>}
                          {t.agg_span_count != null && <span className={`text-[10px] ${C.muted}`}>{t.agg_span_count} spans</span>}</span>
                      </td>
                      <td className="px-3 py-2.5 text-center">{runtimeErrors(t) > 0 ? <Pill tone="red">{runtimeErrors(t)} errors</Pill> : <Pill>Clean</Pill>}</td>
                      <td className="px-3 py-2.5 text-center"><QualityCell t={t} /></td>
                      <td className={`px-3 py-2.5 text-right ${C.muted}`}>-</td>
                      <td className={`px-3 py-2.5 text-right font-mono ${slow != null && t.duration_ns != null && t.duration_ns >= slow && durations.length > 4 ? 'text-[#B91C1C]' : ''}`}>{fmtDuration(t.duration_ns)}</td>
                      <td className="px-3 py-2.5 text-right font-mono">{fmtCost(traceCost(t), traceCost(t) != null && traceCost(t)! < 0.01 ? 4 : 3)}</td>
                      <td className="px-3 py-2.5 text-right"><Ago at={t.start_time} /></td>
                    </tr>
                  ))}
                </tbody>
              </table>
              {visible.length > limit && (
                <div className={`border-t ${C.border} py-2.5 text-center`}>
                  <button onClick={() => setLimit(l => l + PAGE)} className={`text-[12px] font-medium ${C.brand}`}>Show {Math.min(PAGE, visible.length - limit)} more</button>
                </div>
              )}
            </>
          )}
        </Panel>
      </div>
    </>
  );
};

const rangeHint = (r: TimeWindow) => ({ '24h': 'Last 24 hours', '7d': 'Last 7 days', '30d': 'Last 30 days', '60d': 'Last 60 days', all: 'All time' }[r]);

/* ------------------------------------------------------------------ detail */

const TYPE_ICON: Record<string, string> = { llm: 'lucide:sparkles', tool: 'lucide:wrench', workflow: 'lucide:workflow', agent: 'lucide:bot', chain: 'lucide:link' };
const spanCost = (s: KytteSpan) => s.calculated_total_cost ?? s.total_cost ?? null;

interface Ordered { span: KytteSpan; depth: number }

const orderSpans = (spans: KytteSpan[]): Ordered[] => {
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
};

export const ExecutionDetail: React.FC = () => {
  const { id = '' } = useParams();
  const { traces } = useKytteData();
  const trace = traces.find(t => t.id === id);
  const [spans, setSpans] = useState<KytteSpan[] | null>(null);
  const [error, setError] = useState(false);
  const [tab, setTab] = useState('timeline');
  const [typeF, setTypeF] = useState<string | null>(null);
  const [selectedId, setSelectedId] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    setSpans(null);
    setError(false);
    fetchTraceSpans(id)
      .then(s => {
        if (!live) return;
        setSpans(s);
        const longestLlm = [...s].filter(x => x.type === 'llm').sort((a, b) => (b.duration_ns ?? 0) - (a.duration_ns ?? 0))[0];
        setSelectedId((longestLlm ?? s[0])?.id ?? null);
      })
      .catch(() => { if (live) setError(true); });
    return () => { live = false; };
  }, [id]);

  const ordered = useMemo(() => (spans ? orderSpans(spans) : []), [spans]);
  const selected = spans?.find(s => s.id === selectedId) ?? null;
  const title = trace?.name ?? 'Execution';
  const failedSteps = (spans ?? []).filter(s => s.status === 'error').length;

  return (
    <div className="flex h-full min-h-[calc(100vh-64px)]">
      <div className="flex-1 min-w-0 flex flex-col">
        <div className={`flex items-center justify-between gap-3 px-4 h-11 border-b ${C.border}`}>
          <nav className="flex items-center gap-1.5 text-[13px] min-w-0">
            <Link to={BASE} className={`${C.brand} hover:underline`}>Dashboard</Link>
            <Icon icon="lucide:chevron-right" width={13} className={C.quiet} />
            <Link to={`${BASE}/executions`} className={`${C.brand} hover:underline`}>Executions</Link>
            <Icon icon="lucide:chevron-right" width={13} className={C.quiet} />
            <span className={`font-medium ${C.strong} truncate`}>{title}</span>
            {trace && <span className="ml-1 flex gap-1">
              {isCompleted(trace) ? <Pill tone="green">Completed</Pill> : <Pill tone="red">Failed</Pill>}
              {runtimeErrors(trace) > 0 ? <Pill tone="red">{runtimeErrors(trace)} errors</Pill> : <Pill>Clean</Pill>}
              <QualityCell t={trace} />
            </span>}
          </nav>
          {trace && <span className={`font-mono text-[12px] ${C.text} whitespace-nowrap`}>
            {fmtDuration(trace.duration_ns)} · {spans?.length ?? trace.agg_span_count ?? '-'} spans · {fmtTokens(traceTokens(trace))} tokens · {fmtCost(traceCost(trace), 4)}
          </span>}
        </div>
        <SubTabs className="px-4" value={tab} onChange={setTab} tabs={[{ key: 'timeline', label: 'Timeline' }, { key: 'flow', label: 'Flow View' }, { key: 'summary', label: 'Agent Summary' }]} />
        {error ? <EmptyState icon="lucide:circle-alert" title="Could not load this run's steps" /> : spans == null ? <Loading label="Loading steps..." /> : (
          <div className="flex-1 overflow-auto">
            {tab === 'timeline' && <Timeline ordered={ordered} typeF={typeF} setTypeF={setTypeF} failedSteps={failedSteps} selectedId={selectedId} onSelect={setSelectedId} trace={trace} />}
            {tab === 'flow' && <FlowView ordered={ordered} trace={trace} onSelect={setSelectedId} selectedId={selectedId} />}
            {tab === 'summary' && <AgentSummary spans={spans} trace={trace} />}
          </div>
        )}
      </div>
      <aside className={`w-[328px] shrink-0 border-l ${C.border} bg-white/50 overflow-auto`} aria-label="Span details">
        <p className={`px-4 h-11 flex items-center text-[13px] font-medium ${C.strong} border-b ${C.border}`}>Span Details</p>
        {selected ? <SpanDetails span={selected} /> : <EmptyState title="Select a span" />}
      </aside>
    </div>
  );
};

const Timeline: React.FC<{ ordered: Ordered[]; typeF: string | null; setTypeF: (t: string | null) => void; failedSteps: number; selectedId: string | null; onSelect: (id: string) => void; trace?: KytteTrace }> = ({ ordered, typeF, setTypeF, failedSteps, selectedId, onSelect, trace }) => {
  const t0 = Math.min(...ordered.map(o => parseTs(o.span.start_time) ?? Infinity));
  const tEnd = Math.max(...ordered.map(o => (parseTs(o.span.start_time) ?? 0) + (o.span.duration_ns ?? 0) / 1e6));
  const total = Math.max(1, tEnd - t0);
  const types = [...new Set(ordered.map(o => o.span.type))];
  const visible = ordered.filter(o => !typeF || (typeF === 'failed' ? o.span.status === 'error' : o.span.type === typeF));
  const ticks = [0, 0.25, 0.5, 0.75, 1];
  const maxDur = Math.max(1, ...ordered.map(o => o.span.duration_ns ?? 0));
  return (
    <div className="text-[12px]">
      <div className={`flex items-center gap-1.5 px-4 py-2 border-b ${C.border}`}>
        <span className={C.muted}>Filter:</span>
        {types.map(ty => <Chip key={ty} on={typeF === ty} onClick={() => setTypeF(typeF === ty ? null : ty)}>{ty}</Chip>)}
        <Chip on={typeF === 'failed'} onClick={() => setTypeF(typeF === 'failed' ? null : 'failed')}>Failed steps {failedSteps}</Chip>
        {trace && <Chip on={false} onClick={() => undefined}>Flagged steps {trace.agg_judge_finding_count ?? 0}</Chip>}
      </div>
      <table className="w-full">
        <thead className={`${C.surface} border-b ${C.border}`}><tr>
          <th className={`px-4 py-1.5 text-left font-medium ${C.muted} w-[220px]`}>Span</th>
          <th className={`px-2 py-1.5 font-mono font-normal ${C.muted}`}><span className="flex justify-between">{ticks.map(f => <span key={f}>{((total * f) / 1000).toFixed(2)}s</span>)}</span></th>
          <th className={`px-3 py-1.5 text-right font-medium ${C.muted}`}>Duration</th>
          <th className={`px-3 py-1.5 text-right font-medium ${C.muted}`}>Tokens</th>
          <th className={`px-3 py-1.5 text-right font-medium ${C.muted}`}>Cost</th>
        </tr></thead>
        <tbody>
          {visible.map(({ span: s, depth }) => {
            const start = (((parseTs(s.start_time) ?? t0) - t0) / total) * 100;
            const width = Math.max(0.6, ((s.duration_ns ?? 0) / 1e6 / total) * 100);
            const err = s.status === 'error';
            const shade = 0.35 + 0.65 * ((s.duration_ns ?? 0) / maxDur);
            return (
              <tr key={s.id} onClick={() => onSelect(s.id)} className={`border-b border-[#F1EFEB] cursor-pointer ${selectedId === s.id ? 'bg-[#EEF3FD]' : 'hover:bg-[#F7F6F2]'}`}>
                <td className="px-4 py-1.5 whitespace-nowrap" style={{ paddingLeft: 16 + depth * 14 }}>
                  <Icon icon={err ? 'lucide:circle-alert' : TYPE_ICON[s.type] ?? 'lucide:dot'} width={12} className={`inline mr-1.5 ${err ? 'text-[#DC2626]' : C.muted}`} />
                  <span className={err ? 'text-[#B91C1C] font-medium' : C.text}>{s.name}</span>
                </td>
                <td className="px-2 py-1.5 min-w-[260px]">
                  <div className="relative h-2">
                    <div className={`absolute top-0 h-2 rounded-full ${err ? 'bg-[#EF4444]' : 'bg-[#2563EB]'}`} style={{ left: `${start}%`, width: `${Math.min(width, 100 - start)}%`, opacity: err ? 1 : shade }} />
                  </div>
                </td>
                <td className="px-3 py-1.5 text-right font-mono">{fmtDuration(s.duration_ns)}</td>
                <td className="px-3 py-1.5 text-right font-mono">{s.total_tokens ? fmtTokens(s.total_tokens) : ''}</td>
                <td className="px-3 py-1.5 text-right font-mono">{spanCost(s) ? fmtCost(spanCost(s), 4) : ''}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
      <div className={`flex items-center justify-between px-4 py-2 border-t ${C.border} ${C.muted}`}>
        <span>Total: {ordered.length} spans</span>
        <span className="flex items-center gap-3"><span className="inline-flex items-center gap-1"><span className="w-4 h-1.5 rounded-full bg-[#2563EB]" />longer = darker</span><span className="inline-flex items-center gap-1"><span className="w-1.5 h-1.5 rounded-full bg-[#EF4444]" />error</span></span>
        {trace && <span className="font-mono">{fmtDuration(trace.duration_ns)} · {fmtTokens(traceTokens(trace))} tokens · {fmtCost(traceCost(trace), 4)}</span>}
      </div>
    </div>
  );
};

const Chip: React.FC<{ on: boolean; onClick: () => void; children: React.ReactNode }> = ({ on, onClick, children }) => (
  <button onClick={onClick} className={`px-1.5 py-0.5 rounded text-[11px] border ${on ? 'bg-[#23211F] text-white border-transparent' : `${C.border} bg-white ${C.muted}`}`}>{children}</button>
);

const FlowCard: React.FC<{ icon: string; title: string; sub?: string; body?: string; on?: boolean; err?: boolean; onClick?: () => void }> = ({ icon, title, sub, body, on, err, onClick }) => (
  <button onClick={onClick} className={`w-[200px] text-left rounded-lg border bg-white px-3 py-2 shadow-sm ${on ? 'border-[#1D62D7]' : err ? 'border-[#FCA5A5]' : C.border}`}>
    <p className={`flex items-center gap-1.5 text-[13px] font-semibold ${err ? 'text-[#B91C1C]' : C.strong} truncate`}><Icon icon={icon} width={13} className={C.muted} />{title}</p>
    {sub && <p className={`mt-0.5 font-mono text-[10px] uppercase ${C.muted}`}>{sub}</p>}
    {body && <p className={`mt-1 text-[11px] ${C.text} line-clamp-3`}>{body}</p>}
  </button>
);

/** Start, the run, each step it took, and the answer, left to right. */
const FlowView: React.FC<{ ordered: Ordered[]; trace?: KytteTrace; onSelect: (id: string) => void; selectedId: string | null }> = ({ ordered, trace, onSelect, selectedId }) => {
  const root = ordered.find(o => o.depth === 0)?.span;
  const steps = ordered.filter(o => o.depth > 0).map(o => o.span);
  const lastLlm = [...steps].reverse().find(s => s.type === 'llm');
  return (
    <div className="min-h-[460px] flex items-center gap-4 p-8 overflow-auto bg-[radial-gradient(circle,#ECEAE5_1px,transparent_1px)] [background-size:16px_16px]">
      <FlowCard icon="lucide:play" title="Start" body={trace?.user_question ?? undefined} />
      <span className="w-8 border-t border-dashed border-[#A8A29E]" />
      {root && <FlowCard icon={TYPE_ICON[root.type] ?? 'lucide:workflow'} title={root.name} sub={`${root.type} ${fmtDuration(root.duration_ns)}`} on={selectedId === root.id} onClick={() => onSelect(root.id)} />}
      <span className="w-8 border-t border-dashed border-[#A8A29E]" />
      <div className="flex flex-col gap-2">
        {steps.map(s => <FlowCard key={s.id} icon={TYPE_ICON[s.type] ?? 'lucide:dot'} title={s.name} sub={`${s.type} ${fmtDuration(s.duration_ns)}${s.total_tokens ? ` · ${fmtTokens(s.total_tokens)}` : ''}`} on={selectedId === s.id} err={s.status === 'error'} onClick={() => onSelect(s.id)} />)}
      </div>
      <span className="w-8 border-t border-dashed border-[#A8A29E]" />
      <FlowCard icon="lucide:circle-check" title="Answer" body={lastLlm ? readableText(lastLlm.output).slice(0, 160) : undefined} />
    </div>
  );
};

const AgentSummary: React.FC<{ spans: KytteSpan[]; trace?: KytteTrace }> = ({ spans, trace }) => {
  const llm = spans.filter(s => s.type === 'llm');
  const tools = spans.filter(s => s.type === 'tool');
  const tokensIn = llm.reduce((a, s) => a + (s.prompt_tokens ?? 0), 0);
  const tokensOut = llm.reduce((a, s) => a + (s.completion_tokens ?? 0), 0);
  const model = llm.find(s => s.model)?.model;
  const answer = [...llm].reverse().find(s => s.output != null)?.output;
  return (
    <div className="max-w-[720px] mx-auto p-6 space-y-3 text-[13px]">
      <Panel className="p-4">
        <p className={`flex items-center gap-2 text-[11px] font-semibold uppercase tracking-wider ${C.muted}`}>Run {trace && (isCompleted(trace) ? <Pill tone="green">Answered</Pill> : <Pill tone="red">Failed</Pill>)}</p>
        <p className={`mt-2 flex gap-4 text-[12px] ${C.text}`}>
          <span><Icon icon="lucide:sparkles" width={12} className="inline mr-1" />{llm.length} LLM calls</span>
          <span><Icon icon="lucide:wrench" width={12} className="inline mr-1" />{tools.length} tool calls</span>
          <span>{fmtTokens(tokensIn)} in · {fmtTokens(tokensOut)} out</span>
        </p>
        {model && <p className={`mt-1 text-[12px] ${C.muted}`}>Model <span className={`font-mono ${C.text}`}>{model}</span></p>}
        {trace && <div className="mt-3 grid grid-cols-3 gap-3 text-[11px]">
          <div><p className={`uppercase tracking-wider ${C.muted}`}>Framework</p><p className={C.strong}>{frameworkOf(trace)}</p></div>
          <div><p className={`uppercase tracking-wider ${C.muted}`}>Agent</p><p className={C.strong}>{agentOf(trace)}</p></div>
          <div><p className={`uppercase tracking-wider ${C.muted}`}>SDK</p><p className={C.strong}>{trace.metadata?.sdk_version ?? '-'}</p></div>
        </div>}
      </Panel>
      {trace?.user_question && <Panel className="p-4"><p className={`text-[11px] font-semibold uppercase tracking-wider ${C.muted} mb-2`}>User input</p><p>{trace.user_question}</p></Panel>}
      {answer != null && <Panel className="p-4"><p className={`text-[11px] font-semibold uppercase tracking-wider ${C.muted} mb-2`}>Agent response</p><pre className="whitespace-pre-wrap font-sans">{readableText(answer)}</pre></Panel>}
      {trace?.error_message && <Panel className="p-4 border-[#FECACA]"><p className="text-[#B91C1C] font-medium">{trace.error_type ?? 'Error'}</p><p className="mt-1">{trace.error_message}</p></Panel>}
    </div>
  );
};

const Payload: React.FC<{ label: string; value: unknown; tone: string }> = ({ label, value, tone }) => {
  const [raw, setRaw] = useState(false);
  const [more, setMore] = useState(false);
  const text = raw ? JSON.stringify(value, null, 2) : readableText(value);
  if (!text) return null;
  const long = text.length > 900;
  return (
    <div className={`border-t ${C.border} px-4 py-3`}>
      <div className="flex items-center justify-between mb-2">
        <p className={`flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-wider ${C.muted}`}><span className={`w-1.5 h-1.5 rounded-full ${tone}`} />{label}</p>
        <div className="flex items-center gap-2 text-[11px]">
          <span className={`inline-flex rounded border ${C.border} overflow-hidden`}>
            <button onClick={() => setRaw(false)} className={`px-1.5 py-0.5 ${!raw ? 'bg-[#F3F2EE] font-medium' : ''}`}>Readable</button>
            <button onClick={() => setRaw(true)} className={`px-1.5 py-0.5 ${raw ? 'bg-[#F3F2EE] font-medium' : ''}`}>Raw</button>
          </span>
          <button onClick={() => void navigator.clipboard?.writeText(text)} className={`${C.muted} hover:text-[#23211F]`}><Icon icon="lucide:copy" width={11} className="inline" /> Copy</button>
        </div>
      </div>
      <pre className={`whitespace-pre-wrap break-words font-mono text-[11px] leading-relaxed ${C.text}`}>{long && !more ? `${text.slice(0, 900)}…` : text}</pre>
      {long && <button onClick={() => setMore(m => !m)} className={`mt-1 text-[11px] ${C.brand}`}>{more ? 'Show less' : 'Show more'}</button>}
    </div>
  );
};

const SpanDetails: React.FC<{ span: KytteSpan }> = ({ span }) => {
  const showTokens = span.type === 'llm' || (span.total_tokens ?? 0) > 0;
  return (
    <div>
      <div className="px-4 py-3">
        <p className={`flex items-center gap-1.5 text-[11px] uppercase ${C.muted}`}>
          <Icon icon={TYPE_ICON[span.type] ?? 'lucide:dot'} width={11} />{span.type}{span.model && <span className="font-mono normal-case">· {span.model}</span>}
        </p>
        <p className={`mt-0.5 text-[15px] font-semibold ${C.strong} break-all`}>{span.name}</p>
        <dl className="mt-2">
          <Field label="Duration">{fmtDuration(span.duration_ns)}</Field>
          <Field label="Started">{fmtDateTime(span.start_time)}</Field>
          {showTokens && span.prompt_tokens != null && <Field label="Prompt">{span.prompt_tokens.toLocaleString()} tokens</Field>}
          {showTokens && span.completion_tokens != null && <Field label="Completion">{span.completion_tokens.toLocaleString()} tokens</Field>}
          {showTokens && span.total_tokens != null && <Field label="Total tokens">{span.total_tokens.toLocaleString()}</Field>}
          {spanCost(span) != null && <Field label="Total cost">{fmtCost(spanCost(span), 4)}</Field>}
        </dl>
        {span.status === 'error' && (
          <div className="mt-2 p-2.5 rounded-md bg-[#FEF2F2] border border-[#FECACA] text-[12px] text-[#991B1B]">
            <p className="font-medium">{span.error_type ?? 'Error'}</p>
            {span.error && <p className="mt-0.5 break-words">{span.error}</p>}
          </div>
        )}
      </div>
      <Payload label="Input" value={span.input} tone="bg-[#3B82F6]" />
      <Payload label="Output" value={span.output} tone="bg-[#10B981]" />
    </div>
  );
};
