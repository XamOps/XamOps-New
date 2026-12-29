/**
 * XamPulse (Observability 1.0) API contract. Mirrors impl-plan.md section 2 and the Java records in
 * com.xammer.cloud.xampulse.dto.*. Field names must stay identical on both sides.
 */
export interface XpErrorEnvelope { error: { code: XpErrorCode; message: string; requestId: string; details?: Record<string, unknown> } }
export type XpErrorCode =
  | 'XP_INVALID_REQUEST' | 'XP_BAD_FILTER' | 'XP_QUERY_TOO_BROAD' | 'XP_NOT_FOUND' | 'XP_NOT_SET_UP'
  | 'XP_STATE_CONFLICT' | 'XP_BUCKET_UNUSABLE' | 'XP_STACK_FAILED' | 'XP_RATE_LIMITED' | 'XP_QUOTA_EXCEEDED'
  | 'XP_STORE_UNAVAILABLE' | 'XP_AWS_UNAVAILABLE' | 'XP_AI_DISABLED' | 'XP_QUERY_TIMEOUT' | 'XP_FORBIDDEN';

export type XpSeverity = 'TRACE' | 'DEBUG' | 'INFO' | 'WARN' | 'ERROR' | 'FATAL';
export type XpAccountState = 'NOT_SET_UP' | 'PLANNED' | 'DEPLOYING' | 'VERIFYING' | 'CONNECTED' | 'DEGRADED' | 'DISCONNECTED';
export type XpHealth = 'OK' | 'WARN' | 'CRIT' | 'NO_DATA';

export interface XpScope {
  accountIds: number[];
  regions?: string[];
  from: string;
  to: string;
  resource?: { instanceIds?: string[]; services?: string[]; containers?: string[] };
}
/**
 * An account XamPulse can watch. An AWS account carries `awsAccountId`; an Azure one (listed only while the server has
 * Azure on) carries `azureSubscriptionId` instead. Older servers send no `provider`, which means AWS.
 */
export interface XpAccountRef {
  cloudAccountId: number; awsAccountId?: string; name: string; state: XpAccountState; demo: boolean;
  provider?: 'AWS' | 'AZURE'; azureSubscriptionId?: string;
}
export interface XpPage<T> { items: T[]; page: number; size: number; total: number }
/** `azure`: the server also watches Azure VMs (absent from older servers, which means no). */
export interface XpStatus { enabled: boolean; demoAvailable: boolean; azure?: boolean }

// ---- overview, hosts, events, usage ----
export interface XpEvidence { kind: 'METRIC' | 'LOG' | 'EVENT' | 'ALERT'; label: string; deepLink: string }
export interface XpAttentionItem {
  id: string; severity: 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW'; title: string; detail: string;
  accountId: number; instanceId?: string; since: string; confidence: 'HIGH' | 'MEDIUM' | 'LOW';
  evidence: XpEvidence[];
}
export interface XpHeatTile { accountId: number; instanceId: string; name: string; health: XpHealth; score: number | null; cpuPct: number | null; memPct: number | null }
export interface XpOverview {
  demo: boolean; state: XpAccountState; lastDataAt: string | null;
  healthScore: number | null;
  kpis: { hostsReporting: number; hostsTotal: number; errorsPerMin: number; ingestBytes24h: number; openIncidents: number; coveragePct: number };
  narrative: string[];
  attention: XpAttentionItem[];
  tiles: XpHeatTile[];
  /** What healthScore covers (added; healthScore keeps its meaning). Absent on an older server. */
  scoreCoverage?: XpScoreCoverage;
  /** Short reasons for the score, including what it leaves out. */
  scoreReasons?: string[];
}
/** Hosts in the health score, hosts with no data (unknown, not healthy) and open critical incidents the score leaves out. */
export interface XpScoreCoverage {
  hostsScored: number; hostsTotal: number; hostsNoData: number; partial: boolean; openCriticalIncidents: number;
}
export type XpAgentStatus = 'ACTIVE' | 'PENDING' | 'STALE' | 'REVOKED' | 'NONE';
export type XpCollectionLevel = 'T0' | 'T1' | 'T2';
export interface XpHostRow {
  accountId: number; instanceId: string; name: string; region: string; platform: string; instanceType?: string;
  state: string; health: XpHealth; score: number | null; reason?: string;
  cpuPct: number | null; memPct: number | null; diskPct: number | null; netInBps: number | null; netOutBps: number | null; load1: number | null;
  cpuSpark: number[]; lastSeenAt: string | null; agentStatus: XpAgentStatus;
  collectionLevel: XpCollectionLevel; tags: Record<string, string>;
  /** Its filesystems added up (each device once) and their status; absent when the host sent no sizes. diskPct is
   *  the fullest filesystem's share in use. */
  diskSizeBytes?: number | null; diskUsedBytes?: number | null; diskStatus?: XpDiskStatus | null;
}
/** FULL: 90%+ in use ("fully utilized"); HIGH: 75%+; OK; UNDER: under 20% of 10 GB or more ("under-utilized"). */
export type XpDiskStatus = 'FULL' | 'HIGH' | 'OK' | 'UNDER';
/** One filesystem as df reads it: size (incl. root-reserved), used, available, Use%. */
export interface XpDisk {
  mountpoint: string; device?: string | null; type?: string | null; sizeBytes: number; usedBytes: number; freeBytes: number;
  usedPct: number; status: XpDiskStatus;
}
/** Disk space across every host of the accounts (not one page of the list). */
export interface XpDiskFleet {
  servers: number; sizeBytes: number; usedBytes: number; unusedBytes: number; byStatus: Record<XpDiskStatus, number>;
  fullest: XpDiskFleetHost[]; underUsed: XpDiskFleetHost[];
}
export interface XpDiskFleetHost {
  accountId: number; instanceId: string; name: string; sizeBytes: number; usedBytes: number; fullestPct: number | null; status: XpDiskStatus | null;
}
export interface XpLane { lane: 'CPU' | 'MEMORY' | 'DISK' | 'NETWORK' | 'ERRORS' | 'FRESHNESS'; health: XpHealth; reason: string }
export interface XpEvent { ts: string; kind: 'DEPLOY' | 'EC2_STATE' | 'ALERT' | 'ANOMALY' | 'AGENT' | 'CONFIG'; accountId: number; resource: string; title: string; detail?: string }
export interface XpHostSummary {
  host: XpHostRow;
  lanes: XpLane[];
  series: Record<string, [number, number][]>;
  recentErrors: XpLogRow[]; events: XpEvent[]; openIncidents: XpIncident[];
  /** Learned normal range per series key, [t, low, high] in the series' unit; only keys with a baseline. */
  bands?: Record<string, [number, number, number][]>;
  /** The main series compareOffsetSec earlier, already moved onto today's time axis. */
  compare?: Record<string, [number, number][]>;
  /** Its filesystems now (the data-holding ones, each device once), "/" first. */
  disks?: XpDisk[];
  compareOffsetSec?: number;
}
/**
 * container: the Docker container it runs in, unit: the systemd service of a host process (agent 1.4.3 and later).
 * usualCpuPct / usualMemPct: median over the hour before, of all processes of this name in the same place.
 */
export interface XpProcessRow {
  pid: number; name: string; user?: string; cpuPct: number; memPct: number; memBytes?: number; threads?: number;
  container?: string; unit?: string; usualCpuPct?: number; usualMemPct?: number;
}
/**
 * Throttle Radar for one host. Each finding is a limit that was measured to be hit in the range, with the numbers
 * behind it (shares are 0..1, *_pct already percent). A signal is OK (measured, nothing hit), LIMITED (a finding) or
 * NOT_MEASURED (this host cannot provide it; note says why). NOT_MEASURED is never shown as healthy.
 */
