import { describe, expect, it } from 'vitest';
import { edgeLabel, errorHealth, formatMs, formatPerMin, mapServiceCounts, selfTime, spanWhat, timeShares, tracedBy, visibleMap, waterfall } from './apm';
import { CARD_W, layoutServiceMap, neighbourhood } from './serviceMapLayout';
import type { XpApmOverview, XpApmSpan } from '../../types/xampulse';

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

  it('lays the map out in columns that say what things are, callers left of what they call', () => {
    const withData: XpApmOverview = {
      ...visibleMap(uat, false),
      nodes: [...visibleMap(uat, false).nodes,
        { id: 'svc:1:postgres', label: 'postgres', kind: 'SERVICE', accountId: 1, service: 'postgres' },
        { id: 'svc:1:redis-uat', label: 'redis-uat', kind: 'SERVICE', accountId: 1, service: 'redis-uat' },
        { id: 'db:1:postgresql:10.0.0.5', label: 'postgresql on 10.0.0.5', kind: 'DATABASE', accountId: 1 }],
      edges: [...visibleMap(uat, false).edges,
        { from: 'svc:1:xamops-service', to: 'svc:1:postgres', calls: 600, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'svc:1:redis-uat', calls: 60, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'db:1:postgresql:10.0.0.5', calls: 6, errors: 0, measured: true }],
    };
    const l = layoutServiceMap(withData, 60);
    expect(l.columns.map((c) => c.title)).toEqual(['Ingress / entry points', 'Services', 'Databases and queues', 'Egress / outside services']);
    const card = (id: string) => l.cards.find((c) => c.node.id === id)!;
    expect(card('svc:1:api-gateway').role).toBe('entry');
    expect(card('svc:1:xamops-service').role).toBe('service');
    expect(card('svc:1:postgres')).toMatchObject({ role: 'data', icon: 'database' }); // the database server Beyla reports as a service
    expect(card('db:1:postgresql:10.0.0.5').role).toBe('data');
    expect(card('aws:1')).toMatchObject({ role: 'outside', icon: 'aws' });
    expect(card('svc:1:postgres').y).toBeLessThan(card('svc:1:redis-uat').y); // busier first
    expect(card('svc:1:xamops-service').service?.errorPct).toBe(1);
    expect(card('aws:1').inPerMinute).toBe(3); // 180 calls in 60 minutes
    const line = l.lines.find((x) => x.edge.to === 'svc:1:xamops-service')!;
    expect(line.d.startsWith(`M ${card('svc:1:api-gateway').x + CARD_W} `)).toBe(true); // out of the caller's right side
    expect(line.err).toBe(true); // 1% failed
    expect(l.lines.find((x) => x.edge.to === 'svc:1:postgres')!.err).toBe(false);
    expect(l.lines.find((x) => x.edge.to === 'svc:1:postgres')!.width).toBeGreaterThan(l.lines.find((x) => x.edge.to === 'db:1:postgresql:10.0.0.5')!.width);
    expect(l.width).toBeGreaterThan(4 * CARD_W);
    const n = neighbourhood(l, 'svc:1:api-gateway')!;
    expect([...n.nodes].sort()).toEqual(['svc:1:api-gateway', 'svc:1:xamops-service']);
    expect(neighbourhood(l, null)).toBeNull();
  });

  it('puts a service nothing called and that took no requests with the services, not with the entry points', () => {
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
    expect(role('api-gateway')).toBe('entry');
    expect(role('media-ops-service')).toBe('service');
    expect(role('xamops-forecast-uat')).toBe('service');
    expect(role('service-registry')).toBe('service');
    expect(l.columns.map((c) => c.title)).toEqual(['Ingress / entry points', 'Services']);
  });

  it('survives services that call each other in a loop', () => {
    const loop: XpApmOverview = { services: [], mapSampled: false, notes: [],
      nodes: [{ id: 'svc:1:a', label: 'a', kind: 'SERVICE' }, { id: 'svc:1:b', label: 'b', kind: 'SERVICE' }, { id: 'svc:1:c', label: 'c', kind: 'SERVICE' }],
      edges: [{ from: 'svc:1:a', to: 'svc:1:b', calls: 1, errors: 0, measured: true }, { from: 'svc:1:b', to: 'svc:1:c', calls: 1, errors: 0, measured: true },
        { from: 'svc:1:c', to: 'svc:1:b', calls: 1, errors: 0, measured: true }] };
    const l = layoutServiceMap(loop, 1);
    expect(l.cards).toHaveLength(3);
    expect(l.lines.every((x) => x.d.startsWith('M '))).toBe(true);
  });
});
