import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import type { KytteIssue } from '../../../hooks/useKytte';
import { fetchIssue } from '../../../hooks/useKytte';
import { detectorsFromIssues, fixState, issueSummary } from './kytteMetrics';
import { BackLink, Badge, Card, Empty, FIX_BADGE, KpiStrip, SearchBox, Select, Th, fmtAgo, fmtDateTime } from './shared';

const volumeText = (i: KytteIssue) => {
  if (i.judged != null) return { main: `${i.flagged ?? 0} of ${i.judged}`, sub: 'verdicts flagged' };
  const unit = i.source === 'flow' ? 'executions' : 'flagged steps';
  return { main: `${i.flagged ?? 0}`, sub: unit };
};

const FixBadge: React.FC<{ issue: KytteIssue }> = ({ issue }) => {
  const b = FIX_BADGE[fixState(issue)] ?? { tone: 'gray' as const, label: issue.fix ?? '-' };
  return <Badge tone={b.tone}>{b.label}</Badge>;
};

/** Failure patterns Kytte watches for, loudest first. Mirrors Kytte's Issues page. */
export const KytteIssuesList: React.FC<{ issues: KytteIssue[]; onOpen: (id: string) => void }> = ({ issues, onOpen }) => {
  const [query, setQuery] = useState('');
  const [fix, setFix] = useState('any');
  const [detection, setDetection] = useState('any');
  const s = issueSummary(issues);
  const detectionKinds = [...new Set(issues.map(i => i.detector).filter(Boolean) as string[])].sort();
  const rows = useMemo(() => {
    const q = query.toLowerCase();
    return issues
      .filter(i => !q || `${i.title} ${i.subtitle ?? ''} ${i.category ?? ''}`.toLowerCase().includes(q))
      .filter(i => fix === 'any' || fixState(i) === fix)
      .filter(i => detection === 'any' || i.detector === detection)
      .sort((a, b) => (b.flagged ?? 0) - (a.flagged ?? 0));
  }, [issues, query, fix, detection]);

  return (
    <div className="space-y-4">
      <KpiStrip items={[
        { label: 'Ready to use', value: s.ready, hint: 'fixed unattended when they recur', accent: s.ready ? 'text-emerald-600' : undefined },
        { label: 'Needs your call', value: s.needsYou, hint: 'a fix waits on you to allow or apply', accent: s.needsYou ? 'text-amber-600' : undefined },
        { label: 'Learning', value: s.learning, hint: 'no fix proven yet' },
        { label: 'Flagged', value: s.flagged, hint: `across ${s.total} issues` },
      ]} />
      <Card>
        <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex flex-wrap items-end gap-3">
          <SearchBox value={query} onChange={setQuery} placeholder="Search issues..." />
          <Select label="Fix" value={fix} onChange={setFix} options={[{ key: 'any', label: 'Any fix' }, ...Object.entries(FIX_BADGE).map(([k, v]) => ({ key: k, label: v.label }))]} />
          <Select label="Detection" value={detection} onChange={setDetection} options={[{ key: 'any', label: 'Any detection' }, ...detectionKinds.map(d => ({ key: d, label: d }))]} />
          <span className="text-xs text-[rgba(0,0,0,0.5)] ml-auto">{rows.length} of {issues.length}</span>
        </div>
        {rows.length === 0 ? <Empty title="No issues match" /> : (
          <table className="w-full text-xs">
            <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Issue</Th><Th right>Volume</Th><Th>Detection</Th><Th>Fix</Th><Th right>Last seen</Th><Th /></tr></thead>
            <tbody>
              {rows.map(i => {
                const v = volumeText(i);
                return (
                  <tr key={i.id} onClick={() => onOpen(i.id)} className="border-b border-[rgba(0,0,0,0.05)] hover:bg-[rgba(0,0,0,0.02)] cursor-pointer">
                    <td className="px-4 py-3">
                      <p className={`font-medium ${(i.flagged ?? 0) > 0 ? 'text-blue-700' : 'text-[rgba(0,0,0,0.88)]'}`}>{i.title}</p>
                      <p className="text-[rgba(0,0,0,0.5)]">{i.subtitle}</p>
                    </td>
                    <td className="px-4 py-3 text-right"><p className="tabular-nums font-medium">{v.main}</p><p className="text-[10px] text-[rgba(0,0,0,0.45)]">{v.sub}</p></td>
                    <td className="px-4 py-3">
                      <p className="inline-flex items-center gap-1"><span className="w-1.5 h-1.5 rounded-full bg-emerald-500" />{i.detection ?? 'watching'}</p>
                      <p className="text-[10px] text-[rgba(0,0,0,0.45)]">{i.detector}</p>
                    </td>
                    <td className="px-4 py-3"><FixBadge issue={i} /></td>
                    <td className="px-4 py-3 text-right whitespace-nowrap" title={fmtDateTime(i.last_seen)}>{i.last_seen ? fmtAgo(i.last_seen) : '-'}</td>
                    <td className="pr-3 text-[rgba(0,0,0,0.35)]"><Icon icon="mdi:chevron-right" width={16} /></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
      </Card>
    </div>
  );
};

const Section: React.FC<{ n: number; title: string; children: React.ReactNode }> = ({ n, title, children }) => (
  <Card title={<span className="inline-flex items-center gap-2"><span className="w-5 h-5 rounded-full bg-[rgba(0,0,0,0.06)] text-[11px] inline-flex items-center justify-center">{n}</span>{title}</span>}>
    <div className="p-4 text-xs space-y-2">{children}</div>
  </Card>
);

/** One issue: where it comes from, how it is detected, and the state of its fix. Mirrors Kytte's issue page. */
export const KytteIssueDetail: React.FC<{ issueId: string; fallback: KytteIssue | undefined; onBack: () => void }> = ({ issueId, fallback, onBack }) => {
  const [issue, setIssue] = useState<KytteIssue | undefined>(fallback);
  const [stale, setStale] = useState(false);
  useEffect(() => {
    let live = true;
    fetchIssue(issueId).then(i => { if (live) setIssue(i); }).catch(() => { if (live) setStale(true); });
    return () => { live = false; };
  }, [issueId]);

  if (!issue) return <div className="space-y-4"><BackLink onClick={onBack} label="All issues" /><Card><Empty icon="mdi:alert-circle-outline" title={stale ? 'Could not load this issue' : 'Loading issue...'} /></Card></div>;
  const detectors = detectorsFromIssues([issue]);
  const actions = (issue.flows ?? []).flatMap(f => (f.actions ?? []).map(a => ({ flow: f, action: a })));

  return (
    <div className="space-y-4">
      <BackLink onClick={onBack} label="All issues" />
      <div>
        <p className="text-[11px] text-[rgba(0,0,0,0.5)]">{issue.detector}</p>
        <h2 className="text-lg font-semibold text-[rgba(0,0,0,0.88)]">{issue.title}</h2>
        <p className="text-xs text-[rgba(0,0,0,0.55)]">
          {issue.flagged ?? 0} {issue.judged != null ? `of ${issue.judged} verdicts flagged` : 'flagged'} · watching since {fmtAgo(issue.first_seen)} · last seen {fmtAgo(issue.last_seen)}
          {stale && ' · showing the list copy, the detail call failed'}
        </p>
      </div>
      <Section n={1} title="Source">
        <p><span className="text-[rgba(0,0,0,0.5)]">Category:</span> <span className="font-mono">{issue.category ?? '-'}</span></p>
        <p><span className="text-[rgba(0,0,0,0.5)]">Type:</span> {issue.subtitle ?? '-'}</p>
        <p><span className="text-[rgba(0,0,0,0.5)]">First seen:</span> {fmtDateTime(issue.first_seen)} · <span className="text-[rgba(0,0,0,0.5)]">Last seen:</span> {fmtDateTime(issue.last_seen)}</p>
        <p><span className="text-[rgba(0,0,0,0.5)]">Status:</span> {issue.solved ? <Badge tone="green">Solved</Badge> : <Badge tone="amber">Open</Badge>}</p>
      </Section>
      <Section n={2} title="How Kytte detects it">
        {detectors.length === 0 && <p>{issue.detector ?? 'Kytte'} · <span className="text-emerald-700">{issue.detection ?? 'watching'}</span></p>}
        {detectors.map(d => (
          <div key={d.id} className="flex items-center justify-between border border-[rgba(0,0,0,0.08)] rounded-md px-3 py-2">
            <div>
              <p className="font-medium">{d.name} <span className="text-[rgba(0,0,0,0.45)] font-normal">· {d.executor ?? d.kind}</span></p>
              <p className="text-[rgba(0,0,0,0.5)]">Catches: {d.catches ?? '-'}</p>
            </div>
            <div className="text-right">
              {d.active ? <Badge tone="green">Live</Badge> : <Badge tone="gray">Off</Badge>}
              <p className={`mt-0.5 ${(d.flagged ?? 0) > 0 ? 'text-red-600' : 'text-[rgba(0,0,0,0.5)]'}`}>{d.flagged ?? 0} flagged{d.judged != null ? ` of ${d.judged}` : ''}</p>
            </div>
          </div>
        ))}
      </Section>
      <Section n={3} title="Fix">
        <p className="flex items-center gap-2"><FixBadge issue={issue} /> <span className="text-[rgba(0,0,0,0.5)]">remediation: {issue.remediation ?? '-'}</span></p>
        {issue.code_fix?.change && (
          <div className="border border-[rgba(0,0,0,0.08)] rounded-md p-3">
            <p className="text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.45)]">Suggested code change{issue.code_fix.owner ? ` · owner ${issue.code_fix.owner}` : ''}</p>
            <p className="mt-1 text-[rgba(0,0,0,0.8)]">{issue.code_fix.change}</p>
            {issue.code_fix.look_for && <p className="mt-1 text-[rgba(0,0,0,0.5)]">Look for: {issue.code_fix.look_for}</p>}
          </div>
        )}
        {actions.map(({ flow, action }) => (
          <div key={action.id} className="border border-[rgba(0,0,0,0.08)] rounded-md p-3">
            <div className="flex items-center justify-between">
              <p className="font-medium">{action.name}</p>
              <Badge tone={action.status === 'ready' ? 'green' : 'blue'}>{action.status ?? 'draft'}</Badge>
            </div>
            <p className="mt-0.5 text-[rgba(0,0,0,0.5)]">
              confidence {Math.round((action.confidence ?? 0) * 100)}% (needs {Math.round((flow.min_confidence ?? 0) * 100)}%) · sandbox {action.sandbox_passed ?? 0} of {action.sandbox_total ?? 0} passed · {action.executions ?? 0} executions · {flow.autonomous ? 'autonomous' : 'manual approval'}
            </p>
            {(action.steps ?? []).map((st, idx) => (
              <div key={idx} className="mt-2 pl-3 border-l-2 border-[rgba(0,0,0,0.1)]">
                <p className="font-mono text-[11px]">{st.verb}</p>
                {typeof st.params?.prompt === 'string' && <p className="text-[rgba(0,0,0,0.7)]">{st.params.prompt}</p>}
                {st.reason && <p className="text-[rgba(0,0,0,0.45)]">{st.reason}</p>}
              </div>
            ))}
          </div>
        ))}
        {!issue.code_fix?.change && actions.length === 0 && <p className="text-[rgba(0,0,0,0.5)]">No fix yet. Nothing has been drafted, or the drafts are still below their confidence floor.</p>}
      </Section>
    </div>
  );
};
