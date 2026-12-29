import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { fetchIssue, type KytteIssue } from '../../../../hooks/useKytte';
import { fixState, issueSummary, parseTs } from '../kytteMetrics';
import { fmtAgo } from '../shared';
import { useKytteData } from './data';
import { FixPill } from './WorkflowsPage';
import {
  Ago, BASE, C, EmptyState, FilterBar, FilterSelect, KpiRow, Loading, PageHeader, Panel, Pill, SearchField, StepCard, TableHead, Th, rowClass,
} from './ui';

const FIX = [{ key: 'any', label: 'Any fix' }, { key: 'ready', label: 'Ready' }, { key: 'needs-you', label: 'Needs your call' }, { key: 'learning', label: 'Learning' }, { key: 'not-started', label: 'Not started' }];
const DETECTION = [{ key: 'any', label: 'Any detection' }, { key: 'watching', label: 'Watching' }, { key: 'retired', label: 'Retired' }];
const RESULT = [{ key: 'any', label: 'Any result' }, { key: 'open', label: 'Open' }, { key: 'solved', label: 'Solved' }];

/** "fix:ready" style tokens in the search box narrow the list, as on Kytte's page. */
const parseQuery = (q: string) => {
  const tokens: Record<string, string> = {};
  const words: string[] = [];
  for (const part of q.trim().split(/\s+/).filter(Boolean)) {
    const m = /^(fix|detection|result):(.+)$/i.exec(part);
    if (m) tokens[m[1].toLowerCase()] = m[2].toLowerCase();
    else words.push(part.toLowerCase());
  }
  return { tokens, text: words.join(' ') };
};

const volumeUnit = (i: KytteIssue) => (i.source === 'flow' ? 'executions' : 'flagged steps');