export interface XpLimitFinding {
  severity: 'CRITICAL' | 'WARNING' | 'INFO'; code: string; source: 'AWS' | 'AZURE' | 'KERNEL' | 'CONTAINER';
  title: string; detail: string; fix: string; evidence: Record<string, number>;
}
export interface XpLimitSignal { code: string; label: string; state: 'OK' | 'LIMITED' | 'NOT_MEASURED'; note?: string }
export interface XpHostLimits { instanceId: string; from: string; to: string; findings: XpLimitFinding[]; signals: XpLimitSignal[] }

/** One step of a JVM's history: heap in use and its maximum (bytes), and the share of time spent collecting garbage (%). */
export interface XpJvmPoint { t: number; heapUsedBytes: number | null; heapMaxBytes: number | null; gcSharePct: number | null }
/**
 * One Java process (JVM), from its own HotSpot performance counters. name: its container, else its jar or main class.
 * gcSharePct and heapFloorPct are over the last 5 minutes (as the predefined alerts judge them). Values the JVM does not
 * publish are null, never 0.
 */
export interface XpJvm {
  name: string; container: string | null; pid: string | null; version: string | null; vm: string | null; main: string | null;
  heapUsedBytes: number | null; heapCommittedBytes: number | null; heapMaxBytes: number | null; heapUsedPct: number | null;
  heapFloorPct: number | null; metaspaceBytes: number | null; threadsLive: number | null; threadsDaemon: number | null;
  uptimeSec: number | null; gcSharePct: number | null; lastSeen: string | null; series: XpJvmPoint[];
}
export interface XpHostJvms { instanceId: string; from: string; to: string; stepSec: number; jvms: XpJvm[] }

/**
 * Where a host's memory goes (agent 1.8.0 and later; empty before): kinds add up to the RAM, file_cache and kernel_cache
 * are handed back on demand. owners are containers (all their processes) and host programs (all processes of that name)
 * with their own memory in RAM and in swap, the biggest first; "other" adds up the rest.
 */
export type XpMemoryKind = 'apps' | 'shared' | 'file_cache' | 'kernel_cache' | 'kernel' | 'other' | 'free';
export interface XpMemoryOwner { name: string; type: 'container' | 'process' | 'other'; residentBytes: number; swapBytes: number }
export interface XpMemoryOwnerPoint { t: number; residentBytes: number | null; swapBytes: number | null }
export interface XpHostMemory {
  instanceId: string; from: string; to: string; stepSec: number; at: string | null; totalBytes: number | null;
  kinds: { kind: XpMemoryKind; bytes: number }[]; swapUsedBytes: number | null; swapTotalBytes: number | null;
  owners: XpMemoryOwner[]; history: { name: string; type: XpMemoryOwner['type']; points: XpMemoryOwnerPoint[] }[];
}

/**
 * How fast each whole disk answered and how hard it was pushed (hostmetrics disk counters). readMs/writeMs: average time
 * one read or write took (time spent over operations done). busyPct: share of time with an I/O in flight (on NVMe and EBS
 * 100% is not "full"). queue: average I/Os in flight. Values not reported are null or absent, never 0. series keys:
 * read_ms, write_ms, read_iops, write_iops, busy_pct, queue; points are [epoch ms, value].
 */
export interface XpDiskPerf {
  device: string; readMs?: number | null; writeMs?: number | null; readIops?: number | null; writeIops?: number | null;
  busyPct?: number | null; queue?: number | null; peakReadMs?: number | null; peakReadAt?: number | null;
  peakWriteMs?: number | null; peakWriteAt?: number | null; peakQueue?: number | null; series: Record<string, [number, number][]>;
}
export interface XpHostDiskPerf { instanceId: string; from: string; to: string; stepSec: number; disks: XpDiskPerf[] }

/** OK, WARNING, CRITICAL as Throttle Radar judges the same counters; absent when not measured. */
export type XpNetLevel = 'OK' | 'WARNING' | 'CRITICAL';
/**
 * A host's network health over the range. tcp/nic/conntrack are absent when the host does not report them. listenOverflows
 * is part of listenDrops (never add them). series keys: retrans_pct, listen_drops, listen_overflows (per second),
 * nic_errors_in/out, nic_dropped_in/out (packets per second), conntrack_pct, conntrack_count.
 */
export interface XpHostNetHealth {
  instanceId: string; from: string; to: string; stepSec: number;
  tcp?: { segmentsOut?: number | null; retransmitted?: number | null; retransPct?: number | null; enoughTraffic: boolean; retransLevel?: XpNetLevel | null;
    listenDrops?: number | null; listenOverflows?: number | null; listenLevel?: XpNetLevel | null } | null;
  nic?: { errorsIn?: number | null; errorsOut?: number | null; droppedIn?: number | null; droppedOut?: number | null } | null;
  conntrack?: { count?: number | null; max?: number | null; peakPct?: number | null; level?: XpNetLevel | null } | null;
  series: Record<string, [number, number][]>;
}

/**
 * One flow seen from a host or container: this side's process (and container, on the host view) and the other end,
 * named as the Infrastructure page names it. peerType EC2_INSTANCE with peerResourceId links to that host's page.
 */
export interface XpConnectionLink {
  process?: string | null; container?: string | null; peerLabel: string; peerKey?: string | null; peerType?: string | null;
  peerResourceId?: string | null; peerAccountId?: number | null; peerProcess?: string | null; peerContainer?: string | null;
  sameHost: boolean; port: number; count: number; lastSeen: string; active: boolean; evidence: string;
}
/** reported false: the host's agent sent no connections in the last 72 hours, so empty lists are "not measured". */
export interface XpConnections { instanceId: string; container?: string | null; reported: boolean; asOf: string; talksTo: XpConnectionLink[]; calledBy: XpConnectionLink[] }

/** A process in a container: CPU and memory as percent of the whole host, absent under the agent's reporting threshold. */
export interface XpContainerProcess { pid: number; name: string; user?: string | null; cpuPct?: number | null; memPct?: number | null; memBytes?: number | null }
/** hostCpus: the host's vCPUs; cpuPct x hostCpus is percent of one core (as the container's own CPU is shown). Absent when unknown. */
export interface XpContainerProcesses { instanceId: string; container: string; reported: boolean; at?: string | null; hostMemoryBytes?: number | null; hostCpus?: number | null; processes: XpContainerProcess[] }

/**
 * Where a container's memory goes. usedBytes is what its limit applies to (docker stats' MEM USAGE); appBytes (its
 * processes' own memory) and otherBytes (the rest of used) are parts of it; fileCacheBytes overlaps used and is shown
 * beside it, never added. series keys: used, app, file_cache.
 */
export interface XpContainerMemory {
  instanceId: string; container: string; at?: string | null; usedBytes?: number | null; limitBytes?: number | null; noLimit: boolean;
  appBytes?: number | null; otherBytes?: number | null; swapBytes?: number | null; fileCacheBytes?: number | null;
  jvms?: { name: string; heapUsedBytes?: number | null; heapCommittedBytes?: number | null; heapMaxBytes?: number | null; metaspaceBytes?: number | null }[] | null;
  findings?: XpLimitFinding[] | null; stepSec: number; series?: Record<string, [number, number][]> | null;
}

/**
 * What a container keeps on the host's disk, from the agent's Docker disk scan (agent 1.8.0 and later, every 15 minutes).
 * writableBytes: its writable layer (files written outside its volumes); logBytes: its folder under Docker's data root,
 * which holds its log file. underBytes: set when one of them is not among the 25 biggest items listed, which it is then
 * smaller than. *AtStart: at the range's first scan, when that is an earlier one. series keys: writable, logs.
 */
export interface XpContainerDisk {
  instanceId: string; container: string; scanned: boolean; at?: string | null; writableBytes?: number | null; logBytes?: number | null;
  writableBytesAtStart?: number | null; logBytesAtStart?: number | null; underBytes?: number | null; stepSec: number;
  series?: Record<string, [number, number][]> | null;
}

/**
 * The requests and jobs that started in a container, as the APM pages count them. traced: any of its spans named it;
 * hostTagged / hostUntagged: the host's requests whose spans do and do not name a container. series keys: rate (per
 * second), error_pct, p95_ms.
 */
