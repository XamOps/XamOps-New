import { describe, it, expect, beforeEach } from 'vitest';
import { resolveDemoResponse } from './demoRouter';
import { DEMO_MODE_KEY, DEMO_ROLE_KEY } from './demoConfig';
import { demoRealizedRightsizing, demoReservationData } from './awsFinOpsMockData';
import { isActionableAwsRecommendation } from '../utils/awsRightsizingFilter';

// The AWS Waste Management, Rightsizing and Reservation pages' demo data, read through the router
// the way the pages read it. Several routes here depend on their order in the router (a prefix
// route further up would answer them with the wrong shape), so these go through resolveDemoResponse
// rather than the fixtures directly.

const read = async (url: string) => {
  const r = resolveDemoResponse(url);
  expect(r, `expected a demo response for ${url}`).not.toBeNull();
  expect(r!.ok, url).toBe(true);
  return JSON.parse(await r!.text());
};

const ACCOUNT = 'accountId=demo-aws-001';
const cents = (n: number) => Math.round(n * 100);

beforeEach(() => {
  sessionStorage.setItem(DEMO_MODE_KEY, 'true');
  sessionStorage.setItem(DEMO_ROLE_KEY, 'ROLE_XAMOPS');
});

describe('Waste Management', () => {
  it('lists billable, unpriced and free findings, each totalled the way the page totals it', async () => {
    const rows = await read(`/api/xamops/waste?accountIds=demo-aws-001&forceRefresh=false`);
    expect(rows.length).toBeGreaterThan(30);
    expect(new Set(rows.map((r: any) => r.resourceId)).size).toBe(rows.length);

    const free = rows.filter((r: any) => r.noCostImpact);
    const unpriced = rows.filter((r: any) => r.savingsUnknown);
    const billable = rows.filter((r: any) => !r.noCostImpact && !r.savingsUnknown);
    expect(free.length).toBeGreaterThan(0);
    expect(unpriced.length).toBeGreaterThan(0);
    // A placeholder zero is only ever on a row the KPI cards leave out of the total.
    for (const r of [...free, ...unpriced]) expect(r.monthlySavings, r.resourceId).toBe(0);
    for (const r of billable) expect(r.monthlySavings, r.resourceId).toBeGreaterThan(0);
  });

  it('answers the FinOps report the same rows', async () => {
    const waste = await read(`/api/xamops/waste?accountIds=demo-aws-001`);
    expect(await read(`/api/xamops/finops/wasted-resources?${ACCOUNT}`)).toEqual(waste);
  });
});

describe('Rightsizing', () => {
  it('AWS tab: every row survives the actionable filter and its saving is the cost difference', async () => {
    const rows = await read(`/api/xamops/rightsizing/recommendations?${ACCOUNT}&forceRefresh=false`);
    expect(rows.length).toBeGreaterThan(10);
    expect(new Set(rows.map((r: any) => r.resourceId)).size).toBe(rows.length);
    for (const r of rows) {
      expect(isActionableAwsRecommendation(r), r.resourceId).toBe(true);
      expect(cents(r.estimatedMonthlySavings), r.resourceId).toBe(cents(r.currentMonthlyCost - r.recommendedMonthlyCost));
      // Apply sends the region, and only EC2 rows offer Apply.
      if (r.service === 'EC2') expect(r.region, r.resourceId).toBeTruthy();
    }
    expect(new Set(rows.map((r: any) => r.service))).toEqual(new Set(['EC2', 'EBS', 'Lambda']));
  });

  it('realized savings reach the panel as a summary, not the recommendations array', async () => {
    const summary = await read(`/api/xamops/rightsizing/realized?${ACCOUNT}`);
    expect(Array.isArray(summary)).toBe(false);
    expect(summary.month).toMatch(/^\d{4}-\d{2}$/);
    expect(Array.isArray(summary.items)).toBe(true);
  });

  it('realized savings count only what was detected this month, and reset on the 1st', () => {
    const mid = demoRealizedRightsizing(new Date('2026-12-17T10:00:00Z'));
    expect(mid.month).toBe('2026-12');
    expect(mid.items.length).toBe(4);
    expect(cents(mid.totalMonthlySavings)).toBe(cents(mid.items.reduce((s, i) => s + i.monthlySavings, 0)));

    const early = demoRealizedRightsizing(new Date('2027-01-03T10:00:00Z'));
    expect(early.month).toBe('2027-01');
    expect(early.items.length).toBe(1);
    for (const item of early.items) expect(item.detectedAt >= '2027-01-01').toBe(true);
  });

  it('Cost Optimization Hub reports enabled, despite the legacy /api/xamops/cost route', async () => {
    expect(await read(`/api/xamops/cost-optimization-hub/status?${ACCOUNT}`)).toEqual({ enabled: true });
  });

  it('Cost Optimization Hub lists savings-descending and every row opens its detail', async () => {
    const recs = await read(`/api/xamops/cost-optimization-hub/recommendations?${ACCOUNT}`);
    expect(recs.length).toBeGreaterThan(10);
    const savings = recs.map((r: any) => r.estimatedMonthlySavings);
    expect(savings).toEqual([...savings].sort((a: number, b: number) => b - a));

    for (const rec of recs) {
      // The page encodes the id; these are base64, so '=' and '/' must survive the round trip.
      const detail = await read(
        `/api/xamops/cost-optimization-hub/recommendations/${encodeURIComponent(rec.recommendationId)}?${ACCOUNT}`,
      );
      expect(detail.recommendationId).toBe(rec.recommendationId);
      expect(detail.estimatedMonthlySavings).toBe(rec.estimatedMonthlySavings);
      expect(Object.keys(detail.recommendedResourceDetails).length + Object.keys(detail.currentResourceDetails).length,
        rec.recommendationId).toBeGreaterThan(0);
      expect(cents(rec.estimatedSavingsPercentage)).toBe(cents((rec.estimatedMonthlySavings / rec.estimatedMonthlyCost) * 100));
    }
  });

  it('an unknown Hub recommendation is a 404, not an empty detail', () => {
    const r = resolveDemoResponse(`/api/xamops/cost-optimization-hub/recommendations/bm9wZQ%3D%3D?${ACCOUNT}`);
    expect(r?.status).toBe(404);
  });
});

