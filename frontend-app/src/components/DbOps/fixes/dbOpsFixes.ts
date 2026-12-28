/**
 * DBOps "Fixes": one ranked list of what to change on a database, each with the reason, the
 * evidence it was derived from, the exact command to run, the risk, and what it should improve.
 *
 * Everything here is computed from data the XamOps agent and backend already collect for real
 * accounts (security checks, pg_stat_user_indexes / pg_stat_user_tables, pg_stat_statements or
 * performance_schema digests, pg_stat_activity lock waits, instance metrics, snapshot waste).
 * Nothing runs against the database: the UI copies the command for the user to run.
 *
 * Rules only produce a fix when the evidence is strong enough to act on, and they say so when a
 * command is a candidate (derived from SQL text) rather than certain.
 */
import type {
  AgentIndexUsage, AgentInstanceMetrics, AgentLockWait, AgentQueryStat, AgentTableActivity,
  AgentUserActivity, AgentVacuumStat, DbInstance, DbSecurityCheck, DbSnapshot,
} from '../../../hooks/useDbOpsData';
import { candidateIndex, indexName, quoteIdent } from './sqlShape';
import { indexDropCandidate, vacuumGrade } from '../dbOpsRules';

export type FixImpact = 'high' | 'medium' | 'low';
export type FixType = 'Security' | 'Index' | 'Query' | 'Vacuum' | 'Locks' | 'Connections' | 'Config' | 'Cost';

export interface FixEvidence { label: string; value: string }

export interface Fix {
  /** Stable across collections so a dismissal or "marked fixed" sticks to the same problem. */
  id: string;
  instanceId: string;
  impact: FixImpact;
  type: FixType;
  title: string;
  /** One plain sentence: what is wrong. */
  reason: string;
  /** A short paragraph: why it matters and how the evidence shows it. */
  why: string;
  evidence: FixEvidence[];
  /** Exact command(s) to run, if there is one. */
  command?: string;
  commandKind?: 'sql' | 'shell';
  /** The command was derived from statement text, so the plan should be checked first. */
  candidate?: boolean;
  notes: string[];
  risk: string;
  /** What changes once it is applied, in one line. */
  gain: string;
  /** Where the evidence came from, shown next to it. */
  source: string;
  /** Statement(s) this finding is about, so the Queries view can link to it. */
  queryDigests?: string[];
  collectedAt?: string;
  /** Ranks fixes of the same impact: bigger first (seconds of DB time, bytes, rows, dollars). */
  weight: number;
}

export interface FixInputs {
  instanceId: string;
  engine: string;
  cloud: 'aws' | 'gcp' | 'azure';
  region?: string;
  rds?: DbInstance;
  queryStats: AgentQueryStat[];
  vacuumStats: AgentVacuumStat[];
  indexUsage: AgentIndexUsage[];
  tableActivity: AgentTableActivity[];
  userActivity: AgentUserActivity[];
  lockWaits: AgentLockWait[];
  security: DbSecurityCheck[];
  snapshots: DbSnapshot[];
  instanceMetrics?: AgentInstanceMetrics;
}

// ── Thresholds (kept in one place so the UI can quote them) ───────────────────
export const FIX_THRESHOLDS = {
  /** "Analyze" fixes: tables at least this big that have never been analyzed. Vacuum fixes use
   *  vacuumGrade (rows above the autovacuum trigger), the same rule as the Tables view. */
  minDeadRows: 10_000,
  /** Unused indexes smaller than this are not worth a ticket. */
  unusedIndexMinBytes: 10 * 1024 * 1024,
  unusedIndexMediumBytes: 1024 * 1024 * 1024,
  /** A table read in full this often, this much per scan, wants an index. */
  seqScanMinScans: 20,
  seqScanMinRowsPerScan: 10_000,
  seqScanMinRowsRead: 1_000_000,
  seqScanMinShare: 0.01,
  /** Matches the Health tab's slow-query critical floor. */
  slowAvgSeconds: 0.5,
  idleInTxnSeconds: 60,
  connectionsMedium: 0.6,
  connectionsHigh: 0.8,
  /** Same floor as the Health tab's cache-hit finding. */
  cacheHitWarn: 0.99,
  idleConnShare: 0.7,
  idleConnMin: 50,
  oldSnapshotDays: 90,
} as const;

const IMPACT_RANK: Record<FixImpact, number> = { high: 0, medium: 1, low: 2 };

/** Highest impact first, then the biggest weight. */
export function rankFixes(fixes: Fix[]): Fix[] {
  return [...fixes].sort((a, b) => IMPACT_RANK[a.impact] - IMPACT_RANK[b.impact] || b.weight - a.weight);
}

// ── Formatting helpers ─────────────────────────────────────────────────────────
export function fmtBytes(n: number): string {
  if (n >= 1024 ** 3) return `${(n / 1024 ** 3).toFixed(1)} GB`;
  if (n >= 1024 ** 2) return `${Math.round(n / 1024 ** 2)} MB`;
  if (n >= 1024) return `${Math.round(n / 1024)} KB`;
  return `${n} B`;
}
export function fmtCount(n: number): string {
  if (n >= 1e9) return `${(n / 1e9).toFixed(1)}B`;
  if (n >= 1e6) return `${(n / 1e6).toFixed(1)}M`;
  if (n >= 1e4) return `${Math.round(n / 1e3)}K`;
  return Math.round(n).toLocaleString('en-US');
}
export function fmtSeconds(s: number): string {
  if (s >= 3600) return `${(s / 3600).toFixed(1)} h`;
  if (s >= 60) return `${(s / 60).toFixed(1)} min`;
  if (s >= 1) return `${s.toFixed(1)} s`;
  return `${Math.round(s * 1000)} ms`;
}
const pct = (r: number) => `${(r * 100).toFixed(r < 0.1 ? 1 : 0)}%`;