export interface XpContainerRequests {
  instanceId: string; container: string; traced: boolean; hostTagged: number; hostUntagged: number; requests: number; errors: number;
  p50Ms?: number | null; p95Ms?: number | null; p99Ms?: number | null;
  services: { name: string; requests: number; errors: number; p95Ms?: number | null }[];
  operations: { service: string; name: string; requests: number; errors: number; timeMs: number; p95Ms?: number | null }[];
  stepSec: number; series?: Record<string, [number, number][]> | null;
}

/**
 * The instance's price split over its containers by their average CPU and memory in the range (OpenCost's method).
 * cpuWeight: the share of the price that pays for CPU. rest: host programs and unused capacity, so the rows add up to the
 * price. monthlyUsd and the rows' monthlyUsd are absent when no price can be stated.
 */
export interface XpContainerCostRow { name: string; cores?: number | null; memoryBytes?: number | null; cpuPct?: number | null; memPct?: number | null; sharePct?: number | null; monthlyUsd?: number | null }
export interface XpContainerCosts {
  instanceId: string; instanceType?: string | null; vcpus?: number | null; memoryGiB?: number | null; hourlyUsd?: number | null; monthlyUsd?: number | null;
  priceBasis?: 'ON_DEMAND_LIST' | 'SPOT_CURRENT' | null; cpuWeight?: number | null; coverage?: number | null;
  containers: XpContainerCostRow[]; others?: XpContainerCostRow | null; othersCount: number; rest?: XpContainerCostRow | null; notes: string[];
}

/**
 * What fills a host's disks (agent 1.8.0 and later), from its newest scan (every 15 minutes). measuredBytes is what the
 * scan found, as du -x counts; notMeasuredBytes is the rest of df's used space (home folders and /tmp, which the agent may
 * not read, files deleted while still open). bytesAtStart is the size at the range's first scan.
 */
export interface XpDiskEntry { path: string; type: 'dir' | 'file' | 'docker'; bytes: number; bytesAtStart: number | null }
export interface XpDiskFilesystem {
  mountpoint: string; sizeBytes: number | null; usedBytes: number | null; measuredBytes: number | null; measuredBytesAtStart: number | null;
  notMeasuredBytes: number | null; measuredAt: string | null; complete: boolean | null; scanSeconds: number | null; entries: XpDiskEntry[];
}
export type XpDockerDiskKind = 'images' | 'containers' | 'volumes' | 'build_cache' | 'logs';
export interface XpDockerDiskItem { name: string; kind: 'image' | 'container' | 'logs' | 'volume'; inUse: boolean; bytes: number }
/** Every image of one repository (agent 1.8.1 and later), each at its own size; "untagged"; "other" for the rest. */
export interface XpDockerRepository { name: string; inUseImages: number; unusedImages: number; inUseBytes: number; unusedBytes: number }
export interface XpHostDisk {
  instanceId: string; from: string; to: string; filesystems: XpDiskFilesystem[];
  docker: {
    measuredAt: string; kinds: { kind: XpDockerDiskKind; totalBytes: number; reclaimableBytes: number }[]; items: XpDockerDiskItem[];
    /**
     * Empty from agents before 1.8.1, which send only the 25 biggest items; missing from a backend that does not know
     * them yet (a UAT deploy can ship the frontend first).
     */
    repositories?: XpDockerRepository[];
  } | null;
}

/**
 * Change Intelligence: something that changed on a host and what the measurements did right after. Effects say what
 * FOLLOWED a change, never that it caused it; `overlapping` means another change happened within 10 minutes.
 */
export type XpChangeKind = 'DEPLOY' | 'RECREATE' | 'CONTAINER_START' | 'CONTAINER_STOP' | 'RESTART' | 'REBOOT' | 'DATA_GAP'
  | 'PACKAGE' | 'CONFIG' | 'EC2_STATE' | 'AGENT';
export interface XpChangeEffect { signal: string; label: string; unit: string; before: number; after: number; relative: number; strength: 'STRONG' | 'MODERATE' }
export interface XpChange {
  ts: string; instanceId: string; kind: XpChangeKind | string; title: string; detail: string; source: 'AGENT' | 'LOGS' | 'PLATFORM' | string;
  subject?: string; verdict?: 'FOLLOWED_BY_CHANGE' | 'NO_CLEAR_EFFECT' | 'TOO_RECENT' | 'NOT_ENOUGH_DATA'; overlapping: boolean; effects: XpChangeEffect[];
}

/**
 * Fleet twin: the host against its peers (same Auto Scaling group, else same type and name pattern). verdict HIGHER /
 * LOWER is an outlier (robust z >= 3.5 and a real difference); indicative when only two peers have a value.
 */
export interface XpPeerMetric {
  key: string; label: string; unit: string; value: number | null; peerMedian: number | null; peerMin: number | null; peerMax: number | null;
  z: number | null; verdict: 'HIGHER' | 'LOWER' | 'IN_LINE' | 'NO_DATA' | 'TOO_FEW'; indicative: boolean; peerValues: Record<string, number>;
}
export interface XpPeers { instanceId: string; basis: 'ASG' | 'TYPE_NAME' | 'NONE'; basisLabel?: string; peers: { instanceId: string; name?: string }[]; metrics: XpPeerMetric[]; note?: string }

/**
 * Exposure check: listening sockets (agent) against security group inbound rules (EC2). exposure: INTERNET, PUBLIC_RANGE,
 * PRIVATE, BLOCKED (no rule lets it in) or LOCAL (loopback). measured false: the agent does not report sockets yet.
 */
export interface XpExposureSocket { protocol: string; port: number; bind: string; address: string; service?: string; exposure: 'INTERNET' | 'PUBLIC_RANGE' | 'PRIVATE' | 'BLOCKED' | 'LOCAL'; via?: string }
export interface XpExposure { instanceId: string; publicIp?: string; measured: boolean; securityGroups: string[]; sockets: XpExposureSocket[]; findings: XpLimitFinding[]; note?: string }

/** Cost against use over the range. No price is never shown as $0: hourlyUsd is absent and a note says why. */
export interface XpCostPerf {
  instanceId: string; instanceType?: string; vcpus?: number; memoryGiB?: number; lifecycle?: string; platform?: string;
  hourlyUsd?: number; monthlyUsd?: number; priceBasis?: 'ON_DEMAND_LIST' | 'SPOT_CURRENT';
  cpuAvgPct?: number; cpuP95Pct?: number; memAvgPct?: number; memP95Pct?: number; usedVcpusAvg?: number; costPerUsedVcpuHour?: number;
  verdict: 'UNDERSIZED' | 'FITS' | 'OVERSIZED' | 'BURSTABLE' | 'NOT_ENOUGH_DATA'; verdictText: string; notes: string[];
}

/** Read-only runbooks over SSM: fixed scripts (shown as they run), audited, off unless the deployment turns them on. */
export interface XpRunbook { id: string; title: string; description: string; script: string }
export interface XpRunbookCatalog { enabled: boolean; runbooks: XpRunbook[] }
export interface XpRunbookStarted { commandId: string; runbook: string }
export interface XpRunbookResult {
  commandId: string; runbook: string; status: 'PENDING' | 'IN_PROGRESS' | 'SUCCESS' | 'FAILED' | 'TIMED_OUT' | 'CANCELLED';
  output: string; error: string; truncated: boolean;
}

/** Investigate: each usual explanation checked against measurements. Never claims a cause. */
export interface XpHypothesis {
  code: string; title: string; status: 'SUPPORTED' | 'RULED_OUT' | 'NOT_MEASURABLE'; confidence?: 'HIGH' | 'MEDIUM' | 'LOW'; weight: number;
  evidence: string[]; section?: string; logsQuery?: string;
}
export interface XpInvestigation { instanceId: string; from: string; to: string; summary: string; hypotheses: XpHypothesis[]; peers?: XpPeers }

