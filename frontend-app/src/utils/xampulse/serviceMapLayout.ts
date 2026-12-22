/**
 * The service map's layout, in the order a request travels, left to right: entry points (what untraced sent the
 * requests: a load balancer, the internet, a server of the account, a queue, a timer), the services, the databases and
 * queues they use, and egress (everything else they call: ports on the same host, the account's network, the internet,
 * AWS). Wide enough, those are four columns; narrower, databases and egress share the last one, grouped. A line crosses
 * only the gaps between columns: one that skips the databases column runs in a lane above or below it, never behind a
 * card. Calls between services curve along the services' left edge, and each line meets each card at its own height,
 * sorted by where its other end is, so the lines of one card never cross each other. Pure, so it is tested without a
 * browser.
 */
import type { XpApmMapEdge, XpApmMapNode, XpApmMapPlace, XpApmOverview, XpApmService } from '../../types/xampulse';
import { errorHealth } from './apm';

export const SVC_W = 236;
export const DEP_W = 264;
/** An entry point's card, and a database or egress card when they have a column each. */
export const ENT_W = 208;
export const SPLIT_DEP_W = 248;
export const CARD_H = 52;
/** A loopback card: its head, then one row per port. */
export const BOX_HEAD = 44;
export const ROW_H = 28;
/** Lines stop short of the card by the arrowhead's length; the arrow's tip touches the card. */
export const ARROW = 7;
const GAP_Y = 10;
const GROUP_H = 26; // a column's or a group's title above its cards
const GROUP_GAP = 20;
const GUTTER = 128; // left of the services: calls between services, with room for their labels
const STUB_GUTTER = 64; // left of the services when the only thing there is requests from callers that are not traced
const STUB_LEN = 56; // such a stub, when entry points take the left edge
const LOOP_GUTTER = 48; // right of what is called: calls from one of them to another
const PAD = 12;
const MIN_GAP = 140;
const SPLIT_MIN_GAP = 110;
const MAX_GAP = 380;
const WIDEN = 48; // the most a card widens by when the map has room to spare
const COMFY_GAP = 140; // the gap between columns that the cards widen into no further
const LANE_GAP = 18; // from the databases column to the nearest lane around it
const LANE_STEP = 5; // between lanes
const LANE_IN = 22; // a lane starts this far before the column it passes

/** Services that are really data stores (an eBPF tracer reports the database server as a service). */
const DATA_STORE = /^(postgres|postgresql|mysql|mysqld|mariadb|redis|valkey|mongo|mongod|mongodb|memcached|elasticsearch|opensearch|kafka|rabbitmq|clickhouse|cassandra|etcd|zookeeper|minio|nats)([-_.].*)?$/i;
/** A loopback address, with its port: calls that stay on the caller's own host. */
const LOOPBACK = /^(?:127(?:\.\d{1,3}){3}|localhost|\[?::1\]?)(?::(\d+))?$/i;

export type Role = 'entry' | 'service' | 'data' | 'outside';
export type Icon = 'service' | 'database' | 'queue' | 'aws' | 'globe' | 'system' | 'folded' | 'balancer' | 'network' | 'host' | 'job' | 'unknown';
export type Health = 'OK' | 'WARN' | 'CRIT' | 'UNKNOWN';
/** Where a card is; OTHER: a remote host from a backend that does not say. */
export type Place = XpApmMapPlace | 'OTHER';
/** A cubic curve: start, two control points, end. */
export type Curve = [number, number, number, number, number, number, number, number];

