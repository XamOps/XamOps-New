/**
 * Infrastructure layers: what runs on what, one tier at a time. Services run in containers or on hosts, processes and
 * containers run on hosts, hosts sit in Availability Zones. Built only from the response: AWS metadata, agent
 * telemetry and open incidents. Nothing is inferred, and a host without an agent shows nothing running on it.
 */
import type { XpHealth, XpInfraConnection, XpInfraProblem, XpInfraProcess, XpInfraResource, XpInfrastructure, XpVisibility } from '../../types/xampulse';
import { AGENT_LABEL } from './infra';
import { formatPct } from './format';

export type Tier = 'services' | 'processes' | 'containers' | 'hosts' | 'zones';

export interface TierDef { id: Tier; label: string; one: string; many: string; means: string }

/** Top to bottom: what users run, down to where it runs. */
export const TIERS: TierDef[] = [
  { id: 'services', label: 'Services', one: 'Service', many: 'services', means: 'Software XamPulse recognised on monitored hosts, from container images and listening ports.' },
  { id: 'processes', label: 'Processes', one: 'Process group', many: 'process groups', means: "Processes on monitored hosts, grouped by name, from the agent's latest scrape. At collection level T1 only processes using about 1% or more of CPU or memory are sent." },
  { id: 'containers', label: 'Containers', one: 'Container', many: 'containers', means: 'Docker containers the agents report on monitored hosts.' },
  { id: 'hosts', label: 'Hosts', one: 'Host', many: 'hosts', means: 'EC2 instances, monitored or not. Only a monitored host has health.' },
  { id: 'zones', label: 'Zones', one: 'Zone', many: 'zones', means: 'The Availability Zones hosts run in; the Region alone when AWS did not give the zone.' },
];
export const TIER_IDS = TIERS.map((t) => t.id);
export const tierDef = (t: Tier): TierDef => TIERS.find((d) => d.id === t) as TierDef;

export interface LayerNode {
  key: string; tier: Tier; name: string; sub: string;
  /** The heading it is listed under in its tier: a host's zone, a process's host. */
  group: string;
  resource?: XpInfraResource; process?: XpInfraProcess;
  visibility?: XpVisibility; health?: XpHealth;
  /** What it runs on, one tier down. */
  parent?: string;
  /** Open incidents on it (hosts), or on the hosts in it (zones). */
  problems: XpInfraProblem[];
}

export interface LayerModel { byKey: Map<string, LayerNode>; tiers: Record<Tier, LayerNode[]>; children: Map<string, LayerNode[]> }

const RANK: Record<string, number> = { MONITORED: 0, STALE: 1, OBSERVED: 2, DISCOVERED: 3, OFFLINE: 4, UNKNOWN: 5 };
const plural = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;

export const zoneKeyOf = (h: XpInfraResource): string => `zone:${h.accountId}:${h.region ?? ''}:${h.availabilityZone ?? ''}`;

