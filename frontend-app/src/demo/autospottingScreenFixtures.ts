/**
 * Seeded API answers for the local screenshot script (`scripts/as-screens.mjs`). Two data sets:
 * "little" (1 day, 2 groups, 5 events) and "lots" (30 days, 6 groups, 17 regions, 400 events,
 * interruptions, a deleted group and a reverted group). Nothing here is imported by the app.
 * Shapes mirror `api/autospottingApi.ts`.
 */
import type { AnalyticsEventsPage, AnalyticsInsights, GroupList, GroupRow, InsightsBucket, InsightsEvent } from '../api/autospottingApi';
import { demoAnalytics, demoAutoSpottingConfig, demoAudit, demoCost, demoCommitmentCoverage, demoCommitmentSettings, demoLedgerSummary } from './autospottingDemoData';

export type FixtureKind = 'little' | 'lots';
export interface FixtureAnswer {
  status: number;
  body: unknown;
}

const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const usd = (n: number) => ({ amount: n.toFixed(2), currency: 'USD' });
const MIN_AGO = (ms: number) => new Date(Date.now() - ms).toISOString();

interface G {
  id: string;
  loc: string;
  name: string;
  state: string;
  type: string;
  desired: number;
  base: number;
  deleted?: boolean;
}
const LITTLE: G[] = [
  { id: 'g-api', loc: 'us-east-1', name: 'api-asg', state: 'ACTIVE', type: 'c5.xlarge', desired: 8, base: 5 },
  { id: 'g-web', loc: 'us-east-1', name: 'web-asg', state: 'ACTIVE', type: 'm5.large', desired: 4, base: 3 },
];
const LOTS: G[] = [
  { id: 'g-api', loc: 'us-east-1', name: 'api-asg', state: 'ACTIVE', type: 'c5.xlarge', desired: 12, base: 8 },
  { id: 'g-web', loc: 'us-east-1', name: 'web-asg', state: 'ACTIVE', type: 'm5.large', desired: 6, base: 4 },
  { id: 'g-batch', loc: 'eu-west-1', name: 'batch-asg', state: 'FALLBACK', type: 'r5.large', desired: 10, base: 6 },
  { id: 'g-work', loc: 'ap-south-1', name: 'worker-asg', state: 'ACTIVE', type: 'm5.xlarge', desired: 5, base: 3 },
  { id: 'g-old', loc: 'us-west-2', name: 'legacy-asg', state: 'GONE', type: 'm4.large', desired: 0, base: 2, deleted: true },
  { id: 'g-rev', loc: 'us-east-2', name: 'edge-asg', state: 'REVERTED', type: 't3.medium', desired: 2, base: 2 },
];
const LIVE = new Set(['PLANNED', 'APPLYING', 'ACTIVE', 'DEGRADED', 'FALLBACK', 'PAUSED', 'REVERTING']);
const ZONES = ['a', 'b', 'c'];
const REGIONS = [
  'us-east-1', 'us-east-2', 'us-west-1', 'us-west-2', 'eu-west-1', 'eu-west-2', 'eu-central-1', 'ap-south-1', 'ap-southeast-1',
  'ap-southeast-2', 'ap-northeast-1', 'ap-northeast-2', 'sa-east-1', 'ca-central-1', 'eu-north-1', 'eu-west-3', 'me-south-1',
];

const groupsOf = (k: FixtureKind) => (k === 'little' ? LITTLE : LOTS);
const keyOf = (g: G) => `${g.loc}/${g.name}`;

function groupRow(g: G): GroupRow {
  const live = LIVE.has(g.state);
  return {
    id: g.id, provider: 'AWS', groupKey: keyOf(g), location: g.loc, name: g.name, state: g.state, managed: true, externalSpot: false,
    desired: g.desired, min: 1, max: g.desired * 2, instanceType: g.type, enableAllowed: false, enableBlockedBy: null, blockers: [],
    warnings: [], deferred: [], monthlySavings: live ? g.base * 90 : null, savingsUnknown: !live, savingsLabel: live ? 'Estimate' : 'Not priced',
  };
}