export interface MapCard {
  node: XpApmMapNode; role: Role;
  /** in: entry points; left: services; right: databases, queues and egress. col: its column, 0 to 3. */
  side: 'in' | 'left' | 'right'; col: number;
  x: number; y: number; w: number; h: number;
  health: Health; icon: Icon;
  /** The service's own numbers (requests per minute, error %, p95), when it sends traces. */
  service?: XpApmService;
  /** For a node that sends no traces: calls to it per minute and the share that failed. */
  inPerMinute?: number; inErrorPct?: number;
  /** For an entry point: the requests it sent per minute and the share that failed. */
  outPerMinute?: number; outErrorPct?: number;
  /** A port on loopback, drawn as a row of its account's loopback card: "3000", or the address when it has no port. */
  port?: string;
  /** Where an entry point or a remote host is. */
  place?: Place;
}
/** One account's loopback card, which holds its ports as rows. */
export interface MapBox { key: string; accountId?: number; x: number; y: number; w: number; h: number; ids: string[]; perMinute: number; errorPct: number; health: Health }
/** head: a column's title; else a group's in a column. */
export interface MapLabel { x: number; y: number; title: string; count?: string; head?: boolean }
export interface MapTip { x: number; y: number; dir: 1 | -1 }
export interface MapLine {
  edge: XpApmMapEdge; d: string;
  /** The line as cubic segments, end to end: one, or three for a line that runs in a lane around a column. */
  path: Curve[]; tip: MapTip;
  /** Where its label goes: beside the called card, or in the gutter for a curve along an edge. */
  label: { x: number; y: number; anchor: 'start' | 'end' };
  /**
   * in: entry point to service; forward: to the next column; bypass: around the column between; between: service to
   * service; back: right to left; loop: within the right side.
   */
  kind: 'in' | 'forward' | 'bypass' | 'between' | 'back' | 'loop';
  width: number; health: Health; perMinute: number; errorPct: number;
}
/** Requests a service took from callers that are not traced, drawn only when nothing on the map sent it any. */
export interface MapStub { id: string; d: string; path: Curve[]; tip: MapTip; perMinute: number; errorPct: number; width: number }
export interface MapLayout {
  cards: MapCard[]; boxes: MapBox[]; labels: MapLabel[]; lines: MapLine[]; stubs: MapStub[]; width: number; height: number;
  /** The services, top to bottom. */
  order: string[];
  /** Databases and egress have a column each. */
  split: boolean;
}

export const isDataStore = (n: XpApmMapNode): boolean => n.kind === 'DATABASE' || n.kind === 'QUEUE' || (n.kind === 'SERVICE' && DATA_STORE.test(n.label));

/** The port of a loopback node ("3000"), its address when it has none, or null for anything else. */
export function loopbackPort(n: XpApmMapNode): string | null {
  if (n.kind !== 'EXTERNAL' || !n.id.startsWith('ext:')) return null;
  const peer = n.id.split(':').slice(2).join(':');
  const m = LOOPBACK.exec(peer);
  return m ? (m[1] ?? peer) : null;
}

/** Where an entry point or remote host is: as the backend says, else AWS and loopback by their ids, else unknown. */
export function placeOf(n: XpApmMapNode): Place | undefined {
  if (n.kind === 'ENTRY') return n.place ?? 'UNRECORDED';
  if (n.kind !== 'EXTERNAL') return undefined;
  if (n.place) return n.place;
  if (n.id.startsWith('aws:')) return 'AWS';
  return loopbackPort(n) != null ? 'SAME_HOST' : 'OTHER';
}

/** Line width steps up at 1, 10, 100 and 1,000 calls a minute. */
export function lineWidth(perMinute: number): number {
  return perMinute < 1 ? 1.25 : perMinute < 10 ? 1.75 : perMinute < 100 ? 2.5 : perMinute < 1000 ? 3.5 : 4.5;
}

const ENTRY_ICONS: Record<Place, Icon> = { LOAD_BALANCER: 'balancer', INTERNET: 'globe', NETWORK: 'network', SAME_HOST: 'host', QUEUE: 'queue', JOB: 'job',
  UNRECORDED: 'unknown', AWS: 'aws', OTHER: 'unknown' };
function iconOf(n: XpApmMapNode): Icon {
  if (n.kind === 'ENTRY') return n.id.startsWith('in-more:') ? 'folded' : ENTRY_ICONS[placeOf(n) ?? 'UNRECORDED'];
  if (n.kind === 'SERVICE' && n.system) return 'system';
  if (n.kind === 'QUEUE' || (n.kind === 'SERVICE' && /^(kafka|rabbitmq|nats)/i.test(n.label))) return 'queue';
  if (isDataStore(n)) return 'database';
  if (n.id.startsWith('aws:')) return 'aws';
  if (n.id.startsWith('ext-more:')) return 'folded';
  return n.kind === 'EXTERNAL' ? (placeOf(n) === 'NETWORK' ? 'network' : 'globe') : 'service';
}