/** One process (all of one name in one place) or container, at its highest in the spike minutes against its usual. */
export interface XpExplainContributor {
  /** OPERATION: a request or job (APM) that started on the host; where is its service. */
  kind: 'PROCESS' | 'CONTAINER' | 'OPERATION'; name: string; where?: string; usual?: number; during?: number; change?: number; unit: string; processes: number;
}
/** Explain this spike: the worst minute of CPU or memory in a range, and what grew against the hour before. */
export interface XpExplain {
  instanceId: string; signal: 'CPU' | 'MEMORY'; peakAt?: string; peakValue?: number; normalValue?: number;
  spikeFrom?: string; spikeTo?: string; normalFrom?: string; normalTo?: string; verdict: string;
  contributors: XpExplainContributor[]; alsoSeen: XpHypothesis[]; notes: string[];
}

/**
 * APM: services (their requests and jobs), the map between them, operations and traces, from the spans apps send through
 * the XamPulse agent on their host. Durations are milliseconds; a latency with no calls behind it is absent, never 0.
 */
export interface XpApmService {
  accountId: number; service: string; calls: number; errors: number; errorPct: number; perMinute: number;
  p50Ms?: number; p95Ms?: number; p99Ms?: number; maxMs?: number; hosts: number; lastSeen?: string;
  /** A host daemon or agent (dockerd, the SSM agent...) traced along with the apps by an eBPF tracer. */
  system?: boolean;
  /** What traced it: telemetry.sdk.name ("beyla" for eBPF, "opentelemetry" for an SDK) and language. */
  sdk?: string; language?: string;
}
export interface XpApmMember { label: string; calls: number; errors: number; p95Ms?: number }
/**
 * Where a map node is. A remote host: SAME_HOST (loopback), NETWORK (the account's network), INTERNET or AWS. An entry point:
 * LOAD_BALANCER, NETWORK, INTERNET, SAME_HOST, QUEUE, JOB (work no request started) or UNRECORDED (no caller recorded).
 */
export type XpApmMapPlace = 'SAME_HOST' | 'NETWORK' | 'INTERNET' | 'AWS' | 'LOAD_BALANCER' | 'QUEUE' | 'JOB' | 'UNRECORDED';
export interface XpApmMapNode {
  /** ENTRY: something untraced that sent services their requests (a load balancer, the internet, a queue, a timer). */
  id: string; label: string; kind: 'SERVICE' | 'DATABASE' | 'QUEUE' | 'EXTERNAL' | 'ENTRY'; accountId?: number; service?: string; calls?: number; errors?: number; p95Ms?: number;
  system?: boolean;
  /** A grouped node (all AWS APIs, the long tail of remote hosts or callers): what it stands for, busiest first. */
  members?: XpApmMember[];
  /** What the node is when its label alone does not say (a server of the account named from its private address). */
  note?: string;
  /** Where it is; missing from a backend older than the entry points. */
  place?: XpApmMapPlace | null;
}
/** measured: exact; false when counted from one trace in N (long ranges) and scaled up. */
export interface XpApmMapEdge { from: string; to: string; calls: number; errors: number; p95Ms?: number; measured: boolean }
/**
 * One request a caller made to a remote address. failed: an error status, a refused connection or a timeout. noResponse:
 * the tracer saw the request but could not read the answer (HTTP/2 over TLS), so the outcome is unknown, not failed.
 */
export interface XpApmPeerCall {
  caller: string; request: string; calls: number; failed: number; noResponse: number; statusCodes: number[];
  p50Ms?: number; p95Ms?: number; lastSeen?: string; exampleTraceId?: string; exampleAt?: string; exampleFailed: boolean;
  /** The endpoint, when the calls are listed address by address (an AWS service region by region). */
  peer?: string;
  /** The latest failure's message, when the tracer saw one (a bare HTTP status has none). */
  errorMessage?: string;
}
export interface XpApmPeerCalls { peers: string[]; recognized?: string; calls: XpApmPeerCall[] }
/** One endpoint or operation observed on a parent-linked call between two traced services. */
export interface XpApmServiceCall {
  request: string; calls: number; errors: number; statusCodes: number[]; p50Ms?: number; p95Ms?: number;
  lastSeen?: string; exampleTraceId?: string; exampleAt?: string; exampleFailed: boolean;
}
export interface XpApmServiceCalls { accountId: number; caller: string; callee: string; calls: XpApmServiceCall[] }
export interface XpApmOverview { services: XpApmService[]; nodes: XpApmMapNode[]; edges: XpApmMapEdge[]; mapSampled: boolean; notes: string[] }
export interface XpApmOperation {
  name: string; kind: string; entry: boolean; dbSystem?: string; peer?: string; calls: number; errors: number; errorPct: number;
  timeMs: number; timeSharePct: number; p50Ms?: number; p95Ms?: number; p99Ms?: number; maxMs?: number;
  /** Listed, but not part of the service's requests and response times: held open by design (SockJS polling, a
   *  WebSocket upgrade), or with fromItself, a call the service made to itself over loopback (its own health check). */
  held?: boolean; fromItself?: boolean;
  /** Not one operation but this many of the least busy, beyond what the page lists one by one (exact calls, errors and
   *  time; percentiles over all of them). */
  folded?: number;
  /** A call out's peer as the tracer recorded it, when peer shows the name it was looked up as ("api.x.io (3.2.1.4)"). */
  address?: string | null;
}
/** t is epoch ms at the start of the step; perMinute and errorsPerMinute are rates over the step. */
export interface XpApmPoint { t: number; perMinute: number; errorsPerMinute: number; p50Ms?: number; p95Ms?: number; p99Ms?: number }
export interface XpApmTraceRow {
  accountId: number; traceId: string; spanId: string; ts: string; service: string; name: string; durationMs: number; status: string;
  httpStatus?: number; instanceId?: string; containerName?: string; exceptionType?: string; spans?: number; services?: number;
}
/** The same window an offset earlier ("yesterday", "last week"): the service's summary then and its endpoints then. */
export interface XpApmComparison {
  label: string; offsetSec: number; from: string; to: string; summary?: XpApmService; endpoints: XpApmOperation[];
}
export interface XpApmServiceDetail {
  accountId: number; service: string; from: string; to: string; stepSec: number; summary?: XpApmService; series: XpApmPoint[];
  endpoints: XpApmOperation[]; callsOut: XpApmOperation[]; hosts: { instanceId: string; calls: number; errors: number }[];
  slowest: XpApmTraceRow[]; failed: XpApmTraceRow[];
  /** Only the offsets no shorter than the range (yesterday up to a day, last week up to a week). */
  comparisons?: XpApmComparison[];
}
/**
 * Which operation of a service: as its row is listed. held: 1 held open by design, 2 a call the service made to itself,
 * else 0. A call out (kind CLIENT or PRODUCER) also has its destination as the tracer recorded it ('' when none).
 */
export interface XpApmOperationKey { kind: string; name: string; held: number; dbSystem?: string; peer?: string }
/** An endpoint or job a call out was made in (no kind and name: background work with no request around it). */
export interface XpApmCaller { kind?: string; name?: string; held: number; calls: number; errors: number; p95Ms?: number }
/** What a call out sent (from its latest span), and its calls whose answer the tracer could not read. */
export interface XpApmCallFacts { noResponse: number; statement?: string; path?: string; dbName?: string; messagingSystem?: string }
/**
 * Failures of one endpoint or job that read alike: the same exception type, message (numbers and ids as '#') and HTTP
 * status. sample: the latest one's message as written. instanceId and containerName: where most of them happened.
 */
export interface XpApmErrorGroup {
  exceptionType?: string; message?: string; sample?: string; httpStatus?: number; count: number; hosts: number;
  instanceId?: string; containerName?: string; firstSeen?: string; lastSeen?: string; exampleTraceId?: string; exampleAt?: string;
}
/** A host (and container, when it ran in one) where an endpoint or job ran. */
export interface XpApmPlace { instanceId: string; containerId?: string; containerName?: string; calls: number; errors: number; p95Ms?: number }
/**
 * One endpoint or job, or one call out, in the range: its numbers (summary has no time share), series, failures grouped,
 * where it ran and examples (for a call out, calls). A call out also has its destination, what it sent (call) and the
 * endpoints it was made in (callers); callersSample > 1: counted from one trace in that many, then scaled up.
 */
