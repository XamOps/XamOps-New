import { describe, expect, it } from 'vitest';
import { ALL, enableable, filterResources, matchesStatus, networkModel, networkSummaries, relationsOf, statusCounts, typeLabel, typeOptionLabel } from './infra';
import { defaultRegions } from '../../components/XamPulse/setup/setupLogic';
import type { XpInfraResource, XpInfrastructure, XpInstanceCandidate } from '../../types/xampulse';

const base = { accountId: 1, region: 'ap-south-1', telemetryAvailable: false, telemetry: ['AWS metadata'], missing: [], why: '', source: 'AWS_INVENTORY' as const };
const r = (p: Partial<XpInfraResource> & Pick<XpInfraResource, 'resourceId' | 'resourceType' | 'visibility'>): XpInfraResource => ({
  ...base, key: `1:${p.resourceType}:${p.resourceId}`, name: p.resourceId, entity: 'INFRASTRUCTURE', ...p,
});
const vpc = r({ resourceId: 'vpc-1', resourceType: 'VPC', visibility: 'DISCOVERED', awsState: 'available' });
const web = r({ resourceId: 'i-web', name: 'web-01', resourceType: 'EC2_INSTANCE', visibility: 'MONITORED', agentStatus: 'CONNECTED', awsState: 'running', vpcId: 'vpc-1', health: 'OK', tags: { team: 'payments' } });
const db = r({ resourceId: 'i-db', name: 'db-01', resourceType: 'EC2_INSTANCE', visibility: 'DISCOVERED', agentStatus: 'NOT_INSTALLED', awsState: 'running', vpcId: 'vpc-1', ssmOnline: true });
const old = r({ resourceId: 'i-old', resourceType: 'EC2_INSTANCE', visibility: 'DISCOVERED', agentStatus: 'NOT_INSTALLED', awsState: 'running', ssmOnline: false, region: 'us-east-1' });
const quiet = r({ resourceId: 'i-quiet', resourceType: 'EC2_INSTANCE', visibility: 'STALE', agentStatus: 'STALE', awsState: 'running', vpcId: 'vpc-1' });
const stopped = r({ resourceId: 'i-stop', resourceType: 'EC2_INSTANCE', visibility: 'OFFLINE', agentStatus: 'STALE', awsState: 'stopped' });
const redis = r({ resourceId: 'redis', resourceType: 'CONTAINER', entity: 'CONTAINER', visibility: 'MONITORED', parentKey: web.key });
const vol = r({ resourceId: 'vol-1', resourceType: 'EBS_VOLUME', visibility: 'DISCOVERED', details: { 'Attached to': 'i-web' } });
const x: XpInfrastructure = {
  asOf: '2026-11-24T10:00:00Z', inventoryAsOf: {}, coverage: [], agents: { reporting: 1, stale: 1, pending: 0, removed: 0 },
  resources: [vpc, web, db, old, quiet, stopped, redis, vol],
  relations: [
    { from: vpc.key, to: web.key, kind: 'contains', source: 'AWS_METADATA', evidence: '' },
    { from: web.key, to: redis.key, kind: 'runs container', source: 'AGENT', evidence: '' },
    { from: web.key, to: vol.key, kind: 'attached volume', source: 'AWS_METADATA', evidence: '' },
    { from: web.key, to: '1:RDS_INSTANCE:gone', kind: 'contains', source: 'AWS_METADATA', evidence: '' },
  ],
  observation: { available: false, note: 'needs connections' },
};

describe('infrastructure filters', () => {
  it('counts each status, with "agent offline" for agents that stopped reporting', () => {
    const c = statusCounts(x.resources);
    expect(c).toMatchObject({ all: 8, MONITORED: 2, DISCOVERED: 4, AGENT_OFFLINE: 2, OFFLINE: 1, OBSERVED: 0 });
    expect(matchesStatus(stopped, 'AGENT_OFFLINE')).toBe(true);
    expect(matchesStatus(old, 'AGENT_OFFLINE')).toBe(false);
  });
  it('filters by region, type and a tag value', () => {
    expect(filterResources(x.resources, { ...ALL, region: 'us-east-1' })).toEqual([old]);
    expect(filterResources(x.resources, { ...ALL, type: 'CONTAINER' })).toEqual([redis]);
    expect(filterResources(x.resources, { ...ALL, q: 'payments' })).toEqual([web]);
  });
  it('offers deep monitoring only for running instances without an agent that Systems Manager reports online', () => {
    expect(enableable(db)).toBe(true);
    expect(enableable(old)).toBe(false);
    expect(enableable(web)).toBe(false);
    expect(enableable(stopped)).toBe(false);
  });
  it('resolves relations to the resource on the other end and skips ends that do not exist', () => {
    const rel = relationsOf(x, web.key);
    expect(rel.map((e) => `${e.rel.kind}:${e.other.resourceId}:${e.outgoing}`)).toEqual(['contains:vpc-1:false', 'runs container:redis:true', 'attached volume:vol-1:true']);
  });
});

