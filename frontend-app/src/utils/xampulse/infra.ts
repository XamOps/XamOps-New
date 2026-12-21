/**
 * Infrastructure visibility: what each state means, how resources are filtered, and the topology the evidence
 * supports. Visibility (how XamPulse knows a resource) is never health: only a MONITORED resource has health.
 */
import type { XpInfraRelation, XpInfraResource, XpInfrastructure, XpVisibility } from '../../types/xampulse';
import { isAzureHost } from './hostIds';

export const VISIBILITY: Record<XpVisibility, { label: string; tone: 'ok' | 'info' | 'nodata' | 'warn' | 'crit'; means: string }> = {
  MONITORED: { label: 'Monitored', tone: 'ok', means: 'An XamPulse agent is reporting telemetry.' },
  OBSERVED: { label: 'Observed', tone: 'info', means: 'Seen as a dependency of a monitored resource; no direct telemetry.' },
  DISCOVERED: { label: 'Discovered', tone: 'nodata', means: 'Known from AWS metadata only; no XamPulse telemetry.' },
  STALE: { label: 'Stale', tone: 'warn', means: 'Was reporting, and has stopped sending telemetry.' },
  OFFLINE: { label: 'Offline', tone: 'crit', means: 'Its cloud reports it stopped, deallocated or shutting down.' },
  UNKNOWN: { label: 'Unknown', tone: 'nodata', means: 'Not enough information to tell.' },
};

export const VISIBILITY_ORDER: XpVisibility[] = ['MONITORED', 'OBSERVED', 'STALE', 'DISCOVERED', 'OFFLINE', 'UNKNOWN'];

export const TYPE_LABEL: Record<string, string> = {
  EC2_INSTANCE: 'EC2 instance', EBS_VOLUME: 'EBS volume', RDS_INSTANCE: 'RDS database', DYNAMODB_TABLE: 'DynamoDB table',
  ELASTICACHE: 'ElastiCache', LOAD_BALANCER: 'Load balancer', TARGET_GROUP: 'Target group', VPC: 'VPC', SUBNET: 'Subnet',
  NAT_GATEWAY: 'NAT gateway', INTERNET_GATEWAY: 'Internet gateway', LAMBDA_FUNCTION: 'Lambda function', EKS_CLUSTER: 'EKS cluster',
  ECS_CLUSTER: 'ECS cluster', ECS_SERVICE: 'ECS service', CONTAINER: 'Container', SERVICE: 'Detected service', PEER: 'Unknown peer',
};

/**
 * A resource's type in words. Every host is an EC2_INSTANCE inside the map (that type keys its containers, processes
 * and connections), so an Azure VM is told apart by its host id.
 */
export function typeLabel(r: Pick<XpInfraResource, 'resourceType' | 'resourceId'>): string {
  return r.resourceType === 'EC2_INSTANCE' && isAzureHost(r.resourceId) ? 'Azure VM' : TYPE_LABEL[r.resourceType] ?? r.resourceType;
}

/** The type filter's words for a type, from the resources it would show: hosts are EC2 instances, Azure VMs or both. */
export function typeOptionLabel(type: string, resources: Pick<XpInfraResource, 'resourceType' | 'resourceId'>[]): string {
  if (type !== 'EC2_INSTANCE') return TYPE_LABEL[type] ?? type;
  const hosts = resources.filter((r) => r.resourceType === type);
  const azure = hosts.filter((r) => isAzureHost(r.resourceId)).length;
  return azure === 0 ? TYPE_LABEL[type] : azure === hosts.length ? 'Azure VM' : 'Server (EC2 instance or Azure VM)';
}

export const AGENT_LABEL: Record<string, string> = {
  CONNECTED: 'Connected', CHECK_IN_LATE: 'Reporting, check-in late', STALE: 'Not reporting', PENDING: 'Enrolling', REMOVED: 'Removed', NOT_INSTALLED: 'Not installed',
};

