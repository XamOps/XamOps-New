/**
 * Seeded API answers for the local screenshot script (`scripts/as-screens.mjs`). Two data sets:
 * "little" (2 groups, 5 events, 1 day of history) and "lots" (11 groups in every state and every kind of ineligible
 * reason, a removed group, a 40-character group name, 17 regions, 400 events, 30 days). Nothing here is imported by the
 * app. Shapes mirror `api/autospottingApi.ts`.
 */
import type {
  AnalyticsEventsPage,
  AsConnection,
  AnalyticsInsights,
  AuditEntry,
  CheckDto,
  CostFigure,
  CostPeriod,
  CostView,
  GroupDetail,
  GroupList,
  GroupRow,
  GroupStateView,
  InsightsBucket,
  InsightsEvent,
} from '../api/autospottingApi';
import { demoAutoSpottingConfig, demoCommitmentCoverage, demoCommitmentSettings, demoLedgerSummary } from './autospottingDemoData';

export type FixtureKind = 'little' | 'lots';

/** The read-only setup path and each status panel of the AutoSpotting-only connection (FEAT-003). */
export type AsScenario =
  | 'as-not-connected' | 'as-link-issued' | 'as-setting-up' | 'as-probing' | 'as-connected' | 'as-permissions-missing'
  | 'as-link-expired' | 'as-role-missing' | 'as-stack-unreadable' | 'as-cannot-manage' | 'as-events-off' | 'as-update'
  | 'as-disconnect';
const asBase = (): AsConnection => ({
  available: true, access: 'READ_ONLY', state: null, canManage: true, templateVersion: null, latestVersion: 'as-2026.12.1',
  updateRequired: false, missing: [], versionStatus: null, roleName: 'XamOpsAutoSpotting', stackName: null, stackRegion: null,
  stackStatus: null, permissionsVerified: null, missingActions: null, failureCode: null, setupStatus: null, lastVerifiedAt: null,
  pendingExpiresAt: null, roleMissingSince: null, throttled: false, eventsEnabled: true, managedGroupCount: 0, recheckAvailable: false,
  deleteStackUrl: null,
});
const asConnected = (): AsConnection => ({
  ...asBase(), access: 'AUTOSPOTTING_ONLY', state: 'CONNECTED', templateVersion: 'as-2026.12.1', stackName: 'xamops-autospotting',
  stackRegion: 'us-east-1', stackStatus: 'CREATE_COMPLETE', permissionsVerified: true, lastVerifiedAt: MIN_AGO(5 * 60_000), managedGroupCount: 2,
  deleteStackUrl: 'https://console.aws.amazon.com/cloudformation/home?region=us-east-1',
});
export function asConnection(s: AsScenario): AsConnection {
  const pending = { ...asBase(), state: 'PENDING' as const, pendingExpiresAt: new Date(Date.now() + 20 * HOUR).toISOString() };
  switch (s) {
    case 'as-link-issued': case 'as-probing': return { ...pending, failureCode: s === 'as-link-issued' ? null : 'ROLE_NOT_ASSUMABLE' };
    case 'as-setting-up': return { ...pending, setupStatus: 'SETTING_UP', failureCode: 'STACK_CREATING' };
    case 'as-connected': case 'as-disconnect': return asConnected();
    case 'as-permissions-missing': return { ...asConnected(), permissionsVerified: false, missingActions: ['autoscaling:StartInstanceRefresh', 'iam:PassRole'], recheckAvailable: true };
    case 'as-link-expired': return { ...pending, failureCode: 'LINK_EXPIRED' };
    case 'as-role-missing': return { ...asBase(), state: 'ROLE_MISSING', roleMissingSince: MIN_AGO(2 * DAY), failureCode: 'ROLE_NOT_ASSUMABLE' };
    case 'as-stack-unreadable': return { ...asConnected(), state: 'STACK_UNREADABLE', failureCode: 'STACK_NOT_FOUND' };
    case 'as-cannot-manage': return { ...asBase(), canManage: false };
    case 'as-events-off': return { ...asConnected(), eventsEnabled: false };
    case 'as-update': return { ...asConnected(), templateVersion: 'as-2026.11.1', updateRequired: true, missing: [{ code: 'AS_NEW_ACTION', label: 'a new permission' }] };
    default: return asBase();
  }
}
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
  /** The state view the spine row carries (paused groups say why). */
  view?: Partial<GroupStateView>;
  /** A group XamOps cannot manage: the blocker codes. */
  blockers?: Array<[string, string]>;
  /** Eligible to enable (an unmanaged group). */
  eligible?: boolean;
  /** No cost estimate for this group. */
  unpriced?: boolean;
}

