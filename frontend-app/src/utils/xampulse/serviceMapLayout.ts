/**
 * The service map's layout, in two columns. Services sit on the left; everything they call sits on the right, grouped by
 * what it is: databases and queues, loopback ports (one card per account, a row per port), remote hosts, AWS. A line
 * therefore only crosses the gap between the columns and never passes behind a card. Calls between services curve along
 * the left edge, and each line meets each card at its own height, sorted by where its other end is, so the lines of one
 * card never cross each other. Pure, so it is tested without a browser.
 */
import type { XpApmMapEdge, XpApmMapNode, XpApmOverview, XpApmService } from '../../types/xampulse';
import { errorHealth } from './apm';

export const SVC_W = 236;
export const DEP_W = 264;
export const CARD_H = 52;
/** A loopback card: its head, then one row per port. */
export const BOX_HEAD = 44;
export const ROW_H = 28;
/** Lines stop short of the card by the arrowhead's length; the arrow's tip touches the card. */
export const ARROW = 7;
const GAP_Y = 10;
const GROUP_H = 26; // a group's title above its cards
const GROUP_GAP = 20;
const GUTTER = 128; // left of the services: calls between services, with room for their labels
const STUB_GUTTER = 64; // left of the services when the only thing there is requests from callers that are not traced
const LOOP_GUTTER = 48; // right of what is called: calls from one of them to another
const PAD = 12;
const MIN_GAP = 140;
const MAX_GAP = 380;

/** Services that are really data stores (an eBPF tracer reports the database server as a service). */
const DATA_STORE = /^(postgres|postgresql|mysql|mysqld|mariadb|redis|valkey|mongo|mongod|mongodb|memcached|elasticsearch|opensearch|kafka|rabbitmq|clickhouse|cassandra|etcd|zookeeper|minio|nats)([-_.].*)?$/i;
/** A loopback address, with its port: calls that stay on the caller's own host. */
const LOOPBACK = /^(?:127(?:\.\d{1,3}){3}|localhost|\[?::1\]?)(?::(\d+))?$/i;

export type Role = 'entry' | 'service' | 'data' | 'outside';
export type Icon = 'service' | 'database' | 'queue' | 'aws' | 'globe' | 'system' | 'folded';
export type Health = 'OK' | 'WARN' | 'CRIT' | 'UNKNOWN';
/** A cubic curve: start, two control points, end. */
export type Curve = [number, number, number, number, number, number, number, number];

export interface MapCard {
  node: XpApmMapNode; role: Role; side: 'left' | 'right'; x: number; y: number; w: number; h: number;
  health: Health; icon: Icon;
  /** The service's own numbers (requests per minute, error %, p95), when it sends traces. */
  service?: XpApmService;
  /** For a node that sends no traces: calls to it per minute and the share that failed. */
  inPerMinute?: number; inErrorPct?: number;
  /** A port on loopback, drawn as a row of its account's loopback card: "3000", or the address when it has no port. */
  port?: string;
}
/** One account's loopback card, which holds its ports as rows. */
export interface MapBox { key: string; accountId?: number; x: number; y: number; w: number; h: number; ids: string[]; perMinute: number; errorPct: number; health: Health }
export interface MapLabel { x: number; y: number; title: string; count?: string }
export interface MapTip { x: number; y: number; dir: 1 | -1 }
export interface MapLine {
  edge: XpApmMapEdge; d: string; curve: Curve; tip: MapTip;
  /** Where its label goes: beside the called card, or in the gutter for a curve along an edge. */
  label: { x: number; y: number; anchor: 'start' | 'end' };
  /** forward: service to what it calls; between: service to service; back: right to left; loop: right to right. */
  kind: 'forward' | 'between' | 'back' | 'loop';
  width: number; health: Health; perMinute: number; errorPct: number;
}
/** Requests a service took from callers that are not traced: drawn only for a service no traced caller called. */
export interface MapStub { id: string; d: string; curve: Curve; tip: MapTip; perMinute: number; errorPct: number; width: number }
export interface MapLayout {
  cards: MapCard[]; boxes: MapBox[]; labels: MapLabel[]; lines: MapLine[]; stubs: MapStub[]; width: number; height: number;
  /** The left column's services, top to bottom. */
  order: string[];
}

