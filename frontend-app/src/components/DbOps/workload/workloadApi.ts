/**
 * Reads for DBOps workload views that come from the agent's history: load over time (average
 * active sessions by wait, statement and user), statement totals for a time window, and sample
 * statements. Each read is per database (dsnAlias), so two databases are never added together.
 */
import { fetchResult, type AgentQueryStat, type FetchResult } from '../../../hooks/useDbOpsData';

export type LoadSlice = 'wait' | 'query' | 'user';

export interface ActiveSessionPoint {
  dsnAlias: string;
  dbEngine: string;
  dbHost: string;
  /** Start of the bucket, ISO UTC with Z. */
  minute: string;
  samples: number;
  total: number;
  byWait: Record<string, number>;
  byEvent: Record<string, number>;
  byQuery: Record<string, number>;
  byUser: Record<string, number>;
}

export interface ActiveSessionSeries {
  agentName: string;
  dsnAlias: string;
  dbEngine: string;
  dbHost: string;
  bucketMinutes: number;
  points: ActiveSessionPoint[];
}

export interface QuerySample {
  dsnAlias: string;
  dbEngine: string;
  dbHost: string;
  queryId?: string;
  statement: string;
  database?: string;
  user?: string;
  application?: string;
  waitCategory: string;
  waitEvent?: string;
  durationMs: number;
  startedAt: string;
  seenAt: string;
}

/** A statement's counters for a time window instead of since the last statistics reset. */
export interface WindowedQueryStat extends AgentQueryStat {
  windowStart?: string | null;
  windowEnd?: string | null;
  windowPartial?: boolean;
  counterReset?: boolean;
}

export function fetchActiveSessions(accountId: string, hours: number): Promise<FetchResult<ActiveSessionSeries[]>> {
  return fetchResult<ActiveSessionSeries[]>(`/api/dbops/aws/${encodeURIComponent(accountId)}/agent-active-sessions?hours=${hours}`);
}

export function fetchQueryStatsWindow(accountId: string, hours: number): Promise<FetchResult<WindowedQueryStat[]>> {
  return fetchResult<WindowedQueryStat[]>(`/api/dbops/aws/${encodeURIComponent(accountId)}/agent-query-stats-window?hours=${hours}`);
}

export function fetchQuerySamples(accountId: string): Promise<FetchResult<QuerySample[]>> {
  return fetchResult<QuerySample[]>(`/api/dbops/aws/${encodeURIComponent(accountId)}/agent-query-samples`);
}

/** The key the agent uses for a statement in byQuery: the engine's statement id. */
export function statementKey(stat: { queryId?: string }): string | null {
  return stat.queryId && stat.queryId !== '0' ? stat.queryId : null;
}

/** Picks the series for one database: by host, then by alias. */
export function seriesFor<T extends { dbHost?: string; dsnAlias?: string }>(all: T[], host?: string, alias?: string): T | undefined {
  const hostname = (h?: string) => (h ?? '').split(':')[0];
  return all.find(s => !!host && s.dbHost === host)
    ?? all.find(s => !!host && hostname(s.dbHost) !== '' && hostname(s.dbHost) === hostname(host))
    ?? all.find(s => !!alias && s.dsnAlias === alias);
}

export interface StackedRow { ts: number; [series: string]: number }

/**
 * Turns points into chart rows for one slice: one column per series, in a fixed order (largest
 * over the range first, "(other)" and "Other" last). Missing values are 0 so stacks line up.
 */
export function stackRows(points: ActiveSessionPoint[], slice: LoadSlice): { rows: StackedRow[]; series: string[] } {
  const pick = (p: ActiveSessionPoint) => slice === 'wait' ? p.byWait : slice === 'query' ? p.byQuery : p.byUser;
  const totals = new Map<string, number>();
  for (const p of points) for (const [k, v] of Object.entries(pick(p) ?? {})) totals.set(k, (totals.get(k) ?? 0) + v);
  const restLast = (k: string) => k === '(other)' || k === 'Other' ? 1 : 0;
  const series = [...totals.keys()].sort((a, b) => restLast(a) - restLast(b) || (totals.get(b)! - totals.get(a)!) || a.localeCompare(b));
  const rows = points.map(p => {
    const row: StackedRow = { ts: Date.parse(p.minute) };
    const m = pick(p) ?? {};
    for (const s of series) row[s] = m[s] ?? 0;
    return row;
  });
  return { rows, series };
}

/** Wait categories always in this order, so colours stay put between charts. */
export const WAIT_ORDER = ['CPU', 'IO', 'Lock', 'Network', 'Other'];