const LITTLE: G[] = [
  { id: 'g-api', loc: 'us-east-1', name: 'api-asg', state: 'ACTIVE', type: 'c5.xlarge', desired: 8, base: 5 },
  { id: 'g-web', loc: 'us-east-1', name: 'web-asg', state: 'UNMANAGED', type: 'm5.large', desired: 4, base: 3, eligible: true },
];
const LOTS: G[] = [
  { id: 'g-api', loc: 'us-east-1', name: 'api-asg', state: 'ACTIVE', type: 'c5.xlarge', desired: 12, base: 8 },
  { id: 'g-worker', loc: 'ap-south-1', name: 'worker-asg', state: 'ACTIVE', type: 'm5.xlarge', desired: 5, base: 3 },
  { id: 'g-batch', loc: 'eu-west-1', name: 'batch-asg', state: 'FALLBACK', type: 'r5.large', desired: 10, base: 6, view: { state: 'FALLBACK', configMode: 'FALLBACK', inFallback: true } },
  {
    id: 'g-sf', loc: 'ap-south-1', name: 'e2e-as-asg-sf', state: 'PAUSED', type: 'c6i.large', desired: 4, base: 3,
    view: { state: 'PAUSED', configMode: 'FALLBACK', inFallback: true, pausedFromState: 'FALLBACK', pauseReason: 'DRIFT' },
  },
  { id: 'g-apply', loc: 'us-east-2', name: 'ingest-asg', state: 'APPLYING', type: 'm5.large', desired: 4, base: 3 },
  { id: 'g-failed', loc: 'us-west-2', name: 'cron-asg', state: 'FAILED', type: 'm5.large', desired: 2, base: 2 },
  { id: 'g-planned', loc: 'us-east-1', name: 'search-asg', state: 'PLANNED', type: 'r5.xlarge', desired: 6, base: 4, eligible: true },
  { id: 'g-eks', loc: 'us-east-1', name: 'eks-system-e0d144af-3b1c-4a77-9c2e-8f0d11aa22bb', state: 'UNMANAGED', type: 'm5.large', desired: 3, base: 2, blockers: [['KUBERNETES_NODES', 'Kubernetes nodes']] },
  {
    id: 'g-small', loc: 'eu-west-1', name: 'tiny-asg', state: 'UNMANAGED', type: 't3.medium', desired: 1, base: 1,
    blockers: [['DESIRED_TOO_SMALL', 'Needs at least 2 instances'], ['WARM_POOL', 'Has a warm pool']],
  },
  { id: 'g-old', loc: 'us-west-2', name: 'legacy-asg', state: 'GONE', type: 'm4.large', desired: 0, base: 2, deleted: true },
  { id: 'g-rev', loc: 'us-east-2', name: 'edge-asg', state: 'REVERTED', type: 't3.medium', desired: 2, base: 2, eligible: true },
];
const LIVE = new Set(['PLANNED', 'APPLYING', 'ACTIVE', 'DEGRADED', 'FALLBACK', 'PAUSED', 'REVERTING']);
const MANAGED = new Set(['APPLYING', 'ACTIVE', 'DEGRADED', 'FALLBACK', 'PAUSED', 'REVERTING', 'FAILED', 'LEGACY_UNCONFIRMED']);
const ZONES = ['a', 'b', 'c'];
const REGIONS = [
  'us-east-1', 'us-east-2', 'us-west-1', 'us-west-2', 'eu-west-1', 'eu-west-2', 'eu-central-1', 'ap-south-1', 'ap-southeast-1',
  'ap-southeast-2', 'ap-northeast-1', 'ap-northeast-2', 'sa-east-1', 'ca-central-1', 'eu-north-1', 'eu-west-3', 'me-south-1',
];

const groupsOf = (k: FixtureKind) => (k === 'little' ? LITTLE : LOTS);
const keyOf = (g: G) => `${g.loc}/${g.name}`;
const isManaged = (g: G) => MANAGED.has(g.state);
const inFallback = (g: G) => g.view?.inFallback ?? (g.state === 'FALLBACK' || g.state === 'DEGRADED');

