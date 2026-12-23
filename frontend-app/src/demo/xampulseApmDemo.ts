/**
 * XamPulse APM demo data (demo account only): a small shop. storefront calls orders-api, which writes Postgres, calls
 * payments (which calls Stripe) and publishes to Kafka for inventory-worker. Payments times out on Stripe now and
 * then, which fails the checkout up the chain. Deterministic, built with the server's rules. DEMO figures.
 */
import type {
  XpApmErrorGroup, XpApmMapEdge, XpApmMapNode, XpApmMember, XpApmOperation, XpApmOperationDetail, XpApmOverview, XpApmPeerCall, XpApmPeerCalls, XpApmPoint, XpApmService, XpApmServiceCalls,
  XpApmServiceDetail, XpApmSpan, XpApmTrace, XpApmTraceRow, XpApmTracedHost,
} from '../types/xampulse';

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

interface DemoService { name: string; perMin: number; errPct: number; p50: number; p95: number; p99: number; hosts: string[]; container?: string }
const SERVICES: DemoService[] = [
  { name: 'storefront', perMin: 118, errPct: 1.2, p50: 142, p95: 410, p99: 3300, hosts: ['i-demo0001', 'i-demo0002'] },
  { name: 'orders-api', perMin: 84, errPct: 1.4, p50: 96, p95: 320, p99: 3150, hosts: ['i-demo0004', 'i-demo0005'], container: 'api' },
  { name: 'payments', perMin: 31, errPct: 3.9, p50: 210, p95: 690, p99: 3050, hosts: ['i-demo0004'] },
  { name: 'inventory-worker', perMin: 30, errPct: 0, p50: 18, p95: 44, p99: 70, hosts: ['i-demo0005'] },
];

const svcId = (s: string) => `svc:${ACCOUNT_ID}:${s}`;
const round = (v: number) => Math.round(v * 100) / 100;

/** The hosts that sent spans in the range, busiest first: each one's share of its services' requests (DEMO figures). */
export function apmHosts(from: number, to: number): XpApmTracedHost[] {
  const minutes = Math.max(1, (to - from) / MIN);
  const by = new Map<string, { calls: number; services: number }>();
  SERVICES.forEach((s) => s.hosts.forEach((h) => {
    const v = by.get(h) ?? { calls: 0, services: 0 };
    by.set(h, { calls: v.calls + Math.round((s.perMin * minutes) / s.hosts.length), services: v.services + 1 });
  }));
  return [...by.entries()].map(([instanceId, v]) => ({ accountId: ACCOUNT_ID, instanceId, ...v }))
    .sort((a, b) => b.calls - a.calls || a.instanceId.localeCompare(b.instanceId));
}

/**
 * The map on some hosts only, by the server's rules: a service's numbers are its picked hosts' share, a call is split
 * evenly over the hosts at each end, and an end on a host not picked is drawn as that host (an entry point when it
 * called in, a card in the account's network when it answered).
 */
function narrowOverview(o: XpApmOverview, picked: readonly string[], hostName: (id: string) => string): XpApmOverview {
  const set = new Set(picked);
  const hostsOf = new Map(SERVICES.map((s) => [svcId(s.name), s.hosts]));
  const shareOf = (id: string) => { const h = hostsOf.get(id); return h ? h.filter((x) => set.has(x)).length / h.length : 1; };
  const services = o.services.filter((s) => shareOf(svcId(s.service)) > 0).map((s) => {
    const k = shareOf(svcId(s.service));
    return { ...s, calls: Math.round(s.calls * k), errors: Math.round(s.errors * k), perMinute: round(s.perMinute * k), hosts: Math.round(s.hosts * k) };
  });
  const nodes = new Map<string, XpApmMapNode>();
  o.nodes.forEach((n) => {
    if (n.kind !== 'SERVICE') { nodes.set(n.id, n); return; }
    const svc = services.find((x) => svcId(x.service) === n.id);
    if (svc) nodes.set(n.id, { ...n, calls: svc.calls, errors: svc.errors });
  });
  const edges = new Map<string, XpApmMapEdge>();
  const members = new Map<string, Map<string, XpApmMember>>();
  const add = (from: string, to: string, calls: number, errors: number, e: XpApmMapEdge) => {
    if (calls <= 0) return;
    const prev = edges.get(`${from}>${to}`);
    edges.set(`${from}>${to}`, prev ? { ...prev, calls: prev.calls + calls, errors: prev.errors + errors } : { ...e, from, to, calls, errors });
  };
  const hostNode = (id: string, host: string, entry: boolean, service: string, calls: number, errors: number, p95?: number | null) => {
    nodes.set(id, nodes.get(id) ?? { id, label: hostName(host), kind: entry ? 'ENTRY' : 'EXTERNAL', accountId: ACCOUNT_ID, place: 'NETWORK',
      note: entry ? 'Requests from services on this host, which is outside the hosts in view.'
        : 'Services on this host, which is outside the hosts in view: calls to them are counted here.' });
    const m = members.get(id) ?? new Map<string, XpApmMember>();
    const prev = m.get(service);
    m.set(service, { label: service, calls: (prev?.calls ?? 0) + calls, errors: (prev?.errors ?? 0) + errors, p95Ms: p95 ?? undefined });
    members.set(id, m);
  };
  o.edges.forEach((e) => {
    const a = hostsOf.get(e.from);
    const b = hostsOf.get(e.to);
    if (!a) { if (shareOf(e.to) > 0) add(e.from, e.to, Math.round(e.calls * shareOf(e.to)), Math.round(e.errors * shareOf(e.to)), e); return; }
    if (!b) { if (shareOf(e.from) > 0) add(e.from, e.to, Math.round(e.calls * shareOf(e.from)), Math.round(e.errors * shareOf(e.from)), e); return; }
    a.forEach((ha) => b.forEach((hb) => {
      const w = 1 / (a.length * b.length);
      const calls = Math.round(e.calls * w);
      const errors = Math.round(e.errors * w);
      const caller = e.from.slice(svcId('').length);
      const callee = e.to.slice(svcId('').length);
      if (set.has(ha) && set.has(hb)) add(e.from, e.to, calls, errors, e);
      else if (set.has(ha)) { const id = `host:${ACCOUNT_ID}:${hb}`; hostNode(id, hb, false, callee, calls, errors, e.p95Ms); add(e.from, id, calls, errors, e); }
      else if (set.has(hb)) { const id = `in:${ACCOUNT_ID}:host:${ha}`; hostNode(id, ha, true, caller, calls, errors, e.p95Ms); add(id, e.to, calls, errors, e); }
    }));
  });
  members.forEach((m, id) => { const n = nodes.get(id); if (n) nodes.set(id, { ...n, members: [...m.values()].sort((x, y) => y.calls - x.calls) }); });
  const linked = new Set([...edges.values()].flatMap((e) => [e.from, e.to]));
  return { ...o, services, nodes: [...nodes.values()].filter((n) => n.kind === 'SERVICE' || linked.has(n.id)), edges: [...edges.values()] };
}

