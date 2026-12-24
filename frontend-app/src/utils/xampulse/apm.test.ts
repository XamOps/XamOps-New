import { describe, expect, it } from 'vitest';
import { apmHostDimension, around, changePct, edgeLabel, hostOfNode, hostsLine, parseHosts, endpointChanges, endpointDelta, errorHealth, formatAxisMs, formatMs, formatPerMin, mapServiceCounts, outsideKey, p95AlertFor, selfTime, slowestEndpoints, spanReadout, spanWhat, timeShares, tracedBy, visibleMap, waterfall, waterfallAxis } from './apm';
import { DEP_W, ENT_W, ROW_H, SPLIT_DEP_W, SVC_W, layoutServiceMap, loopbackPort, neighbourhood, placeOf, sampleCurve } from './serviceMapLayout';
import type { XpAlertRule, XpApmOperation, XpApmOverview, XpApmSpan } from '../../types/xampulse';

const span = (spanId: string, parentSpanId: string | undefined, startMs: number, durationMs: number, p: Partial<XpApmSpan> = {}): XpApmSpan => ({
  spanId, parentSpanId, service: 'web', name: spanId, kind: 'INTERNAL', ts: '2026-11-26T10:00:00Z', startMs, durationMs, status: 'UNSET',
  attributes: {}, resource: {}, ...p,
});