function stateView(g: G): GroupStateView {
  return {
    state: g.state, configMode: inFallback(g) ? 'FALLBACK' : 'MANAGED', inFallback: inFallback(g), pausedFromState: null, pauseReason: null,
    lastOperationId: null, ...g.view,
  };
}

function groupRow(g: G): GroupRow {
  const live = LIVE.has(g.state) || g.state === 'FAILED';
  const blockers: CheckDto[] = (g.blockers ?? []).map(([code, text]) => ({ id: `b-${code}`, code, text }));
  return {
    id: g.id, provider: 'AWS', groupKey: keyOf(g), location: g.loc, name: g.name, state: g.state, managed: isManaged(g), externalSpot: false,
    desired: g.desired, min: 1, max: g.desired * 2, instanceType: g.type, enableAllowed: !!g.eligible && blockers.length === 0,
    enableBlockedBy: blockers[0]?.code ?? null, blockers, warnings: [], deferred: [],
    monthlySavings: live || g.eligible ? g.base * 90 : null, savingsUnknown: !(live || g.eligible), savingsLabel: live ? 'Estimate' : 'Not priced',
    stateView: stateView(g), removedFromAws: !!g.deleted,
  };
}

function groupList(k: FixtureKind): GroupList {
  const items = groupsOf(k).map(groupRow);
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
  const od = inFallback(g) ? g.base * 0.8 : Math.max(0, 1 + wave * 1.5);
  return { spot: Math.round(spot * 1000) / 1000, onDemand: Math.round(od * 1000) / 1000 };
}

function bucketMinutesFor(days: number): number {
  if (days <= 2) return 15;
  if (days <= 7) return 60;
  if (days <= 31) return 360;
  return 1440;
}

function events(k: FixtureKind): InsightsEvent[] {
  const gs = groupsOf(k).filter(g => isManaged(g) || g.state === 'REVERTED');
  const total = k === 'little' ? 5 : 400;
  const span = k === 'little' ? 20 * HOUR : 29 * DAY;
  const types: [string, string][] = [
    ['SPOT_INTERRUPTION', 'Interruption warning'], ['REBALANCE_RECOMMENDATION', 'Rebalance recommendation'], ['INSTANCE_LAUNCH', 'Spot instance launched'],
    ['INSTANCE_LAUNCH', 'Spot instance launched'], ['INSTANCE_LAUNCH', 'On-Demand instance launched'], ['LAUNCH_FAILED', 'Launch failed: AWS had no Spot capacity'],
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
      lifecycle: eventType === 'LAUNCH_FAILED' ? null : outcome.startsWith('On-Demand') ? 'on-demand' : 'spot',
      source: 'EVENTBRIDGE',
    };
  });
}

const costFigure = (od: number, pay: number): CostFigure => ({
  status: 'PRICED', basis: 'ESTIMATE', reason: null, onDemandCost: usd(od), youPay: usd(pay), saved: usd(od - pay),
  savedPercent: od > 0 ? Math.round(((od - pay) / od) * 1000) / 10 : null, asOf: new Date().toISOString(),
  coveragePercent: 98, pricedHours: 980, totalHours: 1000,
});

function costView(k: FixtureKind): CostView {
  const day = new Date(Date.now() + 330 * 60_000).getUTCDate();
  const per = (g: G): Record<CostPeriod, CostFigure> => {
    const od = g.base * 24 * day * 0.17;
    const pay = inFallback(g) ? od * 0.97 : od * 0.42;
    return { TODAY: costFigure(od / day, pay / day), MONTH_TO_DATE: costFigure(od, pay), PROJECTED_MONTH: costFigure(od * 1.4, pay * 1.4) };
  };
  const managed = groupsOf(k).filter(g => isManaged(g) && !g.unpriced);
  const sum = (p: CostPeriod, f: (x: CostFigure) => number) => managed.reduce((a, g) => a + f(per(g)[p]), 0);
  const account = (p: CostPeriod) => costFigure(sum(p, x => Number(x.onDemandCost?.amount)), sum(p, x => Number(x.youPay?.amount)));
  return {
    currency: 'USD', basis: 'ESTIMATE', asOf: new Date().toISOString(),
    account: { TODAY: account('TODAY'), MONTH_TO_DATE: account('MONTH_TO_DATE'), PROJECTED_MONTH: account('PROJECTED_MONTH') },
    groups: managed.map(g => ({ groupId: g.id, groupKey: keyOf(g), periods: per(g) })),
    unpricedGroups: [],
    ledger: { enabled: true, mtd: usd(managed.length * 41.3), label: 'Accruing (not final)', reason: null },
  };
}