export interface XpApmOperationDetail {
  accountId: number; service: string; kind: string; name: string; held: number; from: string; to: string; stepSec: number;
  summary: XpApmOperation; series: XpApmPoint[]; errors: XpApmErrorGroup[]; places: XpApmPlace[]; slowest: XpApmTraceRow[]; failed: XpApmTraceRow[];
  dbSystem?: string | null; peer?: string | null; call?: XpApmCallFacts | null; callers?: XpApmCaller[]; callersSample?: number;
}
export interface XpApmSpan {
  spanId: string; parentSpanId?: string; service: string; name: string; kind: string; ts: string; startMs: number; durationMs: number;
  status: string; statusMessage?: string; instanceId?: string; containerId?: string; containerName?: string;
  httpMethod?: string; httpRoute?: string; httpStatus?: number; urlPath?: string; peer?: string; dbSystem?: string; dbName?: string;
  dbStatement?: string; messagingSystem?: string; exceptionType?: string; exceptionMessage?: string; exceptionStack?: string;
  attributes: Record<string, string>; resource: Record<string, string>;
}
export interface XpApmTrace {
  accountId: number; traceId: string; start: string; durationMs: number; services: number; errors: number;
  spans: XpApmSpan[]; truncated: boolean; notes: string[];
}
/** instanceIds: the hosts the page is narrowed to (none: every host). */
export interface XpApmTraceQuery { service?: string; operation?: string; errors?: boolean; minMs?: number; instanceIds?: readonly string[]; sort?: 'SLOWEST' | 'RECENT'; limit?: number }

/** A host that sent spans in the range: its requests and the services (not system processes) that served them. */
export interface XpApmTracedHost { accountId: number; instanceId: string; services: number; calls: number }

/** Container 360: one container (by name on one host) through every redeploy in the range. */
export interface XpContainerSummary {
  instanceId: string; name: string; containerId: string; image: string; firstSeen: string; lastSeen: string;
  memLimitBytes?: number | null; restarts?: number | null;
  versions: { containerId: string; image: string; firstSeen: string; lastSeen: string }[];
  /** cpu (% of one CPU), memory and memory_limit (bytes), throttled_pct, network_rx/tx and disk_read/write (bytes/s),
   *  uptime (seconds since start) and host_memory (the host's total bytes, one point). */
  series: Record<string, [number, number][]>;
  findings: XpLimitFinding[]; changes: XpChange[]; recentErrors: XpLogRow[];
}

export interface XpContainerRow {
  accountId: number; instanceId: string; containerId: string; name: string; image?: string;
  /** Percent of ONE CPU, as Docker reports it: 100 = one full core, so it can exceed 100 on multi-core hosts. */
  cpuPct?: number | null; memBytes?: number | null; memLimitBytes?: number | null; restarts?: number | null; lastSeenAt?: string | null;
  /** True when the reported limit is the host's memory (no limit set); null when the host's memory is unknown. */
  memLimitIsHost?: boolean | null;
  /** ERROR + FATAL log lines in the last 15 minutes. */
  errors?: number | null;
}
export interface XpUsage {
  range: string; byDay: { day: string; signal: 'LOGS' | 'METRICS'; bytesIn: number; bytesStored: number }[];
  bySource: { source: string; bytes: number; pct: number }[]; hotBytes: number; archiveBytes: number;
  projectedMonthlyCustomerAwsUsd: number | null; quotaGbPerDay: number | null;
}

// ---- logs ----
export interface XpLogRow {
  id: string; ts: string; accountId: number; region: string; instanceId: string; service: string; source: string;
  severity: XpSeverity; body: string; attrs: Record<string, string>; traceId?: string; containerId?: string;
  /** The Docker container's name (from the container metrics), when the line came from a container. */
  container?: string;
}
export interface XpLogSearchRequest { scope: XpScope; query: string; sort?: 'TS_DESC' | 'TS_ASC'; limit?: number; cursor?: string }
export interface XpLogSearchResponse { rows: XpLogRow[]; nextCursor?: string; scanned: { rows: number; bytes: number }; tookMs: number; truncated: boolean; parsed?: { normalised: string } }
export interface XpLogHistogramRequest { scope: XpScope; query: string; buckets?: number }
export interface XpLogHistogramResponse { bucketSec: number; buckets: { t: string; counts: Partial<Record<XpSeverity, number>> }[] }
/** `all`: every value of severity, service, container, host, region and source; trace ids and attr.* keep `topN` (max 50). */
export interface XpLogFacetsRequest { scope: XpScope; query: string; fields: string[]; topN?: number; all?: boolean }
export interface XpLogFacetsResponse { approx: boolean; facets: { field: string; values: { value: string; count: number }[] }[] }
export interface XpLogPatternsRequest { scope: XpScope; query: string; compareToPrevious?: boolean; limit?: number }
export interface XpLogPattern { patternId: string; template: string; count: number; deltaPct: number | null; isNew: boolean; trend: number[]; firstSeen: string; sampleId: string; sampleAccountId: number; severity: XpSeverity }
export interface XpLogPatternsResponse { patterns: XpLogPattern[] }
/** LOOP: repeats without pause; HIDDEN_FAILURE: a failure logged at INFO or lower; HEAVY: 5% or more of all lines. */
export type XpNoiseKind = 'LOOP' | 'HIDDEN_FAILURE' | 'HEAVY';
export interface XpLogNoiseFinding {
  tpl: string; template: string; kinds: XpNoiseKind[]; lines: number; bytes: number; sharePct: number; linesPerDay: number; bytesPerDay: number;
  everySec?: number; spanMinutes: number; firstSeen: string; lastSeen: string; stillGoing: boolean; severity: XpSeverity;
  service?: string; container?: string; instance?: string; hosts: number; sampleId: string; sampleAccountId: number;
}
export interface XpLogNoise { from: string; to: string; totalLines: number; totalBytes: number; noisyPct: number; noisyBytesPerDay: number; findings: XpLogNoiseFinding[] }
export interface XpLogContextResponse { before: XpLogRow[]; anchor: XpLogRow; after: XpLogRow[] }
export interface XpTailTicketRequest { scope: XpScope; query: string }
export interface XpTailTicket { ticket: string; url: string; expiresInSec: number }
export type XpTailServerFrame =
  | { t: 'rows'; rows: XpLogRow[]; cursor: string; rate: number }
  | { t: 'stats'; matched: number; dropped: number }
  | { t: 'notice'; code: 'RATE_CAPPED' | 'QUERY_REVALIDATED' | 'IDLE_WARNING'; message?: string }
  | { t: 'end'; reason: 'IDLE_TIMEOUT' | 'MAX_DURATION' | 'REVOKED' | 'ERROR' | 'CLIENT_CLOSED'; message?: string };
export type XpTailClientFrame = { t: 'pause' } | { t: 'resume' } | { t: 'ping' } | { t: 'query'; query: string };
export interface XpArchiveSearchRequest { scope: XpScope; query: string }
export interface XpArchiveEstimate { bytes: number; requests: number; usd: number; storageClasses: string[]; state: 'ESTIMATED' }

// ---- metrics ----
export type XpAgg = 'avg' | 'min' | 'max' | 'sum' | 'p50' | 'p95' | 'p99' | 'rate' | 'last';
export interface XpMetricFilter { k: string; op: '=' | '!=' | '=~'; v: string }
export interface XpMetricSeriesRequest { metric: string; agg: XpAgg; groupBy?: string[]; filters?: XpMetricFilter[]; stepSec?: number }
export interface XpMetricQueryRequest { scope: XpScope; series: XpMetricSeriesRequest[]; band?: 'ANOMALY' | null; compareOffsetSec?: number }
export interface XpMetricSeries { metric: string; labels: Record<string, string>; points: [number, number | null][]; band?: [number, number, number][]; compare?: [number, number | null][] }
export interface XpMetricQueryResponse { stepSec: number; series: XpMetricSeries[]; tookMs: number }
export interface XpMetricCatalogEntry { name: string; unit: string; kind: 'GAUGE' | 'COUNTER'; labelKeys: string[] }

