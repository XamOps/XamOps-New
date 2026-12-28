/**
 * The DBOps demo estate must tell one story across tabs. The Cast AI comparison review found
 * fifteen values on rds-prod-001 that disagreed between tabs on demo.xamops.com; most were demo
 * data that did not follow the contracts the agent and backend actually use. These checks pin
 * those contracts so the demo cannot drift back.
 */
import { describe, it, expect } from 'vitest';
import {
  demoDbInstances, demoDbSavingsSummary, demoDbSnapshots, demoDbSecurityChecks, demoDbMetrics,
  demoDbInstanceTimeseries, demoAgentVacuumStats, demoAgentInstanceMetrics, demoAgentUserActivity,
  demoAgentTimeseries, demoAgentQueryStats, demoDbHealthView, demoDbLockWaits, demoDbReplication,
  demoAccessGraph, demoFkGraph, demoDbIdle, demoDbRightsizing, demoDbCosts,
  demoAgentIndexUsage, demoAgentTableActivity,
} from './xamopsMockData';
import { DBOPS_IDLE_UI_ENABLED, DBOPS_RIGHTSIZING_UI_ENABLED } from '../constants/dbOpsFeatureFlags';
import { buildFixes, hostMatcher } from '../components/DbOps/fixes/dbOpsFixes';
import type { AgentVacuumStat } from '../hooks/useDbOpsData';

const PROD_001_HOST = 'rds-prod-001.us-east-1.rds.amazonaws.com';
const sum = (xs: number[]) => xs.reduce((a, b) => a + b, 0);
const near = (a: number, b: number) => Math.abs(a - b) < 0.011;

describe('DBOps demo: list page', () => {
  it('counts the instances the inventory lists (it said 8 for 3 rows)', () => {
    expect(demoDbSavingsSummary.totalInstances).toBe(demoDbInstances.length);
  });

  it('builds spend and savings the way DbOpsCostService does', () => {
    expect(near(demoDbSavingsSummary.totalDbMonthlyCost, sum(demoDbCosts.map(c => c.cost)))).toBe(true);
    expect(near(demoDbSavingsSummary.snapshotWasteCost, sum(demoDbSnapshots.map(s => s.estimatedMonthlyCost)))).toBe(true);
    const idle = DBOPS_IDLE_UI_ENABLED ? sum(demoDbIdle.map(i => i.potentialSavings)) : 0;
    const rs = DBOPS_RIGHTSIZING_UI_ENABLED ? sum(demoDbRightsizing.map(r => r.estimatedSavings)) : 0;
    expect(near(demoDbSavingsSummary.totalPotentialSavings, idle + rs + demoDbSavingsSummary.snapshotWasteCost)).toBe(true);
  });

  it("sends AWS Multi-AZ as 'Yes' / 'No', never 'true' / 'false'", () => {
    for (const i of demoDbInstances) expect(['Yes', 'No']).toContain(i.multiAz);
  });

  it('has the four backend security checks for every instance (the tab was empty)', () => {
    for (const i of demoDbInstances) {
      const names = demoDbSecurityChecks.filter(c => c.instanceId === i.instanceId).map(c => c.checkName).sort();
      expect(names).toEqual(['Automated Backups', 'Multi-AZ Deployment', 'Public Accessibility', 'Storage Encryption']);
    }
  });

  it('lists snapshot waste only for instances in the inventory', () => {
    const ids = new Set(demoDbInstances.map(i => i.instanceId));
    for (const s of demoDbSnapshots) expect(ids.has(s.instanceId)).toBe(true);
  });
});

describe('DBOps demo: CloudWatch', () => {
  it('has 7-day averages for every instance, so Overview no longer says "No CloudWatch metrics"', () => {
    for (const i of demoDbInstances) expect(demoDbMetrics[i.instanceId as keyof typeof demoDbMetrics]).toBeDefined();
  });

  it("matches rds-prod-001's averages to the Performance tab series", () => {
    const series = demoDbInstanceTimeseries.connections.map(p => p.v);
    expect(near(demoDbMetrics['rds-prod-001'].avgConnections, sum(series) / series.length)).toBe(true);
  });
});

describe('DBOps demo: agent numbers agree with each other', () => {
  const pg001 = demoAgentInstanceMetrics.find(m => m.dsnAlias === 'rds-prod-001')!;

  it('stores dead tuples as a 0-1 ratio of live + dead, like the agent (users read 148%)', () => {
    for (const v of demoAgentVacuumStats) {
      expect(v.deadTupRatio).toBeGreaterThanOrEqual(0);
      expect(v.deadTupRatio).toBeLessThanOrEqual(1);
      expect(Math.abs(v.deadTupRatio - v.nDeadTup / (v.nLiveTup + v.nDeadTup))).toBeLessThan(0.0001);
    }
  });

  it('reports postgres like the agent does: no peak counter, no InnoDB fields, cache hit as a ratio', () => {
    for (const m of demoAgentInstanceMetrics.filter(x => x.dbEngine === 'postgres')) {
      expect(m.maxUsedConnections).toBe(m.currentConnections);
      expect(m.innodbBufferPoolHitPct).toBe(0);
      expect(m.cacheHitRatio).toBeGreaterThan(0);
      expect(m.cacheHitRatio).toBeLessThanOrEqual(1);
    }
  });

  it("uses the last point of the agent's own series as its current connections", () => {
    for (const m of demoAgentInstanceMetrics) {
      const series = demoAgentTimeseries(24).find(t => t.agentName === m.agentName)!.snapshots;
      // ±1: the series is rebuilt a few ms after module load, which can flip a rounding.
      expect(Math.abs(m.currentConnections - series[series.length - 1].connections)).toBeLessThanOrEqual(1);
    }
  });

  it('adds per-user connections up to the open connections (they read 42 against 142)', () => {
    const users = demoAgentUserActivity.filter(u => u.dbHost === PROD_001_HOST);
    expect(sum(users.map(u => u.totalConnections))).toBe(pg001.currentConnections);
    expect(sum(users.map(u => u.activeConnections))).toBeLessThanOrEqual(pg001.threadsRunning);
    for (const u of users) expect(u.activeConnections + u.idleConnections).toBeLessThanOrEqual(u.totalConnections);
  });
});

