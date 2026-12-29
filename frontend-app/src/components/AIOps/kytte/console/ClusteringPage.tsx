import React, { useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { fetchClusters, useKytteUpstream, type KytteCluster, type KytteClusterView } from '../../../../hooks/useKytte';
import { agentOf, inWindow, isCompleted, pct, type TimeWindow } from '../kytteMetrics';
import { CLUSTER_WINDOW, useKytteData } from './data';
import { C, CardTitle, EmptyState, Loading, PageHeader, Panel, RangeSelect, Segmented, SubTabs } from './ui';

type GroupBy = 'approach' | 'workflows' | 'results' | 'answer';
const GROUPS: { key: GroupBy; label: string }[] = [
  { key: 'approach', label: 'Request types' }, { key: 'workflows', label: 'Workflows' }, { key: 'results', label: 'Agent results' }, { key: 'answer', label: 'Responses' },
];

interface Row { id: string; name: string; runs: number; failedPct: number | null }

const pick = (c: KytteCluster, keys: string[]): unknown => keys.map(k => c[k]).find(v => v != null);
const toRow = (c: KytteCluster, i: number): Row => {
  const rate = pick(c, ['failure_rate', 'fail_rate', 'error_rate']);
  const runs = Number(pick(c, ['count', 'runs', 'runs_count', 'size', 'total']) ?? 0);
  const failed = pick(c, ['failed', 'failed_count', 'failures']);
  return {
    id: String(c.id ?? i), name: String(pick(c, ['name', 'label', 'title', 'request_type']) ?? `Cluster ${i + 1}`), runs,
    failedPct: typeof rate === 'number' ? (rate <= 1 ? rate * 100 : rate) : typeof failed === 'number' && runs ? pct(failed, runs) : null,
  };
};

const ClusterRow: React.FC<{ row: Row; max: number }> = ({ row, max }) => (
  <div className={`flex items-center gap-3 px-4 py-2.5 border-t ${C.border} text-[13px]`}>
    <Icon icon="lucide:chevron-right" width={14} className={C.muted} />
    <span className={`flex-1 ${C.strong}`}>{row.name}</span>
    <span className="w-[160px] h-1 rounded bg-[#ECEAE5] overflow-hidden"><span className="block h-1 bg-[#57534E]" style={{ width: `${pct(row.runs, max)}%` }} /></span>
    <span className="w-12 text-right font-mono">{row.runs}</span>
    <span className={`w-28 text-right font-mono ${row.failedPct ? 'text-[#B91C1C]' : C.text}`}>{row.failedPct != null ? `${row.failedPct.toFixed(1)}% failed` : '-'}</span>
  </div>
);

/** Clustering: runs grouped by what users ask and how the agent handles it, failing groups first. */
const ClusteringPage: React.FC = () => {
  const { traces } = useKytteData();
  const [tab, setTab] = useState('clusters');
  const [group, setGroup] = useState<GroupBy>('approach');
  const [range, setRange] = useState<TimeWindow>('30d');
  const [clusters, setClusters] = useState<KytteCluster[] | null | 'error'>(null);
  const progress = useKytteUpstream<{ questions?: number; distinct_questions?: number; min_questions?: number; window_days?: number }>('/v1/request-types/progress');
  const across = useKytteUpstream<{ points?: unknown[]; names?: Record<string, unknown> }>(tab === 'flow' ? '/v2/request-types/across' : null, { window: CLUSTER_WINDOW[range] });
  const windowed = useMemo(() => inWindow(traces, range), [traces, range]);

  useEffect(() => {
    if (group === 'workflows') return;
    let live = true;
    setClusters(null);
    fetchClusters(group as KytteClusterView, CLUSTER_WINDOW[range]).then(c => { if (live) setClusters(c); }).catch(() => { if (live) setClusters('error'); });
    return () => { live = false; };
  }, [group, range]);

  const rows: Row[] = useMemo(() => {
    if (group === 'workflows') {
      const m = new Map<string, { runs: number; failed: number }>();
      for (const t of windowed) {
        const cur = m.get(t.name) ?? { runs: 0, failed: 0 };
        cur.runs += 1;
        if (!isCompleted(t)) cur.failed += 1;
        m.set(t.name, cur);
      }
      return [...m.entries()].map(([name, v]) => ({ id: name, name, runs: v.runs, failedPct: pct(v.failed, v.runs) }));
    }
    return Array.isArray(clusters) ? clusters.map(toRow) : [];
  }, [group, clusters, windowed]);
  const sorted = [...rows].sort((a, b) => (b.failedPct ?? 0) - (a.failedPct ?? 0) || b.runs - a.runs);
  const clustered = rows.reduce((a, r) => a + r.runs, 0);
  const unclassified = Math.max(0, windowed.length - clustered);
  const failedPct = pct(windowed.filter(t => !isCompleted(t)).length, windowed.length);
  const max = Math.max(1, ...rows.map(r => r.runs), unclassified);
  const agents = new Set(windowed.map(agentOf)).size;

  return (
    <>
      <PageHeader crumbs={[{ label: 'Clustering', icon: 'lucide:layers' }]} title="Clustering"
        subtitle="Your agents' runs, grouped by what users ask and how the agent handles it - ranked by where they fail more than they should." />
      <div className="p-6 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <SubTabs value={tab} onChange={setTab} tabs={[{ key: 'clusters', label: 'Clusters' }, { key: 'flow', label: 'Flow across views' }]} />
          <div className="flex items-center gap-2">
            <span className={`text-[12px] ${C.muted}`}>{agents} agent{agents === 1 ? '' : 's'} · {windowed.length} runs</span>
            <RangeSelect value={range} onChange={v => setRange(v as TimeWindow)} />
          </div>
        </div>

        {tab === 'clusters' ? (
          <Panel className="overflow-hidden">
            <div className="flex items-center gap-3 px-4 py-3">
              <span className={`text-[12px] ${C.muted}`}>Group by</span>
              <Segmented label="Group by" value={group} onChange={v => setGroup(v as GroupBy)} options={GROUPS} />
            </div>
            {group !== 'workflows' && clusters === null ? <Loading label="Loading clusters..." />
              : clusters === 'error' && group !== 'workflows' ? <EmptyState icon="lucide:circle-alert" title="Could not load clusters" />
              : (
                <>
                  {rows.length === 0 && (
                    <div className={`border-t ${C.border}`}>
                      <EmptyState icon="lucide:shapes" title="Grouping your requests"
                        body={`${progress.data?.questions ?? windowed.length} requests from the last ${progress.data?.window_days ?? 90} days. Similar ones become a cluster as they repeat.`} />
                    </div>
                  )}
                  {sorted.map(r => <ClusterRow key={r.id} row={r} max={max} />)}
                  {(unclassified > 0 || rows.length === 0) && <ClusterRow row={{ id: 'unclassified', name: 'Unclassified', runs: rows.length ? unclassified : windowed.length, failedPct }} max={max} />}
                </>
              )}
          </Panel>
        ) : (
          <>
            <Panel className="overflow-hidden">
              <CardTitle title="From what users ask to workflows" sub={`${across.data?.points?.length ?? 0} runs grouped in both views`} />
              <p className={`px-4 py-8 text-center text-[13px] ${C.muted}`}>
                {(across.data?.points?.length ?? 0) > 0 && Object.keys(across.data?.names ?? {}).length > 0
                  ? `${across.data!.points!.length} runs are grouped both by request type and by workflow.`
                  : 'Too few runs in this window are grouped both by request type and by workflow to show how one becomes the other. Workflows are built once a day from labelled runs.'}
              </p>
            </Panel>
            <Panel className="overflow-hidden">
              <CardTitle title="Same request, different handling, different outcome" sub="Request types whose runs split into workflows with fail rates at least 30 points apart" />
              <p className={`px-4 py-8 text-center text-[13px] ${C.muted}`}>No request type splits into parts with clearly different outcomes here.</p>
            </Panel>
          </>
        )}
      </div>
    </>
  );
};

export default ClusteringPage;