function groupList(k: FixtureKind): GroupList {
  const items = groupsOf(k).filter(g => !g.deleted).map(groupRow);
  const priced = items.filter(r => r.monthlySavings !== null);
  return {
    items, partial: false, failedLocations: [], asOf: new Date().toISOString(), blockedCounts: {},
    kpis: {
      groups: items.length, eligible: 0, blocked: 0, savingsUnknownGroups: items.length - priced.length,
      potentialMonthlySavings: priced.reduce((a, r) => a + (r.monthlySavings ?? 0), 0),
    },
  };
}

/** Time-weighted counts at `t` for a group: a daily wave plus a little noise, spot above on-demand. */
function counts(g: G, t: number): { spot: number; onDemand: number } {
  const wave = Math.sin(t / (9 * HOUR)) * 0.3 + Math.sin(t / (41 * HOUR) + g.base) * 0.2;
  const spot = Math.max(0, g.base * (1 + wave));
  const od = g.state === 'FALLBACK' ? g.base * 0.8 : Math.max(0, 1 + wave * 1.5);
  return { spot: Math.round(spot * 1000) / 1000, onDemand: Math.round(od * 1000) / 1000 };
}

function bucketMinutesFor(days: number): number {
  if (days <= 2) return 15;
  if (days <= 7) return 60;
  if (days <= 31) return 360;
  return 1440;
}

function events(k: FixtureKind): InsightsEvent[] {
  const gs = groupsOf(k).filter(g => LIVE.has(g.state) || g.state === 'REVERTED');
  const total = k === 'little' ? 5 : 400;
  const span = k === 'little' ? 20 * HOUR : 29 * DAY;
  const types: [string, string][] = [
    ['SPOT_INTERRUPTION', 'TERMINATED'], ['REBALANCE_RECOMMENDATION', 'RECEIVED'], ['INSTANCE_LAUNCH', 'SPOT_LAUNCHED'],
    ['INSTANCE_LAUNCH', 'SPOT_LAUNCHED'], ['INSTANCE_LAUNCH', 'ON_DEMAND_LAUNCHED'], ['LAUNCH_FAILED', 'INSUFFICIENT_CAPACITY'],
  ];
  return Array.from({ length: total }, (_, i) => {
    const g = gs[i % gs.length];
    const [eventType, outcome] = types[(i * 7) % types.length];
    return {
      id: total - i,
      occurredAt: MIN_AGO(((i + 0.5) / total) * span),
      groupId: g.id, groupKey: keyOf(g), eventType, outcome,
      instanceId: eventType === 'LAUNCH_FAILED' ? null : `i-0${(1000000 + i * 37).toString(16)}abcdef`.slice(0, 19),
      instanceType: eventType === 'LAUNCH_FAILED' ? null : g.type,
      zone: eventType === 'LAUNCH_FAILED' ? null : `${g.loc}${ZONES[i % 3]}`,
      lifecycle: eventType === 'LAUNCH_FAILED' ? null : outcome === 'ON_DEMAND_LAUNCHED' ? 'on-demand' : 'spot',
      source: 'EVENTBRIDGE',
    };
  });
}

