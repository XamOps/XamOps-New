/**
 * DBOps rules shared by every view, badge and finding, so one table is graded the same way
 * everywhere (review rule 3 "one number, one source" and rule 5 "severity from impact").
 */
import type { AgentIndexUsage, AgentQueryStat, AgentVacuumStat } from '../../hooks/useDbOpsData';

// ── Human units ────────────────────────────────────────────────────────────────
/** 7999092.84 ms reads "2 h 13 min"; 17.2 ms reads "17 ms". */
export function fmtDurationMs(ms: number): string {
  if (!Number.isFinite(ms) || ms <= 0) return '0 ms';
  if (ms < 10) return `${ms.toFixed(1)} ms`;
  if (ms < 1000) return `${Math.round(ms)} ms`;
  const s = ms / 1000;
  if (s < 10) return `${s.toFixed(1)} s`;
  if (s < 60) return `${Math.round(s)} s`;
  const min = s / 60;
  if (min < 10) return `${min.toFixed(1)} min`;
  if (min < 60) return `${Math.round(min)} min`;
  const totalMin = Math.round(min);
  const h = Math.floor(totalMin / 60);
  const m = totalMin % 60;
  if (h < 24) return m ? `${h} h ${m} min` : `${h} h`;
  const d = Math.floor(h / 24);
  const rh = h % 24;
  return rh ? `${d} d ${rh} h` : `${d} d`;
}

export function fmtBytes(n: number): string {
  if (!Number.isFinite(n) || n <= 0) return '0 B';
  if (n >= 1024 ** 4) return `${(n / 1024 ** 4).toFixed(1)} TB`;
  if (n >= 1024 ** 3) return `${(n / 1024 ** 3).toFixed(1)} GB`;
  if (n >= 1024 ** 2) return `${Math.round(n / 1024 ** 2)} MB`;
  if (n >= 1024) return `${Math.round(n / 1024)} KB`;
  return `${Math.round(n)} B`;
}

/** A share as a percentage that never reads above 100% (rounding can push a 100% share to 100.7%). */
export function fmtShare(part: number, whole: number, digits = 1): string {
  if (!(whole > 0)) return '—';
  const r = Math.min(1, Math.max(0, part / whole));
  return `${(r * 100).toFixed(r > 0 && r < 0.001 ? 2 : digits)}%`;
}

/** "3 min ago", "2 h ago", "4 d ago"; dates older than 60 days read as the date. */
export function fmtAgo(iso: string | undefined, now: number = Date.now()): string {
  if (!iso) return '—';
  const t = new Date(iso).getTime();
  if (!Number.isFinite(t)) return '—';
  const s = Math.max(0, (now - t) / 1000);
  if (s < 90) return 'just now';
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400 * 2) return `${Math.round(s / 3600)} h ago`;
  if (s < 86400 * 60) return `${Math.round(s / 86400)} d ago`;
  return new Date(t).toLocaleDateString();
}

/** The viewer's time zone as a short label, e.g. "IST" or "GMT+5:30". */
/** Zones whose usual short name en-US prints only as a GMT offset. */
const ZONE_ABBR: Record<string, string> = {
  'Asia/Kolkata': 'IST', 'Asia/Calcutta': 'IST', 'Asia/Dubai': 'GST', 'Asia/Singapore': 'SGT',
  'Asia/Tokyo': 'JST', 'Asia/Hong_Kong': 'HKT', 'Asia/Karachi': 'PKT',
  'Asia/Kathmandu': 'NPT', 'Asia/Colombo': 'IST',
};

export function timeZoneLabel(timeZone?: string, at: Date = new Date()): string {
  try {
    const zone = timeZone ?? Intl.DateTimeFormat().resolvedOptions().timeZone;
    const part = new Intl.DateTimeFormat('en-US', { timeZoneName: 'short', timeZone: zone }).formatToParts(at)
      .find(p => p.type === 'timeZoneName');
    const label = part?.value;
    if (label && !/^(GMT|UTC)[+-]/.test(label)) return label;
    return (zone && ZONE_ABBR[zone]) ?? label ?? 'local time';
  } catch {
    return 'local time';
  }
}

// ── Vacuum: grade on rows above the autovacuum trigger, not on % alone ─────────
/** PostgreSQL defaults; per-table overrides are not collected yet. */
export const AUTOVACUUM = { threshold: 50, scaleFactor: 0.2 } as const;
export const VACUUM_RULES = {
  /** Below this many dead rows a table is never worth a warning, whatever its ratio. */
  minDeadRows: 10_000,
  /** Critical once dead rows are this many times the trigger and at least this many rows. */
  criticalTriggerMultiple: 2,
  criticalMinDeadRows: 100_000,
} as const;

export type VacuumLevel = 'critical' | 'warning' | 'healthy';
export interface VacuumGrade {
  level: VacuumLevel;
  /** Dead rows at which autovacuum should start on this table. */
  trigger: number;
  /** Dead rows above the trigger (0 when under it). */
  overTrigger: number;
  reason: string;
}