/** The layers of the given resources (already filtered by region and account). */
export function layerModel(x: XpInfrastructure, resources: XpInfraResource[]): LayerModel {
  const problems = x.problems ?? [];
  const byKey = new Map<string, LayerNode>();
  const hosts = resources.filter((r) => r.resourceType === 'EC2_INSTANCE');
  const hostByKey = new Map(hosts.map((h) => [h.key, h]));

  hosts.forEach((h) => {
    const zk = zoneKeyOf(h);
    if (!byKey.has(zk)) {
      byKey.set(zk, { key: zk, tier: 'zones', name: h.availabilityZone ?? `${h.region ?? 'Unknown region'} (zone not known)`, sub: '', group: h.region ?? 'Unknown region', problems: [] });
    }
    const monitored = h.visibility === 'MONITORED';
    byKey.set(h.key, {
      key: h.key, tier: 'hosts', name: h.name, group: byKey.get(zk)!.name, resource: h, visibility: h.visibility,
      health: monitored ? h.health : undefined, parent: zk, problems: problems.filter((p) => p.resourceKey === h.key),
      sub: [h.instanceType, h.name !== h.resourceId ? h.resourceId : null, h.agentStatus ? `Agent: ${AGENT_LABEL[h.agentStatus] ?? h.agentStatus}` : null].filter(Boolean).join(' · '),
    });
  });

  resources.filter((r) => r.resourceType === 'CONTAINER' && r.parentKey && hostByKey.has(r.parentKey)).forEach((c) => {
    byKey.set(c.key, { key: c.key, tier: 'containers', name: c.name, group: hostByKey.get(c.parentKey!)!.name, resource: c, visibility: c.visibility,
      parent: c.parentKey, problems: [], sub: c.details?.Image ?? '' });
  });

  (x.processes ?? []).filter((p) => hostByKey.has(p.hostKey)).forEach((p) => {
    const usage = [p.cpuPct != null ? `CPU ${formatPct(p.cpuPct)}` : null, p.memPct != null ? `memory ${formatPct(p.memPct)}` : null].filter(Boolean).join(' · ');
    const place = p.container ? `in container ${p.container}` : p.unit ? `in ${p.unit}` : null;
    byKey.set(p.key, { key: p.key, tier: 'processes', name: p.name, group: hostByKey.get(p.hostKey)!.name, process: p, visibility: 'MONITORED',
      parent: p.hostKey, problems: [], sub: [place, p.count > 1 ? plural(p.count, 'process', 'processes') : null, usage, p.user ? `user ${p.user}` : null].filter(Boolean).join(' · ') });
  });

  // A service runs in the container whose image it was recognised from, else on the host whose socket showed it.
  const inContainer = new Map(x.relations.filter((rel) => rel.kind === 'runs').map((rel) => [rel.to, rel.from]));
  resources.filter((r) => r.resourceType === 'SERVICE').forEach((s) => {
    const parent = inContainer.get(s.key) && byKey.has(inContainer.get(s.key)!) ? inContainer.get(s.key) : s.parentKey;
    const host = s.parentKey ? hostByKey.get(s.parentKey) : undefined;
    if (!parent || !byKey.has(parent) || !host) return;
    byKey.set(s.key, { key: s.key, tier: 'services', name: s.name, group: host.name, resource: s, visibility: s.visibility, parent, problems: [],
      sub: [s.details?.Kind, byKey.get(parent)!.tier === 'containers' ? `in container ${byKey.get(parent)!.name}` : s.why.match(/port \d+/)?.[0]].filter(Boolean).join(' · ') });
  });

  const children = new Map<string, LayerNode[]>();
  byKey.forEach((n) => { if (n.parent) children.set(n.parent, [...(children.get(n.parent) ?? []), n]); });

  byKey.forEach((z) => {
    if (z.tier !== 'zones') return;
    const hs = children.get(z.key) ?? [];
    const monitored = hs.filter((h) => h.visibility === 'MONITORED').length;
    z.sub = `${plural(hs.length, 'host')} · ${monitored} monitored`;
    z.problems = hs.flatMap((h) => h.problems);
  });

  const tiers = { services: [], processes: [], containers: [], hosts: [], zones: [] } as Record<Tier, LayerNode[]>;
  byKey.forEach((n) => tiers[n.tier].push(n));
  const cpu = (n: LayerNode) => n.process?.cpuPct ?? -1;
  TIER_IDS.forEach((t) => tiers[t].sort((a, b) => a.group.localeCompare(b.group)
    || Number(b.problems.length > 0) - Number(a.problems.length > 0)
    || (RANK[a.visibility ?? 'UNKNOWN'] ?? 9) - (RANK[b.visibility ?? 'UNKNOWN'] ?? 9)
    || cpu(b) - cpu(a) || a.name.localeCompare(b.name)));
  return { byKey, tiers, children };
}

/** What a node runs on, nearest first, down to its zone. */
export function ancestors(m: LayerModel, key: string): LayerNode[] {
  const out: LayerNode[] = [];
  const seen = new Set([key]);
  let n = m.byKey.get(key);
  while (n?.parent && !seen.has(n.parent)) {
    seen.add(n.parent);
    const p = m.byKey.get(n.parent);
    if (!p) break;
    out.push(p);
    n = p;
  }
  return out;
}

/** Everything that runs on a node, at any depth, by tier. */
export function descendants(m: LayerModel, key: string): Record<Tier, LayerNode[]> {
  const out = { services: [], processes: [], containers: [], hosts: [], zones: [] } as Record<Tier, LayerNode[]>;
  const queue = [...(m.children.get(key) ?? [])];
  const seen = new Set([key]);
  while (queue.length) {
    const n = queue.shift()!;
    if (seen.has(n.key)) continue;
    seen.add(n.key);
    out[n.tier].push(n);
    queue.push(...(m.children.get(n.key) ?? []));
  }
  return out;
}