/** The fallback hours per IST day: the FALLBACK groups spent the last two days of the range on On-Demand. */
function fallbackHoursOn(k: FixtureKind, day: string): number {
  if (!groupsOf(k).some(inFallback)) return 0;
  const age = Math.round((Date.now() - new Date(`${day}T12:00:00Z`).getTime()) / DAY);
  return age >= 1 && age <= 2 ? 11.5 : 0;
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
  const managedGroups = gs.filter(g => isManaged(g));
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
      fallbackHours: fallbackHoursOn(k, day),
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
  const spotLaunches = evs.filter(e => e.outcome === 'Spot instance launched').length;
  const failures = evs.filter(e => e.eventType === 'LAUNCH_FAILED').length;
  const costDays = days.map(d => {
    const od = (d.spot + d.onDemand) * 24 * 0.17;
    const pay = d.spot * 24 * 0.05 + d.onDemand * 24 * 0.17;
    return { day: d.day, onDemandCost: usd(od), youPay: usd(pay), saved: usd(od - pay) };
  });
  const sum = (f: (d: (typeof costDays)[number]) => string) => costDays.reduce((a, d) => a + Number(f(d)), 0);
  const odTotal = sum(d => d.onDemandCost.amount);
  const payTotal = sum(d => d.youPay.amount);
  const fbHours = days.reduce((a, d) => a + d.fallbackHours, 0);
  return {
    from: `${from}T00:00:00Z`, to: `${to}T23:59:59Z`, hasEvents: evs.length > 0, eventsDelivered: true, truncated: false,
    spotShare: spotHours + odHours > 0 ? Math.round((spotHours / (spotHours + odHours)) * 1000) / 10 : null,
    spotHours, onDemandHours: odHours, unclassifiedHours: k === 'lots' ? 14 : 0,
    fallback: { count: fbHours > 0 ? 1 : 0, hours: fbHours },
    days, bucketMinutes: bm, buckets,
    heatmap: Array.from(cells.values()),
    mix: managedGroups.flatMap(g => [
      { instanceType: g.type, lifecycle: 'spot', instanceHours: Math.round(g.base * nDays * 24 * 0.8) },
      { instanceType: g.type, lifecycle: 'on-demand', instanceHours: Math.round(g.base * nDays * 24 * 0.15) },
    ]),
    groups: gs.map(g => ({
      groupId: g.id, groupKey: keyOf(g), state: g.state, instanceTypes: [g.type],
      spotNow: isManaged(g) ? Math.round(inFallback(g) ? 0 : g.base) : null, onDemandNow: isManaged(g) ? (inFallback(g) ? g.desired : 1) : null,
      lastInterruptionAt: g.deleted ? null : MIN_AGO(5 * HOUR), inFallback: inFallback(g),
      capacityAsOf: isManaged(g) ? MIN_AGO(12 * 60_000) : null, stateView: stateView(g),
    })),
    events: evs.slice(0, 200),
    spotLaunches, launchFailures: failures,
    successRate: spotLaunches + failures > 0 ? Math.round((spotLaunches / (spotLaunches + failures)) * 1000) / 10 : null,
    launchFailuresCapacity: failures, launchFailuresSetup: 0, launchFailuresUnknown: 0,
    setupSuccessRate: spotLaunches > 0 ? 100 : null,
    groupSeries: managedGroups.map(g => ({
      groupId: g.id, groupKey: keyOf(g),
      days: dayKeys.map(day => ({ day, spot: counts(g, new Date(`${day}T12:00:00Z`).getTime()).spot, onDemand: counts(g, new Date(`${day}T12:00:00Z`).getTime()).onDemand })),
      buckets: seriesFor([g]),
    })),
    cost: {
      status: 'PRICED', basis: 'ESTIMATE', reason: null, onDemandCost: usd(odTotal), youPay: usd(payTotal), saved: usd(odTotal - payTotal),
      savedPercent: odTotal > 0 ? Math.round(((odTotal - payTotal) / odTotal) * 1000) / 10 : null, days: costDays, coveragePercent: 98,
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

function analytics(k: FixtureKind, from: string, to: string) {
  const evs = events(k).filter(e => Date.parse(e.occurredAt) >= new Date(`${from}T00:00:00Z`).getTime());
  const fig = (list: InsightsEvent[]) => ({
    spotLaunches: list.filter(e => e.outcome === 'Spot instance launched').length,
    launchFailures: list.filter(e => e.eventType === 'LAUNCH_FAILED').length,
    failuresByCause: { SPOT_NO_CAPACITY: list.filter(e => e.eventType === 'LAUNCH_FAILED').length },
    interruptions: list.filter(e => e.eventType === 'SPOT_INTERRUPTION').length,
    rebalanceRecommendations: list.filter(e => e.eventType === 'REBALANCE_RECOMMENDATION').length,
    successRate: 90,
  });
  return {
    from: `${from}T00:00:00Z`, to: `${to}T00:00:00Z`, notTracked: [] as string[], totals: fig(evs),
    groups: groupsOf(k).filter(isManaged).map(g => ({
      groupId: g.id, groupKey: keyOf(g), name: g.name, location: g.loc, figures: fig(evs.filter(e => e.groupId === g.id)), byType: [],
    })),
  };
}

function audit(k: FixtureKind): AuditEntry[] {
  const gs = groupsOf(k).filter(g => isManaged(g));
  const row = (id: number, ago: number, g: G, action: string, outcome: string, actorType: string, over: Partial<AuditEntry> = {}): AuditEntry => ({
    id, occurredAt: MIN_AGO(ago), eventType: 'OPERATION', actorType, actorRole: actorType === 'USER' ? 'ROLE_USER' : null,
    operationId: `op-${id.toString(16).padStart(4, '0')}-uuid`, planId: null, groupId: g.id, groupKey: keyOf(g), action, outcome, errorCode: null, ...over,
  });
  const out: AuditEntry[] = [];
  gs.forEach((g, i) => {
    out.push(row(100 + i * 5 + 4, (i + 1) * 2 * HOUR, g, 'OP_ENABLE_VERIFIED', 'OK', 'SYSTEM'));
    out.push(row(100 + i * 5 + 3, (i + 1) * 2 * HOUR + 60_000, g, 'ENABLE', 'OK', 'USER'));
    if (inFallback(g)) {
      out.push(row(100 + i * 5 + 2, (i + 1) * 3 * HOUR, g, 'FALLBACK_ENTER', 'OK', 'SYSTEM', { operationId: `op-fb-${i}` }));
      out.push(row(100 + i * 5 + 1, (i + 1) * 3 * HOUR + 30_000, g, 'FALLBACK', 'OK', 'SYSTEM', { operationId: `op-fb-${i}` }));
    }
    if (g.state === 'FAILED') out.push(row(100 + i * 5, (i + 1) * 5 * HOUR, g, 'REVERT', 'FAILED', 'USER', { errorCode: 'REVERT_NEEDS_PERMISSION' }));
  });
  return out.sort((a, b) => Date.parse(b.occurredAt) - Date.parse(a.occurredAt));
}

function detail(k: FixtureKind, id: string): GroupDetail | null {
  const g = groupsOf(k).find(x => x.id === id);
  if (!g) return null;
  const paused = g.view?.pauseReason === 'DRIFT';
  return {
    group: groupRow(g), configMode: inFallback(g) ? 'FALLBACK' : 'MANAGED', driftStatus: paused ? 'MATERIAL' : null, lastErrorCode: paused ? 'DRIFT' : null,
    // A group XamOps never managed has no state history.
    transitions: !isManaged(g) && g.state !== 'GONE' && !g.eligible ? [] : [
      ...(paused
        ? [{ fromState: 'FALLBACK', toState: 'PAUSED', reasonCode: 'DR2_MANAGED_FIELD', actorType: 'SYSTEM', operationId: 'op-fb-0', occurredAt: MIN_AGO(26 * HOUR) }]
        : []),
      ...(inFallback(g) && !paused
        ? [{ fromState: 'ACTIVE', toState: 'FALLBACK', reasonCode: 'FALLBACK_ENTERED', actorType: 'SYSTEM', operationId: 'op-fb-0', occurredAt: MIN_AGO(30 * HOUR) }]
        : []),
      { fromState: 'APPLYING', toState: 'ACTIVE', reasonCode: 'OP_ENABLE_VERIFIED', actorType: 'SYSTEM', operationId: 'op-0001-uuid', occurredAt: MIN_AGO(9 * DAY) },
    ],
    currentOperation: null,
    // The live DescribeAutoScalingGroups read, for every group: managed groups run a mixed instances policy, the
    // others one launch template and one type (what the backend's detail config carries).
    currentConfig: isManaged(g)
      ? {
          shape: 'MIXED_INSTANCES_POLICY',
          launchTemplate: { id: 'lt-0a1b2c3d4e5f60718', name: `${g.name}-lt`, version: '$Default' },
          instancesDistribution: { onDemandBaseCapacity: Math.max(1, Math.round(g.desired / 4)), onDemandPercentageAboveBaseCapacity: 0, spotAllocationStrategy: 'price-capacity-optimized' },
          overrides: [g.type, g.type.replace(/^(\w)5/, '$16i'), g.type.replace(/^(\w)5/, '$15a'), g.type.replace(/^(\w)5/, '$15n')],
          capacityRebalance: true,
          launchConfigurationName: null, healthCheckType: 'ELB', healthCheckGracePeriod: 300,
          instanceMaintenancePolicy: { min: 100, max: 200 },
        }
      : {
          shape: 'LAUNCH_TEMPLATE',
          launchTemplate: { id: 'lt-0f9e8d7c6b5a40312', name: `${g.name}-lt`, version: '3' },
          instancesDistribution: null,
          overrides: [],
          capacityRebalance: false,
          launchConfigurationName: null, healthCheckType: 'EC2', healthCheckGracePeriod: 300,
          instanceMaintenancePolicy: { min: null, max: null },
        },
  };
}

function instances(k: FixtureKind, groupKey: string) {
  const g = groupsOf(k).find(x => keyOf(x) === groupKey);
  if (!g) return null;
  const fb = inFallback(g);
  const items = Array.from({ length: g.desired }, (_, i) => {
    const spot = !fb && i >= Math.ceil(g.desired * 0.25);
    return {
      instanceId: `i-0${(0xa1b2c3 + i * 7919).toString(16)}fx`, instanceType: spot ? g.type.replace(/^(\w)5/, i % 2 ? '$16i' : '$15a') : g.type,
      lifecycle: spot ? 'SPOT' : 'ON_DEMAND', availabilityZone: `${g.loc}${ZONES[i % 3]}`, lifecycleState: 'InService', healthStatus: 'Healthy',
      launchTime: MIN_AGO((i + 1) * 3 * HOUR), protectedFromScaleIn: false,
    };
  });
  const spotCount = items.filter(i => i.lifecycle === 'SPOT').length;
  return { groupKey, asOf: new Date().toISOString(), summary: { total: items.length, onDemand: items.length - spotCount, spot: spotCount, unknown: 0 }, items };
}

/** The answer for one `/api/autospotting/v2/...` request, or null when the path is not one the shell needs. */
export function answerV2(kind: FixtureKind, pathAndQuery: string, scenario?: AsScenario): FixtureAnswer | null {
  const [path, qs = ''] = pathAndQuery.split('?');
  const params = new URLSearchParams(qs);
  const ok = (body: unknown): FixtureAnswer => ({ status: 200, body });
  const from = params.get('from') ?? new Date(Date.now() - 29 * DAY).toISOString().slice(0, 10);
  const to = params.get('to') ?? new Date().toISOString().slice(0, 10);
  if (path === '/config') return ok(demoAutoSpottingConfig);
  if (scenario) {
    if (/\/as-connection\/quick-create$/.test(path)) {
      return ok({ url: 'https://console.aws.amazon.com/cloudformation/home#/stacks/quickcreate', stackName: 'xamops-autospotting', region: 'us-east-1', roleName: 'XamOpsAutoSpotting', expiresAt: new Date(Date.now() + 24 * HOUR).toISOString(), capabilitiesNote: null, newExternalId: null, templateUrl: 'https://example.com/autospotting-only.yml' });
    }
    if (/\/as-connection\/verify$/.test(path)) return ok(asConnection(scenario));
    if (/\/as-connection\/update-guide$/.test(path)) {
      return ok({ consoleUrl: 'https://console.aws.amazon.com/cloudformation/home#/stacks/update', templateUrl: 'https://example.com/autospotting-only.yml', currentVersion: 'as-2026.11.1', latestVersion: 'as-2026.12.1', parametersToKeep: ['ExternalId'] });
    }
    if (/\/as-connection$/.test(path)) return ok(asConnection(scenario));
    if (/\/groups$/.test(path) && asConnection(scenario).access === 'READ_ONLY') {
      const l = groupList(kind);
      const readOnly = { id: 'RO', code: 'READ_ONLY_CONNECTION', text: 'This account is connected read-only' };
      // The first group is held back only by the read-only connection; the second is a Kubernetes node group as well.
      l.items = l.items.map((r, i) => ({
        ...r, state: 'UNMANAGED', managed: false, enableAllowed: false, stateView: undefined,
        blockers: i === 1 ? [readOnly, { id: 'K8', code: 'KUBERNETES_NODES', text: 'Kubernetes node group' }] : [readOnly],
      }));
      return ok(l);
    }
    if (/\/stack-capabilities$/.test(path) && scenario === 'as-update') {
      return ok({ applicable: true, templateVersion: 'as-2026.11.1', latestVersion: 'as-2026.12.1', updateRequired: true, missing: [{ code: 'AS_NEW_ACTION', label: 'a new permission', requiredForConversion: true }], versionStatus: 'RECORDED' });
    }
  }
  if (/\/groups\/potential$/.test(path)) {
    const l = groupList(kind);
    return ok({ potentialMonthlySavings: l.kpis?.potentialMonthlySavings ?? null, pricedGroups: l.items.length, unpricedGroups: 0, ineligibleGroups: 0, partial: false, asOf: l.asOf });
  }
  if (/\/groups\/instances$/.test(path)) return ok(instances(kind, params.get('groupKey') ?? '') ?? { groupKey: '', asOf: '', summary: { total: 0, onDemand: 0, spot: 0, unknown: 0 }, items: [] });
  const savings = /\/groups\/([^/]+)\/savings$/.exec(path);
  if (savings) return ok([{ month: '2026-12', status: 'OPEN', amount: usd(310), label: 'Accruing (not final)' }, { month: '2026-11', status: 'CLOSED', amount: usd(1190), label: 'Not invoiced' }]);
  const one = /\/groups\/([^/]+)$/.exec(path);
  if (one && one[1] !== 'potential') {
    const d = detail(kind, decodeURIComponent(one[1]));
    return d ? ok(d) : { status: 404, body: { code: 'NOT_FOUND' } };
  }
  if (/\/groups$/.test(path)) return ok(groupList(kind));
  if (/\/analytics\/insights$/.test(path)) return ok(insights(kind, from, to));
  if (/\/analytics\/events$/.test(path)) return ok(eventsPage(kind, params));
  if (/\/region-coverage$/.test(path)) return ok(regionCoverage(kind));
  if (/\/stack-capabilities$/.test(path)) {
    return ok({ applicable: true, templateVersion: '1.4', latestVersion: '1.4', updateRequired: false, missing: [], versionStatus: 'RECORDED' });
  }
  if (/\/savings\/summary$/.test(path)) return ok(demoLedgerSummary());
  if (/\/audit$/.test(path)) {
    const gid = params.get('groupId');
    return ok(gid ? audit(kind).filter(a => a.groupId === gid) : audit(kind));
  }
  if (/\/commitments\/coverage$/.test(path)) {
    return ok(kind === 'little' ? { collected_at: new Date().toISOString(), has_commitments: false, has_ri: false, has_sp: false } : demoCommitmentCoverage);
  }
  if (/\/commitments\/settings$/.test(path)) return ok(demoCommitmentSettings());
  if (/\/cost$/.test(path)) return ok(costView(kind));
  if (/\/analytics$/.test(path)) return ok(analytics(kind, from, to));
  return { status: 404, body: { code: 'NOT_FOUND', detail: 'Not in this fixture.' } };
}

export const fixtureAccounts = [{ id: 'fx-aws-001', dbId: 9001, name: 'Fixture account', provider: 'AWS', status: 'CONNECTED', access: 'read-write' }];

/** The group the drawer shots open for each state of interest (by id). */
export const DRAWER_GROUPS: Record<FixtureKind, { managed: string; paused: string | null; ineligible: string | null }> = {
  little: { managed: 'g-api', paused: null, ineligible: null },
  lots: { managed: 'g-api', paused: 'g-sf', ineligible: 'g-small' },
};