describe('map', () => {
  const asg = (id: string, v: XpInfraResource['visibility']) => r({ resourceId: id, resourceType: 'EC2_INSTANCE', visibility: v, agentStatus: 'NOT_INSTALLED', awsState: 'running', vpcId: 'vpc-1', tags: { 'aws:autoscaling:groupName': 'web-asg' } });
  const big: XpInfrastructure = { ...x, resources: [...x.resources, asg('i-a1', 'DISCOVERED'), asg('i-a2', 'DISCOVERED'), asg('i-a3', 'MONITORED')] };

  it('summarises each network with its own instance coverage, VPCs first and the no-VPC group of a region last', () => {
    const nets = networkSummaries(big, big.resources);
    // vpc-1, then the instances with no VPC in each region (ap-south-1 has the stopped one, us-east-1 the old one).
    expect(nets.map((n) => n.key)).toEqual(['1:VPC:vpc-1', 'novpc:1:ap-south-1', 'novpc:1:us-east-1']);
    const vpc1 = nets[0];
    // The container counts in its host's VPC, and so does the volume attached to that host.
    // web, db and quiet plus the three Auto Scaling group members.
    expect(vpc1).toMatchObject({ ec2: 6, monitored: 2, stale: 1, discovered: 3, containers: 1, other: 1 });
    expect(vpc1.coveragePct).toBe(33.3);
    expect(nets[1]).toMatchObject({ ec2: 1, offline: 1 });
  });

  it('lays one network out by what contains what: each instance with its containers, a group of three as one card', () => {
    const m = networkModel(big, big.resources, '1:VPC:vpc-1');
    expect(m.hosts.map((h) => h.host.resourceId)).toEqual(['i-web', 'i-quiet', 'i-db']); // monitored, then stale, then discovered
    expect(m.hosts[0].containers.map((c) => c.container.resourceId)).toEqual(['redis']);
    expect(m.hosts[0].volumes.map((v) => v.resourceId)).toEqual(['vol-1']);
    expect(m.groups).toEqual([expect.objectContaining({ name: 'web-asg', monitored: 1 })]);
    expect(m.groups[0].hosts).toHaveLength(3);
    expect(m.hosts.some((h) => h.host.resourceId === 'i-old')).toBe(false); // another network
  });
});

describe('Enable deep monitoring preselects in the setup wizard', () => {
  const cand = (id: string, inScope: boolean, ssm = true, state = 'running'): XpInstanceCandidate => ({
    instanceId: id, name: id, region: 'ap-south-1', state, tags: {}, ssmManaged: ssm, inScope, collectionLevel: 'T1', agent: { status: 'NONE' as never },
  });
  const items = [cand('i-mon', true), cand('i-db', false), cand('i-other', false), cand('i-nossm', false, false)];
  it('keeps what is already monitored and adds only the instances asked for', () => {
    expect(defaultRegions(items, ['i-db', 'i-nossm'])['ap-south-1'].ids).toEqual(['i-mon', 'i-db']);
  });
  it('without a preselection selects every running managed instance, as before', () => {
    expect(defaultRegions(items)['ap-south-1'].ids).toEqual(['i-mon', 'i-db', 'i-other']);
  });
});

describe('host type words', () => {
  const vm = r({ resourceId: 'az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d', name: 'xp-test-1', resourceType: 'EC2_INSTANCE', visibility: 'OFFLINE', awsState: 'deallocated', source: 'AGENT' });
  it('calls an Azure VM an Azure VM, though every host is an EC2_INSTANCE inside the map', () => {
    expect(typeLabel(vm)).toBe('Azure VM');
    expect(typeLabel(web)).toBe('EC2 instance');
    expect(typeLabel(vol)).toBe('EBS volume');
    expect(typeLabel({ resourceType: 'SOMETHING_NEW', resourceId: 'x' })).toBe('SOMETHING_NEW');
  });
  it('names the host type filter for the hosts it would show', () => {
    expect(typeOptionLabel('EC2_INSTANCE', [web, db])).toBe('EC2 instance');
    expect(typeOptionLabel('EC2_INSTANCE', [vm])).toBe('Azure VM');
    expect(typeOptionLabel('EC2_INSTANCE', [web, vm])).toBe('Server (EC2 instance or Azure VM)');
    expect(typeOptionLabel('EBS_VOLUME', [vm, vol])).toBe('EBS volume');
  });
  it('enables deep monitoring through Systems Manager only for EC2 instances', () => {
    expect(enableable({ ...vm, visibility: 'DISCOVERED', awsState: 'running', agentStatus: 'NOT_INSTALLED', ssmOnline: true })).toBe(false);
    expect(enableable({ ...db, ssmOnline: true })).toBe(true);
  });
});