export function apmOverview(from: number, to: number, picked: readonly string[] = [], hostName: (id: string) => string = (id) => id): XpApmOverview {
  const all = allHostsOverview(from, to);
  return picked.length ? narrowOverview(all, picked, hostName) : all;
}

function allHostsOverview(from: number, to: number): XpApmOverview {
  const minutes = Math.max(1, (to - from) / MIN);
  const services: XpApmService[] = SERVICES.map((s) => {
    const calls = Math.round(s.perMin * minutes);
    const errors = Math.round((calls * s.errPct) / 100);
    return { accountId: ACCOUNT_ID, service: s.name, calls, errors, errorPct: calls ? round((errors * 100) / calls) : 0, perMinute: s.perMin,
      p50Ms: s.p50, p95Ms: s.p95, p99Ms: s.p99, maxMs: s.p99 * 1.4, hosts: s.hosts.length, lastSeen: new Date(to - 20_000).toISOString() };
  });
  const byName = new Map(services.map((s) => [s.service, s]));
  const nodes: XpApmMapNode[] = [
    ...services.map((s) => ({ id: svcId(s.service), label: s.service, kind: 'SERVICE' as const, accountId: ACCOUNT_ID, service: s.service, calls: s.calls, errors: s.errors, p95Ms: s.p95Ms })),
    { id: `db:${ACCOUNT_ID}:postgresql:demo-orders-db`, label: 'postgresql on demo-orders-db', kind: 'DATABASE', accountId: ACCOUNT_ID },
    { id: `queue:${ACCOUNT_ID}:kafka`, label: 'kafka', kind: 'QUEUE', accountId: ACCOUNT_ID },
    // Named from the DNS lookups on the payments hosts; the tracer saw these calls by address (documentation-range IPs).
    { id: `ext:${ACCOUNT_ID}:api.stripe.com`, label: 'api.stripe.com', kind: 'EXTERNAL', accountId: ACCOUNT_ID,
      members: [{ label: '192.0.2.10', calls: Math.round(19 * minutes), errors: Math.round(0.8 * minutes), p95Ms: 690 },
        { label: '198.51.100.24', calls: Math.round(12 * minutes), errors: Math.round(0.4 * minutes), p95Ms: 650 }] },
    // orders-api's AWS calls, one node broken down by AWS service and region; SQS fails in one region (see apmAwsCalls).
    { id: `aws:${ACCOUNT_ID}`, label: 'AWS APIs (2 services)', kind: 'EXTERNAL', accountId: ACCOUNT_ID,
      members: [{ label: 's3 \u00b7 us-east-1', calls: Math.round(14 * minutes), errors: 0, p95Ms: 48 },
        { label: 'sqs \u00b7 2 regions', calls: Math.round(9 * minutes), errors: Math.round(3 * minutes), p95Ms: 130 }] },
  ];
  const e = (from1: string, to1: string, perMin: number, errPct: number, p95: number, measured = true): XpApmMapEdge => {
    const calls = Math.round(perMin * minutes);
    return { from: from1, to: to1, calls, errors: Math.round((calls * errPct) / 100), p95Ms: p95, measured };
  };
  const sampled = minutes > 6 * 60;
  const edges: XpApmMapEdge[] = [
    e(svcId('storefront'), svcId('orders-api'), byName.get('orders-api')!.perMinute, 1.4, 330, !sampled),
    e(svcId('orders-api'), svcId('payments'), 31, 3.9, 700, !sampled),
    e(svcId('orders-api'), svcId('inventory-worker'), 30, 0, 46, !sampled),
    e(svcId('orders-api'), `db:${ACCOUNT_ID}:postgresql:demo-orders-db`, 252, 0, 38),
    e(svcId('inventory-worker'), `db:${ACCOUNT_ID}:postgresql:demo-orders-db`, 30, 0, 12),
    e(svcId('payments'), `ext:${ACCOUNT_ID}:api.stripe.com`, 31, 3.9, 680),
    e(svcId('orders-api'), `aws:${ACCOUNT_ID}`, 23, 13, 120),
  ];
  return { services, nodes, edges, mapSampled: sampled,
    notes: sampled ? [`Calls between services are counted from one trace in ${Math.ceil(minutes / 360)} for this range, then scaled up: narrow the range for exact numbers. Calls to databases and remote hosts are exact.`] : [] };
}