/** Small stable hash for ids built from statement text. */
export function shortHash(s: string): string {
  let h = 5381;
  for (let i = 0; i < s.length; i++) h = ((h << 5) + h + s.charCodeAt(i)) | 0;
  return (h >>> 0).toString(36);
}

const isPg = (engine: string) => /postgres/i.test(engine);
const isMy = (engine: string) => /mysql|maria|aurora-mysql/i.test(engine);

function qualified(schema: string | undefined, table: string, engine: 'postgres' | 'mysql') {
  return schema ? `${quoteIdent(schema, engine)}.${quoteIdent(table, engine)}` : quoteIdent(table, engine);
}

// ── Rules ──────────────────────────────────────────────────────────────────────

function securityFixes(i: FixInputs): Fix[] {
  return i.cloud === 'aws' ? awsSecurityFixes(i) : cloudSecurityFixes(i);
}

const securityBase = (i: FixInputs, c: DbSecurityCheck) => ({
  instanceId: i.instanceId, type: 'Security' as const, source: 'Security checks',
  evidence: [{ label: 'Check', value: `${c.checkName}: ${c.status}` }, { label: 'Detail', value: c.details }],
});

/** RDS checks (DbOpsCostService), with the AWS CLI command for each. */
function awsSecurityFixes(i: FixInputs): Fix[] {
  const out: Fix[] = [];
  const id = i.instanceId;
  const region = i.region ? ` \\\n  --region ${i.region}` : '';
  for (const c of i.security) {
    if (c.status === 'PASS') continue;
    const name = c.checkName.toLowerCase();
    const base = securityBase(i, c);
    if (name.includes('public')) {
      out.push({
        ...base, id: `${id}|security|public`, impact: 'high', weight: 4,
        title: `Turn off public access for ${id}`,
        reason: 'The instance is reachable from the internet.',
        why: 'A publicly accessible database can be reached by anyone who finds the endpoint, so its only protection is the password and the security group. Applications inside the VPC do not need public access.',
        command: `aws rds modify-db-instance \\\n  --db-instance-identifier ${id} \\\n  --no-publicly-accessible \\\n  --apply-immediately${region}`,
        commandKind: 'shell',
        notes: ['Check that every client connects from inside the VPC, a VPN or a bastion before you run it.', 'The endpoint name stays the same; it stops resolving to a public address.'],
        risk: 'Medium. Any client that connects over the internet loses access.',
        gain: 'The database is reachable only from inside your network.',
      });
    } else if (name.includes('encrypt')) {
      out.push({
        ...base, id: `${id}|security|encryption`, impact: 'high', weight: 3,
        title: `Encrypt storage for ${id}`,
        reason: 'Data at rest is not encrypted.',
        why: 'RDS cannot encrypt an existing instance in place. The supported path is to snapshot it, copy the snapshot with a KMS key, and restore a new encrypted instance from that copy.',
        command: `aws rds create-db-snapshot --db-instance-identifier ${id} --db-snapshot-identifier ${id}-pre-encrypt${region}\naws rds copy-db-snapshot --source-db-snapshot-identifier ${id}-pre-encrypt --target-db-snapshot-identifier ${id}-encrypted --kms-key-id alias/aws/rds${region}\naws rds restore-db-instance-from-db-snapshot --db-instance-identifier ${id}-enc --db-snapshot-identifier ${id}-encrypted${region}`,
        commandKind: 'shell',
        notes: ['Plan a cutover window: writes made after the snapshot are not in the new instance.', 'Point the application at the new endpoint, then delete the old instance.'],
        risk: 'Medium. Needs a short write freeze and an endpoint change.',
        gain: 'Storage, backups and snapshots are encrypted at rest.',
      });
    } else if (name.includes('backup')) {
      out.push({
        ...base, id: `${id}|security|backups`, impact: 'high', weight: 2,
        title: `Turn on automated backups for ${id}`,
        reason: 'There is no automated recovery point.',
        why: 'Without automated backups there is no point-in-time recovery: a bad migration or deleted rows cannot be undone.',
        command: `aws rds modify-db-instance \\\n  --db-instance-identifier ${id} \\\n  --backup-retention-period 7 \\\n  --apply-immediately${region}`,
        commandKind: 'shell',
        notes: ['AWS warns that changing retention from 0 days can cause a brief outage. With --apply-immediately it happens now; without it, in the next maintenance window.'],
        risk: 'Medium. A brief outage is possible when it is applied. Backup storage beyond the database size is billed.',
        gain: 'Point-in-time recovery for the last 7 days.',
      });
    } else if (name.includes('multi-az') || name.includes('high availability')) {
      const cost = i.rds?.estimatedMonthlyCost;
      // Standby capacity is rarely worth doubling the bill for dev, test or staging databases.
      const nonProd = NON_PROD_NAME.test(id);
      out.push({
        ...base, id: `${id}|security|multiaz`, impact: nonProd ? 'low' : 'medium', weight: 1,
        title: `Turn on Multi-AZ for ${id}`,
        reason: 'A host failure takes the database down until it is replaced.',
        why: 'With a single Availability Zone there is no standby to fail over to. Multi-AZ keeps a synchronous standby and fails over automatically, usually in one to two minutes.',
        command: `aws rds modify-db-instance \\\n  --db-instance-identifier ${id} \\\n  --multi-az \\\n  --apply-immediately${region}`,
        commandKind: 'shell',
        notes: [
          'Run it outside peak hours: creating the standby adds I/O load for a while.',
          ...(nonProd ? [NON_PROD_NOTE] : []),
        ],
        risk: `Low. It roughly doubles the instance cost${cost ? ` (about $${Math.round(cost).toLocaleString('en-US')}/mo more)` : ''}.`,
        gain: 'Automatic failover on host or Availability Zone failure.',
      });
    }
  }
  return out;
}

