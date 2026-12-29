import { describe, expect, it } from 'vitest';
import {
  fmtDurationMs, fmtShare, indexDropCandidate, indexEnforcesConstraint, isHiddenStatement, queryGrade, timeZoneLabel, vacuumGrade,
} from '../dbOpsRules';

describe('human units (review P0 #8)', () => {
  it('reads long durations as hours and minutes, short ones as ms', () => {
    expect(fmtDurationMs(7999092.84)).toBe('2 h 13 min');
    expect(fmtDurationMs(7586906)).toBe('2 h 6 min');
    expect(fmtDurationMs(17.2)).toBe('17 ms');
    expect(fmtDurationMs(4.31)).toBe('4.3 ms');
    expect(fmtDurationMs(5960)).toBe('6.0 s');
    expect(fmtDurationMs(42_000)).toBe('42 s');
    expect(fmtDurationMs(25 * 86_400_000)).toBe('25 d');
  });

  it('never shows a share above 100%', () => {
    expect(fmtShare(16.45, 16.33)).toBe('100.0%');
    expect(fmtShare(1, 4)).toBe('25.0%');
    expect(fmtShare(1, 0)).toBe('—');
  });
});

describe('vacuum grade from the autovacuum trigger (review P0 #5)', () => {
  it('never flags a tiny table, whatever its dead ratio', () => {
    // credit_requests on live: 4 live rows, 5 dead rows, 56% dead.
    expect(vacuumGrade({ nLiveTup: 4, nDeadTup: 5 }).level).toBe('healthy');
    expect(vacuumGrade({ nLiveTup: 10, nDeadTup: 9_000 }).level).toBe('healthy');
  });

  it('warns above the trigger and goes critical at twice it with real volume', () => {
    // trigger = 50 + 0.2 * 200,000 = 40,050
    expect(vacuumGrade({ nLiveTup: 200_000, nDeadTup: 39_000 }).level).toBe('healthy');
    expect(vacuumGrade({ nLiveTup: 200_000, nDeadTup: 45_000 })).toMatchObject({ level: 'warning', trigger: 40_050 });
    expect(vacuumGrade({ nLiveTup: 200_000, nDeadTup: 120_000 }).level).toBe('critical');
    // Twice the trigger but under 100,000 dead rows stays a warning.
    expect(vacuumGrade({ nLiveTup: 100_000, nDeadTup: 60_000 }).level).toBe('warning');
  });
});

describe('constraint indexes (review P0 #6)', () => {
  const idx = (indexName: string, extra: Record<string, unknown> = {}) => ({
    dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: 'h', schemaName: 'public', tableName: 't', indexName,
    idxScan: 0, idxTupRead: 0, idxTupFetch: 0, isUnused: true, indexSizeBytes: 1, ...extra,
  });

  it('uses the agent flags when present, names otherwise', () => {
    expect(indexEnforcesConstraint(idx('orders_status_idx', { isUnique: true, isPrimary: false }))).toBe(true);
    expect(indexEnforcesConstraint(idx('orders_pkey', { isUnique: false, isPrimary: false }))).toBe(false);
    expect(indexEnforcesConstraint(idx('orders_pkey'))).toBe(true);
    expect(indexEnforcesConstraint(idx('PRIMARY'))).toBe(true);
    expect(indexEnforcesConstraint(idx('idx_orders_created'))).toBe(false);
  });

  it('only offers unscanned, non-constraint indexes as drop candidates', () => {
    expect(indexDropCandidate(idx('idx_orders_created'))).toBe(true);
    expect(indexDropCandidate(idx('idx_orders_created', { idxScan: 3 }))).toBe(false);
    expect(indexDropCandidate(idx('users_email_key'))).toBe(false);
  });
});

describe('statement severity from impact (review rule 5)', () => {
  const s = (total: number, avg: number, max: number) => ({ totalTimeSeconds: total, avgTimeSeconds: avg, maxTimeSeconds: max });

  it('rates by share of DB time first', () => {
    expect(queryGrade(s(30, 0.01, 0.1), 100)).toMatchObject({ level: 'high', reason: '30% of DB time' });
    expect(queryGrade(s(6, 0.01, 0.1), 100).level).toBe('medium');
    expect(queryGrade(s(1, 0.01, 0.1), 100).level).toBe('low');
  });

  it('does not let a two-hour run hide as Info', () => {
    expect(queryGrade(s(1, 0.017, 7586.906), 1000)).toMatchObject({ level: 'medium', reason: 'one run took 2 h 6 min' });
    expect(queryGrade(s(1, 0.6, 1), 1000)).toMatchObject({ level: 'medium', reason: '600 ms on average' });
  });

  it('recognises statements hidden by missing privileges', () => {
    expect(isHiddenStatement('<insufficient privilege>')).toBe(true);
    expect(isHiddenStatement('SELECT 1')).toBe(false);
  });
});

describe('time zone label', () => {
  const winter = new Date('2026-01-15T12:00:00Z');
  it('names India time IST, not GMT+5:30', () => {
    expect(timeZoneLabel('Asia/Kolkata', winter)).toBe('IST');
    expect(timeZoneLabel('Asia/Calcutta', winter)).toBe('IST');
  });
  it('keeps the short name Intl already gives', () => {
    expect(timeZoneLabel('America/New_York', winter)).toBe('EST');
  });
  it('falls back to the offset for zones it does not know', () => {
    expect(timeZoneLabel('Asia/Kabul', winter)).toMatch(/^GMT\+4:30$/);
  });
});