const OPS: Record<string, { endpoints: [string, string, number, number, number][]; out: [string, string, string | undefined, string | undefined, number, number, number][] }> = {
  // name, kind, share of the service's requests, error %, p95 ms
  storefront: { endpoints: [['GET /checkout', 'SERVER', 0.35, 3.2, 3300], ['GET /products/{id}', 'SERVER', 0.5, 0.1, 120], ['GET /', 'SERVER', 0.15, 0, 60]],
    // name, kind, db, peer, calls per request, error %, p95
    out: [['POST', 'CLIENT', undefined, 'orders-api', 0.7, 1.4, 330]] },
  'orders-api': { endpoints: [['POST /api/orders', 'SERVER', 0.5, 2.8, 3150], ['GET /api/orders/{id}', 'SERVER', 0.5, 0, 80]],
    out: [['INSERT xamops.orders', 'CLIENT', 'postgresql', 'demo-orders-db', 1, 0, 22], ['SELECT xamops.orders', 'CLIENT', 'postgresql', 'demo-orders-db', 2, 0, 38],
      ['POST', 'CLIENT', undefined, 'payments', 0.37, 3.9, 700], ['orders.created publish', 'PRODUCER', undefined, 'kafka', 0.36, 0, 9]] },
  payments: { endpoints: [['POST /charge', 'SERVER', 1, 3.9, 3050]], out: [['POST', 'CLIENT', undefined, 'api.stripe.com', 1, 3.9, 3000]] },
  'inventory-worker': { endpoints: [['orders.created process', 'CONSUMER', 1, 0, 44]], out: [['UPDATE xamops.stock', 'CLIENT', 'postgresql', 'demo-orders-db', 1, 0, 12]] },
};

