/**
 * The service map's layout: columns that say what things are (entry points, services by how far downstream they are,
 * databases and queues, outside services), nodes ordered within a column to keep lines from crossing, and each line as
 * a smooth curve from the caller's right side to the callee's left side. Pure, so it is tested without a browser.
 */
import type { XpApmMapEdge, XpApmMapNode, XpApmOverview, XpApmService } from '../../types/xampulse';
import { errorHealth } from './apm';

export const CARD_W = 252;
export const CARD_H = 60;
const GAP_X = 124;
const GAP_Y = 18;
const HEAD = 34; // column titles above the cards
const PAD = 16;

/** Services that are really data stores (an eBPF tracer reports the database server as a service). */
const DATA_STORE = /^(postgres|postgresql|mysql|mysqld|mariadb|redis|valkey|mongo|mongod|mongodb|memcached|elasticsearch|opensearch|kafka|rabbitmq|clickhouse|cassandra|etcd|zookeeper|minio|nats)([-_.].*)?$/i;

export type Role = 'entry' | 'service' | 'data' | 'outside';
export type Icon = 'service' | 'database' | 'queue' | 'aws' | 'globe' | 'system';

export interface MapCard {
  node: XpApmMapNode; role: Role; col: number; x: number; y: number;
  health: 'OK' | 'WARN' | 'CRIT' | 'UNKNOWN'; icon: Icon;
  /** The service's own numbers (requests per minute, error %, p95), when it sends traces. */
  service?: XpApmService;
  /** For a node that sends no traces: calls to it per minute and the share that failed. */
  inPerMinute?: number; inErrorPct?: number;
}
export interface MapLine {
  edge: XpApmMapEdge; d: string; mid: { x: number; y: number };
  /** Where the line leaves the caller and meets the callee, and which way it runs (labels sit at these ends). */
  start: { x: number; y: number }; end: { x: number; y: number }; dir: 'forward' | 'same' | 'back';
  width: number; err: boolean;
  /** Seconds for one dot to travel the dash pattern: busier lines flow faster. */
  flowSec: number; perMinute: number;
}
export interface MapColumn { title: string; x: number }
export interface MapLayout { columns: MapColumn[]; cards: MapCard[]; lines: MapLine[]; width: number; height: number }

export const isDataStore = (n: XpApmMapNode): boolean => n.kind === 'DATABASE' || n.kind === 'QUEUE' || (n.kind === 'SERVICE' && DATA_STORE.test(n.label));

function iconOf(n: XpApmMapNode): Icon {
  if (n.kind === 'SERVICE' && n.system) return 'system';
  if (n.kind === 'QUEUE' || (n.kind === 'SERVICE' && /^(kafka|rabbitmq|nats)/i.test(n.label))) return 'queue';
  if (isDataStore(n)) return 'database';
  if (n.id.startsWith('aws:')) return 'aws';
  if (n.kind === 'EXTERNAL') return 'globe';
  return 'service';
}

/**
 * Lays the map out in at most four columns: entry points (services that take requests nothing traced sent), the other services, data
 * stores, and outside services. Within a column, nodes sit near the average height of what they connect to (two
 * passes), busiest first otherwise. Calls between services of one column curve out of the right side and back.
 */