describe('APM trace helpers', () => {
  const trace = [
    span('c2', 'root', 50, 30, { service: 'api', kind: 'SERVER' }),
    span('root', undefined, 0, 100, { kind: 'SERVER' }),
    span('c1', 'root', 10, 30, { kind: 'CLIENT', dbSystem: 'postgresql' }),
    span('g1', 'c2', 55, 20, { service: 'api', kind: 'CLIENT', httpMethod: 'GET', peer: 'stripe' }),
    span('orphan', 'gone', 5, 4, { service: 'worker' }),
  ];

  it('orders spans as a tree, earliest first, with a span whose parent never arrived at the top level', () => {
    const rows = waterfall(trace);
    expect(rows.map((r) => `${'-'.repeat(r.depth)}${r.span.spanId}`)).toEqual(['root', '-c1', '-c2', '--g1', 'orphan']);
    expect(rows.find((r) => r.span.spanId === 'root')!.children).toBe(2);
  });

  it('hides what is under a collapsed span and keeps its row', () => {
    expect(waterfall(trace, new Set(['c2'])).map((r) => r.span.spanId)).toEqual(['root', 'c1', 'c2', 'orphan']);
  });

  it('works out a span’s own time, counting overlapping children once', () => {
    expect(selfTime(trace[1], [trace[2], trace[0]])).toBe(40); // 100 - (30 + 30)
    expect(selfTime(span('p', undefined, 0, 100), [span('a', 'p', 10, 50), span('b', 'p', 30, 50)])).toBe(30); // children cover 10..80
    expect(selfTime(span('p', undefined, 0, 10), [span('a', 'p', 5, 50)])).toBe(5); // a child running past its parent
  });

  it('says where a trace’s time went, largest first', () => {
    const t = timeShares(trace, 100);
    expect(t[0]).toMatchObject({ name: 'root', selfMs: 40, pct: 40 });
    expect(t.map((x) => x.name)).toEqual(['root', 'c1', 'g1', 'c2', 'orphan']);
  });

  it('survives a parent cycle', () => {
    const rows = waterfall([span('a', 'b', 0, 1), span('b', 'a', 0, 1)]);
    expect(rows.length).toBeLessThanOrEqual(2);
  });

  it('writes durations and rates as people read them, and never invents a zero', () => {
    expect(formatMs(0.42)).toBe('0.42 ms');
    expect(formatMs(7.04)).toBe('7.0 ms');
    expect(formatMs(412.3)).toBe('412 ms');
    expect(formatMs(1240)).toBe('1.24 s');
    expect(formatMs(125_000)).toBe('2 min 5 s');
    expect(formatMs(undefined)).toBe('—');
    expect(formatPerMin(0.05)).toBe('3.0/h');
    expect(formatPerMin(2.345)).toBe('2.3/min');
    expect(formatPerMin(1180)).toBe('1,180/min');
    expect(formatPerMin(undefined)).toBe('—');
  });

  it('names a span by what it did, and colours by error rate only when there were calls', () => {
    expect(spanWhat(trace[2])).toBe('postgresql query');
    expect(spanWhat(trace[3])).toBe('HTTP call to stripe');
    expect(errorHealth(0, 0)).toBe('UNKNOWN');
    expect(errorHealth(0.5, 100)).toBe('OK');
    expect(errorHealth(2, 100)).toBe('WARN');
    expect(errorHealth(5, 100)).toBe('CRIT');
  });

  it('labels a map edge with its rate, errors and p95, marking sampled counts as approximate', () => {
    expect(edgeLabel({ from: 'a', to: 'b', calls: 600, errors: 6, p95Ms: 95, measured: true }, 60)).toBe('10/min · 1.0% err · p95 95 ms');
    expect(edgeLabel({ from: 'a', to: 'b', calls: 60, errors: 0, measured: false }, 60)).toBe('≈1.0/min');
  });

  // What Beyla gave on UAT, in small: apps, a daemon that only it calls, and AWS as one grouped node.
  const uat: XpApmOverview = {
    services: [
      { accountId: 1, service: 'api-gateway', calls: 900, errors: 1, errorPct: 0.1, perMinute: 15, hosts: 1, sdk: 'beyla' },
      { accountId: 1, service: 'xamops-service', calls: 900, errors: 9, errorPct: 1, perMinute: 15, hosts: 1, sdk: 'beyla', language: 'java' },
      { accountId: 1, service: 'dockerd', calls: 500, errors: 0, errorPct: 0, perMinute: 8, hosts: 1, system: true, sdk: 'beyla', language: 'generic' },
    ],
    nodes: [
      { id: 'svc:1:api-gateway', label: 'api-gateway', kind: 'SERVICE', accountId: 1, service: 'api-gateway' },
      { id: 'svc:1:xamops-service', label: 'xamops-service', kind: 'SERVICE', accountId: 1, service: 'xamops-service' },
      { id: 'svc:1:dockerd', label: 'dockerd', kind: 'SERVICE', accountId: 1, service: 'dockerd', system: true },
      { id: 'svc:1:containerd', label: 'containerd', kind: 'SERVICE', accountId: 1, service: 'containerd', system: true },
      { id: 'ext:1:registry-1.docker.io', label: 'registry-1.docker.io', kind: 'EXTERNAL', accountId: 1 },
      { id: 'aws:1', label: 'AWS APIs (2 services)', kind: 'EXTERNAL', accountId: 1, members: [{ label: 'ec2 · 2 regions', calls: 150, errors: 1 }, { label: 'sts · global', calls: 30, errors: 0 }] },
    ],
    edges: [
      { from: 'svc:1:api-gateway', to: 'svc:1:xamops-service', calls: 900, errors: 9, measured: true },
      { from: 'svc:1:xamops-service', to: 'aws:1', calls: 180, errors: 1, measured: true },
      { from: 'svc:1:dockerd', to: 'svc:1:containerd', calls: 500, errors: 0, measured: true },
      { from: 'svc:1:dockerd', to: 'ext:1:registry-1.docker.io', calls: 2, errors: 0, measured: true },
    ],
    mapSampled: false, notes: [],
  };

  it('hides system processes, and what only they called, unless asked', () => {
    const v = visibleMap(uat, false);
    expect(v.nodes.map((n) => n.id)).toEqual(['svc:1:api-gateway', 'svc:1:xamops-service', 'aws:1']);
    expect(v.edges).toHaveLength(2);
    expect(v.services.map((s) => s.service)).toEqual(['api-gateway', 'xamops-service']);
    expect(visibleMap(uat, true)).toBe(uat);
  });

  it('counts every mapped service and hidden system process, including callers with no inbound requests', () => {
    const withOutgoingOnly: XpApmOverview = { ...uat,
      nodes: [...uat.nodes, { id: 'svc:1:media-ops-service', label: 'media-ops-service', kind: 'SERVICE', accountId: 1, service: 'media-ops-service' }],
      edges: [...uat.edges, { from: 'svc:1:media-ops-service', to: 'svc:1:xamops-service', calls: 3, errors: 0, measured: true }] };
    expect(mapServiceCounts(withOutgoingOnly)).toEqual({ nonSystem: 3, receivingRequests: 2, outgoingOnly: 1, system: 2 });
  });

  it('says what traced a service', () => {
    expect(tracedBy(uat.services[1])).toBe('eBPF (Beyla) · java');
    expect(tracedBy(uat.services[2])).toBe('eBPF (Beyla)');
    expect(tracedBy({ sdk: 'opentelemetry', language: 'nodejs' })).toBe('OpenTelemetry nodejs');
    expect(tracedBy({})).toBe('—');
  });

  it('puts services on the left and what they call on the right, grouped by what it is', () => {
    const withData: XpApmOverview = {
      ...visibleMap(uat, false),
      nodes: [...visibleMap(uat, false).nodes,
        { id: 'svc:1:postgres', label: 'postgres', kind: 'SERVICE', accountId: 1, service: 'postgres' },
        { id: 'svc:1:redis-uat', label: 'redis-uat', kind: 'SERVICE', accountId: 1, service: 'redis-uat' },
        { id: 'db:1:postgresql:10.0.0.5', label: 'postgresql on 10.0.0.5', kind: 'DATABASE', accountId: 1 },
        { id: 'ext:1:127.0.0.1:3000', label: '127.0.0.1:3000', kind: 'EXTERNAL', accountId: 1 },
        { id: 'ext:1:127.0.0.1:9090', label: '127.0.0.1:9090', kind: 'EXTERNAL', accountId: 1 },
        { id: 'ext-more:1', label: '3 other hosts', kind: 'EXTERNAL', accountId: 1, members: [{ label: 'a', calls: 1, errors: 0 }, { label: 'b', calls: 1, errors: 0 }, { label: 'c', calls: 1, errors: 0 }] },
        { id: 'ext:1:api.github.com', label: 'api.github.com', kind: 'EXTERNAL', accountId: 1 }],
      edges: [...visibleMap(uat, false).edges,
        { from: 'svc:1:xamops-service', to: 'svc:1:postgres', calls: 600, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'svc:1:redis-uat', calls: 60, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'db:1:postgresql:10.0.0.5', calls: 6, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'ext:1:127.0.0.1:3000', calls: 120, errors: 12, measured: true },
        { from: 'svc:1:xamops-service', to: 'ext:1:127.0.0.1:9090', calls: 60, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'ext-more:1', calls: 300, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'ext:1:api.github.com', calls: 3, errors: 0, measured: true }],
    };
    const l = layoutServiceMap(withData, 60, 960);
    // Too narrow for a column each: databases and egress share the right column, grouped.
    expect(l.split).toBe(false);
    expect(l.labels.map((g) => g.title)).toEqual(['Services', 'Databases and queues', 'Same host', 'Remote hosts', 'AWS']);
    expect(l.labels.filter((g) => g.head).map((g) => g.title)).toEqual(['Services']);
    expect(l.labels.find((g) => g.title === 'Remote hosts')?.count).toBe('4 hosts'); // the folded card counts its hosts
    expect(l.labels.find((g) => g.title === 'Same host')?.count).toBe('2 ports');
    const card = (id: string) => l.cards.find((c) => c.node.id === id)!;
    expect(card('svc:1:api-gateway')).toMatchObject({ role: 'service', side: 'left' });
    expect(card('svc:1:xamops-service')).toMatchObject({ role: 'service', side: 'left' });
    expect(card('svc:1:postgres')).toMatchObject({ role: 'data', icon: 'database', side: 'right' }); // the database server Beyla reports as a service
    expect(card('db:1:postgresql:10.0.0.5')).toMatchObject({ role: 'data', side: 'right' });
    expect(card('aws:1')).toMatchObject({ role: 'outside', icon: 'aws', side: 'right' });
    expect(card('ext-more:1').icon).toBe('folded');
    expect(card('svc:1:postgres').y).toBeLessThan(card('svc:1:redis-uat').y); // busier first among equals
    expect(card('ext-more:1').y).toBeGreaterThan(card('ext:1:api.github.com').y); // the folded hosts last, though busier
    expect(card('svc:1:xamops-service').service?.errorPct).toBe(1);
    expect(card('aws:1').inPerMinute).toBe(3); // 180 calls in 60 minutes

    // The loopback ports are rows of one card.
    expect(l.boxes).toHaveLength(1);
    const box = l.boxes[0];
    expect(box).toMatchObject({ key: 'lo:1', accountId: 1, ids: ['ext:1:127.0.0.1:3000', 'ext:1:127.0.0.1:9090'], perMinute: 3, errorPct: (12 * 100) / 180, health: 'CRIT' });
    expect(card('ext:1:127.0.0.1:3000')).toMatchObject({ port: '3000', h: ROW_H, health: 'CRIT' });
    expect(card('ext:1:127.0.0.1:3000').y).toBeGreaterThan(box.y);
    expect(card('ext:1:127.0.0.1:9090').y + ROW_H).toBeLessThanOrEqual(box.y + box.h);

    // A call out leaves the caller's right side and its arrow touches the callee's left side.
    const line = (to: string) => l.lines.find((x) => x.edge.to === to)!;
    const caller = card('svc:1:xamops-service');
    expect(line('svc:1:postgres')).toMatchObject({ kind: 'forward', health: 'OK' });
    expect(line('svc:1:postgres').d.startsWith(`M ${caller.x + caller.w} `)).toBe(true);
    expect(line('svc:1:postgres').tip).toMatchObject({ x: card('svc:1:postgres').x, dir: 1 });
    // A call between two services curves along their left side, and it is orange at 1% failed.
    expect(line('svc:1:xamops-service')).toMatchObject({ kind: 'between', health: 'WARN', errorPct: 1 });
    expect(line('svc:1:xamops-service').d.startsWith(`M ${card('svc:1:api-gateway').x} `)).toBe(true);
    expect(line('ext:1:127.0.0.1:3000').health).toBe('CRIT');
    expect(line('svc:1:postgres').width).toBeGreaterThan(line('db:1:postgresql:10.0.0.5').width);
    // The lines leaving one card never cross: they leave in the order of where they go.
    const out = l.lines.filter((x) => x.edge.from === 'svc:1:xamops-service' && x.kind === 'forward').sort((p, q) => p.path[0][1] - q.path[0][1]);
    const ends = out.map((x) => x.path[x.path.length - 1][7]);
    expect(ends).toEqual([...ends].sort((p, q) => p - q));
    expect(new Set(out.map((x) => x.path[0][1])).size).toBe(out.length);

    // api-gateway takes requests no traced caller sent: a stub brings them in, at its own rate, nothing subtracted.
    expect(l.stubs.map((x) => [x.id, x.perMinute])).toEqual([['svc:1:api-gateway', 15]]);

    const n = neighbourhood(l, 'svc:1:api-gateway')!;
    expect([...n.nodes].sort()).toEqual(['svc:1:api-gateway', 'svc:1:xamops-service']);
    const lo = neighbourhood(l, 'lo:1')!;
    expect([...lo.nodes].sort()).toEqual(['ext:1:127.0.0.1:3000', 'ext:1:127.0.0.1:9090', 'lo:1', 'svc:1:xamops-service']);
    expect(lo.lines.size).toBe(2);
    expect(neighbourhood(l, 'svc:1:postgres')!.nodes.has('lo:1')).toBe(false);
    expect(neighbourhood(l, null)).toBeNull();

    // The gap between the columns takes up what the width leaves, within limits; past them the map scrolls.
    expect(l.width).toBe(960);
    const narrow = layoutServiceMap(withData, 60, 400);
    expect(narrow.width).toBeGreaterThan(400);
    expect(card('aws:1').x - (caller.x + caller.w)).toBeLessThanOrEqual(380);
    const narrowAws = narrow.cards.find((c) => c.node.id === 'aws:1')!;
    expect(narrowAws.x + narrowAws.w).toBeLessThanOrEqual(narrow.width);
  });

  it('keeps system processes in their own group, and gives a stub only to a service that took requests nothing on the map sent', () => {
    const all = layoutServiceMap(uat, 60);
    expect(all.labels.map((g) => g.title)).toEqual(['Services', 'System processes', 'Remote hosts', 'AWS']);
    expect(all.cards.find((c) => c.node.id === 'svc:1:containerd')).toMatchObject({ side: 'left', icon: 'system' });
    expect(all.lines.find((x) => x.edge.to === 'svc:1:containerd')!.kind).toBe('between');
    // As on UAT in a quiet hour: media-ops only sends heartbeats out; the forecast service only had its own health
    // checks (not requests); api-gateway takes requests from browsers.
    const quiet: XpApmOverview = { mapSampled: false, notes: [],
      services: [{ accountId: 1, service: 'api-gateway', calls: 600, errors: 0, errorPct: 0, perMinute: 10, hosts: 1 }],
      nodes: [{ id: 'svc:1:api-gateway', label: 'api-gateway', kind: 'SERVICE' }, { id: 'svc:1:xamops-service', label: 'xamops-service', kind: 'SERVICE' },
        { id: 'svc:1:media-ops-service', label: 'media-ops-service', kind: 'SERVICE' }, { id: 'svc:1:xamops-forecast-uat', label: 'xamops-forecast-uat', kind: 'SERVICE' },
        { id: 'svc:1:service-registry', label: 'service-registry', kind: 'SERVICE' }],
      edges: [{ from: 'svc:1:api-gateway', to: 'svc:1:xamops-service', calls: 600, errors: 0, measured: true },
        { from: 'svc:1:media-ops-service', to: 'svc:1:service-registry', calls: 60, errors: 0, measured: true }] };
    const l = layoutServiceMap(quiet, 60);
    const role = (id: string) => l.cards.find((c) => c.node.id === `svc:1:${id}`)!.role;
    expect(role('api-gateway')).toBe('service');
    expect(role('media-ops-service')).toBe('service');
    expect(role('xamops-forecast-uat')).toBe('service');
    expect(role('service-registry')).toBe('service');
    expect(l.labels.map((g) => g.title)).toEqual(['Services']);
    expect(l.stubs.map((x) => x.id)).toEqual(['svc:1:api-gateway']);
    // Services that call each other sit next to each other.
    const y = (id: string) => l.order.indexOf(`svc:1:${id}`);
    expect(Math.abs(y('media-ops-service') - y('service-registry'))).toBe(1);
  });

  it('draws entry points, services, databases and egress in four columns, the egress lines in lanes around the databases', () => {
    const svc = (name: string, calls: number, errors = 0) => ({ accountId: 1, service: name, calls, errors, errorPct: calls ? (errors * 100) / calls : 0, perMinute: calls / 60, hosts: 1 });
    const node = (id: string, label: string, kind: 'SERVICE' | 'DATABASE' | 'EXTERNAL' | 'ENTRY', place?: 'LOAD_BALANCER' | 'INTERNET' | 'NETWORK' | 'SAME_HOST' | 'AWS') =>
      ({ id, label, kind, accountId: 1, ...(kind === 'SERVICE' ? { service: label } : {}), ...(place ? { place } : {}) });
    const e = (from: string, to: string, calls: number, errors = 0) => ({ from, to, calls, errors, measured: true });
    const o: XpApmOverview = { mapSampled: false, notes: [],
      services: [svc('billops-service', 600, 6), svc('pgbouncer', 6000), svc('postgres', 5000)],
      nodes: [
        node('in:1:own:xamops-prod-alb', 'xamops-prod-alb', 'ENTRY', 'LOAD_BALANCER'), node('in:1:internet', 'Internet', 'ENTRY', 'INTERNET'),
        node('in:1:addr:172.17.0.1', '172.17.0.1', 'ENTRY', 'NETWORK'),
        node('svc:1:billops-service', 'billops-service', 'SERVICE'), node('svc:1:pgbouncer', 'pgbouncer', 'SERVICE'), node('svc:1:postgres', 'postgres', 'SERVICE'),
        node('svc:1:media-ops-service', 'media-ops-service', 'SERVICE'),
        node('db:1:redis:10.1.11.5', 'redis on XamOps-ProdDB-Redis', 'DATABASE'),
        node('ext:1:127.0.0.1:9090', '127.0.0.1:9090', 'EXTERNAL', 'SAME_HOST'), node('ext:1:XamOps-Prod-OpenObserve', 'XamOps-Prod-OpenObserve', 'EXTERNAL', 'NETWORK'),
        node('ext:1:api.razorpay.com', 'api.razorpay.com', 'EXTERNAL', 'INTERNET'), node('aws:1', 'AWS APIs (5 services)', 'EXTERNAL', 'AWS')],
      edges: [
        e('in:1:own:xamops-prod-alb', 'svc:1:billops-service', 540, 6), e('in:1:internet', 'svc:1:pgbouncer', 60),
        e('in:1:addr:172.17.0.1', 'svc:1:postgres', 300), // to a database server: its callers are the services that call it
        e('svc:1:billops-service', 'svc:1:pgbouncer', 600), e('svc:1:pgbouncer', 'svc:1:postgres', 6000),
        e('svc:1:billops-service', 'db:1:redis:10.1.11.5', 120), e('svc:1:billops-service', 'ext:1:127.0.0.1:9090', 30),
        e('svc:1:billops-service', 'ext:1:api.razorpay.com', 6, 3), e('svc:1:media-ops-service', 'aws:1', 900), e('svc:1:media-ops-service', 'ext:1:XamOps-Prod-OpenObserve', 60)],
    };
    const l = layoutServiceMap(o, 60, 1500);
    expect(l.split).toBe(true);
    const card = (id: string) => l.cards.find((c) => c.node.id === id)!;
    // Left to right, in the order a request travels.
    expect(l.labels.filter((g) => g.head).map((g) => g.title)).toEqual(['Entry points', 'Services', 'Databases and queues', 'Egress']);
    expect(l.labels.filter((g) => !g.head).map((g) => g.title)).toEqual(['Same host', 'Your network', 'Internet', 'AWS']);
    const alb = card('in:1:own:xamops-prod-alb');
    expect(alb).toMatchObject({ role: 'entry', side: 'in', col: 0, icon: 'balancer', place: 'LOAD_BALANCER', outPerMinute: 9, outErrorPct: (6 * 100) / 540, health: 'WARN' });
    expect(card('in:1:internet').icon).toBe('globe');
    // With room to spare every card widens by the same amount, so more of the names and numbers show.
    const billops = card('svc:1:billops-service');
    const grow = alb.w - ENT_W;
    expect(grow).toBeGreaterThan(0);
    expect(grow).toBeLessThanOrEqual(48);
    expect(billops.w - SVC_W).toBe(grow);
    expect(alb.x + alb.w).toBeLessThan(billops.x);
    expect(billops.x + billops.w).toBeLessThan(card('svc:1:postgres').x); // the database server Beyla traces sits with the databases
    expect(card('svc:1:postgres')).toMatchObject({ col: 2, role: 'data', w: SPLIT_DEP_W + grow });
    expect(card('svc:1:postgres').x + card('svc:1:postgres').w + 140).toBeLessThanOrEqual(card('aws:1').x); // gaps stay comfortable
    expect(card('ext:1:XamOps-Prod-OpenObserve')).toMatchObject({ col: 3, icon: 'network', place: 'NETWORK' });
    // An entry point with lines only to a database server is not drawn, and what it sent is not a stub either.
    expect(l.cards.some((c) => c.node.id === 'in:1:addr:172.17.0.1')).toBe(false);
    expect(l.lines.some((x) => x.edge.from === 'in:1:addr:172.17.0.1')).toBe(false);
    expect(l.stubs).toHaveLength(0); // billops and pgbouncer have entry points; postgres is a database
    const line = (from: string, to: string) => l.lines.find((x) => x.edge.from === from && x.edge.to === to)!;
    const inLine = line('in:1:own:xamops-prod-alb', 'svc:1:billops-service');
    expect(inLine).toMatchObject({ kind: 'in', health: 'WARN' });
    expect(inLine.d.startsWith(`M ${alb.x + alb.w} `)).toBe(true);
    expect(inLine.tip).toMatchObject({ x: card('svc:1:billops-service').x, dir: 1 });
    expect(line('svc:1:billops-service', 'db:1:redis:10.1.11.5').kind).toBe('forward');
    // A call out to egress runs in a lane above or below the databases, level as it passes them, never behind a card.
    const data = l.cards.filter((c) => c.col === 2);
    const top = Math.min(...data.map((c) => c.y)) - 26; // the column's title
    const bottom = Math.max(...data.map((c) => c.y + c.h));
    for (const to of ['ext:1:127.0.0.1:9090', 'ext:1:api.razorpay.com']) {
      const b = line('svc:1:billops-service', to);
      expect(b.kind).toBe('bypass');
      expect(b.path).toHaveLength(3);
      const [, mid] = b.path;
      expect(mid[1]).toBe(mid[7]);
      expect(mid[0]).toBeLessThan(data[0].x);
      expect(mid[6]).toBeGreaterThan(data[0].x + data[0].w);
      expect(mid[1] < top || mid[1] > bottom).toBe(true);
      expect(b.tip.x).toBe(card(to).x);
    }
    const lanes = l.lines.filter((x) => x.kind === 'bypass').map((x) => x.path[1][1]);
    expect(new Set(lanes).size).toBe(lanes.length); // a lane each
    expect(Math.min(...lanes)).toBeGreaterThanOrEqual(0);
    expect(Math.max(...lanes)).toBeLessThanOrEqual(l.height);
    // The list of what a service sends its lines to, and the dots, follow the whole line.
    const s = sampleCurve(line('svc:1:media-ops-service', 'aws:1').path);
    expect([s.points[s.points.length - 2], s.points[s.points.length - 1]]).toEqual([card('aws:1').x - 7, line('svc:1:media-ops-service', 'aws:1').tip.y]);
    expect(l.width).toBeLessThanOrEqual(1500);

    // Narrower: databases and egress share the last column, entry points keep theirs.
    const n = layoutServiceMap(o, 60, 1100);
    expect(n.split).toBe(false);
    expect(n.labels.filter((g) => g.head).map((g) => g.title)).toEqual(['Entry points', 'Services']);
    expect(n.labels.filter((g) => !g.head).map((g) => g.title)).toEqual(['Databases and queues', 'Same host', 'Your network', 'Internet', 'AWS']);
    expect(n.lines.some((x) => x.kind === 'bypass')).toBe(false);
    expect(n.cards.find((c) => c.node.id === 'aws:1')).toMatchObject({ col: 2 });
    expect(n.cards.find((c) => c.node.id === 'aws:1')!.w).toBeGreaterThanOrEqual(DEP_W);
    // Just wide enough for four columns: no room to spare, so the cards keep their widths, and the map still fits.
    for (const w of [1340, 1380, 1420, 1460, 1500, 1700, 2400]) {
      const m = layoutServiceMap(o, 60, w);
      expect(m.width).toBeLessThanOrEqual(w);
      expect(m.cards.every((c) => c.x + c.w <= m.width)).toBe(true);
    }
    const tight = layoutServiceMap(o, 60, 1340);
    expect(tight.split).toBe(true);
    expect(tight.cards.find((c) => c.node.id === 'in:1:own:xamops-prod-alb')!.w).toBe(ENT_W);
  });

  it('knows where a node is from the backend, and AWS and loopback by their ids from one that does not say', () => {
    expect(placeOf({ id: 'ext:1:10.0.0.1', label: '10.0.0.1', kind: 'EXTERNAL', place: 'NETWORK' })).toBe('NETWORK');
    expect(placeOf({ id: 'aws:1', label: 'AWS APIs', kind: 'EXTERNAL' })).toBe('AWS');
    expect(placeOf({ id: 'ext:1:127.0.0.1:3000', label: '127.0.0.1:3000', kind: 'EXTERNAL' })).toBe('SAME_HOST');
    expect(placeOf({ id: 'ext:1:api.github.com', label: 'api.github.com', kind: 'EXTERNAL' })).toBe('OTHER');
    expect(placeOf({ id: 'in:1:unrecorded', label: 'Caller not recorded', kind: 'ENTRY' })).toBe('UNRECORDED');
    expect(placeOf({ id: 'svc:1:a', label: 'a', kind: 'SERVICE' })).toBeUndefined();
  });

  it('survives services that call each other in a loop', () => {
    const loop: XpApmOverview = { services: [], mapSampled: false, notes: [],
      nodes: [{ id: 'svc:1:a', label: 'a', kind: 'SERVICE' }, { id: 'svc:1:b', label: 'b', kind: 'SERVICE' }, { id: 'svc:1:c', label: 'c', kind: 'SERVICE' }],
      edges: [{ from: 'svc:1:a', to: 'svc:1:b', calls: 1, errors: 0, measured: true }, { from: 'svc:1:b', to: 'svc:1:c', calls: 1, errors: 0, measured: true },
        { from: 'svc:1:c', to: 'svc:1:b', calls: 1, errors: 0, measured: true }] };
    const l = layoutServiceMap(loop, 1);
    expect(l.cards).toHaveLength(3);
    expect(l.lines.every((x) => x.kind === 'between' && x.d.startsWith('M ') && Number.isFinite(x.path[0][7]))).toBe(true);
    expect(l.stubs).toHaveLength(0); // no service sent traces of its own requests
  });

  it('knows a loopback port, and samples a line evenly along its length', () => {
    const ext = (peer: string) => ({ id: `ext:1:${peer}`, label: peer, kind: 'EXTERNAL' as const });
    expect(loopbackPort(ext('127.0.0.1:3000'))).toBe('3000');
    expect(loopbackPort(ext('127.0.0.53:53'))).toBe('53');
    expect(loopbackPort(ext('localhost'))).toBe('localhost');
    expect(loopbackPort(ext('[::1]:8080'))).toBe('8080');
    expect(loopbackPort(ext('10.0.0.1:80'))).toBeNull();
    expect(loopbackPort(ext('127.0.0.1.example.com'))).toBeNull();
    expect(loopbackPort({ id: 'svc:1:127.0.0.1', label: '127.0.0.1', kind: 'SERVICE' })).toBeNull();
    const s = sampleCurve([0, 0, 33, 0, 66, 0, 100, 0], 3);
    expect(s.length).toBeCloseTo(100, 1);
    expect([s.points[s.points.length - 2], s.points[s.points.length - 1]]).toEqual([100, 0]);
    const steps = Array.from({ length: s.points.length / 2 - 1 }, (_, i) => s.points[2 * i + 2] - s.points[2 * i]);
    expect(Math.max(...steps) - Math.min(...steps)).toBeLessThan(0.5);
  });
});