export function apmService(service: string, from: number, to: number, host?: string): XpApmServiceDetail | null {
  const s = SERVICES.find((x) => x.name === service);
  if (!s) return null;
  const share = host ? (s.hosts.includes(host) ? 1 / s.hosts.length : 0) : 1;
  if (!share) return null;
  const minutes = Math.max(1, (to - from) / MIN);
  const calls = Math.round(s.perMin * minutes * share);
  const errors = Math.round((calls * s.errPct) / 100);
  const summary: XpApmService = { accountId: ACCOUNT_ID, service, calls, errors, errorPct: calls ? round((errors * 100) / calls) : 0, perMinute: round(s.perMin * share),
    p50Ms: s.p50, p95Ms: s.p95, p99Ms: s.p99, maxMs: s.p99 * 1.4, hosts: host ? 1 : s.hosts.length, lastSeen: new Date(to - 20_000).toISOString() };
  const stepSec = [60, 120, 300, 600, 900, 1800, 3600, 10800, 21600, 43200, 86400].find((x) => x >= Math.max(60, (to - from) / 1000 / 120)) ?? 86400;
  const r = rng(service.length * 31 + 7);
  const series: XpApmPoint[] = [];
  for (let t = Math.floor(from / (stepSec * 1000)) * stepSec * 1000; t < to; t += stepSec * 1000) {
    const wave = 1 + 0.18 * Math.sin(t / 3_600_000) + (r() - 0.5) * 0.12;
    const burst = service !== 'inventory-worker' && r() < 0.06 ? 4 : 1;
    series.push({ t, perMinute: round(s.perMin * share * wave), errorsPerMinute: round(((s.perMin * share * s.errPct) / 100) * burst * (0.6 + r() * 0.8)),
      p50Ms: round(s.p50 * (0.9 + r() * 0.2)), p95Ms: round(s.p95 * (0.85 + r() * 0.3) * (burst > 1 ? 2.5 : 1)), p99Ms: round(s.p99 * (0.8 + r() * 0.4)) });
  }
  const ops = OPS[service];
  const entryTime = ops.endpoints.reduce((sum, [, , sh, , p95]) => sum + calls * sh * p95 * 0.4, 0);
  const endpoints: XpApmOperation[] = ops.endpoints.map(([name, kind, sh, err, p95]) => {
    const c = Math.round(calls * sh);
    const time = c * p95 * 0.4;
    return { name, kind, entry: true, calls: c, errors: Math.round((c * err) / 100), errorPct: err, timeMs: round(time), timeSharePct: round((time * 100) / entryTime),
      p50Ms: round(p95 * 0.35), p95Ms: p95, p99Ms: round(p95 * 1.6), maxMs: round(p95 * 2.2) };
  });
  const callsOut: XpApmOperation[] = ops.out.map(([name, kind, db, peer, per, err, p95]) => {
    const c = Math.round(calls * per);
    const time = c * p95 * 0.4;
    return { name, kind, entry: false, dbSystem: db, peer, calls: c, errors: Math.round((c * err) / 100), errorPct: err, timeMs: round(time),
      timeSharePct: Math.min(100, round((time * 100) / entryTime)), p50Ms: round(p95 * 0.35), p95Ms: p95, p99Ms: round(p95 * 1.5), maxMs: round(p95 * 2) };
  });
  const hosts = (host ? [host] : s.hosts).map((h) => ({ instanceId: h, calls: Math.round(calls / (host ? 1 : s.hosts.length)), errors: Math.round(errors / (host ? 1 : s.hosts.length)) }));
  const rows = apmTraces(from, to, { service, limit: 60 });
  // The same hours yesterday and last week: checkout got slower and fails more since yesterday's release (DEMO figures).
  const comparisons = ([['yesterday', 86_400], ['last week', 7 * 86_400]] as const).filter(([, off]) => to - from <= off * 1000).map(([label, off]) => ({
    label, offsetSec: off, from: new Date(from - off * 1000).toISOString(), to: new Date(to - off * 1000).toISOString(),
    summary: { ...summary, p95Ms: round(s.p95 / (label === 'yesterday' ? 1.18 : 1.05)), perMinute: round(summary.perMinute * 0.94) },
    endpoints: endpoints.map((o) => (o.name === 'GET /checkout'
      ? { ...o, p95Ms: round((o.p95Ms ?? 0) / (label === 'yesterday' ? 1.5 : 1.1)), errorPct: label === 'yesterday' ? 0.8 : 2.9 }
      : { ...o, p95Ms: round((o.p95Ms ?? 0) * 0.97) })),
  }));
  return { accountId: ACCOUNT_ID, service, from: new Date(from).toISOString(), to: new Date(to).toISOString(), stepSec, summary, series, endpoints, callsOut, hosts,
    slowest: [...rows].sort((a, b) => b.durationMs - a.durationMs).slice(0, 10), failed: rows.filter((x) => x.status === 'ERROR').slice(0, 10), comparisons };
}

/** Where a demo service runs: its hosts and its container (the changes on its charts are theirs). */
export function apmServicePlaces(service: string): { hosts: string[]; container?: string } | null {
  const s = SERVICES.find((x) => x.name === service);
  return s ? { hosts: s.hosts, container: s.container } : null;
}

const traceId = (i: number) => `dec0de${i.toString(16).padStart(26, '0')}`;
const spanId = (i: number, n: number) => `${(i * 16 + n).toString(16).padStart(16, '0')}`;
const failedTrace = (i: number) => i % 9 === 4;

