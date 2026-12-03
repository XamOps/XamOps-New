import React, { useEffect, useMemo, useState } from 'react';
import type { KytteCluster, KytteClusterView, KytteClusterWindow, KytteIssue, KytteTrace } from '../../../hooks/useKytte';
import { fetchClusters } from '../../../hooks/useKytte';
import { detectorsFromIssues, inWindow, isCompleted, pct } from './kytteMetrics';
import { Badge, Card, Empty, KpiStrip, SearchBox, Select, Th, fmtPct } from './shared';

/** Detectors linked to an issue, with their findings. Mirrors Kytte's Detectors page. */
export const KytteDetectors: React.FC<{ issues: KytteIssue[]; onOpenIssue: (id: string) => void }> = ({ issues, onOpenIssue }) => {
  const [query, setQuery] = useState('');
  const [kind, setKind] = useState('any');
  const all = useMemo(() => detectorsFromIssues(issues), [issues]);
  const rows = all
    .filter(d => kind === 'any' || d.kind === kind)
    .filter(d => !query || `${d.name} ${d.catches ?? ''} ${d.category ?? ''}`.toLowerCase().includes(query.toLowerCase()));
  const judges = all.filter(d => d.kind === 'judge').length;
  const live = all.filter(d => d.active).length;

  return (
    <div className="space-y-4">
      <KpiStrip items={[
        { label: 'Detectors live', value: `${live} of ${all.length}`, hint: `${judges} judges · ${all.length - judges} rules` },
        { label: 'Total flagged', value: all.reduce((a, d) => a + (d.flagged ?? 0), 0), hint: 'by judges and rules' },
        { label: 'Verdicts', value: all.reduce((a, d) => a + (d.judged ?? 0), 0), hint: 'judge verdicts written' },
      ]} />
      <Card>
        <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex flex-wrap items-end gap-3">
          <SearchBox value={query} onChange={setQuery} placeholder="Search by name or what it catches..." />
          <Select label="Type" value={kind} onChange={setKind} options={[{ key: 'any', label: 'All' }, { key: 'judge', label: 'Judge detector' }, { key: 'rule', label: 'Rule detector' }]} />
        </div>
        {rows.length === 0 ? <Empty title="No detectors match" /> : (
          <table className="w-full text-xs">
            <thead><tr className="border-b border-[rgba(0,0,0,0.08)]"><Th>Name</Th><Th>Type</Th><Th>Catches</Th><Th>Executor</Th><Th right>Findings</Th><Th right>Status</Th></tr></thead>
            <tbody>
              {rows.map(d => (
                <tr key={d.id} onClick={() => onOpenIssue(d.issueId)} className="border-b border-[rgba(0,0,0,0.05)] hover:bg-[rgba(0,0,0,0.02)] cursor-pointer">
                  <td className="px-4 py-2.5"><p className="font-medium text-[rgba(0,0,0,0.88)]">{d.name}</p>{d.category && d.category !== d.name && <p className="text-[rgba(0,0,0,0.5)]">{d.category}</p>}</td>
                  <td className="px-4 py-2.5">{d.kind === 'judge' ? 'Judge detector' : 'Rule detector'}</td>
                  <td className="px-4 py-2.5">{d.catches ?? '-'}</td>
                  <td className="px-4 py-2.5 text-[rgba(0,0,0,0.6)]">{d.executor ?? '-'}</td>
                  <td className={`px-4 py-2.5 text-right tabular-nums ${(d.flagged ?? 0) > 0 ? 'text-red-600 font-medium' : ''}`}>{d.flagged ?? 0}</td>
                  <td className="px-4 py-2.5 text-right">{d.active ? <Badge tone="green">Live</Badge> : <Badge tone="gray">Off</Badge>}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        <p className="px-4 py-2.5 text-[11px] text-[rgba(0,0,0,0.45)]">The Kytte API exposes the detectors attached to an issue. Built-in detectors with no issue yet appear only in the Kytte console.</p>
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