describe('APM: endpoints against the same hours earlier', () => {
  const op = (name: string, calls: number, p95Ms: number, errorPct = 0, extra: Partial<XpApmOperation> = {}): XpApmOperation => ({
    name, kind: 'SERVER', entry: true, calls, errors: Math.round((calls * errorPct) / 100), errorPct, timeMs: 0, timeSharePct: 0, p95Ms, ...extra,
  });

  it('judges an endpoint only with enough requests on both sides, and only a real move', () => {
    expect(endpointDelta(op('GET /a', 19, 900), op('GET /a', 500, 100))).toEqual({ kind: 'skip' });
    expect(endpointDelta(op('GET /a', 100, 900, 0, { folded: 37 }), op('GET /a', 100, 100))).toEqual({ kind: 'skip' });
    expect(endpointDelta(op('GET /a', 100, 900, 0, { held: true }), op('GET /a', 100, 100))).toEqual({ kind: 'skip' });
    expect(endpointDelta(op('GET /a', 100, 900), undefined)).toEqual({ kind: 'new' });
    expect(endpointDelta(op('GET /a', 100, 900), op('GET /a', 5, 100))).toEqual({ kind: 'thin', callsBefore: 5 });
    const slower = endpointDelta(op('GET /a', 100, 246), op('GET /a', 100, 176));
    expect(slower).toMatchObject({ kind: 'delta', p95Pct: 40, slower: true, faster: false });
    expect(endpointDelta(op('GET /a', 100, 2), op('GET /a', 100, 1))).toMatchObject({ p95Pct: 100, slower: false }); // 1 ms more is not slower
    expect(endpointDelta(op('GET /a', 100, 110), op('GET /a', 100, 100))).toMatchObject({ p95Pct: 10, slower: false });
    expect(endpointDelta(op('GET /a', 100, 50), op('GET /a', 100, 100))).toMatchObject({ p95Pct: -50, faster: true });
    expect(endpointDelta(op('GET /a', 100, 100, 3.1), op('GET /a', 100, 100, 0.2))).toMatchObject({ moreErrors: true, fewerErrors: false });
    expect(endpointDelta(op('GET /a', 100, 100, 11), op('GET /a', 100, 100, 10))).toMatchObject({ moreErrors: false }, ); // one point is noise
    expect(endpointDelta(op('GET /a', 100, 100, 0.5), op('GET /a', 100, 100, 4))).toMatchObject({ fewerErrors: true });
  });

  it('says what moved most, worst first', () => {
    const now = [op('GET /api/reports', 300, 246), op('POST /login', 200, 40, 3.1), op('GET /new', 50, 10), op('GET /fast', 100, 50), op('GET /same', 100, 100)];
    const before = [op('GET /api/reports', 280, 176), op('POST /login', 210, 40, 0.2), op('GET /fast', 100, 100), op('GET /same', 100, 101)];
    expect(endpointChanges(now, before, 5).map((c) => c.text)).toEqual([
      'POST /login fails more: 0.2% → 3.1% of requests',
      'GET /api/reports is 40% slower (p95 176 ms → 246 ms)',
      'GET /new is new (50 requests; none then)',
      'GET /fast is 50% faster (p95 100 ms → 50 ms)',
    ]);
    expect(endpointChanges(now, before)).toHaveLength(3);
    expect(endpointChanges([op('GET /same', 100, 100)], [op('GET /same', 100, 101)])).toEqual([]);
  });

  it('words a service-level move and the window around a moment', () => {
    expect(changePct(112, 100)).toBe('+12%');
    expect(changePct(70, 100)).toBe('\u221230%');
    expect(changePct(100, 100)).toBe('\u00b10%');
    expect(changePct(100, undefined)).toBeUndefined();
    expect(changePct(100, 0)).toBeUndefined();
    expect(around('2026-12-03T10:00:00Z', 15 * 60_000, 15 * 60_000)).toEqual({ range: null, absFrom: '2026-12-03T09:45:00.000Z', absTo: '2026-12-03T10:15:00.000Z' });
  });

  it('names an outside node by its own key, as the alerts group it', () => {
    expect(outsideKey({ id: 'ext:7:chat.googleapis.com', label: 'chat.googleapis.com (or 2 other names)' })).toBe('chat.googleapis.com');
    expect(outsideKey({ id: 'ext:7:XamOps-Prod-OpenObserve', label: 'XamOps-Prod-OpenObserve (stopped)' })).toBe('XamOps-Prod-OpenObserve');
    expect(outsideKey({ id: 'ext:7:2001:db8::1', label: '2001:db8::1' })).toBe('2001:db8::1');
  });
});