const pathOf = (p: Curve[]): string => p.map((c, i) => `${i ? '' : `M ${c[0]} ${c[1]} `}C ${c[2]} ${c[3]}, ${c[4]} ${c[5]}, ${c[6]} ${c[7]}`).join(' ');
const mean = (v: number[]): number | undefined => (v.length ? v.reduce((a, b) => a + b, 0) / v.length : undefined);
const errPct = (calls: number, errors: number): number => (calls ? (errors * 100) / calls : 0);
/** A curve from one point to another that leaves and arrives level. */
const sCurve = (x1: number, y1: number, x2: number, y2: number): Curve => {
  const dx = (x2 - x1) / 2;
  return [x1, y1, x1 + dx, y1, x2 - dx, y2, x2, y2];
};
const straight = (x1: number, x2: number, y: number): Curve => [x1, y, x1 + (x2 - x1) / 3, y, x2 - (x2 - x1) / 3, y, x2, y];

type Item = { kind: 'card'; node: XpApmMapNode } | { kind: 'box'; key: string; nodes: XpApmMapNode[] };
interface Group { title?: string; count?: (items: Item[]) => string | undefined; items: Item[]; fixedLast?: (n: XpApmMapNode) => boolean }
interface Column { head?: { title: string; count?: string }; groups: Group[] }

const plural = (k: number, one: string, many: string) => `${k} ${k === 1 ? one : many}`;
/** A group's host count: a folded card counts the hosts in it. */
const hostCount = (i: Item[]) => {
  const k = i.reduce((s, it) => s + (it.kind === 'card' && it.node.id.startsWith('ext-more:') ? it.node.members?.length || 1 : 1), 0);
  return plural(k, 'host', 'hosts');
};