/** One checkout through all four services; i decides its timing and whether Stripe timed out. */
function checkout(i: number, to: number, startAt?: number): XpApmTrace {
  const r = rng(1000 + i);
  const jitter = Math.floor(r() * 9000);
  const start = startAt ?? to - i * 37_000 - jitter;
  const failed = failedTrace(i);
  const spans: XpApmSpan[] = [];
  let n = 0;
  const add = (parent: XpApmSpan | null, service: string, name: string, kind: string, startMs: number, durationMs: number, extra: Partial<XpApmSpan> = {}): XpApmSpan => {
    const host = service === 'storefront' ? (i % 2 ? 'i-demo0001' : 'i-demo0002') : service === 'orders-api' ? (i % 2 ? 'i-demo0004' : 'i-demo0005') : service === 'payments' ? 'i-demo0004' : 'i-demo0005';
    const s: XpApmSpan = { spanId: spanId(i, n++), parentSpanId: parent?.spanId, service, name, kind, ts: new Date(start + startMs).toISOString(), startMs, durationMs,
      status: 'UNSET', instanceId: host, containerName: service === 'orders-api' ? 'api' : undefined, containerId: service === 'orders-api' ? 'ab'.repeat(32) : undefined,
      attributes: {}, resource: { 'service.name': service, 'telemetry.sdk.language': service === 'storefront' ? 'nodejs' : service === 'inventory-worker' ? 'python' : 'java', 'host.name': host }, ...extra };
    spans.push(s);
    return s;
  };
  const stripeMs = failed ? 3000 + r() * 40 : 140 + r() * 260;
  const payMs = stripeMs + 18 + r() * 10;
  const ordersMs = 12 + 22 + payMs + 14 + 6;
  const total = ordersMs + 40 + r() * 30;
  const err = (msg: string, type: string): Partial<XpApmSpan> => ({ status: 'ERROR', exceptionType: type, exceptionMessage: msg,
    exceptionStack: `${type}: ${msg}\n\tat com.demo.payments.StripeClient.charge(StripeClient.java:88)\n\tat com.demo.payments.ChargeController.charge(ChargeController.java:41)` });
  const root = add(null, 'storefront', 'GET /checkout', 'SERVER', 0, total, { httpMethod: 'GET', httpRoute: '/checkout', httpStatus: failed ? 502 : 200,
    attributes: { 'http.request.method': 'GET', 'http.route': '/checkout', 'http.response.status_code': failed ? '502' : '200' }, ...(failed ? { status: 'ERROR', statusMessage: 'orders-api answered 502' } : {}) });
  const call = add(root, 'storefront', 'POST', 'CLIENT', 20, ordersMs + 6, { httpMethod: 'POST', peer: 'orders-api', httpStatus: failed ? 502 : 201, ...(failed ? { status: 'ERROR' } : {}) });
  const orders = add(call, 'orders-api', 'POST /api/orders', 'SERVER', 22, ordersMs, { httpMethod: 'POST', httpRoute: '/api/orders', httpStatus: failed ? 502 : 201,
    ...(failed ? err('payment failed: Read timed out', 'com.demo.orders.PaymentFailedException') : {}) });
  add(orders, 'orders-api', 'SELECT xamops.orders', 'CLIENT', 25, 12, { dbSystem: 'postgresql', dbName: 'xamops', peer: 'demo-orders-db', dbStatement: 'SELECT id, status FROM orders WHERE customer_id = ? AND status = ?' });
  add(orders, 'orders-api', 'INSERT xamops.orders', 'CLIENT', 38, 20, { dbSystem: 'postgresql', dbName: 'xamops', peer: 'demo-orders-db', dbStatement: 'INSERT INTO orders (customer_id, total, status) VALUES (?, ?, ?)' });
  const payCall = add(orders, 'orders-api', 'POST', 'CLIENT', 60, payMs + 4, { httpMethod: 'POST', peer: 'payments', httpStatus: failed ? 502 : 200, ...(failed ? { status: 'ERROR' } : {}) });
  const pay = add(payCall, 'payments', 'POST /charge', 'SERVER', 62, payMs, { httpMethod: 'POST', httpRoute: '/charge', httpStatus: failed ? 502 : 200,
    ...(failed ? err('Read timed out after 3000 ms', 'com.stripe.exception.ApiConnectionException') : {}) });
  add(pay, 'payments', 'POST', 'CLIENT', 70, stripeMs, { httpMethod: 'POST', peer: 'api.stripe.com', urlPath: '/v1/charges', ...(failed ? { status: 'ERROR', statusMessage: 'Read timed out' } : { httpStatus: 200 }) });
  if (!failed) {
    const pub = add(orders, 'orders-api', 'orders.created publish', 'PRODUCER', 64 + payMs, 5, { messagingSystem: 'kafka', peer: 'kafka' });
    const consume = add(pub, 'inventory-worker', 'orders.created process', 'CONSUMER', 75 + payMs, 16 + r() * 12, { messagingSystem: 'kafka' });
    add(consume, 'inventory-worker', 'UPDATE xamops.stock', 'CLIENT', 78 + payMs, 8 + r() * 4, { dbSystem: 'postgresql', dbName: 'xamops', peer: 'demo-orders-db', dbStatement: 'UPDATE stock SET reserved = reserved + ? WHERE sku = ?' });
  }
  return { accountId: ACCOUNT_ID, traceId: traceId(i), start: new Date(start).toISOString(), durationMs: round(total), services: new Set(spans.map((s) => s.service)).size,
    errors: spans.filter((s) => s.status === 'ERROR').length, spans, truncated: false, notes: [] };
}

/** A demo trace by id; at (the list row's time) pins its start so the drawer shows the same request. */
export function apmTrace(id: string, at?: number): XpApmTrace | null {
  if (!/^dec0de[0-9a-f]{26}$/.test(id)) return null;
  const i = parseInt(id.slice(6), 16);
  if (i < 1 || i > 5000) return null;
  return checkout(i, Date.now(), at);
}

/** What the demo shop asked of an outside address (the map's panel). DEMO figures. */
export function apmPeerCalls(peers: string[], from: number, to: number, caller?: string): XpApmPeerCalls {
  const minutes = Math.max(1, (to - from) / MIN);
  const calls: XpApmPeerCall[] = [];
  if (peers.includes('api.stripe.com') && (!caller || caller === 'payments')) {
    const n = Math.round(31 * minutes);
    calls.push({ caller: 'payments', request: 'POST /v1/charges', calls: n, failed: Math.round(n * 0.039), noResponse: 0, statusCodes: [200, 504],
      p50Ms: 180, p95Ms: 3000, lastSeen: new Date(to - 40_000).toISOString(), exampleTraceId: traceId(4), exampleAt: new Date(to - 4 * 37_000).toISOString(), exampleFailed: true });
  }
  return { peers, calls };
}

