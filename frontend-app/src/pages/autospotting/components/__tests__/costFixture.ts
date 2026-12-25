import type { CostFigure, CostPeriod, CostView } from '../../../../api/autospottingApi';

const money = (amount: string) => ({ amount, currency: 'USD' });

export const pricedFigure = (od: string, pay: string, saved: string, pct: number | null, reason: string | null = null): CostFigure => ({
  status: 'PRICED',
  basis: 'ESTIMATE',
  reason,
  onDemandCost: money(od),
  youPay: money(pay),
  saved: money(saved),
  savedPercent: pct,
  asOf: '2026-12-23T12:00:00Z',
});

/** A priced figure carrying how much of the recorded hours it covers. */
export const coveredFigure = (
  od: string, pay: string, saved: string, pct: number | null, coverage: number | null, totalHours: number,
  reason: string | null = null,
): CostFigure => ({
  ...pricedFigure(od, pay, saved, pct, reason),
  coveragePercent: coverage,
  pricedHours: coverage === null ? 0 : (totalHours * coverage) / 100,
  totalHours,
});
export const unpricedFigure = (reason: string): CostFigure => ({
  status: 'NOT_PRICED',
  basis: 'ESTIMATE',
  reason,
  onDemandCost: null,
  youPay: null,
  saved: null,
  savedPercent: null,
  asOf: '2026-12-23T12:00:00Z',
});

export const periods = (today: CostFigure, mtd: CostFigure, projected: CostFigure): Record<CostPeriod, CostFigure> => ({
  TODAY: today,
  MONTH_TO_DATE: mtd,
  PROJECTED_MONTH: projected,
});

/** Group g-1 priced (MTD 40 on On-Demand, 18.40 paid, 21.60 saved); group g-2 not priced. */
export const costView = (): CostView => ({
  currency: 'USD',
  basis: 'ESTIMATE',
  asOf: '2026-12-23T12:00:00Z',
  account: periods(
    pricedFigure('1.60', '0.88', '0.72', 45),
    pricedFigure('40.00', '18.40', '21.60', 54, '1 group not priced and left out'),
    pricedFigure('244.00', '100.00', '144.00', 59),
  ),
  groups: [
    {
      groupId: 'g-1',
      groupKey: 'us-east-1/web-asg',
      periods: periods(
        pricedFigure('1.60', '0.88', '0.72', 45),
        pricedFigure('40.00', '18.40', '21.60', 54),
        pricedFigure('244.00', '100.00', '144.00', 59),
      ),
    },
    {
      groupId: 'g-2',
      groupKey: 'us-east-1/api-asg',
      periods: periods(
        unpricedFigure('No Spot price for c5a.large in ap-south-1a'),
        unpricedFigure('No Spot price for c5a.large in ap-south-1a'),
        unpricedFigure('No Spot price for c5a.large in ap-south-1a'),
      ),
    },
  ],
  unpricedGroups: [{ groupId: 'g-2', groupKey: 'us-east-1/api-asg', reason: 'No Spot price for c5a.large in ap-south-1a' }],
  ledger: { enabled: false, mtd: null, label: null, reason: 'Ledger is off in this environment' },
});