export type InfraFilter = 'all' | 'MONITORED' | 'OBSERVED' | 'DISCOVERED' | 'AGENT_OFFLINE' | 'OFFLINE';
/** entity: which kind of thing is listed; counts never mix AWS resources, containers and detected services. */
export interface InfraQuery { status: InfraFilter; region: string; type: string; account: string; q: string; entity: '' | XpInfraResource['entity'] }
export const ALL: InfraQuery = { status: 'all', region: '', type: '', account: '', q: '', entity: '' };

/** "Agent offline" = an agent exists but is not reporting (stale), or the instance is stopped with an agent on it. */
export function matchesStatus(r: XpInfraResource, status: InfraFilter): boolean {
  if (status === 'all') return true;
  if (status === 'AGENT_OFFLINE') return r.visibility === 'STALE' || (r.visibility === 'OFFLINE' && !!r.agentStatus && r.agentStatus !== 'NOT_INSTALLED');
  return r.visibility === status;
}

export function filterResources(rs: XpInfraResource[], f: InfraQuery): XpInfraResource[] {
  const q = f.q.trim().toLowerCase();
  return rs.filter((r) => matchesStatus(r, f.status)
    && (!f.entity || r.entity === f.entity)
    && (!f.region || r.region === f.region)
    && (!f.type || r.resourceType === f.type)
    && (!f.account || String(r.accountId) === f.account)
    && (!q || `${r.name} ${r.resourceId} ${r.instanceType ?? ''} ${Object.values(r.tags ?? {}).join(' ')}`.toLowerCase().includes(q)));
}

export function statusCounts(rs: XpInfraResource[]): Record<InfraFilter, number> {
  const out: Record<InfraFilter, number> = { all: rs.length, MONITORED: 0, OBSERVED: 0, DISCOVERED: 0, AGENT_OFFLINE: 0, OFFLINE: 0 };
  rs.forEach((r) => {
    (['MONITORED', 'OBSERVED', 'DISCOVERED', 'AGENT_OFFLINE', 'OFFLINE'] as InfraFilter[]).forEach((s) => { if (matchesStatus(r, s)) out[s] += 1; });
  });
  return out;
}

/** Discovered EC2 instances that can be onboarded now: running, no agent, Systems Manager online. */
export function enableable(r: XpInfraResource): boolean {
  // Deep monitoring installs through AWS Systems Manager: an Azure VM gets its agent from Setup's Cloud Shell command.
  return r.resourceType === 'EC2_INSTANCE' && !isAzureHost(r.resourceId) && r.awsState === 'running'
    && (r.agentStatus === 'NOT_INSTALLED' || r.agentStatus === 'REMOVED') && r.ssmOnline === true;
}

/** Relations touching a resource, split by direction, with the other end resolved. */
export function relationsOf(x: XpInfrastructure, key: string): { rel: XpInfraRelation; other: XpInfraResource; outgoing: boolean }[] {
  const byKey = new Map(x.resources.map((r) => [r.key, r]));
  return x.relations.filter((rel) => rel.from === key || rel.to === key).flatMap((rel) => {
    const other = byKey.get(rel.from === key ? rel.to : rel.from);
    return other ? [{ rel, other, outgoing: rel.from === key }] : [];
  });
}

// ---- map: networks overview, then one network at a time ----

/** Network plumbing: real, but drawing it buries the instances people are looking for. Counted, not drawn. */
const PLUMBING = new Set(['VPC', 'SUBNET', 'NAT_GATEWAY', 'INTERNET_GATEWAY', 'TARGET_GROUP']);
const DATABASES = new Set(['RDS_INSTANCE', 'DYNAMODB_TABLE', 'ELASTICACHE']);
export const ASG_TAG = 'aws:autoscaling:groupName';

/**
 * The VPC a resource is in: its own VPC id; for a container or detected service, its host's; for an EBS volume
 * (the inventory gives volumes no VPC), the instance it is attached to.
 */