/** What the demo shop asked of one AWS service, endpoint by endpoint: SQS is refused in eu-west-1. DEMO figures. */
export function apmAwsCalls(service: string, from: number, to: number, caller?: string): XpApmPeerCalls {
  const minutes = Math.max(1, (to - from) / MIN);
  if (caller && caller !== 'orders-api') return { peers: [], recognized: `AWS ${service}`, calls: [] };
  const row = (peer: string, request: string, perMin: number, failedPct: number, codes: number[], p95: number, k: number, errorMessage?: string): XpApmPeerCall => {
    const n = Math.round(perMin * minutes);
    return { caller: 'orders-api', peer, request, calls: n, failed: Math.round((n * failedPct) / 100), noResponse: 0, statusCodes: codes, p50Ms: round(p95 * 0.4), p95Ms: p95,
      lastSeen: new Date(to - 25_000).toISOString(), exampleTraceId: traceId(40 + k), exampleAt: new Date(to - (k + 2) * 41_000).toISOString(), exampleFailed: failedPct > 0, errorMessage };
  };
  const calls = service === 'sqs'
    ? [row('sqs.eu-west-1.amazonaws.com', 'POST /', 3, 100, [403], 95, 1,
      'AccessDenied: orders-api-role is not authorized to perform sqs:SendMessage on arn:aws:sqs:eu-west-1:123456789012:orders-eu (DEMO)'),
    row('sqs.us-east-1.amazonaws.com', 'POST /', 6, 0, [200], 140, 2)]
    : service === 's3' ? [row('s3.us-east-1.amazonaws.com', 'PUT /demo-invoices/{id}', 14, 0, [200], 48, 3)] : [];
  return { peers: [...new Set(calls.map((c) => c.peer ?? ''))], recognized: `AWS ${service}`, calls };
}

/** Endpoints seen specifically on one service-to-service edge in the demo shop. */
export function apmServiceCalls(caller: string, callee: string, from: number, to: number): XpApmServiceCalls {
  const overview = apmOverview(from, to);
  const edge = overview.edges.find((e) => e.from === svcId(caller) && e.to === svcId(callee));
  const connected: Record<string, string[]> = {
    'storefront>orders-api': ['POST /api/orders'],
    'orders-api>payments': ['POST /charge'],
    'orders-api>inventory-worker': ['orders.created process'],
  };
  const names = connected[`${caller}>${callee}`] ?? [];
  const endpointDefs = OPS[callee]?.endpoints.filter(([name]) => names.includes(name)) ?? [];
  const total = edge?.calls ?? 0;
  const calls = endpointDefs.map(([request, , , errPct, p95], index) => {
    const n = index === endpointDefs.length - 1 ? total : Math.round(total / Math.max(1, endpointDefs.length));
    const errors = Math.round((n * errPct) / 100);
    return { request, calls: n, errors, statusCodes: errors ? [200, 502] : [200], p50Ms: round(p95 * 0.35), p95Ms: p95,
      lastSeen: new Date(to - 20_000).toISOString(), exampleTraceId: traceId(errors ? 4 : 1),
      exampleAt: new Date(to - (errors ? 4 : 1) * 37_000).toISOString(), exampleFailed: errors > 0 };
  });
  return { accountId: ACCOUNT_ID, caller, callee, calls };
}

/**
 * One demo endpoint's drawer, from the same rows its service page lists: its series scaled from the service's, its
 * failures grouped from the demo traces' error messages as the server groups them, where it ran, and examples.
 */
