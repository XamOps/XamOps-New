import { describe, it, expect, beforeEach } from 'vitest';
import { buildFixes, rankFixes, hostMatcher, type FixInputs } from '../dbOpsFixes';
import { readFixStatuses, shownStatus, writeFixStatus } from '../fixStatus';
import type { AgentLockWait, AgentQueryStat } from '../../../../hooks/useDbOpsData';

const HOST = 'db-1.abc.us-east-1.rds.amazonaws.com';
const at = '2026-12-28T10:00:00Z';

const base = (over: Partial<FixInputs> = {}): FixInputs => ({
  instanceId: 'db-1', engine: 'postgres', cloud: 'aws', region: 'us-east-1',
  queryStats: [], vacuumStats: [], indexUsage: [], tableActivity: [], userActivity: [],
  lockWaits: [], security: [], snapshots: [], ...over,
});

const stat = (queryDigest: string, over: Partial<AgentQueryStat> = {}): AgentQueryStat => ({
  dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: HOST, queryDigest, callCount: 1000,
  totalTimeSeconds: 100, avgTimeSeconds: 0.1, maxTimeSeconds: 1, rowsExamined: 0, rowsSent: 10,
  sharedBlksHit: 0, sharedBlksRead: 0, noIndexUsed: false, lockTimeSeconds: 0, collectedAt: at, ...over,
});

describe('buildFixes: PostgreSQL missing index (pg_stat_user_tables full scans)', () => {
  const table = { dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: HOST, schemaName: 'public', tableName: 'audit_logs',
    seqScan: 4_000, seqTupRead: 1_800_000_000, idxScan: 120, idxTupFetch: 0, nTupIns: 0, nTupUpd: 0, nTupDel: 0, nTupHotUpd: 0, collectedAt: at };

  it('proposes CREATE INDEX CONCURRENTLY from the busiest statement on the table', () => {
    const fixes = buildFixes(base({
      tableActivity: [table],
      queryStats: [stat('DELETE FROM audit_logs WHERE created_at < $1 AND tenant_id = $2', { totalTimeSeconds: 48 })],
    }));
    const f = fixes.find(x => x.id === 'db-1|seqscan|public.audit_logs')!;
    expect(f.impact).toBe('high');
    expect(f.candidate).toBe(true);
    expect(f.title).toBe('Add an index on audit_logs (tenant_id, created_at)');
    expect(f.command).toContain('CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_audit_logs_tenant_id_created_at');
    expect(f.command).toContain('ON public.audit_logs (tenant_id, created_at);');
  });

  it('falls back to finding the statement when none can be read safely', () => {
    const f = buildFixes(base({ tableActivity: [table], queryStats: [stat('SELECT * FROM audit_logs WHERE a = $1 OR b = $2')] }))[0];
    expect(f.candidate).toBe(false);
    expect(f.command).toContain('FROM pg_stat_statements');
  });

  it('ignores small tables and index-driven tables', () => {
    expect(buildFixes(base({ tableActivity: [{ ...table, seqTupRead: 50_000, seqScan: 100 }] }))).toEqual([]);
    expect(buildFixes(base({ tableActivity: [{ ...table, idxScan: table.seqScan * 200 }] }))).toEqual([]);
  });

  it('does not also raise a slow-statement fix for the statement it indexed', () => {
    const q = 'DELETE FROM audit_logs WHERE created_at < $1 AND tenant_id = $2';
    const fixes = buildFixes(base({ tableActivity: [table], queryStats: [stat(q, { avgTimeSeconds: 0.9, callCount: 84 })] }));
    expect(fixes.filter(x => x.type === 'Query')).toEqual([]);
  });
});

