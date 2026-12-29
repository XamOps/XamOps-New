/**
 * Queries: one statement table (replaces the separate Slow Queries and Query Stats tabs).
 *
 * Every row is one pg_stat_statements / performance_schema digest the agent reports, ranked by its
 * share of total DB time. Severity comes from impact (share of time, average, worst run), not one
 * latency threshold. A row opens a side drawer with the full statement, its numbers, the related
 * findings and a plan command to copy. Nothing runs on the database from here.
 */
import { useEffect, useMemo, useRef, useState } from 'react';
import { Icon } from '@iconify/react';
import type { AgentQueryStat } from '../../../hooks/useDbOpsData';
import type { Fix } from '../fixes/dbOpsFixes';
import { ImpactLabel } from '../fixes/FixesView';
import { fmtAgo, fmtDurationMs, fmtShare, isHiddenStatement, queryGrade, type QueryGrade, type QueryLevel } from '../dbOpsRules';
import type { QuerySample } from '../workload/workloadApi';
import { tablesInStatement } from '../workload/sqlTables';

/** What the statement list covers: a time window (counters differenced between pushes) or totals since reset. */
export interface StatementWindow {
  hours: number;
  status: 'loading' | 'ok' | 'error';
  /** When the window's baseline was read (the start of the window, or later when history is shorter). */
  start?: string | null;
  partial?: boolean;
  reset?: boolean;
}

/** A table the agent reports, for the statement drawer's Tables section. */
export interface StatementTable {
  schema: string;
  table: string;
  rows?: number;
  totalSizeBytes?: number;
  seqScan?: number;
  idxScan?: number;
}

const rangeWords = (h: number) => (h >= 168 ? `${Math.round(h / 24)} days` : h === 1 ? 'hour' : `${h} hours`);
const fmtBytes = (b?: number) => {
  if (b === undefined || !(b >= 0)) return '—';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0; let v = b;
  while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
  return `${v < 10 && i > 0 ? v.toFixed(1) : Math.round(v)} ${u[i]}`;
};

type SortKey = 'share' | 'total' | 'calls' | 'avg' | 'max' | 'rows';
const PAGE = 25;

interface Row { s: AgentQueryStat; grade: QueryGrade; hidden: boolean }

export function gradeStatements(stats: AgentQueryStat[]): { rows: Row[]; totalSeconds: number; totalCalls: number } {
  const totalSeconds = stats.reduce((a, s) => a + Math.max(0, s.totalTimeSeconds), 0);
  const totalCalls = stats.reduce((a, s) => a + Math.max(0, s.callCount), 0);
  const rows = stats.map(s => ({ s, grade: queryGrade(s, totalSeconds), hidden: isHiddenStatement(s.queryDigest) }));
  return { rows, totalSeconds, totalCalls };
}

/** Rows returned per call: one decimal below 10 so 0.3 does not read as 0. */
export const fmtRowsPerCall = (rows: number, calls: number) => {
  if (!(calls > 0)) return '—';
  const r = rows / calls;
  return r < 10 ? r.toFixed(1) : Math.round(r).toLocaleString('en-US');
};

export function sortStatementRows(rows: Row[], key: SortKey, dir: 'desc' | 'asc'): Row[] {
  const m = dir === 'desc' ? 1 : -1;
  const v = (r: Row) => {
    switch (key) {
      case 'share': case 'total': return r.s.totalTimeSeconds;
      case 'calls': return r.s.callCount;
      case 'avg': return r.s.avgTimeSeconds;
      case 'max': return r.s.maxTimeSeconds;
      case 'rows': return r.s.callCount > 0 ? r.s.rowsSent / r.s.callCount : 0;
    }
  };
  return [...rows].sort((a, b) => m * (v(b) - v(a)));
}

const LEVELS: QueryLevel[] = ['high', 'medium', 'low'];
const LEVEL_NAME: Record<QueryLevel, string> = { high: 'High', medium: 'Medium', low: 'Low' };

