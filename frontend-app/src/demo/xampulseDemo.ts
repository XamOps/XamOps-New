/**
 * DEMO DATA for XamPulse. Generated, deterministic sample data that is NOT from any AWS account.
 * Only reachable when isXpDemo() is true: the demo account's session (demo.xamops@xammer.in), or the local dev
 * server's screenshot-test toggle. Real users never see this data.
 * Never used as a fallback for failed requests. Every account returned here carries demo: true so the UI
 * shows the DEMO banner and pills. Hosts are named demo-* with instance ids i-demo*.
 */
import { XpApiError } from '../api/xampulseErrors';
import { apmAwsCalls, apmHosts, apmOperation, apmOverview, apmPeerCalls, apmService, apmServiceCalls, apmServicePlaces, apmTrace, apmTraces } from './xampulseApmDemo';
import type {
  XpAccountRef, XpAlertRule, XpAttentionItem, XpChangeFeedItem, XpChangeToken, XpLogNoise, XpLogNoiseFinding, XpInfraConnection, XpInfraProcess, XpInfraRelation, XpInfraResource, XpInfrastructure, XpBucketCandidate, XpChange, XpChannel, XpChecklistCheck, XpContainerRow, XpContainerSummary, XpEvent,
  XpForecast, XpHealth, XpDiskFilesystem, XpHostDisk, XpHostJvms, XpHostLimits, XpHostMemory, XpHostRow, XpMemoryOwner, XpJvm, XpJvmPoint, XpHostSummary, XpIncident, XpInsight, XpInstanceCandidate, XpLane, XpLimitFinding, XpLimitSignal, XpLogRow,
  XpLogSource, XpMetricCatalogEntry, XpMetricQueryRequest, XpMetricQueryResponse, XpMetricSeries, XpOverview,
  XpProcessRow, XpSeverity, XpSetupOverview, XpSilence, XpTrustPanel, XpUsage, XpScope, XpLogSearchRequest,
  XpLogFacetsRequest, XpLogHistogramRequest, XpLogPatternsRequest, XpLogPattern,
  XpAlertPreview, XpFiring, XpPeers, XpPeerMetric, XpInvestigation, XpHypothesis, XpExposure, XpCostPerf, XpRunbook, XpExplain, XpExplainContributor,
  XpChannelInput, XpDisk, XpPredefinedAlert, XpEmailRecipients, XpRecipientCandidate,
  XpConnectionLink, XpConnections, XpContainerCosts, XpContainerDisk, XpContainerMemory, XpContainerProcesses, XpContainerRequests, XpDiskPerf, XpHostDiskPerf, XpHostNetHealth,
} from '../types/xampulse';
import { toCondition, type Simple } from '../components/XamPulse/alerts/watches';
import { diskFleet, diskStatusOf, hostDiskStatus } from '../utils/xampulse/disk';

const ACCOUNT_ID = 1;
const MIN = 60_000;