/**
 * Cloud SQL (GcpDbOpsService) and Azure (AzureDbOpsService) checks, in each provider's terms.
 * No commands: the ids on these pages are not always the names gcloud and az expect, and a
 * wrong command is worse than none.
 */
function cloudSecurityFixes(i: FixInputs): Fix[] {
  const out: Fix[] = [];
  const id = i.instanceId;
  const gcp = i.cloud === 'gcp';
  for (const c of i.security) {
    if (c.status === 'PASS') continue;
    const name = c.checkName.toLowerCase();
    const base = securityBase(i, c);
    if (name.includes('public')) {
      out.push({
        ...base, id: `${id}|security|public`, impact: 'high', weight: 4,
        title: `Turn off public access for ${id}`,
        reason: 'The instance is reachable from the internet.',
        why: gcp
          ? 'A public IP makes the instance reachable from the internet, so its only protection is the authorized networks list and the password. Clients inside your VPC can use a private IP instead.'
          : 'With public network access on, the server is reachable from the internet, so its only protection is the firewall rules and the password. Clients inside Azure can connect through a private endpoint or a virtual network instead.',
        notes: [gcp
          ? 'Give the instance a private IP and move every client to it before you remove the public IP.'
          : 'Move every client to a private endpoint or virtual network before you turn public access off.'],
        risk: 'Medium. Any client that connects over the internet loses access.',
        gain: 'The database is reachable only from inside your network.',
      });
    } else if (name.includes('encrypt')) {
      // Both providers encrypt storage by default. Their WARN means a provider-managed key (Cloud
      // SQL) or a setting the check could not read (Azure), not unencrypted data.
      if (c.status === 'FAIL') {
        out.push({
          ...base, id: `${id}|security|encryption`, impact: 'high', weight: 3,
          title: `Encrypt storage for ${id}`,
          reason: 'Data at rest is not encrypted.',
          why: 'Anyone with access to the storage or its backups can read the data.',
          notes: ['Some services only encrypt an instance when it is created; then the path is a new encrypted instance and a migration.'],
          risk: 'Medium. May need a migration and an endpoint change.',
          gain: 'Storage and backups are encrypted at rest.',
        });
      } else {
        out.push({
          ...base, id: `${id}|security|encryption`, impact: 'low', weight: 0.5,
          title: gcp ? `Decide whether ${id} needs a customer-managed key` : `Confirm encryption at rest for ${id}`,
          reason: gcp ? 'Data is encrypted with Google-managed keys, not your own.' : 'The check could not confirm that data at rest is encrypted.',
          why: gcp
            ? 'Cloud SQL always encrypts data at rest. A customer-managed encryption key (CMEK) in Cloud KMS only matters if your compliance rules require you to control or revoke the key. The key is chosen when an instance is created, so moving to CMEK means a new instance and a migration.'
            : 'Azure encrypts database storage at rest by default, but this check could not read the setting for this server. Confirm it on the server, and use a customer-managed key only if your compliance rules require one.',
          notes: [gcp
            ? 'If no compliance rule asks for your own key, dismiss this.'
            : 'Check the data encryption setting on the server, then mark this as fixed.'],
          risk: gcp ? 'None to decide. Moving to CMEK means a new instance and a cutover.' : 'None: confirming the setting changes nothing.',
          gain: gcp ? 'Encryption keys you control and can revoke, if you need that.' : 'A confirmed encryption setting.',
        });
      }
    } else if (name.includes('backup')) {
      out.push({
        ...base, id: `${id}|security|backups`, impact: 'high', weight: 2,
        title: `Turn on automated backups for ${id}`,
        reason: 'There is no automated recovery point.',
        why: 'Without automated backups there is no point-in-time recovery: a bad migration or deleted rows cannot be undone.',
        notes: [
          `Turn on automated backups in the ${gcp ? 'instance' : 'server'}'s backup settings and choose a retention period.`,
          ...(gcp ? ['Turn on point-in-time recovery as well; it builds on automated backups.'] : []),
        ],
        risk: 'Low. Backup storage is billed.',
        gain: 'Point-in-time recovery within the retention window.',
      });
    } else if (name.includes('high availability') || name.includes('zone redundan') || name.includes('multi-az')) {
      const nonProd = NON_PROD_NAME.test(id);
      out.push({
        ...base, id: `${id}|security|multiaz`, impact: nonProd ? 'low' : 'medium', weight: 1,
        title: `Turn on high availability for ${id}`,
        reason: 'A zone or host failure takes the database down until it is replaced.',
        why: gcp
          ? 'The instance has no standby. Cloud SQL high availability (regional) keeps a standby in a second zone and fails over to it automatically.'
          : 'The server has no standby in another zone. Zone-redundant high availability keeps a standby in a second availability zone and fails over to it automatically.',
        notes: [
          gcp
            ? 'Set the instance\'s availability to high availability (regional). Plan a quiet period: Cloud SQL may restart the instance while it adds the standby.'
            : 'Turn on zone-redundant high availability in the server\'s high availability settings, outside peak hours.',
          ...(nonProd ? [NON_PROD_NOTE] : []),
        ],
        risk: 'Low. It roughly doubles the instance cost.',
        gain: 'Automatic failover on host or zone failure.',
      });
    } else if (name.includes('tls')) {
      out.push({
        ...base, id: `${id}|security|tls`, impact: 'medium', weight: 1.5,
        title: `Require TLS 1.2 or later on ${id}`,
        reason: c.details || 'Clients may connect with TLS older than 1.2.',
        why: 'TLS 1.0 and 1.1 are deprecated and have known weaknesses. A minimum of TLS 1.2 stops clients from negotiating them.',
        notes: [
          isPg(i.engine) ? 'Set the server parameter ssl_min_protocol_version to TLSv1.2.'
            : isMy(i.engine) ? 'Set the server parameter tls_version to TLSv1.2 (or TLSv1.2,TLSv1.3).'
            : 'Set the minimum TLS version to 1.2 in the server\'s networking settings.',
          'Check that every client and driver supports TLS 1.2 first; nothing changes for clients that already use it.',
        ],
        risk: 'Low. Clients that only support TLS 1.0 or 1.1 can no longer connect.',
        gain: 'Every connection uses TLS 1.2 or later.',
      });
    }
  }
  return out;
}