export function QueriesView({ stats, engine, findings, onOpenFinding, totalQueries, uptimeSeconds, collectedAt, window: win, samples = [], tables = [], initialQueryId, onInitialHandled }: {
  stats: AgentQueryStat[];
  /** When set, stats are for this time window; otherwise they are totals since the statistics reset. */
  window?: StatementWindow;
  /** Recent executions from the agent's sampler, for this database. */
  samples?: QuerySample[];
  tables?: StatementTable[];
  /** Open this statement's drawer once (from the load chart). */
  initialQueryId?: string | null;
  onInitialHandled?: () => void;
  engine: string;
  findings: Fix[];
  onOpenFinding: (id: string) => void;
  /** The server's all-statement call counter (agent metrics), to show how much the list covers. */
  totalQueries?: number;
  uptimeSeconds?: number;
  collectedAt?: string;
}) {
  const pg = /postgres/i.test(engine);
  const [search, setSearch] = useState('');
  const [level, setLevel] = useState<QueryLevel | 'all'>('all');
  const [sortKey, setSortKey] = useState<SortKey>('share');
  const [sortDir, setSortDir] = useState<'desc' | 'asc'>('desc');
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<AgentQueryStat | null>(null);
  useEffect(() => {
    if (!initialQueryId) return;
    const hit = stats.find(s => s.queryId === initialQueryId);
    if (hit) { setOpen(hit); onInitialHandled?.(); }
  }, [initialQueryId, stats, onInitialHandled]);

  const { rows, totalSeconds, totalCalls } = useMemo(() => gradeStatements(stats), [stats]);
  const counts = useMemo(() => {
    const c: Record<QueryLevel, number> = { high: 0, medium: 0, low: 0 };
    rows.forEach(r => { c[r.grade.level] += 1; });
    return c;
  }, [rows]);
  const hiddenCount = rows.filter(r => r.hidden).length;

  const q = search.trim().toLowerCase();
  const filtered = sortStatementRows(
    rows.filter(r => (level === 'all' || r.grade.level === level) && (!q || r.s.queryDigest.toLowerCase().includes(q))),
    sortKey, sortDir,
  );
  const pages = Math.max(1, Math.ceil(filtered.length / PAGE));
  const pg0 = Math.min(page, pages - 1);
  const shown = filtered.slice(pg0 * PAGE, (pg0 + 1) * PAGE);
  useEffect(() => { setPage(0); }, [search, level, sortKey, sortDir]);

  const sortBy = (k: SortKey) => {
    if (k === sortKey) setSortDir(d => (d === 'desc' ? 'asc' : 'desc'));
    else { setSortKey(k); setSortDir('desc'); }
  };
  const findingsFor = (digest: string) => findings.filter(f => f.queryDigests?.includes(digest));

  const windowed = win?.status === 'ok';
  if (stats.length === 0 && windowed) {
    return (
      <div className="py-14 text-center space-y-1.5">
        <p className="text-sm font-medium text-[rgba(0,0,0,0.6)]">No statements ran in the last {rangeWords(win!.hours)}</p>
        <p className="text-[12px] text-[rgba(0,0,0,0.55)] max-w-md mx-auto leading-relaxed">
          None of the statements the agent tracks was called in this range. Pick a longer range at the top right.
        </p>
      </div>
    );
  }
  if (stats.length === 0) {
    return (
      <div className="py-14 text-center space-y-1.5">
        <p className="text-sm font-medium text-[rgba(0,0,0,0.6)]">No statement statistics yet</p>
        <p className="text-[12px] text-[rgba(0,0,0,0.55)] max-w-md mx-auto leading-relaxed">
          {pg
            ? 'The agent reads pg_stat_statements. Enable the extension (shared_preload_libraries = pg_stat_statements, then CREATE EXTENSION pg_stat_statements) and wait for the next push.'
            : 'The agent reads performance_schema statement digests. Check that performance_schema is ON and wait for the next push.'}
        </p>
      </div>
    );
  }

  const coverage = totalQueries && totalQueries >= totalCalls
    ? ` These ${stats.length} cover ${totalCalls.toLocaleString('en-US')} of the server's ${totalQueries.toLocaleString('en-US')} calls (${fmtShare(totalCalls, totalQueries, 0)}).`
    : '';
  const th = (k: SortKey, label: string, align: 'left' | 'right' = 'right', title?: string) => (
    <th scope="col" aria-sort={sortKey === k ? (sortDir === 'desc' ? 'descending' : 'ascending') : 'none'}
      className={`px-3 py-2.5 ${align === 'left' ? 'text-left' : 'text-right'} text-xs font-semibold text-[rgba(0,0,0,0.55)] whitespace-nowrap`}>
      <button onClick={() => sortBy(k)} title={title} className="inline-flex items-center gap-1 hover:text-[rgba(0,0,0,0.85)]">
        {label}
        <Icon icon={sortKey === k ? (sortDir === 'desc' ? 'mdi:arrow-down' : 'mdi:arrow-up') : 'mdi:swap-vertical'} width={11}
          className={sortKey === k ? 'text-[rgba(0,0,0,0.8)]' : 'text-[rgba(0,0,0,0.25)]'} />
      </button>
    </th>
  );

  return (
    <div className="space-y-4">
      <p className="text-[12px] text-[rgba(0,0,0,0.6)] leading-relaxed">
        {windowed ? (
          <>
            {stats.length} statements that ran in the last {rangeWords(win!.hours)}, ranked by share of {fmtDurationMs(totalSeconds * 1000)} of DB time.
            {win!.start ? ` Counted from ${new Date(win!.start).toLocaleString()} to ${collectedAt ? new Date(collectedAt).toLocaleString() : 'the last push'}.` : ''}
            {win!.partial ? ' The agent\'s history does not reach back to the start of the range for some statements, so they count from when it first saw them.' : ''}
            {win!.reset ? ' Statistics were reset inside the range, so some totals start at the reset.' : ''}
            {' '}Slowest run is since the statistics were reset.
          </>
        ) : (
          <>
            {stats.length} statements, ranked by share of {fmtDurationMs(totalSeconds * 1000)} of DB time. Totals are cumulative since the
            statistics were last reset{uptimeSeconds ? ` (server up ${fmtDurationMs(uptimeSeconds * 1000)})` : ''}, read {collectedAt ? new Date(collectedAt).toLocaleString() : 'at the last push'}.{coverage}
            {win?.status === 'error' ? ' The time range could not be loaded, so these are totals.' : ''}
            {win?.status === 'loading' ? ' Loading the totals for the selected range…' : ''}
          </>
        )}
      </p>

      {hiddenCount > 0 && (
        <div className="flex items-start gap-2.5 px-3.5 py-3 rounded-xl border border-[rgba(0,0,0,0.1)] bg-[rgba(0,0,0,0.02)] text-[12px] text-[rgba(0,0,0,0.7)] leading-relaxed">
          <Icon icon="mdi:lock-outline" width={14} className="mt-0.5 shrink-0" />
          <span>
            {hiddenCount} statement{hiddenCount > 1 ? 's' : ''} read "&lt;insufficient privilege&gt;": the agent's database user may not see other users' query text.
            {pg ? <> Grant it <code className="font-mono text-xs">pg_read_all_stats</code>: <code className="font-mono text-xs">GRANT pg_read_all_stats TO &lt;agent user&gt;;</code></> : ' Grant it SELECT on performance_schema.'}
          </span>
        </div>
      )}

      <div className="flex flex-wrap items-center gap-2">
        <div className="relative">
          <Icon icon="mdi:magnify" width={14} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-[rgba(0,0,0,0.55)]" />
          <input value={search} onChange={e => setSearch(e.target.value)} placeholder="Search statements"
            aria-label="Search statements"
            className="h-8 pl-8 pr-3 w-64 rounded-lg border border-[rgba(0,0,0,0.12)] text-[12px] focus:outline-none focus:border-[rgba(0,0,0,0.35)]" />
        </div>
        <div className="flex items-center gap-1" role="group" aria-label="Filter by severity">
          {(['all', ...LEVELS] as const).map(l => {
            const n = l === 'all' ? rows.length : counts[l];
            const on = level === l;
            return (
              <button key={l} onClick={() => setLevel(l)} aria-pressed={on}
                className={`h-8 px-2.5 rounded-lg border text-[12px] font-medium tabular-nums ${on ? 'border-[rgba(0,0,0,0.8)] bg-[rgba(0,0,0,0.85)] text-white' : 'border-[rgba(0,0,0,0.12)] text-[rgba(0,0,0,0.7)] hover:bg-[rgba(0,0,0,0.03)]'}`}>
                {l === 'all' ? 'All' : LEVEL_NAME[l]} {n}
              </button>
            );
          })}
        </div>
      </div>

      <div className="bg-white border border-[rgba(0,0,0,0.08)] rounded-xl overflow-x-auto">
        <table className="w-full text-[12px]">
          <thead className="border-b border-[rgba(0,0,0,0.06)] bg-[rgba(0,0,0,0.015)]">
            <tr>
              <th scope="col" className="px-3 py-2.5 text-left text-xs font-semibold text-[rgba(0,0,0,0.55)] w-[84px]">Severity</th>
              <th scope="col" className="px-3 py-2.5 text-left text-xs font-semibold text-[rgba(0,0,0,0.55)]">Statement</th>
              {th('share', 'Share of time', 'left', 'This statement\'s share of total execution time across the listed statements')}
              {th('total', 'Total')}
              {th('calls', 'Calls')}
              {th('avg', 'Avg')}
              {th('max', 'Max')}
              {th('rows', 'Rows/call')}
              {pg
                ? <th scope="col" className="px-3 py-2.5 text-right text-xs font-semibold text-[rgba(0,0,0,0.55)]">Cache hit</th>
                : <th scope="col" className="px-3 py-2.5 text-right text-xs font-semibold text-[rgba(0,0,0,0.55)]">Index</th>}
            </tr>
          </thead>
          <tbody>
            {shown.map(r => {
              const s = r.s;
              const hits = s.sharedBlksHit + s.sharedBlksRead;
              return (
                <tr key={s.queryDigest} onClick={() => setOpen(s)} tabIndex={0}
                  onKeyDown={e => { if (e.key === 'Enter') setOpen(s); }}
                  className="border-b border-[rgba(0,0,0,0.04)] last:border-0 hover:bg-[rgba(0,0,0,0.02)] cursor-pointer focus:outline-none focus:bg-[rgba(0,0,0,0.03)]">
                  <td className="px-3 py-2.5 align-top" title={r.grade.reason}><ImpactLabel impact={r.grade.level} /></td>
                  <td className="px-3 py-2.5 align-top max-w-[420px]">
                    <span className={`block font-mono text-xs truncate ${r.hidden ? 'text-[rgba(0,0,0,0.55)] italic' : 'text-[rgba(0,0,0,0.85)]'}`}>{s.queryDigest}</span>
                    {findingsFor(s.queryDigest).length > 0 && (
                      <span className="text-xs text-[rgba(0,0,0,0.55)]">{findingsFor(s.queryDigest).length} finding{findingsFor(s.queryDigest).length > 1 ? 's' : ''}</span>
                    )}
                  </td>
                  <td className="px-3 py-2.5 align-top min-w-[120px]">
                    <div className="flex items-center gap-2">
                      <div className="h-1.5 w-16 rounded-full bg-[rgba(0,0,0,0.06)] overflow-hidden" aria-hidden>
                        <div className="h-full bg-[rgba(0,0,0,0.6)]" style={{ width: `${Math.max(2, r.grade.share * 100)}%` }} />
                      </div>
                      <span className="tabular-nums text-[rgba(0,0,0,0.75)]">{fmtShare(s.totalTimeSeconds, totalSeconds)}</span>
                    </div>
                  </td>
                  <td className="px-3 py-2.5 align-top text-right tabular-nums whitespace-nowrap">{fmtDurationMs(s.totalTimeSeconds * 1000)}</td>
                  <td className="px-3 py-2.5 align-top text-right tabular-nums">{s.callCount.toLocaleString('en-US')}</td>
                  <td className="px-3 py-2.5 align-top text-right tabular-nums whitespace-nowrap">{fmtDurationMs(s.avgTimeSeconds * 1000)}</td>
                  <td className="px-3 py-2.5 align-top text-right tabular-nums whitespace-nowrap">{fmtDurationMs(s.maxTimeSeconds * 1000)}</td>
                  <td className="px-3 py-2.5 align-top text-right tabular-nums">{fmtRowsPerCall(s.rowsSent, s.callCount)}</td>
                  <td className="px-3 py-2.5 align-top text-right tabular-nums">
                    {pg ? (hits > 0 ? fmtShare(s.sharedBlksHit, hits) : '—') : (s.noIndexUsed ? <span className="text-amber-700 font-medium">None used</span> : 'Used')}
                  </td>
                </tr>
              );
            })}
            {shown.length === 0 && (
              <tr><td colSpan={9} className="px-3 py-8 text-center text-[12px] text-[rgba(0,0,0,0.55)]">No statements match.</td></tr>
            )}
          </tbody>
        </table>
      </div>
      {pages > 1 && (
        <div className="flex items-center justify-between text-xs text-[rgba(0,0,0,0.55)]">
          <span className="tabular-nums">{pg0 * PAGE + 1}–{Math.min(filtered.length, (pg0 + 1) * PAGE)} of {filtered.length}</span>
          <div className="flex gap-1">
            <button disabled={pg0 === 0} onClick={() => setPage(pg0 - 1)} className="h-7 px-2 rounded border border-[rgba(0,0,0,0.12)] disabled:opacity-30">Previous</button>
            <button disabled={pg0 >= pages - 1} onClick={() => setPage(pg0 + 1)} className="h-7 px-2 rounded border border-[rgba(0,0,0,0.12)] disabled:opacity-30">Next</button>
          </div>
        </div>
      )}

      {open && (
        <StatementDrawer stat={open} pg={pg} totalSeconds={totalSeconds} findings={findingsFor(open.queryDigest)}
          samples={samples.filter(x => !!open.queryId && x.queryId === open.queryId && x.dsnAlias === open.dsnAlias)}
          tables={tables} windowHours={windowed ? win!.hours : undefined}
          onOpenFinding={id => { setOpen(null); onOpenFinding(id); }} onClose={() => setOpen(null)} />
      )}
    </div>
  );
}