// ---- alerts ----
export type XpConditionType = 'METRIC_THRESHOLD' | 'LOG_COUNT' | 'HEARTBEAT_MISSING' | 'METRIC_ANOMALY' | 'FORECAST'
  | 'APM_ERROR_RATE' | 'APM_LATENCY' | 'APM_OUTSIDE_ERRORS';
export type XpRuleSeverity = 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW';
export interface XpAlertRule {
  id?: number; version?: number; name: string; enabled: boolean; severity: XpRuleSeverity;
  scope: { accountIds: number[]; instanceIds?: string[]; tag?: string };
  condition: {
    type: XpConditionType; metric?: string; filters?: XpMetricFilter[]; query?: string;
    agg?: 'avg' | 'min' | 'max' | 'sum' | 'p95' | 'count'; window: string; op: '>' | '>=' | '<' | '<='; value?: number;
    for: string; noData: 'ALERT' | 'OK' | 'KEEP'; forecastDays?: number;
  };
  grouping: { by: string[]; dedupeWindow: string };
  /** emailRecipients: who the rule's email goes to instead of its default, the account's primary user. */
  routing: { channelIds: number[]; createTicket: boolean; runbookUrl?: string; emailRecipients?: XpEmailRecipients };
}
/** Who one alert emails: team members by user id (their current address is used) and other addresses. */
export interface XpEmailRecipients { userIds: number[]; emails: string[] }
/**
 * A team member who can be picked to receive an account's alert email. you: the signed-in user. primary: the account's
 * primary user, who gets an alert's email while nobody is chosen for it.
 */
export interface XpRecipientCandidate { userId: number; name: string; email: string; you: boolean; primary: boolean }
/**
 * One firing in a backtest. from: first breaching evaluation; firedAt: when it fired (after "for"); to: recovery, or
 * the end of the range when ongoing. peak: worst value (highest for >, lowest for <; null when only missing data).
 * notified is false for a repeat inside the dedupe window and for a quick re-open, which alerting does not send either.
 */
export interface XpFiring { from: string; firedAt?: string; to: string; group: Record<string, string>; peak: number | null; ongoing?: boolean; notified?: boolean }
/** Alert backtest: the rule replayed once a minute with live alerting's queries, state machine and dedupe. */
export interface XpAlertPreview {
  firings: XpFiring[]; evaluatedPoints: number; wouldNotify: number;
  from?: string; to?: string; op?: string; threshold?: number; groups?: number; resolved?: number; suppressedRepeats?: number; quietReopens?: number;
  /** The value the rule compared with its threshold, minute by minute ([epochMs, value]), for the groups most worth seeing. */
  series?: { group: string; points: [number, number][] }[];
  notes?: string[];
}
export interface XpIncident {
  id: number; accountId: number; title: string; severity: XpRuleSeverity; state: 'OPEN' | 'ACKED' | 'SNOOZED' | 'RESOLVED';
  openedAt: string; resolvedAt?: string; ackBy?: string; ruleIds: number[]; instanceIds: string[]; summary: string;
  timeline: { ts: string; kind: string; text: string }[];
}
export interface XpIncidentAction { comment?: string; snoozeUntil?: string }
export interface XpSilence { id?: number; accountId: number; matcher: { instanceIds?: string[]; ruleIds?: number[]; severity?: string[] }; startsAt: string; endsAt: string; reason: string }
export interface XpChannelInput { id?: number; accountId: number; kind: 'EMAIL' | 'SLACK' | 'TEAMS' | 'GOOGLE_CHAT' | 'WEBHOOK'; name: string; config: { to?: string[]; url?: string } }
export interface XpChannel { id: number; accountId: number; kind: XpChannelInput['kind']; name: string; configured: true; summary: string; warning?: string; signingSecret?: string }
/** A change ingest token (Setup > Sources). `token` is present only in the response that creates it. */
/** One row of the Overview "What changed" feed: a stored deploy/config change (EXTERNAL) or a change seen on a host (HOST). */
export interface XpChangeFeedItem {
  ts: string; accountId: number; origin: 'EXTERNAL' | 'HOST'; kind: string; title: string; instanceId?: string;
  service?: string; version?: string; status?: string; source?: string; actor?: string; url?: string; changeId?: string;
}
export interface XpChangeToken { id: number; accountId: number; name: string; prefix: string; createdAt: string; createdBy?: string; lastUsedAt?: string; token?: string }

// ---- host security rules (Setup > Sources) ----
export interface XpHostSecurityAllowEntry { value: string; note?: string | null }
export interface XpHostSecurityAllowList { cidrs: XpHostSecurityAllowEntry[]; users: XpHostSecurityAllowEntry[] }
export type XpHostSecurityHostStatus = 'COVERED' | 'NO_AUTH_LOGS' | 'NOT_COVERED_T0' | 'AGENT_NOT_REPORTING' | 'NOT_AWS' | 'RULES_NOT_RUN' | 'UNKNOWN';
export interface XpHostSecurityHost { instanceId: string; region?: string; status: XpHostSecurityHostStatus; message?: string }
export interface XpHostSecurityCoverage {
  status: 'COVERED' | 'PARTIAL' | 'NOT_COVERED' | 'RULES_NOT_RUN' | 'NO_HOSTS' | 'UNKNOWN';
  ipRules: 'JUDGED' | 'CANNOT_JUDGE' | 'UNKNOWN'; ipRulesMessage?: string;
  hostCount: number; coveredCount: number; notCoveredCount: number; unknownCount: number;
  message: string; checkedAt: string; hosts: XpHostSecurityHost[];
  /** Latest rule run: OK, FAILED (a read failed), NOT_RUN (none in the last 10 minutes) or UNKNOWN; absent when no host sends auth logs. */
  rulesRun?: 'OK' | 'FAILED' | 'NOT_RUN' | 'UNKNOWN'; rulesRunMessage?: string; lastRunAt?: string;
}
/** Only `enabled` is sent while the host rules are off. */
export interface XpHostSecurity {
  enabled: boolean; notificationsEnabled?: boolean; rules?: { key: string; title: string; severity: 'CRITICAL' | 'HIGH' | 'MEDIUM' | 'LOW' }[];
  allowList?: XpHostSecurityAllowList; coverage?: XpHostSecurityCoverage;
}

// ---- insights, health, trust ----
export interface XpHealthScore { score: number | null; lanes: XpLane[]; asOf: string; explanation: string[] }
export interface XpInsight {
  id: string; kind: 'NARRATIVE' | 'ANOMALY' | 'WHAT_CHANGED' | 'COST' | 'RIGHTSIZING' | 'NEW_PATTERN';
  severity: 'INFO' | 'LOW' | 'MEDIUM' | 'HIGH'; title: string; body: string; accountId: number; instanceId?: string;
  evidence: XpEvidence[]; confidence: 'HIGH' | 'MEDIUM' | 'LOW'; asOf: string;
}
export interface XpForecast { accountId: number; instanceId: string; resource: string; metric: string; daysToFull: number | null; intervalDays: [number, number] | null; r2: number; message: string }
export interface XpTrustPanel {
  collected: string[]; neverCollected: string[]; redaction: { rule: string; example: string }[];
  where: { hotRegion: string; hotDays: number; archiveBucket?: string; archiveRegion?: string; kms?: string };
  access: string[]; controls: string[];
  permissionsDiff: { archiveRole: string[]; connectionRoleNote: string; connectionRoleGrants: string[]; noRunCommand: string };
  templateSha256?: string;
}
export interface XpSavedView { id?: number; name: string; kind: 'LOGS' | 'METRICS' | 'HOSTS'; shared: boolean; state: Record<string, unknown> }
export interface XpAuditEntry { ts: string; userId: number; accountId: number | null; action: string; target?: string; ip?: string }

