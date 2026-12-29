import React, { useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { useKytteUpstream, type KytteIssue } from '../../../../hooks/useKytte';
import { issueSummary } from '../kytteMetrics';
import { fmtAgo } from '../shared';
import { listOf, useKytteData } from './data';
import {
  Ago, BASE, C, CardTitle, EmptyState, Field, FilterBar, FilterSelect, KpiRow, Loading, PageHeader, Panel, Pill, SearchField, TableHead, Th,
} from './ui';

/* ------------------------------------------------------------------ Kytte fix shapes (API reference v0.4.44 and the console's reads) */

interface Step { verb: string; params?: Record<string, unknown>; reason?: string }
interface Action { id: string; name: string; problem_type?: string | null; steps?: Step[]; confidence?: number; status?: string; severity?: string; sandbox_passed?: number; sandbox_total?: number; executions?: number }
interface Standing { state?: string; label?: string; next?: string; done?: number; needed?: number; score?: number }
export interface Flow {
  id: string; name: string; description?: string | null; autonomous: boolean; min_confidence?: number; created_at?: string;
  actions?: Action[]; affected_workflows?: string[]; sandbox?: { passed?: number; total?: number; failed?: number; runs?: number; issues?: number };
  plans?: number; standing?: Standing; applied_at?: string | null;
}
interface FixRun { id: string; trace_id: string; trace_name?: string | null; is_sandbox?: boolean; result?: string | null; resolved?: boolean | null; headline?: string | null; created_at: string }
interface AutonomousOverview { live?: { total: number; resolved: number }; flows?: { total: number; autonomous: number }; recovery?: { total_recovered: number } }

const VERB: Record<string, { label: string; kind: string; icon: string }> = {
  inject_context: { label: 'Inject context', kind: 'Context', icon: 'lucide:layers' },
  retry: { label: 'Retry', kind: 'Retry', icon: 'lucide:rotate-cw' },
  fallback_model: { label: 'Fall back to another model', kind: 'Model', icon: 'lucide:git-branch' },
  rewrite_prompt: { label: 'Rewrite the prompt', kind: 'Prompt', icon: 'lucide:pen-line' },
};
const verbOf = (v?: string) => (v ? VERB[v] ?? { label: v.replace(/_/g, ' '), kind: 'Step', icon: 'lucide:wrench' } : null);

const stageOf = (f: Flow): 'ready' | 'autonomous' | 'learning' => {
  const st = f.standing?.state ?? f.actions?.[0]?.status;
  if (st === 'active' || st === 'live') return f.autonomous ? 'autonomous' : 'ready';
  return 'learning';
};

/** The flows from Kytte's fixes list, or the ones its issues carry when the list is out of reach. */
const useFlows = (issues: KytteIssue[]) => {
  const api = useKytteUpstream<unknown>('/v2/remediation-flows', { page_size: 1000, view: 'basic' });
  const fromApi = listOf<Flow>(api.data, 'items', 'flows');
  const flows = useMemo(() => {
    if (fromApi) return fromApi;
    const m = new Map<string, Flow>();
    for (const i of issues) for (const f of i.flows ?? []) if (!m.has(f.id)) m.set(f.id, { ...f, autonomous: !!f.autonomous } as unknown as Flow);
    return [...m.values()];
  }, [fromApi, issues]);
  return { flows, loading: api.loading };
};

/** Confidence as a percentage; Kytte reports it as a fraction. */
const confPct = (f: Flow) => {
  const v = f.standing?.score ?? f.actions?.[0]?.confidence ?? 0;
  return Math.round(v <= 1 ? v * 100 : v);
};

const issueFor = (issues: KytteIssue[], flowId: string) => issues.find(i => (i.flows ?? []).some(f => f.id === flowId));

const Ring: React.FC<{ value: number }> = ({ value }) => {
  const r = 6;
  const c = 2 * Math.PI * r;
  return (
    <svg width="16" height="16" viewBox="0 0 16 16" aria-hidden>
      <circle cx="8" cy="8" r={r} fill="none" stroke="#DBEAFE" strokeWidth="2" />
      <circle cx="8" cy="8" r={r} fill="none" stroke="#1D62D7" strokeWidth="2" strokeDasharray={`${(value / 100) * c} ${c}`} transform="rotate(-90 8 8)" />
    </svg>
  );
};

const GroupHead: React.FC<{ tone: string; children: React.ReactNode }> = ({ tone, children }) => (
  <p className={`flex items-center gap-2 px-4 py-2 border-t ${C.border} ${C.surface} text-[10px] font-semibold uppercase tracking-wider ${C.muted}`}>
    <span className={`w-1.5 h-1.5 rounded-full ${tone}`} />{children}
  </p>
);

export const RemediationPage: React.FC = () => {
  const { issues } = useKytteData();
  const navigate = useNavigate();
  const { flows, loading } = useFlows(issues);
  const overview = useKytteUpstream<AutonomousOverview>('/v1/analytics/autonomous/overview');
  const [q, setQ] = useState('');
  const [type, setType] = useState('any');
  const [status, setStatus] = useState('any');
  const sum = issueSummary(issues);

  const codeChanges = issues.filter(i => i.fix === 'needs-you' && (i.flows ?? []).length === 0);
  const ql = q.toLowerCase();
  const match = (text: string) => !ql || text.toLowerCase().includes(ql);
  const visibleCode = codeChanges.filter(i => (type === 'any' || type === 'code') && (status === 'any' || status === 'needs-you') && match(i.title));
  const visibleFlows = flows.filter(f => (type === 'any' || type === 'runtime') && (status === 'any' || stageOf(f) === status)
    && match(`${f.name} ${issueFor(issues, f.id)?.title ?? ''}`));
  const groups: { key: ReturnType<typeof stageOf>; label: string; tone: string }[] = [
    { key: 'autonomous', label: 'Fixing on its own', tone: 'bg-[#10B981]' },
    { key: 'ready', label: 'Ready to switch on', tone: 'bg-[#1D62D7]' },
    { key: 'learning', label: 'Learning', tone: 'bg-[#EF4444]' },
  ];
  const sandboxRuns = flows.reduce((a, f) => a + (f.sandbox?.runs ?? f.sandbox?.total ?? 0), 0);
  const sandboxFixed = flows.reduce((a, f) => a + (f.sandbox?.passed ?? 0), 0);
  const sandboxTotal = flows.reduce((a, f) => a + (f.sandbox?.total ?? 0), 0);
  const autonomous = overview.data?.flows?.autonomous ?? flows.filter(f => f.autonomous).length;
  const total = visibleCode.length + visibleFlows.length;

  return (
    <>
      <PageHeader crumbs={[{ label: 'Remediation', icon: 'lucide:wand-2' }]} title="Remediation"
        subtitle="What XamOps found in your agents. Some are code changes to make in your agent; the rest are fixed on the step at runtime." />
      <div className="p-6">
        <Panel className="overflow-hidden">
          <div className="p-4 pb-0">
            <KpiRow items={[
              { label: 'Issues surfaced', value: sum.total, hint: 'every issue tracked' },
              { label: 'Issues solved', value: sum.solved, hint: `${sum.total ? Math.round((sum.solved / sum.total) * 100) : 0}% · change applied, or no finding in 7 days` },
              { label: 'Sandbox runs', value: sandboxRuns, hint: `fixed ${sandboxFixed} of ${sandboxTotal} reproduced failures` },
              { label: 'Autonomous', value: autonomous, hint: 'fixes running unattended' },
              { label: 'Waiting on you', value: sum.needsYou, hint: `${codeChanges.length} code changes · ${flows.filter(f => stageOf(f) === 'ready').length} to promote` },
            ]} />
          </div>
          <FilterBar count={`${total} total`}>
            <SearchField value={q} onChange={setQ} placeholder="Search fixes..." />
            <FilterSelect label="Type" value={type} onChange={setType} options={[{ key: 'any', label: 'Any type' }, { key: 'code', label: 'Code change' }, { key: 'runtime', label: 'Runtime fix' }]} />
            <FilterSelect label="Status" value={status} onChange={setStatus} options={[{ key: 'any', label: 'Any status' }, { key: 'needs-you', label: 'Needs you' }, { key: 'learning', label: 'Learning' }, { key: 'ready', label: 'Ready' }, { key: 'autonomous', label: 'Autonomous' }]} />
          </FilterBar>
          {loading && flows.length === 0 && codeChanges.length === 0 ? <Loading /> : total === 0 ? <EmptyState title="No fixes match" body="Fixes appear here once issues are found." /> : (
            <div>
              {visibleCode.length > 0 && <GroupHead tone="bg-[#A8A29E]">Needs a code change from you</GroupHead>}
              {visibleCode.map(i => (
                <Link key={i.id} to={`${BASE}/issues/${encodeURIComponent(i.id)}`} className={`flex items-center gap-3 px-4 py-3 border-t ${C.border} text-[13px] hover:bg-[#F7F6F2]`}>
                  <span className={`flex-1 font-medium ${C.strong}`}>{i.title}</span>
                  <Pill><Icon icon="lucide:shield" width={11} />{i.subtitle?.split(' ')[0] ?? 'Reliability'}</Pill>
                  <Pill tone="orange" dot>Needs your call</Pill>
                  <Icon icon="lucide:chevron-right" width={14} className={C.muted} />
                </Link>
              ))}
              {groups.map(g => {
                const items = visibleFlows.filter(f => stageOf(f) === g.key);
                if (!items.length) return null;
                return (
                  <React.Fragment key={g.key}>
                    <GroupHead tone={g.tone}>{g.label}</GroupHead>
                    {items.map(f => {
                      const issue = issueFor(issues, f.id);
                      const verb = verbOf(f.actions?.[0]?.steps?.[0]?.verb);
                      const conf = confPct(f);
                      return (
                        <button key={f.id} onClick={() => navigate(`${BASE}/remediation/${encodeURIComponent(f.id)}`)} className={`w-full flex items-center gap-3 px-4 py-3 border-t ${C.border} text-[13px] text-left hover:bg-[#F7F6F2]`}>
                          <span className={`flex-1 ${C.strong}`}><b>{issue?.title ?? f.name}</b>{verb && <span className={C.text}> <Icon icon="lucide:arrow-right" width={12} className="inline mx-1" />{verb.label}</span>}</span>
                          {verb && <Pill><Icon icon={verb.icon} width={11} />{verb.kind}</Pill>}
                          {issue && <Pill><Icon icon="lucide:triangle-alert" width={11} />1 issue</Pill>}
                          <Pill>{f.standing?.label ?? (g.key === 'learning' ? 'Collecting evidence' : f.autonomous ? 'Autonomous' : 'Suggest only')}</Pill>
                          <span className="inline-flex items-center gap-1 font-mono text-[12px]">{conf}% <Ring value={conf} /></span>
                          <Icon icon="lucide:chevron-right" width={14} className={C.muted} />
                        </button>
                      );
                    })}
                  </React.Fragment>
                );
              })}
            </div>
          )}
        </Panel>
      </div>
    </>
  );
};

/** One fix: its plan, what the sandbox showed, and where it stands. */
export const RemediationDetail: React.FC = () => {
  const { id = '' } = useParams();
  const { issues } = useKytteData();
  const flowApi = useKytteUpstream<Flow>(`/v2/remediation-flows/${id}`);
  const runsApi = useKytteUpstream<{ executions: FixRun[] }>('/v2/autonomous-actions/runs', { flow_id: id, days: 90, limit: 50 });
  const fallback = useMemo(() => {
    for (const i of issues) for (const f of i.flows ?? []) if (f.id === id) return f as unknown as Flow;
    return null;
  }, [issues, id]);
  const flow = flowApi.data ?? fallback;
  if (!flow) return flowApi.loading ? <Loading /> : <EmptyState title="Fix not found" />;
  const issue = issueFor(issues, flow.id);
  const action = flow.actions?.[0];
  const conf = confPct(flow);
  const gate = Math.round((flow.min_confidence ?? 0.8) * 100);
  const runs = runsApi.data?.executions ?? [];
  const sandboxRuns = runs.filter(r => r.is_sandbox !== false);

  return (
    <>
      <PageHeader crumbs={[{ label: 'Remediation', to: `${BASE}/remediation`, icon: 'lucide:wand-2' }, { label: issue?.title ?? flow.name }]}
        above={flow.autonomous ? 'Autonomous' : 'Suggest only'} title={issue?.title ?? flow.name}
        subtitle={<>Fixes {issue ? <Link to={`${BASE}/issues/${encodeURIComponent(issue.id)}`} className={`${C.brand} hover:underline`}>{issue.title}</Link> : flow.name} · {issue?.detector ?? 'XamOps'} · {sandboxRuns.length} steps replayed</>} />
      <div className="p-6 grid grid-cols-1 lg:grid-cols-[minmax(0,1fr)_300px] gap-4 items-start">
        <div className="space-y-4">
          <Panel className="overflow-hidden">
            <CardTitle title={<span className="flex items-center gap-2"><span className={`text-[11px] font-mono ${C.muted}`}>1</span>Plan</span>} sub="What XamOps does on the step when this failure recurs" />
            {(action?.steps ?? []).length === 0 ? <EmptyState title="No plan drafted yet" /> : (action!.steps!).map((st, i) => (
              <div key={i} className="px-4 py-3 text-[13px]">
                {st.reason && <p className={`mb-2 ${C.text}`}>{st.reason}</p>}
                <p className="flex items-center gap-2"><span className={`font-mono text-[11px] ${C.muted}`}>{i + 1}</span><span className={`px-1.5 py-0.5 rounded font-mono text-[12px] ${C.surface}`}>{verbOf(st.verb)?.label}</span></p>
                {st.params && Object.keys(st.params).length > 0 && (
                  <table className="w-full mt-2 text-[12px]">
                    <TableHead><Th>Parameter</Th><Th>Value</Th></TableHead>
                    <tbody>{Object.entries(st.params).map(([k, v]) => (
                      <tr key={k} className="border-b border-[#EFEDE9] last:border-0"><td className="px-3 py-2 font-mono align-top">{k}</td><td className="px-3 py-2 whitespace-pre-wrap">{typeof v === 'string' ? v : JSON.stringify(v)}</td></tr>
                    ))}</tbody>
                  </table>
                )}
              </div>
            ))}
          </Panel>
          <Panel className="overflow-hidden">
            <CardTitle title={<span className="flex items-center gap-2"><span className={`text-[11px] font-mono ${C.muted}`}>2</span>Sandbox</span>} sub="Every recorded failure is reproduced and tested with this fix in an isolated dry run. Nothing is applied to your agent." />
            {sandboxRuns.length === 0 ? <EmptyState title="No sandbox runs yet" body="Once XamOps replays this plan against a real failure, the runs show up here." /> : (
              <table className="w-full text-[13px]">
                <TableHead><Th>Run</Th><Th>Result</Th><Th right>When</Th></TableHead>
                <tbody>{sandboxRuns.map(r => (
                  <tr key={r.id} className="border-b border-[#EFEDE9] last:border-0">
                    <td className="px-3 py-2.5"><Link to={`${BASE}/executions/${encodeURIComponent(r.trace_id)}`} className={`${C.brand} hover:underline`}>{r.headline ?? r.trace_name ?? r.trace_id.slice(0, 8)}</Link></td>
                    <td className="px-3 py-2.5">{r.resolved ? <Pill tone="green">Fixed</Pill> : <Pill>{r.result ?? 'Not fixed'}</Pill>}</td>
                    <td className="px-3 py-2.5 text-right"><Ago at={r.created_at} /></td>
                  </tr>
                ))}</tbody>
              </table>
            )}
          </Panel>
        </div>
        <div className="space-y-4">
          <Panel className="p-4">
            <p className={`text-[12px] ${C.muted}`}>Confidence <span className={`ml-2 font-mono ${C.strong}`}>{conf}% / {gate}% gate</span></p>
            <div className="mt-2 relative h-1.5 rounded bg-[#ECEAE5]"><span className="absolute h-1.5 rounded bg-[#1D62D7]" style={{ width: `${conf}%` }} /><span className="absolute -top-1 w-px h-3.5 bg-[#57534E]" style={{ left: `${gate}%` }} /></div>
            <dl className="mt-3">
              <Field label="Stage">{flow.standing?.label ?? action?.status ?? '-'}</Field>
              {flow.standing?.next && <p className={`text-[11px] ${C.muted} -mt-1 mb-1`}>{flow.standing.next}</p>}
              <Field label="Workflows">{flow.affected_workflows?.length ? flow.affected_workflows.length : 'None run yet'}</Field>
              <Field label="Plans">{flow.plans ?? flow.actions?.length ?? 0} drafted</Field>
              <Field label="Severity">{action?.severity ?? '-'}</Field>
              <Field label="First seen">{flow.created_at ? fmtAgo(flow.created_at) : '-'}</Field>
            </dl>
          </Panel>
          <Panel className="p-4">
            <p className={`text-[14px] font-semibold ${C.strong} mb-2`}>Record</p>
            <dl>
              <Field label="Steps a proven plan fixes">{flow.sandbox?.passed ?? 0}</Field>
              <Field label="Live runs it fixed">{runs.filter(r => r.is_sandbox === false && r.resolved).length}</Field>
              <Field label="Steps no proven plan reaches yet">{flow.sandbox?.issues ?? 0}</Field>
            </dl>
          </Panel>
        </div>
      </div>
    </>
  );
};