describe('DBOps demo: Health, Access and Tables describe rds-prod-001', () => {
  it('points every console view at the rds-prod-001 host and a recent snapshot', () => {
    const dayMs = 24 * 3600_000;
    for (const at of [demoDbHealthView.collectedAt, demoAccessGraph.collectedAt, demoFkGraph.collectedAt,
      ...demoDbLockWaits.map(l => l.collectedAt), ...demoDbReplication.map(r => r.collectedAt)]) {
      expect(Math.abs(Date.now() - new Date(at).getTime())).toBeLessThan(dayMs);
    }
    expect(demoDbHealthView.dbHost).toBe(PROD_001_HOST);
    for (const l of demoDbLockWaits) expect(l.dbHost).toBe(PROD_001_HOST);
    for (const r of demoDbReplication) expect(r.dbHost).toBe(PROD_001_HOST);
    expect(demoDbInstances.some(i => i.endpoint === PROD_001_HOST)).toBe(true);
  });

  it('only shows users the Users tab knows about', () => {
    const users = new Set(demoAgentUserActivity.filter(u => u.dbHost === PROD_001_HOST).map(u => u.username));
    for (const l of demoDbLockWaits) expect(users.has(l.usename)).toBe(true);
    const principals = new Set(demoAccessGraph.nodes.filter(n => n.kind === 'principal').map(n => n.label as string));
    for (const u of users) expect(principals.has(u)).toBe(true);
  });

  it("raises a slow-query finding only when the backend would (call-weighted average >= 100 ms)", () => {
    const digests = demoAgentQueryStats.filter(q => q.dbHost === PROD_001_HOST);
    const weightedMs = sum(digests.map(q => q.totalTimeSeconds)) / sum(digests.map(q => q.callCount)) * 1000;
    const hasFinding = demoDbHealthView.findings.some(f => f.id === 'slow-queries');
    expect(hasFinding).toBe(weightedMs >= 100);
  });

  it("agrees with Overview's cache hit", () => {
    const cache = demoDbHealthView.findings.find(f => f.id === 'cache-hit');
    const pg001 = demoAgentInstanceMetrics.find(m => m.dsnAlias === 'rds-prod-001')!;
    expect(cache?.evidence).toContain(`${(pg001.cacheHitRatio! * 100).toFixed(2)}%`);
  });
});

describe('DBOps demo: Fixes for rds-prod-001 come from the real rules', () => {
  const inst = demoDbInstances.find(i => i.instanceId === 'rds-prod-001')!;
  const match = hostMatcher({ instanceId: inst.instanceId, endpoint: inst.endpoint });
  const fixes = buildFixes({
    instanceId: inst.instanceId, engine: inst.engine, cloud: 'aws', region: inst.region, rds: inst,
    queryStats: demoAgentQueryStats.filter(q => match(q.dbHost)),
    vacuumStats: demoAgentVacuumStats.filter(v => match(v.dbHost)) as unknown as AgentVacuumStat[],
    indexUsage: demoAgentIndexUsage.filter(x => match(x.dbHost)),
    tableActivity: demoAgentTableActivity.filter(t => match(t.dbHost)),
    userActivity: demoAgentUserActivity.filter(u => match(u.dbHost)),
    lockWaits: demoDbLockWaits.filter(l => match(l.dbHost)),
    security: demoDbSecurityChecks.filter(c => c.instanceId === inst.instanceId),
    snapshots: demoDbSnapshots.filter(s => s.instanceId === inst.instanceId),
    instanceMetrics: demoAgentInstanceMetrics.find(m => match(m.dbHost)),
  });

  it('puts the blocking idle transaction first, as the Health tab reports it', () => {
    expect(fixes[0]).toMatchObject({ type: 'Locks', impact: 'high', title: 'Stop nightly-reconcile (batch) holding a transaction open' });
  });

  it('reads the missing indexes off the statements that scan those tables', () => {
    expect(fixes.find(f => f.id.endsWith('seqscan|public.resource_tags'))).toMatchObject({ impact: 'medium', title: 'Add an index on resource_tags (resource_id)' });
    expect(fixes.find(f => f.id.endsWith('seqscan|public.audit_logs'))?.title).toBe('Add an index on audit_logs (tenant_id, created_at)');
  });

  it('suggests dropping the 128 MB unused index the Health tab names, but not a unique one', () => {
    expect(fixes.some(f => f.id.endsWith('index-unused|public.idx_orders_legacy'))).toBe(true);
    expect(fixes.some(f => f.id.includes('users_email_key'))).toBe(false);
  });

  it('raises no security fixes for an instance whose checks all pass', () => {
    expect(fixes.filter(f => f.type === 'Security')).toEqual([]);
  });
});