// ---- setup ----
export interface XpSetupRegion {
  region: string; candidateInstances: number; stackState: 'NONE' | 'DEPLOYING' | 'OK' | 'FAILED'; targetMode: XpTargetMode;
  covered: number; reporting: number;
  /** True when this region has a persisted target rule. Absent only on older API responses. */
  configured?: boolean;
  /** The complete persisted target set for INSTANCES mode, including IDs not in the current inventory. */
  targetInstanceIds?: string[];
  /** True while a replacement saved by Manage has not been confirmed as applied by AWS. */
  pendingTargetChange?: boolean;
  /** Opaque compare-and-set token. Manage sends it back so stale drafts cannot replace newer targets. */
  targetRevision?: string;
  /** The exact persisted target rule for TAG mode. */
  tagKey?: string;
  tagValue?: string;
}
export interface XpSetupOverview {
  state: XpAccountState; demo: boolean; homeRegion?: string; bucket?: { name: string; region: string; mode: 'CREATE' | 'EXISTING' };
  archive?: { state: 'OFF' | 'OK' | 'FAILING'; failures: number; lastError?: string; watermark?: string };
  regions: XpSetupRegion[];
  instances: { total: number; ssmManaged: number; inScope: number; enrolled: number; reporting: number; notCovered: number };
  coveragePct: number; lastDataAt: string | null;
  /** Application tracing (eBPF) on covered Linux servers; absent from older backends, which means on. */
  appTracing?: boolean;
  /** Connected traces: the tracer adds a W3C traceparent header to outgoing plain-HTTP requests. Off unless turned on. */
  traceHeaders?: boolean;
}
export interface XpInstanceCandidate {
  instanceId: string; name: string; region: string; platform?: 'LINUX' | 'WINDOWS'; state: string; tags: Record<string, string>;
  ssmManaged: boolean | null; inScope: boolean; collectionLevel: XpCollectionLevel;
  agent: {
    version?: string; lastSeenAt?: string; status: XpAgentStatus;
    /** From the install document's last report: whether application tracing runs, and why not. */
    tracing?: { state: string; reason?: string };
    /** The last install run: its release, ok or failed, and what failed. */
    install?: { release?: string; result: 'ok' | 'failed'; detail?: string; at?: string };
  };
}
/** Why the last read of an Azure subscription's VM list failed, in XamOps' own words. */
export interface XpAzureProblem { code: 'SIGN_IN' | 'ACCESS' | 'THROTTLED' | 'UNAVAILABLE'; message: string }
/** One VM of an Azure subscription, as XamOps last listed it. A VM the plan names but Azure no longer lists has no name. */
export interface XpAzureVm {
  hostId: string; vmId: string; name?: string; resourceGroup?: string; location: string; size?: string;
  osType?: string; powerState?: string; planned: boolean; collectionLevel?: XpCollectionLevel;
  agent: XpInstanceCandidate['agent']; portalUrl?: string;
}
/**
 * Setup for an Azure connection. `agentRelease` is null while this XamOps server names no release for Azure VMs (the
 * installer then changes nothing); `commands` is absent until the plan names a VM.
 */
export interface XpAzureSetup {
  state: XpAccountState; subscriptionId: string; listedAt?: string; listComplete: boolean; problem?: XpAzureProblem;
  agentRelease?: string; vms: XpAzureVm[];
  /**
   * `cloudShell` is absent when no VM of the plan can be named in it; `notInCommand` names the planned VMs it leaves out
   * (not in Azure's list yet, or names it cannot quote), which take `onVm` instead. Older servers send no `notInCommand`.
   */
  commands?: { scriptUrl: string; cloudShell?: string; onVm: string; uninstall: string; notInCommand?: string[] };
}
export interface XpBucketCandidate {
  name: string; region: string; encryption: 'NONE' | 'SSE_S3' | 'SSE_KMS' | 'UNKNOWN'; versioning: boolean | null; publicAccessBlocked: boolean | null;
  lifecycleHasXamPulseRule: boolean | null; recommended: boolean; issues: { code: string; level: 'BLOCK' | 'WARN'; message: string }[];
}
export interface XpRetention { hotDays: number; iaAfterDays: number; glacierIrAfterDays: number; expireAfterDays: number }
export type XpTargetMode = 'INSTANCES' | 'ALL_MANAGED' | 'TAG';
export interface XpSetupPlanRequest {
  bucket: { mode: 'CREATE' | 'EXISTING'; name?: string; region: string };
  kms: { mode: 'CREATE' | 'CUSTOMER_KEY' | 'AWS_MANAGED'; keyArn?: string };
  homeRegion: string;
  regions: { region: string; targetMode: XpTargetMode; instanceIds?: string[]; tagKey?: string; tagValue?: string; confirmAllManaged?: boolean }[];
  retention: XpRetention; sources: { system: boolean; docker: boolean; custom: { path: string; parser?: string }[] };
}
export interface XpSetupPlanResponse {
  planId: string;
  preview: {
    resources: string[]; iamActions: string[]; neverCollected: string[];
    customerSnippets?: { bucketPolicy: string; kmsGrant?: string; lifecycleJson: string };
    customerCostEstimate: { s3Usd: number; kmsUsd: number; notes: string[] };
    connectionRoleGrants: string[]; templateSha256: string; templateUrl: string;
  };
  stacks: XpStackLink[];
  warnings: string[];
}
export interface XpStackStatus { region: string; kind: 'GLOBAL' | 'REGIONAL'; stackName: string; status: string; reason?: string; events: string[]; outputs?: Record<string, string> }
export interface XpChecklistCheck { id: string; region?: string; label: string; state: 'OK' | 'WAIT' | 'FAIL'; hint?: string; docUrl?: string }
export interface XpVerifyResponse { checks: XpChecklistCheck[] }
export interface XpDisconnectRequest { purgeHotData: boolean; confirm: 'DISCONNECT' }
export interface XpDisconnectResponse { jobId: string; stackDeletionLinks: { region: string; url: string }[] }
export interface XpLogSource { id?: number; kind: 'SYSTEM' | 'DOCKER' | 'CUSTOM'; paths: string[]; parser?: string; enabled: boolean; redaction?: { rule: string; pattern: string }[] }
export interface XpDemoStatus { demo: boolean; seededAt?: string; hosts: number; message: string }
export interface XpCollectionUpdate { enabled: boolean; level: XpCollectionLevel; sources?: string[] }
/** Replacement-only target request used by Manage existing. */
export interface XpRegionPlanRequest {
  targetMode: XpTargetMode; instanceIds?: string[]; tagKey?: string; tagValue?: string; confirmAllManaged?: boolean;
  expectedTargetRevision?: string;
}
/** The target a region uses again after "Restore deployed target": exactly what its AWS stack runs. */
export interface XpTargetRestoreResult {
  region: string; targetMode: XpTargetMode; instanceIds?: string[]; tagKey?: string; tagValue?: string;
}
export interface XpAddInstancesRequest {
  instanceIds: string[];
  /** Selected instances in a tag-targeted region to add by instance ID next to the tag rule, instead of by adding the tag. */
  byInstanceId?: string[];
}
export type XpAddInstancesActionKind = 'APPROVE_STACK' | 'APPLY_TAG' | 'APPLY_TAG_AND_APPROVE_STACK';
export interface XpAddInstancesAction {
  region: string; kind: XpAddInstancesActionKind; instanceIds: string[];
  tagKey?: string; tagValue?: string; stackLink?: XpStackLink;
}
export interface XpAddInstancesResponse {
  retainedInScope: number; selectedNew: number; alreadyInScope: number; inScopeAfterSave: number;
  actions: XpAddInstancesAction[];
}
/** XamOps applying a region's saved target to its AWS stack itself (POST regions/{region}/stack/apply). */
export interface XpStackApplyResult {
  /**
   * PREPARING: AWS is still preparing changeSet, call applyStack again with it; APPLYING: AWS accepted it (follow
   * stack-status); ALREADY_APPLIED: nothing to change; APPROVE_IN_AWS: use stackLink.
   */
  status: 'PREPARING' | 'APPLYING' | 'ALREADY_APPLIED' | 'APPROVE_IN_AWS';
  /** PREPARING: the change set to continue with. */
  changeSet?: string;
  region: string; stackName: string;
  changes: { logicalId: string; action: string; what: string }[];
  reason?: string;
  /** APPROVE_IN_AWS: the console path; for a home stack its parameters include the one-time grant. */
  stackLink?: XpStackLink;
}
export interface XpStackLink {
  region: string; kind: 'GLOBAL' | 'REGIONAL'; stackName: string;
  /** Set when the stack does not exist yet (action CREATE). */
  quickCreateUrl?: string;
  action?: 'CREATE' | 'UPDATE';
  /** Set when the stack already exists (action UPDATE): console Update stack flow. */
  updateUrl?: string;
  /** UPDATE only: the parameters to change; '' means clear. Others keep their previous value. */
  parameters?: Record<string, string>;
  /** UPDATE only: the template to replace the stack's template with (an older one can ignore new parameters). */
  templateUrl?: string;
}