export interface TierSummary { total: number; monitored: number; withProblems: number }

export function tierSummary(m: LayerModel, t: Tier): TierSummary {
  const list = m.tiers[t];
  return { total: list.length, monitored: list.filter((n) => n.visibility === 'MONITORED').length, withProblems: list.filter((n) => n.problems.length > 0).length };
}

/** A tier's nodes under their headings, in model order; {@code q} matches name, detail or heading. */
export function groupsOf(m: LayerModel, t: Tier, q = ''): { name: string; nodes: LayerNode[] }[] {
  const needle = q.trim().toLowerCase();
  const out: { name: string; nodes: LayerNode[] }[] = [];
  m.tiers[t].filter((n) => !needle || `${n.name} ${n.sub} ${n.group}`.toLowerCase().includes(needle)).forEach((n) => {
    const last = out[out.length - 1];
    if (last && last.name === n.group) last.nodes.push(n);
    else out.push({ name: n.group, nodes: [n] });
  });
  return out;
}

/** Why a node has nothing running on it, said plainly; null when something does. */
export function nothingBelow(n: LayerNode, below: Record<Tier, LayerNode[]>): string | null {
  if (TIER_IDS.some((t) => below[t].length)) return null;
  if (n.tier === 'hosts') {
    if (n.visibility === 'OFFLINE') return 'The instance is stopped: nothing runs on it.';
    if (n.visibility !== 'MONITORED') return 'No agent is reporting from this host, so XamPulse cannot see what runs on it.';
    return 'The agent reports no containers, and no processes at this collection level.';
  }
  if (n.tier === 'processes') return 'Which ports a process listens on is not reported yet.';
  if (n.tier === 'containers') return 'No software was recognised from this container’s image.';
  return null;
}

/** One line of "Talks to" or "Used by": the other end, where to go for it, and what was seen. */
export interface ConnRow {
  id: string; label: string; port: number; count: number; active: boolean; lastSeen: string; evidence: string;
  /** This side's process, when the line belongs to a host. */
  process?: string;
  /** The other end's process, when its agent (or this host's, for a local peer) named it. */
  otherProcess?: string;
  /** A layer item to select for the other end (its process group, else its host). */
  focus?: string;
  /** A resource outside the layers (a database, a load balancer, an unknown peer) to open in the details panel. */
  details?: string;
}

const childKeyOf = (hostKey: string, type: 'PROCESS' | 'CONTAINER', name: string): string => {
  const [acct, , ...rest] = hostKey.split(':');
  return `${acct}:${type}:${rest.join(':')}/${name}`;
};
const containerKeyOf = (hostKey: string, name: string): string => childKeyOf(hostKey, 'CONTAINER', name);

/** Per model: host|name|container → the process group's key, and the hosts whose agent says where processes run. */
const procIndex = new WeakMap<LayerModel, { byPlace: Map<string, string>; placed: Set<string> }>();
/**
 * The process group a connection's end belongs to: the processes of that name in that container on that host (a
 * process on the host itself has no container). An agent before 1.4.3 does not say where processes run, so there a
 * process is found by host and name alone.
 */
const procNodeOf = (m: LayerModel, hostKey?: string, name?: string, container?: string): string | undefined => {
  if (!hostKey || !name) return undefined;
  let idx = procIndex.get(m);
  if (!idx) {
    const built = { byPlace: new Map<string, string>(), placed: new Set<string>() };
    m.tiers.processes.forEach((n) => {
      const p = n.process;
      if (!p) return;
      const k = `${p.hostKey}|${p.name}|${p.container ?? ''}`;
      if (!built.byPlace.has(k)) built.byPlace.set(k, n.key);
      if (p.container || p.unit) built.placed.add(p.hostKey);
    });
    procIndex.set(m, built);
    idx = built;
  }
  return idx.byPlace.get(`${hostKey}|${name}|${container ?? ''}`)
    ?? (container && !idx.placed.has(hostKey) ? idx.byPlace.get(`${hostKey}|${name}|`) : undefined);
};

/**
 * What a host or a process group connects to (out) and what connects to it (in), from the connections agents saw;
 * null for the other tiers. Busy and recent first.
 */