describe('Reservations', () => {
  const ri = (q: string) => read(`/api/xamops/reservations/recommendations?${ACCOUNT}&${q}&forceRefresh=false`);
  const sp = (q: string) => read(`/api/xamops/reservations/sp-recommendations?${ACCOUNT}&${q}&forceRefresh=false`);
  const savingsByKey = (rows: any[]) => new Map(rows.map((r) => [`${r.instanceFamily}-${r.region}`, Number(r.monthlySavings)]));

  it('inventory: every reservation is still running and some expire within 60 days', () => {
    const now = new Date('2026-12-17T10:00:00Z');
    const data = demoReservationData(now);
    const soon = now.getTime() + 60 * 86_400_000;
    const ends = [...data.inventory, ...data.savingsPlans].map((x) => Date.parse(x.end));
    for (const end of ends) expect(end).toBeGreaterThan(now.getTime());
    expect(data.inventory.some((r) => Date.parse(r.end) < soon)).toBe(true);
    expect(data.savingsPlans.some((p) => Date.parse(p.end) < soon)).toBe(true);
    expect(new Set(data.inventory.map((r) => r.reservationId)).size).toBe(data.inventory.length);
  });

  it('inventory: the trend covers the six months ending this one, across a year boundary', () => {
    expect(demoReservationData(new Date('2026-12-17T10:00:00Z')).historicalData.labels)
      .toEqual(['Jul 2026', 'Aug 2026', 'Sep 2026', 'Oct 2026', 'Nov 2026', 'Dec 2026']);
    expect(demoReservationData(new Date('2027-01-05T10:00:00Z')).historicalData.labels)
      .toEqual(['Aug 2026', 'Sep 2026', 'Oct 2026', 'Nov 2026', 'Dec 2026', 'Jan 2027']);
  });

  it('RI recommendations follow the filters the table sends', async () => {
    const base = 'paymentOption=NO_UPFRONT&lookback=THIRTY_DAYS&offeringClass=STANDARD';
    const oneYear = await ri(`term=ONE_YEAR&${base}`);
    // The table keys rows on family and region.
    expect(new Set(oneYear.map((r: any) => `${r.instanceFamily}-${r.region}`)).size).toBe(oneYear.length);
    for (const r of oneYear) {
      expect(r.term).toBe('ONE_YEAR');
      expect(cents(Number(r.estimatedMonthlyCost))).toBe(cents(Number(r.onDemandCost) - Number(r.monthlySavings)));
    }

    // RDS sells no 3-year No Upfront reservation, so only those rows drop out.
    const threeYear = await ri(`term=THREE_YEARS&${base}`);
    expect(threeYear.some((r: any) => r.instanceFamily.startsWith('db.'))).toBe(false);
    expect(oneYear.some((r: any) => r.instanceFamily.startsWith('db.'))).toBe(true);
    const one = savingsByKey(oneYear);
    for (const [key, saving] of savingsByKey(threeYear)) expect(saving, key).toBeGreaterThan(one.get(key)!);

    const allUpfront = savingsByKey(await ri('term=ONE_YEAR&paymentOption=ALL_UPFRONT&lookback=THIRTY_DAYS&offeringClass=STANDARD'));
    for (const [key, saving] of one) expect(allUpfront.get(key)!, key).toBeGreaterThan(saving);

    // Offering class applies to EC2 only.
    const convertible = await ri('term=ONE_YEAR&paymentOption=NO_UPFRONT&lookback=THIRTY_DAYS&offeringClass=CONVERTIBLE');
    for (const r of convertible) {
      const standard = one.get(`${r.instanceFamily}-${r.region}`)!;
      if (r.platform === 'Linux/UNIX' || r.platform === 'Windows') expect(Number(r.monthlySavings)).toBeLessThan(standard);
      else expect(Number(r.monthlySavings)).toBe(standard);
    }
  });

  it('Savings Plans recommendations answer only the plan type asked for', async () => {
    const q = 'term=ONE_YEAR&paymentOption=NO_UPFRONT&lookback=THIRTY_DAYS';
    const compute = await sp(`spType=COMPUTE_SP&${q}`);
    const ec2 = await sp(`spType=EC2_INSTANCE_SP&${q}`);
    const sageMaker = await sp(`spType=SAGEMAKER_SP&${q}`);

    for (const [type, rows] of [['COMPUTE_SP', compute], ['EC2_INSTANCE_SP', ec2], ['SAGEMAKER_SP', sageMaker]] as const) {
      expect(rows.length, type).toBeGreaterThan(0);
      for (const r of rows) expect(r.savingsPlanType).toBe(type);
    }
    for (const r of [...compute, ...sageMaker]) expect([r.region, r.instanceFamily]).toEqual([null, null]);
    for (const r of ec2) expect(r.region && r.instanceFamily).toBeTruthy();

    const threeYear = await sp('spType=COMPUTE_SP&term=THREE_YEARS&paymentOption=NO_UPFRONT&lookback=THIRTY_DAYS');
    expect(Number(threeYear[0].estimatedMonthlySavings)).toBeGreaterThan(Number(compute[0].estimatedMonthlySavings));
  });
});