export function vacuumGrade(v: Pick<AgentVacuumStat, 'nLiveTup' | 'nDeadTup'>): VacuumGrade {
  const live = Math.max(0, v.nLiveTup ?? 0);
  const dead = Math.max(0, v.nDeadTup ?? 0);
  const trigger = Math.round(AUTOVACUUM.threshold + AUTOVACUUM.scaleFactor * live);
  const overTrigger = Math.max(0, dead - trigger);
  if (dead > trigger && dead >= VACUUM_RULES.criticalMinDeadRows && dead >= trigger * VACUUM_RULES.criticalTriggerMultiple) {
    return { level: 'critical', trigger, overTrigger, reason: `${dead.toLocaleString('en-US')} dead rows, ${(dead / Math.max(1, trigger)).toFixed(1)}x the autovacuum trigger (${trigger.toLocaleString('en-US')}): autovacuum is not keeping up.` };
  }
  if (dead > trigger && dead >= VACUUM_RULES.minDeadRows) {
    return { level: 'warning', trigger, overTrigger, reason: `${dead.toLocaleString('en-US')} dead rows, above the autovacuum trigger of ${trigger.toLocaleString('en-US')}.` };
  }
  return {
    level: 'healthy', trigger, overTrigger,
    reason: dead <= trigger
      ? `Below the autovacuum trigger (${trigger.toLocaleString('en-US')} dead rows).`
      : `Only ${dead.toLocaleString('en-US')} dead rows; not worth a manual vacuum.`,
  };
}

/** Estimated bytes held by dead rows, when the table size is known. */
export function deadBytesEstimate(v: Pick<AgentVacuumStat, 'nLiveTup' | 'nDeadTup'>, tableBytes: number | undefined): number | undefined {
  const live = v.nLiveTup ?? 0;
  const dead = v.nDeadTup ?? 0;
  if (!tableBytes || live + dead <= 0) return undefined;
  return Math.round(tableBytes * (dead / (live + dead)));
}

// ── Indexes: never call a constraint index unused ──────────────────────────────
const CONSTRAINT_NAME = /(_pkey|_key|_uniq|_unique)$|^(pk_|uk_|uq_|ux_)|^primary$|unique/i;

/**
 * True when the index backs a primary key, unique or exclusion constraint. Agents from this
 * release report it; for older agents the usual constraint names are the fallback.
 */
export function indexEnforcesConstraint(x: Pick<AgentIndexUsage, 'indexName' | 'isUnique' | 'isPrimary' | 'backsConstraint'>): boolean {
  if (typeof x.isUnique === 'boolean' || typeof x.isPrimary === 'boolean') {
    return !!(x.isUnique || x.isPrimary || x.backsConstraint);
  }
  return CONSTRAINT_NAME.test(x.indexName);
}

/** No scans since the statistics were reset and safe to consider dropping. */
export function indexDropCandidate(x: AgentIndexUsage): boolean {
  return x.idxScan === 0 && !indexEnforcesConstraint(x);
}

// ── Queries: severity from share of DB time and the worst run ──────────────────
export const QUERY_RULES = {
  highShare: 0.20,
  mediumShare: 0.05,
  mediumAvgMs: 500,
  /** One run this long is worth a look even if the statement is rare. */
  mediumMaxMs: 60_000,
} as const;

export type QueryLevel = 'high' | 'medium' | 'low';
export interface QueryGrade { level: QueryLevel; share: number; reason: string }

export function queryGrade(s: Pick<AgentQueryStat, 'totalTimeSeconds' | 'avgTimeSeconds' | 'maxTimeSeconds'>, totalSeconds: number): QueryGrade {
  const share = totalSeconds > 0 ? Math.min(1, s.totalTimeSeconds / totalSeconds) : 0;
  const pct = `${(share * 100).toFixed(share < 0.1 ? 1 : 0)}% of DB time`;
  if (share >= QUERY_RULES.highShare) return { level: 'high', share, reason: pct };
  const maxMs = s.maxTimeSeconds * 1000;
  const avgMs = s.avgTimeSeconds * 1000;
  if (share >= QUERY_RULES.mediumShare) return { level: 'medium', share, reason: pct };
  if (avgMs >= QUERY_RULES.mediumAvgMs) return { level: 'medium', share, reason: `${fmtDurationMs(avgMs)} on average` };
  if (maxMs >= QUERY_RULES.mediumMaxMs) return { level: 'medium', share, reason: `one run took ${fmtDurationMs(maxMs)}` };
  return { level: 'low', share, reason: pct };
}

/** Rows that came back from pg_stat_statements without the statement text. */
export function isHiddenStatement(digest: string): boolean {
  return /^<insufficient privilege>$/i.test(digest.trim());
}