// ---------------------------------------------------------------- EC2 (AWS view, no agent)

export interface XpEc2Volume { volumeId: string; device?: string; type: string; sizeGiB: number; iops?: number; throughputMiBps?: number; encrypted: boolean; deleteOnTermination: boolean }
export interface XpEc2Finding { severity: 'CRITICAL' | 'WARNING' | 'INFO'; title: string; detail: string }
export interface XpEc2ScheduledEvent { code: string; description?: string; notBefore?: string; notAfter?: string }
/** What AWS knows about the instance, from free EC2/Auto Scaling APIs. */
export interface XpEc2Facts {
  instanceId: string; region: string; name: string; state?: string;
  instanceType: string; vcpus?: number; memoryMiB?: number; architecture?: string; platform?: string;
  burstable: boolean; cpuCredits?: string; networkPerformance?: string; ebsBaselineIops?: number; ebsBaselineMbps?: number;
  availabilityZone?: string; vpcId?: string; subnetId?: string; privateIp?: string; publicIp?: string;
  amiId?: string; amiName?: string; amiCreatedAt?: string; launchTime?: string;
  lifecycle: string; autoScalingGroup?: string; autoScalingLifecycleState?: string;
  iamInstanceProfile?: string; securityGroups: string[]; imdsV2Required: boolean; ebsOptimized: boolean; detailedMonitoring: boolean;
  tags: Record<string, string>; volumes: XpEc2Volume[]; status: { system: string; instance: string };
  scheduledEvents: XpEc2ScheduledEvent[]; findings: XpEc2Finding[]; fetchedAt: string;
}
/** CloudWatch data in operator units; source REFRESH = fetched now (billed), STORED = earlier fetches (free). */
export interface XpCloudWatchView {
  instanceId: string; region?: string; from: string; to: string; periodSec: number;
  instance: Record<string, [number, number][]>; volumes: Record<string, Record<string, [number, number][]>>;
  source: 'REFRESH' | 'STORED'; lastFetchedAt?: string; metricsRequested?: number; estimatedCostUsd?: number; note?: string;
}

// ---- infrastructure visibility and coverage ----
/** How XamPulse knows a resource. Separate from health: a discovered resource has no health at all. */
export type XpVisibility = 'MONITORED' | 'OBSERVED' | 'DISCOVERED' | 'STALE' | 'OFFLINE' | 'UNKNOWN';
export type XpInfraEntity = 'INFRASTRUCTURE' | 'CONTAINER' | 'SERVICE' | 'DEPENDENCY';
export interface XpInfraResource {
  key: string; accountId: number; awsAccountId?: string; resourceId: string; name: string; resourceType: string; entity: XpInfraEntity;
  region?: string; availabilityZone?: string; awsState?: string; visibility: XpVisibility;
  /** EC2 only: CONNECTED, STALE, PENDING, REMOVED, NOT_INSTALLED. */
  agentStatus?: string;
  /** Only for MONITORED resources, from measured telemetry. */
  health?: XpHealth; cpuPct?: number; memPct?: number; lastSeen?: string;
  telemetryAvailable: boolean; telemetry: string[]; missing: string[]; why: string; discoveredAt?: string;
  parentKey?: string; instanceType?: string; vpcId?: string; tags?: Record<string, string>; details?: Record<string, string>;
  ssmOnline?: boolean; source: 'AWS_INVENTORY' | 'AGENT';
}
export interface XpInfraRelation { from: string; to: string; kind: string; source: 'AWS_METADATA' | 'AGENT' | 'OBSERVED_TRAFFIC'; evidence: string }
export interface XpInfraCategory {
  category: string; label: string; total: number; monitored: number; observed: number; discovered: number; stale: number; offline: number; unknown: number;
  /** Monitored over this category's own total; absent where XamPulse cannot monitor the category (note says why). */
  coveragePct?: number; running?: number; runningCoveragePct?: number; note?: string;
}
export interface XpInfrastructure {
  asOf: string; inventoryAsOf: Record<string, string>; coverage: XpInfraCategory[];
  agents: { reporting: number; stale: number; pending: number; removed: number };
  resources: XpInfraResource[]; relations: XpInfraRelation[];
  observation: { available: boolean; note: string };
  /** Process groups on monitored hosts, from the agent's latest process scrape (busiest 15 per host). */
  processes?: XpInfraProcess[];
  /** Open, acknowledged or snoozed incidents, on the resources they fire on. */
  problems?: XpInfraProblem[];
  /** TCP connections agents saw in the last 72 hours, client to server (one entry per flow). */
  connections?: XpInfraConnection[];
}
/**
 * A connection an agent saw. Keys are resource keys when the other end is known (the same host for a process on it);
 * labels say what it is in words ("orders", "10.0.3.4", "Internet"). active: seen in the last 15 minutes.
 */
export interface XpInfraConnection {
  clientKey?: string; clientProcess?: string; clientContainer?: string; clientLabel: string;
  serverKey?: string; serverProcess?: string; serverContainer?: string; serverLabel: string;
  port: number; count: number; lastSeen: string; active: boolean; evidence: string;
}
/** The processes of one name on one monitored host. cpuPct/memPct absent when not reported (never 0). */
export interface XpInfraProcess {
  key: string; hostKey: string; accountId: number; instanceId: string; name: string; user?: string; count: number;
  cpuPct?: number; memPct?: number; lastSeen: string;
  /** Where they run (agent 1.4.3 and later): a Docker container, or the systemd service of host processes. */
  container?: string; unit?: string;
}
export interface XpInfraProblem { resourceKey: string; incidentId: number; title: string; severity: string; state: string; openedAt: string }

/**
 * A built-in (predefined) alert as one account runs it: what it watches with the threshold in force, its severity,
 * on or off, email on or off, and its threshold with the default and the range allowed (null for an alert without
 * one). customized: the account changed it from the defaults.
 */
export interface XpPredefinedAlert {
  accountId: number; key: string; title: string; description: string; severity: string; enabled: boolean; email: boolean;
  threshold: number | null; defaultThreshold: number | null; unit: string | null; min: number | null; max: number | null; customized: boolean;
  /** Who the alert's email goes to, when chosen for it; absent or null: the account's primary user. */
  emailRecipients?: XpEmailRecipients | null;
  /** Whether the alert runs when the account never changed it (the noisier application alerts start off); absent: on. */
  defaultEnabled?: boolean;
}
/** emailRecipients with nobody on it puts the alert back on its default, the account's primary user. */
export interface XpPredefinedAlertUpdate { enabled?: boolean; email?: boolean; threshold?: number; emailRecipients?: XpEmailRecipients }