describe('buildFixes: other rules', () => {
  it('drops large unused indexes but never constraint-looking ones', () => {
    const idx = (indexName: string, indexSizeBytes: number) => ({ dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: HOST, schemaName: 'public',
      tableName: 'orders', indexName, idxScan: 0, idxTupRead: 0, idxTupFetch: 0, isUnused: true, indexSizeBytes, collectedAt: at });
    const fixes = buildFixes(base({ indexUsage: [idx('idx_orders_legacy', 128 * 1024 ** 2), idx('orders_pkey', 900 * 1024 ** 2), idx('orders_email_key', 50 * 1024 ** 2), idx('idx_tiny', 1024)] }));
    expect(fixes.map(f => f.id)).toEqual(['db-1|index-unused|public.idx_orders_legacy']);
    expect(fixes[0].command).toBe('DROP INDEX CONCURRENTLY IF EXISTS public.idx_orders_legacy;');
  });

  it('vacuums tables over 20% dead with enough dead rows, using the agent 0-1 ratio', () => {
    const v = (tableName: string, nLiveTup: number, nDeadTup: number) => ({ dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: HOST, schemaName: 'public',
      tableName, nLiveTup, nDeadTup, deadTupRatio: nDeadTup / (nLiveTup + nDeadTup), lastAutoVacuum: at, lastAnalyze: at, collectedAt: at });
    const fixes = buildFixes(base({ vacuumStats: [v('events', 400_000, 600_000), v('users', 284_200, 4_280), v('tiny', 10, 90)] }));
    expect(fixes.map(f => [f.id, f.impact])).toEqual([['db-1|vacuum|public.events', 'high']]);
    expect(fixes[0].command).toContain('VACUUM (ANALYZE) public.events;');
  });

  it('turns an idle-in-transaction blocker into a terminate + timeout fix', () => {
    type LwKeys = 'category' | 'pid' | 'usename' | 'applicationName' | 'state' | 'xactAgeSeconds' | 'blockedByPids';
    const lw = (over: Pick<AgentLockWait, LwKeys>): AgentLockWait => ({ dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: HOST, waitEventType: 'Client', waitEvent: 'ClientRead',
      backendXid: '1', xactStart: at, queryStart: at, stateChange: at, collectedAt: at, ...over });
    const fixes = buildFixes(base({ lockWaits: [
      lw({ category: 'blocking', pid: 4790, usename: 'batch', applicationName: 'nightly-reconcile', state: 'idle in transaction', xactAgeSeconds: 290, blockedByPids: '' }),
      lw({ category: 'blocked', pid: 4821, usename: 'app_user', applicationName: 'checkout-svc', state: 'active', xactAgeSeconds: 142, blockedByPids: '4790' }),
    ] }));
    expect(fixes).toHaveLength(1);
    expect(fixes[0].impact).toBe('high');
    expect(fixes[0].command).toContain('SELECT pg_terminate_backend(4790);');
    expect(fixes[0].command).toContain("ALTER ROLE batch SET idle_in_transaction_session_timeout = '60s';");
  });

  it('maps failed security checks to AWS CLI fixes with the region', () => {
    const fixes = buildFixes(base({ security: [
      { instanceId: 'db-1', region: 'us-east-1', checkName: 'Storage Encryption', severity: 'HIGH', status: 'FAIL', details: 'x' },
      { instanceId: 'db-1', region: 'us-east-1', checkName: 'Multi-AZ Deployment', severity: 'MEDIUM', status: 'WARN', details: 'x' },
      { instanceId: 'db-1', region: 'us-east-1', checkName: 'Public Accessibility', severity: 'INFO', status: 'PASS', details: 'x' },
    ] }));
    expect(fixes.map(f => [f.title, f.impact])).toEqual([['Encrypt storage for db-1', 'high'], ['Turn on Multi-AZ for db-1', 'medium']]);
    expect(fixes[1].command).toContain('--multi-az');
    expect(fixes[1].command).toContain('--region us-east-1');
  });

  it('words GCP and Azure security fixes in their own terms, without AWS commands', () => {
    const chk = (instanceId: string, checkName: string, status: 'FAIL' | 'WARN', severity: 'HIGH' | 'MEDIUM') =>
      ({ instanceId, region: 'r', checkName, severity, status, details: 'd' });
    const gcp = buildFixes(base({ cloud: 'gcp', instanceId: 'proj:us-central1:orders', security: [
      chk('proj:us-central1:orders', 'Public IP Access', 'FAIL', 'HIGH'),
      chk('proj:us-central1:orders', 'Disk Encryption', 'WARN', 'MEDIUM'),
      chk('proj:us-central1:orders', 'High Availability', 'WARN', 'MEDIUM'),
    ] }));
    expect(gcp.map(f => [f.title, f.impact])).toEqual([
      ['Turn off public access for proj:us-central1:orders', 'high'],
      ['Turn on high availability for proj:us-central1:orders', 'medium'],
      ['Decide whether proj:us-central1:orders needs a customer-managed key', 'low'],
    ]);
    const azure = buildFixes(base({ cloud: 'azure', instanceId: 'pg-flex', security: [
      chk('pg-flex', 'Public Network Access', 'FAIL', 'HIGH'),
      chk('pg-flex', 'Data Encryption at Rest', 'WARN', 'MEDIUM'),
      chk('pg-flex', 'Zone Redundancy (HA)', 'WARN', 'MEDIUM'),
      chk('pg-flex', 'Minimum TLS Version', 'WARN', 'MEDIUM'),
    ] }));
    expect(azure.map(f => f.id)).toEqual(['pg-flex|security|public', 'pg-flex|security|tls', 'pg-flex|security|multiaz', 'pg-flex|security|encryption']);
    for (const f of [...gcp, ...azure]) {
      expect(f.command).toBeUndefined();
      expect(f.notes.length).toBeGreaterThan(0);
      expect([f.title, f.why, f.risk, ...f.notes].join(' ')).not.toMatch(/\bRDS\b|\baws\b|Multi-AZ|security group|parameter-group/i);
    }
  });

  it('rates Multi-AZ low for databases whose name says dev, test or staging', () => {
    const multiAz = (instanceId: string) => buildFixes(base({ instanceId, security: [
      { instanceId, region: 'us-east-1', checkName: 'Multi-AZ Deployment', severity: 'MEDIUM', status: 'WARN', details: 'x' },
    ] }))[0].impact;
    expect(multiAz('rds-staging-001')).toBe('low');
    expect(multiAz('orders-dev')).toBe('low');
    expect(multiAz('qa1-postgres')).toBe('low');
    expect(multiAz('rds-prod-001')).toBe('medium');
    expect(multiAz('developer-portal')).toBe('medium');
    expect(multiAz('contest-db')).toBe('medium');
  });

  const metrics = (over: Record<string, unknown> = {}) => ({ agentName: 'a', dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: HOST, currentConnections: 850, maxConnections: 1000, maxUsedConnections: 850,
    totalQueries: 0, totalSlowQueries: 0, comSelect: 0, comInsert: 0, comUpdate: 0, comDelete: 0, innodbBufferPoolReads: 0, innodbBufferPoolHitPct: 0,
    innodbRowLockWaits: 0, innodbDeadlocks: 0, threadsRunning: 3, bytesReceived: 0, bytesSent: 0, uptime: 1, version: '15', collectedAt: at, ...over });

  it('flags connection saturation from the agent metrics', () => {
    expect(buildFixes(base({ instanceMetrics: metrics() }))[0]).toMatchObject({ id: 'db-1|connections|saturation', impact: 'high' });
  });

  it('gives pooling and max_connections advice that fits the cloud and engine', () => {
    const notes = (over: Partial<FixInputs>) => buildFixes(base({ instanceMetrics: metrics(), ...over }))[0].notes.join(' ');
    expect(notes({})).toContain('RDS Proxy, or PgBouncer');
    expect(notes({})).toContain('needs a parameter-group change and a restart');
    expect(notes({ engine: 'mysql' })).toContain('can be raised without a restart');
    expect(notes({ cloud: 'gcp' })).not.toContain('RDS');
    expect(notes({ cloud: 'gcp' })).toContain('a database flag change');
    expect(notes({ cloud: 'azure' })).toContain('built-in PgBouncer');
    expect(buildFixes(base({ engine: 'mongodb', instanceMetrics: metrics() }))).toEqual([]);
  });

  it('files a low PostgreSQL cache hit under Config, and only below 99%', () => {
    const low = buildFixes(base({ instanceMetrics: metrics({ currentConnections: 10, cacheHitRatio: 0.978 }) }));
    expect(low.map(f => [f.id, f.type, f.impact])).toEqual([['db-1|config|cachehit', 'Config', 'low']]);
    expect(low[0].reason).toContain('97.80%');
    expect(buildFixes(base({ instanceMetrics: metrics({ currentConnections: 10, cacheHitRatio: 0.995 }) }))).toEqual([]);
    expect(buildFixes(base({ engine: 'mysql', instanceMetrics: metrics({ currentConnections: 10, cacheHitRatio: 0.9 }) }))).toEqual([]);
  });

  it('uses MySQL no-index digests directly', () => {
    const fixes = buildFixes(base({ engine: 'mysql', queryStats: [stat('SELECT * FROM `sessions` WHERE `user_id` = ? AND `revoked` = ?', { noIndexUsed: true, avgTimeSeconds: 0.2, totalTimeSeconds: 900 })] }));
    expect(fixes[0].impact).toBe('high');
    expect(fixes[0].command).toContain('ALTER TABLE sessions');
    expect(fixes[0].command).toContain('ADD INDEX idx_sessions_user_id_revoked (user_id, revoked), ALGORITHM=INPLACE, LOCK=NONE;');
  });

  it('ranks by impact, then weight', () => {
    const mk = (id: string, impact: 'high' | 'medium' | 'low', weight: number) => ({ id, impact, weight }) as never;
    expect(rankFixes([mk('a', 'low', 9), mk('b', 'high', 1), mk('c', 'high', 5), mk('d', 'medium', 3)]).map((f: { id: string }) => f.id)).toEqual(['c', 'b', 'd', 'a']);
  });
});

