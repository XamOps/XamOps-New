import React, { useState, useCallback, useEffect } from 'react';
import { AnimatePresence, motion } from 'framer-motion';
import { Icon } from '@iconify/react';
import { useAccounts } from '../contexts/AccountContext';
import { useTopbar } from '../contexts/TopbarContext';
import {
  useDbOpsData,
  DbInstance, DbSavingsSummary, AgentQueryStat, AgentInstanceMetrics,
  DbHealthSnapshotDto, DbMetrics, AgentTimeseries, AgentTimeseriesSnapshot,
} from '../hooks/useDbOpsData';
import DbInstanceDetailPage, { DrawerInstance, RANGE_HOURS, rangeLong, rangeShort } from '../components/DbOps/DbInstanceDetailDrawer';
import { DbAlertPanel } from '../components/DbOps/DbAlertPanel';
import { useFleetFixes } from '../components/DbOps/fixes/useFleetFixes';
import { TopFixes, fixVerdict } from '../components/DbOps/fixes/FixesView';
import { shownStatus, useFixStatuses } from '../components/DbOps/fixes/fixStatus';
import type { Fix } from '../components/DbOps/fixes/dbOpsFixes';
import { fmtAgo, timeZoneLabel } from '../components/DbOps/dbOpsRules';
import {
  DBOPS_IDLE_UI_ENABLED, DBOPS_RIGHTSIZING_UI_ENABLED, DBOPS_HEALTH_UI_ENABLED,
} from '../constants/dbOpsFeatureFlags';

// ── Helpers ───────────────────────────────────────────────────────────────────

