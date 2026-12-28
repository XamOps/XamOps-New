/**
 * Fixes for every database in the account, for the DBOps landing page.
 *
 * Uses the same account-level agent endpoints the instance view uses (one request each, all
 * hosts), so the landing page and the Fixes tab of each database always show the same list.
 */
import { useEffect, useMemo, useState } from 'react';
import type {
  AgentIndexUsage, AgentInstanceMetrics, AgentLockWait, AgentQueryStat, AgentTableActivity,
  AgentUserActivity, AgentVacuumStat, DbInstance, DbSecurityCheck, DbSnapshot,
} from '../../../hooks/useDbOpsData';
import { fetchConsoleLockWaits } from '../../../hooks/useDbOpsData';
import { DBOPS_CONSOLE_UI_ENABLED } from '../../../constants/dbOpsFeatureFlags';
import { buildFixes, hostMatcher, rankFixes, type Fix } from './dbOpsFixes';

export interface FleetRow {
  instanceId: string;
  source: 'rds' | 'agent';
  rdsData?: DbInstance;
  agentHost?: string;
  engine?: string;
}

/** RDS inventory rows plus agent-only hosts, the same rows the inventory table lists. */
export function fleetRows(inventory: DbInstance[], agentStats: AgentQueryStat[]): FleetRow[] {
  const agentHosts = new Map<string, AgentQueryStat[]>();
  for (const s of agentStats) {
    if (!s.dbHost) continue;
    if (inventory.some(i => i.endpoint && s.dbHost.startsWith(i.endpoint))) continue;
    agentHosts.set(s.dbHost, [...(agentHosts.get(s.dbHost) ?? []), s]);
  }
  return [
    ...inventory.map(i => ({ instanceId: i.instanceId, source: 'rds' as const, rdsData: i, engine: i.engine })),
    ...Array.from(agentHosts.entries()).map(([host, stats]) => ({
      instanceId: host, source: 'agent' as const, agentHost: host, engine: stats[0]?.dbEngine ?? 'unknown',
    })),
  ];
}

export function useFleetFixes({
  accountId, cloud = 'aws', inventory, agentStats, agentInstanceMetrics, security, snapshots,
  fetchAgentVacuumStats, fetchAgentIndexUsage, fetchAgentTableActivity, fetchAgentUserActivity, enabled,
}: {
  accountId: string | null;
  cloud?: 'aws' | 'gcp' | 'azure';
  inventory: DbInstance[];
  agentStats: AgentQueryStat[];
  agentInstanceMetrics: AgentInstanceMetrics[];
  security: DbSecurityCheck[];
  snapshots: DbSnapshot[];
  fetchAgentVacuumStats: () => Promise<AgentVacuumStat[]>;
  fetchAgentIndexUsage: () => Promise<AgentIndexUsage[]>;
  fetchAgentTableActivity: () => Promise<AgentTableActivity[]>;
  fetchAgentUserActivity: () => Promise<AgentUserActivity[]>;
  /** Off while the page is loading, so the requests go out once the inventory is in. */
  enabled: boolean;
}) {
  const [vacuum, setVacuum] = useState<AgentVacuumStat[]>([]);
  const [indexUsage, setIndexUsage] = useState<AgentIndexUsage[]>([]);
  const [tableActivity, setTableActivity] = useState<AgentTableActivity[]>([]);
  const [userActivity, setUserActivity] = useState<AgentUserActivity[]>([]);
  const [lockWaits, setLockWaits] = useState<AgentLockWait[]>([]);

  useEffect(() => {
    if (!accountId || !enabled) return;
    let live = true;
    fetchAgentVacuumStats().then(d => live && setVacuum(d));
    fetchAgentIndexUsage().then(d => live && setIndexUsage(d));
    fetchAgentTableActivity().then(d => live && setTableActivity(d));
    fetchAgentUserActivity().then(d => live && setUserActivity(d));
    if (cloud === 'aws' && DBOPS_CONSOLE_UI_ENABLED) {
      fetchConsoleLockWaits(accountId).then(r => live && setLockWaits(r.ok ? (r.data ?? []) : []));
    }
    return () => { live = false; };
  }, [accountId, enabled, cloud, fetchAgentVacuumStats, fetchAgentIndexUsage, fetchAgentTableActivity, fetchAgentUserActivity]);

  return useMemo(() => {
    const byInstance = new Map<string, Fix[]>();
    for (const row of fleetRows(inventory, agentStats)) {
      const match = hostMatcher({ instanceId: row.instanceId, agentHost: row.agentHost, endpoint: row.rdsData?.endpoint });
      // Same rule as the instance view's instanceAgentStats, so both build the same list.
      const statsFor = agentStats.filter(s =>
        match(s.dbHost)
        || (!!row.instanceId && !!s.dsnAlias?.includes(row.instanceId))
        || (!!row.instanceId && (s.dbHost?.split(':')[0] ?? '').includes(row.instanceId)));
      const metrics = agentInstanceMetrics.find(m => match(m.dbHost));
      const fixes = buildFixes({
        instanceId: row.instanceId,
        engine: row.engine ?? row.rdsData?.engine ?? metrics?.dbEngine ?? '',
        cloud,
        region: row.rdsData?.region,
        rds: row.rdsData,
        queryStats: statsFor,
        vacuumStats: vacuum.filter(v => match(v.dbHost)),
        indexUsage: indexUsage.filter(x => match(x.dbHost)),
        tableActivity: tableActivity.filter(t => match(t.dbHost)),
        userActivity: userActivity.filter(u => match(u.dbHost)),
        lockWaits: lockWaits.filter(l => match(l.dbHost)),
        security: security.filter(c => c.instanceId === row.instanceId),
        snapshots: snapshots.filter(s => s.instanceId === row.instanceId),
        instanceMetrics: metrics,
      });
      byInstance.set(row.instanceId, fixes);
    }
    return { byInstance, all: rankFixes(Array.from(byInstance.values()).flat()) };
  }, [inventory, agentStats, agentInstanceMetrics, security, snapshots, vacuum, indexUsage, tableActivity, userActivity, lockWaits, cloud]);
}