export function vpcKeyOf(x: XpInfrastructure, r: XpInfraResource, byKey = new Map(x.resources.map((e) => [e.key, e]))): string | null {
  if (r.vpcId) return `${r.accountId}:VPC:${r.vpcId}`;
  const attachedTo = r.resourceType === 'EBS_VOLUME' ? r.details?.['Attached to'] : undefined;
  const parentKey = attachedTo ? `${r.accountId}:EC2_INSTANCE:${attachedTo}` : r.parentKey;
  const parent = parentKey ? byKey.get(parentKey) : undefined;
  return parent && parent !== r && parent.resourceType !== 'VPC' ? vpcKeyOf(x, parent, byKey) : null;
}

/** One network: a VPC, or everything a region has outside any VPC (its key starts with "novpc:"). */
export interface NetworkSummary {
  key: string; accountId: number; region: string; vpc?: XpInfraResource; label: string;
  ec2: number; monitored: number; stale: number; discovered: number; offline: number;
  databases: number; loadBalancers: number; containers: number; services: number; serverless: number; plumbing: number; other: number;
  /** Monitored instances over instances in this network; null when it has none. */
  coveragePct: number | null;
}

export function networkKeyFor(x: XpInfrastructure, r: XpInfraResource, byKey?: Map<string, XpInfraResource>): string {
  return vpcKeyOf(x, r, byKey) ?? `novpc:${r.accountId}:${r.region ?? 'unknown'}`;
}

/** Networks with something in them, busiest and best-monitored first; the no-VPC group of each region last. */
export function networkSummaries(x: XpInfrastructure, resources: XpInfraResource[]): NetworkSummary[] {
  const byKey = new Map(x.resources.map((e) => [e.key, e]));
  const out = new Map<string, NetworkSummary>();
  // Unknown peers are addresses seen in traffic, not part of any network XamOps knows: they are not counted here.
  resources.filter((r) => r.resourceType !== 'VPC' && r.entity !== 'DEPENDENCY').forEach((r) => {
    const key = networkKeyFor(x, r, byKey);
    let n = out.get(key);
    if (!n) {
      const vpc = key.startsWith('novpc:') ? undefined : byKey.get(key);
      n = { key, accountId: r.accountId, region: r.region ?? 'unknown', vpc, label: vpc ? (vpc.name !== vpc.resourceId ? vpc.name : vpc.resourceId) : 'Not in a VPC',
        ec2: 0, monitored: 0, stale: 0, discovered: 0, offline: 0, databases: 0, loadBalancers: 0, containers: 0, services: 0, serverless: 0, plumbing: 0, other: 0, coveragePct: null };
      out.set(key, n);
    }
    if (r.resourceType === 'EC2_INSTANCE') {
      n.ec2 += 1;
      if (r.visibility === 'MONITORED') n.monitored += 1;
      else if (r.visibility === 'STALE') n.stale += 1;
      else if (r.visibility === 'OFFLINE') n.offline += 1;
      else n.discovered += 1;
    } else if (DATABASES.has(r.resourceType)) n.databases += 1;
    else if (r.resourceType === 'LOAD_BALANCER') n.loadBalancers += 1;
    else if (r.resourceType === 'CONTAINER') n.containers += 1;
    else if (r.resourceType === 'SERVICE') n.services += 1;
    else if (['LAMBDA_FUNCTION', 'ECS_SERVICE', 'ECS_CLUSTER', 'EKS_CLUSTER'].includes(r.resourceType)) n.serverless += 1;
    else if (PLUMBING.has(r.resourceType)) n.plumbing += 1;
    else n.other += 1;
  });
  const list = Array.from(out.values());
  list.forEach((n) => { n.coveragePct = n.ec2 ? Math.round((1000 * n.monitored) / n.ec2) / 10 : null; });
  return list.sort((a, b) => Number(a.key.startsWith('novpc:')) - Number(b.key.startsWith('novpc:'))
    || b.monitored - a.monitored || b.ec2 - a.ec2 || a.label.localeCompare(b.label) || a.region.localeCompare(b.region));
}