const NON_PROD_NOTE = 'The name looks like a non-production database; dismiss this if a short outage there is acceptable.';

/** dev / test / staging / qa / sandbox as a word in the instance id. */
const NON_PROD_NAME = /(^|[-_.])(dev|develop|test|testing|stag|stage|staging|qa|uat|sandbox|sbx)([-_.\d]|$)/i;


function unusedIndexFixes(i: FixInputs): Fix[] {
  const pg = isPg(i.engine);
  const my = isMy(i.engine);
  if (!pg && !my) return [];
  const eng = pg ? 'postgres' : 'mysql';
  return i.indexUsage
    .filter(x => indexDropCandidate(x) && x.indexSizeBytes >= FIX_THRESHOLDS.unusedIndexMinBytes)
    .map(x => {
      const table = qualified(x.schemaName, x.tableName, eng);
      const idx = pg ? qualified(x.schemaName, x.indexName, eng) : quoteIdent(x.indexName, eng);
      return {
        id: `${i.instanceId}|index-unused|${x.schemaName}.${x.indexName}`,
        instanceId: i.instanceId,
        impact: x.indexSizeBytes >= FIX_THRESHOLDS.unusedIndexMediumBytes ? 'medium' as const : 'low' as const,
        type: 'Index' as const,
        title: `Drop the unused index ${x.schemaName}.${x.indexName}`,
        reason: `No scans since statistics were reset; it takes ${fmtBytes(x.indexSizeBytes)} and is updated on every write to ${x.tableName}.`,
        why: `${x.indexName} on ${x.schemaName}.${x.tableName} has had no index scans since the statistics were last reset, but every insert and most updates on the table still have to maintain it.`,
        evidence: [
          { label: 'Index scans since reset', value: x.idxScan.toLocaleString('en-US') },
          { label: 'Size', value: fmtBytes(x.indexSizeBytes) },
          { label: 'Table', value: `${x.schemaName}.${x.tableName}` },
        ],
        command: pg ? `DROP INDEX CONCURRENTLY IF EXISTS ${idx};` : `ALTER TABLE ${table} DROP INDEX ${idx}, ALGORITHM=INPLACE, LOCK=NONE;`,
        commandKind: 'sql' as const,
        notes: [
          'Statistics reset on restart or pg_stat_reset(): check that no monthly or quarterly job uses the index first.',
          'Check it does not back a unique or primary-key constraint; the agent does not report that yet.',
          ...(pg ? ['DROP INDEX CONCURRENTLY cannot run inside a transaction block.'] : []),
        ],
        risk: 'Low to medium. A rare query that needed it gets slower; you can recreate it.',
        gain: `${fmtBytes(x.indexSizeBytes)} freed and cheaper writes to ${x.tableName}.`,
        source: pg ? 'pg_stat_user_indexes' : 'performance_schema index I/O',
        collectedAt: x.collectedAt,
        weight: x.indexSizeBytes,
      };
    });
}

function vacuumFixes(i: FixInputs): Fix[] {
  if (!isPg(i.engine)) return [];
  const out: Fix[] = [];
  for (const v of i.vacuumStats) {
    const table = qualified(v.schemaName, v.tableName, 'postgres');
    const grade = vacuumGrade(v);
    if (grade.level !== 'healthy') {
      const last = v.lastAutoVacuum || v.lastVacuum;
      out.push({
        id: `${i.instanceId}|vacuum|${v.schemaName}.${v.tableName}`,
        instanceId: i.instanceId,
        impact: grade.level === 'critical' ? 'high' : 'medium',
        type: 'Vacuum',
        title: `Vacuum ${v.schemaName}.${v.tableName}`,
        reason: grade.reason,
        why: 'Dead rows are left behind by updates and deletes. Autovacuum starts on a table once its dead rows pass 50 + 20% of its live rows; well past that, scans read the dead rows, indexes keep pointing at them and the table keeps growing.',
        evidence: [
          { label: 'Dead rows', value: `${fmtCount(v.nDeadTup)} (${pct(v.deadTupRatio)})` },
          { label: 'Autovacuum trigger', value: fmtCount(grade.trigger) },
          { label: 'Live rows', value: fmtCount(v.nLiveTup) },
          { label: 'Last vacuum', value: last ? new Date(last).toLocaleString() : 'Never' },
        ],
        command: `VACUUM (ANALYZE) ${table};\n-- If it keeps coming back, vacuum this table sooner:\nALTER TABLE ${table} SET (autovacuum_vacuum_scale_factor = 0.05);`,
        commandKind: 'sql',
        notes: ['Plain VACUUM does not block reads or writes.', 'Run it outside peak hours on large tables: it adds I/O while it works.'],
        risk: 'Low.',
        gain: `About ${fmtCount(v.nDeadTup)} dead rows reclaimed for reuse, and fresh planner statistics.`,
        source: 'pg_stat_user_tables',
        collectedAt: v.collectedAt,
        weight: v.nDeadTup,
      });
    } else if (!v.lastAnalyze && !v.lastAutoAnalyze && v.nLiveTup >= FIX_THRESHOLDS.minDeadRows) {
      out.push({
        id: `${i.instanceId}|analyze|${v.schemaName}.${v.tableName}`,
        instanceId: i.instanceId,
        impact: 'low',
        type: 'Vacuum',
        title: `Analyze ${v.schemaName}.${v.tableName}`,
        reason: `It has ${fmtCount(v.nLiveTup)} rows and has never been analyzed.`,
        why: 'Without statistics the planner guesses row counts for this table, which leads to poor join orders and scan choices.',
        evidence: [{ label: 'Live rows', value: fmtCount(v.nLiveTup) }, { label: 'Last analyze', value: 'Never' }],
        command: `ANALYZE ${table};`,
        commandKind: 'sql',
        notes: ['ANALYZE reads a sample of the table and takes only a light lock.'],
        risk: 'Low.',
        gain: 'The planner sees real row counts for this table.',
        source: 'pg_stat_user_tables',
        collectedAt: v.collectedAt,
        weight: v.nLiveTup,
      });
    }
  }
  return out;
}