describe('hostMatcher', () => {
  it('matches the agent host or a hostname inside the RDS endpoint', () => {
    const m = hostMatcher({ instanceId: 'db-1', endpoint: HOST });
    expect(m(`${HOST}:5432`)).toBe(true);
    expect(m('other.host:5432')).toBe(false);
    expect(m(undefined)).toBe(false);
  });
});

describe('finding status', () => {
  beforeEach(() => localStorage.clear());

  it('persists per account and clears on reopen', () => {
    writeFixStatus('acct', 'x', 'snoozed');
    expect(readFixStatuses('acct').x.status).toBe('snoozed');
    expect(readFixStatuses('other')).toEqual({});
    writeFixStatus('acct', 'x', null);
    expect(readFixStatuses('acct')).toEqual({});
  });

  it('brings a snoozed finding back after 7 days', () => {
    const at = new Date('2026-12-28T10:00:00Z');
    writeFixStatus('acct', 's', 'snoozed', at);
    const map = readFixStatuses('acct');
    const fix = { id: 's' } as never;
    expect(shownStatus(fix, map, Date.parse('2027-01-03T10:00:00Z')).status).toBe('snoozed');
    expect(shownStatus(fix, map, Date.parse('2027-01-04T10:00:01Z')).status).toBe('open');
  });

  it('reopens a "done" finding that newer data still shows', () => {
    const marked = new Date('2026-12-28T10:00:00Z');
    writeFixStatus('acct', 'f', 'done', marked);
    const map = readFixStatuses('acct');
    const fix = (collectedAt: string) => ({ id: 'f', collectedAt }) as never;
    expect(shownStatus(fix('2026-12-28T10:05:00Z'), map).status).toBe('done');
    expect(shownStatus(fix('2026-12-28T11:00:00Z'), map)).toMatchObject({ status: 'open', stillDetected: true });
  });
});