function rng(seed: number): () => number {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

interface DemoHost { id: string; name: string; type: string; cpu: number; mem: number; disk: number; health: XpHealth; reason?: string }
const HOSTS: DemoHost[] = [
  { id: 'i-demo0001', name: 'demo-web-1', type: 't3.large', cpu: 34, mem: 52, disk: 41, health: 'OK' },
  { id: 'i-demo0002', name: 'demo-web-2', type: 't3.large', cpu: 38, mem: 55, disk: 43, health: 'OK' },
  { id: 'i-demo0003', name: 'demo-web-3', type: 't3.large', cpu: 78, mem: 61, disk: 44, health: 'WARN', reason: 'CPU steal is 14%, above the 10% baseline' },
  { id: 'i-demo0004', name: 'demo-api-1', type: 'm5.xlarge', cpu: 45, mem: 63, disk: 38, health: 'OK' },
  { id: 'i-demo0005', name: 'demo-api-2', type: 'm5.xlarge', cpu: 52, mem: 91, disk: 40, health: 'CRIT', reason: 'Out-of-memory kills in the last 30 minutes' },
  { id: 'i-demo0006', name: 'demo-db-1', type: 'r5.xlarge', cpu: 29, mem: 72, disk: 86, health: 'WARN', reason: '/var is 86% full and growing' },
  { id: 'i-demo0011', name: 'demo-web-4', type: 't3.large', cpu: 36, mem: 49, disk: 40, health: 'OK' },
  { id: 'i-demo0012', name: 'demo-worker-1', type: 'm5.large', cpu: 58, mem: 66, disk: 47, health: 'OK' },
  { id: 'i-demo0013', name: 'demo-worker-2', type: 'm5.large', cpu: 54, mem: 62, disk: 45, health: 'OK' },
  { id: 'i-demo0014', name: 'demo-cache-1', type: 'r5.large', cpu: 22, mem: 71, disk: 12, health: 'OK' },
  { id: 'i-demo0015', name: 'demo-queue-1', type: 'm5.large', cpu: 31, mem: 57, disk: 9, health: 'OK' },
  { id: 'i-demo0016', name: 'demo-search-1', type: 'r5.xlarge', cpu: 49, mem: 84, disk: 93, health: 'WARN', reason: 'Memory is 84% and the JVM heap is nearly full' },
];

/** The Infrastructure map models the first six hosts only; the Hosts and Overview pages show the whole fleet. */
const INFRA_HOSTS = 6;
const nowMs = (): number => Date.now();
const iso = (ms: number): string => new Date(ms).toISOString();

function series(seed: number, base: number, amp: number, from: number, to: number, stepMs: number, drift = 0): [number, number][] {
  const r = rng(seed);
  const out: [number, number][] = [];
  const total = Math.max(1, Math.floor((to - from) / stepMs));
  for (let i = 0; i <= total; i += 1) {
    const t = from + i * stepMs;
    const wave = Math.sin((t / 3_600_000) * Math.PI / 6) * amp;
    const v = base + wave + (r() - 0.5) * amp * 0.6 + drift * (i / total);
    out.push([t, Math.max(0, Math.min(100, Number(v.toFixed(2))))]);
  }
  return out;
}

const hostIndex = (id: string): number => Math.max(0, HOSTS.findIndex((h) => h.id === id));

/** Demo filesystems: a 30 GB root at 41% (as the summary's / series) and a data volume sized by the host's role at its disk %. */
const ROOT_PCT = 41;
const DATA_GB: Record<string, number> = { web: 50, api: 100, db: 500, worker: 200, cache: 400, queue: 300, search: 300 };
function demoDisks(h: DemoHost): XpDisk[] {
  const gb = 1024 ** 3;
  const one = (mountpoint: string, device: string, sizeGb: number, pct: number): XpDisk => {
    const size = sizeGb * gb;
    const used = Math.round((size * pct) / 100);
    return { mountpoint, device, type: 'xfs', sizeBytes: size, usedBytes: used, freeBytes: size - used, usedPct: pct, status: diskStatusOf(pct, size) };
  };
  return [one('/', '/dev/nvme0n1p1', 30, ROOT_PCT), one('/var', '/dev/nvme1n1', DATA_GB[h.name.split('-')[1]] ?? 100, h.disk)];
}

// ---- built-in (predefined) alerts: the backend's catalog (PredefinedAlertCatalog), with the demo account's settings ----
type PredefinedDef = [key: string, title: string, severity: string, threshold: [unit: string, dflt: number, min: number, max: number] | null, immediate: boolean, words: (v: number) => string];
const PREDEFINED: PredefinedDef[] = [
  ['cpu_usage', 'High CPU usage', 'HIGH', ['%', 90, 50, 99], false, (v) => `CPU busy above ${v}% (5-minute average)`],
  ['cpu_spike', 'Unusual CPU spike', 'MEDIUM', null, false, () => 'CPU far outside its learned normal range'],
  ['memory_usage', 'High memory usage', 'HIGH', ['%', 90, 50, 99], false, (v) => `Memory used above ${v}% (5-minute average)`],
  ['memory_spike', 'Unusual memory spike', 'MEDIUM', null, false, () => 'Memory far outside its learned normal range'],
  ['disk_pressure', 'Disk storage pressure', 'HIGH', ['%', 85, 50, 99], false, (v) => `A filesystem more than ${v}% full`],
  ['disk_forecast', 'Disk forecast to fill', 'MEDIUM', ['days', 7, 1, 90], false, (v) => `A filesystem forecast to fill within ${v} days`],
  ['host_unreachable', 'Host down or unreachable', 'CRITICAL', ['minutes', 5, 2, 60], true, (v) => `No data from a host for ${v} minutes`],
  ['container_down', 'Container down', 'CRITICAL', null, true, () => 'A container stopped'],
  ['container_restarting', 'Container repeatedly restarting', 'HIGH', null, false, () => 'A container restarting again and again'],
  ['cpu_steal', 'High CPU steal', 'MEDIUM', ['%', 10, 2, 50], false, (v) => `CPU steal above ${v}% for 10 minutes (the hypervisor gave this server's CPU time to others)`],
  ['io_wait', 'High I/O wait', 'MEDIUM', ['%', 30, 5, 90], false, (v) => `CPU waiting on disk I/O above ${v}% for 10 minutes`],
  ['memory_forecast', 'Memory forecast to run out', 'MEDIUM', ['days', 7, 1, 90], false, (v) => `Memory use forecast to reach 100% within ${v} days (a steady rise, as from a leak)`],
  ['network_allowance', 'Network allowance exceeded', 'HIGH', null, false, () => "EC2 dropped or queued packets over the instance's network allowance (bandwidth, packets per second, connections or link-local) in the last 5 minutes"],
  ['conntrack_full', 'Connection tracking nearly full', 'HIGH', ['%', 90, 50, 99], false, (v) => `The connection tracking table more than ${v}% full (new connections start failing when it is full)`],
  ['resource_pressure', 'Sustained resource pressure', 'MEDIUM', null, false, () => 'Tasks stalled for 10 minutes: memory (all tasks) 10% or more, I/O (all tasks) 30% or more, or CPU (some tasks) 50% or more of the time'],
  ['file_handles', 'File handles near limit', 'MEDIUM', ['%', 90, 50, 99], false, (v) => `Open file handles above ${v}% of the system limit`],
  ['ec2_event', 'Spot interruption or scheduled maintenance', 'HIGH', null, true, () => 'A Spot interruption notice, a rebalance recommendation or scheduled maintenance for the instance'],
  ['load_per_core', 'Load above core count', 'MEDIUM', ['x cores', 1.5, 1, 10], false, (v) => `1-minute load above ${v} times the CPU cores for 10 minutes`],
  ['jvm_heap', 'Java heap nearly full', 'HIGH', ['%', 90, 50, 99], false, (v) => `A Java process's heap stayed above ${v}% of its maximum for 5 minutes, even right after garbage collection (it is about to fail with OutOfMemoryError)`],
  ['jvm_gc', 'Java stuck in garbage collection', 'HIGH', ['%', 20, 5, 90], false, (v) => `A Java process spent more than ${v}% of the last 5 minutes in garbage collection (requests stall meanwhile; this usually comes just before OutOfMemoryError)`],
];
/** The application (app-down) alerts (PredefinedAlertCatalog APPLICATION): none has a threshold; the last 4 start off. */
type ApplicationDef = [key: string, title: string, severity: string, immediate: boolean, defaultEnabled: boolean, words: string];
const APPLICATION: ApplicationDef[] = [
  ['port_stopped', 'Port stopped listening', 'CRITICAL', true, true, 'A TCP port that was listening for the last 24 hours stops listening for 5 minutes while the server still reports'],
  ['service_down', 'Service crashed or crash-looping', 'CRITICAL', true, true, 'A service or long-running process that ran for the last 24 hours has no process for 5 minutes, or crashes and restarts 3 times in 15 minutes, while the server still reports'],
  ['apm_error_spike', 'Service error rate jump', 'HIGH', false, false, "A service's requests failing at 5% or more in 10 minutes and 3 times its rate over the last 24 hours (at least 20 requests)"],
  ['apm_latency_spike', 'Service response time jump', 'MEDIUM', false, false, "A service's 95th percentile response time in 10 minutes at twice its level over the last 24 hours and 100 ms or more above it (at least 20 requests)"],
  ['apm_traffic_stopped', 'Service stopped receiving requests', 'HIGH', false, false, 'A service that gets requests nearly every minute receives none for 10 minutes while its servers still report'],
  ['log_error_burst', 'Error burst in logs', 'HIGH', false, false, '50 or more error lines in 10 minutes (5 times the usual rate) or a new error message seen 5 times in 10 minutes'],
];
/** The security alerts (PredefinedAlertCatalog SECURITY): on by default, no threshold. */
const SECURITY: ApplicationDef[] = [
  ['crypto_mining', 'Possible crypto mining', 'CRITICAL', true, true, 'A process on the miner list using 80% of a CPU core or more for 13 of 15 minutes, or a process using that much CPU while the server connects to a mining pool port or looked up a mining pool, for 10 of 15 minutes'],
];
const predefinedSettings: Record<string, { enabled?: boolean; email?: boolean; threshold?: number; emailRecipients?: XpEmailRecipients }> = {};
/** The demo account's team, for choosing who an alert emails. */
const DEMO_RECIPIENTS: XpRecipientCandidate[] = [
  { userId: 1, name: 'demo.xamops@xammer.in', email: 'demo.xamops@xammer.in', you: true, primary: true },
  { userId: 2, name: 'DEMO Priya', email: 'priya@example.com', you: false, primary: false },
  { userId: 3, name: 'DEMO Rahul', email: 'rahul@example.com', you: false, primary: false },
];
function demoPredefined(): XpPredefinedAlert[] {
  return PREDEFINED.map(([key, title, severity, t, immediate, words]) => {
    const mine = predefinedSettings[key] ?? {};
    const threshold = t ? (mine.threshold ?? t[1]) : null;
    return {
      accountId: ACCOUNT_ID, key, title, severity, enabled: mine.enabled ?? true, email: mine.email ?? true, threshold,
      defaultThreshold: t ? t[1] : null, unit: t ? t[0] : null, min: t ? t[2] : null, max: t ? t[3] : null,
      customized: mine.enabled === false || mine.email === false || mine.threshold != null || mine.emailRecipients != null,
      emailRecipients: mine.emailRecipients ?? null,
      description: `${words(threshold ?? 0)}${immediate ? '; opens an incident at once.' : '; opens an incident when seen 3 times in 15 minutes.'}`,
    };
  });
}
function demoApplication(): XpPredefinedAlert[] {
  return demoBuiltIn(APPLICATION);
}
function demoSecurity(): XpPredefinedAlert[] {
  return demoBuiltIn(SECURITY);
}
/** The alerts of defs (application or security) with the demo account's settings. */
function demoBuiltIn(defs: ApplicationDef[]): XpPredefinedAlert[] {
  return defs.map(([key, title, severity, immediate, defaultEnabled, words]) => {
    const mine = predefinedSettings[key] ?? {};
    const enabled = mine.enabled ?? defaultEnabled;
    return {
      accountId: ACCOUNT_ID, key, title, severity, enabled, email: mine.email ?? true, threshold: null,
      defaultThreshold: null, unit: null, min: null, max: null,
      customized: enabled !== defaultEnabled || mine.email === false || mine.emailRecipients != null,
      emailRecipients: mine.emailRecipients ?? null, defaultEnabled,
      description: `${words}${immediate ? '; opens an incident at once.' : '; opens an incident when seen 3 times in 15 minutes.'}`,
    };
  });
}

function hostRow(h: DemoHost, i: number): XpHostRow {
  const to = nowMs();
  const disks = demoDisks(h);
  return {
    accountId: ACCOUNT_ID, instanceId: h.id, name: h.name, region: 'us-east-1', platform: 'Linux', instanceType: h.type, state: 'running',
    health: h.health, score: h.health === 'OK' ? 92 - i : h.health === 'WARN' ? 68 : 41, reason: h.reason,
    cpuPct: h.cpu, memPct: h.mem, diskPct: Math.max(...disks.map((d) => d.usedPct)), netInBps: 120_000 * (i + 1), netOutBps: 80_000 * (i + 1), load1: Number((h.cpu / 40).toFixed(2)),
    cpuSpark: series(100 + i, h.cpu, 8, to - 60 * MIN, to, 5 * MIN).map((p) => p[1]), lastSeenAt: iso(to - 20_000), agentStatus: 'ACTIVE',
    collectionLevel: 'T1', tags: { env: 'demo', role: h.name.split('-')[1] },
    diskSizeBytes: disks.reduce((t, d) => t + d.sizeBytes, 0), diskUsedBytes: disks.reduce((t, d) => t + d.usedBytes, 0), diskStatus: hostDiskStatus(disks),
  };
}

// ---- logs ----
const SERVICES: Record<string, string[]> = {
  nginx: ['GET /api/v1/orders 200 12ms', 'GET /healthz 200 1ms', 'POST /api/v1/login 401 8ms', 'GET /static/app.js 304 2ms', 'upstream timed out (110: Connection timed out) while reading response header'],
  app: ['order 4821 processed in 233ms', 'cache miss for key user:9921', 'retrying payment provider call attempt 2', 'user 5521 signed in', 'slow query detected: 1840ms'],
  auth: ['Accepted publickey for ec2-user from 10.0.4.12', 'Failed password for invalid user admin from 203.0.113.9', 'session opened for user ec2-user'],
  syslog: ['systemd[1]: Started Daily apt download activities.', 'kernel: TCP: request_sock_TCP: Possible SYN flooding on port 443', 'CRON[2211]: (root) CMD (/usr/local/bin/rotate-logs)'],
  oom: ['Out of memory: Killed process 8123 (java) total-vm:6021432kB', 'java.lang.OutOfMemoryError: Java heap space'],
};

let logPool: XpLogRow[] | null = null;
function pool(): XpLogRow[] {
  const now = nowMs();
  if (logPool && now - Date.parse(logPool[0].ts) < 30 * MIN) return logPool;
  const r = rng(42);
  const rows: XpLogRow[] = [];
  const names = Object.keys(SERVICES);
  for (let i = 0; i < 1800; i += 1) {
    const h = HOSTS[Math.floor(r() * HOSTS.length)];
    let svc = names[Math.floor(r() * (names.length - 1))];
    if (h.name === 'demo-api-2' && r() < 0.18) svc = 'oom';
    const msgs = SERVICES[svc];
    const body = msgs[Math.floor(r() * msgs.length)];
    const sev: XpSeverity = svc === 'oom' ? 'ERROR' : /timed out|Failed|slow query|retrying/.test(body) ? (r() < 0.5 ? 'WARN' : 'ERROR') : r() < 0.06 ? 'DEBUG' : 'INFO';
    const ts = now - Math.floor(r() * r() * 24 * 60 * MIN);
    rows.push({
      id: `demo-${i}`, ts: iso(ts), accountId: ACCOUNT_ID, region: 'us-east-1', instanceId: h.id, service: svc === 'oom' ? 'kernel' : svc,
      source: svc === 'nginx' ? '/var/log/nginx/access.log' : svc === 'auth' ? '/var/log/auth.log' : '/var/log/syslog', severity: sev, body,
      attrs: { host: h.name, 'xp.demo': 'true' },
      // The app runs as the "api" container on the api hosts and nginx as a container on web-1 (Container 360 logs).
      ...(svc === 'app' && (h.name === 'demo-api-1' || h.name === 'demo-api-2') ? { containerId: '8c41d07e9a13bb22', container: 'api' }
        : svc === 'nginx' && h.name === 'demo-web-1' ? { containerId: 'c3c7a1e0d2f4cc33', container: 'nginx' } : {}),
    });
  }
  // A failure the app logs at INFO (the Logs Noise view finds it). Added after the loop: the random sequence the
  // other demo rows come from is unchanged.
  for (let k = 0; k < 12; k += 1) {
    rows.push({ id: `demo-wh-${k}`, ts: iso(now - (k * 2 + 1) * 3_600_000), accountId: ACCOUNT_ID, region: 'us-east-1', instanceId: 'i-demo0004', service: 'app',
      source: '/var/log/syslog', severity: 'INFO', body: `payment webhook delivery failed, will retry (attempt ${(k % 3) + 1}, order ${4800 + k})`,
      attrs: { host: 'demo-api-1', 'xp.demo': 'true' }, containerId: '8c41d07e9a13bb22', container: 'api' });
  }
  rows.sort((a, b) => Date.parse(b.ts) - Date.parse(a.ts));
  logPool = rows;
  return rows;
}

const SEV_RANK: XpSeverity[] = ['TRACE', 'DEBUG', 'INFO', 'WARN', 'ERROR', 'FATAL'];

function matches(row: XpLogRow, query: string): boolean {
  const tokens = query.match(/-?[\w.]+:"[^"]*"|-?[\w.]+:\([^)]*\)|"[^"]*"|\S+/g) ?? [];
  for (const raw of tokens) {
    if (raw === 'AND' || raw === 'OR' || raw === '(' || raw === ')') continue;
    let neg = false;
    let tok = raw;
    if (tok.startsWith('-')) { neg = true; tok = tok.slice(1); }
    let hit: boolean;
    const m = /^([\w.]+):(.*)$/.exec(tok);
    if (m) {
      const vals = m[2].replace(/^\(|\)$/g, '').split(/\s+OR\s+/).map((v) => v.replace(/^[><=]+/, '').replace(/^"|"$/g, '').toLowerCase());
      const f = m[1].toLowerCase();
      const have = f === 'service' ? row.service : f === 'severity' || f === 'level' ? row.severity : f === 'instance' || f === 'instance_id' || f === 'host' ? row.instanceId : f === 'source' ? row.source : f === 'region' ? row.region : f === 'container' ? row.containerId ?? '' : '';
      const floor = (f === 'severity' || f === 'level') && m[2].startsWith('>=') ? SEV_RANK.indexOf(vals[0].toUpperCase() as XpSeverity) : -1;
      // A container is matched by its name, or by its id or the id's 12-character short form (as the server does).
      const containerHit = f === 'container' && vals.some((v) => (row.container ?? '').toLowerCase() === v || (!!row.containerId && /^[0-9a-f]{12,64}$/.test(v) && row.containerId.startsWith(v)));
      hit = containerHit || (floor >= 0 ? SEV_RANK.indexOf(row.severity) >= floor
        : vals.some((v) => have.toLowerCase() === v || (v.endsWith('*') && have.toLowerCase().startsWith(v.slice(0, -1)))));
    } else {
      hit = row.body.toLowerCase().includes(tok.replace(/^"|"$/g, '').toLowerCase());
    }
    if (neg ? hit : !hit) return false;
  }
  return true;
}

function filtered(scope: XpScope, query: string): XpLogRow[] {
  const from = Date.parse(scope.from);
  const to = Date.parse(scope.to);
  const inst = scope.resource?.instanceIds;
  return pool().filter((r) => {
    const t = Date.parse(r.ts);
    return t >= from && t <= to && (!inst || inst.length === 0 || inst.includes(r.instanceId)) && matches(r, query);
  });
}

function logSearch(req: XpLogSearchRequest) {
  const rows = filtered(req.scope, req.query);
  const limit = req.limit ?? 200;
  const offset = req.cursor ? Number(req.cursor) || 0 : 0;
  const page = rows.slice(offset, offset + limit);
  const next = offset + limit < rows.length ? String(offset + limit) : undefined;
  return { rows: page, nextCursor: next, scanned: { rows: rows.length, bytes: rows.length * 180 }, tookMs: 12, truncated: false, parsed: { normalised: req.query.trim() } };
}

function logHistogram(req: XpLogHistogramRequest) {
  const rows = filtered(req.scope, req.query);
  const from = Date.parse(req.scope.from);
  const to = Date.parse(req.scope.to);
  const n = Math.min(req.buckets ?? 60, 120);
  const step = Math.max(1000, Math.floor((to - from) / n));
  const buckets = Array.from({ length: n }, (_, i) => ({ t: iso(from + i * step), counts: {} as Partial<Record<XpSeverity, number>> }));
  rows.forEach((r) => {
    const idx = Math.min(n - 1, Math.floor((Date.parse(r.ts) - from) / step));
    if (idx >= 0) buckets[idx].counts[r.severity] = (buckets[idx].counts[r.severity] ?? 0) + 1;
  });
  return { bucketSec: Math.round(step / 1000), buckets };
}

function logFacets(req: XpLogFacetsRequest) {
  const rows = filtered(req.scope, req.query);
  const pick = (f: string, r: XpLogRow): string => (f === 'service' ? r.service : f === 'severity' ? r.severity : f === 'instance_id' ? r.instanceId : f === 'source' ? r.source : f === 'region' ? r.region : f === 'container' ? (r.container ?? r.containerId ?? '') : '');
  return {
    approx: false,
    facets: req.fields.map((field) => {
      const m = new Map<string, number>();
      rows.forEach((r) => { const v = pick(field, r); if (v) m.set(v, (m.get(v) ?? 0) + 1); });
      const limit = req.all && field !== 'trace_id' && !field.startsWith('attr.') ? Infinity : req.topN ?? 8;
      return { field, values: Array.from(m.entries()).sort((a, b) => b[1] - a[1]).slice(0, limit).map(([value, count]) => ({ value, count })) };
    }),
  };
}

/**
 * Demo loops and noise, in the shape /logs/noise returns: the health checks that are a quarter of the logs, a
 * connection-pool warning repeating since the deploy, and a delivery failure logged as INFO. DEMO data.
 */
function logNoise(req: { scope: XpScope; query: string }): XpLogNoise {
  const rows = filtered(req.scope, req.query);
  const from = Date.parse(req.scope.from);
  const to = Date.parse(req.scope.to);
  const days = Math.max(1, to - from) / 86_400_000;
  const sample = (word: string) => rows.find((r) => r.body.toLowerCase().includes(word)) ?? rows[0];
  const total = Math.max(rows.length, Math.round(120_000 * days));
  const f = (tpl: string, template: string, kinds: XpLogNoiseFinding['kinds'], perDay: number, avgBytes: number, extra: Partial<XpLogNoiseFinding>, word: string): XpLogNoiseFinding => {
    const lines = Math.round(perDay * days);
    const s0 = sample(word);
    return { tpl, template, kinds, lines, bytes: lines * avgBytes, sharePct: Math.round((1000 * lines) / total) / 10, linesPerDay: perDay, bytesPerDay: perDay * avgBytes,
      spanMinutes: Math.round((to - from) / 60_000), firstSeen: iso(from), lastSeen: iso(to - 20_000), stillGoing: true, severity: 'INFO', hosts: 1,
      sampleId: s0?.id ?? '', sampleAccountId: s0?.accountId ?? ACCOUNT_ID, ...extra };
  };
  // The same messages the demo logs (see SERVICES and the webhook lines in pool()), so "Show lines" finds them.
  const findings: XpLogNoiseFinding[] = rows.length ? [
    f('demo-healthz', 'GET /healthz # #ms', ['LOOP', 'HEAVY'], 28_800, 110,
      { everySec: 3, container: 'nginx', instance: 'i-demo0001', hosts: 3 }, 'healthz'),
    f('demo-retry', 'retrying payment provider call attempt #', ['LOOP'], 7_200, 60,
      { everySec: 12, severity: 'WARN', container: 'api', instance: 'i-demo0005', firstSeen: iso(Math.max(from, to - 3 * 3_600_000)) }, 'retrying'),
    f('demo-webhook', 'payment webhook delivery failed, will retry (attempt #, order #)', ['HIDDEN_FAILURE'], 12, 80,
      { container: 'api', instance: 'i-demo0004', stillGoing: false, lastSeen: iso(to - 3_600_000) }, 'webhook'),
  ] : [];
  const noisy = findings.filter((x) => x.kinds.includes('LOOP') || x.kinds.includes('HEAVY'));
  return { from: req.scope.from, to: req.scope.to, totalLines: total, totalBytes: total * 120,
    noisyPct: Math.round((1000 * noisy.reduce((n, x) => n + x.lines, 0)) / total) / 10, noisyBytesPerDay: noisy.reduce((n, x) => n + x.bytesPerDay, 0), findings };
}

function logPatterns(req: XpLogPatternsRequest): { patterns: XpLogPattern[] } {
  const rows = filtered(req.scope, req.query);
  const groups = new Map<string, { n: number; sample: XpLogRow }>();
  rows.forEach((r) => {
    const tpl = r.body.replace(/\d+/g, '<N>');
    const g = groups.get(tpl);
    if (g) g.n += 1; else groups.set(tpl, { n: 1, sample: r });
  });
  const r = rng(7);
  return {
    patterns: Array.from(groups.entries()).sort((a, b) => b[1].n - a[1].n).slice(0, req.limit ?? 20).map(([template, g], i) => ({
      patternId: `p${i}`, template, count: g.n, deltaPct: i === 2 ? null : Math.round((r() - 0.4) * 120), isNew: i === 2, trend: Array.from({ length: 12 }, () => Math.round(r() * g.n / 6)),
      firstSeen: i === 2 ? iso(nowMs() - 25 * MIN) : g.sample.ts, sampleId: g.sample.id, sampleAccountId: g.sample.accountId, severity: g.sample.severity,
    })),
  };
}

// ---- hosts ----
function lanesFor(h: DemoHost): XpLane[] {
  const lane = (l: XpLane['lane'], health: XpHealth, reason: string): XpLane => ({ lane: l, health, reason });
  return [
    lane('CPU', h.name === 'demo-web-3' ? 'WARN' : 'OK', h.name === 'demo-web-3' ? 'Steal 14% for 40 minutes (baseline 2%)' : `Average ${h.cpu}% over the range`),
    lane('MEMORY', h.mem > 85 ? 'CRIT' : 'OK', h.mem > 85 ? `Memory ${h.mem}%, swapping` : `Memory ${h.mem}%, no swapping`),
    lane('DISK', h.disk >= 90 ? 'CRIT' : h.disk > 80 ? 'WARN' : 'OK', h.name === 'demo-db-1' ? '/var 86% full, about 6 days left' : h.disk > 80 ? `/var ${h.disk}% full` : `Disks under ${Math.max(h.disk, ROOT_PCT) + 5}%`),
    lane('NETWORK', 'OK', 'No errors or drops'),
    lane('ERRORS', h.name === 'demo-api-2' ? 'CRIT' : 'OK', h.name === 'demo-api-2' ? '38 errors in 30 minutes, mostly OOM kills' : 'Error rate normal'),
    lane('FRESHNESS', 'OK', 'Last data 20 seconds ago'),
  ];
}

/** Generator values (0..100) as megabytes per second, expressed in bytes per second. */
const mb = (pts: [number, number][]): [number, number][] => pts.map(([t, v]) => [t, v * 1024 * 1024]);

/** The demo's "usual" range: the generator's daily wave without noise or drift, give or take most of its amplitude. */
function demoBand(base: number, amp: number, from: number, to: number, stepMs: number): [number, number, number][] {
  const out: [number, number, number][] = [];
  for (let t = from; t <= to; t += stepMs) {
    const mid = base + Math.sin((t / 3_600_000) * Math.PI / 6) * amp;
    out.push([t, Math.max(0, mid - amp * 0.8), Math.min(100, mid + amp * 0.8)]);
  }
  return out;
}

function hostSummary(id: string, from: number, to: number, compareOffsetSec?: number): XpHostSummary {
  const i = hostIndex(id);
  const h = HOSTS[i];
  const step = Math.max(MIN, Math.floor((to - from) / 120));
  const s: Record<string, [number, number][]> = {
    'system.cpu.utilization': series(200 + i, h.cpu, 10, from, to, step, h.name === 'demo-web-3' ? 25 : 0),
    'system.cpu.utilization{state=steal}': series(210 + i, h.name === 'demo-web-3' ? 9 : 1, 3, from, to, step, h.name === 'demo-web-3' ? 6 : 0),
    'system.cpu.utilization{state=iowait}': series(220 + i, 3, 2, from, to, step),
    'system.memory.utilization': series(230 + i, h.mem, 4, from, to, step, h.name === 'demo-api-2' ? 12 : 0),
    'system.paging.utilization': series(240 + i, h.name === 'demo-api-2' ? 40 : 2, 3, from, to, step),
    // Bytes per second moved to and from swap: demo-api-2 reads its swapped-out memory back while it works.
    'system.paging.operations{direction=page_in,type=major}': h.name === 'demo-api-2' ? mb(series(244, 30, 18, from, to, step).map(([t, v]) => [t, v * 0.08] as [number, number])) : series(244 + i, 0, 0, from, to, step),
    'system.paging.operations{direction=page_out,type=major}': h.name === 'demo-api-2' ? mb(series(246, 25, 15, from, to, step).map(([t, v]) => [t, v * 0.06] as [number, number])) : series(246 + i, 0, 0, from, to, step),
    'system.filesystem.utilization{mountpoint=/}': series(250 + i, 41, 0.5, from, to, step, 1),
    'system.filesystem.utilization{mountpoint=/var}': series(260 + i, h.disk, 0.5, from, to, step, h.name === 'demo-db-1' ? 4 : 1),
    // Bytes in use on each filesystem: the same curves times each one's size (demoDisks).
    'system.filesystem.usage{mountpoint=/}': series(250 + i, ROOT_PCT, 0.5, from, to, step, 1).map(([t, v]) => [t, (v / 100) * 30 * 1024 ** 3] as [number, number]),
    'system.filesystem.usage{mountpoint=/var}': series(260 + i, h.disk, 0.5, from, to, step, h.name === 'demo-db-1' ? 4 : 1)
      .map(([t, v]) => [t, (v / 100) * (DATA_GB[h.name.split('-')[1]] ?? 100) * 1024 ** 3] as [number, number]),
    // Disk and network are bytes per second, like the real API (the generator works in 0..100, so scale to MB/s).
    'system.disk.io{direction=read}': mb(series(270 + i, 20, 15, from, to, step)),
    'system.disk.io{direction=write}': mb(series(280 + i, 35, 20, from, to, step)),
    'system.network.io{direction=receive}': mb(series(290 + i, 40, 25, from, to, step)),
    'system.network.io{direction=transmit}': mb(series(300 + i, 28, 18, from, to, step)),
  };
  for (let c = 0; c < 4; c += 1) s[`system.cpu.utilization{cpu=${c}}`] = series(400 + i * 10 + c, h.cpu + (c - 1.5) * 6, 12, from, to, step);
  // Pressure (percent of time stalled) and AWS allowance packets per second, from the agent's xampulse_ec2 receiver.
  s['xp.pressure{resource=cpu,level=some}'] = series(500 + i, h.name === 'demo-web-3' ? 18 : 3, 2, from, to, step);
  s['xp.pressure{resource=memory,level=some}'] = series(510 + i, h.name === 'demo-api-2' ? 22 : 0.5, h.name === 'demo-api-2' ? 6 : 0.4, from, to, step);
  s['xp.pressure{resource=memory,level=full}'] = series(520 + i, h.name === 'demo-api-2' ? 12 : 0.1, h.name === 'demo-api-2' ? 4 : 0.1, from, to, step);
  s['xp.pressure{resource=io,level=some}'] = series(530 + i, h.name === 'demo-db-1' ? 21 : 1.5, 2, from, to, step);
  s['xp.pressure{resource=io,level=full}'] = series(540 + i, h.name === 'demo-db-1' ? 14 : 0.6, 1.5, from, to, step);
  if (h.name === 'demo-web-1') s['xp.ena.allowance_exceeded{allowance=pps}'] = series(550, 1.2, 1.1, from, to, step);
  // Normal range for CPU and memory (demo-web-3's CPU and demo-api-2's memory drift out of it), and the same window
  // a day or a week earlier, moved onto today's axis, when a comparison is asked for.
  const bands = { 'system.cpu.utilization': demoBand(h.cpu, 10, from, to, step), 'system.memory.utilization': demoBand(h.mem, 4, from, to, step) };
  const off = compareOffsetSec && compareOffsetSec > 0 ? compareOffsetSec * 1000 : 0;
  const shift = (pts: [number, number][]): [number, number][] => pts.map(([t, v]) => [t + off, v]);
  const compare = off ? {
    'system.cpu.utilization': shift(series(600 + i, h.cpu, 10, from - off, to - off, step)),
    'system.memory.utilization': shift(series(610 + i, h.mem, 4, from - off, to - off, step)),
    'system.network.io{direction=receive}': shift(mb(series(620 + i, 40, 25, from - off, to - off, step))),
    'system.network.io{direction=transmit}': shift(mb(series(630 + i, 28, 18, from - off, to - off, step))),
  } : undefined;
  return {
    host: hostRow(h, i), lanes: lanesFor(h), series: s,
    recentErrors: pool().filter((r) => r.instanceId === id && (r.severity === 'ERROR' || r.severity === 'WARN')).slice(0, 6),
    events: eventsFor(from, to).filter((e) => e.resource === id || e.resource === ''),
    openIncidents: h.health === 'CRIT' ? [incidents()[0]] : [],
    bands, ...(compare ? { compare, compareOffsetSec } : {}), disks: demoDisks(h),
  };
}

/** Container 360 for the demo containers (api on api-1/api-2, nginx on web-1). */
function containerSummary(instanceId: string, name: string, from: number, to: number): XpContainerSummary {
  const i = hostIndex(instanceId);
  const h = HOSTS[i];
  const known = (h.name === 'demo-api-1' || h.name === 'demo-api-2') ? name === 'api' : h.name === 'demo-web-1' && name === 'nginx';
  if (!known) throw notFound();
  const step = Math.max(MIN, Math.floor((to - from) / 120));
  const api2 = h.name === 'demo-api-2';
  const limit = name === 'api' ? 2 * 1024 ** 3 : 512 * 1024 ** 2;
  const scale = (pts: [number, number][], f: number): [number, number][] => pts.map(([t, v]) => [t, v * f]);
  const memory: [number, number][] = series(700 + i, api2 ? 70 : 45, api2 ? 20 : 4, from, to, step, api2 ? 25 : 0).map(([t, v]) => [t, Math.min(1, v / 100) * limit]);
  const changes = changesFor(instanceId, from, to).filter((c) => c.subject === name);
  const deploy = changes.find((c) => c.kind === 'DEPLOY');
  const versions = deploy
    ? [{ containerId: '3f9a1c22b7e0aa11', image: 'demo/api:2.13.4', firstSeen: iso(from - 3 * 3_600_000), lastSeen: deploy.ts },
       { containerId: '8c41d07e9a13bb22', image: name === 'api' ? 'demo/api:2.14.0' : 'nginx:1.27', firstSeen: deploy.ts, lastSeen: iso(to) }]
    : [{ containerId: name === 'api' ? '8c41d07e9a13bb22' : 'c3c7a1e0d2f4cc33', image: name === 'api' ? 'demo/api:2.14.0' : 'nginx:1.27', firstSeen: iso(from - 3 * 3_600_000), lastSeen: iso(to) }];
  const findings: XpLimitFinding[] = api2 ? [
    { severity: 'CRITICAL', code: 'container_oom', source: 'CONTAINER', title: 'Restarted right after memory reached its limit (likely an OOM kill)',
      detail: "Memory was at 97% of the container's limit just before Docker restarted it.", fix: 'Raise the memory limit or find what grows (a leak shows as memory climbing between restarts).',
      evidence: { peak_share: 0.97, restarts: 1 } },
    { severity: 'WARNING', code: 'container_throttled', source: 'CONTAINER', title: 'CPU-throttled in 41% of its scheduling periods',
      detail: 'The container hit its CPU limit; requests were delayed even though the host may have idle CPU.', fix: "Raise the container's CPU limit (--cpus / cpu quota), or reduce its CPU use.",
      evidence: { throttled_ratio: 0.41, periods: 36000, throttled_periods: 14760 } },
  ] : [];
  return {
    instanceId, name, containerId: versions[versions.length - 1].containerId, image: versions[versions.length - 1].image,
    firstSeen: versions[0].firstSeen, lastSeen: iso(to - 15_000), memLimitBytes: limit, restarts: api2 ? 1 : 0, versions,
    series: {
      cpu: scale(series(710 + i, name === 'api' ? 60 : 12, 15, from, to, step), name === 'api' ? 1.8 : 1),
      memory, memory_limit: [[from, limit], [to, limit]], host_memory: [[to, 16 * 1024 ** 3]],
      uptime: [[to, api2 ? 47 * 60 : deploy ? (to - Date.parse(deploy.ts)) / 1000 : 6 * 86_400 + 4 * 3600]],
      throttled_pct: series(720 + i, api2 ? 41 : 2, api2 ? 12 : 1.5, from, to, step),
      // Tasks (processes and threads), as docker stats counts PIDS: a JVM's thread pools, or nginx's master and workers.
      pids: series(770 + i, name === 'api' ? 60 : 5, name === 'api' ? 4 : 0, from, to, step).map(([t, v]) => [t, Math.round(name === 'api' ? v * 1.6 : 5)] as [number, number]),
      network_rx: mb(scale(series(730 + i, 20, 10, from, to, step), 0.4)), network_tx: mb(scale(series(740 + i, 30, 12, from, to, step), 0.3)),
      disk_read: mb(scale(series(750 + i, 5, 4, from, to, step), 0.1)), disk_write: mb(scale(series(760 + i, 8, 5, from, to, step), 0.1)),
    },
    findings, changes,
    recentErrors: pool().filter((r) => r.instanceId === instanceId && (r.severity === 'ERROR' || r.severity === 'WARN')).slice(0, 6),
  };
}

/** Change Intelligence per demo host, placed inside the requested range and telling the demo's stories. */
function changesFor(id: string, from: number, to: number): XpChange[] {
  const h = HOSTS[hostIndex(id)];
  const at = (frac: number) => iso(from + (to - from) * frac);
  const ago = (min: number) => iso(Math.max(from + MIN, to - min * MIN));
  const out: XpChange[] = [];
  if (h.name === 'demo-api-1') {
    out.push({ ts: ago(27), instanceId: id, kind: 'DEPLOY', title: 'Container api deployed demo/api:2.14.0', detail: 'Was demo/api:2.13.4 (container 3f9a1c22b7e0 replaced by 8c41d07e9a13).',
      source: 'AGENT', subject: 'api', verdict: 'FOLLOWED_BY_CHANGE', overlapping: false,
      effects: [{ signal: 'errors', label: 'Errors per minute', unit: '/min', before: 0.3, after: 4, relative: 3.7, strength: 'STRONG' }] });
    out.push({ ts: ago(2), instanceId: id, kind: 'CONTAINER_START', title: 'Container worker started', detail: 'Image demo/worker:1.8.2, container 51be7c0d9f2a.',
      source: 'AGENT', subject: 'worker', verdict: 'TOO_RECENT', overlapping: false, effects: [] });
  }
  if (h.name === 'demo-api-2') {
    out.push({ ts: ago(20), instanceId: id, kind: 'RESTART', title: 'Container api restarted', detail: 'Docker restarted the container (restart count +1).',
      source: 'AGENT', subject: 'api', verdict: 'FOLLOWED_BY_CHANGE', overlapping: false,
      effects: [{ signal: 'container_memory', label: 'Memory of api', unit: 'bytes', before: 2.04e9, after: 7.5e8, relative: -0.63, strength: 'STRONG' }] });
    out.push({ ts: ago(50), instanceId: id, kind: 'DEPLOY', title: 'Container api deployed demo/api:2.14.0', detail: 'Was demo/api:2.13.4 (container a7d0e5f1c3b9 replaced by 0b6e2c9d4f71).',
      source: 'AGENT', subject: 'api', verdict: 'FOLLOWED_BY_CHANGE', overlapping: false,
      effects: [{ signal: 'memory', label: 'Memory', unit: '%', before: 64, after: 91, relative: 0.42, strength: 'STRONG' }] });
  }
  if (h.name === 'demo-web-1') {
    out.push({ ts: at(0.3), instanceId: id, kind: 'PACKAGE', title: '2 package changes', detail: 'openssl 3.0.2-0ubuntu1.10 → 3.0.2-0ubuntu1.12; libssl3 3.0.2-0ubuntu1.10 → 3.0.2-0ubuntu1.12',
      source: 'LOGS', verdict: 'NO_CLEAR_EFFECT', overlapping: false, effects: [] });
  }
  if (h.name === 'demo-web-2') {
    out.push({ ts: at(0.2), instanceId: id, kind: 'REBOOT', title: 'Host restarted', detail: "The kernel's CPU counters started again from zero, after 12 minutes without data.",
      source: 'AGENT', verdict: 'NO_CLEAR_EFFECT', overlapping: false, effects: [] });
  }
  if (h.name === 'demo-db-1') {
    out.push({ ts: at(0.6), instanceId: id, kind: 'CONFIG', title: 'postgresql.conf reloaded (work_mem 4MB → 64MB)', detail: 'Recorded by the platform.',
      source: 'PLATFORM', verdict: 'FOLLOWED_BY_CHANGE', overlapping: false,
      effects: [{ signal: 'memory', label: 'Memory', unit: '%', before: 61, after: 72, relative: 0.18, strength: 'MODERATE' }] });
  }
  return out.filter((c) => Date.parse(c.ts) >= from && Date.parse(c.ts) <= to).sort((a, b) => Date.parse(b.ts) - Date.parse(a.ts));
}

/** Throttle Radar per demo host, telling the same stories as the demo charts and events. */
/**
 * Demo JVMs by host role: the API hosts run a Spring service in a container, the workers a batch jar, and the search
 * host the OpenSearch JVM whose heap stays nearly full after every collection (its host reason says so). Web, database,
 * cache and queue hosts run no Java.
 */
function jvmsFor(id: string, from: number, to: number): XpHostJvms {
  const h = HOSTS[hostIndex(id)];
  const role = h.name.replace(/^demo-/, '').replace(/-\d+$/, '');
  const gib = 1024 ** 3;
  const specs: { name: string; container: string | null; main: string; maxGb: number; floorPct: number; gcPct: number; threads: number; uptimeH: number }[] =
    role === 'api' ? [{ name: 'orders-api', container: 'orders-api', main: 'orders-api.jar', maxGb: h.health === 'CRIT' ? 2 : 1.5, floorPct: h.health === 'CRIT' ? 82 : 38, gcPct: h.health === 'CRIT' ? 7.5 : 0.6, threads: 214, uptimeH: 30 }]
      : role === 'worker' ? [{ name: 'batch-worker.jar', container: null, main: 'batch-worker.jar', maxGb: 1, floorPct: 31, gcPct: 0.9, threads: 46, uptimeH: 76 }]
        : role === 'search' ? [{ name: 'opensearch', container: 'opensearch', main: 'org.opensearch.bootstrap.OpenSearch', maxGb: 8, floorPct: 93, gcPct: 24, threads: 132, uptimeH: 19 }]
          : [];
  const span = Math.max(MIN, to - from);
  const stepMs = Math.max(MIN, Math.ceil(span / 240 / MIN) * MIN);
  const n = Math.max(2, Math.floor(span / stepMs));
  const jvms: XpJvm[] = specs.map((s, k) => {
    const r = rng(hostIndex(id) * 97 + k + 7);
    const max = s.maxGb * gib;
    const series: XpJvmPoint[] = [];
    for (let i = 0; i <= n; i += 1) {
      const t = from + i * stepMs;
      // A saw-tooth: the heap fills between collections and drops back to the floor (no lower) at each one.
      const phase = (i % 6) / 6;
      const usedPct = Math.min(99, s.floorPct + (100 - s.floorPct) * 0.55 * phase + r() * 3);
      const gc = Math.max(0, s.gcPct * (0.7 + r() * 0.6));
      series.push({ t: Math.floor(t / 1000), heapUsedBytes: Math.round((max * usedPct) / 100), heapMaxBytes: max, gcSharePct: Number(gc.toFixed(1)) });
    }
    const last = series[series.length - 1];
    return {
      name: s.name, container: s.container, pid: String(1200 + hostIndex(id) * 31 + k), version: '21.0.5', vm: 'OpenJDK 64-Bit Server VM', main: s.main,
      heapUsedBytes: last.heapUsedBytes, heapCommittedBytes: Math.round(max * Math.min(1, (s.floorPct + 25) / 100)), heapMaxBytes: max,
      heapUsedPct: last.heapUsedBytes != null ? Number(((last.heapUsedBytes / max) * 100).toFixed(1)) : null,
      heapFloorPct: s.floorPct, metaspaceBytes: Math.round((110 + r() * 60) * 1024 ** 2), threadsLive: s.threads, threadsDaemon: Math.round(s.threads * 0.7),
      uptimeSec: s.uptimeH * 3600, gcSharePct: s.gcPct, lastSeen: iso(Math.min(to, nowMs())), series,
    };
  });
  return { instanceId: id, from: iso(from), to: iso(to), stepSec: stepMs / 1000, jvms };
}

const MEM_GIB: Record<string, number> = { 't3.large': 8, 'm5.large': 8, 'm5.xlarge': 16, 'r5.large': 16, 'r5.xlarge': 32 };
const demoRole = (h: DemoHost): string => h.name.replace(/^demo-/, '').replace(/-\d+$/, '');

/**
 * Where a demo host's memory goes, telling the host's story: demo-api-2's orders-api grows through the range until swap is
 * nearly full (its out-of-memory kills), the search host's OpenSearch holds most of its RAM, the cache host's Redis its
 * data set. Apps and the kernel hold the host's memory percentage; the rest is cache and free.
 */
function memoryFor(id: string, from: number, to: number): XpHostMemory {
  const h = HOSTS[hostIndex(id)];
  const role = demoRole(h);
  const gib = 1024 ** 3;
  const mib = 1024 ** 2;
  const total = (MEM_GIB[h.type] ?? 8) * gib;
  const held = (total * h.mem) / 100;
  const rest = total - held;
  const kinds: XpHostMemory['kinds'] = [
    { kind: 'apps', bytes: held * 0.84 }, { kind: 'shared', bytes: held * 0.02 }, { kind: 'file_cache', bytes: rest * 0.68 },
    { kind: 'kernel_cache', bytes: rest * 0.09 }, { kind: 'kernel', bytes: held * 0.1 }, { kind: 'other', bytes: held * 0.04 }, { kind: 'free', bytes: rest * 0.23 }];
  const containers = role === 'web' || role === 'api' || role === 'search';
  const mains: Record<string, [string, XpMemoryOwner['type'], number][]> = {
    web: [['web-frontend', 'container', 0.8], ['nginx', 'process', 0.2]], api: [['orders-api', 'container', 1]], db: [['postgres', 'process', 1]],
    worker: [['java', 'process', 1]], cache: [['redis-server', 'process', 1]], queue: [['beam.smp', 'process', 1]], search: [['opensearch', 'container', 1]],
  };
  const small: [string, number][] = [...(containers ? [['dockerd', 96], ['containerd', 48]] as [string, number][] : []), ['xampulse-otelcol', 112], ['systemd-journald', 64], ['sshd', 9]];
  const apps = held * 0.84;
  const other = apps * 0.03;
  const left = apps - other - small.reduce((t, [, m]) => t + m * mib, 0);
  const oom = role === 'api' && h.health === 'CRIT';
  const owners: XpMemoryOwner[] = [
    ...(mains[role] ?? []).map(([name, type, share]) => ({ name, type, residentBytes: left * share, swapBytes: oom ? 1.46 * gib : 0 })),
    ...small.map(([name, m]) => ({ name, type: 'process' as const, residentBytes: m * mib, swapBytes: 0 })),
    { name: 'other', type: 'other', residentBytes: other, swapBytes: oom ? 0.42 * gib : 0 }];
  const span = Math.max(MIN, to - from);
  const stepMs = Math.max(MIN, Math.ceil(span / 200 / MIN) * MIN);
  const n = Math.max(2, Math.floor(span / stepMs));
  const r = rng(hostIndex(id) * 53 + 11);
  const history = owners.slice(0, 6).map((o) => ({
    name: o.name, type: o.type,
    points: Array.from({ length: n + 1 }, (_, i) => {
      // demo-api-2's orders-api leaks: it climbs from 70% of today's size and spills into swap in the last fifth of the range.
      const f = oom && o.name === 'orders-api' ? 0.7 + 0.3 * (i / n) : 0.96 + r() * 0.06;
      return { t: Math.floor((from + i * stepMs) / 1000), residentBytes: Math.round(o.residentBytes * Math.min(1, f)), swapBytes: o.swapBytes && i > n * 0.8 ? Math.round(o.swapBytes * ((i - n * 0.8) / (n * 0.2))) : 0 };
    }),
  }));
  return {
    instanceId: id, from: iso(from), to: iso(to), stepSec: stepMs / 1000, at: iso(Math.min(to, nowMs()) - 20_000), totalBytes: total, kinds,
    swapUsedBytes: oom ? 1.92 * gib : null, swapTotalBytes: oom ? 2 * gib : null, owners, history,
  };
}

/**
 * What fills a demo host's disks, telling the host's story: demo-db-1's /var grows with PostgreSQL's data and a log that is
 * never rotated, demo-search-1's is almost all the OpenSearch volume, the API hosts keep months of container logs.
 * Folders are shares of each filesystem's used space; growth is per hour, so a longer range shows more of it.
 */
function diskUsageFor(id: string, from: number, to: number): XpHostDisk {
  const h = HOSTS[hostIndex(id)];
  const role = demoRole(h);
  const hours = Math.max(0.25, (to - from) / 3_600_000);
  const at = iso(Math.min(to, nowMs()) - 6 * MIN);
  type Spec = [path: string, type: 'dir' | 'file' | 'docker', share: number, growthPerHour?: number];
  const oom = role === 'api' && h.health === 'CRIT';
  const root: Spec[] = [['/usr', 'dir', 0.46], ['/usr/lib', 'dir', 0.23], ['/usr/share', 'dir', 0.09], ['/usr/lib64', 'dir', 0.07], ['/opt', 'dir', 0.08],
    ['/boot', 'dir', 0.02], ...(oom ? [['/swapfile', 'file', 0.17]] as Spec[] : [])];
  const varSpecs: Record<string, Spec[]> = {
    db: [['/var/lib', 'dir', 0.885, 0.0021], ['/var/lib/postgresql', 'dir', 0.88, 0.0021], ['/var/lib/postgresql/16', 'dir', 0.88, 0.0021],
      ['/var/log', 'dir', 0.098, 0.0009], ['/var/log/postgresql', 'dir', 0.092, 0.0009]],
    search: [['/var/lib', 'dir', 0.955, 0.0004], ['/var/lib/docker', 'docker', 0.95, 0.0004], ['/var/log', 'dir', 0.03]],
    api: [['/var/lib', 'dir', 0.74, 0.0006], ['/var/lib/docker', 'docker', 0.72, 0.0006], ['/var/log', 'dir', 0.16], ['/var/log/journal', 'dir', 0.09], ['/var/cache', 'dir', 0.05]],
    web: [['/var/lib', 'dir', 0.62], ['/var/lib/docker', 'docker', 0.6], ['/var/log', 'dir', 0.22, 0.0003], ['/var/log/nginx', 'dir', 0.16, 0.0003], ['/var/cache', 'dir', 0.08]],
    worker: [['/var/lib', 'dir', 0.4], ['/var/lib/batch', 'dir', 0.38], ['/var/log', 'dir', 0.4, 0.0008], ['/var/log/batch-worker', 'dir', 0.36, 0.0008]],
    cache: [['/var/lib', 'dir', 0.82], ['/var/lib/redis', 'dir', 0.81], ['/var/lib/redis/dump.rdb', 'file', 0.8], ['/var/log', 'dir', 0.06]],
    queue: [['/var/lib', 'dir', 0.72], ['/var/lib/rabbitmq', 'dir', 0.71], ['/var/log', 'dir', 0.18], ['/var/log/rabbitmq', 'dir', 0.16]],
  };
  const fsOf = (d: ReturnType<typeof demoDisks>[number], notMeasuredShare: number, specs: Spec[]): XpDiskFilesystem => {
    const used = d.usedBytes;
    const measured = used * (1 - notMeasuredShare);
    const grew = specs.filter(([p]) => p.split('/').length === 3).reduce((t, [, , , g]) => t + (g ?? 0) * used * hours, 0);
    return {
      mountpoint: d.mountpoint, sizeBytes: d.sizeBytes, usedBytes: used, measuredBytes: measured, measuredBytesAtStart: Math.max(0, measured - grew),
      notMeasuredBytes: used - measured, measuredAt: at, complete: true, scanSeconds: 3 + (used / 1024 ** 3) / 40,
      entries: specs.map(([path, type, share, g]) => ({ path, type, bytes: used * share, bytesAtStart: Math.max(0, used * share - (g ?? 0) * used * hours) })),
    };
  };
  const [rootDisk, varDisk] = demoDisks(h);
  const filesystems = [fsOf(rootDisk, 0.04, root), fsOf(varDisk, 0.01, varSpecs[role] ?? [])];
  const dockerEntry = filesystems[1].entries.find((e) => e.type === 'docker');
  let docker: XpHostDisk['docker'] = null;
  if (dockerEntry) {
    const b = dockerEntry.bytes;
    const mix: Record<string, [kind: 'images' | 'containers' | 'volumes' | 'build_cache' | 'logs', share: number, reclaimable: number][]> = {
      api: [['images', 0.3, 0.6], ['containers', 0.02, 0.1], ['volumes', 0.05, 0], ['build_cache', 0.18, 0.9], ['logs', 0.45, 0]],
      web: [['images', 0.55, 0.25 / 0.55], ['containers', 0.03, 0], ['volumes', 0, 0], ['build_cache', 0.12, 1], ['logs', 0.3, 0]],
      search: [['images', 0.02, 0], ['containers', 0.005, 0], ['volumes', 0.95, 0], ['build_cache', 0, 0], ['logs', 0.025, 0]],
    };
    const items: Record<string, [name: string, kind: 'image' | 'container' | 'logs' | 'volume', inUse: boolean, share: number][]> = {
      api: [['orders-api', 'logs', true, 0.43], ['orders-api:2026.12.09', 'image', true, 0.12], ['orders-api:2026.11.28', 'image', false, 0.09], ['orders-api:2026.11.14', 'image', false, 0.08], ['pg-data', 'volume', true, 0.05]],
      web: [['web-frontend:4.2.0', 'image', true, 0.3], ['web-frontend', 'logs', true, 0.28], ['web-frontend:4.1.3', 'image', false, 0.25]],
      search: [['opensearch-data', 'volume', true, 0.95], ['opensearch', 'logs', true, 0.025], ['opensearchproject/opensearch:2.18.0', 'image', true, 0.02]],
    };
    // Every image per repository, as agent 1.8.1 counts them: orders-api has two small old tags beyond the biggest items.
    const repos: Record<string, [name: string, inUse: number, unused: number, inUseShare: number, unusedShare: number][]> = {
      api: [['orders-api', 1, 4, 0.12, 0.18]],
      web: [['web-frontend', 1, 1, 0.3, 0.25]],
      search: [['opensearchproject/opensearch', 1, 0, 0.02, 0]],
    };
    docker = {
      measuredAt: at,
      kinds: (mix[role] ?? []).map(([kind, share, rec]) => ({ kind, totalBytes: b * share, reclaimableBytes: b * share * rec })),
      items: (items[role] ?? []).map(([name, kind, inUse, share]) => ({ name, kind, inUse, bytes: b * share })),
      repositories: (repos[role] ?? []).map(([name, inUseImages, unusedImages, u, n]) => ({ name, inUseImages, unusedImages, inUseBytes: b * u, unusedBytes: b * n })),
    };
  }
  return { instanceId: id, from: iso(from), to: iso(to), filesystems, docker };
}

function limits(id: string, from: number, to: number): XpHostLimits {
  const h = HOSTS[hostIndex(id)];
  const secs = Math.max(60, (to - from) / 1000);
  const findings: XpLimitFinding[] = [];
  const limited = new Set<string>();
  if (h.name === 'demo-web-1') {
    limited.add('ena');
    findings.push({ severity: 'WARNING', code: 'ena_pps', source: 'AWS', title: 'AWS is capping the network: packets-per-second allowance exceeded 4,210 times',
      detail: `The ENA driver counted 4,210 packets queued or dropped because ${h.type} went over its packets-per-second allowance. The OS and its CPU look fine; the limit is the instance's.`,
      fix: 'Use a larger size or a network-optimised type, or send fewer, larger packets.', evidence: { packets: 4210, per_second: 4210 / secs } });
  }
  if (h.name === 'demo-web-3') {
    limited.add('steal');
    findings.push({ severity: 'WARNING', code: 'cpu_steal', source: 'AWS', title: 'CPU steal averaged 14%',
      detail: 'This is a burstable instance in standard mode: steal this high usually means its CPU credits ran out and AWS is holding it at its baseline.',
      fix: 'Refresh CloudWatch to confirm the CPU credit balance; switch to unlimited mode or a non-burstable type for sustained load.', evidence: { steal_avg: 0.14 } });
  }
  if (h.name === 'demo-api-2') {
    limited.add('psi');
    limited.add('container_cpu');
    findings.push({ severity: 'CRITICAL', code: 'psi_memory_full', source: 'KERNEL', title: 'Every task was stalled on memory (reclaim or swap) 12% of the time',
      detail: 'Linux pressure stall information (memory, full): measured, not estimated from utilisation.',
      fix: 'The host is short of memory: reduce what runs on it or move to a size with more memory.', evidence: { stalled_share: 0.12, stalled_seconds: 0.12 * secs, window_seconds: secs } });
    findings.push({ severity: 'WARNING', code: 'container_throttled', source: 'CONTAINER', title: 'Container api was CPU-throttled in 41% of its scheduling periods',
      detail: 'The container hit its CPU limit (--cpus / cpu quota); requests were delayed even though the host may have idle CPU.',
      fix: "Raise the container's CPU limit, or reduce its CPU use; the host's own CPU chart will not show this.", evidence: { throttled_ratio: 0.41, periods: Math.round(secs * 10), throttled_periods: Math.round(secs * 4.1) } });
  }
  if (h.name === 'demo-api-2') {
    limited.add('file_handles');
    findings.push({ severity: 'WARNING', code: 'file_handles_process', source: 'KERNEL', title: 'java has 870 of its 1024 open files in use',
      detail: 'At its limit it gets "Too many open files" (EMFILE): new connections and file opens fail, often as timeouts.',
      fix: 'Look for a leak (the count keeps climbing), or raise its limit (LimitNOFILE in its systemd unit, or ulimit -n).', evidence: { open: 870, limit: 1024, fill: 870 / 1024, pid: 4121 } });
  }
  if (h.name === 'demo-db-1') {
    limited.add('psi');
    findings.push({ severity: 'WARNING', code: 'psi_io_full', source: 'KERNEL', title: 'Every task was stalled on disk I/O 14% of the time',
      detail: 'Linux pressure stall information (io, full): measured, not estimated from utilisation.',
      fix: 'Storage is the bottleneck: check the EBS volume and instance limits below (Refresh CloudWatch for the exceeded checks).', evidence: { stalled_share: 0.14, stalled_seconds: 0.14 * secs, window_seconds: secs } });
  }
  const sig = (code: string, label: string): XpLimitSignal => ({ code, label, state: limited.has(code) ? 'LIMITED' : 'OK' });
  const signals: XpLimitSignal[] = [
    sig('ena', 'AWS network allowances'), sig('psi', 'CPU, memory and I/O pressure'), sig('steal', 'CPU steal'),
    h.name.startsWith('demo-db') ? { code: 'container_cpu', label: 'Container CPU limits', state: 'NOT_MEASURED', note: 'No container throttling data: no containers with a CPU limit, Docker not enabled in Setup, or the agent predates this check.' } : sig('container_cpu', 'Container CPU limits'),
    sig('conntrack_table', 'Connection-tracking table'), sig('spot', 'Spot interruption notices'),
    { code: 'ebs', label: 'EBS volume and instance limits', state: 'NOT_MEASURED', note: 'Not fetched for this range: press Refresh in the AWS section to read the EBS exceeded checks (Nitro instances).' },
    // The OS limits (Throttle Radar 8 to 12), as agent 1.3.0 reports them.
    sig('inodes', 'Filesystem inodes'), sig('file_handles', 'Open-file limits'), sig('local_ports', 'Local ports for outgoing connections'),
    sig('tcp_retransmits', 'TCP retransmissions'), sig('listen_queue', 'Listen-queue overflows'),
  ];
  findings.sort((a, b) => (a.severity === 'CRITICAL' ? 0 : 1) - (b.severity === 'CRITICAL' ? 0 : 1));
  return { instanceId: id, from: iso(from), to: iso(to), findings, signals };
}

/** Which demo processes run in a container (the demo's Docker hosts), and the systemd service of the others. */
const DEMO_IN_CONTAINER: Record<string, Record<string, string>> = { 'i-demo0004': { java: 'api' }, 'i-demo0005': { java: 'api' }, 'i-demo0001': { nginx: 'nginx' } };
const DEMO_UNIT: Record<string, string> = { java: 'orders.service', nginx: 'nginx.service', postgres: 'postgresql@14-main.service', node: 'web.service', python3: 'worker.service',
  containerd: 'containerd.service', 'amazon-ssm-agent': 'snap.amazon-ssm-agent.amazon-ssm-agent.service', 'xampulse-agent': 'xampulse-agent.service', sshd: 'ssh.service' };

function processes(id: string): XpProcessRow[] {
  const r = rng(hostIndex(id) + 55);
  const names = ['java', 'nginx', 'postgres', 'node', 'python3', 'containerd', 'amazon-ssm-agent', 'xampulse-agent', 'sshd', 'systemd'];
  // demo-web-3's CPU climbs (its chart drifts up): java is the one that grew there, the rest are near their usual.
  const grew = id === 'i-demo0003' ? 'java' : id === 'i-demo0005' ? 'java' : '';
  return names.map((name, i) => {
    const cpuPct = Number((r() * (30 - i * 2) + (name === grew ? 18 : 0)).toFixed(1));
    const memPct = Number((r() * (22 - i) + (name === grew && id === 'i-demo0005' ? 25 : 0)).toFixed(1));
    const container = DEMO_IN_CONTAINER[id]?.[name];
    return { pid: 1000 + i * 137, name, user: i % 3 === 0 ? 'root' : 'app', cpuPct, memPct, memBytes: Math.round(r() * 2e9), threads: 4 + Math.floor(r() * 60),
      container, unit: container ? undefined : DEMO_UNIT[name],
      usualCpuPct: Number(Math.max(0, name === grew ? cpuPct - 18 - r() * 3 : cpuPct * (0.85 + r() * 0.25)).toFixed(1)),
      usualMemPct: Number(Math.max(0, name === grew && id === 'i-demo0005' ? memPct - 25 : memPct * (0.95 + r() * 0.08)).toFixed(1)) };
  }).sort((a, b) => b.cpuPct - a.cpuPct);
}

const VCPUS: Record<string, number> = { 't3.large': 2, 'm5.large': 2, 'm5.xlarge': 4, 'r5.large': 2, 'r5.xlarge': 4 };
const demoStep = (from: number, to: number, points = 120): number => Math.max(MIN, Math.ceil(Math.max(MIN, to - from) / points / MIN) * MIN);

/** A wave around {@code base} (not clamped to 0..100), rising by {@code drift} over the range. */
function wave(seed: number, base: number, amp: number, from: number, to: number, stepMs: number, drift = 0): [number, number][] {
  const r = rng(seed);
  const n = Math.max(1, Math.floor((to - from) / stepMs));
  return Array.from({ length: n + 1 }, (_, i) => {
    const t = from + i * stepMs;
    const v = base + Math.sin((t / 3_600_000) * Math.PI / 6) * amp + (r() - 0.5) * amp * 0.6 + drift * (i / n);
    return [t, Math.max(0, Number(v.toFixed(3)))] as [number, number];
  });
}
const avg = (pts: [number, number][]): number | null => (pts.length ? pts.reduce((a, [, v]) => a + v, 0) / pts.length : null);
const peakOf = (pts: [number, number][]): [number, number] | null => pts.reduce<[number, number] | null>((m, p) => (!m || p[1] > m[1] ? p : m), null);

/**
 * How fast a demo host's disks answer, telling the host's story: demo-db-1's data volume (the one filling up) is busy
 * with PostgreSQL's writes and its write time climbs through the range; elsewhere the disks answer in about a millisecond.
 */
function diskPerfFor(id: string, from: number, to: number): XpHostDiskPerf {
  const h = HOSTS[hostIndex(id)];
  const i = hostIndex(id);
  const db = demoRole(h) === 'db';
  const stepMs = demoStep(from, to);
  const disk = (device: string, seed: number, p: { r: number; w: number; rMs: number; wMs: number; wDrift: number; q: number; busy: number }): XpDiskPerf => {
    const readIops = wave(seed, p.r, p.r * 0.3, from, to, stepMs);
    const writeIops = wave(seed + 1, p.w, p.w * 0.3, from, to, stepMs);
    const readMs = wave(seed + 2, p.rMs, p.rMs * 0.2, from, to, stepMs);
    const writeMs = wave(seed + 3, p.wMs, p.wMs * 0.25, from, to, stepMs, p.wDrift);
    const queue = wave(seed + 4, p.q, p.q * 0.3, from, to, stepMs, p.wDrift / 3);
    const busy = wave(seed + 5, p.busy, Math.min(8, p.busy * 0.2), from, to, stepMs).map(([t, v]): [number, number] => [t, Math.min(100, v)]);
    const pw = peakOf(writeMs);
    const pr = peakOf(readMs);
    // Range values as the server works them out: time spent over operations done, so busy steps weigh more.
    const weighted = (ms: [number, number][], ops: [number, number][]) => {
      const done = ops.reduce((a, [, v]) => a + v, 0);
      return done > 0 ? ms.reduce((a, [, v], k) => a + v * ops[k][1], 0) / done : null;
    };
    return {
      device, readMs: weighted(readMs, readIops), writeMs: weighted(writeMs, writeIops), readIops: avg(readIops), writeIops: avg(writeIops),
      busyPct: avg(busy), queue: avg(queue), peakReadMs: pr?.[1] ?? null, peakReadAt: pr?.[0] ?? null, peakWriteMs: pw?.[1] ?? null, peakWriteAt: pw?.[0] ?? null,
      peakQueue: peakOf(queue)?.[1] ?? null,
      series: { read_ms: readMs, write_ms: writeMs, read_iops: readIops, write_iops: writeIops, busy_pct: busy, queue },
    };
  };
  return {
    instanceId: id, from: iso(from), to: iso(to), stepSec: stepMs / 1000,
    disks: [
      disk('nvme0n1', 900 + i * 7, { r: 6, w: 28, rMs: 0.55, wMs: 1.1, wDrift: 0, q: 0.04, busy: 3 }),
      disk('nvme1n1', 950 + i * 7, db ? { r: 420, w: 1150, rMs: 0.9, wMs: 4.5, wDrift: 9, q: 3.2, busy: 88 } : { r: 40, w: 90, rMs: 0.6, wMs: 1.3, wDrift: 0, q: 0.12, busy: 9 }),
    ],
  };
}

/**
 * A demo host's network health: demo-api-2 refuses connections while its API restarts out of memory (accept queue full),
 * the web hosts track the most connections; TCP sends little again everywhere.
 */
function netHealthFor(id: string, from: number, to: number): XpHostNetHealth {
  const h = HOSTS[hostIndex(id)];
  const i = hostIndex(id);
  const role = demoRole(h);
  const stepMs = demoStep(from, to);
  const secs = Math.max(60, (to - from) / 1000);
  const oom = role === 'api' && h.health === 'CRIT';
  const outPerSec = role === 'web' ? 1800 : role === 'api' ? 2400 : role === 'db' ? 3100 : 700;
  const retransShare = 0.0012 + (i % 3) * 0.0006;
  const retrans = wave(1000 + i, retransShare * 100, retransShare * 30, from, to, stepMs);
  const n = retrans.length;
  // demo-api-2's refusals come in bursts in the last fifth of the range, when the API was restarting.
  const listen = retrans.map(([t], k): [number, number] => [t, oom && k > n * 0.8 && k % 3 !== 0 ? 0.6 + ((k * 7) % 5) * 0.35 : 0]);
  const drops = listen.reduce((a, [, v]) => a + v * (stepMs / 1000), 0);
  const conntrackMax = 262_144;
  const ctBase = role === 'web' ? 78_000 : role === 'api' ? 41_000 : 9_000;
  const ct = wave(1100 + i, ctBase, ctBase * 0.15, from, to, stepMs);
  const ctNow = ct[ct.length - 1][1];
  const ctPeak = Math.max(...ct.map(([, v]) => v));
  const dropIn = wave(1200 + i, 0.02, 0.02, from, to, stepMs);
  const sumOf = (pts: [number, number][]) => pts.reduce((a, [, v]) => a + v * (stepMs / 1000), 0);
  const out = outPerSec * secs;
  return {
    instanceId: id, from: iso(from), to: iso(to), stepSec: stepMs / 1000,
    tcp: { segmentsOut: out, retransmitted: Math.round(out * retransShare), retransPct: retransShare * 100, enoughTraffic: true, retransLevel: 'OK',
      listenDrops: Math.round(drops), listenOverflows: Math.round(drops), listenLevel: drops > 0 ? 'WARNING' : 'OK' },
    nic: { errorsIn: 0, errorsOut: 0, droppedIn: Math.round(sumOf(dropIn)), droppedOut: 0 },
    conntrack: { count: ctNow, max: conntrackMax, peakPct: (ctPeak / conntrackMax) * 100, level: 'OK' },
    series: {
      retrans_pct: retrans, ...(oom ? { listen_drops: listen, listen_overflows: listen } : {}),
      nic_errors_in: retrans.map(([t]): [number, number] => [t, 0]), nic_dropped_in: dropIn,
      conntrack_pct: ct.map(([t, v]): [number, number] => [t, (v / conntrackMax) * 100]), conntrack_count: ct,
    },
  };
}

/**
 * What a demo host or container talks to and what calls it, from the same connections the demo Infrastructure map
 * shows, picked the way the server picks them.
 */
function connectionsFor(id: string, container?: string): XpConnections {
  const infra = infrastructure();
  const hostKey = `${ACCOUNT_ID}:EC2_INSTANCE:${id}`;
  const byKey = new Map(infra.resources.map((r) => [r.key, r]));
  const link = (c: XpInfraConnection, asServer: boolean, sameHost: boolean): XpConnectionLink => {
    const peerKey = asServer ? c.clientKey : c.serverKey;
    const peer = peerKey ? byKey.get(peerKey) : undefined;
    return {
      process: asServer ? c.serverProcess : c.clientProcess, container: container ? null : (asServer ? c.serverContainer : c.clientContainer) ?? null,
      peerLabel: asServer ? c.clientLabel : c.serverLabel, peerKey: peerKey ?? null, peerType: peer?.resourceType ?? null, peerResourceId: peer?.resourceId ?? null,
      peerAccountId: peer?.accountId ?? null, peerProcess: (asServer ? c.clientProcess : c.serverProcess) ?? null,
      peerContainer: (asServer ? c.clientContainer : c.serverContainer) ?? null, sameHost, port: c.port, count: c.count, lastSeen: c.lastSeen, active: c.active, evidence: c.evidence,
    };
  };
  const talksTo: XpConnectionLink[] = [];
  const calledBy: XpConnectionLink[] = [];
  (infra.connections ?? []).forEach((c) => {
    const sameHost = c.clientKey === hostKey && c.serverKey === hostKey;
    if (c.clientKey === hostKey && (!container || c.clientContainer === container)) talksTo.push(link(c, false, sameHost));
    const self = sameHost && (!container || c.clientContainer === container);
    if (c.serverKey === hostKey && (!container || c.serverContainer === container) && !self) calledBy.push(link(c, true, sameHost));
  });
  const busiest = (a: XpConnectionLink, b: XpConnectionLink) => Number(b.active) - Number(a.active) || b.count - a.count || a.peerLabel.localeCompare(b.peerLabel) || a.port - b.port;
  return { instanceId: id, container: container ?? null, reported: hostIndex(id) < INFRA_HOSTS && HOSTS.some((h) => h.id === id), asOf: iso(nowMs()),
    talksTo: talksTo.sort(busiest), calledBy: calledBy.sort(busiest) };
}

/**
 * The processes in a demo container: the ones the host's process list places in it, with the CPU and memory the
 * container itself reports at the end of the range (its main process holds nearly all of both).
 */
function containerProcessesFor(instanceId: string, name: string, from: number, to: number): XpContainerProcesses {
  const h = HOSTS[hostIndex(instanceId)];
  const hostBytes = (MEM_GIB[h.type] ?? 8) * 1024 ** 3;
  const cpus = VCPUS[h.type] ?? 2;
  const summary = containerSummary(instanceId, name, from, to);
  const lastOf = (k: string) => { const pts = summary.series[k] ?? []; return pts.length ? pts[pts.length - 1][1] : null; };
  const coreCpu = lastOf('cpu');
  const own = containerMemoryFor(instanceId, name, from, to).appBytes;
  const rows = processes(instanceId).filter((p) => p.container === name).map((p) => {
    const memBytes = own ?? (p.memPct / 100) * hostBytes;
    return { pid: p.pid, name: p.name, user: p.user, cpuPct: coreCpu != null ? Number(((coreCpu * 0.96) / cpus).toFixed(1)) : p.cpuPct,
      memPct: Number(((memBytes / hostBytes) * 100).toFixed(1)), memBytes };
  });
  return { instanceId, container: name, reported: true, at: iso(Math.min(to, nowMs()) - 20_000), hostMemoryBytes: hostBytes, hostCpus: cpus, processes: rows };
}

/**
 * Where a demo container's memory goes, from its summary's memory series: demo-api-2's API climbs to its limit with
 * Java allowed a heap as big as the limit (the out-of-memory story), demo-api-1's leaves room.
 */
function containerMemoryFor(instanceId: string, name: string, from: number, to: number): XpContainerMemory {
  const summary = containerSummary(instanceId, name, from, to);
  const used = summary.series.memory ?? [];
  const limit = summary.memLimitBytes ?? 0;
  const appShare = name === 'api' ? 0.83 : 0.62;
  const last = used.length ? used[used.length - 1][1] : null;
  const gib = 1024 ** 3;
  const api2 = HOSTS[hostIndex(instanceId)].name === 'demo-api-2';
  // The heap in use lives in its processes' resident memory, so it is kept inside it (with room for metaspace and stacks).
  const own = last != null ? last * appShare : null;
  const jvms = name === 'api' ? jvmsFor(instanceId, from, to).jvms.map((j) => {
    const used = own != null && j.heapUsedBytes != null ? Math.min(j.heapUsedBytes, own * 0.78) : j.heapUsedBytes;
    return { name: j.name, heapUsedBytes: used, heapCommittedBytes: own != null && j.heapCommittedBytes != null ? Math.min(j.heapCommittedBytes, Math.max(used ?? 0, own * 0.88)) : j.heapCommittedBytes,
      heapMaxBytes: j.heapMaxBytes, metaspaceBytes: j.metaspaceBytes };
  }) : [];
  const findings: XpLimitFinding[] = jvms.flatMap((j) => {
    if (!limit || j.heapMaxBytes == null || j.heapMaxBytes < limit * 0.9) return [];
    const share = j.heapMaxBytes / limit;
    return [{ severity: share >= 1 ? 'CRITICAL' : 'WARNING', code: 'jvm_heap_vs_limit', source: 'CONTAINER',
      title: `Java may grow its heap to ${Math.round(share * 100)}% of the container's memory limit`,
      detail: 'Java also uses memory outside the heap (metaspace, thread stacks, buffers, compiled code), so as the heap grows the container can reach its limit and be killed by the kernel before Java reports OutOfMemoryError.',
      fix: 'Set the maximum heap (-Xmx, or -XX:MaxRAMPercentage) to about 75% of the limit, or raise the limit.',
      evidence: { heap_max_bytes: j.heapMaxBytes, limit_bytes: limit, of_limit_pct: share * 100 } } as XpLimitFinding];
  });
  return {
    instanceId, container: name, at: iso(Math.min(to, nowMs()) - 20_000), usedBytes: last, limitBytes: limit || null, noLimit: !limit,
    appBytes: last != null ? last * appShare : null, otherBytes: last != null ? last * (1 - appShare) : null, swapBytes: 0,
    fileCacheBytes: name === 'api' ? (api2 ? 0.21 : 0.46) * gib : 0.12 * gib, jvms, findings, stepSec: summary.series.memory && used.length > 1 ? (used[1][0] - used[0][0]) / 1000 : 60,
    series: { used, app: used.map(([t, v]): [number, number] => [t, v * appShare]), file_cache: used.map(([t]): [number, number] => [t, (name === 'api' ? (api2 ? 0.21 : 0.46) : 0.12) * gib]) },
  };
}

/**
 * What a demo container keeps on disk, from the host's Docker disk scan (diskUsageFor): its writable layer is the
 * scan's container total and its log file the host's container log item, which is where the docker folder grows.
 */
function containerDiskFor(instanceId: string, name: string, from: number, to: number): XpContainerDisk {
  const disk = diskUsageFor(instanceId, from, to);
  const docker = disk.docker;
  const stepSec = 900;
  if (!docker) return { instanceId, container: name, scanned: false, stepSec };
  const writable = docker.kinds.find((k) => k.kind === 'containers')?.totalBytes ?? null;
  const logs = docker.items.find((x) => x.kind === 'logs')?.bytes ?? null;
  const entry = disk.filesystems.flatMap((f) => f.entries).find((e) => e.type === 'docker');
  const grew = entry && entry.bytesAtStart != null ? Math.max(0, entry.bytes - entry.bytesAtStart) : 0;
  const logsAtStart = logs != null ? Math.max(0, logs - grew) : null;
  const end = Math.min(to, nowMs()) - 6 * MIN;
  const pts = (now: number | null, start: number | null): [number, number][] => {
    if (now == null || start == null) return [];
    const out: [number, number][] = [];
    for (let t = from; t < end; t += stepSec * 1000) out.push([t, start + ((now - start) * (t - from)) / Math.max(1, end - from)]);
    out.push([end, now]); // the newest scan, which the sizes above are
    return out;
  };
  return { instanceId, container: name, scanned: true, at: docker.measuredAt, writableBytes: writable, logBytes: logs,
    writableBytesAtStart: writable, logBytesAtStart: logsAtStart, stepSec, series: { writable: pts(writable, writable), logs: pts(logs, logsAtStart) } };
}

/**
 * The requests a demo container served, from the demo APM: orders-api runs in the api container on demo-api-1 and
 * demo-api-2; the other services on those hosts, and storefront on the web hosts, run outside containers.
 */
function containerRequestsFor(instanceId: string, name: string, from: number, to: number): XpContainerRequests {
  const places = (svc: string) => apmServicePlaces(svc);
  const untagged = ['storefront', 'payments', 'inventory-worker'].filter((svc) => places(svc)?.hosts.includes(instanceId))
    .reduce((n, svc) => n + (apmService(svc, from, to, instanceId)?.summary?.calls ?? 0), 0);
  const d = name === 'api' && places('orders-api')?.hosts.includes(instanceId) ? apmService('orders-api', from, to, instanceId) : null;
  const sum = d?.summary;
  if (!d || !sum || !sum.calls) {
    return { instanceId, container: name, traced: false, hostTagged: 0, hostUntagged: untagged, requests: 0, errors: 0, services: [], operations: [], stepSec: 60 };
  }
  const operations = d.endpoints.map((o) => ({ service: d.service, name: o.name, requests: o.calls, errors: o.errors, timeMs: o.timeMs ?? 0, p95Ms: o.p95Ms }))
    .sort((a, b) => b.timeMs - a.timeMs);
  return {
    instanceId, container: name, traced: true, hostTagged: sum.calls, hostUntagged: untagged, requests: sum.calls, errors: sum.errors,
    p50Ms: sum.p50Ms, p95Ms: sum.p95Ms, p99Ms: sum.p99Ms, services: [{ name: d.service, requests: sum.calls, errors: sum.errors, p95Ms: sum.p95Ms }], operations, stepSec: d.stepSec,
    series: {
      rate: d.series.map((p): [number, number] => [p.t, p.perMinute / 60]),
      error_pct: d.series.filter((p) => p.perMinute > 0).map((p): [number, number] => [p.t, Math.min(100, (p.errorsPerMinute * 100) / p.perMinute)]),
      p95_ms: d.series.filter((p) => p.p95Ms != null).map((p): [number, number] => [p.t, p.p95Ms as number]),
    },
  };
}

/** The demo containers on each host (as the Containers list has them). */
const DEMO_HOST_CONTAINERS: Record<string, string[]> = { 'i-demo0001': ['nginx'], 'i-demo0004': ['api'], 'i-demo0005': ['api'] };

/** A demo instance's price split over its containers by their average CPU and memory, as the server splits it. DEMO figures. */
function containerCostsFor(id: string, from: number, to: number): XpContainerCosts {
  const cost = costFor(id, from, to);
  const names = DEMO_HOST_CONTAINERS[id] ?? [];
  const r1 = (v: number) => Math.round(v * 10) / 10;
  const r2 = (v: number) => Math.round(v * 100) / 100;
  const vcpus = cost.vcpus ?? 0;
  const memGiB = cost.memoryGiB ?? 0;
  const w = (vcpus * 0.031611) / (vcpus * 0.031611 + memGiB * 0.004237);
  const monthly = cost.monthlyUsd ?? null;
  const avg = (pts: [number, number][]) => pts.reduce((a, [, v]) => a + v, 0) / Math.max(1, pts.length);
  const rows = names.map((n) => {
    const summary = containerSummary(id, n, from, to);
    const cores = avg(summary.series.cpu ?? []) / 100;
    const memoryBytes = avg(summary.series.memory ?? []);
    const cpuPct = (cores / vcpus) * 100;
    const memPct = (memoryBytes / (memGiB * 1024 ** 3)) * 100;
    const share = w * cpuPct + (1 - w) * memPct;
    return { name: n, cores: r2(cores), memoryBytes, cpuPct: r1(cpuPct), memPct: r1(memPct), sharePct: r1(share), monthlyUsd: monthly != null ? r2((share / 100) * monthly) : null, raw: { cpuPct, memPct, share } };
  }).sort((a, b) => b.raw.share - a.raw.share);
  const used = rows.reduce((a, r) => ({ cpu: a.cpu + r.raw.cpuPct, mem: a.mem + r.raw.memPct, share: a.share + r.raw.share }), { cpu: 0, mem: 0, share: 0 });
  const restShare = Math.max(0, 100 - used.share);
  return {
    instanceId: id, instanceType: cost.instanceType, vcpus, memoryGiB: memGiB, hourlyUsd: cost.hourlyUsd, monthlyUsd: monthly, priceBasis: 'ON_DEMAND_LIST',
    cpuWeight: Math.round(w * 1000) / 1000, coverage: 1, othersCount: 0,
    containers: rows.map(({ name, cores, memoryBytes, cpuPct, memPct, sharePct, monthlyUsd: m }) => ({ name, cores, memoryBytes, cpuPct, memPct, sharePct, monthlyUsd: m })),
    rest: rows.length ? { name: 'Host programs and unused capacity', cpuPct: r1(Math.max(0, 100 - used.cpu)), memPct: r1(Math.max(0, 100 - used.mem)), sharePct: r1(restShare),
      monthlyUsd: monthly != null ? r2((restShare / 100) * monthly) : null } : null,
    notes: rows.length ? ['DEMO figures.', `Each container pays its average share of the instance's vCPUs and memory over the range, the way OpenCost splits a node. The price is split ${Math.round(w * 100)}% for CPU and ${Math.round((1 - w) * 100)}% for memory at OpenCost's default rates (one vCPU costs as much as about 7.5 GiB).`,
      'Memory is what docker stats counts as its use; what no container used (host programs, the kernel, idle capacity) is the last row, so the rows add up to the price.',
      'AWS on-demand list price; Savings Plans, Reserved Instances, EBS and data transfer are not included.'] : ['No container reported on this host in this range.'],
  };
}

/** Demo "Explain the peak", from the demo's own chart series and processes with the server's rules. DEMO figures. */
function explainFor(id: string, from: number, to: number, signal: 'CPU' | 'MEMORY'): XpExplain {
  const pts = hostSummary(id, from, to).series[signal === 'CPU' ? 'system.cpu.utilization' : 'system.memory.utilization'] ?? [];
  const what = signal === 'CPU' ? 'CPU' : 'Memory';
  if (!pts.length) return { instanceId: id, signal, verdict: `No ${what.toLowerCase()} data in this range.`, contributors: [], alsoSeen: [], notes: [] };
  const [peakAt, peak] = pts.reduce((a, b) => (b[1] > a[1] ? b : a));
  const sorted = pts.map(([, v]) => v).sort((a, b) => a - b);
  const normal = sorted[Math.floor(sorted.length / 2)];
  const round = (v: number) => Math.round(v * 10) / 10;
  const procs: XpExplainContributor[] = processes(id).map((p) => {
    const usual = signal === 'CPU' ? p.usualCpuPct ?? 0 : p.usualMemPct ?? 0;
    const during = signal === 'CPU' ? p.cpuPct : p.memPct;
    return { kind: 'PROCESS' as const, name: p.name, where: p.container ?? p.unit, usual, during, change: round(during - usual), unit: '% of host', processes: p.name === 'java' || p.name === 'nginx' ? 4 : 1 };
  }).filter((c) => (c.change ?? 0) >= 1).sort((a, b) => (b.change ?? 0) - (a.change ?? 0)).slice(0, 5);
  const containers: XpExplainContributor[] = Object.entries(DEMO_IN_CONTAINER[id] ?? {}).map(([proc, name]): XpExplainContributor | null => {
    const p = procs.find((c) => c.name === proc);
    if (!p) return null;
    const usual = signal === 'CPU' ? round((p.usual ?? 0) * 4) : 1200;
    const during = signal === 'CPU' ? round((p.during ?? 0) * 4) : round(1200 + (p.change ?? 0) * 160);
    return { kind: 'CONTAINER', name, usual, during, change: round(during - usual), unit: signal === 'CPU' ? '% of one CPU' : 'MB', processes: 0 };
  }).filter((c): c is XpExplainContributor => c != null && (c.change ?? 0) >= (signal === 'CPU' ? 5 : 50));
  // The demo's APM: orders-api runs in the api container on demo-api-1 and demo-api-2 (see xampulseApmDemo).
  const operations: XpExplainContributor[] = id === 'i-demo0004' || id === 'i-demo0005'
    ? [{ kind: 'OPERATION', name: 'POST /api/orders', where: 'orders-api', usual: 21, during: 64, change: 43, unit: 'calls/min', processes: 0 }] : [];
  const top = procs[0];
  const verdict = `${what} reached ${round(peak)}% (usually ${round(normal)}%).`
    + (top ? ` The biggest change: ${top.name}${top.where && !top.where.endsWith('.service') ? ` in ${top.where}` : ''} went from ${top.usual}% to ${top.during}% of the host (+${top.change} points).`
      : ' No process or container used clearly more than usual: the rise is spread out, or came from the kernel.');
  const spikeFrom = peakAt - 2 * MIN;
  const spikeTo = peakAt + 3 * MIN;
  const inv = investigationFor(id, from, to).hypotheses.filter((h) => h.status === 'SUPPORTED').slice(0, 3);
  return { instanceId: id, signal, peakAt: iso(peakAt), peakValue: round(peak), normalValue: round(normal), spikeFrom: iso(spikeFrom), spikeTo: iso(spikeTo),
    normalFrom: iso(spikeFrom - 60 * MIN), normalTo: iso(spikeFrom),
    verdict: operations.length ? `${verdict} Requests: ${operations[0].name} in ${operations[0].where} went from ${operations[0].usual} to ${operations[0].during} calls a minute.` : verdict,
    contributors: [...procs, ...containers, ...operations], alsoSeen: inv, notes: [] };
}

/** Demo runbooks: the server's catalogue, with canned output for the demo hosts. DEMO output. */
const DEMO_RUNBOOKS: XpRunbook[] = [
  { id: 'top', title: 'Top processes', description: 'Processes by CPU, with memory, user and run time.', script: 'ps -eo pid,user,%cpu,%mem,rss,etime,comm --sort=-%cpu | head -n 25' },
  { id: 'disk', title: 'Disk usage', description: 'Filesystems, then the largest directories under /var.', script: 'df -hT -x tmpfs -x devtmpfs -x squashfs -x overlay; echo; du -xh --max-depth=1 /var 2>/dev/null | sort -rh | head -n 15' },
  { id: 'sockets', title: 'Listening sockets', description: 'What listens on which port, with the owning process.', script: 'ss -tulpn 2>/dev/null || netstat -tulpn' },
  { id: 'kernel', title: 'Kernel warnings', description: 'Recent kernel errors and warnings (OOM kills, disk and network errors).', script: 'journalctl -k -p warning -n 60 --no-pager 2>/dev/null || dmesg -T --level=err,warn | tail -n 60' },
  { id: 'failed', title: 'Failed services', description: 'Failed systemd units and the latest error-level journal lines.', script: 'systemctl --failed --no-pager; echo; journalctl -p err -n 30 --no-pager' },
  { id: 'oom', title: 'Out-of-memory kills', description: 'OOM kills in the last 24 hours.', script: "journalctl -k --since '-24h' --no-pager 2>/dev/null | grep -iE 'out of memory|oom-kill|killed process' | tail -n 30; true" },
  { id: 'containers', title: 'Containers', description: 'Docker containers with image and status.', script: "docker ps -a --format 'table {{.Names}}\\t{{.Image}}\\t{{.Status}}' 2>/dev/null || echo 'Docker is not installed or not running.'" },
];
const DEMO_COMMANDS = new Map<string, { runbook: string; id: string; polls: number }>();
function runbookOutput(runbook: string, id: string): string {
  const h = HOSTS[hostIndex(id)];
  switch (runbook) {
    case 'top': return ['    PID USER     %CPU %MEM   RSS     ELAPSED COMMAND', ...processes(id).slice(0, 8).map((p) => `${String(p.pid).padStart(7)} ${(p.user ?? 'app').padEnd(8)} ${p.cpuPct.toFixed(1).padStart(4)} ${p.memPct.toFixed(1).padStart(4)} ${String(Math.round((p.memBytes ?? 0) / 1024)).padStart(7)}  3-04:11:09 ${p.name}`)].join('\n');
    case 'disk': return `Filesystem     Type  Size  Used Avail Use% Mounted on\n/dev/nvme0n1p1 xfs    50G   ${Math.round(h.disk / 2)}G   ${50 - Math.round(h.disk / 2)}G  ${h.disk}% /\n\n12G\t/var\n7.9G\t/var/lib\n3.1G\t/var/log\n420M\t/var/cache`;
    case 'oom': return h.health === 'CRIT' ? 'Nov 13 09:41:12 demo kernel: Out of memory: Killed process 4121 (java) total-vm:9120432kB, anon-rss:3801224kB\nNov 13 09:58:40 demo kernel: oom-kill:constraint=CONSTRAINT_NONE,task=java,pid=5530' : '';
    case 'failed': return '  UNIT LOAD ACTIVE SUB DESCRIPTION\n0 loaded units listed.';
    default: return 'DEMO output.';
  }
}

/** Demo exposure: web hosts serve 80/443 with SSH open to the world; demo-api-2 has Redis open to the internet. */
function exposureFor(id: string): XpExposure {
  const h = HOSTS[hostIndex(id)];
  const web = h.name.includes('web');
  const sg = web ? 'demo-web (sg-0a1b2c3d)' : h.name.includes('db') ? 'demo-db (sg-0d4e5f6a)' : 'demo-api (sg-0b7c8d9e)';
  const sockets: XpExposure['sockets'] = [
    { protocol: 'tcp', port: 22, bind: 'all', address: '0.0.0.0', service: 'SSH', exposure: web ? 'INTERNET' : 'PRIVATE', via: `${sg} allows ${web ? '0.0.0.0/0' : '10.0.0.0/16'} on port 22` },
    { protocol: 'tcp', port: 9100, bind: 'all', address: '0.0.0.0', service: 'node exporter', exposure: 'BLOCKED' },
    { protocol: 'tcp', port: 13133, bind: 'loopback', address: '127.0.0.1', service: 'collector health', exposure: 'LOCAL' },
  ];
  const findings: XpLimitFinding[] = [];
  if (web) {
    sockets.push({ protocol: 'tcp', port: 80, bind: 'all', address: '0.0.0.0', service: 'HTTP', exposure: 'INTERNET', via: `${sg} allows 0.0.0.0/0 on port 80` },
      { protocol: 'tcp', port: 443, bind: 'all', address: '0.0.0.0', service: 'HTTPS', exposure: 'INTERNET', via: `${sg} allows 0.0.0.0/0 on port 443` });
    findings.push({ severity: 'WARNING', code: 'exposed_ssh', source: 'AWS', title: 'SSH (22)/tcp is reachable from the internet', detail: `${sg} allows 0.0.0.0/0 on port 22.`, fix: 'Use SSM Session Manager instead of SSH, or limit the rule to your own addresses.', evidence: { port: 22 } });
  } else if (h.name.includes('db')) {
    sockets.push({ protocol: 'tcp', port: 5432, bind: 'all', address: '0.0.0.0', service: 'PostgreSQL', exposure: 'PRIVATE', via: `${sg} allows sg-0b7c8d9e on port 5432` });
  } else {
    sockets.push({ protocol: 'tcp', port: 8080, bind: 'all', address: '0.0.0.0', service: 'HTTP (alt)', exposure: 'PRIVATE', via: `${sg} allows sg-0a1b2c3d on port 8080` });
    if (id === 'i-demo0005') {
      sockets.push({ protocol: 'tcp', port: 6379, bind: 'all', address: '0.0.0.0', service: 'Redis', exposure: 'INTERNET', via: `${sg} allows 0.0.0.0/0 on ports 6000-7000` });
      findings.push({ severity: 'CRITICAL', code: 'exposed_sensitive', source: 'AWS', title: 'Redis (6379)/tcp is reachable from the internet', detail: `${sg} allows 0.0.0.0/0 on ports 6000-7000, and it listens on all interfaces with public IP 203.0.113.25.`, fix: 'Remove the 0.0.0.0/0 (and ::/0) rule, or limit it to the hosts that need it; bind the service to a private address.', evidence: { port: 6379 } });
    }
  }
  return { instanceId: id, publicIp: web || id === 'i-demo0005' ? '203.0.113.25' : undefined, measured: true, securityGroups: [sg], sockets, findings,
    note: 'DEMO data. Network ACLs, load balancers, the host’s own firewall and the instance’s IPv6 addresses are not included.' };
}

/** Demo cost: AWS list prices for the demo types (Linux, us-east-1), use from the demo series. DEMO figures. */
function costFor(id: string, from: number, to: number): XpCostPerf {
  const h = HOSTS[hostIndex(id)];
  const spec: Record<string, [number, number, number, boolean]> = { 't3.large': [0.0832, 2, 8, true], 'm5.xlarge': [0.192, 4, 16, false], 'r5.xlarge': [0.252, 4, 32, false] };
  const [hourly, vcpus, mem, burstable] = spec[h.type] ?? [0.1, 2, 8, false];
  const cpu = series(hostIndex(id) + 1, h.cpu, 8, from, to, 5 * MIN).map((p) => p[1]).sort((a, b) => a - b);
  const memv = series(hostIndex(id) + 2, h.mem, 8, from, to, 5 * MIN).map((p) => p[1]).sort((a, b) => a - b);
  const p95 = (v: number[]) => v[Math.max(0, Math.ceil(0.95 * v.length) - 1)];
  const avg = (v: number[]) => v.reduce((a, b) => a + b, 0) / Math.max(1, v.length);
  const r1 = (v: number) => Math.round(v * 10) / 10;
  const cpuP95 = r1(p95(cpu));
  const memP95 = r1(p95(memv));
  const verdict: XpCostPerf['verdict'] = cpuP95 >= 90 || memP95 >= 90 ? 'UNDERSIZED' : cpuP95 < 40 && memP95 < 50 ? (burstable ? 'BURSTABLE' : 'OVERSIZED') : 'FITS';
  const text = verdict === 'UNDERSIZED' ? `Busy: 95% of the time CPU was at or below ${cpuP95.toFixed(0)}% and memory at or below ${memP95.toFixed(0)}%; it runs near its limits.`
    : verdict === 'FITS' ? `Sized for its load: CPU p95 ${cpuP95.toFixed(0)}%, memory p95 ${memP95.toFixed(0)}%.`
      : `Mostly idle: CPU p95 ${cpuP95.toFixed(0)}%, memory p95 ${memP95.toFixed(0)}%.`;
  const used = r1(vcpus * r1(avg(cpu)) / 100);
  return {
    instanceId: id, instanceType: h.type, vcpus, memoryGiB: mem, lifecycle: 'on-demand', platform: 'Linux/UNIX', hourlyUsd: hourly, monthlyUsd: Math.round(hourly * 730 * 100) / 100,
    priceBasis: 'ON_DEMAND_LIST', cpuAvgPct: r1(avg(cpu)), cpuP95Pct: cpuP95, memAvgPct: r1(avg(memv)), memP95Pct: memP95, usedVcpusAvg: used,
    costPerUsedVcpuHour: used >= 0.01 ? Math.round((hourly / used) * 10000) / 10000 : undefined, verdict, verdictText: text,
    notes: ['DEMO figures.', 'AWS on-demand list price; Savings Plans, Reserved Instances, EBS and data transfer are not included.', 'p95 is of 5-minute averages; short spikes inside a step are not in it.'],
  };
}

/** Demo peers: hosts of the same type and name pattern (demo-web-*, demo-api-*), compared like the server does. */
function peersFor(id: string, from: number, to: number): XpPeers {
  const me = HOSTS[hostIndex(id)];
  const pattern = me.name.replace(/[-_.]?\d+$/, '');
  const twins = HOSTS.filter((h) => h.id !== id && h.type === me.type && h.name.replace(/[-_.]?\d+$/, '') === pattern);
  if (twins.length === 0) return { instanceId: id, basis: 'NONE', peers: [], metrics: [], note: 'No other host shares its Auto Scaling group, or its instance type and name pattern.' };
  const avg = (h: DemoHost, k: 'cpu' | 'mem') => {
    const pts = series(hostIndex(h.id) + (k === 'cpu' ? 1 : 2), h[k], 8, from, to, 5 * MIN);
    return pts.reduce((a, p) => a + p[1], 0) / Math.max(1, pts.length);
  };
  const metric = (key: string, label: string, unit: string, pick: (h: DemoHost) => number, floor: number): XpPeerMetric => {
    const value = pick(me);
    const pv = twins.map(pick).sort((a, b) => a - b);
    const med = pv.length % 2 ? pv[(pv.length - 1) / 2] : (pv[pv.length / 2 - 1] + pv[pv.length / 2]) / 2;
    const spread = pv.length === 2 ? Math.abs(pv[1] - pv[0]) : 1.4826 * [...pv.map((x) => Math.abs(x - med))].sort((a, b) => a - b)[Math.floor(pv.length / 2)];
    const d = value - med;
    const z = d / Math.max(spread, floor / 3);
    const verdict = pv.length < 2 ? 'TOO_FEW' : Math.abs(z) >= 3.5 && Math.abs(d) >= floor ? (d > 0 ? 'HIGHER' : 'LOWER') : 'IN_LINE';
    return { key, label, unit, value, peerMedian: med, peerMin: pv[0], peerMax: pv[pv.length - 1], z: Math.round(z * 10) / 10, verdict, indicative: pv.length === 2,
      peerValues: Object.fromEntries(twins.map((h) => [h.id, pick(h)])) };
  };
  return {
    instanceId: id, basis: 'TYPE_NAME', basisLabel: `${me.type} named ${pattern}-*`, peers: twins.map((h) => ({ instanceId: h.id, name: h.name })),
    metrics: [
      metric('cpu', 'CPU busy', '%', (h) => avg(h, 'cpu'), 5),
      metric('memory', 'Memory used', '%', (h) => avg(h, 'mem'), 5),
      metric('steal', 'CPU steal', '%', (h) => (h.reason?.includes('steal') ? 14 : 0.4), 2),
    ],
  };
}

/** Demo Investigate, built from the demo's own radar, changes and series with the server's rules. DEMO figures. */
function investigationFor(id: string, from: number, to: number): XpInvestigation {
  const lim = limits(id, from, to);
  const chg = changesFor(id, from, to);
  const sum = hostSummary(id, from, to);
  const peers = peersFor(id, from, to);
  const hs: XpHypothesis[] = [];
  const radar = (code: string, title: string, signals: string[], mine: (f: XpLimitFinding) => boolean, section: string, crit: number, warn: number) => {
    const found = lim.findings.filter(mine);
    if (found.length) {
      hs.push({ code, title, status: 'SUPPORTED', confidence: found.some((f) => f.severity === 'CRITICAL') ? (crit >= 75 ? 'HIGH' : 'MEDIUM') : (warn >= 75 ? 'HIGH' : 'MEDIUM'),
        weight: found.some((f) => f.severity === 'CRITICAL') ? crit : warn, evidence: found.map((f) => f.title), section });
      return;
    }
    const sig = lim.signals.filter((s) => signals.includes(s.code));
    const measured = sig.filter((s) => s.state !== 'NOT_MEASURED');
    if (!measured.length) hs.push({ code, title, status: 'NOT_MEASURABLE', weight: 0, evidence: [sig.map((s) => `${s.label}: ${s.note ?? 'not measured'}`).join(' ') || 'Not measured on this host.'], section });
    else hs.push({ code, title, status: 'RULED_OUT', weight: 0, evidence: sig.map((s) => (s.state === 'NOT_MEASURED' ? `${s.label}: not measured${s.note ? ` (${s.note})` : ''}` : `${s.label}: no limit hit`)), section });
  };
  radar('aws_limit', 'AWS capped the instance', ['ena', 'ebs', 'spot'], (f) => f.source === 'AWS', 'aws', 100, 80);
  radar('kernel_pressure', 'Tasks stalled waiting for CPU, memory or I/O', ['psi', 'conntrack_table'], (f) => f.code.startsWith('psi_') || f.code === 'conntrack_table', 'cpu', 85, 65);
  const peak = (k: string) => Math.max(...(sum.series[k] ?? [[0, 0]]).map((p) => p[1]));
  const sat: string[] = [];
  if (peak('system.cpu.utilization') >= 95) sat.push(`CPU reached ${peak('system.cpu.utilization').toFixed(0)}%`);
  if (peak('system.memory.utilization') >= 95) sat.push(`Memory used reached ${peak('system.memory.utilization').toFixed(0)}%`);
  const FS_PREFIX = 'system.filesystem.utilization{mountpoint=';
  const fs = Object.keys(sum.series).filter((k) => k.startsWith(FS_PREFIX)).map((k) => [k.slice(FS_PREFIX.length, -1), sum.series[k][sum.series[k].length - 1]?.[1] ?? 0] as const)
    .sort((a, b) => b[1] - a[1])[0];
  if (fs && fs[1] >= 85) sat.push(`${fs[0]} is ${fs[1].toFixed(0)}% full`);
  hs.push(sat.length ? { code: 'saturation', title: 'CPU, memory or disk space ran out', status: 'SUPPORTED', confidence: 'HIGH', weight: 75, evidence: sat, section: fs && fs[1] >= 85 && sat.length === 1 ? 'storage' : 'memory' }
    : { code: 'saturation', title: 'CPU, memory or disk space ran out', status: 'RULED_OUT', weight: 0, evidence: [`CPU peak ${peak('system.cpu.utilization').toFixed(0)}%, memory peak ${peak('system.memory.utilization').toFixed(0)}%`], section: 'cpu' });
  radar('noisy_neighbor', 'The hypervisor took CPU time (steal)', ['steal'], (f) => f.code === 'cpu_steal', 'cpu', 60, 60);
  const followed = chg.filter((c) => c.verdict === 'FOLLOWED_BY_CHANGE' && c.effects.length > 0);
  const real = chg.filter((c) => c.kind !== 'DATA_GAP' && c.kind !== 'AGENT');
  hs.push(followed.length ? { code: 'change', title: 'Something changed just before', status: 'SUPPORTED', confidence: followed.some((c) => c.effects.some((e) => e.strength === 'STRONG')) ? 'HIGH' : 'MEDIUM',
    weight: 78, evidence: followed.slice(0, 3).map((c) => `${c.title}: followed by ${c.effects[0].label} ${c.effects[0].before.toFixed(0)} → ${c.effects[0].after.toFixed(0)}${c.effects[0].unit === '%' ? '%' : ` ${c.effects[0].unit}`}`), section: 'changes' }
    : { code: 'change', title: 'Something changed just before', status: 'RULED_OUT', weight: 0, evidence: [real.length ? `${real.length} changes in this range, none followed by a clear shift in its measurements` : 'No deploys, restarts, reboots, package updates or config changes recorded in this range'], section: 'changes' });
  const failing = HOSTS[hostIndex(id)].health === 'CRIT';
  hs.push(failing ? { code: 'errors', title: 'The application started failing', status: 'SUPPORTED', confidence: 'MEDIUM', weight: 72,
    evidence: ['Errors: 6.4/min, up from 0.3/min in the same length of time before', 'New error: java.lang.OutOfMemoryError: Java heap space (212×)'], section: 'activity', logsQuery: `instance:${id} severity:>=error` }
    : { code: 'errors', title: 'The application started failing', status: 'RULED_OUT', weight: 0, evidence: ['Errors steady: 0.2/min (0.2/min just before)'], section: 'activity' });
  const odd = peers.metrics.filter((m) => m.verdict === 'HIGHER' || m.verdict === 'LOWER');
  const who = `${peers.peers.length} peers (${peers.basisLabel})`;
  hs.push(peers.peers.length === 0 ? { code: 'host_specific', title: 'Only this host is affected', status: 'NOT_MEASURABLE', weight: 0, evidence: [peers.note ?? 'No peers to compare with.'], section: 'peers' }
    : odd.length ? { code: 'host_specific', title: 'Only this host is affected', status: 'SUPPORTED', confidence: 'LOW', weight: 40,
      evidence: odd.map((m) => `${m.label} ${(m.value ?? 0).toFixed(0)}% vs ${(m.peerMedian ?? 0).toFixed(0)}% on its ${who}${m.indicative ? ', indicative' : ''}`), section: 'peers' }
      : { code: 'host_specific', title: 'Only this host is affected', status: 'RULED_OUT', weight: 0, evidence: [`In line with its ${who} on every compared signal: a shared cause (traffic, a dependency, a fleet-wide change) is more likely than this host`], section: 'peers' });
  hs.push({ code: 'data_gap', title: 'The agent stopped reporting', status: 'RULED_OUT', weight: 0, evidence: ['Data arrived throughout the range'], section: 'changes' });
  const rank = (s: string) => (s === 'SUPPORTED' ? 0 : s === 'RULED_OUT' ? 1 : 2);
  hs.sort((a, b) => rank(a.status) - rank(b.status) || b.weight - a.weight);
  const sup = hs.filter((h) => h.status === 'SUPPORTED');
  const lower = (s: string) => (s.length > 1 && s[1] === s[1].toUpperCase() && /[A-Z]/.test(s[1]) ? s : s[0].toLowerCase() + s.slice(1));
  const parts = [sup.length ? `Strongest lead: ${lower(sup[0].title)}. ${sup[0].evidence[0]}.` : 'Nothing stands out in this range.'];
  if (sup.length > 1) parts.push(`Also seen: ${sup.slice(1).map((h) => lower(h.title)).join('; ')}.`);
  const out = hs.filter((h) => h.status === 'RULED_OUT');
  if (out.length) parts.push(`Ruled out: ${out.map((h) => lower(h.title)).join('; ')}.`);
  const unk = hs.filter((h) => h.status === 'NOT_MEASURABLE');
  if (unk.length) parts.push(`Cannot tell here: ${unk.map((h) => lower(h.title)).join('; ')}.`);
  return { instanceId: id, from: iso(from), to: iso(to), summary: parts.join(' ').replace('..', '.'), hypotheses: hs, peers };
}

/**
 * Backtest in demo mode: a replay over generated CPU-like values for three hosts, with the same rules the server
 * applies ("for", recovery, repeat window), so the panel shows realistic counts. DEMO figures.
 */
function backtest(rule: XpAlertRule): XpAlertPreview {
  const end = Math.floor(nowMs() / MIN) * MIN;
  const start = end - 24 * 60 * MIN;
  const op = rule.condition.op;
  const threshold = rule.condition.value ?? 90;
  const holdMin = Math.max(0, parseInt(rule.condition.for, 10) || 0) * (rule.condition.for.endsWith('h') ? 60 : 1);
  const hosts = ['i-demo0005', 'i-demo0003', 'i-demo0004'];
  const firings: XpFiring[] = [];
  let resolved = 0;
  const shown = hosts.map((id, k) => {
    const pts = series(hostIndex(id) * 31 + 7, [88, 70, 46][k], [9, 14, 8][k], start, end, MIN);
    let since: number | null = null;
    let fired: number | null = null;
    let worst = -Infinity;
    pts.forEach(([t, v]) => {
      const breach = op.startsWith('>') ? (op === '>' ? v > threshold : v >= threshold) : (op === '<' ? v < threshold : v <= threshold);
      if (breach) {
        if (since === null) { since = t; worst = v; }
        worst = op.startsWith('>') ? Math.max(worst, v) : Math.min(worst, v);
        if (fired === null && t - since >= holdMin * MIN) fired = t;
      } else {
        if (fired !== null && since !== null) { firings.push({ from: iso(since), firedAt: iso(fired), to: iso(t), group: { group: id }, peak: worst, ongoing: false, notified: true }); resolved++; }
        since = null; fired = null;
      }
    });
    if (fired !== null && since !== null) firings.push({ from: iso(since), firedAt: iso(fired), to: iso(end), group: { group: id }, peak: worst, ongoing: true, notified: true });
    return { group: id, points: pts };
  });
  firings.sort((a, b) => Date.parse(a.firedAt ?? a.from) - Date.parse(b.firedAt ?? b.from));
  return {
    firings, evaluatedPoints: hosts.length * 1440, wouldNotify: firings.length, from: iso(start), to: iso(end), op, threshold, groups: hosts.length,
    resolved, suppressedRepeats: 0, quietReopens: 0, series: shown,
    notes: ['DEMO: generated values, not from any account.', 'Replayed once a minute with live alerting’s queries, “for”, flap guard, missing-data policy and repeat window.'],
  };
}

function eventsFor(from: number, to: number): XpEvent[] {
  const now = nowMs();
  const all: XpEvent[] = [
    { ts: iso(now - 25 * MIN), kind: 'ANOMALY', accountId: ACCOUNT_ID, resource: 'i-demo0005', title: 'New ERROR pattern: OutOfMemoryError', detail: 'First seen 25 minutes ago' },
    { ts: iso(now - 3 * 3_600_000), kind: 'DEPLOY', accountId: ACCOUNT_ID, resource: '', title: 'Deploy api v2.14.0 finished', detail: 'Detected from logs on demo-api-1 and demo-api-2' },
    { ts: iso(now - 5 * 3_600_000), kind: 'EC2_STATE', accountId: ACCOUNT_ID, resource: 'i-demo0003', title: 'demo-web-3 restarted', detail: 'running to stopped to running' },
    { ts: iso(now - 40 * MIN), kind: 'ALERT', accountId: ACCOUNT_ID, resource: 'i-demo0005', title: 'Alert fired: Memory above 90%' },
  ];
  return all.filter((e) => { const t = Date.parse(e.ts); return t >= from && t <= to; });
}

function changeFeedFor(from: number, to: number): XpChangeFeedItem[] {
  const now = nowMs();
  const all: XpChangeFeedItem[] = [
    { ts: iso(now - 12 * MIN), accountId: ACCOUNT_ID, origin: 'EXTERNAL', kind: 'DEPLOY', title: 'Deploy checkout-api v1.42 to prod', instanceId: 'i-demo0005', service: 'checkout-api', version: 'v1.42', status: 'SUCCEEDED', source: 'DEPLOY_API', actor: 'github-actions', url: 'https://github.com/acme/shop/actions/runs/123', changeId: 'demo-run-123' },
    { ts: iso(now - 30 * MIN), accountId: ACCOUNT_ID, origin: 'HOST', kind: 'RESTART', title: 'Container checkout-api restarted on demo-api-2', instanceId: 'i-demo0005', source: 'AGENT' },
    { ts: iso(now - 95 * MIN), accountId: ACCOUNT_ID, origin: 'EXTERNAL', kind: 'CONFIG', title: 'Raised checkout-api connection pool to 50', service: 'checkout-api', status: 'SUCCEEDED', source: 'DEPLOY_API', actor: 'ops@xamops.example', changeId: 'demo-config-7' },
    { ts: iso(now - 3 * 3_600_000), accountId: ACCOUNT_ID, origin: 'HOST', kind: 'DEPLOY', title: 'New image for api on demo-api-1', instanceId: 'i-demo0004', source: 'AGENT' },
    { ts: iso(now - 5 * 3_600_000), accountId: ACCOUNT_ID, origin: 'HOST', kind: 'EC2_STATE', title: 'demo-web-3 restarted', instanceId: 'i-demo0003', source: 'PLATFORM' },
  ];
  return all.filter((e) => { const t = Date.parse(e.ts); return t >= from && t <= to; });
}

let DEMO_INCIDENT: XpIncident | null = null;
function incidents(): XpIncident[] {
  if (!DEMO_INCIDENT) {
    const now = nowMs();
    DEMO_INCIDENT = {
      id: 1, accountId: ACCOUNT_ID, title: 'Memory usage spike on demo-api-2', severity: 'HIGH', state: 'OPEN', openedAt: iso(now - 38 * MIN), ruleIds: [], instanceIds: ['i-demo0005'],
      summary: 'XamPulse detected repeated memory usage above 90% on demo-api-2.',
      timeline: [{ ts: iso(now - 38 * MIN), kind: 'OPENED', text: 'Predefined memory usage condition triggered' }],
    };
  }
  return [DEMO_INCIDENT];
}

// Built with the rule form's own mapping (watches.ts), so the demo rules are ones that would really fire.
let DEMO_RULES: XpAlertRule[] | null = null;
function rules(): XpAlertRule[] {
  if (DEMO_RULES) return DEMO_RULES;
  const rule = (id: number, name: string, severity: XpAlertRule['severity'], s: Simple, dedupe: string, channelIds: number[]): XpAlertRule => ({
    id, version: 1, name, enabled: true, severity, scope: { accountIds: [ACCOUNT_ID] }, condition: toCondition(s),
    grouping: { by: ['instance_id'], dedupeWindow: dedupe }, routing: { channelIds, createTicket: false },
  });
  DEMO_RULES = [
    rule(1, 'CPU busy above 90%', 'HIGH', { watch: 'cpu', direction: 'above', value: 90, window: '5m', hold: '10m' }, '30m', [1, 2]),
    rule(2, 'Memory used above 90%', 'HIGH', { watch: 'memory', direction: 'above', value: 90, window: '5m', hold: '5m' }, '30m', [1]),
    rule(3, 'Server stops reporting', 'CRITICAL', { watch: 'heartbeat', direction: 'above', value: 0, window: '5m', hold: '0m' }, '1h', [1, 2]),
    rule(4, 'storefront slower than 1 s (p95)', 'MEDIUM', { watch: 'svc_latency', direction: 'above', value: 1000, window: '5m', hold: '10m', target: 'storefront' }, '30m', [1]),
  ];
  return DEMO_RULES;
}

// ---- metrics ----
const CATALOG: XpMetricCatalogEntry[] = [
  { name: 'system.cpu.utilization', unit: '%', kind: 'GAUGE', labelKeys: ['state', 'instance_id'] },
  { name: 'system.cpu.load_average.1m', unit: '', kind: 'GAUGE', labelKeys: ['instance_id'] },
  { name: 'system.memory.utilization', unit: '%', kind: 'GAUGE', labelKeys: ['state', 'instance_id'] },
  { name: 'system.paging.utilization', unit: '%', kind: 'GAUGE', labelKeys: ['instance_id'] },
  { name: 'system.filesystem.utilization', unit: '%', kind: 'GAUGE', labelKeys: ['mountpoint', 'device', 'instance_id'] },
  { name: 'system.disk.io', unit: 'By/s', kind: 'COUNTER', labelKeys: ['direction', 'instance_id'] },
  { name: 'system.network.io', unit: 'By/s', kind: 'COUNTER', labelKeys: ['direction', 'device', 'instance_id'] },
  { name: 'system.network.errors', unit: '', kind: 'COUNTER', labelKeys: ['instance_id'] },
  { name: 'process.cpu.utilization', unit: '%', kind: 'GAUGE', labelKeys: ['process', 'instance_id'] },
  { name: 'container.cpu.utilization', unit: '%', kind: 'GAUGE', labelKeys: ['container', 'instance_id'] },
];

function metricQuery(req: XpMetricQueryRequest): XpMetricQueryResponse {
  const from = Date.parse(req.scope.from);
  const to = Date.parse(req.scope.to);
  const step = Math.max(MIN, Math.floor((to - from) / 150));
  const out: XpMetricSeries[] = [];
  req.series.forEach((s, si) => {
    const grouped = (s.groupBy ?? []).includes('instance_id');
    const targets = grouped ? HOSTS : [HOSTS[0]];
    targets.forEach((h, hi) => {
      const base = s.metric.includes('memory') ? h.mem : s.metric.includes('filesystem') ? h.disk : s.metric.includes('io') ? 30 + hi * 4 : h.cpu;
      const pts = series(500 + si * 31 + hi, base, 9, from, to, step);
      const item: XpMetricSeries = { metric: s.metric, labels: grouped ? { instance_id: h.id, host: h.name } : { scope: 'all hosts (avg)' }, points: pts };
      if (req.band === 'ANOMALY') item.band = pts.map(([t, v]): [number, number, number] => [t, Math.max(0, v - 12), Math.min(100, v + 12)]);
      if (req.compareOffsetSec) item.compare = series(600 + hi, base - 3, 9, from, to, step).map(([t, v]): [number, number] => [t + req.compareOffsetSec! * 1000, v]);
      out.push(item);
    });
  });
  return { stepSec: Math.round(step / 1000), series: out, tookMs: 18 };
}

// ---- overview ----
function overview(): XpOverview {
  const rows = HOSTS.map(hostRow);
  const attention: XpAttentionItem[] = [
    { id: 'a1', severity: 'CRITICAL', title: 'demo-api-2 is running out of memory', detail: 'Memory is at 91% and the kernel killed java 3 times since the 14:02 deploy. A new OutOfMemoryError pattern appeared 25 minutes ago.', accountId: ACCOUNT_ID, instanceId: 'i-demo0005', since: iso(nowMs() - 38 * MIN), confidence: 'HIGH',
      evidence: [{ kind: 'METRIC', label: 'Memory 91%', deepLink: '/xampulse/hosts/i-demo0005' }, { kind: 'LOG', label: '38 OOM errors', deepLink: '/xampulse/logs?q=instance%3Ai-demo0005%20severity%3Aerror&range=1h' }] },
    { id: 'a2', severity: 'MEDIUM', title: 'demo-db-1 disk is filling', detail: '/var is 86% full. At the current rate it will be full in about 6 days (range 4 to 9).', accountId: ACCOUNT_ID, instanceId: 'i-demo0006', since: iso(nowMs() - 6 * 3_600_000), confidence: 'MEDIUM',
      evidence: [{ kind: 'METRIC', label: '/var 86%', deepLink: '/xampulse/hosts/i-demo0006' }] },
    { id: 'a3', severity: 'MEDIUM', title: 'demo-web-3 has CPU steal', detail: 'Steal time is 14% versus a 2% baseline. A noisy neighbour or an undersized burstable instance is likely.', accountId: ACCOUNT_ID, instanceId: 'i-demo0003', since: iso(nowMs() - 40 * MIN), confidence: 'MEDIUM',
      evidence: [{ kind: 'METRIC', label: 'Steal 14%', deepLink: '/xampulse/hosts/i-demo0003' }] },
    { id: 'a4', severity: 'MEDIUM', title: 'demo-search-1 memory is high', detail: 'Memory is at 84% and the JVM heap is close to its limit. Garbage collection pauses are growing.', accountId: ACCOUNT_ID, instanceId: 'i-demo0016', since: iso(nowMs() - 2 * 3_600_000), confidence: 'MEDIUM',
      evidence: [{ kind: 'METRIC', label: 'Memory 84%', deepLink: '/xampulse/hosts/i-demo0016' }] },
  ];
  return {
    demo: true, state: 'CONNECTED', lastDataAt: iso(nowMs() - 20_000), healthScore: 74,
    kpis: { hostsReporting: HOSTS.length, hostsTotal: HOSTS.length, errorsPerMin: 3.4, ingestBytes24h: 1.8e9, openIncidents: 1, coveragePct: 100 },
    narrative: [`Your fleet is mostly healthy, but 1 of ${HOSTS.length} hosts needs attention now.`, 'demo-api-2 ran out of memory after the 14:02 deploy; three more hosts show early warning signs.'],
    attention, tiles: rows.map((r) => ({ accountId: r.accountId, instanceId: r.instanceId, name: r.name, health: r.health, score: r.score, cpuPct: r.cpuPct, memPct: r.memPct })),
  };
}

/**
 * Infrastructure for the demo account, in the shape the real API returns: the six demo hosts monitored, plus what an
 * estate usually has besides (an instance without the agent, a stopped one, one whose agent went quiet, a database,
 * a load balancer, volumes) so every visibility state appears. Marked as demo by the i-demo ids.
 */
function infrastructure(): XpInfrastructure {
  const now = nowMs();
  const k = (type: string, id: string) => `${ACCOUNT_ID}:${type}:${id}`;
  const vpc = k('VPC', 'vpc-demo1');
  const base = { accountId: ACCOUNT_ID, awsAccountId: '000000000000', region: 'us-east-1', discoveredAt: iso(now - 30 * 86_400_000), source: 'AWS_INVENTORY' as const };
  const meta = 'AWS metadata (type, state, network, tags)';
  const resources: XpInfraResource[] = [
    { ...base, key: vpc, resourceId: 'vpc-demo1', name: 'demo-prod', resourceType: 'VPC', entity: 'INFRASTRUCTURE', awsState: 'available', visibility: 'DISCOVERED',
      telemetryAvailable: false, telemetry: [meta], missing: ['Telemetry (XamPulse has no source for this resource type)'], why: 'Found in the AWS inventory; XamPulse collects no telemetry for this resource type yet.' },
  ];
  const relations: XpInfraRelation[] = [];
  const zones = ['us-east-1a', 'us-east-1b', 'us-east-1c'];
  const procs: XpInfraProcess[] = [];
  HOSTS.slice(0, INFRA_HOSTS).forEach((h, i) => {
    const row = hostRow(h, i);
    const key = k('EC2_INSTANCE', h.id);
    processes(h.id).slice(0, 8).forEach((p) => procs.push({ key: k('PROCESS', `${h.id}/${p.name}${p.container ?? p.unit ? ` in ${p.container ?? p.unit}` : ''}`), hostKey: key, accountId: ACCOUNT_ID, instanceId: h.id, name: p.name,
      user: p.user, count: p.name === 'java' || p.name === 'nginx' ? 4 : 1, cpuPct: p.cpuPct, memPct: p.memPct, lastSeen: iso(now - 30_000), container: p.container, unit: p.unit }));
    resources.push({ ...base, availabilityZone: zones[i % 3], key, resourceId: h.id, name: h.name, resourceType: 'EC2_INSTANCE', entity: 'INFRASTRUCTURE', awsState: 'running', visibility: 'MONITORED',
      agentStatus: 'CONNECTED', health: row.health, cpuPct: row.cpuPct ?? undefined, memPct: row.memPct ?? undefined, lastSeen: iso(now - 20_000), telemetryAvailable: true,
      telemetry: [meta, 'Host metrics (CPU, memory, disk, network)', 'Pressure and OS limits (Throttle Radar)', 'Logs', 'Processes'], missing: [],
      why: 'The XamPulse agent is reporting.', parentKey: vpc, instanceType: h.type, vpcId: 'vpc-demo1', tags: { Environment: 'production', ...(h.name.startsWith('demo-web') ? { 'aws:autoscaling:groupName': 'demo-web-asg' } : {}) },
      ssmOnline: true, source: 'AWS_INVENTORY' });
    relations.push({ from: vpc, to: key, kind: 'contains', source: 'AWS_METADATA', evidence: `The AWS inventory lists ${h.id} in vpc-demo1.` });
    const vol = k('EBS_VOLUME', `vol-demo${i}`);
    resources.push({ ...base, key: vol, resourceId: `vol-demo${i}`, name: `vol-demo${i}`, resourceType: 'EBS_VOLUME', entity: 'INFRASTRUCTURE', awsState: 'in-use', visibility: 'DISCOVERED',
      telemetryAvailable: false, telemetry: [meta], missing: ['Volume metrics (the attached host\'s disk metrics cover its I/O when that host is monitored)'],
      why: 'Found in the AWS inventory; XamPulse collects no telemetry for this resource type yet.', instanceType: 'gp3', details: { Size: '100 GiB', 'Attached to': h.id } });
    relations.push({ from: key, to: vol, kind: 'attached volume', source: 'AWS_METADATA', evidence: `The AWS inventory lists the volume attached to ${h.id}.` });
  });
  const ec2 = (id: string, name: string, awsState: string, visibility: XpInfraResource['visibility'], agentStatus: string, why: string, ssmOnline: boolean, lastSeen?: string): XpInfraResource => ({
    ...base, availabilityZone: zones[Number(id.slice(-1)) % 3], key: k('EC2_INSTANCE', id), resourceId: id, name, resourceType: 'EC2_INSTANCE', entity: 'INFRASTRUCTURE', awsState, visibility, agentStatus, lastSeen,
    telemetryAvailable: false, telemetry: [meta], missing: ['Host metrics (CPU, memory, disk, network)', 'Processes', 'Containers', 'Logs'], why,
    parentKey: vpc, instanceType: 't3.medium', vpcId: 'vpc-demo1', tags: { Environment: 'production' }, ssmOnline });
  resources.push(
    ec2('i-demo0007', 'demo-etl-1', 'running', 'DISCOVERED', 'NOT_INSTALLED', 'Found in the AWS inventory; no XamPulse agent is installed.', true),
    ec2('i-demo0008', 'demo-legacy-1', 'running', 'DISCOVERED', 'NOT_INSTALLED', 'Found in the AWS inventory; no XamPulse agent is installed.', false),
    ec2('i-demo0009', 'demo-batch-1', 'stopped', 'OFFLINE', 'NOT_INSTALLED', 'AWS reports the instance stopped.', false),
    ec2('i-demo0010', 'demo-api-3', 'running', 'STALE', 'STALE', 'The agent stopped reporting; last telemetry 3 hours ago.', true, iso(now - 3 * 3_600_000)),
  );
  ['i-demo0007', 'i-demo0008', 'i-demo0009', 'i-demo0010'].forEach((id) => relations.push({ from: vpc, to: k('EC2_INSTANCE', id), kind: 'contains', source: 'AWS_METADATA', evidence: `The AWS inventory lists ${id} in vpc-demo1.` }));
  const db = k('RDS_INSTANCE', 'demo-orders-db');
  const alb = k('LOAD_BALANCER', 'demo-web-alb');
  resources.push(
    { ...base, key: db, resourceId: 'demo-orders-db', name: 'demo-orders-db', resourceType: 'RDS_INSTANCE', entity: 'INFRASTRUCTURE', awsState: 'available', visibility: 'DISCOVERED',
      telemetryAvailable: false, telemetry: [meta], missing: ['Database metrics (not connected: XamPulse reads no CloudWatch data for this type yet)'],
      why: 'Found in the AWS inventory; XamPulse collects no telemetry for this resource type yet.', parentKey: vpc, instanceType: 'db.r6g.large', vpcId: 'vpc-demo1', details: { Engine: 'postgres' } },
    { ...base, key: alb, resourceId: 'demo-web-alb', name: 'demo-web-alb', resourceType: 'LOAD_BALANCER', entity: 'INFRASTRUCTURE', awsState: 'active', visibility: 'DISCOVERED',
      telemetryAvailable: false, telemetry: [meta], missing: ['Request, latency and error metrics (not connected yet)'],
      why: 'Found in the AWS inventory; XamPulse collects no telemetry for this resource type yet.', parentKey: vpc, vpcId: 'vpc-demo1' },
  );
  relations.push({ from: vpc, to: db, kind: 'contains', source: 'AWS_METADATA', evidence: 'The AWS inventory lists demo-orders-db in vpc-demo1.' },
    { from: vpc, to: alb, kind: 'contains', source: 'AWS_METADATA', evidence: 'The AWS inventory lists demo-web-alb in vpc-demo1.' });
  [['i-demo0004', 'api', 'demo/api:2.14.0'], ['i-demo0005', 'api', 'demo/api:2.14.0'], ['i-demo0001', 'nginx', 'nginx:1.27']].forEach(([host, name, image]) => {
    const hostKey = k('EC2_INSTANCE', host);
    const ckey = k('CONTAINER', `${host}/${name}`);
    const hostZone = resources.find((r) => r.key === hostKey)?.availabilityZone;
    resources.push({ ...base, availabilityZone: hostZone, source: 'AGENT', key: ckey, resourceId: `${name}-${host}`, name, resourceType: 'CONTAINER', entity: 'CONTAINER', awsState: 'running', visibility: 'MONITORED',
      lastSeen: iso(now - 15_000), telemetryAvailable: true, telemetry: ['Container CPU and memory', 'Restarts', 'Container logs'], missing: [], why: "The host's agent reports this container.",
      parentKey: hostKey, details: { Image: image } });
    relations.push({ from: hostKey, to: ckey, kind: 'runs container', source: 'AGENT', evidence: `Reported by the XamPulse agent on ${host} (Docker).` });
    if (image.startsWith('nginx')) {
      const skey = k('SERVICE', `${host}/nginx/${name}`);
      resources.push({ ...base, source: 'AGENT', key: skey, resourceId: skey, name: 'nginx', resourceType: 'SERVICE', entity: 'SERVICE', visibility: 'MONITORED', telemetryAvailable: true,
        telemetry: ['Host and container metrics of where it runs', 'Logs'], missing: ['Application metrics (requests, latency, errors)'],
        why: `nginx detected: container ${name} runs image ${image}.`, parentKey: hostKey, details: { Software: 'nginx', Kind: 'web' } });
      relations.push({ from: ckey, to: skey, kind: 'runs', source: 'AGENT', evidence: `Container image ${image}.` });
    }
  });
  // Connections the demo agents "saw": web tier to api tier, api tier to the database, the load balancer to the web
  // tier, one call out to the internet, and an idle connection to an address nothing names.
  const host = (id: string) => k('EC2_INSTANCE', id);
  const nameOf = (key: string) => resources.find((r) => r.key === key)?.name ?? key;
  const conn = (clientKey: string | undefined, clientProcess: string | undefined, clientLabel: string, serverKey: string | undefined, serverProcess: string | undefined,
    serverLabel: string, port: number, count: number, ago = 30_000): XpInfraConnection => ({
    clientKey, clientProcess, clientLabel, serverKey, serverProcess, serverLabel, port, count, lastSeen: iso(now - ago), active: ago < 15 * 60_000,
    evidence: `Seen by the agent on ${clientKey ? nameOf(clientKey) : serverLabel}: ${count} connection${count === 1 ? '' : 's'} on port ${port}.` });
  const peer = k('PEER', '10.20.0.15');
  resources.push({ ...base, source: 'AGENT', key: peer, resourceId: '10.20.0.15', name: '10.20.0.15', resourceType: 'PEER', entity: 'DEPENDENCY', visibility: 'OBSERVED',
    telemetryAvailable: false, telemetry: ['Connections seen by agents'], missing: ['Everything else: XamPulse does not know what this address is'],
    why: "Seen as a peer of monitored hosts; the address is not in this account's AWS inventory or network interfaces (another account, a peered network or on-premises).", details: { Address: '10.20.0.15' } });
  const connections: XpInfraConnection[] = [
    { ...conn(alb, undefined, 'demo-web-alb', host('i-demo0001'), 'nginx', 'demo-web-1', 80, 40), serverContainer: 'nginx' },
    conn(alb, undefined, 'demo-web-alb', host('i-demo0002'), 'nginx', 'demo-web-2', 80, 38),
    { ...conn(host('i-demo0001'), 'nginx', 'demo-web-1', host('i-demo0004'), 'java', 'demo-api-1', 8080, 12), clientContainer: 'nginx', serverContainer: 'api' },
    { ...conn(host('i-demo0002'), 'nginx', 'demo-web-2', host('i-demo0005'), 'java', 'demo-api-2', 8080, 9), serverContainer: 'api' },
    { ...conn(host('i-demo0004'), 'java', 'demo-api-1', db, undefined, 'demo-orders-db', 5432, 20), clientContainer: 'api' },
    { ...conn(host('i-demo0005'), 'java', 'demo-api-2', db, undefined, 'demo-orders-db', 5432, 18), clientContainer: 'api' },
    { ...conn(host('i-demo0004'), 'java', 'demo-api-1', undefined, undefined, 'Internet', 443, 3), clientContainer: 'api' },
    { ...conn(host('i-demo0005'), 'java', 'demo-api-2', peer, undefined, '10.20.0.15', 22, 1, 6 * 3_600_000), clientContainer: 'api' },
  ];
  connections.filter((c) => c.clientKey && c.serverKey && c.clientKey !== c.serverKey).forEach((c) => {
    if (!relations.some((r) => r.from === c.clientKey && r.to === c.serverKey && r.kind === `connects to :${c.port}`)) {
      relations.push({ from: c.clientKey!, to: c.serverKey!, kind: `connects to :${c.port}`, source: 'OBSERVED_TRAFFIC', evidence: c.evidence });
    }
  });
  resources.forEach((r, i) => {
    if (r.key === db || r.key === alb) {
      resources[i] = { ...r, visibility: 'OBSERVED', telemetry: [...r.telemetry, 'Connections seen by agents'],
        why: r.key === db ? 'Seen as a dependency: java on demo-api-1 connects to it on port 5432; java on demo-api-2 connects to it on port 5432.'
          : 'Seen as a dependency: it connects to nginx on demo-web-1 on port 80; it connects to nginx on demo-web-2 on port 80.' };
    }
  });
  const count = (type: string, v: XpInfraResource['visibility']) => resources.filter((r) => r.resourceType === type && r.visibility === v).length;
  const ec2Total = resources.filter((r) => r.resourceType === 'EC2_INSTANCE').length;
  const cat = (category: string, label: string, types: string[], extra: Partial<XpInfrastructure['coverage'][number]> = {}) => {
    const list = resources.filter((r) => types.includes(r.resourceType));
    const n = (v: XpInfraResource['visibility']) => list.filter((r) => r.visibility === v).length;
    return { category, label, total: list.length, monitored: n('MONITORED'), observed: n('OBSERVED'), discovered: n('DISCOVERED'), stale: n('STALE'), offline: n('OFFLINE'), unknown: n('UNKNOWN'), ...extra };
  };
  return {
    asOf: iso(now), inventoryAsOf: { [ACCOUNT_ID]: iso(now - 40 * 60_000) },
    coverage: [
      cat('EC2', 'EC2 instances', ['EC2_INSTANCE'], { coveragePct: Math.round((1000 * count('EC2_INSTANCE', 'MONITORED')) / ec2Total) / 10, running: ec2Total - 1,
        runningCoveragePct: Math.round((1000 * count('EC2_INSTANCE', 'MONITORED')) / (ec2Total - 1)) / 10 }),
      cat('CONTAINERS', 'Containers', ['CONTAINER'], { note: 'Counted only on hosts with the agent; containers on other hosts are not seen.' }),
      cat('SERVICES', 'Detected services', ['SERVICE'], { note: 'Software found on monitored hosts from container images and listening ports.' }),
      cat('DATABASES', 'Managed databases and caches', ['RDS_INSTANCE'], { note: 'From AWS. Seen in traffic once an agent reports a connection to one.' }),
      cat('LOAD_BALANCING', 'Load balancers and target groups', ['LOAD_BALANCER'], { note: 'From AWS. Seen in traffic once one calls a monitored host.' }),
      cat('STORAGE', 'EBS volumes', ['EBS_VOLUME'], { note: 'From AWS; XamPulse collects no telemetry for these yet.' }),
      cat('NETWORK', 'Networks (VPCs, subnets, gateways)', ['VPC'], { note: 'From AWS; XamPulse collects no telemetry for these yet.' }),
    ],
    agents: { reporting: INFRA_HOSTS, stale: 1, pending: 0, removed: 0 },
    resources, relations, processes: procs, connections,
    problems: incidents().flatMap((inc) => inc.instanceIds.map((id) => ({ resourceKey: k('EC2_INSTANCE', id), incidentId: inc.id, title: inc.title, severity: inc.severity, state: inc.state, openedAt: inc.openedAt }))),
    observation: { available: true, note: `Connections reported by ${INFRA_HOSTS} monitored hosts in the last 72 hours. Hosts on agents older than 1.4.0 report none.` },
  };
}

/** Only insight kinds the backend produces for real accounts: no RIGHTSIZING until a job creates it from measured use. */
function insights(): XpInsight[] {
  return [
    { id: 'i1', kind: 'WHAT_CHANGED', severity: 'HIGH', title: 'Error rate tripled after the api v2.14.0 deploy', body: 'Errors went from 1.1 to 3.4 per minute within 10 minutes of the deploy on demo-api-1 and demo-api-2.', accountId: ACCOUNT_ID, evidence: [{ kind: 'EVENT', label: 'Deploy api v2.14.0', deepLink: '/xampulse/logs?q=severity%3Aerror&range=6h' }], confidence: 'HIGH', asOf: iso(nowMs()) },
    { id: 'i2', kind: 'NEW_PATTERN', severity: 'MEDIUM', title: 'New log pattern: OutOfMemoryError', body: 'Seen 38 times on demo-api-2 since 25 minutes ago. It did not appear in the previous 7 days.', accountId: ACCOUNT_ID, instanceId: 'i-demo0005', evidence: [{ kind: 'LOG', label: 'Open pattern', deepLink: '/xampulse/logs?q=OutOfMemoryError&range=1h' }], confidence: 'HIGH', asOf: iso(nowMs()) },
    { id: 'i4', kind: 'COST', severity: 'INFO', title: 'nginx access logs are 61% of your log volume', body: 'Health-check requests (GET /healthz) make up 40% of those lines. You can drop them at the source.', accountId: ACCOUNT_ID, evidence: [], confidence: 'HIGH', asOf: iso(nowMs()) },
  ];
}

function forecasts(): XpForecast[] {
  return [{ accountId: ACCOUNT_ID, instanceId: 'i-demo0006', resource: '/var', metric: 'system.filesystem.utilization', daysToFull: 6, intervalDays: [4, 9], r2: 0.94, message: 'Disk /var full in 6 days (4 to 9)' }];
}

function usage(): XpUsage {
  const days: XpUsage['byDay'] = [];
  const r = rng(3);
  for (let d = 6; d >= 0; d -= 1) {
    const day = new Date(nowMs() - d * 86_400_000).toISOString().slice(0, 10);
    days.push({ day, signal: 'LOGS', bytesIn: Math.round(1.1e9 + r() * 4e8), bytesStored: Math.round(2.3e8 + r() * 5e7) });
    days.push({ day, signal: 'METRICS', bytesIn: Math.round(2.5e8 + r() * 4e7), bytesStored: Math.round(5e7 + r() * 1e7) });
  }
  return { range: '7d', byDay: days, bySource: [{ source: 'nginx', bytes: 6.1e9, pct: 61 }, { source: 'app', bytes: 2.4e9, pct: 24 }, { source: 'syslog', bytes: 1.0e9, pct: 10 }, { source: 'auth', bytes: 5e8, pct: 5 }], hotBytes: 3.2e9, archiveBytes: 18e9, projectedMonthlyCustomerAwsUsd: 6.4, quotaGbPerDay: 10 };
}

// ---- setup ----
const CANDIDATES: XpInstanceCandidate[] = HOSTS.map((h) => ({ instanceId: h.id, name: h.name, region: 'us-east-1', platform: 'LINUX', state: 'running', tags: { env: 'demo' }, ssmManaged: true, inScope: true, collectionLevel: 'T1',
  agent: { version: '1.0.0', lastSeenAt: iso(nowMs() - 20_000), status: 'ACTIVE', install: { release: '1.0.0', result: 'ok', at: iso(nowMs() - 600_000) },
    // One older server (the database, by id: the fleet grows) shows why tracing does not run everywhere.
    tracing: h.id === 'i-demo0006' ? { state: 'unsupported', reason: 'kernel 4.14.336 has no BTF; tracing needs 5.8 or later' } : { state: 'running' } } }));
// A server outside the plan, with no agent: the collection level cannot be set for it.
CANDIDATES.push({ instanceId: 'i-demo0009', name: 'demo-batch-1', region: 'us-east-1', platform: 'LINUX', state: 'stopped', tags: { env: 'demo' }, ssmManaged: true, inScope: false, collectionLevel: 'T1', agent: { status: 'NONE' } });

let demoAppTracing = true;
let demoTraceHeaders = false;

function setupOverview(): XpSetupOverview {
  return {
    state: 'CONNECTED', demo: true, homeRegion: 'us-east-1', bucket: { name: 'demo-xampulse-archive', region: 'us-east-1', mode: 'CREATE' },
    archive: { state: 'OK', failures: 0, watermark: iso(nowMs() - 5 * MIN) },
    regions: [{ region: 'us-east-1', candidateInstances: HOSTS.length, stackState: 'OK', targetMode: 'ALL_MANAGED', covered: HOSTS.length, reporting: HOSTS.length, configured: true, targetInstanceIds: [], pendingTargetChange: false, targetRevision: 'demo-target-revision' }],
    instances: { total: HOSTS.length, ssmManaged: HOSTS.length, inScope: HOSTS.length, enrolled: HOSTS.length, reporting: HOSTS.length, notCovered: 0 }, coveragePct: 100, lastDataAt: iso(nowMs() - 20_000),
    appTracing: demoAppTracing,
    traceHeaders: demoTraceHeaders,
  };
}

const BUCKETS: XpBucketCandidate[] = [
  { name: 'demo-xampulse-archive', region: 'us-east-1', encryption: 'SSE_KMS', versioning: true, publicAccessBlocked: true, lifecycleHasXamPulseRule: true, recommended: true, issues: [] },
  { name: 'demo-app-assets', region: 'us-east-1', encryption: 'SSE_S3', versioning: false, publicAccessBlocked: true, lifecycleHasXamPulseRule: false, recommended: false, issues: [{ code: 'NO_VERSIONING', level: 'WARN', message: 'Versioning is off. Archived logs could be overwritten.' }] },
  { name: 'xamops-cur-111122223333', region: 'us-east-1', encryption: 'SSE_S3', versioning: true, publicAccessBlocked: true, lifecycleHasXamPulseRule: false, recommended: false, issues: [{ code: 'CUR_BUCKET', level: 'WARN', message: 'This bucket holds cost reports. Use a separate bucket for logs.' }] },
  { name: 'demo-public-site', region: 'us-west-2', encryption: 'NONE', versioning: false, publicAccessBlocked: false, lifecycleHasXamPulseRule: false, recommended: false, issues: [{ code: 'PUBLIC', level: 'BLOCK', message: 'Public access is not blocked. XamPulse will not write logs here.' }] },
];

const TRUST: XpTrustPanel = {
  collected: ['System metrics: CPU, memory, disk, network, processes', 'Log lines from the paths you choose', 'Docker container metrics and logs if enabled', 'Requests between programs, traced with eBPF: method, route, status code, duration and SQL statement text'],
  neverCollected: ['File contents outside chosen log paths', 'Environment variables and secrets', 'Request and response bodies', 'Database contents', 'Your AWS credentials'],
  redaction: [{ rule: 'Bearer tokens', example: 'Authorization: Bearer ****' }, { rule: 'AWS access keys', example: 'AKIA************' }, { rule: 'Card numbers', example: '**** **** **** 4242' }],
  where: { hotRegion: 'us-east-1', hotDays: 14, archiveBucket: 'demo-xampulse-archive', archiveRegion: 'us-east-1', kms: 'AWS managed key' },
  access: ['Only members of your organisation can read this data', 'XamOps staff cannot read your logs'], controls: ['Disconnect at any time', 'Optional purge of hot data on disconnect'],
  permissionsDiff: { archiveRole: ['s3:PutObject on your archive bucket prefix', 's3:ListBucket on your archive bucket'], connectionRoleNote: 'The connection role gains read-only discovery of S3 buckets and SSM-managed instances.', connectionRoleGrants: ['s3:ListAllMyBuckets', 'ssm:DescribeInstanceInformation'], noRunCommand: 'XamPulse never runs commands on your instances after install.' },
  templateSha256: 'demo-0000000000000000000000000000000000000000000000000000000000000000',
};

const CHANGE_TOKENS: XpChangeToken[] = [{ id: 1, accountId: ACCOUNT_ID, name: 'DEMO GitHub Actions', prefix: 'demo1a2b', createdAt: iso(nowMs() - 6 * 86_400_000), createdBy: 'demo@xamops.example', lastUsedAt: iso(nowMs() - 2 * 3_600_000) }];
const CHANNELS: XpChannel[] = [{ id: 1, accountId: ACCOUNT_ID, kind: 'SLACK', name: 'DEMO #ops-alerts', configured: true, summary: 'hooks.slack.com/\u2026/\u2022\u2022\u2022\u2022' }];
CHANNELS.push({ id: 2, accountId: ACCOUNT_ID, kind: 'EMAIL', name: 'DEMO alert emails', configured: true, summary: 'o\u2022\u2022\u2022@example.com' });
const SOURCES: XpLogSource[] = [
  { id: 1, kind: 'SYSTEM', paths: ['/var/log/syslog', '/var/log/auth.log'], enabled: true },
  { id: 2, kind: 'CUSTOM', paths: ['/var/log/nginx/*.log'], parser: 'nginx', enabled: true },
];

const SILENCES: XpSilence[] = [];

const delay = (ms: number): Promise<void> => new Promise((res) => setTimeout(res, ms));
const notFound = (): XpApiError => new XpApiError('XP_NOT_FOUND', 'Not found in demo data.', 404, 'demo');
type DemoScenario = 'populated' | 'loading' | 'empty' | 'partial' | 'error' | 'setup-required';
function demoScenario(): DemoScenario {
  try {
    const value = window.localStorage.getItem('xp:demo:scenario');
    return value === 'loading' || value === 'empty' || value === 'partial' || value === 'error' || value === 'setup-required' ? value : 'populated';
  } catch {
    return 'populated';
  }
}

/** Routes an XpApi call to generated demo data. */
export async function demoRequest<T>(method: string, path: string, query?: Record<string, unknown>, body?: unknown): Promise<T> {
  const scenario = demoScenario();
  const gateCall = path === '/status' || path === '/accounts';
  await delay(scenario === 'loading' && !gateCall ? 8_000 : 140);
  const key = `${method} ${path}`;
  const q = query ?? {};
  const b = (body ?? {}) as Record<string, unknown>;

  if (scenario === 'error' && !gateCall) {
    throw new XpApiError('XP_STORE_UNAVAILABLE', 'Demo scenario: telemetry store unavailable.', 503, 'demo-error');
  }
  if (key === 'GET /status') return { enabled: true, demoAvailable: true } as T;
  if (key === 'GET /accounts') {
    const state = scenario === 'setup-required' ? 'NOT_SET_UP' : scenario === 'partial' ? 'DEGRADED' : 'CONNECTED';
    return [{ cloudAccountId: ACCOUNT_ID, awsAccountId: '111122223333', name: 'DEMO Production', state, demo: true }] as XpAccountRef[] as T;
  }
  if (scenario === 'setup-required' && key === 'GET /accounts/1/setup') {
    return { state: 'NOT_SET_UP', demo: true, homeRegion: 'us-east-1', regions: [], instances: { total: 6, ssmManaged: 5, inScope: 0, enrolled: 0, reporting: 0, notCovered: 6 }, coveragePct: 0, lastDataAt: null, archive: { state: 'OFF', failures: 0 } } as T;
  }
  if (scenario === 'empty') {
    if (key === 'GET /overview') return { demo: true, state: 'CONNECTED', lastDataAt: null, healthScore: null, kpis: { hostsReporting: 0, hostsTotal: 0, errorsPerMin: 0, ingestBytes24h: 0, openIncidents: 0, coveragePct: 0 }, narrative: [], attention: [], tiles: [] } as T;
    if (key === 'GET /alerts/incidents') return { items: [], page: Math.max(0, Number(q.page ?? 0)), size: Math.max(1, Math.min(Number(q.size ?? 10), 10)), total: 0 } as T;
    if (key === 'GET /hosts' || key === 'GET /containers' || key === 'GET /audit') return { items: [], page: Number(q.page ?? 0), size: Number(q.size ?? 50), total: 0 } as T;
    if (key === 'GET /hosts/disk-space') return diskFleet([]) as T;
    if (key === 'POST /logs/search') return { rows: [], scanned: { rows: 0, bytes: 0 }, tookMs: 1, truncated: false, parsed: { normalised: String(b.query ?? '') } } as T;
    if (key === 'POST /logs/histogram') return { bucketSec: 60, buckets: [] } as T;
    if (key === 'POST /logs/facets') return { approx: false, facets: [] } as T;
    if (key === 'POST /logs/patterns') return { patterns: [] } as T;
    if (key === 'GET /events' || key === 'GET /changes/feed') return [] as T;
    if (key === 'GET /insights/feed' || key === 'GET /insights/forecasts' || key === 'GET /alerts/rules' || key === 'GET /alerts/silences') return [] as T;
    if (key === 'POST /metrics/query') return { stepSec: 60, series: [], tookMs: 1 } as T;
  }
  if (scenario === 'partial' && key === 'GET /overview') {
    const value = overview();
    return { ...value, state: 'DEGRADED', lastDataAt: iso(nowMs() - 45 * MIN), healthScore: null, kpis: { ...value.kpis, hostsReporting: 3, coveragePct: 50 }, tiles: value.tiles.map((tile, index) => index < 3 ? tile : { ...tile, health: 'NO_DATA', score: null, cpuPct: null, memPct: null }) } as T;
  }
  if (scenario === 'partial' && key === 'GET /accounts/1/setup') {
    const value = setupOverview();
    return { ...value, state: 'DEGRADED', lastDataAt: iso(nowMs() - 45 * MIN), archive: { state: 'FAILING', failures: 3, lastError: 'S3Exception', watermark: iso(nowMs() - 2 * 3_600_000) }, instances: { ...value.instances, reporting: 3, notCovered: 3 }, coveragePct: 50 } as T;
  }

  const container = /^GET \/containers\/([^/]+)\/([^/]+)\/(summary|connections|processes|memory|disk|requests)$/.exec(key);
  if (container) {
    const [cid, cname] = [decodeURIComponent(container[1]), decodeURIComponent(container[2])];
    const [from, to] = [Date.parse(String(q.from)), Date.parse(String(q.to))];
    if (container[3] === 'summary') return containerSummary(cid, cname, from, to) as T;
    containerSummary(cid, cname, Number.isFinite(from) ? from : nowMs() - 3_600_000, Number.isFinite(to) ? to : nowMs()); // 404 for a container the demo has not
    if (container[3] === 'connections') return connectionsFor(cid, cname) as T;
    if (container[3] === 'processes') return containerProcessesFor(cid, cname, from, to) as T;
    if (container[3] === 'disk') return containerDiskFor(cid, cname, from, to) as T;
    if (container[3] === 'requests') return containerRequestsFor(cid, cname, from, to) as T;
    return containerMemoryFor(cid, cname, from, to) as T;
  }
  if (key === 'GET /runbooks') return { enabled: true, runbooks: DEMO_RUNBOOKS } as T;
  if (key === 'GET /alerts/predefined') return demoPredefined() as T;
  if (key === 'GET /alerts/predefined/application') return demoApplication() as T;
  if (key === 'GET /alerts/predefined/security') return demoSecurity() as T;
  if (key === 'GET /alerts/recipients') return DEMO_RECIPIENTS as T;
  const predefinedKey = /^(PUT|DELETE) \/alerts\/predefined\/([^/]+)$/.exec(key);
  if (predefinedKey) {
    const k = decodeURIComponent(predefinedKey[2]);
    const security = SECURITY.find((d) => d[0] === k);
    const app = APPLICATION.find((d) => d[0] === k) ?? security;
    const def: PredefinedDef | undefined = PREDEFINED.find((d) => d[0] === k) ?? (app ? [app[0], app[1], app[2], null, app[3], () => app[5]] : undefined);
    if (!def) throw notFound();
    if (predefinedKey[1] === 'DELETE') {
      delete predefinedSettings[k];
    } else {
      const change = b as { enabled?: boolean; email?: boolean; threshold?: number; emailRecipients?: XpEmailRecipients };
      const t = def[3];
      if (change.threshold != null && (!t || change.threshold < t[2] || change.threshold > t[3])) {
        throw new XpApiError('XP_INVALID_REQUEST', t ? `${def[1]}: the threshold must be between ${t[2]} and ${t[3]} ${t[0]}.` : `${def[1]} has no threshold to set.`, 400, 'demo');
      }
      const cur = predefinedSettings[k] ?? {};
      predefinedSettings[k] = { ...cur, ...(change.enabled != null ? { enabled: change.enabled } : {}), ...(change.email != null ? { email: change.email } : {}),
        ...(change.threshold != null ? { threshold: change.threshold === t?.[1] ? undefined : change.threshold } : {}),
        ...(change.emailRecipients != null ? { emailRecipients: change.emailRecipients.userIds.length + change.emailRecipients.emails.length > 0 ? change.emailRecipients : undefined } : {}) };
    }
    return (security ? demoSecurity() : app ? demoApplication() : demoPredefined()).find((a) => a.key === k) as T;
  }
  // The hosts an APM read is narrowed to, as the page sends them (comma-separated; none: every host).
  const apmHostsPicked = String(q.instanceIds ?? '').split(',').filter(Boolean);
  const apmOneHost = apmHostsPicked.length === 1 ? apmHostsPicked[0] : undefined;
  if (key === 'GET /apm/services') {
    return apmOverview(Date.parse(String(q.from)), Date.parse(String(q.to)), apmHostsPicked, (id) => HOSTS.find((h) => h.id === id)?.name ?? id) as T;
  }
  if (key === 'GET /apm/hosts') return apmHosts(Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
  if (key === 'GET /apm/peer-calls') {
    return apmPeerCalls(String(q.peer ?? '').split(',').filter(Boolean), Date.parse(String(q.from)), Date.parse(String(q.to)), q.caller ? String(q.caller) : undefined) as T;
  }
  if (key === 'GET /apm/aws-calls') {
    return apmAwsCalls(String(q.service), Date.parse(String(q.from)), Date.parse(String(q.to)), q.caller ? String(q.caller) : undefined) as T;
  }
  if (key === 'GET /apm/service-calls') {
    return apmServiceCalls(String(q.caller), String(q.callee), Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
  }
  if (key === 'GET /apm/traces') {
    return apmTraces(Date.parse(String(q.from)), Date.parse(String(q.to)), { service: q.service ? String(q.service) : undefined, operation: q.operation ? String(q.operation) : undefined,
      errors: String(q.errors) === 'true', minMs: q.minMs ? Number(q.minMs) : undefined, sort: q.sort ? String(q.sort) : undefined, limit: q.limit ? Number(q.limit) : undefined }) as T;
  }
  const apmOp = /^GET \/apm\/services\/([^/]+)\/operation$/.exec(key);
  if (apmOp) {
    const d = apmOperation(decodeURIComponent(apmOp[1]), String(q.kind ?? ''), String(q.name ?? ''), Date.parse(String(q.from)), Date.parse(String(q.to)),
      apmOneHost, q.dbSystem ? String(q.dbSystem) : undefined, q.peer ? String(q.peer) : undefined);
    if (!d) throw notFound();
    return d as T;
  }
  const apmChanges = /^GET \/apm\/services\/([^/]+)\/changes$/.exec(key);
  if (apmChanges) {
    // As the server reads them: the service's hosts' own changes, and only its own container's, newest first, no effects.
    const places = apmServicePlaces(decodeURIComponent(apmChanges[1]));
    if (!places) return [] as T;
    return places.hosts.filter((h) => !apmHostsPicked.length || apmHostsPicked.includes(h))
      .flatMap((h) => changesFor(h, Date.parse(String(q.from)), Date.parse(String(q.to))))
      .filter((c) => !c.subject || c.subject === places.container)
      .map((c) => ({ ...c, verdict: undefined, effects: [] }))
      .sort((a, b) => Date.parse(b.ts) - Date.parse(a.ts)) as T;
  }
  const apmSvc = /^GET \/apm\/services\/([^/]+)$/.exec(key);
  if (apmSvc) {
    // On the hosts picked: one of the service's hosts reads as that host, all of them (or none picked) as every host.
    const svcName = decodeURIComponent(apmSvc[1]);
    const on = apmHostsPicked.length ? (apmServicePlaces(svcName)?.hosts ?? []).filter((h) => apmHostsPicked.includes(h)) : [];
    const d = apmService(svcName, Date.parse(String(q.from)), Date.parse(String(q.to)), on.length === 1 && (apmServicePlaces(svcName)?.hosts.length ?? 0) > 1 ? on[0]
      : apmHostsPicked.length && !on.length ? '-' : undefined);
    if (!d) throw notFound();
    return d as T;
  }
  const apmTr = /^GET \/apm\/traces\/([^/]+)$/.exec(key);
  if (apmTr) {
    const t = apmTrace(decodeURIComponent(apmTr[1]), q.at ? Date.parse(String(q.at)) : undefined);
    if (!t) throw notFound();
    return t as T;
  }
  const rbRun = /^POST \/hosts\/([^/]+)\/runbooks\/([a-z]+)$/.exec(key);
  if (rbRun) {
    const commandId = `0de0${String(DEMO_COMMANDS.size).padStart(4, '0')}-0000-4000-8000-${Date.now().toString(16).padStart(12, '0').slice(-12)}`;
    DEMO_COMMANDS.set(commandId, { runbook: rbRun[2], id: decodeURIComponent(rbRun[1]), polls: 0 });
    return { commandId, runbook: rbRun[2] } as T;
  }
  const rbResult = /^GET \/hosts\/([^/]+)\/runbooks\/commands\/([^/]+)$/.exec(key);
  if (rbResult) {
    const c = DEMO_COMMANDS.get(decodeURIComponent(rbResult[2]));
    if (!c) throw notFound();
    c.polls += 1;
    return (c.polls < 2 ? { commandId: rbResult[2], runbook: c.runbook, status: 'IN_PROGRESS', output: '', error: '', truncated: false }
      : { commandId: rbResult[2], runbook: c.runbook, status: 'SUCCESS', output: runbookOutput(c.runbook, c.id), error: '', truncated: false }) as T;
  }
  const host = /^GET \/hosts\/([^/]+)\/(summary|processes|limits|jvm|memory-breakdown|disk-usage|disk-performance|network-health|connections|changes|investigate|explain|peers|exposure|cost|container-costs)$/.exec(key);
  if (host) {
    const id = decodeURIComponent(host[1]);
    if (!HOSTS.some((h) => h.id === id)) throw notFound();
    if (host[2] === 'investigate') return investigationFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'explain') return explainFor(id, Date.parse(String(q.from)), Date.parse(String(q.to)), q.signal === 'MEMORY' ? 'MEMORY' : 'CPU') as T;
    if (host[2] === 'peers') return peersFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'exposure') return exposureFor(id) as T;
    if (host[2] === 'cost') return costFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'container-costs') return containerCostsFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'limits') return limits(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'jvm') return jvmsFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'memory-breakdown') return memoryFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'disk-usage') return diskUsageFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'disk-performance') return diskPerfFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'network-health') return netHealthFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    if (host[2] === 'connections') return connectionsFor(id) as T;
    if (host[2] === 'changes') return changesFor(id, Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    return (host[2] === 'summary' ? hostSummary(id, Date.parse(String(q.from)), Date.parse(String(q.to)), q.compareOffsetSec ? Number(q.compareOffsetSec) : undefined) : processes(id)) as T;
  }
  const incidentDetail = /^GET \/alerts\/incidents\/(\d+)$/.exec(key);
  if (incidentDetail) {
    if (scenario === 'empty') throw notFound();
    const incident = incidents().find((item) => item.id === Number(incidentDetail[1]));
    if (!incident) throw notFound();
    return incident as T;
  }
  const inc = /^POST \/alerts\/incidents\/(\d+)\/(ack|unack|snooze|resolve|comment)$/.exec(key);
  if (inc) {
    const i = incidents()[0];
    const state = inc[2] === 'ack' ? 'ACKED' : inc[2] === 'unack' ? 'OPEN' : inc[2] === 'resolve' ? 'RESOLVED' : inc[2] === 'snooze' ? 'SNOOZED' : i.state;
    DEMO_INCIDENT = { ...i, state };
    return DEMO_INCIDENT as T;
  }
  if (/^(GET|PUT|POST|DELETE) \/accounts\/\d+\//.test(key)) {
    const sub = path.replace(/^\/accounts\/\d+/, '');
    if (sub === '/setup') return setupOverview() as T;
    if (method === 'POST' && sub === '/instances/add') {
      const requested = Array.isArray(b.instanceIds) ? [...new Set(b.instanceIds.filter((id): id is string => typeof id === 'string'))] : [];
      const retained = CANDIDATES.filter((candidate) => candidate.inScope).length;
      const already = requested.filter((id) => CANDIDATES.some((candidate) => candidate.instanceId === id && candidate.inScope)).length;
      const selectedNew = requested.length - already;
      // Demo transport is deliberately non-mutating: it reports the additive outcome without changing target or agent fixtures.
      return { retainedInScope: retained, selectedNew, alreadyInScope: already, inScopeAfterSave: retained + selectedNew, actions: [] } as T;
    }
    if (sub === '/instances') return { items: CANDIDATES, page: 0, size: 50, total: CANDIDATES.length } as T;
    if (sub === '/buckets') return BUCKETS as T;
    if (sub === '/sources') return SOURCES as T;
    if (sub === '/host-security') return { enabled: false } as T;
    if (sub === '/setup/trace-headers') {
      if (method === 'PUT' && typeof b.enabled === 'boolean') demoTraceHeaders = b.enabled;
      return { enabled: demoTraceHeaders } as T;
    }
    if (sub === '/setup/app-tracing') {
      if (method === 'PUT' && typeof b.enabled === 'boolean') demoAppTracing = b.enabled;
      return { enabled: demoAppTracing } as T;
    }
    if (sub === '/setup-plan') {
      const bk = (b.bucket ?? {}) as { name?: string; region?: string };
      return { planId: 'demo-plan', preview: { resources: ['S3 bucket (archive)', 'IAM role xampulse-archive', 'SSM association for the agent'], iamActions: ['s3:PutObject', 's3:ListBucket'], neverCollected: TRUST.neverCollected, customerCostEstimate: { s3Usd: 3.1, kmsUsd: 1.0, notes: ['Estimate for 10 GB per day. DEMO figure.'] }, connectionRoleGrants: TRUST.permissionsDiff.connectionRoleGrants, templateSha256: TRUST.templateSha256 ?? '', templateUrl: 'https://example.invalid/demo-template.yml' }, stacks: [{ region: bk.region ?? 'us-east-1', kind: 'GLOBAL', stackName: 'demo-xampulse', quickCreateUrl: 'https://example.invalid/demo-quick-create' }], warnings: ['DEMO: this link does not create anything.'] } as T;
    }
    if (sub === '/verify') {
      const checks: XpChecklistCheck[] = [{ id: 'stack', label: 'CloudFormation stack complete', state: 'OK' }, { id: 'bucket', label: 'Archive bucket writable', state: 'OK' }, { id: 'agents', label: 'Agents enrolled', state: 'OK' }, { id: 'data', label: 'First data received', state: 'OK' }];
      return { checks } as T;
    }
    if (sub === '/stack-status') return [{ region: 'us-east-1', kind: 'GLOBAL', stackName: 'demo-xampulse', status: 'CREATE_COMPLETE', events: [] }] as T;
    if (sub === '/disconnect') return { jobId: 'demo-job', stackDeletionLinks: [] } as T;
    if (sub.startsWith('/demo')) return { demo: true, hosts: HOSTS.length, message: 'Demo data is always on in demo mode.' } as T;
    const collection = /^\/instances\/([^/]+)\/collection$/.exec(sub);
    if (method === 'PUT' && collection) {
      const c = CANDIDATES.find((x) => x.instanceId === decodeURIComponent(collection[1]));
      const level = (body as { level?: XpInstanceCandidate['collectionLevel'] } | undefined)?.level;
      if (c && level) c.collectionLevel = level;
      return (c ?? CANDIDATES[0]) as T;
    }
    if (method === 'PUT') return (Array.isArray(body) ? body : CANDIDATES[0]) as T;
    const applyStack = /^\/regions\/([^/]+)\/stack\/apply$/.exec(sub);
    if (method === 'POST' && applyStack) {
      // Demo transport is non-mutating: nothing is sent to AWS.
      return { status: 'ALREADY_APPLIED', region: decodeURIComponent(applyStack[1]), stackName: 'demo-xampulse', changes: [], reason: 'DEMO: nothing is changed in AWS.' } as T;
    }
    if (sub.startsWith('/regions')) return { region: 'us-east-1', kind: 'REGIONAL', stackName: 'demo-xampulse-region', quickCreateUrl: 'https://example.invalid/demo-quick-create' } as T;
  }
  switch (key) {
    case 'GET /status': return { enabled: true, demoAvailable: true } as T;
    case 'GET /accounts': return [{ cloudAccountId: ACCOUNT_ID, awsAccountId: '111122223333', name: 'DEMO Production', state: 'CONNECTED', demo: true }] as XpAccountRef[] as T;
    case 'GET /overview': return overview() as T;
    case 'GET /hosts/disk-space': return diskFleet(HOSTS.map(hostRow)) as T;
    case 'GET /hosts': {
      const term = String(q.q ?? '').toLowerCase();
      const all = HOSTS.map(hostRow).filter((r) => !term || r.name.toLowerCase().includes(term) || r.instanceId.includes(term));
      const wanted = String(q.state ?? '').toUpperCase();
      const filteredRows = wanted ? all.filter((row) => row.health === wanted) : all;
      const page = Number(q.page ?? 0); const size = Number(q.size ?? 50);
      const items = filteredRows.slice(page * size, (page + 1) * size);
      return { items, page, size, total: filteredRows.length } as T;
    }
    case 'GET /infrastructure': return infrastructure() as T;
    case 'GET /containers': {
      const items: XpContainerRow[] = [
        { accountId: ACCOUNT_ID, instanceId: 'i-demo0004', containerId: 'c1a', name: 'api', image: 'demo/api:2.14.0', cpuPct: 31, memBytes: 1.2e9, memLimitBytes: 2.147e9, memLimitIsHost: false, restarts: 0, errors: 0, lastSeenAt: iso(nowMs() - 15_000) },
        { accountId: ACCOUNT_ID, instanceId: 'i-demo0005', containerId: 'c2b', name: 'api', image: 'demo/api:2.14.0', cpuPct: 148, memBytes: 3.9e9, memLimitBytes: 4.295e9, memLimitIsHost: false, restarts: 3, errors: 19, lastSeenAt: iso(nowMs() - 15_000) },
        { accountId: ACCOUNT_ID, instanceId: 'i-demo0001', containerId: 'c3c', name: 'nginx', image: 'nginx:1.27', cpuPct: 4, memBytes: 6e7, memLimitBytes: 5.37e8, memLimitIsHost: false, restarts: 0, errors: 0, lastSeenAt: iso(nowMs() - 15_000) },
      ];
      const term = String(q.q ?? '').toLowerCase();
      const filteredItems = items.filter((item) => !term || `${item.name} ${item.image ?? ''}`.toLowerCase().includes(term));
      const requestedSort = String(q.sort ?? '-restarts');
      const descending = requestedSort.startsWith('-');
      const sortKey = (descending ? requestedSort.slice(1) : requestedSort) as keyof Pick<XpContainerRow, 'name' | 'cpuPct' | 'memBytes' | 'restarts' | 'lastSeenAt'>;
      const allowedSorts = ['name', 'cpuPct', 'memBytes', 'restarts', 'lastSeenAt'];
      if (allowedSorts.includes(sortKey)) {
        filteredItems.sort((a, b) => {
          const left = a[sortKey]; const right = b[sortKey];
          if (left == null) return right == null ? a.containerId.localeCompare(b.containerId) : 1;
          if (right == null) return -1;
          const compared = typeof left === 'number' && typeof right === 'number' ? left - right : String(left).localeCompare(String(right));
          return compared === 0 ? a.containerId.localeCompare(b.containerId) : compared * (descending ? -1 : 1);
        });
      }
      const page = Number(q.page ?? 0); const size = Number(q.size ?? 50);
      return { items: filteredItems.slice(page * size, (page + 1) * size), page, size, total: filteredItems.length } as T;
    }
    case 'POST /logs/search': return logSearch(b as unknown as XpLogSearchRequest) as T;
    case 'POST /logs/histogram': return logHistogram(b as unknown as XpLogHistogramRequest) as T;
    case 'POST /logs/facets': return logFacets(b as unknown as XpLogFacetsRequest) as T;
    case 'POST /logs/patterns': return logPatterns(b as unknown as XpLogPatternsRequest) as T;
    case 'POST /logs/noise': return logNoise(b as unknown as { scope: XpScope; query: string }) as T;
    case 'GET /logs/context': {
      const all = pool();
      const i = all.findIndex((r) => r.id === q.id);
      if (i < 0) throw notFound();
      return { before: all.slice(Math.max(0, i - 20), i).reverse(), anchor: all[i], after: all.slice(i + 1, i + 21) } as T;
    }
    case 'POST /logs/tail/tickets': return { ticket: 'demo', url: 'demo:tail', expiresInSec: 60 } as T;
    case 'POST /archive-searches': return { bytes: 4.2e9, requests: 380, usd: 0.07, storageClasses: ['STANDARD_IA', 'GLACIER_IR'], state: 'ESTIMATED' } as T;
    case 'POST /metrics/query': return metricQuery(b as unknown as XpMetricQueryRequest) as T;
    case 'GET /metrics/catalog': {
      const term = String(q.q ?? '').toLowerCase();
      return CATALOG.filter((c) => c.name.includes(term)) as T;
    }
    case 'GET /events': return eventsFor(Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    case 'GET /changes/feed': return changeFeedFor(Date.parse(String(q.from)), Date.parse(String(q.to))) as T;
    case 'GET /usage': return usage() as T;
    case 'GET /insights/feed': return insights() as T;
    case 'GET /insights/forecasts': return forecasts() as T;
    case 'GET /health-score': return { score: 74, lanes: lanesFor(HOSTS[4]), asOf: iso(nowMs()), explanation: ['1 host critical (memory)', '3 hosts warning (CPU steal, disk, memory)'] } as T;
    case 'GET /trust': return TRUST as T;
    case 'GET /views': return [] as T;
    case 'POST /views': return b as T;
    case 'GET /alerts/rules': return rules() as T;
    case 'POST /alerts/rules': { const created = { ...(b as unknown as XpAlertRule), id: 100 + rules().length, version: 1 }; rules().push(created); return created as T; }
    case 'POST /alerts/rules/preview': return backtest(b as unknown as XpAlertRule) as T;
    case 'GET /alerts/incidents': {
      const page = Math.max(0, Number(q.page ?? 0));
      const size = Math.max(1, Math.min(Number(q.size ?? 10), 10));
      const accountIds = (Array.isArray(q.accountIds) ? q.accountIds : String(q.accountIds ?? '').split(','))
        .map(Number).filter((id) => Number.isInteger(id) && id > 0);
      const state = String(q.state ?? '').toUpperCase();
      const from = q.from ? Date.parse(String(q.from)) : Number.NEGATIVE_INFINITY;
      const to = q.to ? Date.parse(String(q.to)) : Number.POSITIVE_INFINITY;
      const filtered = incidents()
        .filter((incident) => (!accountIds.length || accountIds.includes(incident.accountId))
          && (!state || incident.state === state)
          && Date.parse(incident.openedAt) >= from && Date.parse(incident.openedAt) < to)
        .sort((a, b) => Date.parse(b.openedAt) - Date.parse(a.openedAt) || b.id - a.id);
      return { items: filtered.slice(page * size, (page + 1) * size), page, size, total: filtered.length } as T;
    }
    case 'GET /alerts/silences': return SILENCES as T;
    case 'POST /alerts/silences': return { ...b, id: 5 } as T;
    case 'GET /change-tokens': return CHANGE_TOKENS as T;
    case 'POST /change-tokens': { const t: XpChangeToken = { id: 10 + CHANGE_TOKENS.length, accountId: ACCOUNT_ID, name: String(b.name ?? 'Pipeline'), prefix: 'demo9z8y', createdAt: iso(nowMs()), createdBy: 'demo@xamops.example' }; CHANGE_TOKENS.unshift(t); return { ...t, token: 'xpc_demo_not_a_real_token_it_cannot_send_changes' } as T; }
    case 'GET /alerts/channels': return CHANNELS as T;
    case 'POST /alerts/channels': { const input = b as unknown as XpChannelInput; const ch: XpChannel = { id: 10 + CHANNELS.length, accountId: ACCOUNT_ID, kind: input.kind, name: input.name, configured: true, summary: input.kind === 'EMAIL' ? (input.config.to ?? []).join(', ') : 'demo' }; CHANNELS.push(ch); return (input.kind === 'WEBHOOK' ? { ...ch, signingSecret: 'demo-secret-not-used' } : ch) as T; }
    case 'GET /audit': return { items: [{ ts: iso(nowMs() - 2 * 3_600_000), userId: 1, accountId: ACCOUNT_ID, action: 'DEMO_VIEWED', target: 'DEMO' }], page: 0, size: 50, total: 1 } as T;
    default: break;
  }
  const ruleUpdate = /^PUT \/alerts\/rules\/(\d+)$/.exec(key);
  if (ruleUpdate) {
    const list = rules();
    const i = list.findIndex((r) => r.id === Number(ruleUpdate[1]));
    const next = { ...(b as unknown as XpAlertRule), id: Number(ruleUpdate[1]), version: (list[i]?.version ?? 1) + 1 };
    if (i >= 0) list[i] = next;
    return next as T;
  }
  if (method === 'DELETE' && path.startsWith('/change-tokens/')) {
    const i = CHANGE_TOKENS.findIndex((t) => t.id === Number(path.slice('/change-tokens/'.length)));
    if (i >= 0) CHANGE_TOKENS.splice(i, 1);
    return {} as T;
  }
  if (method === 'DELETE' || key.endsWith('/test')) return {} as T;
  throw notFound();
}

/** DEMO live-tail generator: a small batch of fresh rows for the simulated socket in useLogTail. */
export function demoTailBatch(seq: number): XpLogRow[] {
  const r = rng(seq + 1000);
  const n = 1 + Math.floor(r() * 4);
  const names = Object.keys(SERVICES);
  return Array.from({ length: n }, (_, k) => {
    const h = HOSTS[Math.floor(r() * HOSTS.length)];
    const svc = names[Math.floor(r() * (names.length - 1))];
    const msgs = SERVICES[svc];
    const body = msgs[Math.floor(r() * msgs.length)];
    const severity: XpSeverity = /timed out|Failed|slow query/.test(body) ? 'WARN' : 'INFO';
    return { id: `demo-live-${seq}-${k}`, ts: iso(nowMs()), accountId: ACCOUNT_ID, region: 'us-east-1', instanceId: h.id, service: svc, source: '/var/log/syslog', severity, body, attrs: { host: h.name, 'xp.demo': 'true' } };
  });
}