/** A host card in a network: the instance, and what the agent sees running on it. */
export interface HostCard {
  host: XpInfraResource;
  containers: { container: XpInfraResource; services: XpInfraResource[] }[];
  /** Software found from a listening port rather than a container. */
  services: XpInfraResource[];
  volumes: XpInfraResource[];
}
/** Instances of one Auto Scaling group (three or more), shown as one card until expanded. */
export interface GroupCard { name: string; hosts: HostCard[]; monitored: number }
export interface NetworkModel { hosts: HostCard[]; groups: GroupCard[]; data: XpInfraResource[]; other: XpInfraResource[] }

const HOST_ORDER: Record<string, number> = { MONITORED: 0, STALE: 1, DISCOVERED: 2, OBSERVED: 3, UNKNOWN: 4, OFFLINE: 5 };

/**
 * One network laid out by what contains what, from relations only: each instance with its containers (reported by
 * its agent) and the software they run; databases and load balancers; anything else counted. Monitored hosts first.
 */
export function networkModel(x: XpInfrastructure, resources: XpInfraResource[], networkKey: string): NetworkModel {
  const byKey = new Map(x.resources.map((e) => [e.key, e]));
  const inNet = resources.filter((r) => !PLUMBING.has(r.resourceType) && networkKeyFor(x, r, byKey) === networkKey);
  const keys = new Set(inNet.map((r) => r.key));
  const children = (from: string, kinds: (kind: string) => boolean) => x.relations
    .filter((rel) => rel.from === from && kinds(rel.kind) && keys.has(rel.to)).map((rel) => byKey.get(rel.to)).filter((r): r is XpInfraResource => !!r);
  const card = (host: XpInfraResource): HostCard => ({
    host,
    containers: children(host.key, (k) => k === 'runs container')
      .map((c) => ({ container: c, services: children(c.key, (k) => k === 'runs') })).sort((a, b) => a.container.name.localeCompare(b.container.name)),
    services: children(host.key, (k) => k.startsWith('listens on')),
    volumes: children(host.key, (k) => k === 'attached volume'),
  });
  const hosts = inNet.filter((r) => r.resourceType === 'EC2_INSTANCE')
    .sort((a, b) => HOST_ORDER[a.visibility] - HOST_ORDER[b.visibility] || a.name.localeCompare(b.name)).map(card);
  const byGroup = new Map<string, HostCard[]>();
  hosts.forEach((h) => { const g = h.host.tags?.[ASG_TAG]; if (g) byGroup.set(g, [...(byGroup.get(g) ?? []), h]); });
  const groups: GroupCard[] = Array.from(byGroup.entries()).filter(([, list]) => list.length >= 3)
    .map(([name, list]) => ({ name, hosts: list, monitored: list.filter((h) => h.host.visibility === 'MONITORED').length }))
    .sort((a, b) => b.monitored - a.monitored || a.name.localeCompare(b.name));
  const grouped = new Set(groups.flatMap((g) => g.hosts.map((h) => h.host.key)));
  return {
    hosts: hosts.filter((h) => !grouped.has(h.host.key)),
    groups,
    data: inNet.filter((r) => DATABASES.has(r.resourceType) || r.resourceType === 'LOAD_BALANCER').sort((a, b) => a.name.localeCompare(b.name)),
    other: inNet.filter((r) => ['LAMBDA_FUNCTION', 'ECS_SERVICE', 'ECS_CLUSTER', 'EKS_CLUSTER'].includes(r.resourceType)),
  };
}

export const formatPct1 = (v: number | null | undefined): string => (v == null ? '—' : `${v.toFixed(v % 1 === 0 ? 0 : 1)}%`);