export const isDataStore = (n: XpApmMapNode): boolean => n.kind === 'DATABASE' || n.kind === 'QUEUE' || (n.kind === 'SERVICE' && DATA_STORE.test(n.label));

/** The port of a loopback node ("3000"), its address when it has none, or null for anything else. */
export function loopbackPort(n: XpApmMapNode): string | null {
  if (n.kind !== 'EXTERNAL' || !n.id.startsWith('ext:')) return null;
  const peer = n.id.split(':').slice(2).join(':');
  const m = LOOPBACK.exec(peer);
  return m ? (m[1] ?? peer) : null;
}

/** Line width steps up at 1, 10, 100 and 1,000 calls a minute. */
export function lineWidth(perMinute: number): number {
  return perMinute < 1 ? 1.25 : perMinute < 10 ? 1.75 : perMinute < 100 ? 2.5 : perMinute < 1000 ? 3.5 : 4.5;
}

function iconOf(n: XpApmMapNode): Icon {
  if (n.kind === 'SERVICE' && n.system) return 'system';
  if (n.kind === 'QUEUE' || (n.kind === 'SERVICE' && /^(kafka|rabbitmq|nats)/i.test(n.label))) return 'queue';
  if (isDataStore(n)) return 'database';
  if (n.id.startsWith('aws:')) return 'aws';
  if (n.id.startsWith('ext-more:')) return 'folded';
  return n.kind === 'EXTERNAL' ? 'globe' : 'service';
}

const pathOf = (c: Curve): string => `M ${c[0]} ${c[1]} C ${c[2]} ${c[3]}, ${c[4]} ${c[5]}, ${c[6]} ${c[7]}`;
const mean = (v: number[]): number | undefined => (v.length ? v.reduce((a, b) => a + b, 0) / v.length : undefined);
const errPct = (calls: number, errors: number): number => (calls ? (errors * 100) / calls : 0);