const fmt$ = (n: number) =>
  `$${n.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

/** Neutral pill + colored dot — the house pattern for source/category tags */
function SourcePill({ source }: { source: 'rds' | 'agent' }) {
  return (
    <span className="inline-flex items-center gap-1.5 px-2 py-0.5 rounded-full border border-[rgba(0,0,0,0.08)] text-xs font-medium text-[rgba(0,0,0,0.6)] whitespace-nowrap">
      <span className={`w-1.5 h-1.5 rounded-full ${source === 'rds' ? 'bg-orange-500' : 'bg-violet-500'}`} />
      {source === 'rds' ? 'RDS' : 'Agent'}
    </span>
  );
}

// ── Cost strip ────────────────────────────────────────────────────────────────
// Cost stays visible on the Fleet view as one line (where DBOps already leads), instead of four
// cards above the list. The spend is Cost Explorer month-to-date for every DB service (storage,
// snapshots and I/O included), so it is not the sum of the per-database estimates in the list.

function SummaryCards({ s, agentOnlyHosts = 0 }: { s: DbSavingsSummary; agentOnlyHosts?: number }) {
  const savingsParts = [
    'old snapshots',
    ...(DBOPS_IDLE_UI_ENABLED ? ['idle instances'] : []),
    ...(DBOPS_RIGHTSIZING_UI_ENABLED ? ['right-sizing'] : []),
  ];
  const items: { label: string; value: string; note: string; accent?: boolean }[] = [
    { label: 'DB spend this month', value: fmt$(s.totalDbMonthlyCost),
      note: agentOnlyHosts > 0 ? 'AWS billing to date, plus EC2 list price for agent hosts' : 'AWS billing to date, all DB services' },
    { label: 'Savings potential', value: fmt$(s.totalPotentialSavings), note: `from ${savingsParts.join(', ')}`, accent: s.totalPotentialSavings > 0 },
    { label: 'Snapshot waste', value: `${fmt$(s.snapshotWasteCost)}/mo`, note: 'manual snapshots over 30 days old' },
    ...(DBOPS_IDLE_UI_ENABLED ? [{ label: 'Idle', value: String(s.idleInstances), note: `${fmt$(s.idleSavingsPotential)} savings` }] : []),
    ...(DBOPS_RIGHTSIZING_UI_ENABLED ? [{ label: 'Right-sizing', value: String(s.rightsizingCandidates), note: `${fmt$(s.rightsizingSavingsPotential)} savings` }] : []),
  ];
  return (
    <div className="flex flex-wrap items-baseline gap-x-6 gap-y-1.5 px-4 py-3 mb-5 bg-white border border-[rgba(0,0,0,0.08)] rounded-xl" aria-label="Cost">
      {items.map(c => (
        <span key={c.label} className="inline-flex items-baseline gap-1.5 text-[12px]" title={c.note}>
          <span className="text-[rgba(0,0,0,0.55)]">{c.label}</span>
          <span className={`font-semibold tabular-nums ${c.accent ? 'text-[#0b8f5a]' : 'text-[rgba(0,0,0,0.88)]'}`}>{c.value}</span>
          <span className="text-xs text-[rgba(0,0,0,0.55)]">{c.note}</span>
        </span>
      ))}
    </div>
  );
}

// ── Fleet table ───────────────────────────────────────────────────────────────
// One row per database: health verdict, open findings by severity, load over the chosen range,
// connections against the limit and cost. Onboarded (agent connected) and Not onboarded are split.

/** Queries per second between consecutive agent snapshots (counter resets are skipped). */
export function qpsSeries(snaps: AgentTimeseriesSnapshot[]): number[] {
  const out: number[] = [];
  for (let k = 1; k < snaps.length; k++) {
    const dt = (Date.parse(snaps[k].ts) - Date.parse(snaps[k - 1].ts)) / 1000;
    const dq = snaps[k].totalQueries - snaps[k - 1].totalQueries;
    if (dt > 0 && dq >= 0) out.push(dq / dt);
  }
  return out;
}

function Sparkline({ points, label }: { points: number[]; label: string }) {
  if (points.length < 2) return <span className="text-[rgba(0,0,0,0.55)]" title="No load history in this range">—</span>;
  const w = 88, h = 22;
  const max = Math.max(...points), min = Math.min(...points);
  const span = max - min || 1;
  const d = points.map((v, k) => `${((k / (points.length - 1)) * w).toFixed(1)},${(h - 2 - ((v - min) / span) * (h - 4)).toFixed(1)}`).join(' ');
  return (
    <span className="inline-flex items-center gap-2" title={label}>
      <svg width={w} height={h} role="img" aria-label={label}><polyline points={d} fill="none" stroke="#404040" strokeWidth="1.25" strokeLinejoin="round" /></svg>
      <span className="text-xs text-[rgba(0,0,0,0.6)] tabular-nums whitespace-nowrap">{Math.round(points[points.length - 1]).toLocaleString('en-US')}/s</span>
    </span>
  );
}

const IMPACT_ORDER = { high: 0, medium: 1, low: 2 } as const;
const VERDICT_TONE = { red: 'text-red-700', amber: 'text-amber-700', green: 'text-[#0b8f5a]', grey: 'text-[rgba(0,0,0,0.6)]' } as const;

function InventoryTab({
  inventory, agentStats, agentInstanceMetrics, metrics, agentTs, rangeHours, onSelect, onRemove, healthSnapshots, healthFilter, openFixesByInstance, onOpenFixes,
  checkedInstances, fixesLoaded,
}: {
  inventory: DbInstance[];
  agentStats: AgentQueryStat[];
  agentInstanceMetrics: AgentInstanceMetrics[];
  metrics: Record<string, DbMetrics>;
  agentTs: AgentTimeseries[];
  rangeHours: number;
  onSelect: (inst: DrawerInstance) => void;
  onRemove: () => void;
  healthSnapshots: DbHealthSnapshotDto[];
  healthFilter: string | null;
  /** Open findings per instance id (the same list as each database's Findings view). */
  openFixesByInstance: Map<string, Fix[]>;
  /** Databases with data to judge; the others read "No data", not "Healthy". */
  checkedInstances: Set<string>;
  /** False while the findings requests are still out. */
  fixesLoaded: boolean;
  onOpenFixes: (inst: DrawerInstance) => void;
}) {
  const [search, setSearch] = useState('');
  const [removing, setRemoving] = useState<string | null>(null);
  const [view, setView] = useState<'on' | 'off' | null>(null);
  const [engine, setEngine] = useState('');
  const [source, setSource] = useState('');
  const [region, setRegion] = useState('');

  const agentHosts = new Map<string, AgentQueryStat[]>();
  agentStats.forEach(st => {
    if (!st.dbHost) return;
    const matchesRds = inventory.some(i => i.endpoint && st.dbHost.startsWith(i.endpoint));
    if (!matchesRds) {
      const list = agentHosts.get(st.dbHost) ?? [];
      list.push(st);
      agentHosts.set(st.dbHost, list);
    }
  });

  const allRows: DrawerInstance[] = [
    ...inventory.map(i => ({ instanceId: i.instanceId, source: 'rds' as const, rdsData: i, engine: i.engine })),
    ...Array.from(agentHosts.entries()).map(([host, stats]) => ({
      instanceId: host,
      source: 'agent' as const,
      agentHost: host,
      engine: stats[0]?.dbEngine ?? 'unknown',
    })),
  ];
  const metricsFor = (row: DrawerInstance) => row.source === 'agent'
    ? agentInstanceMetrics.find(m => m.dbHost === row.agentHost)
    : agentInstanceMetrics.find(m => !!m.dbHost && !!row.rdsData?.endpoint && row.rdsData.endpoint.includes(m.dbHost.split(':')[0]));
  const seriesFor = (row: DrawerInstance, am: AgentInstanceMetrics | undefined) => agentTs.find(a =>
    (am && a.agentName === am.agentName && (!a.dbHost || a.dbHost === am.dbHost)) ||
    (!!row.agentHost && a.dbHost === row.agentHost) ||
    (!!row.rdsData?.endpoint && !!a.dbHost && row.rdsData.endpoint.includes(a.dbHost.split(':')[0])));
  const regionOf = (row: DrawerInstance, am?: AgentInstanceMetrics) => row.rdsData?.region ?? am?.region ?? '';
  const costOf = (row: DrawerInstance, am?: AgentInstanceMetrics) =>
    (row.rdsData?.estimatedMonthlyCost ?? 0) > 0 ? row.rdsData!.estimatedMonthlyCost
      : (am?.ec2HourlyPrice ?? 0) > 0 ? am!.ec2HourlyPrice! * 730 : undefined;

  const rows = allRows.map(row => {
    const am = metricsFor(row);
    return { row, am, onboarded: row.source === 'agent' || !!am, open: openFixesByInstance.get(row.instanceId) ?? [] };
  });
  const onCount = rows.filter(r => r.onboarded).length;
  const offCount = rows.length - onCount;
  const shownView = view ?? (onCount > 0 || offCount === 0 ? 'on' : 'off');
  const engines = [...new Set(rows.map(r => r.row.engine ?? '').filter(Boolean))].sort();
  const regions = [...new Set(rows.map(r => regionOf(r.row, r.am)).filter(Boolean))].sort();
  const q = search.trim().toLowerCase();
  const filtered = rows
    .filter(r => (shownView === 'on') === r.onboarded)
    .filter(r => !engine || r.row.engine === engine)
    .filter(r => !source || r.row.source === source)
    .filter(r => !region || regionOf(r.row, r.am) === region)
    .filter(r => !q || r.row.instanceId.toLowerCase().includes(q) || (r.row.engine ?? '').toLowerCase().includes(q) || regionOf(r.row, r.am).toLowerCase().includes(q))
    .filter(r => !healthFilter || healthSnapshots.find(h => h.instanceId === r.row.instanceId)?.status === healthFilter)
    // Worst first: what needs attention is at the top, then by name.
    .sort((a, b) => {
      const wa = a.open.length ? Math.min(...a.open.map(f => IMPACT_ORDER[f.impact])) : 3;
      const wb = b.open.length ? Math.min(...b.open.map(f => IMPACT_ORDER[f.impact])) : 3;
      return wa - wb || a.row.instanceId.localeCompare(b.row.instanceId);
    });

  const select = (value: string, onChange: (v: string) => void, all: string, options: string[], label: string) => (
    <select aria-label={label} value={value} onChange={e => onChange(e.target.value)}
      className="h-8 px-2 text-[12px] bg-white border border-[rgba(0,0,0,0.1)] rounded-md text-[rgba(0,0,0,0.75)] focus:outline-none focus:border-[rgba(0,0,0,0.25)]">
      <option value="">{all}</option>
      {options.map(o => <option key={o} value={o}>{o}</option>)}
    </select>
  );

  return (
    <div>
      <div className="flex items-center gap-1 mb-3" role="tablist" aria-label="Databases">
        {([['on', `Onboarded`, onCount], ['off', `Not onboarded`, offCount]] as const).map(([k, l, n]) => (
          <button key={k} role="tab" aria-selected={shownView === k} onClick={() => setView(k)}
            className={`h-8 px-3 rounded-md text-[12px] font-semibold ${shownView === k ? 'bg-[rgba(0,0,0,0.06)] text-[rgba(0,0,0,0.88)]' : 'text-[rgba(0,0,0,0.55)] hover:text-[rgba(0,0,0,0.75)]'}`}>
            {l} <span className="tabular-nums text-[rgba(0,0,0,0.55)] font-medium">{n}</span>
          </button>
        ))}
        <span className="ml-2 text-xs text-[rgba(0,0,0,0.55)]">
          {shownView === 'on' ? 'The agent is connected, so load, queries and tables are available.' : 'Found in the account, no agent yet: cost and security only. Open one to connect the agent.'}
        </span>
      </div>
      <div className="flex items-center gap-2 mb-4 flex-wrap">
        <div className="relative flex-1 min-w-[180px] max-w-xs">
          <Icon icon="mdi:magnify" width={15} className="absolute left-3 top-1/2 -translate-y-1/2 text-[rgba(0,0,0,0.55)]" />
          <input
            value={search}
            onChange={e => setSearch(e.target.value)}
            placeholder="Search databases"
            aria-label="Search databases"
            className="w-full h-8 pl-9 pr-3 text-[12px] bg-white border border-[rgba(0,0,0,0.1)] rounded-md text-[rgba(0,0,0,0.88)] placeholder-[rgba(0,0,0,0.3)] focus:outline-none focus:border-[rgba(0,0,0,0.25)]"
          />
        </div>
        {select(engine, setEngine, 'All engines', engines, 'Engine')}
        {select(source, setSource, 'All sources', ['rds', 'agent'], 'Source')}
        {select(region, setRegion, 'All regions', regions, 'Region')}
        <span className="text-xs text-[rgba(0,0,0,0.55)] tabular-nums">{filtered.length} of {shownView === 'on' ? onCount : offCount}</span>
        <button
          onClick={() => onSelect({ instanceId: '', source: 'agent', engine: 'mysql' })}
          className="ml-auto flex items-center gap-1.5 h-8 px-3.5 bg-[#1BE68B] hover:bg-[#12c574] text-[#04231a] rounded-lg text-[12px] font-semibold transition-colors"
        >
          <Icon icon="mdi:plus" width={14} /> Connect a Database
        </button>
      </div>
      <div className="bg-white rounded-xl border border-[rgba(0,0,0,0.08)] overflow-hidden">
        <div className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead>
              <tr className="border-b border-[rgba(0,0,0,0.06)]">
                {['Database', 'Health', `Load, ${rangeHours >= 168 ? `${Math.round(rangeHours / 24)} d` : `${rangeHours} h`}`, 'Connections', 'Cost/mo', 'Source', 'Region', ''].map(h => (
                  <th key={h} scope="col" className="text-left px-4 py-2.5 text-xs font-semibold text-[rgba(0,0,0,0.55)] uppercase tracking-wider whitespace-nowrap">{h}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {filtered.length === 0 ? (
                <tr>
                  <td colSpan={8}>
                    <div className="flex flex-col items-center justify-center py-14 gap-2">
                      <Icon icon="mdi:database-outline" width={22} color="rgba(0,0,0,0.3)" />
                      <p className="text-sm font-medium text-[rgba(0,0,0,0.55)]">
                        {shownView === 'on' && onCount === 0 ? 'No database has the agent yet' : 'No databases match'}
                      </p>
                    </div>
                  </td>
                </tr>
              ) : filtered.map(({ row, am, open }) => {
                const v = fixVerdict(open, { checked: checkedInstances.has(row.instanceId), loading: !fixesLoaded });
                const by = (['high', 'medium', 'low'] as const).map(k => [k, open.filter(f => f.impact === k).length] as const).filter(([, n]) => n > 0);
                const series = seriesFor(row, am);
                const qps = series ? qpsSeries(series.snapshots) : [];
                const ratio = am && am.maxConnections > 0 ? am.currentConnections / am.maxConnections : undefined;
                const cw = metrics[row.instanceId];
                const cost = costOf(row, am);
                const version = row.rdsData?.engineVersion ?? am?.version;
                return (
                  <tr key={row.instanceId} onClick={() => onSelect(row)}
                    tabIndex={0}
                    aria-label={`Open ${row.instanceId}`}
                    onKeyDown={e => { if (e.target === e.currentTarget && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); onSelect(row); } }}
                    className="group border-b border-[rgba(0,0,0,0.04)] last:border-0 hover:bg-[rgba(0,0,0,0.02)] focus-visible:bg-[rgba(0,0,0,0.03)] focus-visible:outline focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-[rgba(0,0,0,0.6)] cursor-pointer transition-colors">
                    <td className="px-4 py-3">
                      <div className="font-semibold text-[rgba(0,0,0,0.85)] whitespace-nowrap">
                        <span className="group-hover:underline underline-offset-2">{row.instanceId}</span>
                        {am?.dbName && <span className="ml-1.5 text-xs text-[rgba(0,0,0,0.55)] font-normal">({am.dbName})</span>}
                      </div>
                      <div className="text-xs text-[rgba(0,0,0,0.55)] whitespace-nowrap">
                        {[row.engine, version].filter(Boolean).join(' ')}{(row.rdsData?.instanceClass ?? am?.ec2InstanceType) ? ` · ${row.rdsData?.instanceClass ?? am?.ec2InstanceType}` : ''}
                      </div>
                    </td>
                    <td className="px-4 py-3 whitespace-nowrap" onClick={e => e.stopPropagation()}>
                      <button onClick={() => onOpenFixes(row)} title={`${v.word}: ${v.detail}`} className="text-left hover:underline underline-offset-2">
                        <span className={`block text-[12px] font-semibold ${VERDICT_TONE[v.tone]}`}>{v.word}</span>
                        <span className="block text-xs text-[rgba(0,0,0,0.55)]">
                          {by.length ? by.map(([k, n]) => `${n} ${k}`).join(' · ') : v.tone === 'grey' ? v.detail : 'No open findings'}
                        </span>
                      </button>
                    </td>
                    <td className="px-4 py-3">
                      {am || series
                        ? <Sparkline points={qps} label={`Queries per second, ${qps.length} points`} />
                        : <span className="text-xs text-[rgba(0,0,0,0.55)]">{cw ? `CPU ${Math.round(cw.avgCpuPercent)}% avg` : '—'}</span>}
                    </td>
                    <td className="px-4 py-3 whitespace-nowrap">
                      {ratio !== undefined ? (
                        <span className="inline-flex items-center gap-2" title={`Read ${am?.collectedAt ? new Date(am.collectedAt).toLocaleString() : 'at the last push'}`}>
                          <span className="h-1.5 w-14 rounded-full bg-[rgba(0,0,0,0.06)] overflow-hidden" aria-hidden>
                            <span className={`block h-full ${ratio >= 0.8 ? 'bg-red-600' : ratio >= 0.6 ? 'bg-amber-500' : 'bg-[rgba(0,0,0,0.55)]'}`} style={{ width: `${Math.max(3, Math.min(100, ratio * 100))}%` }} />
                          </span>
                          <span className={`text-[12px] tabular-nums ${ratio >= 0.8 ? 'text-red-700 font-semibold' : ratio >= 0.6 ? 'text-amber-700 font-semibold' : 'text-[rgba(0,0,0,0.75)]'}`}>
                            {am!.currentConnections} / {am!.maxConnections}
                          </span>
                        </span>
                      ) : cw ? (
                        <span className="text-[12px] text-[rgba(0,0,0,0.6)] tabular-nums" title="CloudWatch average over 7 days; the limit needs the agent">{Math.round(cw.avgConnections)} avg</span>
                      ) : <span className="text-[rgba(0,0,0,0.55)]">—</span>}
                    </td>
                    <td className="px-4 py-3 font-semibold text-[rgba(0,0,0,0.85)] whitespace-nowrap tabular-nums"
                      title={(row.rdsData?.estimatedMonthlyCost ?? 0) > 0 ? 'RDS list price estimate' : 'EC2 host list price estimate'}>
                      {cost !== undefined ? fmt$(cost) : <span className="text-[rgba(0,0,0,0.55)] font-normal">—</span>}
                    </td>
                    <td className="px-4 py-3"><SourcePill source={row.source} /></td>
                    <td className="px-4 py-3 text-[12px] text-[rgba(0,0,0,0.6)] whitespace-nowrap">{regionOf(row, am) || <span className="text-[rgba(0,0,0,0.55)]">—</span>}</td>
                    <td className="px-3 py-3" onClick={e => e.stopPropagation()}>
                      {row.source === 'rds' && (
                        <button
                          title="Remove from list (re-syncs with AWS)"
                          disabled={removing === row.instanceId}
                          onClick={async () => {
                            setRemoving(row.instanceId);
                            onRemove();
                            setRemoving(null);
                          }}
                          className="opacity-0 group-hover:opacity-100 p-1.5 rounded-lg text-[rgba(0,0,0,0.55)] hover:text-red-500 hover:bg-red-50 transition-all disabled:opacity-40"
                        >
                          {removing === row.instanceId
                            ? <i className="fas fa-spinner fa-spin text-xs" />
                            : <i className="fas fa-trash-can text-xs" />}
                        </button>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}

// ── Loading Skeleton ──────────────────────────────────────────────────────────

function LoadingSkeleton() {
  return (
    <div className="space-y-4">
      <div className="grid grid-cols-2 md:grid-cols-3 xl:grid-cols-6 gap-4">
        {Array.from({ length: 6 }).map((_, i) => (
          <div key={i} className="animate-pulse bg-white rounded-xl p-5 h-[96px] border border-[rgba(0,0,0,0.06)]">
            <div className="h-2.5 bg-[rgba(0,0,0,0.06)] rounded-full w-2/3 mb-3" />
            <div className="h-5 bg-[rgba(0,0,0,0.06)] rounded-full w-1/2" />
          </div>
        ))}
      </div>
      <div className="animate-pulse bg-white rounded-xl border border-[rgba(0,0,0,0.06)]">
        <div className="p-4 border-b border-[rgba(0,0,0,0.04)] flex gap-3">
          <div className="h-9 w-56 bg-[rgba(0,0,0,0.06)] rounded-md" />
          <div className="h-9 w-28 bg-[rgba(0,0,0,0.06)] rounded-full ml-auto" />
        </div>
        {Array.from({ length: 5 }).map((_, i) => (
          <div key={i} className="flex gap-4 px-4 py-3.5 border-b border-[rgba(0,0,0,0.04)] last:border-0">
            <div className="h-4 bg-[rgba(0,0,0,0.06)] rounded-full w-48" />
            <div className="h-4 bg-[rgba(0,0,0,0.06)] rounded-full w-16" />
            <div className="h-4 bg-[rgba(0,0,0,0.06)] rounded-full w-20" />
            <div className="h-4 bg-[rgba(0,0,0,0.06)] rounded-full w-24 ml-auto" />
          </div>
        ))}
      </div>
    </div>
  );
}

// ── Health Summary Card ───────────────────────────────────────────────────────

function HealthSummaryCard({ snapshots, onFilter }: {
  snapshots: DbHealthSnapshotDto[];
  onFilter: (status: string | null) => void;
}) {
  const critical = snapshots.filter(s => s.status === 'critical').length;
  const warning = snapshots.filter(s => s.status === 'warning').length;
  const healthy = snapshots.filter(s => s.status === 'healthy').length;
  if (snapshots.length === 0) return null;
  const pill = 'flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-white border border-[rgba(0,0,0,0.1)] hover:border-[rgba(0,0,0,0.3)] text-xs font-medium text-[rgba(0,0,0,0.65)] transition-colors';
  return (
    <div className="flex items-center gap-2 mb-4 flex-wrap">
      {critical > 0 && (
        <button onClick={() => onFilter('critical')} className={pill}>
          <span className="w-2 h-2 rounded-full bg-red-500" />{critical} critical
        </button>
      )}
      {warning > 0 && (
        <button onClick={() => onFilter('warning')} className={pill}>
          <span className="w-2 h-2 rounded-full bg-amber-500" />{warning} warning
        </button>
      )}
      {healthy > 0 && (
        <button onClick={() => onFilter(null)} className={pill}>
          <span className="w-2 h-2 rounded-full bg-[#1BE68B]" />{healthy} healthy
        </button>
      )}
    </div>
  );
}

// ── Page ──────────────────────────────────────────────────────────────────────

const DataOpsPage: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  const { setTitle, setActions, clearActions } = useTopbar();
  const [selectedInstance, setSelectedInstance] = useState<DrawerInstance | null>(null);
  // Where the instance view opens: Overview from a row, a fix's detail from the "fix first" list.
  const [drawerTarget, setDrawerTarget] = useState<{ tab: 'overview' | 'fixes'; fixId: string | null }>({ tab: 'overview', fixId: null });
  const openInstance = useCallback((inst: DrawerInstance, tab: 'overview' | 'fixes' = 'overview', fixId: string | null = null) => {
    setDrawerTarget({ tab, fixId });
    setSelectedInstance(inst);
  }, []);
  const [copiedEndpoint, setCopiedEndpoint] = useState(false);
  const [lastRefreshed, setLastRefreshed] = useState<Date>(new Date());
  const [instanceHealth, setInstanceHealth] = useState<{ score: number; status: 'healthy' | 'warning' | 'critical'; issues: string[] } | null>(null);

  const handleHealthChange = useCallback((h: { score: number; status: 'healthy' | 'warning' | 'critical'; issues: string[] }) => {
    setInstanceHealth(h);
  }, []);

  const [healthFilter, setHealthFilter] = useState<string | null>(null);

  const accountId = selectedAccountIds[0] ?? null;
  const {
    summary, inventory, metrics, costs, idle, rightsizing, snapshots, security, slowQueries,
    agentQueryStats, agentInstanceMetrics,
    healthSnapshots, dbAlerts,
    loading, error, refresh, fetchInstanceTimeseries, fetchAgentTimeseries, fetchAgentTableSizes,
    fetchAgentVacuumStats, fetchAgentUserActivity, fetchAgentIndexUsage, fetchAgentTableActivity,
  } = useDbOpsData(accountId);

  const [fixStatuses] = useFixStatuses(accountId ?? '');
  const fleetFixes = useFleetFixes({
    accountId, inventory, agentStats: agentQueryStats, agentInstanceMetrics, security, snapshots,
    fetchAgentVacuumStats, fetchAgentIndexUsage, fetchAgentTableActivity, fetchAgentUserActivity,
    enabled: !loading,
  });
  const openFleetFixes = fleetFixes.all.filter(f => shownStatus(f, fixStatuses).status === 'open');
  // One time range for the Fleet list and every instance view (review rule 2).
  const [rangeHours, setRangeHours] = useState(24);
  const [fleetTs, setFleetTs] = useState<AgentTimeseries[]>([]);
  useEffect(() => {
    if (!accountId || loading) return;
    let live = true;
    fetchAgentTimeseries(rangeHours).then(d => { if (live) setFleetTs(d ?? []); }).catch(() => { if (live) setFleetTs([]); });
    return () => { live = false; };
  }, [accountId, loading, rangeHours, fetchAgentTimeseries]);
  const openFixesByInstance = new Map<string, Fix[]>();
  for (const f of openFleetFixes) openFixesByInstance.set(f.instanceId, [...(openFixesByInstance.get(f.instanceId) ?? []), f]);
  const rowFor = (instanceId: string): DrawerInstance | null => {
    const rds = inventory.find(i => i.instanceId === instanceId);
    if (rds) return { instanceId: rds.instanceId, source: 'rds', rdsData: rds, engine: rds.engine };
    const stat = agentQueryStats.find(s => s.dbHost === instanceId);
    return stat ? { instanceId, source: 'agent', agentHost: instanceId, engine: stat.dbEngine } : null;
  };

  // Title: instance ID when selected, else 'DbOps'
  React.useEffect(() => {
    setTitle(selectedInstance ? (selectedInstance.instanceId || 'Connect Database') : 'DbOps');
    return () => setTitle('');
  }, [setTitle, selectedInstance]);

  // Actions: instance metadata + back btn when selected, else normal actions
  React.useEffect(() => {
    if (selectedInstance) {
      const rd = selectedInstance.rdsData;
      const engine = rd?.engine ?? selectedInstance.engine ?? 'unknown';
      const instanceIdle = idle.find(i => i.instanceId === selectedInstance.instanceId);
      const endpoint = rd?.endpoint ?? selectedInstance.agentHost ?? '';
      const h = instanceHealth;

      setActions(
        <div className="flex items-center gap-2">

          {/* ── Back ── */}
          <button
            onClick={() => { setSelectedInstance(null); setInstanceHealth(null); }}
            className="flex items-center gap-1.5 h-8 px-3 rounded-md text-xs font-medium
              bg-white border border-[rgba(0,0,0,0.1)] text-[rgba(0,0,0,0.55)]
              hover:text-[rgba(0,0,0,0.88)] hover:border-[rgba(0,0,0,0.25)] transition-colors"
          >
            <Icon icon="mdi:chevron-left" width={14} />
            Back
          </button>

          {/* ── Instance identity card ── */}
          <div className="flex items-center gap-2 h-8 px-3 rounded-md bg-white border border-[rgba(0,0,0,0.1)]">
            <Icon
              icon={selectedInstance.source === 'rds' ? 'mdi:database-outline' : 'mdi:server-outline'}
              width={13}
              color="rgba(0,0,0,0.45)"
            />
            <span className="text-xs text-[rgba(0,0,0,0.6)] font-medium">{engine}</span>
            <SourcePill source={selectedInstance.source} />
            {rd?.status && (
              <span className="flex items-center gap-1 text-xs font-medium text-[#0b8f5a]">
                <span className="w-1.5 h-1.5 rounded-full bg-[#1BE68B]" />
                {rd.status}
              </span>
            )}
            {DBOPS_IDLE_UI_ENABLED && instanceIdle && (
              <span className="inline-flex items-center gap-1 text-xs font-medium text-amber-600">
                <Icon icon="mdi:moon-waning-crescent" width={11} />Idle
              </span>
            )}
          </div>

          {/* ── Health score ── disabled: onHealthChange is gated by DBOPS_HEALTH_UI_ENABLED, so instanceHealth stays null and this never renders */}
          {h && (
            <div
              className={`flex items-center gap-2 h-8 px-2.5 rounded-md border
                ${h.status === 'healthy' ? 'bg-emerald-50 border-emerald-100'
                  : h.status === 'warning' ? 'bg-amber-50 border-amber-100'
                    : 'bg-red-50 border-red-100'}`}
              title={h.issues.length > 0 ? h.issues.join(' · ') : 'No issues detected'}
            >
              <div className="relative w-6 h-6 shrink-0">
                <svg className="w-6 h-6 -rotate-90" viewBox="0 0 28 28">
                  <circle cx="14" cy="14" r="10" fill="none" strokeWidth="2.5" stroke="currentColor"
                    className={h.status === 'healthy' ? 'text-emerald-200'
                      : h.status === 'warning' ? 'text-amber-200'
                        : 'text-red-200'} />
                  <circle cx="14" cy="14" r="10" fill="none" strokeWidth="2.5" stroke="currentColor"
                    strokeDasharray={`${2 * Math.PI * 10}`}
                    strokeDashoffset={`${2 * Math.PI * 10 * (1 - h.score / 100)}`}
                    strokeLinecap="round"
                    className={h.status === 'healthy' ? 'text-emerald-500' : h.status === 'warning' ? 'text-amber-500' : 'text-red-500'}
                    style={{ transition: 'stroke-dashoffset 1s ease' }}
                  />
                </svg>
                <div className="absolute inset-0 flex items-center justify-center">
                  <span className={`text-xs font-bold leading-none tabular-nums
                    ${h.status === 'healthy' ? 'text-emerald-700'
                      : h.status === 'warning' ? 'text-amber-700'
                        : 'text-red-700'}`}>{h.score}</span>
                </div>
              </div>
              <span className={`text-xs font-semibold
                ${h.status === 'healthy' ? 'text-emerald-700'
                  : h.status === 'warning' ? 'text-amber-700'
                    : 'text-red-700'}`}>
                {h.status === 'healthy' ? 'Healthy' : h.status === 'warning' ? 'Warning' : 'Critical'}
              </span>
            </div>
          )}

          {/* ── Issue chips ── */}
          {h && h.issues.length > 0 && (
            <div className="hidden md:flex items-center gap-1.5">
              {h.issues.slice(0, 2).map((issue, i) => (
                <span key={i} className={`inline-flex items-center gap-1.5 px-2 py-1 rounded-full border text-xs font-medium
                  ${h.status === 'critical'
                    ? 'bg-white border-red-200 text-red-600'
                    : 'bg-white border-amber-200 text-amber-600'}`}>
                  <span className="w-1.5 h-1.5 rounded-full bg-current inline-block" />
                  {issue}
                </span>
              ))}
              {h.issues.length > 2 && (
                <span className="text-xs text-[rgba(0,0,0,0.55)] font-medium">
                  +{h.issues.length - 2}
                </span>
              )}
            </div>
          )}

          {/* ── Meta strip (class · region · cost) ── */}
          <div className="hidden lg:flex items-center gap-1.5 text-xs text-[rgba(0,0,0,0.55)] font-medium">
            {rd?.instanceClass && (
              <span className="flex items-center gap-1">
                <Icon icon="mdi:chip" width={11} className="inline text-[rgba(0,0,0,0.55)]" />{rd.instanceClass}
              </span>
            )}
            {rd?.region && (
              <>
                <span className="text-[rgba(0,0,0,0.2)]">·</span>
                <span className="flex items-center gap-1">
                  <Icon icon="mdi:map-marker-outline" width={11} className="inline text-[rgba(0,0,0,0.55)]" />{rd.region}
                </span>
              </>
            )}
            {rd?.estimatedMonthlyCost !== undefined && (
              <>
                <span className="text-[rgba(0,0,0,0.2)]">·</span>
                <span className="font-semibold text-[rgba(0,0,0,0.75)] tabular-nums">
                  {fmt$(rd.estimatedMonthlyCost)}/mo
                </span>
              </>
            )}
          </div>

          {/* ── Vertical separator ── */}
          <span className="w-px h-5 bg-[rgba(0,0,0,0.1)] mx-0.5" />

          {/* ── Copy endpoint ── */}
          {endpoint && (
            <button
              onClick={() => {
                navigator.clipboard.writeText(endpoint);
                setCopiedEndpoint(true);
                setTimeout(() => setCopiedEndpoint(false), 2000);
              }}
              className={`flex items-center gap-1.5 h-8 px-3 rounded-md text-xs font-medium transition-colors
                ${copiedEndpoint
                  ? 'bg-emerald-50 border border-emerald-200 text-[#0b8f5a]'
                  : 'bg-white border border-[rgba(0,0,0,0.1)] text-[rgba(0,0,0,0.6)] hover:border-[rgba(0,0,0,0.25)] hover:text-[rgba(0,0,0,0.88)]'}`}
              title={`Copy: ${endpoint}`}
            >
              {copiedEndpoint ? <Icon icon="mdi:check" width={13} /> : <Icon icon="mdi:content-copy" width={13} />}
              <span>{copiedEndpoint ? 'Copied!' : 'Copy'}</span>
            </button>
          )}

          {/* ── Last-updated + Refresh ── */}
          <button
            onClick={() => { refresh(); setLastRefreshed(new Date()); }}
            disabled={loading}
            className="flex items-center justify-center w-8 h-8 rounded-md
              bg-white border border-[rgba(0,0,0,0.1)] text-[rgba(0,0,0,0.55)]
              hover:text-[rgba(0,0,0,0.88)] hover:border-[rgba(0,0,0,0.25)]
              transition-colors disabled:opacity-40"
            title={(() => {
              // Say when the agent last read the database, not when this page loaded.
              const read = agentInstanceMetrics
                .map(m => m.collectedAt).filter(Boolean)
                .sort().pop();
              return read
                ? `Refresh. Agent data read ${fmtAgo(read)} (${new Date(read).toLocaleString()}); page checked ${lastRefreshed.toLocaleTimeString()}.`
                : `Refresh. No agent data yet; page checked ${lastRefreshed.toLocaleTimeString()}.`;
            })()}
            aria-label="Refresh database data"
          >
            <Icon icon="mdi:refresh" width={14} className={loading ? 'animate-spin' : ''} />
          </button>

        </div>
      );
    } else {
      setInstanceHealth(null);
      setActions(
        <div className="flex items-center gap-2">
          <span className="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full border border-[rgba(0,0,0,0.1)] text-[rgba(0,0,0,0.55)] text-xs font-medium">
            <Icon icon="mdi:flask-outline" width={12} />
            Beta
          </span>
          {DBOPS_HEALTH_UI_ENABLED && <DbAlertPanel alerts={dbAlerts ?? []} />}
          <button
            onClick={refresh}
            disabled={loading}
            className="flex items-center gap-1.5 px-3 py-1.5 bg-white border border-[rgba(0,0,0,0.1)] text-[rgba(0,0,0,0.65)] hover:text-[rgba(0,0,0,0.88)] hover:border-[rgba(0,0,0,0.25)] rounded-md text-xs font-medium transition-colors disabled:opacity-50"
          >
            <Icon icon="mdi:refresh" width={14} className={loading ? 'animate-spin' : ''} />
            Refresh
          </button>
        </div>
      );
    }
    return () => clearActions();
  }, [setActions, clearActions, selectedInstance, accountId, summary, loading, refresh, idle, instanceHealth, copiedEndpoint, lastRefreshed, agentInstanceMetrics]);

  return (
    <main className="flex-1 flex flex-col min-h-screen">
      <div className={`flex-1 ${selectedInstance ? '' : 'p-6'}`}>

        {/* No account selected */}
        {!accountId && (
          <div className="text-center py-24 bg-white border border-[rgba(0,0,0,0.08)] rounded-xl">
            <div className="w-14 h-14 rounded-full bg-[rgba(0,0,0,0.03)] flex items-center justify-center mx-auto mb-4">
              <Icon icon="mdi:database-outline" width={26} color="rgba(0,0,0,0.35)" />
            </div>
            <h3 className="text-[15px] font-semibold text-[rgba(0,0,0,0.88)] mb-2">Select an AWS Account</h3>
            <p className="text-sm text-[rgba(0,0,0,0.55)] max-w-sm mx-auto leading-relaxed">
              Choose an AWS account from the sidebar to view database cost optimisation data.
            </p>
          </div>
        )}

        {/* Error */}
        {accountId && error && (
          <div className="mb-4 flex items-center gap-3 p-4 bg-red-50 border border-red-100 rounded-xl text-red-700 text-sm">
            <Icon icon="mdi:alert-circle-outline" width={18} color="#ef4444" className="flex-shrink-0" />
            <span className="flex-1">{error}</span>
            <button onClick={refresh} className="px-3 py-1 rounded-md bg-white border border-red-200 text-red-700 text-xs font-semibold hover:bg-red-100 transition-colors">Retry</button>
          </div>
        )}

        <AnimatePresence mode="wait">
          {accountId && loading && (
            <motion.div key="loading" initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }} transition={{ duration: 0.15 }}>
              <LoadingSkeleton />
            </motion.div>
          )}

          {accountId && !loading && selectedInstance && (
            <motion.div key="detail" initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -4 }} transition={{ duration: 0.18, ease: 'easeOut' }}>
              <DbInstanceDetailPage
                instance={selectedInstance}
                metrics={metrics[selectedInstance.instanceId]}
                agentStats={agentQueryStats}
                agentInstanceMetrics={agentInstanceMetrics}
                slowQueries={slowQueries?.queries ?? []}
                idle={idle}
                rightsizing={rightsizing}
                security={security}
                allSnapshots={snapshots}
                costs={costs}
                fetchTimeseries={fetchInstanceTimeseries}
                fetchAgentTimeseries={fetchAgentTimeseries}
                fetchAgentTableSizes={fetchAgentTableSizes}
                fetchAgentVacuumStats={fetchAgentVacuumStats}
                fetchAgentUserActivity={fetchAgentUserActivity}
                fetchAgentIndexUsage={fetchAgentIndexUsage}
                fetchAgentTableActivity={fetchAgentTableActivity}
                onConnected={async (inst) => { await refresh(); openInstance(inst); }}
                onAgentRemoved={async () => { setSelectedInstance(null); setInstanceHealth(null); await refresh(); }}
                onHealthChange={handleHealthChange}
                initialTab={drawerTarget.tab}
                initialFixId={drawerTarget.fixId}
                rangeHours={rangeHours}
                onRangeHoursChange={setRangeHours}
              />
            </motion.div>
          )}

          {accountId && !loading && !selectedInstance && !error && (
            <motion.div key="inventory" initial={{ opacity: 0, y: 10 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -4 }} transition={{ duration: 0.28, ease: [0.22, 1, 0.36, 1] }}>
              {(() => {
                // Augment backend summary with agent-only instances not in RDS inventory
                const agentOnlyHosts = new Set<string>();
                agentQueryStats.forEach(s => {
                  if (!s.dbHost) return;
                  const matchesRds = inventory.some(i => i.endpoint && s.dbHost.startsWith(i.endpoint));
                  if (!matchesRds) agentOnlyHosts.add(s.dbHost);
                });
                const agentOnlyCost = Array.from(agentOnlyHosts).reduce((sum, host) => {
                  const am = agentInstanceMetrics.find(m => m.dbHost === host);
                  return sum + (am?.ec2HourlyPrice ? am.ec2HourlyPrice * 730 : 0);
                }, 0);
                const combinedSummary = summary
                  ? { ...summary, totalInstances: summary.totalInstances + agentOnlyHosts.size, totalDbMonthlyCost: summary.totalDbMonthlyCost + agentOnlyCost }
                  : agentOnlyHosts.size > 0
                    ? { totalDbMonthlyCost: agentOnlyCost, totalPotentialSavings: 0, totalInstances: agentOnlyHosts.size, idleInstances: 0, idleSavingsPotential: 0, rightsizingCandidates: 0, rightsizingSavingsPotential: 0, snapshotWasteCost: 0, savingsPercentage: 0 }
                    : null;
                return (
                  <>
                    <div className="flex flex-wrap items-center justify-between gap-3 mb-3">
                      <p className="text-[12px] text-[rgba(0,0,0,0.55)]">
                        {combinedSummary ? `${combinedSummary.totalInstances} database${combinedSummary.totalInstances === 1 ? '' : 's'}` : 'No databases yet'}
                        {openFleetFixes.length > 0 ? `, ${openFleetFixes.length} open finding${openFleetFixes.length > 1 ? 's' : ''}` : ''}
                      </p>
                      <div className="flex items-center gap-2">
                        <div className="flex items-center gap-0.5 rounded-lg border border-[rgba(0,0,0,0.1)] bg-white p-0.5" role="group" aria-label="Time range">
                          {RANGE_HOURS.map(h => (
                            <button key={h} onClick={() => setRangeHours(h)} aria-pressed={rangeHours === h}
                              className={`h-7 px-2.5 rounded-md text-[12px] font-medium tabular-nums ${rangeHours === h ? 'bg-[rgba(0,0,0,0.85)] text-white' : 'text-[rgba(0,0,0,0.55)] hover:text-[rgba(0,0,0,0.85)]'}`}>
                              {rangeShort(h)}
                            </button>
                          ))}
                        </div>
                        <span className="text-[12px] text-[rgba(0,0,0,0.55)] whitespace-nowrap">{rangeLong(rangeHours)} · {timeZoneLabel()}</span>
                      </div>
                    </div>
                    {combinedSummary && <SummaryCards s={combinedSummary} agentOnlyHosts={agentOnlyHosts.size} />}
                  </>
                );
              })()}
              {DBOPS_HEALTH_UI_ENABLED && <HealthSummaryCard snapshots={healthSnapshots} onFilter={setHealthFilter} />}
              {(inventory.length > 0 || agentQueryStats.length > 0) && (
                <div className="mb-6">
                  <TopFixes
                    title="Top findings across your databases"
                    headerRight={(() => {
                      const high = openFleetFixes.filter(f => f.impact === 'high').length;
                      const dbs = new Set(openFleetFixes.filter(f => f.impact === 'high').map(f => f.instanceId)).size;
                      return (
                        <span className={`text-[12px] font-medium ${high ? 'text-red-700' : 'text-[rgba(0,0,0,0.55)]'}`}>
                          {openFleetFixes.length} open{high ? ` · ${high} high impact on ${dbs} database${dbs > 1 ? 's' : ''}` : ''}
                        </span>
                      );
                    })()}
                    fixes={openFleetFixes}
                    limit={5}
                    showInstance
                    note="Ranked by impact, then size"
                    onOpen={(f: Fix) => { const r = rowFor(f.instanceId); if (r) openInstance(r, 'fixes', f.id); }}
                    emptyText="No open findings across your databases in the latest data."
                  />
                </div>
              )}
              <InventoryTab inventory={inventory} agentStats={agentQueryStats} agentInstanceMetrics={agentInstanceMetrics}
                metrics={metrics} agentTs={fleetTs} rangeHours={rangeHours}
                onSelect={inst => openInstance(inst)} onRemove={refresh} healthSnapshots={healthSnapshots} healthFilter={healthFilter}
                openFixesByInstance={openFixesByInstance} onOpenFixes={inst => openInstance(inst, 'fixes')}
                checkedInstances={fleetFixes.hasData} fixesLoaded={fleetFixes.loaded} />
            </motion.div>
          )}
        </AnimatePresence>

      </div>
    </main>
  );
};

export default DataOpsPage;