describe('the APM page narrowed to some hosts', () => {
  it('reads the host a card stands for from its id, and nothing from any other card', () => {
    expect(hostOfNode({ id: 'host:7:i-0abc', label: 'billing-box', kind: 'EXTERNAL' })).toBe('i-0abc');
    expect(hostOfNode({ id: 'in:7:host:vm-1.westeurope', label: 'vm-1', kind: 'ENTRY' })).toBe('vm-1.westeurope');
    expect(hostOfNode({ id: 'in:7:internet', label: 'Internet', kind: 'ENTRY' })).toBeUndefined();
    expect(hostOfNode({ id: 'ext:7:api.stripe.com', label: 'api.stripe.com', kind: 'EXTERNAL' })).toBeUndefined();
    expect(hostOfNode({ id: 'svc:7:host', label: 'host', kind: 'SERVICE' })).toBeUndefined();
  });

  it('takes from the URL only real instance ids, each once, at most 100', () => {
    expect(parseHosts(null)).toEqual([]);
    expect(parseHosts('i-a, i-b,,i-a')).toEqual(['i-a', 'i-b']);
    expect(parseHosts("i-a,i-1' OR 1=1,<script>")).toEqual(['i-a']);
    expect(parseHosts(Array.from({ length: 120 }, (_, i) => `i-${i}`).join(','))).toHaveLength(100);
  });

  it('lists the traced hosts busiest first by name with the id under it, then a picked host that sent nothing', () => {
    const d = apmHostDimension([{ accountId: 1, instanceId: 'i-b', services: 2, calls: 900 }, { accountId: 1, instanceId: 'i-a', services: 1, calls: 40 }],
      ['i-a', 'i-gone'], { 'i-b': 'app-2', 'i-a': 'i-a' });
    expect(d).toMatchObject({ key: 'host', label: 'Host', includeOnly: true });
    expect(d.options).toEqual([
      { value: 'i-b', label: 'app-2', detail: 'i-b', count: 900 },
      { value: 'i-a', label: 'i-a', count: 40 }, // a host named by its id shows it once
      { value: 'i-gone', label: 'i-gone', count: 0 },
    ]);
  });

  it('says what the page shows, and nothing when it shows every host', () => {
    const traced = [{ accountId: 1, instanceId: 'i-a', services: 1, calls: 1 }, { accountId: 1, instanceId: 'i-b', services: 1, calls: 1 }];
    expect(hostsLine([], traced, {})).toBeNull();
    expect(hostsLine(['i-a'], traced, { 'i-a': 'app-1' })).toBe('Showing 1 of 2 hosts with traces: app-1.');
    expect(hostsLine(['i-c'], traced, {})).toBe('Showing 1 of 3 hosts with traces: i-c.');
    expect(hostsLine(['a', 'b', 'c', 'd'], [], {})).toBe('Showing 4 of 4 hosts with traces: a, b, c and 1 more.');
  });
});