function StatementDrawer({ stat: s, pg, totalSeconds, findings, onOpenFinding, onClose, samples, tables, windowHours }: {
  stat: AgentQueryStat; pg: boolean; totalSeconds: number; findings: Fix[];
  samples: QuerySample[]; tables: StatementTable[]; windowHours?: number;
  onOpenFinding: (id: string) => void; onClose: () => void;
}) {
  const [copied, setCopied] = useState<'sql' | 'plan' | null>(null);
  const closeRef = useRef<HTMLButtonElement>(null);
  // Move focus into the drawer when it opens, and give it back to the row that opened it on close.
  useEffect(() => {
    const opener = document.activeElement as HTMLElement | null;
    closeRef.current?.focus();
    return () => { opener?.focus?.(); };
  }, []);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);
  const grade = queryGrade(s, totalSeconds);
  const hits = s.sharedBlksHit + s.sharedBlksRead;
  const hidden = isHiddenStatement(s.queryDigest);
  const plan = pg ? `EXPLAIN (ANALYZE, BUFFERS)\n${s.queryDigest};` : `EXPLAIN ANALYZE\n${s.queryDigest};`;
  const copy = (what: 'sql' | 'plan', text: string) => {
    navigator.clipboard?.writeText(text).then(() => { setCopied(what); setTimeout(() => setCopied(null), 1500); }).catch(() => {});
  };
  const named = useMemo(() => tablesInStatement(hidden ? '' : s.queryDigest), [hidden, s.queryDigest]);
  const tableRows = named.map(name => {
    const [a, b] = name.includes('.') ? [name.slice(0, name.lastIndexOf('.')), name.slice(name.lastIndexOf('.') + 1)] : [null, name];
    const hit = tables.find(t => t.table.toLowerCase() === b.toLowerCase() && (!a || t.schema.toLowerCase() === a.split('.').pop()!.toLowerCase()));
    return { name, hit };
  });
  const stat = (label: string, value: string) => (
    <div className="px-3 py-2 rounded-lg bg-[rgba(0,0,0,0.025)]">
      <div className="text-xs uppercase tracking-wide text-[rgba(0,0,0,0.55)]">{label}</div>
      <div className="text-[13px] font-semibold text-[rgba(0,0,0,0.85)] tabular-nums">{value}</div>
    </div>
  );
  return (
    <div className="fixed inset-0 z-50 flex justify-end" role="dialog" aria-modal="true" aria-label="Statement details">
      <button aria-label="Close" tabIndex={-1} onClick={onClose} className="absolute inset-0 bg-black/20" />
      <aside className="relative w-full max-w-[560px] h-full bg-white shadow-xl border-l border-[rgba(0,0,0,0.08)] overflow-y-auto">
        <div className="sticky top-0 bg-white border-b border-[rgba(0,0,0,0.06)] px-5 py-3.5 flex items-center justify-between gap-3">
          <div className="flex items-center gap-3 min-w-0">
            <ImpactLabel impact={grade.level} />
            <span className="text-[12px] text-[rgba(0,0,0,0.55)] truncate">{grade.reason}</span>
          </div>
          <button ref={closeRef} onClick={onClose} aria-label="Close statement details" className="p-1 rounded hover:bg-[rgba(0,0,0,0.05)]"><Icon icon="mdi:close" width={16} /></button>
        </div>
        <div className="px-5 py-4 space-y-5">
          <section className="space-y-2">
            <div className="flex items-center justify-between">
              <h4 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">Statement</h4>
              {!hidden && (
                <button onClick={() => copy('sql', s.queryDigest)} className="h-7 px-2.5 rounded-md border border-[rgba(0,0,0,0.15)] text-xs font-semibold inline-flex items-center gap-1">
                  <Icon icon={copied === 'sql' ? 'mdi:check' : 'mdi:content-copy'} width={12} />{copied === 'sql' ? 'Copied' : 'Copy SQL'}
                </button>
              )}
            </div>
            <pre className="bg-[#171717] text-[#F5F5F5] rounded-lg px-4 py-3 text-[11.5px] leading-relaxed font-mono whitespace-pre-wrap break-words">{s.queryDigest}</pre>
          </section>
          <section className="grid grid-cols-3 gap-2">
            {stat('Share of time', fmtShare(s.totalTimeSeconds, totalSeconds))}
            {stat(windowHours ? `Total time, ${rangeWords(windowHours)}` : 'Total time', fmtDurationMs(s.totalTimeSeconds * 1000))}
            {stat(windowHours ? `Calls, ${rangeWords(windowHours)}` : 'Calls', s.callCount.toLocaleString('en-US'))}
            {stat('Average', fmtDurationMs(s.avgTimeSeconds * 1000))}
            {stat('Slowest run', fmtDurationMs(s.maxTimeSeconds * 1000))}
            {stat('Rows per call', fmtRowsPerCall(s.rowsSent, s.callCount))}
            {pg && stat('Cache hit', hits > 0 ? fmtShare(s.sharedBlksHit, hits) : '—')}
            {pg && stat('Blocks from disk', s.sharedBlksRead.toLocaleString('en-US'))}
            {!pg && stat('Rows examined', s.rowsExamined.toLocaleString('en-US'))}
            {!pg && stat('Lock wait', fmtDurationMs(s.lockTimeSeconds * 1000))}
            {!pg && stat('Index', s.noIndexUsed ? 'None used' : 'Used')}
          </section>
          <section className="space-y-2" aria-labelledby="stmt-samples">
            <h4 id="stmt-samples" className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">Recent executions</h4>
            {!s.queryId ? (
              <p className="text-[12px] text-[rgba(0,0,0,0.55)]">Update the agent on this database&apos;s server to see recent executions: this version does not send statement ids.</p>
            ) : samples.length === 0 ? (
              <p className="text-[12px] text-[rgba(0,0,0,0.55)]">
                The agent has not caught this statement running yet. It reads running sessions every 10 seconds, so a statement that finishes in
                a few milliseconds is seen only when it runs often.
              </p>
            ) : (
              <>
                <ul className="divide-y divide-[rgba(0,0,0,0.05)] border border-[rgba(0,0,0,0.08)] rounded-lg">
                  {samples.slice(0, 5).map((x, i) => (
                    <li key={`${x.startedAt}-${i}`} className="px-3 py-2.5 space-y-1">
                      <div className="flex flex-wrap items-center gap-x-3 gap-y-0.5 text-[12px] text-[rgba(0,0,0,0.7)]">
                        <span className="font-semibold text-[rgba(0,0,0,0.88)] tabular-nums">{fmtDurationMs(x.durationMs)}{x.durationMs > 0 ? ' so far' : ''}</span>
                        <span>{fmtAgo(x.seenAt)}</span>
                        {x.user && <span>user {x.user}</span>}
                        {x.application && <span>{x.application}</span>}
                        <span className={x.waitCategory === 'Lock' ? 'text-amber-700 font-medium' : ''}>
                          {x.waitCategory === 'CPU' ? 'on CPU' : `waiting: ${x.waitCategory}${x.waitEvent ? ` (${x.waitEvent})` : ''}`}
                        </span>
                      </div>
                      <pre className="font-mono text-xs text-[rgba(0,0,0,0.75)] whitespace-pre-wrap break-words">{x.statement}</pre>
                    </li>
                  ))}
                </ul>
                <p className="text-xs text-[rgba(0,0,0,0.55)]">
                  &quot;So far&quot; is how long it had been running when last seen. The agent replaces values with ? before it sends a statement.
                </p>
              </>
            )}
          </section>
          {named.length > 0 && (
            <section className="space-y-2" aria-labelledby="stmt-tables">
              <h4 id="stmt-tables" className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">Tables it touches</h4>
              <table className="w-full text-[12px]">
                <thead>
                  <tr className="text-left text-[rgba(0,0,0,0.55)]">
                    <th scope="col" className="py-1 font-medium">Table</th>
                    <th scope="col" className="py-1 font-medium text-right">Rows</th>
                    <th scope="col" className="py-1 font-medium text-right">Size</th>
                    <th scope="col" className="py-1 font-medium text-right" title="Sequential scans versus index scans since the statistics were reset">Full scans</th>
                  </tr>
                </thead>
                <tbody>
                  {tableRows.map(({ name, hit }) => {
                    const scans = hit && hit.seqScan !== undefined && hit.idxScan !== undefined && hit.seqScan + hit.idxScan > 0
                      ? fmtShare(hit.seqScan, hit.seqScan + hit.idxScan, 0) : '—';
                    return (
                      <tr key={name} className="border-t border-[rgba(0,0,0,0.05)]">
                        <td className="py-1.5 font-mono text-xs text-[rgba(0,0,0,0.85)]">{name}</td>
                        <td className="py-1.5 text-right tabular-nums">{hit?.rows !== undefined ? hit.rows.toLocaleString('en-US') : '—'}</td>
                        <td className="py-1.5 text-right tabular-nums">{fmtBytes(hit?.totalSizeBytes)}</td>
                        <td className="py-1.5 text-right tabular-nums">{scans}</td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
              <p className="text-xs text-[rgba(0,0,0,0.55)]">
                Read from the statement text. A dash means the table is not in the agent&apos;s table list, which keeps the largest tables only.
              </p>
            </section>
          )}
          <section className="space-y-2">
            <h4 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">Findings</h4>
            {findings.length === 0
              ? <p className="text-[12px] text-[rgba(0,0,0,0.55)]">No finding is about this statement.</p>
              : findings.map(f => (
                <button key={f.id} onClick={() => onOpenFinding(f.id)}
                  className="w-full text-left px-3 py-2.5 rounded-lg border border-[rgba(0,0,0,0.08)] hover:bg-[rgba(0,0,0,0.02)] flex items-center gap-3">
                  <ImpactLabel impact={f.impact} />
                  <span className="text-[12px] font-semibold text-[rgba(0,0,0,0.85)] truncate">{f.title}</span>
                </button>
              ))}
          </section>
          {!hidden && (
            <section className="space-y-2">
              <div className="flex items-center justify-between">
                <h4 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">See the plan</h4>
                <button onClick={() => copy('plan', plan)} className="h-7 px-2.5 rounded-md border border-[rgba(0,0,0,0.15)] text-xs font-semibold inline-flex items-center gap-1">
                  <Icon icon={copied === 'plan' ? 'mdi:check' : 'mdi:content-copy'} width={12} />{copied === 'plan' ? 'Copied' : 'Copy command'}
                </button>
              </div>
              <pre className="bg-[rgba(0,0,0,0.03)] rounded-lg px-4 py-3 text-xs leading-relaxed font-mono whitespace-pre-wrap break-words text-[rgba(0,0,0,0.75)]">{plan}</pre>
              <p className="text-xs text-[rgba(0,0,0,0.55)] leading-relaxed">
                Replace {pg ? '$1, $2 …' : 'each ?'} with real values first. ANALYZE runs the statement, so wrap an UPDATE or DELETE in BEGIN; … ROLLBACK;. XamOps does not run plans on your database.
              </p>
            </section>
          )}
        </div>
      </aside>
    </div>
  );
}