export function apmOperation(service: string, kind: string, name: string, from: number, to: number, host?: string, dbSystem?: string, peer?: string): XpApmOperationDetail | null {
  if (kind === 'CLIENT' || kind === 'PRODUCER') return apmCallOut(service, kind, name, dbSystem ?? '', peer ?? '', from, to, host);
  const detail = apmService(service, from, to, host);
  const row = detail?.endpoints.find((o) => o.name === name && o.kind === kind);
  if (!detail || !row || !row.calls) return null;
  const all = detail.summary;
  const share = all?.calls ? row.calls / all.calls : 0;
  const errShare = all?.errors ? row.errors / all.errors : 0;
  const lat = (v: number | undefined, of: number | undefined) => (v == null || !of ? undefined : round(v * ((row.p95Ms ?? 0) / of)));
  const series = detail.series.map((p) => ({ t: p.t, perMinute: round(p.perMinute * share), errorsPerMinute: round(p.errorsPerMinute * errShare),
    p50Ms: lat(p.p50Ms, all?.p95Ms), p95Ms: lat(p.p95Ms, all?.p95Ms), p99Ms: lat(p.p99Ms, all?.p95Ms) }));
  const rows = apmTraces(from, to, { service, operation: name, limit: 200 }).filter((r) => !host || r.instanceId === host);
  const failedRows = rows.filter((r) => r.status === 'ERROR').sort((a, b) => Date.parse(b.ts) - Date.parse(a.ts));
  const groups = new Map<string, { g: XpApmErrorGroup; n: number; hosts: Set<string> }>();
  failedRows.forEach((r) => {
    const entry = apmTrace(r.traceId, Date.parse(r.ts))?.spans.find((s) => s.spanId === r.spanId);
    const text = entry?.exceptionMessage ?? entry?.statusMessage ?? '';
    const message = failureTemplate(text);
    const k = `${r.exceptionType ?? ''}|${message ?? ''}|${r.httpStatus ?? 0}`;
    const cur = groups.get(k);
    if (cur) {
      cur.n += 1;
      cur.hosts.add(r.instanceId ?? '');
      cur.g.firstSeen = r.ts;
    } else {
      groups.set(k, { n: 1, hosts: new Set([r.instanceId ?? '']), g: { exceptionType: r.exceptionType, message, sample: text || undefined, httpStatus: r.httpStatus, count: 0, hosts: 0,
        instanceId: r.instanceId, containerName: r.containerName, firstSeen: r.ts, lastSeen: r.ts, exampleTraceId: r.traceId, exampleAt: r.ts } });
    }
  });
  // The demo traces are a sample of the requests: each group's count is its share of the endpoint's failures.
  const errors = [...groups.values()].map(({ g, n, hosts }) => ({ ...g, count: Math.max(1, Math.round((row.errors * n) / failedRows.length)), hosts: hosts.size }))
    .sort((a, b) => b.count - a.count);
  const places = SERVICES.find((s) => s.name === service)?.container;
  return { accountId: ACCOUNT_ID, service, kind, name, held: 0, from: new Date(from).toISOString(), to: new Date(to).toISOString(), stepSec: detail.stepSec,
    summary: { ...row, timeSharePct: 0 }, series, errors,
    places: detail.hosts.map((h) => ({ instanceId: h.instanceId, containerName: places, containerId: places ? 'ab'.repeat(32) : undefined,
      calls: Math.round(row.calls / detail.hosts.length), errors: Math.round(row.errors / detail.hosts.length), p95Ms: row.p95Ms })),
    slowest: [...rows].sort((a, b) => b.durationMs - a.durationMs).slice(0, 10), failed: failedRows.slice(0, 10) };
}

/** A failure's message with its numbers and ids as '#', as the server groups them. */
const failureTemplate = (text: string): string | undefined => text.replace(/[0-9a-fA-F]{8,}(-[0-9a-fA-F]{4,})*/g, '#').replace(/[0-9]+/g, '#') || undefined;

/**
 * One demo call out's drawer, from the demo traces: each matching client or producer span, the request of the same
 * service it was made in (its nearest entry ancestor), what it sent and why it failed. The traces are a sample of the
 * calls, so counts are scaled to the call's row on the service page. DEMO figures.
 */