describe('waterfallAxis', () => {
  it('runs from 0 to just past the trace in 3 to 5 even steps', () => {
    expect(waterfallAxis(962)).toEqual({ maxMs: 1000, ticks: [0, 200, 400, 600, 800, 1000] });
    expect(waterfallAxis(336)).toEqual({ maxMs: 400, ticks: [0, 100, 200, 300, 400] });
    expect(waterfallAxis(101)).toEqual({ maxMs: 125, ticks: [0, 25, 50, 75, 100, 125] });
    expect(waterfallAxis(1000).maxMs).toBe(1000);
    expect(waterfallAxis(7_400)).toEqual({ maxMs: 8000, ticks: [0, 2000, 4000, 6000, 8000] });
  });

  it('keeps sub-millisecond traces exact, without floating-point steps', () => {
    expect(waterfallAxis(0.04)).toEqual({ maxMs: 0.04, ticks: [0, 0.01, 0.02, 0.03, 0.04] });
  });

  it('draws an axis even for a trace of no length', () => {
    for (const t of [0, -5, Number.NaN]) {
      const a = waterfallAxis(t);
      expect(a.ticks[0]).toBe(0);
      expect(a.maxMs).toBeGreaterThan(0);
      expect(a.ticks.length).toBeGreaterThanOrEqual(2);
    }
  });
});