function insights(k: FixtureKind, from: string, to: string): AnalyticsInsights {
  const gs = groupsOf(k);
  const start = new Date(`${from}T00:00:00Z`).getTime();
  const end = new Date(`${to}T00:00:00Z`).getTime() + DAY;
  const nDays = Math.max(1, Math.round((end - start) / DAY));
  const bm = bucketMinutesFor(nDays);
  const step = bm * 60_000;
  const now = Date.now();
  const dataStart = now - (k === 'little' ? 24 * HOUR : 30 * DAY);
  const managedGroups = gs.filter(g => !g.deleted);
  const seriesFor = (list: G[]) => {
    const out: InsightsBucket[] = [];
    for (let t = start; t < Math.min(end, now); t += step) {
      let spot = 0;
      let od = 0;
      for (const g of list) {
        if (t + step <= dataStart) continue;
        const c = counts(g, t);
        spot += c.spot;
        od += c.onDemand;
      }
      out.push({ at: new Date(t).toISOString(), spot: Math.round(spot * 1000) / 1000, onDemand: Math.round(od * 1000) / 1000 });
    }
    return out;
  };
  const buckets = seriesFor(managedGroups);
  const dayKeys = Array.from({ length: nDays }, (_, i) => new Date(start + i * DAY).toISOString().slice(0, 10));
  const evs = events(k).filter(e => Date.parse(e.occurredAt) >= start);
  const days = dayKeys.map(day => {
    const inDay = buckets.filter(b => b.at.startsWith(day));
    const avg = (f: (b: InsightsBucket) => number) => (inDay.length ? Math.round((inDay.reduce((a, b) => a + f(b), 0) / inDay.length) * 100) / 100 : 0);
    const dayEvents = evs.filter(e => e.occurredAt.startsWith(day));
    return {
      day, spot: avg(b => b.spot), onDemand: avg(b => b.onDemand),
      interruptions: dayEvents.filter(e => e.eventType === 'SPOT_INTERRUPTION').length,
      rebalance: dayEvents.filter(e => e.eventType === 'REBALANCE_RECOMMENDATION').length,
    };
  });
  const cells = new Map<string, { instanceType: string; zone: string; interruptions: number; rebalance: number; events: { occurredAt: string; eventType: string; outcome: string; instanceId: string | null }[] }>();
  for (const e of evs) {
    if (e.eventType !== 'SPOT_INTERRUPTION' && e.eventType !== 'REBALANCE_RECOMMENDATION') continue;
    const key = `${e.instanceType}|${e.zone}`;
    const c = cells.get(key) ?? { instanceType: e.instanceType ?? 'Type not recorded', zone: e.zone ?? 'Zone not recorded', interruptions: 0, rebalance: 0, events: [] };
    if (e.eventType === 'SPOT_INTERRUPTION') c.interruptions += 1;
    else c.rebalance += 1;
    c.events.push({ occurredAt: e.occurredAt, eventType: e.eventType, outcome: e.outcome, instanceId: e.instanceId });
    cells.set(key, c);
  }
  const spotHours = Math.round(buckets.reduce((a, b) => a + (b.spot * bm) / 60, 0));
  const odHours = Math.round(buckets.reduce((a, b) => a + (b.onDemand * bm) / 60, 0));
  const spotLaunches = evs.filter(e => e.outcome === 'SPOT_LAUNCHED').length;
  const failures = evs.filter(e => e.eventType === 'LAUNCH_FAILED').length;
  const costDays = days.map(d => {
    const od = (d.spot + d.onDemand) * 24 * 0.17;
    const pay = d.spot * 24 * 0.05 + d.onDemand * 24 * 0.17;
    return { day: d.day, onDemandCost: usd(od), youPay: usd(pay), saved: usd(od - pay) };
  });
  const sum = (f: (d: (typeof costDays)[number]) => string) => costDays.reduce((a, d) => a + Number(f(d)), 0);
  const odTotal = sum(d => d.onDemandCost.amount);
  const payTotal = sum(d => d.youPay.amount);
  return {
    from: `${from}T00:00:00Z`, to: `${to}T23:59:59Z`, hasEvents: evs.length > 0, eventsDelivered: true, truncated: false,
    spotShare: spotHours + odHours > 0 ? Math.round((spotHours / (spotHours + odHours)) * 1000) / 10 : null,
    spotHours, onDemandHours: odHours, unclassifiedHours: k === 'lots' ? 14 : 0,
    fallback: { count: k === 'lots' ? 1 : 0, hours: k === 'lots' ? 52 : 0 },
    days, bucketMinutes: bm, buckets,
    heatmap: Array.from(cells.values()),
    mix: managedGroups.flatMap(g => [
      { instanceType: g.type, lifecycle: 'spot', instanceHours: Math.round(g.base * nDays * 24 * 0.8) },
      { instanceType: g.type, lifecycle: 'on-demand', instanceHours: Math.round(g.base * nDays * 24 * 0.15) },
    ]),
    groups: gs.map(g => ({
      groupId: g.id, groupKey: keyOf(g), state: g.state, instanceTypes: [g.type],
      spotNow: LIVE.has(g.state) ? Math.round(g.base) : null, onDemandNow: LIVE.has(g.state) ? 1 : null,
      lastInterruptionAt: g.deleted ? null : MIN_AGO(5 * HOUR), inFallback: g.state === 'FALLBACK',
      capacityAsOf: LIVE.has(g.state) ? MIN_AGO(12 * 60_000) : null,
    })),
    events: evs.slice(0, 200),
    spotLaunches, launchFailures: failures,
    successRate: spotLaunches + failures > 0 ? Math.round((spotLaunches / (spotLaunches + failures)) * 1000) / 10 : null,
    groupSeries: managedGroups.map(g => ({
      groupId: g.id, groupKey: keyOf(g),
      days: dayKeys.map(day => ({ day, spot: counts(g, new Date(`${day}T12:00:00Z`).getTime()).spot, onDemand: counts(g, new Date(`${day}T12:00:00Z`).getTime()).onDemand })),
      buckets: seriesFor([g]),
    })),
    cost: {
      status: 'PRICED', basis: 'ESTIMATE', reason: null, onDemandCost: usd(odTotal), youPay: usd(payTotal), saved: usd(odTotal - payTotal),
      savedPercent: odTotal > 0 ? Math.round(((odTotal - payTotal) / odTotal) * 1000) / 10 : null, days: costDays,
    },
  };
}