/** Statements that reference a table, busiest first. */
function statementsFor(stats: AgentQueryStat[], table: string): AgentQueryStat[] {
  const re = new RegExp(`(\\bFROM|\\bJOIN|^\\s*UPDATE|\\bINTO)\\s+(?:[\`"]?\\w+[\`"]?\\.)?[\`"]?${table.replace(/[^\w]/g, '')}[\`"]?(\\s|$|,|\\))`, 'i');
  return stats.filter(s => re.test(s.queryDigest)).sort((a, b) => b.totalTimeSeconds - a.totalTimeSeconds);
}

function indexDdl(engine: 'postgres' | 'mysql', schema: string | undefined, table: string, columns: string[]): string {
  const name = indexName(table, columns);
  const cols = columns.map(c => quoteIdent(c, engine)).join(', ');
  return engine === 'postgres'
    ? `CREATE INDEX CONCURRENTLY IF NOT EXISTS ${quoteIdent(name, engine)}\n  ON ${qualified(schema, table, engine)} (${cols});`
    : `ALTER TABLE ${qualified(schema, table, engine)}\n  ADD INDEX ${quoteIdent(name, engine)} (${cols}), ALGORITHM=INPLACE, LOCK=NONE;`;
}

/**
 * PostgreSQL: pg_stat_statements has no "no index used" flag, so a missing index shows up in
 * pg_stat_user_tables instead, as a big table that keeps being read in full.
 */
function seqScanFixes(i: FixInputs, used: Set<string>): Fix[] {
  if (!isPg(i.engine)) return [];
  const out: Fix[] = [];
  for (const t of i.tableActivity) {
    const perScan = t.seqScan > 0 ? t.seqTupRead / t.seqScan : 0;
    if (t.seqScan < FIX_THRESHOLDS.seqScanMinScans || perScan < FIX_THRESHOLDS.seqScanMinRowsPerScan || t.seqTupRead < FIX_THRESHOLDS.seqScanMinRowsRead) continue;
    // Index-driven already: full scans are under 1% of all scans (ad-hoc reports, not the workload).
    if (t.seqScan / (t.seqScan + t.idxScan) < FIX_THRESHOLDS.seqScanMinShare) continue;
    const stmts = statementsFor(i.queryStats, t.tableName);
    const top = stmts[0];
    const source = stmts.find(s => candidateIndex(s.queryDigest, t.tableName));
    const cand = source ? candidateIndex(source.queryDigest, t.tableName) : null;
    if (source) used.add(source.queryDigest);
    const impact: FixImpact = t.seqTupRead >= 1e9 ? 'high' : t.seqTupRead >= 1e8 ? 'medium' : 'low';
    const findQuery = `-- Which statements read ${t.tableName}?\nSELECT query, calls, round(mean_exec_time::numeric, 1) AS mean_ms\nFROM pg_stat_statements\nWHERE query ILIKE '%${t.tableName}%'\nORDER BY total_exec_time DESC\nLIMIT 5;`;
    out.push({
      id: `${i.instanceId}|seqscan|${t.schemaName}.${t.tableName}`,
      queryDigests: stmts.slice(0, 5).map(x => x.queryDigest),
      instanceId: i.instanceId,
      impact,
      type: 'Index',
      title: cand ? `Add an index on ${t.tableName} (${cand.columns.join(', ')})` : `Find the query that reads ${t.tableName} in full`,
      reason: `${t.tableName} was read in full ${fmtCount(t.seqScan)} times, about ${fmtCount(perScan)} rows each time.`,
      why: `Sequential scans on ${t.schemaName}.${t.tableName} have read ${fmtCount(t.seqTupRead)} rows since statistics were reset, against ${fmtCount(t.idxScan)} index scans. A table this size read in full this often usually lacks an index on the columns its queries filter or join on.${top ? ' The busiest statement that touches it is shown in the evidence.' : ''}`,
      evidence: [
        { label: 'Full scans since reset', value: fmtCount(t.seqScan) },
        { label: 'Rows read by full scans', value: fmtCount(t.seqTupRead) },
        { label: 'Rows per full scan', value: fmtCount(perScan) },
        { label: 'Index scans', value: fmtCount(t.idxScan) },
        ...(top ? [{ label: 'Busiest statement on it', value: `${fmtSeconds(top.totalTimeSeconds)} over ${fmtCount(top.callCount)} calls: ${top.queryDigest.slice(0, 140)}${top.queryDigest.length > 140 ? '…' : ''}` }] : []),
      ],
      command: cand ? indexDdl('postgres', t.schemaName, t.tableName, cand.columns) : findQuery,
      commandKind: 'sql',
      candidate: !!cand,
      notes: cand
        ? ['This index is read off the statement\'s WHERE / JOIN columns. Check the plan first: EXPLAIN the statement with real values and confirm it shows a Seq Scan on this table.',
          'CREATE INDEX CONCURRENTLY does not block writes, cannot run inside a transaction block, and leaves an INVALID index to drop if it fails.',
          `Afterwards, idx_scan for ${t.tableName} should climb and full scans should stop growing.`]
        : ['None of the tracked statements could be matched to this table safely. Run the query below, EXPLAIN the result with real values, and index the columns it filters on.'],
      risk: cand ? 'Low. The index takes disk space and adds a little cost to every write on the table.' : 'None: this only reads statistics.',
      gain: `Up to ${fmtCount(t.seqTupRead)} rows of full-table reads replaced by index lookups.`,
      source: 'pg_stat_user_tables + pg_stat_statements',
      collectedAt: t.collectedAt,
      weight: t.seqTupRead,
    });
  }
  return out;
}