export const IssuesPage: React.FC = () => {
  const { issues } = useKytteData();
  const navigate = useNavigate();
  const [q, setQ] = useState('');
  const [fix, setFix] = useState('any');
  const [detection, setDetection] = useState('any');
  const [result, setResult] = useState('any');
  const s = issueSummary(issues);
  const { tokens, text } = parseQuery(q);
  const f = tokens.fix ?? fix;
  const d = tokens.detection ?? detection;
  const r = tokens.result ?? result;
  const sorted = useMemo(() => [...issues].sort((a, b) => (b.flagged ?? 0) - (a.flagged ?? 0) || (parseTs(b.last_seen) ?? 0) - (parseTs(a.last_seen) ?? 0)), [issues]);
  const visible = sorted.filter(i =>
    (!text || `${i.title} ${i.subtitle ?? ''} ${i.detector ?? ''}`.toLowerCase().includes(text))
    && (f === 'any' || fixState(i) === f)
    && (d === 'any' || (i.detection ?? 'watching') === d)
    && (r === 'any' || (r === 'solved') === !!i.solved));

  return (
    <>
      <PageHeader crumbs={[{ label: 'Issues', icon: 'lucide:triangle-alert' }]} title="Issues"
        subtitle="Every failure pattern XamOps watches for, loudest first - the ones a judge scores and the ones a rule catches at runtime." />
      <div className="p-6">
        <Panel className="overflow-hidden">
          <div className="p-4 pb-0">
            <KpiRow items={[
              { label: 'Ready to use', value: s.ready, hint: 'fixed unattended when they recur' },
              { label: 'Needs your call', value: s.needsYou, hint: 'a fix waits on you to allow or apply' },
              { label: 'Learning', value: s.learning, hint: 'no fix proven yet' },
            ]} />
          </div>
          <FilterBar count={`${visible.length} total`}>
            <SearchField value={q} onChange={setQ} placeholder="Search issues... try fix:ready" />
            <FilterSelect label="Fix" value={fix} onChange={setFix} options={FIX} />
            <FilterSelect label="Detection" value={detection} onChange={setDetection} options={DETECTION} />
            <FilterSelect label="Result" value={result} onChange={setResult} options={RESULT} />
          </FilterBar>
          {visible.length === 0 ? <EmptyState title="No issues match" body="Failure patterns appear here as detectors flag them." /> : (
            <table className="w-full text-[13px]">
              <TableHead><Th>Issue</Th><Th>Seen</Th><Th right>Volume</Th><Th>Detection</Th><Th>Fix</Th><Th /></TableHead>
              <tbody>
                {visible.map(i => {
                  const actions = (i.flows ?? []).reduce((a, fl) => a + (fl.actions?.length ?? 0), 0);
                  return (
                    <tr key={i.id} className={rowClass} onClick={() => navigate(`${BASE}/issues/${encodeURIComponent(i.id)}`)}>
                      <td className="px-3 py-3"><p className={`font-medium ${C.strong}`}>{i.title}</p><p className={`text-[11px] ${C.muted}`}>{i.subtitle}</p></td>
                      <td className={`px-3 py-3 text-[11px] ${C.muted}`}>{i.last_seen ? <>last {fmtAgo(i.last_seen)}<br />first {fmtAgo(i.first_seen)}</> : 'not seen yet'}</td>
                      <td className="px-3 py-3 text-right"><p className={`font-mono font-semibold ${C.strong}`}>{i.flagged ?? 0}</p><p className={`font-mono text-[11px] ${C.muted}`}>{volumeUnit(i)}</p></td>
                      <td className="px-3 py-3">
                        {i.detection === 'retired' ? <Pill dot>Retired</Pill> : <Pill tone="gray" dot><span className="text-[#047857]">Watching</span></Pill>}
                        <p className={`mt-0.5 text-[11px] ${C.muted}`}>{i.detector}</p>
                      </td>
                      <td className="px-3 py-3"><FixPill fix={i.fix} />{actions > 0 && <p className={`mt-0.5 text-[11px] ${C.muted}`}>{actions} action{actions === 1 ? '' : 's'}</p>}{i.solved && <p className="mt-0.5 text-[11px] text-[#047857]">Solved</p>}</td>
                      <td className="px-3 py-3 text-right"><Icon icon="lucide:chevron-right" width={15} className={C.muted} /></td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          )}
        </Panel>
      </div>
    </>
  );
};

/** One issue, in Kytte's three steps: where it shows up, how it is caught, and the fix. */
export const IssueDetail: React.FC = () => {
  const { id = '' } = useParams();
  const { issues } = useKytteData();
  const fallback = issues.find(i => i.id === id) ?? null;
  const [issue, setIssue] = useState<KytteIssue | null>(fallback);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    let live = true;
    setLoading(true);
    fetchIssue(id).then(i => { if (live) setIssue(i); }).catch(() => undefined).finally(() => { if (live) setLoading(false); });
    return () => { live = false; };
  }, [id]);

  if (!issue) return loading ? <Loading /> : <EmptyState title="Issue not found" />;
  const detectors = issue.detectors ?? [];
  const flows = issue.flows ?? [];
  const codeFix = issue.code_fix;

  return (
    <>
      <PageHeader crumbs={[{ label: 'Issues', to: `${BASE}/issues`, icon: 'lucide:triangle-alert' }, { label: issue.title }]} above={issue.detector} title={issue.title}
        subtitle={<span className="flex items-center gap-3"><span><b className={`font-mono ${C.strong}`}>{issue.flagged ?? 0}</b> flagged steps</span>
          <span className="flex items-center gap-1.5">{issue.detection === 'retired' ? 'Retired' : 'Watching'} since <Ago at={issue.first_seen} /></span></span>} />
      <div className="p-6 space-y-4">
        <StepCard n={1} title="Source">
          <div className="px-4 pb-4 text-[13px]">
            <p className={`font-medium ${C.strong}`}>{issue.subtitle}</p>
            <p className={`text-[12px] ${C.muted}`}>Category {issue.category ?? '-'} · {issue.flagged ?? 0} flagged{issue.judged != null ? ` of ${issue.judged} judged` : ''}</p>
            <dl className={`mt-3 grid grid-cols-[90px_1fr] gap-y-1 text-[12px]`}>
              <dt className={C.muted}>First seen</dt><dd>{issue.first_seen ? fmtAgo(issue.first_seen) : '-'}</dd>
              <dt className={C.muted}>Last seen</dt><dd>{issue.last_seen ? fmtAgo(issue.last_seen) : '-'}</dd>
              <dt className={C.muted}>Status</dt><dd>{issue.solved ? <span className="text-[#047857]">Solved</span> : 'Open'}</dd>
            </dl>
            <Link to={`${BASE}/executions`} className={`mt-3 inline-flex items-center gap-1 text-[12px] ${C.brand} hover:underline`}>See the runs <Icon icon="lucide:arrow-up-right" width={12} /></Link>
          </div>
        </StepCard>

        <StepCard n={2} title="How XamOps detects it">
          <div className="px-4 pb-2 text-[13px]">
            <p className="flex items-center gap-2"><b className={C.strong}>{issue.detector}</b>{issue.detection === 'retired' ? <Pill>Retired</Pill> : <Pill dot><span className="text-[#047857]">Watching</span></Pill>}</p>
            <p className={`text-[12px] ${C.muted}`}>Writing a verdict on each step it catches, filed under {issue.category ?? 'reliability'}.</p>
          </div>
          {detectors.map(dct => (
            <Link key={dct.id} to={`${BASE}/detectors/${encodeURIComponent(`${dct.kind === 'judge' ? 'judge' : 'rule'}:${dct.id}`)}`}
              className={`flex items-center justify-between px-4 py-2.5 border-t ${C.border} text-[13px] hover:bg-[#F7F6F2]`}>
              <span>{dct.name} <span className={C.muted}>· {dct.executor}</span></span>
              <span className="flex items-center gap-2">{(dct.flagged ?? 0) > 0 ? <Pill tone="red">{dct.flagged} flagged</Pill> : <Pill>0 flagged</Pill>}<Icon icon="lucide:chevron-right" width={14} className={C.muted} /></span>
            </Link>
          ))}
        </StepCard>

        <StepCard n={3} title="Fix">
          <div className="px-4 pb-2 text-[13px]">
            <p className="flex items-center gap-2"><b className={C.strong}>{issue.remediation === 'autonomous' ? 'Fixed at runtime' : 'Change your agent'}</b><FixPill fix={issue.fix} /></p>
            <p className={`text-[12px] ${C.muted}`}>{issue.remediation === 'autonomous'
              ? 'XamOps fixes the step live each time it recurs, once a plan is proven in the sandbox.'
              : 'A change for you to make in your agent. The fix is written for you; it is never applied by itself.'}</p>
          </div>
          {codeFix && (
            <div className={`mx-4 mb-3 p-3 rounded-md border ${C.border} bg-white text-[12px] space-y-1`}>
              <p><span className={C.muted}>Change:</span> {codeFix.change}</p>
              {codeFix.look_for && <p><span className={C.muted}>Look for:</span> {codeFix.look_for}</p>}
              {codeFix.owner && <p><span className={C.muted}>Area:</span> {codeFix.owner.replace(/_/g, ' ')}</p>}
            </div>
          )}
          {flows.map(fl => (
            <Link key={fl.id} to={`${BASE}/remediation/${encodeURIComponent(fl.id)}`} className={`flex items-center justify-between px-4 py-2.5 border-t ${C.border} text-[13px] hover:bg-[#F7F6F2]`}>
              <span>{fl.name}{fl.actions?.[0]?.steps?.[0]?.verb && <span className={C.muted}> → {String(fl.actions?.[0]?.steps?.[0]?.verb).replace(/_/g, ' ')}</span>}</span>
              <span className="flex items-center gap-2">{fl.autonomous ? <Pill tone="green">Autonomous</Pill> : <Pill>Suggest only</Pill>}<Icon icon="lucide:chevron-right" width={14} className={C.muted} /></span>
            </Link>
          ))}
          {!codeFix && flows.length === 0 && <p className={`px-4 pb-4 text-[12px] ${C.muted}`}>No fix drafted yet.</p>}
        </StepCard>
      </div>
    </>
  );
};
