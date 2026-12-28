import React, { useEffect, useMemo, useState } from 'react';
import type { KytteCluster, KytteClusterView, KytteClusterWindow, KytteIssue, KytteJudge, KytteRule, KytteTrace } from '../../../hooks/useKytte';
import { fetchClusters, fetchDetectorCatalogue } from '../../../hooks/useKytte';
import { catalogueRows, detectorsFromIssues, inWindow, isCompleted, pct, type CatalogueRow } from './kytteMetrics';
import { Badge, Card, Empty, KpiStrip, SearchBox, Select, Th, fmtPct } from './shared';

const SEVERITY_TONE: Record<string, 'red' | 'amber' | 'blue'> = { high: 'red', medium: 'amber', low: 'blue' };

const DetectorDetails: React.FC<{ row: CatalogueRow; onOpenIssue: (id: string) => void }> = ({ row, onOpenIssue }) => (
  <div className="px-4 py-3 bg-[rgba(0,0,0,0.02)] text-xs space-y-2">
    {row.description && <p className="text-[rgba(0,0,0,0.75)]">{row.description}</p>}
    {row.runsOn && <p><span className="text-[rgba(0,0,0,0.5)]">Runs on:</span> {row.runsOn}</p>}
    {row.thresholds.length > 0 && (
      <p><span className="text-[rgba(0,0,0,0.5)]">Thresholds:</span> {row.thresholds.map(t => `${t.label} ${t.value}`).join(' · ')}</p>
    )}
    {row.questions.length > 0 && (
      <div>
        <p className="text-[rgba(0,0,0,0.5)]">It decides:</p>
        <ul className="list-disc pl-5 space-y-0.5">{row.questions.map((q, i) => <li key={i}>{q}</li>)}</ul>
      </div>
    )}
    {row.why && <p><span className="text-[rgba(0,0,0,0.5)]">Why it matters:</span> {row.why}</p>}
    {row.fix && <p><span className="text-[rgba(0,0,0,0.5)]">What to do:</span> {row.fix}</p>}
    {row.suspended && <p className="text-amber-700">Suspended{row.suspendedReason ? `: ${row.suspendedReason}` : ''}</p>}
    {row.issueId && (
      <button onClick={() => onOpenIssue(row.issueId!)} className="text-blue-700 hover:underline">Open the issue it raises</button>
    )}
  </div>
);

/**
 * Every judge and rule Kytte runs, with findings and settings. Mirrors Kytte's Detectors page.
 * Reads the full catalogue (/v2/judges and /v2/rules); if that cannot be loaded it falls back to the
 * detectors attached to an issue, so the page still shows something and says so.
 */