/** MySQL: performance_schema counts statements that used no index (SUM_NO_INDEX_USED). */
function noIndexFixes(i: FixInputs): Fix[] {
  if (!isMy(i.engine)) return [];
  return i.queryStats.filter(s => s.noIndexUsed && s.callCount >= 10).map(s => {
    const cand = candidateIndex(s.queryDigest);
    const impact: FixImpact = s.avgTimeSeconds >= 0.5 || s.totalTimeSeconds >= 600 ? 'high'
      : s.avgTimeSeconds >= 0.05 || s.totalTimeSeconds >= 60 ? 'medium' : 'low';
    return {
      id: `${i.instanceId}|noindex|${shortHash(s.queryDigest)}`,
      queryDigests: [s.queryDigest],
      instanceId: i.instanceId,
      impact,
      type: 'Index' as const,
      title: cand ? `Add an index on ${cand.table} (${cand.columns.join(', ')})` : 'Index the statement that runs without an index',
      reason: `Runs without an index: ${fmtSeconds(s.avgTimeSeconds)} average over ${fmtCount(s.callCount)} calls.`,
      why: 'MySQL reports this statement pattern as executed without using an index, so each call scans rows it then throws away.',
      evidence: [
        { label: 'Calls', value: fmtCount(s.callCount) },
        { label: 'Average time', value: fmtSeconds(s.avgTimeSeconds) },
        { label: 'Total time', value: fmtSeconds(s.totalTimeSeconds) },
        { label: 'Rows examined / sent', value: `${fmtCount(s.rowsExamined)} / ${fmtCount(s.rowsSent)}` },
        { label: 'Statement', value: s.queryDigest.slice(0, 160) },
      ],
      command: cand ? indexDdl('mysql', cand.schema, cand.table, cand.columns) : `EXPLAIN ${s.queryDigest};`,
      commandKind: 'sql' as const,
      candidate: !!cand,
      notes: cand
        ? ['Read off the statement\'s WHERE columns. Run EXPLAIN with real values first and confirm it shows type: ALL on this table.']
        : ['Replace each ? with a real value, run EXPLAIN, and index the columns of the table it scans (type: ALL).'],
      risk: cand ? 'Low. The index takes disk space and adds a little cost to every write.' : 'None: EXPLAIN does not run the statement.',
      gain: `This pattern has used ${fmtSeconds(s.totalTimeSeconds)} of DB time since statistics were reset; an index usually removes most of it.`,
      source: 'performance_schema statement digests',
      collectedAt: s.collectedAt,
      weight: s.totalTimeSeconds,
    };
  });
}

function slowQueryFixes(i: FixInputs, alreadyCovered: Set<string>): Fix[] {
  const pg = isPg(i.engine);
  return i.queryStats
    .filter(s => s.avgTimeSeconds >= FIX_THRESHOLDS.slowAvgSeconds && s.callCount >= 10 && !alreadyCovered.has(s.queryDigest))
    .sort((a, b) => b.totalTimeSeconds - a.totalTimeSeconds)
    .slice(0, 5)
    .map(s => ({
      id: `${i.instanceId}|slow|${shortHash(s.queryDigest)}`,
      queryDigests: [s.queryDigest],
      instanceId: i.instanceId,
      impact: (s.totalTimeSeconds >= 600 ? 'high' : 'medium') as FixImpact,
      type: 'Query' as const,
      title: 'Speed up a slow statement',
      reason: `Averages ${fmtSeconds(s.avgTimeSeconds)} over ${fmtCount(s.callCount)} calls (${fmtSeconds(s.totalTimeSeconds)} in total).`,
      why: 'Statements averaging over half a second hold connections and locks long enough to slow everything queued behind them. The plan shows whether it is a missing index, a bad estimate or simply too much data per call.',
      evidence: [
        { label: 'Calls', value: fmtCount(s.callCount) },
        { label: 'Average / max', value: `${fmtSeconds(s.avgTimeSeconds)} / ${fmtSeconds(s.maxTimeSeconds)}` },
        { label: 'Total time', value: fmtSeconds(s.totalTimeSeconds) },
        { label: 'Statement', value: s.queryDigest.slice(0, 160) },
      ],
      command: pg ? `EXPLAIN (ANALYZE, BUFFERS)\n${s.queryDigest};` : `EXPLAIN ANALYZE\n${s.queryDigest};`,
      commandKind: 'sql' as const,
      notes: [pg ? 'Replace $1, $2… with real values first. EXPLAIN ANALYZE runs the statement, so wrap writes in BEGIN … ROLLBACK.' : 'Replace each ? with a real value first. EXPLAIN ANALYZE runs the statement.'],
      risk: 'None for reads; EXPLAIN ANALYZE executes the statement.',
      gain: `This pattern has used ${fmtSeconds(s.totalTimeSeconds)} of DB time since statistics were reset.`,
      source: pg ? 'pg_stat_statements' : 'performance_schema statement digests',
      collectedAt: s.collectedAt,
      weight: s.totalTimeSeconds,
    }));
}