export function connectionsOf(m: LayerModel, x: XpInfrastructure, n: LayerNode): { out: ConnRow[]; in: ConnRow[] } | null {
  let hostKey: string;
  let proc: string | undefined;
  let container: string | undefined;
  if (n.tier === 'hosts') hostKey = n.key;
  else if (n.tier === 'processes' && n.process) { hostKey = n.process.hostKey; proc = n.key; }
  else if (n.tier === 'containers' && n.resource?.parentKey) { hostKey = n.resource.parentKey; container = n.name; }
  else return null;
  const resources = new Set(x.resources.map((r) => r.key));
  const row = (c: XpInfraConnection, outgoing: boolean, i: number): ConnRow => {
    const otherKey = outgoing ? c.serverKey : c.clientKey;
    const otherProcess = outgoing ? c.serverProcess : c.clientProcess;
    const otherContainer = outgoing ? c.serverContainer : c.clientContainer;
    const pk = procNodeOf(m, otherKey, otherProcess, otherContainer);
    const ck = otherKey && otherContainer ? containerKeyOf(otherKey, otherContainer) : undefined;
    const focus = pk ? pk : ck && m.byKey.has(ck) ? ck : otherKey && m.byKey.has(otherKey) && otherKey !== hostKey ? otherKey : undefined;
    const mine = outgoing ? c.clientProcess : c.serverProcess;
    const mineContainer = outgoing ? c.clientContainer : c.serverContainer;
    return {
      id: `${outgoing ? 'o' : 'i'}${i}`, label: outgoing ? c.serverLabel : c.clientLabel, port: c.port, count: c.count, active: c.active,
      lastSeen: c.lastSeen, evidence: c.evidence,
      process: proc ? undefined : container ? mine : [mine, mineContainer && !container ? `container ${mineContainer}` : null].filter(Boolean).join(' in ') || undefined,
      otherProcess: [otherProcess, otherContainer ? `container ${otherContainer}` : null].filter(Boolean).join(' in ') || undefined,
      focus, details: !focus && otherKey && resources.has(otherKey) && otherKey !== hostKey ? otherKey : undefined,
    };
  };
  const order = (a: ConnRow, b: ConnRow) => Number(b.active) - Number(a.active) || b.count - a.count || a.label.localeCompare(b.label);
  const conns = x.connections ?? [];
  return {
    out: conns.map((c, i) => [c, i] as const).filter(([c]) => c.clientKey === hostKey && (!proc || procNodeOf(m, c.clientKey, c.clientProcess, c.clientContainer) === proc) && (!container || c.clientContainer === container))
      .map(([c, i]) => row(c, true, i)).sort(order),
    in: conns.map((c, i) => [c, i] as const).filter(([c]) => c.serverKey === hostKey && (!proc || procNodeOf(m, c.serverKey, c.serverProcess, c.serverContainer) === proc) && (!container || c.serverContainer === container))
      .map(([c, i]) => row(c, false, i)).sort(order),
  };
}

// ---- the map: one tier as a graph, Smartscape-style ----

/** A node of a tier graph: an item of the tier, or the other end of a connection that is not in the tier. */
export interface GraphNode {
  id: string; label: string; sub: string; kind: 'item' | 'endpoint' | 'internet';
  visibility?: XpVisibility; health?: XpHealth; problems: number;
  /** The layer item to select for it (itself, or the host of an endpoint). */
  layerKey?: string;
  /** A resource outside the layers to open in the details panel. */
  resourceKey?: string;
}
/** Connections between two nodes, added up: client to server. */
export interface GraphEdge { id: string; source: string; target: string; ports: number[]; count: number; active: boolean; evidence: string[] }
export interface TierGraph { nodes: GraphNode[]; edges: GraphEdge[] }

interface Side { key?: string; process?: string; container?: string; label: string }

/**
 * One tier as a graph: every item of the tier, connected where agents saw traffic between them (client to server,
 * solid when active, dashed when idle). The other end of a connection that is not an item of the tier (a database,
 * a load balancer, the internet, a process on a host) is drawn as an endpoint. Nothing is drawn that was not seen.
 */