function eventsPage(k: FixtureKind, params: URLSearchParams): AnalyticsEventsPage {
  const all = events(k);
  const size = Math.min(100, Math.max(1, Number(params.get('size') ?? 25)));
  const page = Math.max(0, Number(params.get('page') ?? 0));
  return { page, size, total: all.length, capped: false, items: all.slice(page * size, page * size + size) };
}

const regionCoverage = (k: FixtureKind) => ({
  applicable: true,
  regions: (k === 'little' ? REGIONS.slice(0, 2) : REGIONS).map((region, i) => ({
    region, status: k === 'lots' && i === 12 ? 'MISSING' : 'COVERED', checkedAt: MIN_AGO(3 * HOUR),
    lastEventAt: i % 3 === 0 ? null : MIN_AGO((i + 1) * HOUR),
  })),
});

/** The answer for one `/api/autospotting/v2/...` request, or null when the path is not one the shell needs. */
export function answerV2(kind: FixtureKind, pathAndQuery: string): FixtureAnswer | null {
  const [path, qs = ''] = pathAndQuery.split('?');
  const params = new URLSearchParams(qs);
  const ok = (body: unknown): FixtureAnswer => ({ status: 200, body });
  if (path === '/config') return ok(demoAutoSpottingConfig);
  if (/\/groups\/potential$/.test(path)) {
    const l = groupList(kind);
    return ok({ potentialMonthlySavings: l.kpis?.potentialMonthlySavings ?? null, pricedGroups: l.items.length, unpricedGroups: 0, ineligibleGroups: 0, partial: false, asOf: l.asOf });
  }
  if (/\/groups$/.test(path)) return ok(groupList(kind));
  if (/\/analytics\/insights$/.test(path)) {
    return ok(insights(kind, params.get('from') ?? new Date(Date.now() - 29 * DAY).toISOString().slice(0, 10), params.get('to') ?? new Date().toISOString().slice(0, 10)));
  }
  if (/\/analytics\/events$/.test(path)) return ok(eventsPage(kind, params));
  if (/\/region-coverage$/.test(path)) return ok(regionCoverage(kind));
  if (/\/stack-capabilities$/.test(path)) {
    return ok({ applicable: true, templateVersion: '1.4', latestVersion: '1.4', updateRequired: false, missing: [], versionStatus: 'RECORDED' });
  }
  if (/\/savings\/summary$/.test(path)) return ok(demoLedgerSummary());
  if (/\/audit$/.test(path)) return ok(demoAudit('AWS'));
  if (/\/commitments\/coverage$/.test(path)) return ok(demoCommitmentCoverage);
  if (/\/commitments\/settings$/.test(path)) return ok(demoCommitmentSettings());
  if (/\/cost$/.test(path)) return ok(demoCost());
  if (/\/analytics$/.test(path)) {
    return ok(demoAnalytics(params.get('from') ?? new Date(Date.now() - 29 * DAY).toISOString().slice(0, 10), params.get('to') ?? new Date().toISOString().slice(0, 10), 'AWS'));
  }
  return { status: 404, body: { code: 'NOT_FOUND', detail: 'Not in this fixture.' } };
}

export const fixtureAccounts = [{ id: 'fx-aws-001', dbId: 9001, name: 'Fixture account', provider: 'AWS', status: 'CONNECTED', access: 'read-write' }];