function lockFixes(i: FixInputs): Fix[] {
  if (!isPg(i.engine)) return [];
  const blockers = i.lockWaits.filter(l => l.category === 'blocking' && /idle in transaction/i.test(l.state) && l.xactAgeSeconds >= FIX_THRESHOLDS.idleInTxnSeconds);
  const seen = new Set<string>();
  const out: Fix[] = [];
  for (const b of blockers.sort((x, y) => y.xactAgeSeconds - x.xactAgeSeconds)) {
    const key = `${b.usename}:${b.applicationName}`;
    if (seen.has(key)) continue;
    seen.add(key);
    const blocked = i.lockWaits.filter(l => l.category === 'blocked' && (l.blockedByPids ?? '').split(/[,\s]+/).includes(String(b.pid)));
    const longestWait = blocked.reduce((m, l) => Math.max(m, l.xactAgeSeconds), 0);
    const app = b.applicationName || 'an application';
    out.push({
      id: `${i.instanceId}|locks|${key}`,
      instanceId: i.instanceId,
      impact: blocked.length > 0 ? 'high' : 'medium',
      type: 'Locks',
      title: `Stop ${app} (${b.usename}) holding a transaction open`,
      reason: `Idle in a transaction for ${fmtSeconds(b.xactAgeSeconds)}${blocked.length ? `, blocking ${blocked.length} session${blocked.length > 1 ? 's' : ''}` : ''}.`,
      why: 'The session opened a transaction and is waiting on its client without committing. Until it does, it keeps every lock it took, so sessions that need those rows queue behind it.',
      evidence: [
        { label: 'Blocking session', value: `pid ${b.pid}, ${b.usename}, ${app}` },
        { label: 'Open for', value: fmtSeconds(b.xactAgeSeconds) },
        { label: 'Sessions blocked', value: String(blocked.length) },
        ...(blocked.length ? [{ label: 'Longest blocked', value: fmtSeconds(longestWait) }] : []),
      ],
      command: `-- End it now (rolls back its open transaction):\nSELECT pg_terminate_backend(${b.pid});\n-- Stop it happening again for this role (new sessions):\nALTER ROLE ${quoteIdent(b.usename, 'postgres')} SET idle_in_transaction_session_timeout = '60s';`,
      commandKind: 'sql',
      notes: ['Also ask the owners of the application to commit in smaller steps.', 'The timeout ends the whole session, so the client must reconnect.'],
      risk: 'Medium. Terminating rolls back that session\'s uncommitted work.',
      gain: blocked.length ? `${blocked.length} blocked session${blocked.length > 1 ? 's' : ''} released; future idle transactions end after 60 s.` : 'Idle transactions of this role end after 60 s.',
      source: 'pg_stat_activity (lock waits)',
      collectedAt: b.collectedAt,
      weight: b.xactAgeSeconds + longestWait * 10,
    });
  }
  return out;
}

/** Where to pool connections, in the terms of the cloud and engine. */
function poolerFor(i: FixInputs): string {
  const pg = isPg(i.engine);
  if (i.cloud === 'aws') return pg ? 'RDS Proxy, or PgBouncer in transaction mode' : 'RDS Proxy or ProxySQL';
  if (i.cloud === 'azure' && pg) return 'the built-in PgBouncer on flexible server, or PgBouncer in transaction mode';
  return pg ? 'PgBouncer in transaction mode' : 'ProxySQL';
}
const settingChange = (cloud: FixInputs['cloud']) =>
  cloud === 'aws' ? 'a parameter-group change' : cloud === 'gcp' ? 'a database flag change' : 'a server parameter change';