export function layoutServiceMap(o: XpApmOverview, minutes: number, available = 960): MapLayout {
  const m = Math.max(1, minutes);
  const services = new Map(o.services.map((s) => [`svc:${s.accountId}:${s.service}`, s]));
  const byId = new Map(o.nodes.map((n) => [n.id, n]));
  const edges = o.edges.filter((e) => byId.has(e.from) && byId.has(e.to) && e.from !== e.to);
  const into = new Map<string, XpApmMapEdge[]>();
  const outOf = new Map<string, XpApmMapEdge[]>();
  edges.forEach((e) => {
    into.set(e.to, [...(into.get(e.to) ?? []), e]);
    outOf.set(e.from, [...(outOf.get(e.from) ?? []), e]);
  });
  const left = (n: XpApmMapNode) => n.kind === 'SERVICE' && !isDataStore(n);
  const takesRequests = (n: XpApmMapNode) => (services.get(n.id)?.calls ?? 0) > 0;
  // An entry point takes requests and no traced caller called it: browsers, a load balancer, or a caller on a host
  // without the tracer. A service that took no requests (idle, or only its own health checks) is an ordinary service.
  const roleOf = (n: XpApmMapNode): Role => (isDataStore(n) ? 'data' : n.kind === 'EXTERNAL' ? 'outside'
    : !(into.get(n.id)?.length) && takesRequests(n) ? 'entry' : 'service');
  const traffic = (id: string) => [...(into.get(id) ?? []), ...(outOf.get(id) ?? [])].reduce((s, e) => s + e.calls, 0) + (services.get(id)?.calls ?? 0);
  const busiest = (a: XpApmMapNode, b: XpApmMapNode) => traffic(b.id) - traffic(a.id) || a.label.localeCompare(b.label);

  const card = (n: XpApmMapNode, side: 'left' | 'right'): MapCard => {
    const svc = services.get(n.id);
    const ins = into.get(n.id) ?? [];
    const inCalls = ins.reduce((s, e) => s + e.calls, 0);
    const inErr = ins.reduce((s, e) => s + e.errors, 0);
    const health = svc ? errorHealth(svc.errorPct, svc.calls) : inCalls ? errorHealth(errPct(inCalls, inErr), inCalls) : 'UNKNOWN';
    const port = loopbackPort(n);
    return { node: n, role: roleOf(n), side, x: 0, y: 0, w: side === 'left' ? SVC_W : DEP_W, h: port != null ? ROW_H : CARD_H, health, icon: iconOf(n), service: svc,
      inPerMinute: svc ? undefined : inCalls / m, inErrorPct: svc || !inCalls ? undefined : errPct(inCalls, inErr), ...(port != null ? { port } : {}) };
  };
  const cards = new Map<string, MapCard>();
  o.nodes.forEach((n) => cards.set(n.id, card(n, left(n) ? 'left' : 'right')));
  const leftNodes = o.nodes.filter(left);
  const rightNodes = o.nodes.filter((n) => !left(n));

  // The right column's groups. Loopback ports are grouped by account: 127.0.0.1 on one host is not 127.0.0.1 on another,
  // but the map already joins an account's hosts, so the card says "loopback", not "this host".
  const accountOf = (n: XpApmMapNode) => n.accountId ?? Number(n.id.split(':')[1]);
  const loops = new Map<string, XpApmMapNode[]>();
  rightNodes.filter((n) => loopbackPort(n) != null).forEach((n) => {
    const key = `lo:${accountOf(n)}`;
    loops.set(key, [...(loops.get(key) ?? []), n]);
  });
  type Item = { kind: 'card'; node: XpApmMapNode } | { kind: 'box'; key: string; nodes: XpApmMapNode[] };
  const groups: { title: string; count: (items: Item[]) => string | undefined; items: Item[]; fixedLast?: (n: XpApmMapNode) => boolean }[] = [
    { title: 'Databases and queues', count: (i) => String(i.length), items: rightNodes.filter(isDataStore).sort(busiest).map((node) => ({ kind: 'card', node })) },
    { title: 'Loopback', count: (i) => { const k = i.reduce((s, it) => s + (it.kind === 'box' ? it.nodes.length : 0), 0); return `${k} port${k === 1 ? '' : 's'}`; },
      items: [...loops.entries()].sort(([a], [b]) => a.localeCompare(b)).map(([key, nodes]) => ({ kind: 'box', key, nodes: nodes.sort(busiest) })) },
    { title: 'Remote hosts', count: (i) => { const k = i.reduce((s, it) => s + (it.kind === 'card' && it.node.id.startsWith('ext-more:') ? it.node.members?.length || 1 : 1), 0); return `${k} host${k === 1 ? '' : 's'}`; },
      items: rightNodes.filter((n) => !isDataStore(n) && !n.id.startsWith('aws:') && loopbackPort(n) == null)
        .sort((a, b) => Number(a.id.startsWith('ext-more:')) - Number(b.id.startsWith('ext-more:')) || busiest(a, b)).map((node) => ({ kind: 'card', node })),
      fixedLast: (n) => n.id.startsWith('ext-more:') },
    { title: 'AWS', count: () => undefined, items: rightNodes.filter((n) => n.id.startsWith('aws:')).sort(busiest).map((node) => ({ kind: 'card', node })) },
  ];
  const boxes = new Map<string, MapBox>();
  const labels: MapLabel[] = [];
  const centre = (id: string) => { const c = cards.get(id)!; return c.y + c.h / 2; };

  const placeRight = (): number => {
    labels.length = 0;
    let y = 0;
    for (const g of groups) {
      if (!g.items.length) continue;
      labels.push({ x: 0, y, title: g.title, count: g.count(g.items) });
      y += GROUP_H;
      for (const it of g.items) {
        if (it.kind === 'card') {
          const c = cards.get(it.node.id)!;
          c.y = y;
          y += CARD_H + GAP_Y;
        } else {
          const h = BOX_HEAD + it.nodes.length * ROW_H + 2;
          const all = it.nodes.flatMap((n) => into.get(n.id) ?? []);
          const calls = all.reduce((s, e) => s + e.calls, 0);
          const errors = all.reduce((s, e) => s + e.errors, 0);
          boxes.set(it.key, { key: it.key, accountId: accountOf(it.nodes[0]), x: 0, y, w: DEP_W, h, ids: it.nodes.map((n) => n.id),
            perMinute: calls / m, errorPct: errPct(calls, errors), health: calls ? errorHealth(errPct(calls, errors), calls) : 'UNKNOWN' });
          it.nodes.forEach((n, i) => { cards.get(n.id)!.y = y + 1 + BOX_HEAD + i * ROW_H; });
          y += h + GAP_Y;
        }
      }
      y += GROUP_GAP - GAP_Y;
    }
    return Math.max(0, y - GROUP_GAP);
  };
  const leftGroups = () => [leftNodes.filter((n) => !n.system), leftNodes.filter((n) => n.system)];
  const placeLeft = (order: XpApmMapNode[][]): { h: number; labels: MapLabel[] } => {
    const out: MapLabel[] = [];
    let y = 0;
    order.forEach((list, k) => {
      if (!list.length) return;
      out.push({ x: 0, y, title: k === 0 ? 'Services' : 'System processes', count: String(list.length) });
      y += GROUP_H;
      list.forEach((n) => { cards.get(n.id)!.y = y; y += CARD_H + GAP_Y; });
      y += GROUP_GAP - GAP_Y;
    });
    return { h: Math.max(0, y - GROUP_GAP), labels: out };
  };

  // 1. What is called, busiest first. 2. Each service near the average height of what it calls (then a service that
  // calls nothing on the right near the services it talks to). 3. What is called near the average height of its callers.
  placeRight();
  const rightOf = (id: string) => [...(outOf.get(id) ?? []).map((e) => e.to), ...(into.get(id) ?? []).map((e) => e.from)].filter((x) => !left(byId.get(x)!));
  const leftOf = (id: string) => [...(outOf.get(id) ?? []).map((e) => e.to), ...(into.get(id) ?? []).map((e) => e.from)].filter((x) => left(byId.get(x)!));
  let score = new Map(leftNodes.map((n) => [n.id, mean(rightOf(n.id).map(centre)) ?? -1]));
  const sortLeft = () => leftGroups().map((list) => list.sort((a, b) => score.get(a.id)! - score.get(b.id)! || busiest(a, b)));
  placeLeft(sortLeft());
  score = new Map(leftNodes.map((n) => [n.id, score.get(n.id)! >= 0 ? score.get(n.id)! : mean(leftOf(n.id).map(centre)) ?? -1]));
  const order = sortLeft();
  const leftPlaced = placeLeft(order);
  const callers = (id: string) => mean([...(into.get(id) ?? []).map((e) => e.from), ...(outOf.get(id) ?? []).map((e) => e.to)].filter((x) => left(byId.get(x)!)).map(centre));
  for (const g of groups) {
    const byCallers = (a: XpApmMapNode, b: XpApmMapNode) => (callers(a.id) ?? Infinity) - (callers(b.id) ?? Infinity) || busiest(a, b);
    g.items.forEach((it) => { if (it.kind === 'box') it.nodes.sort(byCallers); });
    const rank = (it: Item) => (it.kind === 'card' ? (g.fixedLast?.(it.node) ? Infinity : callers(it.node.id) ?? Infinity) : mean(it.nodes.map((n) => callers(n.id) ?? 0)) ?? 0);
    g.items.sort((a, b) => rank(a) - rank(b) || (a.kind === 'card' && b.kind === 'card' ? busiest(a.node, b.node) : 0));
  }
  const rightH = placeRight();
  const leftH = leftPlaced.h;
  const height = Math.max(leftH, rightH) + 8;
  const lift = { left: (height - 8 - leftH) / 2, right: (height - 8 - rightH) / 2 };

  // Across: the gutters only when something runs in them, then the gap from what is left of the width.
  const sideOf = (id: string) => cards.get(id)!.side;
  const kindOf = (e: XpApmMapEdge): MapLine['kind'] => (sideOf(e.from) === 'left' ? (sideOf(e.to) === 'left' ? 'between' : 'forward') : sideOf(e.to) === 'left' ? 'back' : 'loop');
  const stubIds = leftNodes.filter((n) => roleOf(n) === 'entry').map((n) => n.id);
  const G = edges.some((e) => kindOf(e) === 'between') ? GUTTER : stubIds.length ? STUB_GUTTER : PAD;
  const RG = edges.some((e) => kindOf(e) === 'loop') ? LOOP_GUTTER : PAD;
  const hasRight = rightNodes.length > 0;
  const gap = Math.max(MIN_GAP, Math.min(MAX_GAP, available - G - SVC_W - DEP_W - RG));
  const DX = G + SVC_W + gap;
  const width = hasRight ? DX + DEP_W + RG : G + SVC_W + PAD;
  cards.forEach((c) => { c.x = c.side === 'left' ? G : DX; c.y += c.side === 'left' ? lift.left : lift.right; });
  boxes.forEach((b) => { b.x = DX; b.y += lift.right; });
  const outLabels = [...leftPlaced.labels.map((l) => ({ ...l, x: G, y: l.y + lift.left })), ...labels.map((l) => ({ ...l, x: DX, y: l.y + lift.right }))];

  // Where each line meets each card: its own height on that side, sorted by the height of its other end.
  const port = new Map<string, number>();
  const sides = new Map<string, { key: string; other: number }[]>();
  const at = (id: string, side: 'L' | 'R', key: string, other: number) => {
    const k = `${id}|${side}`;
    sides.set(k, [...(sides.get(k) ?? []), { key, other }]);
  };
  edges.forEach((e, i) => {
    const kind = kindOf(e);
    const a = centre(e.from);
    const b = centre(e.to);
    at(e.from, kind === 'forward' || kind === 'loop' ? 'R' : 'L', `${i}s`, b);
    at(e.to, kind === 'back' || kind === 'loop' ? 'R' : 'L', `${i}t`, a);
  });
  stubIds.forEach((id) => at(id, 'L', `u${id}`, centre(id)));
  sides.forEach((items, k) => {
    const c = cards.get(k.slice(0, k.lastIndexOf('|')))!;
    const pad = Math.min(8, c.h / 4);
    items.sort((p, q) => p.other - q.other || p.key.localeCompare(q.key));
    items.forEach((it, j) => port.set(it.key, c.y + pad + ((j + 0.5) * (c.h - 2 * pad)) / items.length));
  });

  const lines: MapLine[] = edges.map((e, i) => {
    const kind = kindOf(e);
    const y1 = port.get(`${i}s`)!;
    const y2 = port.get(`${i}t`)!;
    let curve: Curve;
    let tip: MapTip;
    let label: MapLine['label'];
    if (kind === 'forward' || kind === 'back') {
      const x1 = kind === 'forward' ? G + SVC_W : DX;
      const x2 = kind === 'forward' ? DX : G + SVC_W;
      const s = kind === 'forward' ? 1 : -1;
      const dx = Math.abs(x2 - x1) / 2;
      curve = [x1, y1, x1 + s * dx, y1, x2 - s * dx, y2, x2 - s * ARROW, y2];
      tip = { x: x2, y: y2, dir: s as 1 | -1 };
      label = { x: x2 - s * 10, y: y2, anchor: s > 0 ? 'end' : 'start' };
    } else if (kind === 'between') {
      const b = Math.min(G - 16, 22 + Math.abs(y2 - y1) * 0.3);
      curve = [G, y1, G - b, y1, G - b, y2, G - ARROW, y2];
      tip = { x: G, y: y2, dir: 1 };
      label = { x: 6, y: (y1 + y2) / 2, anchor: 'start' };
    } else {
      const xr = DX + DEP_W;
      const b = Math.min(RG - 12, 18 + Math.abs(y2 - y1) * 0.3);
      curve = [xr, y1, xr + b, y1, xr + b, y2, xr + ARROW, y2];
      tip = { x: xr, y: y2, dir: -1 };
      label = { x: DX - 10, y: y2, anchor: 'end' };
    }
    const perMinute = e.calls / m;
    const ep = errPct(e.calls, e.errors);
    return { edge: e, d: pathOf(curve), curve, tip, label, kind, width: lineWidth(perMinute), health: errorHealth(ep, e.calls), perMinute, errorPct: ep };
  });
  const stubs: MapStub[] = stubIds.map((id) => {
    const y = port.get(`u${id}`)!;
    const svc = services.get(id)!;
    const curve: Curve = [2, y, (2 + G - ARROW) / 3, y, (2 * (G - ARROW) + 2) / 3, y, G - ARROW, y];
    return { id, d: pathOf(curve), curve, tip: { x: G, y, dir: 1 }, perMinute: svc.perMinute, errorPct: svc.errorPct, width: lineWidth(svc.perMinute) };
  });
  return { cards: [...cards.values()], boxes: [...boxes.values()], labels: outLabels, lines, stubs, width, height, order: order.flat().map((n) => n.id) };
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

/** A curve as points about `step` pixels apart along it, and its length, for things that travel along it. */
export function sampleCurve(c: Curve, step = 3): { points: Float32Array; length: number } {
  const fine: [number, number][] = [];
  for (let i = 0; i <= 64; i++) fine.push(curveAt(c, i / 64));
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