function apmCallOut(service: string, kind: string, name: string, dbSystem: string, peer: string, from: number, to: number, host?: string): XpApmOperationDetail | null {
  const detail = apmService(service, from, to, host);
  const row = detail?.callsOut.find((o) => o.kind === kind && o.name === name && (o.dbSystem ?? '') === dbSystem && (o.peer ?? '') === peer);
  if (!detail || !row || !row.calls) return null;
  const max = Math.min(200, Math.max(1, Math.floor((to - from) / 37_000)));
  const seen: { span: XpApmSpan; trace: XpApmTrace; caller?: XpApmSpan }[] = [];
  for (let i = 1; i <= max; i++) {
    const t = checkout(i, to);
    const byId = new Map(t.spans.map((s) => [s.spanId, s]));
    t.spans.filter((s) => s.service === service && s.kind === kind && s.name === name && (s.dbSystem ?? '') === dbSystem && (s.peer ?? '') === peer
      && Date.parse(s.ts) >= from && (!host || s.instanceId === host)).forEach((span) => {
      let up = span.parentSpanId ? byId.get(span.parentSpanId) : undefined;
      while (up && !(up.service === service && (up.kind === 'SERVER' || up.kind === 'CONSUMER'))) up = up.parentSpanId ? byId.get(up.parentSpanId) : undefined;
      seen.push({ span, trace: t, caller: up });
    });
  }
  if (!seen.length) return null;
  const scale = row.calls / seen.length;
  const asRow = ({ span, trace }: { span: XpApmSpan; trace: XpApmTrace }): XpApmTraceRow => ({ accountId: ACCOUNT_ID, traceId: trace.traceId, spanId: span.spanId, ts: span.ts,
    service, name, durationMs: round(span.durationMs), status: span.status === 'ERROR' ? 'ERROR' : 'UNSET', httpStatus: span.httpStatus, instanceId: span.instanceId,
    containerName: span.containerName, exceptionType: span.exceptionType, spans: trace.spans.length, services: trace.services });
  const failed = seen.filter((x) => x.span.status === 'ERROR').sort((a, b) => Date.parse(b.span.ts) - Date.parse(a.span.ts));
  const groups = new Map<string, { g: XpApmErrorGroup; n: number; hosts: Set<string> }>();
  failed.forEach(({ span, trace }) => {
    const text = span.exceptionMessage ?? span.statusMessage ?? '';
    const message = failureTemplate(text);
    const k = `${span.exceptionType ?? ''}|${message ?? ''}|${span.httpStatus ?? 0}`;
    const cur = groups.get(k);
    if (cur) {
      cur.n += 1;
      cur.hosts.add(span.instanceId ?? '');
      cur.g.firstSeen = span.ts;
    } else {
      groups.set(k, { n: 1, hosts: new Set([span.instanceId ?? '']), g: { exceptionType: span.exceptionType, message, sample: text || undefined, httpStatus: span.httpStatus,
        count: 0, hosts: 0, instanceId: span.instanceId, containerName: span.containerName, firstSeen: span.ts, lastSeen: span.ts, exampleTraceId: trace.traceId, exampleAt: span.ts } });
    }
  });
  const errors = [...groups.values()].map(({ g, n, hosts }) => ({ ...g, count: Math.max(1, Math.round((row.errors * n) / failed.length)), hosts: hosts.size }))
    .sort((a, b) => b.count - a.count);
  const byCaller = new Map<string, { kind?: string; name?: string; n: number; e: number; ms: number[] }>();
  seen.forEach(({ span, caller }) => {
    const k = caller ? `${caller.kind}:${caller.name}` : '';
    const c = byCaller.get(k) ?? { kind: caller?.kind, name: caller?.name, n: 0, e: 0, ms: [] };
    c.n += 1;
    if (span.status === 'ERROR') c.e += 1;
    c.ms.push(span.durationMs);
    byCaller.set(k, c);
  });
  const p95 = (ms: number[]) => round([...ms].sort((a, b) => a - b)[Math.min(ms.length - 1, Math.floor(ms.length * 0.95))]);
  const latest = [...seen].sort((a, b) => Date.parse(b.span.ts) - Date.parse(a.span.ts))[0].span;
  const container = SERVICES.find((s) => s.name === service)?.container;
  return { accountId: ACCOUNT_ID, service, kind, name, held: 0, from: new Date(from).toISOString(), to: new Date(to).toISOString(), stepSec: detail.stepSec,
    summary: { ...row, timeSharePct: 0 },
    series: detail.series.map((p) => ({ t: p.t, perMinute: round(p.perMinute * (row.calls / Math.max(1, detail.summary?.calls ?? 1))),
      errorsPerMinute: row.errors ? round(p.errorsPerMinute * (row.errors / Math.max(1, detail.summary?.errors ?? 1))) : 0,
      p50Ms: row.p50Ms, p95Ms: round((row.p95Ms ?? 0) * ((p.p95Ms ?? 0) / Math.max(1, detail.summary?.p95Ms ?? 1))), p99Ms: row.p99Ms })),
    errors,
    places: detail.hosts.map((h) => ({ instanceId: h.instanceId, containerName: container, containerId: container ? 'ab'.repeat(32) : undefined,
      calls: Math.round(row.calls / detail.hosts.length), errors: Math.round(row.errors / detail.hosts.length), p95Ms: row.p95Ms })),
    slowest: [...seen].sort((a, b) => b.span.durationMs - a.span.durationMs).slice(0, 10).map(asRow), failed: failed.slice(0, 10).map(asRow),
    dbSystem, peer, call: { noResponse: 0, statement: latest.dbStatement, path: latest.urlPath, dbName: latest.dbName, messagingSystem: latest.messagingSystem },
    callers: [...byCaller.values()].sort((a, b) => b.n - a.n).map((c) => ({ kind: c.kind, name: c.name, held: 0, calls: Math.round(c.n * scale),
      errors: Math.round(c.e * scale), p95Ms: p95(c.ms) })),
    callersSample: 1 };
}

export function apmTraces(from: number, to: number, q: { service?: string; operation?: string; errors?: boolean; minMs?: number; sort?: string; limit?: number }): XpApmTraceRow[] {
  const out: XpApmTraceRow[] = [];
  const max = Math.min(200, Math.max(1, Math.floor((to - from) / 37_000)));
  for (let i = 1; i <= max; i++) {
    const t = checkout(i, to);
    const entry = t.spans.find((s) => s.service === (q.service ?? 'storefront') && (s.kind === 'SERVER' || s.kind === 'CONSUMER'));
    if (!entry || Date.parse(entry.ts) < from) continue;
    if (q.operation && entry.name !== q.operation) continue;
    if (q.errors && entry.status !== 'ERROR') continue;
    if (q.minMs && entry.durationMs < q.minMs) continue;
    out.push({ accountId: ACCOUNT_ID, traceId: t.traceId, spanId: entry.spanId, ts: entry.ts, service: entry.service, name: entry.name, durationMs: round(entry.durationMs),
      status: entry.status === 'ERROR' ? 'ERROR' : 'UNSET', httpStatus: entry.httpStatus, instanceId: entry.instanceId, containerName: entry.containerName,
      exceptionType: entry.exceptionType, spans: t.spans.length, services: t.services });
  }
  const sorted = q.sort === 'RECENT' ? out.sort((a, b) => Date.parse(b.ts) - Date.parse(a.ts)) : out.sort((a, b) => b.durationMs - a.durationMs);
  return sorted.slice(0, q.limit ?? 50);
}