function connectionFixes(i: FixInputs): Fix[] {
  // The advice below is about max_connections and SQL poolers, so PostgreSQL and MySQL only.
  if (!isPg(i.engine) && !isMy(i.engine)) return [];
  const out: Fix[] = [];
  const m = i.instanceMetrics;
  if (m && m.maxConnections > 0) {
    const r = m.currentConnections / m.maxConnections;
    if (r >= FIX_THRESHOLDS.connectionsMedium) {
      out.push({
        id: `${i.instanceId}|connections|saturation`,
        instanceId: i.instanceId,
        impact: r >= FIX_THRESHOLDS.connectionsHigh ? 'high' : 'medium',
        type: 'Connections',
        title: 'Make room before connections run out',
        reason: `${m.currentConnections} of ${m.maxConnections} connections are open (${pct(r)}).`,
        why: 'At max_connections the server refuses new connections and the application sees "too many connections" errors. Most of the time the fix is fewer, shared connections rather than a higher limit.',
        evidence: [{ label: 'Open / max', value: `${m.currentConnections} / ${m.maxConnections}` }, { label: 'Used', value: pct(r) }],
        notes: [
          `Put a pooler in front (${poolerFor(i)}) and lower each app's pool size (for example HikariCP maximumPoolSize).`,
          isPg(i.engine)
            ? `Raising max_connections needs ${settingChange(i.cloud)} and a restart, and every connection costs server memory.`
            : `max_connections can be raised without a restart (${settingChange(i.cloud)}), but every connection costs server memory.`,
        ],
        risk: 'Low.',
        gain: 'Head-room before new connections start failing.',
        source: 'Agent instance metrics',
        collectedAt: m.collectedAt,
        weight: r,
      });
    }
  }
  const users = i.userActivity;
  const total = users.reduce((s, u) => s + u.totalConnections, 0);
  const idle = users.reduce((s, u) => s + u.idleConnections, 0);
  if (total > 0 && idle >= FIX_THRESHOLDS.idleConnMin && idle / total >= FIX_THRESHOLDS.idleConnShare) {
    const top = [...users].sort((a, b) => b.idleConnections - a.idleConnections)[0];
    out.push({
      id: `${i.instanceId}|connections|idle`,
      instanceId: i.instanceId,
      impact: 'low',
      type: 'Connections',
      title: `Pool the ${idle} idle connections`,
      reason: `${idle} of ${total} open connections are idle${top ? `; ${top.username} holds ${top.idleConnections}` : ''}.`,
      why: 'Each idle connection is a server process holding memory while doing nothing. A pooler lets many application threads share a few server connections.',
      evidence: [
        { label: 'Idle / open', value: `${idle} / ${total}` },
        ...(top ? [{ label: 'Most idle', value: `${top.username}: ${top.idleConnections}` }] : []),
      ],
      notes: [`A pooler (${poolerFor(i)}) typically cuts server connections to a small multiple of the active sessions.`, 'Or lower the application pool sizes to what the active sessions need.'],
      risk: 'Low. Session-level features (SET, temp tables, advisory locks) need care behind a transaction pooler.',
      gain: `Up to ${idle} server connections freed.`,
      source: isPg(i.engine) ? 'pg_stat_activity' : 'PROCESSLIST',
      collectedAt: users[0]?.collectedAt,
      weight: idle,
    });
  }
  if (isPg(i.engine) && m?.cacheHitRatio && m.cacheHitRatio < FIX_THRESHOLDS.cacheHitWarn) {
    out.push({
      id: `${i.instanceId}|config|cachehit`,
      instanceId: i.instanceId,
      impact: 'low',
      type: 'Config',
      title: 'Serve more reads from memory',
      reason: `Only ${(m.cacheHitRatio * 100).toFixed(2)}% of block reads come from shared_buffers.`,
      why: 'Below 99% on a transactional database, enough reads go to disk to add latency. The cause is either a working set bigger than memory or queries that read more than they need.',
      evidence: [{ label: 'Cache hit', value: `${(m.cacheHitRatio * 100).toFixed(2)}%` }],
      command: 'SHOW shared_buffers;\n-- Tables read from disk most:\nSELECT relname, heap_blks_read, heap_blks_hit\nFROM pg_statio_user_tables\nORDER BY heap_blks_read DESC\nLIMIT 10;',
      commandKind: 'sql',
      notes: ['Fix the full-table scans listed here first; they are the usual cause.', 'If the working set really is bigger than memory, move to an instance size with more memory.'],
      risk: 'None: this only reads statistics.',
      gain: 'Fewer disk reads and lower read latency.',
      source: 'pg_stat_database',
      collectedAt: m.collectedAt,
      weight: 1 - m.cacheHitRatio,
    });
  }
  return out;
}

function snapshotFixes(i: FixInputs): Fix[] {
  if (i.cloud !== 'aws') return [];
  return i.snapshots.filter(s => s.ageDays > FIX_THRESHOLDS.oldSnapshotDays).map(s => ({
    id: `${i.instanceId}|snapshot|${s.snapshotId}`,
    instanceId: i.instanceId,
    impact: 'low' as const,
    type: 'Cost' as const,
    title: `Delete the old manual snapshot ${s.snapshotId}`,
    reason: `${s.ageDays} days old, about $${s.estimatedMonthlyCost.toFixed(2)} a month.`,
    why: 'Manual snapshots are kept, and billed, until someone deletes them. Automated backups already cover recent recovery points.',
    evidence: [{ label: 'Age', value: `${s.ageDays} days` }, { label: 'Size', value: `${s.sizeGb} GB` }, { label: 'Cost', value: `$${s.estimatedMonthlyCost.toFixed(2)}/mo` }],
    command: `aws rds delete-db-snapshot \\\n  --db-snapshot-identifier ${s.snapshotId} \\\n  --region ${s.region}`,
    commandKind: 'shell' as const,
    notes: ['Keep it if it is the only copy from before a migration or an upgrade you might roll back.'],
    risk: 'Deleting a snapshot is permanent.',
    gain: `$${s.estimatedMonthlyCost.toFixed(2)} a month saved.`,
    source: 'RDS snapshots',
    weight: s.estimatedMonthlyCost,
  }));
}

/** Every fix for one database, ranked. */
export function buildFixes(i: FixInputs): Fix[] {
  // A statement already explained by an index fix does not also get a generic "slow" fix.
  const covered = new Set<string>(i.queryStats.filter(s => s.noIndexUsed && isMy(i.engine)).map(s => s.queryDigest));
  const seq = seqScanFixes(i, covered);
  const noIdx = noIndexFixes(i);
  return rankFixes([
    ...securityFixes(i),
    ...lockFixes(i),
    ...seq,
    ...noIdx,
    ...slowQueryFixes(i, covered),
    ...vacuumFixes(i),
    ...unusedIndexFixes(i),
    ...connectionFixes(i),
    ...snapshotFixes(i),
  ]);
}

// ── Matching account-level agent rows to an instance ──────────────────────────
/** The drawer's rule: agent host equals the agent host, or its hostname is inside the RDS endpoint. */
export function hostMatcher(inst: { instanceId: string; agentHost?: string; endpoint?: string }) {
  return (dbHost: string | undefined) => {
    if (!dbHost) return false;
    if (inst.agentHost && dbHost === inst.agentHost) return true;
    const h = dbHost.split(':')[0];
    return !!(h && inst.endpoint && inst.endpoint.includes(h));
  };
}