export const KytteDetectors: React.FC<{ issues: KytteIssue[]; onOpenIssue: (id: string) => void }> = ({ issues, onOpenIssue }) => {
  const [query, setQuery] = useState('');
  const [kind, setKind] = useState('any');
  const [category, setCategory] = useState('any');
  const [openKey, setOpenKey] = useState<string | null>(null);
  const [catalogue, setCatalogue] = useState<{ judges: KytteJudge[]; rules: KytteRule[] } | 'loading' | 'failed'>('loading');

  useEffect(() => {
    let live = true;
    setCatalogue('loading');
    fetchDetectorCatalogue().then(c => { if (live) setCatalogue(c); }).catch(() => { if (live) setCatalogue('failed'); });
    return () => { live = false; };
  }, []);

  const all: CatalogueRow[] = useMemo(() => {
    if (catalogue === 'loading') return [];
    if (catalogue !== 'failed') return catalogueRows(catalogue.judges, catalogue.rules, issues);
    // Fallback: the detectors the issues list carries.
    return detectorsFromIssues(issues).map(d => ({
      key: `${d.kind}:${d.id}`, name: d.name, kind: d.kind === 'judge' ? 'judge' : 'rule', category: d.category ?? '', severity: null,
      catches: d.catches ?? '', description: null, executor: d.executor ?? '-', findings: d.flagged ?? 0, checked: d.judged ?? null,
      active: d.active, suspended: false, suspendedReason: null, runsOn: null, thresholds: [], questions: [], why: null, fix: null, issueId: d.issueId,
    }));
  }, [catalogue, issues]);

  const categories = useMemo(() => [...new Set(all.map(d => d.category).filter(Boolean))].sort(), [all]);
  const q = query.toLowerCase();
  const rows = all
    .filter(d => kind === 'any' || d.kind === kind)
    .filter(d => category === 'any' || d.category === category)
    .filter(d => !q || `${d.name} ${d.catches} ${d.category}`.toLowerCase().includes(q));
  const judges = all.filter(d => d.kind === 'judge').length;
  const live = all.filter(d => d.active && !d.suspended).length;

  if (catalogue === 'loading') return <Card><p className="p-4 text-xs text-[rgba(0,0,0,0.5)]">Loading detectors...</p></Card>;

  return (
    <div className="space-y-4">
      <KpiStrip items={[
        { label: 'Detectors live', value: `${live} of ${all.length}`, hint: `${judges} judges · ${all.length - judges} rules` },
        { label: 'Total findings', value: all.reduce((a, d) => a + d.findings, 0), hint: 'by judges and rules' },
        { label: 'Verdicts', value: all.filter(d => d.kind === 'judge').reduce((a, d) => a + (d.checked ?? 0), 0), hint: 'judge verdicts written' },
      ]} />
      <Card>
        <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex flex-wrap items-end gap-3">
          <SearchBox value={query} onChange={setQuery} placeholder="Search by name or what it catches..." />
          <Select label="Type" value={kind} onChange={setKind} options={[{ key: 'any', label: 'All' }, { key: 'judge', label: 'Judge detector' }, { key: 'rule', label: 'Rule detector' }]} />
          <Select label="Category" value={category} onChange={setCategory} options={[{ key: 'any', label: 'All categories' }, ...categories.map(c => ({ key: c, label: c }))]} />
          <span className="text-xs text-[rgba(0,0,0,0.5)] ml-auto">{rows.length} of {all.length}</span>
        </div>
        {rows.length === 0 ? <Empty title="No detectors match" /> : (
          <table className="w-full text-xs">
            <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Name</Th><Th>Type</Th><Th>Catches</Th><Th>Executor</Th><Th right>Findings</Th><Th right>Status</Th></tr></thead>
            <tbody>
              {rows.map(d => (
                <React.Fragment key={d.key}>
                  <tr onClick={() => setOpenKey(k => (k === d.key ? null : d.key))}
                    className="border-b border-[rgba(0,0,0,0.05)] hover:bg-[rgba(0,0,0,0.02)] cursor-pointer" aria-expanded={openKey === d.key}>
                    <td className="px-4 py-2.5">
                      <p className="font-medium text-[rgba(0,0,0,0.88)]">{d.name}</p>
                      <p className="text-[rgba(0,0,0,0.5)] inline-flex items-center gap-1.5">
                        {d.category}
                        {d.severity && <Badge tone={SEVERITY_TONE[d.severity] ?? 'gray'}>{d.severity}</Badge>}
                      </p>
                    </td>
                    <td className="px-4 py-2.5">{d.kind === 'judge' ? 'Judge detector' : 'Rule detector'}</td>
                    <td className="px-4 py-2.5 max-w-[420px]">{d.catches || '-'}</td>
                    <td className="px-4 py-2.5 text-[rgba(0,0,0,0.6)]">{d.executor}</td>
                    <td className={`px-4 py-2.5 text-right tabular-nums ${d.findings > 0 ? 'text-red-600 font-medium' : ''}`}>{d.findings}</td>
                    <td className="px-4 py-2.5 text-right">
                      {d.suspended ? <Badge tone="amber">Suspended</Badge> : d.active ? <Badge tone="green">Live</Badge> : <Badge tone="gray">Off</Badge>}
                    </td>
                  </tr>
                  {openKey === d.key && <tr><td colSpan={6} className="p-0"><DetectorDetails row={d} onOpenIssue={onOpenIssue} /></td></tr>}
                </React.Fragment>
              ))}
            </tbody>
          </table>
        )}
        {catalogue === 'failed' && (
          <p className="px-4 py-2.5 text-[11px] text-amber-700">The full detector catalogue could not be loaded, so only detectors attached to an issue are shown.</p>
        )}
      </Card>
    </div>
  );
};