describe('formatAxisMs', () => {
  it('labels steps without trailing zeros', () => {
    expect([0, 0.01, 25, 250, 1000, 1500, 12_500, 120_000].map(formatAxisMs))
      .toEqual(['0', '0.01 ms', '25 ms', '250 ms', '1 s', '1.5 s', '12.5 s', '2 min']);
  });
});

describe('spanReadout', () => {
  it("says where a span sits in the trace and how much of it it took", () => {
    expect(spanReadout({ service: 'postgres', name: 'SELECT ledger_entries', startMs: 92, durationMs: 610 }, 962))
      .toBe('postgres · SELECT ledger_entries · starts at 92 ms · 610 ms, 63% of the trace');
    expect(spanReadout({ service: 'web', name: 'GET /', startMs: 0, durationMs: 962 }, 962)).toBe('web · GET / · starts at 0 ms · 962 ms, all of the trace');
    expect(spanReadout({ service: 'redis', name: 'GET k', startMs: 30, durationMs: 3 }, 962)).toBe('redis · GET k · starts at 30 ms · 3.0 ms, under 1% of the trace');
  });
});

describe('slowestEndpoints', () => {
  const ep = (name: string, p95Ms: number | undefined, p: Partial<XpApmOperation> = {}): XpApmOperation => ({
    name, kind: 'SERVER', entry: true, calls: 50, errors: 0, errorPct: 0, timeMs: 1, timeSharePct: 1, p95Ms, ...p,
  });

  it('ranks requests by p95, slowest first, and keeps the top ones', () => {
    const ops = [ep('GET /a', 40), ep('POST /b', 900), ep('GET /c', 120), ep('GET /d', 120, { calls: 400 }), ep('GET /e', 5)];
    expect(slowestEndpoints(ops).map((o) => o.name)).toEqual(['POST /b', 'GET /d', 'GET /c', 'GET /a', 'GET /e']);
    expect(slowestEndpoints(ops, 2).map((o) => o.name)).toEqual(['POST /b', 'GET /d']);
  });

  it('leaves out what is not a response time or has too few requests to rank', () => {
    const ops = [
      ep('GET /ok', 50),
      ep('GET /ws', 60_000, { held: true }),
      ep('GET /health', 2_000, { fromItself: true }),
      ep('3 more', 9_000, { folded: 3 }),
      ep('nightly export', 30_000, { kind: 'INTERNAL' }),
      ep('orders.created process', 8_000, { kind: 'CONSUMER' }),
      ep('GET /rare', 5_000, { calls: 4 }),
      ep('GET /unknown', undefined),
      ep('GET /five', 70, { calls: 5 }),
    ];
    expect(slowestEndpoints(ops).map((o) => o.name)).toEqual(['GET /five', 'GET /ok']);
  });
});

