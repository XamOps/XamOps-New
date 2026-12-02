import { describe, expect, it } from 'vitest';
import { ancestors, connectionsOf, descendants, filterTrafficRows, findTrafficFocus, groupsOf, layerModel, nothingBelow, stackOf, tierGraph, tierSummary } from './layers';
import type { XpInfraResource, XpInfrastructure } from '../../types/xampulse';

const base = { accountId: 1, region: 'ap-south-1', telemetryAvailable: false, telemetry: [], missing: [], why: '', source: 'AWS_INVENTORY' as const };
const r = (p: Partial<XpInfraResource> & Pick<XpInfraResource, 'resourceId' | 'resourceType' | 'visibility'>): XpInfraResource => ({
  ...base, key: `1:${p.resourceType}:${p.resourceId}`, name: p.resourceId, entity: 'INFRASTRUCTURE', ...p,
});
const web = r({ resourceId: 'i-web', name: 'web-01', resourceType: 'EC2_INSTANCE', visibility: 'MONITORED', health: 'WARN', availabilityZone: 'ap-south-1a', instanceType: 'm7i.large' });
const db = r({ resourceId: 'i-db', name: 'db-01', resourceType: 'EC2_INSTANCE', visibility: 'DISCOVERED', health: 'OK', availabilityZone: 'ap-south-1a' });
const old = r({ resourceId: 'i-old', resourceType: 'EC2_INSTANCE', visibility: 'OFFLINE' });
const redis = r({ resourceId: 'c1', name: 'redis-uat', resourceType: 'CONTAINER', entity: 'CONTAINER', visibility: 'MONITORED', parentKey: web.key, details: { Image: 'redis:7' } });
const redisSw = r({ resourceId: 's1', name: 'Redis', resourceType: 'SERVICE', entity: 'SERVICE', visibility: 'MONITORED', parentKey: web.key, details: { Kind: 'database' } });
const pg = r({ resourceId: 's2', name: 'PostgreSQL', resourceType: 'SERVICE', entity: 'SERVICE', visibility: 'MONITORED', parentKey: web.key, why: 'PostgreSQL detected: the host listens on port 5432.' });
const x: XpInfrastructure = {
  asOf: '2026-11-25T10:00:00Z', inventoryAsOf: {}, coverage: [], agents: { reporting: 1, stale: 0, pending: 0, removed: 0 },
  resources: [web, db, old, redis, redisSw, pg],
  relations: [{ from: redis.key, to: redisSw.key, kind: 'runs', source: 'AGENT', evidence: '' }],
  observation: { available: false, note: 'needs connections' },
  processes: [
    { key: '1:PROCESS:i-web/java', hostKey: web.key, accountId: 1, instanceId: 'i-web', name: 'java', count: 2, cpuPct: 40, memPct: 25, lastSeen: '2026-11-25T09:59:20Z' },
    { key: '1:PROCESS:i-web/sshd', hostKey: web.key, accountId: 1, instanceId: 'i-web', name: 'sshd', count: 1, memPct: 1.2, lastSeen: '2026-11-25T09:59:20Z' },
  ],
  problems: [{ resourceKey: web.key, incidentId: 7, title: 'Memory above 90%', severity: 'HIGH', state: 'OPEN', openedAt: '2026-11-25T09:30:00Z' }],
  connections: [
    { clientKey: web.key, clientProcess: 'java', clientLabel: 'web-01', serverKey: '1:RDS_INSTANCE:orders', serverLabel: 'orders', port: 5432, count: 3, lastSeen: '2026-11-25T09:59:00Z', active: true, evidence: 'e1' },
    { clientKey: web.key, clientProcess: 'sshd', clientLabel: 'web-01', serverLabel: 'Internet', port: 443, count: 1, lastSeen: '2026-11-25T04:00:00Z', active: false, evidence: 'e2' },
    { clientKey: db.key, clientLabel: 'db-01', serverKey: web.key, serverProcess: 'java', serverLabel: 'web-01', port: 8080, count: 2, lastSeen: '2026-11-25T09:59:00Z', active: true, evidence: 'e3' },
  ],
};