export function tierGraph(m: LayerModel, x: XpInfrastructure, tier: Tier): TierGraph {
  const nodes = new Map<string, GraphNode>();
  const resources = new Map(x.resources.map((r) => [r.key, r]));
  m.tiers[tier].forEach((n) => nodes.set(n.key, {
    id: n.key, label: n.name, sub: n.sub, kind: 'item', visibility: n.visibility, health: n.health, problems: n.problems.length, layerKey: n.key,
  }));
  const portOf = (n: LayerNode) => Number(n.resource?.why.match(/port (\d+)/)?.[1] ?? NaN);
  const serviceOf = (side: Side, port: number | undefined): LayerNode | undefined => {
    if (!side.key) return undefined;
    const kids = (k: string) => (m.children.get(k) ?? []).filter((c) => c.tier === 'services');
    if (side.container) {
      const svc = kids(containerKeyOf(side.key, side.container))[0];
      if (svc) return svc;
    }
    return port === undefined ? undefined : kids(side.key).find((s) => portOf(s) === port);
  };
  const itemOf = (side: Side, port?: number): string | undefined => {
    if (!side.key) return undefined;
    const host = m.byKey.get(side.key);
    if (tier === 'hosts') return host?.tier === 'hosts' ? host.key : undefined;
    if (tier === 'zones') return host?.tier === 'hosts' ? host.parent : undefined;
    if (tier === 'containers') return side.container && m.byKey.has(containerKeyOf(side.key, side.container)) ? containerKeyOf(side.key, side.container) : undefined;
    if (tier === 'processes') return procNodeOf(m, side.key, side.process, side.container);
    return serviceOf(side, port)?.key;
  };
  const endpoint = (side: Side): string => {
    if (!side.key) {
      const id = side.label === 'Internet' ? 'ext:internet' : `ext:${side.label}`;
      if (!nodes.has(id)) nodes.set(id, { id, label: side.label, sub: side.label === 'Internet' ? 'Public addresses' : '', kind: side.label === 'Internet' ? 'internet' : 'endpoint', problems: 0 });
      return id;
    }
    const host = m.byKey.get(side.key);
    if (host?.tier === 'hosts') {
      const what = side.process ?? (side.container ? `container ${side.container}` : undefined);
      const id = what ? `ep:${side.key}/${what}` : `host:${side.key}`;
      if (!nodes.has(id)) nodes.set(id, { id, label: what ? `${what}` : host.name, sub: what ? `on ${host.name}` : 'Host', kind: 'endpoint', problems: host.problems.length, layerKey: host.key });
      return id;
    }
    const r = resources.get(side.key);
    const id = `res:${side.key}`;
    if (!nodes.has(id)) nodes.set(id, { id, label: r?.name ?? side.label, sub: r ? (r.resourceType === 'PEER' ? 'Unknown peer' : r.resourceType.replace(/_/g, ' ').toLowerCase()) : '', kind: 'endpoint', visibility: r?.visibility, problems: 0, resourceKey: r ? r.key : undefined });
    return id;
  };
  const edges = new Map<string, GraphEdge>();
  (x.connections ?? []).forEach((c) => {
    const client: Side = { key: c.clientKey, process: c.clientProcess, container: c.clientContainer, label: c.clientLabel };
    const server: Side = { key: c.serverKey, process: c.serverProcess, container: c.serverContainer, label: c.serverLabel };
    const a = itemOf(client);
    const b = itemOf(server, c.port);
    if (!a && !b) return; // neither end is in this tier
    const source = a ?? endpoint(client);
    const target = b ?? endpoint(server);
    if (source === target) return;
    const id = `${source}>${target}`;
    const e = edges.get(id) ?? { id, source, target, ports: [], count: 0, active: false, evidence: [] };
    if (!e.ports.includes(c.port)) e.ports.push(c.port);
    e.count += c.count;
    e.active = e.active || c.active;
    if (e.evidence.length < 5) e.evidence.push(c.evidence);
    edges.set(id, e);
  });
  edges.forEach((e) => e.ports.sort((p, q) => p - q));
  return { nodes: Array.from(nodes.values()), edges: Array.from(edges.values()) };
}

// ---- the stack: one item, every tier, like a cross-section ----

/** The items in one item's stack, per tier: itself, what it runs on, and what runs on it. */
export function stackOf(m: LayerModel, key: string): Record<Tier, LayerNode[]> {
  const n = m.byKey.get(key);
  const out = { services: [], processes: [], containers: [], hosts: [], zones: [] } as Record<Tier, LayerNode[]>;
  if (!n) return out;
  const below = descendants(m, key);
  [n, ...ancestors(m, key), ...TIER_IDS.flatMap((t) => below[t])].forEach((s) => { if (!out[s.tier].includes(s)) out[s.tier].push(s); });
  return out;
}