export function layoutServiceMap(o: XpApmOverview, minutes: number): MapLayout {
  const m = Math.max(1, minutes);
  const services = new Map(o.services.map((s) => [`svc:${s.accountId}:${s.service}`, s]));
  const byId = new Map(o.nodes.map((n) => [n.id, n]));
  const edges = o.edges.filter((e) => byId.has(e.from) && byId.has(e.to) && e.from !== e.to);
  const inbound = new Map<string, XpApmMapEdge[]>();
  edges.forEach((e) => inbound.set(e.to, [...(inbound.get(e.to) ?? []), e]));

  // Steps downstream among services (data stores and outside services do not count as steps).
  const flowNode = (n: XpApmMapNode) => n.kind === 'SERVICE' && !isDataStore(n);
  const depth = new Map<string, number>();
  o.nodes.filter(flowNode).forEach((n) => depth.set(n.id, 0));
  for (let pass = 0; pass < o.nodes.length; pass++) {
    let changed = false;
    edges.forEach((e) => {
      const a = byId.get(e.from)!;
      const b = byId.get(e.to)!;
      if (!flowNode(a) || !flowNode(b)) return;
      const d = Math.min(3, (depth.get(e.from) ?? 0) + 1);
      if (d > (depth.get(e.to) ?? 0)) { depth.set(e.to, d); changed = true; }
    });
    if (!changed) break; // a cycle stops at the cap of 3
  }

  // An entry point takes requests from callers outside the traced services (browsers, a load balancer). A service that
  // nothing called in the range and that took no requests either (idle, or only its own health checks) is an
  // ordinary service, not an entry point.
  const takesRequests = (n: XpApmMapNode) => (services.get(n.id)?.calls ?? 0) > 0;
  const roleOf = (n: XpApmMapNode): Role => (isDataStore(n) ? 'data' : n.kind === 'EXTERNAL' ? 'outside'
    : (depth.get(n.id) ?? 0) === 0 && takesRequests(n) ? 'entry' : 'service');
  // One "Services" column, however far downstream: a column per step put lines to the databases behind cards.
  const colKey = (n: XpApmMapNode) => ({ entry: 0, service: 1, data: 2, outside: 3 } as const)[roleOf(n)];

  // Columns that have something in them, in order.
  const used = [...new Set(o.nodes.map(colKey))].sort((a, b) => a - b);
  const colIndex = new Map(used.map((k, i) => [k, i]));
  const titles = used.map((k) => ['Ingress / entry points', 'Services', 'Databases and queues', 'Egress / outside services'][k]);

  const traffic = (id: string) => edges.reduce((sum, e) => sum + (e.from === id || e.to === id ? e.calls : 0), 0) + (services.get(id)?.calls ?? 0);
  const cols: XpApmMapNode[][] = used.map(() => []);
  o.nodes.forEach((n) => cols[colIndex.get(colKey(n))!].push(n));
  cols.forEach((c) => c.sort((a, b) => Number(!!a.system) - Number(!!b.system) || traffic(b.id) - traffic(a.id) || a.label.localeCompare(b.label)));

  // Two passes of the barycentre heuristic: sit near the average row of what you connect to.
  const rowOf = new Map<string, number>();
  const assignRows = () => cols.forEach((c) => c.forEach((n, i) => rowOf.set(n.id, i)));
  assignRows();
  for (let pass = 0; pass < 2; pass++) {
    cols.forEach((c, ci) => {
      if (ci === 0) return;
      const score = (n: XpApmMapNode) => {
        const near = edges.filter((e) => e.to === n.id || e.from === n.id).map((e) => (e.to === n.id ? e.from : e.to)).filter((id) => rowOf.has(id));
        return near.length ? near.reduce((s, id) => s + rowOf.get(id)!, 0) / near.length : rowOf.get(n.id)!;
      };
      c.sort((a, b) => Number(!!a.system) - Number(!!b.system) || score(a) - score(b) || traffic(b.id) - traffic(a.id));
      c.forEach((n, i) => rowOf.set(n.id, i));
    });
  }

  const tallest = Math.max(1, ...cols.map((c) => c.length));
  const colHeight = (k: number) => k * CARD_H + (k - 1) * GAP_Y;
  const height = PAD * 2 + HEAD + colHeight(tallest);
  const cards: MapCard[] = [];
  cols.forEach((c, ci) => {
    const top = PAD + HEAD + (colHeight(tallest) - colHeight(c.length)) / 2; // each column centred
    c.forEach((n, i) => {
      const svc = services.get(n.id);
      const ins = inbound.get(n.id) ?? [];
      const inCalls = ins.reduce((s, e) => s + e.calls, 0);
      const inErr = ins.reduce((s, e) => s + e.errors, 0);
      const health = svc ? errorHealth(svc.errorPct, svc.calls) : inCalls ? errorHealth((inErr * 100) / inCalls, inCalls) : 'UNKNOWN';
      cards.push({ node: n, role: roleOf(n), col: ci, x: PAD + ci * (CARD_W + GAP_X), y: top + i * (CARD_H + GAP_Y), health, icon: iconOf(n), service: svc,
        inPerMinute: svc ? undefined : inCalls / m, inErrorPct: svc || !inCalls ? undefined : (inErr * 100) / inCalls });
    });
  });
  const at = new Map(cards.map((c) => [c.node.id, c]));
  const lines: MapLine[] = edges.map((e) => {
    const a = at.get(e.from)!;
    const b = at.get(e.to)!;
    const perMinute = e.calls / m;
    const forward = b.col > a.col;
    const same = b.col === a.col;
    const y1 = a.y + CARD_H / 2;
    const y2 = b.y + CARD_H / 2;
    let x1: number; let x2: number; let c1: { x: number; y: number }; let c2: { x: number; y: number };
    if (forward) { // an S-curve across the gap
      x1 = a.x + CARD_W; x2 = b.x;
      const dx = Math.max(40, (x2 - x1) / 2);
      c1 = { x: x1 + dx, y: y1 }; c2 = { x: x2 - dx, y: y2 };
    } else if (same) { // out of the right side and back into it
      x1 = a.x + CARD_W; x2 = b.x + CARD_W;
      const bulge = 36 + Math.min(40, Math.abs(y2 - y1) / 4);
      c1 = { x: x1 + bulge, y: y1 }; c2 = { x: x2 + bulge, y: y2 };
    } else { // backward: out of the left side, into the right side
      x1 = a.x; x2 = b.x + CARD_W;
      c1 = { x: x1 - 60, y: y1 }; c2 = { x: x2 + 60, y: y2 };
    }
    const pointAt = (t: number) => {
      const u = 1 - t;
      return { x: u * u * u * x1 + 3 * u * u * t * c1.x + 3 * u * t * t * c2.x + t * t * t * x2, y: u * u * u * y1 + 3 * u * u * t * c1.y + 3 * u * t * t * c2.y + t * t * t * y2 };
    };
    return { edge: e, d: `M ${x1} ${y1} C ${c1.x} ${c1.y}, ${c2.x} ${c2.y}, ${x2} ${y2}`, mid: pointAt(0.5), perMinute,
      start: { x: x1, y: y1 }, end: { x: x2, y: y2 }, dir: forward ? 'forward' : same ? 'same' : 'back',
      width: 1.5 + Math.min(4.5, Math.log10(1 + perMinute) * 1.5), err: e.calls > 0 && (e.errors * 100) / e.calls >= 1,
      flowSec: Math.min(4, Math.max(0.7, 3.6 - Math.log10(1 + perMinute))) };
  });
  const width = PAD * 2 + used.length * CARD_W + Math.max(0, used.length - 1) * GAP_X;
  return { columns: used.map((_, i) => ({ title: titles[i], x: PAD + i * (CARD_W + GAP_X) })), cards, lines, width, height };
}

/** What a node connects to, for highlighting: itself, its callers and callees, and the lines between them. */
export function neighbourhood(layout: MapLayout, id: string | null): { nodes: Set<string>; lines: Set<number> } | null {
  if (!id) return null;
  const nodes = new Set([id]);
  const lines = new Set<number>();
  layout.lines.forEach((l, i) => {
    if (l.edge.from === id || l.edge.to === id) {
      lines.add(i);
      nodes.add(l.edge.from);
      nodes.add(l.edge.to);
    }
  });
  return { nodes, lines };
}