describe('infrastructure layers', () => {
  const m = layerModel(x, x.resources);

  it('puts each item in its tier, with zones from the hosts and the region when AWS gave no zone', () => {
    expect(m.tiers.zones.map((z) => z.name)).toEqual(['ap-south-1a', 'ap-south-1 (zone not known)']); // the one with an incident first
    expect(m.tiers.hosts.map((h) => h.name)).toEqual(['i-old', 'web-01', 'db-01']); // by zone, then the one with an incident first
    expect(m.tiers.containers.map((c) => c.name)).toEqual(['redis-uat']);
    expect(m.tiers.processes.map((p) => p.name)).toEqual(['java', 'sshd']); // busiest first
    expect(m.tiers.services.map((s) => s.name).sort()).toEqual(['PostgreSQL', 'Redis']);
  });

  it('shows health only for a monitored host, never for a discovered one', () => {
    expect(m.byKey.get(web.key)?.health).toBe('WARN');
    expect(m.byKey.get(db.key)?.health).toBeUndefined();
  });

  it('walks what an item runs on down to its zone: a service in a container on a host', () => {
    expect(ancestors(m, redisSw.key).map((a) => `${a.tier}:${a.name}`)).toEqual(['containers:redis-uat', 'hosts:web-01', 'zones:ap-south-1a']);
    expect(ancestors(m, pg.key).map((a) => a.tier)).toEqual(['hosts', 'zones']); // from a socket: runs on the host itself
    expect(m.byKey.get(pg.key)?.sub).toBe('port 5432');
  });

  it('lists everything that runs on a host by tier, and says why a host without an agent shows nothing', () => {
    const below = descendants(m, web.key);
    expect(below.containers.map((c) => c.name)).toEqual(['redis-uat']);
    expect(below.processes).toHaveLength(2);
    expect(below.services.map((s) => s.name).sort()).toEqual(['PostgreSQL', 'Redis']);
    expect(nothingBelow(m.byKey.get(web.key)!, below)).toBeNull();
    expect(nothingBelow(m.byKey.get(db.key)!, descendants(m, db.key))).toMatch(/No agent is reporting/);
    expect(nothingBelow(m.byKey.get(old.key)!, descendants(m, old.key))).toMatch(/stopped/);
  });

  it('counts open incidents per tier, and a zone carries the incidents of its hosts', () => {
    expect(tierSummary(m, 'hosts')).toEqual({ total: 3, monitored: 1, withProblems: 1 });
    const zone = m.tiers.zones.find((z) => z.name === 'ap-south-1a')!;
    expect(zone.problems.map((p) => p.incidentId)).toEqual([7]);
    expect(zone.sub).toBe('2 hosts · 1 monitored');
  });

  it('shows CPU that was not reported as absent, not 0%', () => {
    expect(m.byKey.get('1:PROCESS:i-web/sshd')?.sub).not.toMatch(/CPU/);
    expect(m.byKey.get('1:PROCESS:i-web/java')?.sub).toMatch(/2 processes · CPU 40/);
  });

  it('groups a tier under its headings and searches them', () => {
    expect(groupsOf(m, 'processes').map((g) => [g.name, g.nodes.length])).toEqual([['web-01', 2]]);
    expect(groupsOf(m, 'hosts', 'db-').flatMap((g) => g.nodes.map((n) => n.name))).toEqual(['db-01']);
  });

  it('lists what a host and a process group talk to and what talks to them, active first', () => {
    const withDb = layerModel({ ...x, resources: [...x.resources, r({ resourceId: 'orders', resourceType: 'RDS_INSTANCE', visibility: 'OBSERVED' })] }, x.resources);
    const host = connectionsOf(withDb, { ...x, resources: [...x.resources, r({ resourceId: 'orders', resourceType: 'RDS_INSTANCE', visibility: 'OBSERVED' })] }, withDb.byKey.get(web.key)!)!;
    expect(host.out.map((c) => `${c.process}>${c.label}:${c.port}${c.active ? '' : ' idle'}`)).toEqual(['java>orders:5432', 'sshd>Internet:443 idle']);
    expect(host.out.map((c) => c.scope)).toEqual(['internal', 'external']);
    expect(host.out[0].details).toBe('1:RDS_INSTANCE:orders'); // not in the layers: opens its details
    expect(host.in.map((c) => `${c.label}>${c.process}:${c.port}`)).toEqual(['db-01>java:8080']);
    expect(host.in[0].focus).toBe(db.key); // a host in the layers: selects it
    const java = connectionsOf(m, x, m.byKey.get('1:PROCESS:i-web/java')!)!;
    expect(java.out.map((c) => c.label)).toEqual(['orders']); // only java's, not sshd's
    expect(java.in).toHaveLength(1);
    // A container's own connections: those its side opened or accepted (named by Docker on the agent).
    const withC = { ...x, connections: [...x.connections!, { clientKey: web.key, clientContainer: 'redis-uat', clientLabel: 'web-01', serverKey: web.key, serverProcess: 'postgres',
      serverLabel: 'web-01', port: 5432, count: 1, lastSeen: '2026-11-25T09:59:00Z', active: true, evidence: 'e4' }] };
    const mc = layerModel(withC, x.resources);
    expect(connectionsOf(mc, withC, mc.byKey.get(redis.key)!)!.out.map((c) => `${c.otherProcess}:${c.port}`)).toEqual(['postgres:5432']);
    expect(connectionsOf(mc, withC, mc.byKey.get(redisSw.key)!).out.map((c) => `${c.otherProcess}:${c.port}`)).toEqual(['postgres:5432']); // service inherits its container's flow

    // A zone aggregates only flows that cross its boundary; db-01 -> web-01 stays inside and is not duplicated.
    const zone = connectionsOf(withDb, { ...x, resources: [...x.resources, r({ resourceId: 'orders', resourceType: 'RDS_INSTANCE', visibility: 'OBSERVED' })] }, withDb.tiers.zones[0]);
    expect(zone.out.map((c) => `${c.label}:${c.port}`).sort()).toEqual(['Internet:443', 'orders:5432']);
    expect(zone.in).toEqual([]);

    expect(filterTrafficRows(host.out, { activity: 'active', scope: 'all', port: '', peer: '' }).map((c) => c.label)).toEqual(['orders']);
    expect(filterTrafficRows(host.out, { activity: 'all', scope: 'external', port: '', peer: '' }).map((c) => c.label)).toEqual(['Internet']);
    expect(filterTrafficRows(host.out, { activity: 'all', scope: 'all', port: '5432', peer: 'order' })).toHaveLength(1);
    expect(findTrafficFocus(mc, 'redis-uat', 1)?.key).toBe(redis.key); // APM service name opens its container traffic.
  });

  it('keeps processes of one name in different places apart, and their connections with them (agent 1.4.3)', () => {
    const placed: XpInfrastructure = {
      ...x,
      processes: [
        { key: '1:PROCESS:i-web/java in xamops-service', hostKey: web.key, accountId: 1, instanceId: 'i-web', name: 'java', count: 1, cpuPct: 41, lastSeen: '2026-11-25T09:59:20Z', container: 'xamops-service' },
        { key: '1:PROCESS:i-web/java in billops-service', hostKey: web.key, accountId: 1, instanceId: 'i-web', name: 'java', count: 1, cpuPct: 4, lastSeen: '2026-11-25T09:59:20Z', container: 'billops-service' },
        { key: '1:PROCESS:i-web/sshd in ssh.service', hostKey: web.key, accountId: 1, instanceId: 'i-web', name: 'sshd', count: 1, lastSeen: '2026-11-25T09:59:20Z', unit: 'ssh.service' },
      ],
      connections: [
        { clientKey: web.key, clientProcess: 'java', clientContainer: 'xamops-service', clientLabel: 'web-01', serverLabel: 'Internet', port: 443, count: 4, lastSeen: '2026-11-25T09:59:00Z', active: true, evidence: 'a' },
        { clientKey: web.key, clientProcess: 'java', clientContainer: 'billops-service', clientLabel: 'web-01', serverLabel: 'Internet', port: 443, count: 1, lastSeen: '2026-11-25T09:59:00Z', active: true, evidence: 'b' },
        { clientKey: web.key, clientProcess: 'sshd', clientLabel: 'web-01', serverLabel: 'Internet', port: 22, count: 1, lastSeen: '2026-11-25T09:59:00Z', active: true, evidence: 'c' },
      ],
    };
    const pm = layerModel(placed, x.resources);
    const xs = pm.byKey.get('1:PROCESS:i-web/java in xamops-service')!;
    expect(xs.sub).toMatch(/^in container xamops-service/);
    expect(pm.byKey.get('1:PROCESS:i-web/sshd in ssh.service')!.sub).toMatch(/^in ssh\.service/);
    expect(connectionsOf(pm, placed, xs)!.out.map((c) => c.count)).toEqual([4]); // not billops-service's java
    expect(connectionsOf(pm, placed, pm.byKey.get('1:PROCESS:i-web/sshd in ssh.service')!)!.out.map((c) => c.port)).toEqual([22]);
    const g = tierGraph(pm, placed, 'processes');
    expect(g.edges.map((e) => `${e.source}>${e.target}:${e.count}`).sort()).toEqual([
      '1:PROCESS:i-web/java in billops-service>ext:internet:1', '1:PROCESS:i-web/java in xamops-service>ext:internet:4', '1:PROCESS:i-web/sshd in ssh.service>ext:internet:1']);
    // An older agent does not say where processes run: a container's connection still finds the process by name.
    const unplaced = { ...placed, processes: x.processes };
    const um = layerModel(unplaced, x.resources);
    expect(connectionsOf(um, unplaced, um.byKey.get('1:PROCESS:i-web/java')!)!.out.map((c) => c.count).sort()).toEqual([1, 4]);
  });

  it('draws a tier as a graph: its items, joined where traffic was seen, other ends as endpoints', () => {
    const withDb = { ...x, resources: [...x.resources, r({ resourceId: 'orders', name: 'orders', resourceType: 'RDS_INSTANCE', visibility: 'OBSERVED' })] };
    const mm = layerModel(withDb, x.resources);
    const hosts = tierGraph(mm, withDb, 'hosts');
    expect(hosts.nodes.filter((n) => n.kind === 'item').map((n) => n.label)).toEqual(['i-old', 'web-01', 'db-01']); // every host, connected or not
    expect(hosts.edges.map((e) => `${e.source}>${e.target}:${e.ports.join(',')}${e.active ? '' : ' idle'}`).sort()).toEqual([
      `${db.key}>${web.key}:8080`, `${web.key}>ext:internet:443 idle`, `${web.key}>res:1:RDS_INSTANCE:orders:5432`]);
    expect(hosts.nodes.find((n) => n.id === 'res:1:RDS_INSTANCE:orders')).toMatchObject({ kind: 'endpoint', resourceKey: '1:RDS_INSTANCE:orders' });
    const procs = tierGraph(mm, withDb, 'processes');
    // java on web-01 is a process group; db-01's side is not (no agent there), so it is an endpoint for its host.
    expect(procs.edges.map((e) => `${e.source}>${e.target}`).sort()).toEqual(
      ['1:PROCESS:i-web/java>res:1:RDS_INSTANCE:orders', '1:PROCESS:i-web/sshd>ext:internet', `host:${db.key}>1:PROCESS:i-web/java`]);
    expect(procs.nodes.find((n) => n.id === `host:${db.key}`)).toMatchObject({ kind: 'endpoint', layerKey: db.key });
    expect(tierGraph(mm, withDb, 'zones').edges.map((e) => `${e.source}>${e.target}`)).toEqual(
      ['zone:1:ap-south-1:ap-south-1a>res:1:RDS_INSTANCE:orders', 'zone:1:ap-south-1:ap-south-1a>ext:internet']); // web and db share a zone: no self-loop
  });

  it('gives an item its stack: itself, what it runs on, and everything on it', () => {
    const s = stackOf(m, web.key);
    expect(s.hosts.map((n) => n.name)).toEqual(['web-01']);
    expect(s.zones.map((n) => n.name)).toEqual(['ap-south-1a']);
    expect(s.containers.map((n) => n.name)).toEqual(['redis-uat']);
    expect(s.processes).toHaveLength(2);
    expect(s.services.map((n) => n.name).sort()).toEqual(['PostgreSQL', 'Redis']);
    expect(stackOf(m, redisSw.key).hosts.map((n) => n.name)).toEqual(['web-01']); // a service's stack goes down to its host and zone
  });
});