export function layoutServiceMap(o: XpApmOverview, minutes: number, available = 960): MapLayout {
  const m = Math.max(1, minutes);
  const services = new Map(o.services.map((s) => [`svc:${s.accountId}:${s.service}`, s]));
  const known = new Map(o.nodes.map((n) => [n.id, n]));
  const isSvc = (n: XpApmMapNode) => n.kind === 'SERVICE' && !isDataStore(n);
  // An entry point's lines go only to services: a database's own callers are the services that call it.
  const edges = o.edges.filter((e) => {
    const a = known.get(e.from);
    const b = known.get(e.to);
    return a && b && e.from !== e.to && b.kind !== 'ENTRY' && (a.kind !== 'ENTRY' || isSvc(b));
  });
  const into = new Map<string, XpApmMapEdge[]>();
  const outOf = new Map<string, XpApmMapEdge[]>();
  edges.forEach((e) => {
    into.set(e.to, [...(into.get(e.to) ?? []), e]);
    outOf.set(e.from, [...(outOf.get(e.from) ?? []), e]);
  });
  const nodes = o.nodes.filter((n) => n.kind !== 'ENTRY' || (outOf.get(n.id)?.length ?? 0) > 0);
  const byId = new Map(nodes.map((n) => [n.id, n]));
  const entries = nodes.filter((n) => n.kind === 'ENTRY');
  const svcNodes = nodes.filter(isSvc);
  const dataNodes = nodes.filter((n) => n.kind !== 'ENTRY' && !isSvc(n) && isDataStore(n));
  const outNodes = nodes.filter((n) => n.kind !== 'ENTRY' && !isSvc(n) && !isDataStore(n));
  const traffic = (id: string) => [...(into.get(id) ?? []), ...(outOf.get(id) ?? [])].reduce((s, e) => s + e.calls, 0) + (services.get(id)?.calls ?? 0);
  const busiest = (a: XpApmMapNode, b: XpApmMapNode) => traffic(b.id) - traffic(a.id) || a.label.localeCompare(b.label);

  // A service that took requests and that nothing on the map sent any to: its requests come from callers the map does
  // not know (no entry points recorded for them, as before this version). A service that took no requests (idle, or
  // only its own health checks) gets nothing.
  const untraced = svcNodes.filter((n) => !(into.get(n.id)?.length) && (services.get(n.id)?.calls ?? 0) > 0).map((n) => n.id);
  const hasEntry = entries.length > 0;
  const hasBetween = edges.some((e) => isSvc(byId.get(e.from)!) && isSvc(byId.get(e.to)!));
  const G = hasBetween ? GUTTER : untraced.length ? STUB_GUTTER : PAD;

  // Across: databases and egress get a column each when there is room for four, with their gaps at the least.
  const right = dataNodes.length + outNodes.length > 0;
  const loops = edges.some((e) => !isSvc(byId.get(e.from)!) && byId.get(e.from)!.kind !== 'ENTRY' && !isSvc(byId.get(e.to)!));
  const RG = loops ? LOOP_GUTTER : PAD;
  const lead = (gap: number) => (hasEntry ? PAD + ENT_W + Math.max(gap, G + 28) : G);
  const split = dataNodes.length > 0 && outNodes.length > 0
    && available >= lead(SPLIT_MIN_GAP) + SVC_W + 2 * (SPLIT_MIN_GAP + SPLIT_DEP_W) + RG;
  const baseDW = split ? SPLIT_DEP_W : DEP_W;
  const gaps = (hasEntry ? 1 : 0) + (right ? (split ? 2 : 1) : 0);
  const lastCol = right ? (split ? 3 : 2) : 1;
  const minGap = split ? SPLIT_MIN_GAP : MIN_GAP;
  const firstMin = hasEntry ? G + 28 : 0; // between the entry points and the services: room for the calls between services
  const across = (grow: number) => {
    const w = [ENT_W + grow, SVC_W + grow, baseDW + grow, baseDW + grow];
    const fixed = (hasEntry ? PAD + w[0] : G) + w[1] + (right ? (split ? 2 : 1) * w[2] + RG : PAD);
    const even = gaps ? (available - fixed) / gaps : MAX_GAP;
    // The entry gap takes the room it needs first; the other gaps share the rest.
    const gap = Math.max(minGap, Math.min(MAX_GAP, hasEntry && gaps > 1 && even < firstMin ? (available - fixed - firstMin) / (gaps - 1) : even));
    const x = [PAD, hasEntry ? PAD + w[0] + Math.max(gap, firstMin) : G, 0, 0];
    x[2] = x[1] + w[1] + gap;
    x[3] = x[2] + w[2] + gap;
    return { x, w, gap, edge: x[lastCol] + w[lastCol] + (lastCol >= 2 ? RG : PAD) };
  };
  // Room to spare beyond comfortable gaps widens every card, so more of the names and numbers show.
  let grow = WIDEN;
  while (grow > 0 && (across(grow).gap < COMFY_GAP || across(grow).edge > available)) grow -= 4;
  const { x: colX, w: colW, gap } = across(grow);
  const gutter = hasEntry ? Math.min(GUTTER, colX[1] - colX[0] - colW[0] - 28) : G; // what the calls between services may use

  // The cards, in their columns.
  const colOfNode = (n: XpApmMapNode) => (n.kind === 'ENTRY' ? 0 : isSvc(n) ? 1 : split && !isDataStore(n) ? 3 : 2);
  const card = (n: XpApmMapNode): MapCard => {
    const svc = services.get(n.id);
    const ins = into.get(n.id) ?? [];
    const outs = n.kind === 'ENTRY' ? outOf.get(n.id) ?? [] : [];
    const inCalls = ins.reduce((s, e) => s + e.calls, 0);
    const inErr = ins.reduce((s, e) => s + e.errors, 0);
    const outCalls = outs.reduce((s, e) => s + e.calls, 0);
    const outErr = outs.reduce((s, e) => s + e.errors, 0);
    const health = svc ? errorHealth(svc.errorPct, svc.calls) : outCalls ? errorHealth(errPct(outCalls, outErr), outCalls)
      : inCalls ? errorHealth(errPct(inCalls, inErr), inCalls) : 'UNKNOWN';
    const port = loopbackPort(n);
    const col = colOfNode(n);
    const role: Role = n.kind === 'ENTRY' ? 'entry' : isDataStore(n) ? 'data' : n.kind === 'EXTERNAL' ? 'outside' : 'service';
    const place = placeOf(n);
    return { node: n, role, side: col === 0 ? 'in' : col === 1 ? 'left' : 'right', col, x: 0, y: 0, w: colW[col], h: port != null ? ROW_H : CARD_H, health, icon: iconOf(n),
      service: svc, inPerMinute: svc || n.kind === 'ENTRY' ? undefined : inCalls / m, inErrorPct: svc || !inCalls || n.kind === 'ENTRY' ? undefined : errPct(inCalls, inErr),
      ...(n.kind === 'ENTRY' ? { outPerMinute: outCalls / m, outErrorPct: errPct(outCalls, outErr) } : {}),
      ...(port != null ? { port } : {}), ...(place ? { place } : {}) };
  };
  const cards = new Map<string, MapCard>();
  nodes.forEach((n) => cards.set(n.id, card(n)));

  // The groups. Loopback ports are grouped by account: 127.0.0.1 on one host is not 127.0.0.1 on another, but the map
  // already joins an account's hosts, so the card says "same host", not which.
  const accountOf = (n: XpApmMapNode) => n.accountId ?? Number(n.id.split(':')[1]);
  const lo = new Map<string, XpApmMapNode[]>();
  outNodes.filter((n) => loopbackPort(n) != null).forEach((n) => {
    const key = `lo:${accountOf(n)}`;
    lo.set(key, [...(lo.get(key) ?? []), n]);
  });
  const cardsOf = (list: XpApmMapNode[]): Item[] => list.sort(busiest).map((node) => ({ kind: 'card', node }));
  const at = (where: Place) => outNodes.filter((n) => loopbackPort(n) == null && placeOf(n) === where);
  const folded = (n: XpApmMapNode) => n.id.startsWith('ext-more:');
  const hosts = (list: XpApmMapNode[]): Item[] => list.sort((a, b) => Number(folded(a)) - Number(folded(b)) || busiest(a, b)).map((node) => ({ kind: 'card', node }));
  const dataGroup: Group = { items: cardsOf(dataNodes) };
  const egress: Group[] = [
    { title: 'Same host', count: (i) => { const k = i.reduce((s, it) => s + (it.kind === 'box' ? it.nodes.length : 1), 0); return plural(k, 'port', 'ports'); },
      items: [...[...lo.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([key, list]): Item => ({ kind: 'box', key, nodes: list.sort(busiest) })), ...hosts(at('SAME_HOST'))],
      fixedLast: folded },
    { title: 'Your network', count: hostCount, items: hosts(at('NETWORK')), fixedLast: folded },
    { title: 'Internet', count: hostCount, items: hosts(at('INTERNET')), fixedLast: folded },
    { title: 'Remote hosts', count: hostCount, items: hosts(at('OTHER')), fixedLast: folded },
    { title: 'AWS', count: () => undefined, items: cardsOf(at('AWS')) },
  ];
  const svcList = svcNodes.filter((n) => !n.system);
  const sysList = svcNodes.filter((n) => n.system);
  const svcGroups: Group[] = [{ items: svcList.map((node) => ({ kind: 'card', node })) }, { title: 'System processes', count: (i) => String(i.length), items: sysList.map((node) => ({ kind: 'card', node })) }];
  const columns: Column[] = [
    { head: { title: 'Entry points', count: String(entries.length) }, groups: [{ items: entries.map((node) => ({ kind: 'card', node })), fixedLast: (n) => n.id.startsWith('in-more:') }] },
    { head: { title: 'Services', count: String(svcList.length) }, groups: svcGroups },
    split ? { head: { title: 'Databases and queues', count: String(dataNodes.length) }, groups: [dataGroup] }
      : { groups: [{ ...dataGroup, title: 'Databases and queues', count: (i) => String(i.length) }, ...egress] },
    { head: { title: 'Egress' }, groups: split ? egress : [] },
  ];
  const boxes = new Map<string, MapBox>();
  const colLabels: MapLabel[][] = [[], [], [], []];
  const colH = [0, 0, 0, 0];
  const place = (k: number): number => {
    const col = columns[k];
    const labels: MapLabel[] = [];
    let y = 0;
    if (!col.groups.some((g) => g.items.length)) { colLabels[k] = labels; colH[k] = 0; return 0; }
    if (col.head) { labels.push({ x: 0, y, title: col.head.title, count: col.head.count, head: true }); y += GROUP_H; }
    for (const g of col.groups) {
      if (!g.items.length) continue;
      if (g.title) { labels.push({ x: 0, y, title: g.title, count: g.count?.(g.items) }); y += GROUP_H; }
      for (const it of g.items) {
        if (it.kind === 'card') {
          cards.get(it.node.id)!.y = y;
          y += CARD_H + GAP_Y;
        } else {
          const h = BOX_HEAD + it.nodes.length * ROW_H + 2;
          const all = it.nodes.flatMap((n) => into.get(n.id) ?? []);
          const calls = all.reduce((s, e) => s + e.calls, 0);
          const errors = all.reduce((s, e) => s + e.errors, 0);
          boxes.set(it.key, { key: it.key, accountId: accountOf(it.nodes[0]), x: k, y, w: colW[k], h, ids: it.nodes.map((n) => n.id),
            perMinute: calls / m, errorPct: errPct(calls, errors), health: calls ? errorHealth(errPct(calls, errors), calls) : 'UNKNOWN' });
          it.nodes.forEach((n, i) => { cards.get(n.id)!.y = y + 1 + BOX_HEAD + i * ROW_H; });
          y += h + GAP_Y;
        }
      }
      y += GROUP_GAP - GAP_Y;
    }
    colLabels[k] = labels;
    colH[k] = Math.max(0, y - GROUP_GAP);
    return colH[k];
  };
  const placeAll = () => [0, 1, 2, 3].forEach(place);

  // Order: 1. what is called, busiest first; 2. each service near the average height of what it calls, then of its
  // entry points (and a service with neither near the services it talks to); 3. the entry points and what is called
  // near the average height of the services they talk to. Heights are compared as a share of their column's height,
  // since the columns are centred and differ in height.
  const frac = (id: string) => { const c = cards.get(id)!; return (c.y + c.h / 2) / Math.max(1, colH[c.col]); };
  const others = (id: string) => [...(outOf.get(id) ?? []).map((e) => e.to), ...(into.get(id) ?? []).map((e) => e.from)];
  const near = (id: string, cols: number[]) => mean(others(id).filter((x) => cols.includes(cards.get(x)!.col)).map(frac));
  const byScore = (score: Map<string, number>) => (a: XpApmMapNode, b: XpApmMapNode) => score.get(a.id)! - score.get(b.id)! || busiest(a, b);
  const sortServices = (score: Map<string, number>) => { svcList.sort(byScore(score)); sysList.sort(byScore(score)); };
  placeAll();
  let score = new Map(svcNodes.map((n) => [n.id, near(n.id, [2, 3]) ?? -1]));
  sortServices(score);
  placeAll();
  const entryScore = new Map(entries.map((n) => [n.id, near(n.id, [1]) ?? 0]));
  entries.sort(byScore(entryScore));
  placeAll();
  score = new Map(svcNodes.map((n) => [n.id, near(n.id, [0, 2, 3]) ?? near(n.id, [1]) ?? -1]));
  sortServices(score);
  placeAll();
  const callers = (id: string) => near(id, [1]);
  for (const k of [0, 2, 3]) {
    for (const g of columns[k].groups) {
      const byCallers = (a: XpApmMapNode, b: XpApmMapNode) => (callers(a.id) ?? Infinity) - (callers(b.id) ?? Infinity) || busiest(a, b);
      g.items.forEach((it) => { if (it.kind === 'box') it.nodes.sort(byCallers); });
      const rank = (it: Item) => (it.kind === 'card' ? (g.fixedLast?.(it.node) ? Infinity : callers(it.node.id) ?? Infinity) : mean(it.nodes.map((n) => callers(n.id) ?? 0)) ?? 0);
      g.items.sort((a, b) => rank(a) - rank(b) || (a.kind === 'card' && b.kind === 'card' ? busiest(a.node, b.node) : 0));
    }
  }
  placeAll();

  // Lines and where each runs.
  const present = [0, 1, 2, 3].filter((k) => colH[k] > 0 || (k === 1 && svcNodes.length > 0));
  const colOf = (id: string) => cards.get(id)!.col;
  const L = (k: number) => colX[k];
  const R = (k: number) => colX[k] + colW[k];
  const kindOf = (e: XpApmMapEdge): MapLine['kind'] => {
    const a = colOf(e.from);
    const b = colOf(e.to);
    if (a === 0) return 'in';
    if (a === b) return a === 1 ? 'between' : 'loop';
    if (present.some((k) => k > Math.min(a, b) && k < Math.max(a, b))) return 'bypass';
    return a < b ? 'forward' : 'back';
  };
  const kinds = edges.map(kindOf);

  // Down: each column centred; the databases column leaves room for the lanes of the lines that pass it.
  const centred = (H: number) => colH.map((h) => (H - h) / 2);
  const H0 = Math.max(...colH);
  let lift = centred(H0);
  const centre = (id: string) => { const c = cards.get(id)!; return lift[c.col] + c.y + c.h / 2; };
  const mid2 = () => lift[2] + colH[2] / 2;
  const bypass = edges.map((_, i) => (kinds[i] === 'bypass' ? i : -1)).filter((i) => i >= 0);
  const above = new Set(bypass.filter((i) => (centre(edges[i].from) + centre(edges[i].to)) / 2 < mid2()));
  const laneRoom = (n: number) => (n ? LANE_GAP + (n - 1) * LANE_STEP + 6 : 0);
  const nA = above.size;
  const nB = bypass.length - nA;
  const H = Math.max(H0, colH[2] + laneRoom(nA) + laneRoom(nB));
  lift = centred(H);
  if (bypass.length) lift[2] = Math.max(laneRoom(nA), Math.min(H - colH[2] - laneRoom(nB), (H - colH[2]) / 2));
  const lane = new Map<number, number>();
  const bySource = (sign: number) => (i: number, j: number) => sign * (centre(edges[i].from) - centre(edges[j].from)) || sign * (centre(edges[i].to) - centre(edges[j].to)) || i - j;
  // Above: the lane nearest the column goes to the lowest line; below, to the highest. So the lines turning into
  // their lanes never cross each other.
  [...above].sort(bySource(-1)).forEach((i, k) => lane.set(i, lift[2] - LANE_GAP - k * LANE_STEP));
  bypass.filter((i) => !above.has(i)).sort(bySource(1)).forEach((i, k) => lane.set(i, lift[2] + colH[2] + LANE_GAP + k * LANE_STEP));
  const height = H + 8;
  cards.forEach((c) => { c.x = colX[c.col]; c.y += lift[c.col]; });
  boxes.forEach((b) => { const k = b.x; b.x = colX[k]; b.y += lift[k]; });
  const labels = colLabels.flatMap((list, k) => list.map((l) => ({ ...l, x: colX[k], y: l.y + lift[k] })));

  // Where each line meets each card: its own height on that side, sorted by the height of its other end (for a line
  // in a lane, the lane's).
  const port = new Map<string, number>();
  const sides = new Map<string, { key: string; other: number }[]>();
  const meet = (id: string, side: 'L' | 'R', key: string, other: number) => {
    const k = `${id}|${side}`;
    sides.set(k, [...(sides.get(k) ?? []), { key, other }]);
  };
  const mid = (id: string) => { const c = cards.get(id)!; return c.y + c.h / 2; };
  edges.forEach((e, i) => {
    const kind = kinds[i];
    const fwd = colOf(e.from) < colOf(e.to);
    const a = lane.get(i) ?? mid(e.to);
    const b = lane.get(i) ?? mid(e.from);
    meet(e.from, kind === 'between' || kind === 'back' || (kind === 'bypass' && !fwd) ? 'L' : 'R', `${i}s`, a);
    meet(e.to, kind === 'back' || kind === 'loop' || (kind === 'bypass' && !fwd) ? 'R' : 'L', `${i}t`, b);
  });
  untraced.forEach((id) => meet(id, 'L', `u${id}`, mid(id)));
  sides.forEach((items, k) => {
    const c = cards.get(k.slice(0, k.lastIndexOf('|')))!;
    const pad = Math.min(8, c.h / 4);
    items.sort((p, q) => p.other - q.other || p.key.localeCompare(q.key));
    items.forEach((it, j) => port.set(it.key, c.y + pad + ((j + 0.5) * (c.h - 2 * pad)) / items.length));
  });

  const lines: MapLine[] = edges.map((e, i) => {
    const kind = kinds[i];
    const a = colOf(e.from);
    const b = colOf(e.to);
    const y1 = port.get(`${i}s`)!;
    const y2 = port.get(`${i}t`)!;
    let path: Curve[];
    let tip: MapTip;
    let label: MapLine['label'];
    if (kind === 'in' || kind === 'forward' || kind === 'back') {
      const s = a < b ? 1 : -1;
      const x1 = s > 0 ? R(a) : L(a);
      const x2 = s > 0 ? L(b) : R(b);
      path = [sCurve(x1, y1, x2 - s * ARROW, y2)];
      tip = { x: x2, y: y2, dir: s as 1 | -1 };
      label = { x: x2 - s * 10, y: y2, anchor: s > 0 ? 'end' : 'start' };
    } else if (kind === 'bypass') {
      const s = a < b ? 1 : -1;
      const k = present.find((c) => c > Math.min(a, b) && c < Math.max(a, b))!;
      const yl = lane.get(i)!;
      const x1 = s > 0 ? R(a) : L(a);
      const x2 = s > 0 ? L(b) : R(b);
      const inAt = s > 0 ? L(k) - LANE_IN : R(k) + LANE_IN;
      const outAt = s > 0 ? R(k) + LANE_IN : L(k) - LANE_IN;
      path = [sCurve(x1, y1, inAt, yl), straight(inAt, outAt, yl), sCurve(outAt, yl, x2 - s * ARROW, y2)];
      tip = { x: x2, y: y2, dir: s as 1 | -1 };
      label = { x: x2 - s * 10, y: y2, anchor: s > 0 ? 'end' : 'start' };
    } else if (kind === 'between') {
      const x = L(1);
      const bend = Math.min(gutter - 16, 22 + Math.abs(y2 - y1) * 0.3);
      path = [[x, y1, x - bend, y1, x - bend, y2, x - ARROW, y2]];
      tip = { x, y: y2, dir: 1 };
      label = { x: x - gutter + 6, y: (y1 + y2) / 2, anchor: 'start' };
    } else {
      const xr = R(a);
      const room = b === 3 || !split ? RG : gap;
      const bend = Math.min(Math.max(12, room - 12), 18 + Math.abs(y2 - y1) * 0.3);
      path = [[xr, y1, xr + bend, y1, xr + bend, y2, xr + ARROW, y2]];
      tip = { x: xr, y: y2, dir: -1 };
      label = { x: L(b) - 10, y: y2, anchor: 'end' };
    }
    const perMinute = e.calls / m;
    const ep = errPct(e.calls, e.errors);
    return { edge: e, d: pathOf(path), path, tip, label, kind, width: lineWidth(perMinute), health: errorHealth(ep, e.calls), perMinute, errorPct: ep };
  });
  const stubs: MapStub[] = untraced.map((id) => {
    const y = port.get(`u${id}`)!;
    const svc = services.get(id)!;
    const x0 = hasEntry ? L(1) - STUB_LEN : 2;
    const path: Curve[] = [straight(x0, L(1) - ARROW, y)];
    return { id, d: pathOf(path), path, tip: { x: L(1), y, dir: 1 }, perMinute: svc.perMinute, errorPct: svc.errorPct, width: lineWidth(svc.perMinute) };
  });
  const last = present[present.length - 1] ?? 1;
  const width = last >= 2 ? R(last) + RG : R(1) + PAD;
  return { cards: [...cards.values()], boxes: [...boxes.values()], labels, lines, stubs, width, height, split,
    order: [...svcList, ...sysList].map((n) => n.id) };
}