const VIEWS: { key: KytteClusterView; label: string }[] = [
  { key: 'approach', label: 'Request types' },
  { key: 'results', label: 'Agent results' },
  { key: 'answer', label: 'Responses' },
];
const CLUSTER_WINDOWS: { key: KytteClusterWindow; label: string }[] = [
  { key: '24h', label: 'Last 24 hours' }, { key: '7d', label: 'Last 7 days' }, { key: '30d', label: 'Last 30 days' }, { key: '60d', label: 'Last 60 days' },
];

const pick = (c: KytteCluster, keys: string[]): unknown => keys.map(k => c[k]).find(v => v != null);

/** Runs grouped by what users ask and how the agent handles it. Mirrors Kytte's Clustering page. */
export const KytteClustering: React.FC<{ allTraces: KytteTrace[] }> = ({ allTraces }) => {
  const [view, setView] = useState<KytteClusterView>('approach');
  const [win, setWin] = useState<KytteClusterWindow>('30d');
  const [clusters, setClusters] = useState<KytteCluster[] | null>(null);
  const [error, setError] = useState(false);

  useEffect(() => {
    let live = true;
    setClusters(null);
    setError(false);
    fetchClusters(view, win).then(c => { if (live) setClusters(c); }).catch(() => { if (live) setError(true); });
    return () => { live = false; };
  }, [view, win]);

  // '1h' is a Kytte window this page does not offer; the others match the local windows one to one.
  const traces = useMemo(() => inWindow(allTraces, win === '1h' ? '24h' : win), [allTraces, win]);
  const failedPct = pct(traces.filter(t => !isCompleted(t)).length, traces.length);

  return (
    <Card>
      <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex flex-wrap items-end gap-3">
        <div className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">
          Group by
          <div className="inline-flex border border-[rgba(0,0,0,0.12)] rounded-md overflow-hidden">
            {VIEWS.map(v => (
              <button key={v.key} onClick={() => setView(v.key)}
                className={`px-3 py-1.5 text-xs ${view === v.key ? 'bg-[rgba(0,0,0,0.88)] text-white' : 'text-[rgba(0,0,0,0.7)] hover:bg-[rgba(0,0,0,0.03)]'}`}>{v.label}</button>
            ))}
          </div>
        </div>
        <Select label="Window" value={win} onChange={v => setWin(v as KytteClusterWindow)} options={CLUSTER_WINDOWS} />
      </div>
      {error ? <Empty icon="mdi:alert-circle-outline" title="Could not load clusters" />
        : clusters == null ? <p className="p-4 text-xs text-[rgba(0,0,0,0.5)]">Loading clusters...</p>
        : clusters.length === 0 ? (
          <>
            <Empty icon="mdi:dots-hexagon" title="Kytte is still grouping your requests"
              body={`${traces.length} runs in the selected range. Similar requests become a cluster as they repeat.`} />
            <table className="w-full text-xs border-t border-[rgba(0,0,0,0.08)]">
              <tbody><tr><td className="px-4 py-3">Unclassified</td><td className="px-4 py-3 text-right tabular-nums">{traces.length}</td><td className="px-4 py-3 text-right tabular-nums text-[rgba(0,0,0,0.5)]">{fmtPct(failedPct)} failed</td></tr></tbody>
            </table>
          </>
        ) : (
          <table className="w-full text-xs">
            <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Cluster</Th><Th right>Runs</Th><Th right>Failed</Th></tr></thead>
            <tbody>
              {clusters.map((c, idx) => {
                const name = String(pick(c, ['name', 'label', 'title', 'request_type', 'id']) ?? `Cluster ${idx + 1}`);
                const runs = Number(pick(c, ['count', 'runs', 'size', 'total']) ?? 0);
                const failRate = pick(c, ['failure_rate', 'fail_rate', 'error_rate']);
                const failed = pick(c, ['failed', 'failures', 'errors']);
                const failText = typeof failRate === 'number' ? fmtPct(failRate <= 1 ? failRate * 100 : failRate) : typeof failed === 'number' ? `${failed}` : '-';
                return (
                  <tr key={String(c.id ?? idx)} className="border-b border-[rgba(0,0,0,0.05)]">
                    <td className="px-4 py-2.5">{name}</td>
                    <td className="px-4 py-2.5 text-right tabular-nums">{runs || '-'}</td>
                    <td className="px-4 py-2.5 text-right tabular-nums">{failText}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        )}
    </Card>
  );
};