describe('p95AlertFor', () => {
  const rule = (p: Partial<XpAlertRule> & { value?: number; filters?: XpAlertRule['condition']['filters']; type?: XpAlertRule['condition']['type'] } = {}): XpAlertRule => ({
    id: 1, name: p.name ?? 'p95 rule', enabled: p.enabled ?? true, severity: 'MEDIUM', scope: p.scope ?? { accountIds: [7] },
    condition: { type: p.type ?? 'APM_LATENCY', op: '>', value: 'value' in p ? p.value : 1000, window: '5m', for: '10m', noData: 'OK', filters: p.filters ?? [] },
    grouping: { by: ['instance_id'], dedupeWindow: '30m' }, routing: { channelIds: [], createTicket: false },
  });
  const forWeb = [{ k: 'service', op: '=' as const, v: 'web' }];

  it('finds the p95 alert set for this service, or for every service', () => {
    expect(p95AlertFor([rule({ filters: forWeb, value: 400, name: 'web p95' })], 7, 'web', [])).toEqual({ valueMs: 400, rule: 'web p95', window: '5m' });
    expect(p95AlertFor([rule({ value: 2000, name: 'any service' })], 7, 'web', [])?.valueMs).toBe(2000);
  });

  it('takes the lowest threshold when several watch it', () => {
    expect(p95AlertFor([rule({ value: 2000 }), rule({ filters: forWeb, value: 400, name: 'tight' }), rule({ filters: forWeb, value: 800 })], 7, 'web', [])?.rule).toBe('tight');
  });

  it('draws no line from a rule that does not watch this service here', () => {
    expect(p95AlertFor(undefined, 7, 'web', [])).toBeNull();
    expect(p95AlertFor([], 7, 'web', [])).toBeNull();
    expect(p95AlertFor([rule({ enabled: false })], 7, 'web', [])).toBeNull();
    expect(p95AlertFor([rule({ filters: [{ k: 'service', op: '=', v: 'api' }] })], 7, 'web', [])).toBeNull();
    expect(p95AlertFor([rule({ filters: [{ k: 'service', op: '!=', v: 'api' }] })], 7, 'web', [])).toBeNull();
    expect(p95AlertFor([rule({ type: 'APM_ERROR_RATE', value: 5 })], 7, 'web', [])).toBeNull();
    expect(p95AlertFor([rule({ value: undefined })], 7, 'web', [])).toBeNull();
    expect(p95AlertFor([rule({ scope: { accountIds: [8] } })], 7, 'web', [])).toBeNull();
    expect(p95AlertFor([rule({ scope: { accountIds: [7], tag: 'env=prod' } })], 7, 'web', [])).toBeNull();
  });

  it('counts a rule kept to some hosts only on a page narrowed to hosts among them', () => {
    const onA = [rule({ scope: { accountIds: [7], instanceIds: ['i-a', 'i-b'] } })];
    expect(p95AlertFor(onA, 7, 'web', [])).toBeNull();
    expect(p95AlertFor(onA, 7, 'web', ['i-a'])?.valueMs).toBe(1000);
    expect(p95AlertFor(onA, 7, 'web', ['i-a', 'i-c'])).toBeNull();
  });
});