/** What a node (or a loopback card) connects to, for highlighting: itself, its callers and callees, and the lines between. */
export function neighbourhood(layout: MapLayout, id: string | null): { nodes: Set<string>; lines: Set<number> } | null {
  if (!id) return null;
  const box = layout.boxes.find((b) => b.key === id);
  const ids = new Set(box ? box.ids : [id]);
  const nodes = new Set([id, ...ids]);
  const lines = new Set<number>();
  layout.lines.forEach((l, i) => {
    if (ids.has(l.edge.from) || ids.has(l.edge.to)) {
      lines.add(i);
      nodes.add(l.edge.from);
      nodes.add(l.edge.to);
    }
  });
  layout.boxes.forEach((b) => { if (b.ids.some((x) => nodes.has(x))) nodes.add(b.key); });
  return { nodes, lines };
}

/** A point on a curve at t in [0, 1]. */
export function curveAt(c: Curve, t: number): [number, number] {
  const u = 1 - t;
  const a = u * u * u;
  const b = 3 * u * u * t;
  const d = 3 * u * t * t;
  const e = t * t * t;
  return [a * c[0] + b * c[2] + d * c[4] + e * c[6], a * c[1] + b * c[3] + d * c[5] + e * c[7]];
}

/** A line (one or more curves end to end) as points about `step` pixels apart along it, and its length. */
export function sampleCurve(c: Curve | Curve[], step = 3): { points: Float32Array; length: number } {
  const segs = (typeof c[0] === 'number' ? [c] : c) as Curve[];
  const fine: [number, number][] = [];
  segs.forEach((s, k) => { for (let i = k ? 1 : 0; i <= 64; i++) fine.push(curveAt(s, i / 64)); });
  const acc = [0];
  for (let i = 1; i < fine.length; i++) acc.push(acc[i - 1] + Math.hypot(fine[i][0] - fine[i - 1][0], fine[i][1] - fine[i - 1][1]));
  const length = acc[acc.length - 1];
  const n = Math.max(2, Math.ceil(length / step));
  const points = new Float32Array((n + 1) * 2);
  let j = 1;
  for (let i = 0; i <= n; i++) {
    const s = (length * i) / n;
    while (j < acc.length - 1 && acc[j] < s) j++;
    const span = acc[j] - acc[j - 1] || 1;
    const f = Math.min(1, Math.max(0, (s - acc[j - 1]) / span));
    points[2 * i] = fine[j - 1][0] + (fine[j][0] - fine[j - 1][0]) * f;
    points[2 * i + 1] = fine[j - 1][1] + (fine[j][1] - fine[j - 1][1]) * f;
  }
  return { points, length };
}
