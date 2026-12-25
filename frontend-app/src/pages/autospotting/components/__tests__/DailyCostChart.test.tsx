import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import DailyCostChart from '../DailyCostChart';
const m = (a: string) => ({ amount: a, currency: 'USD' });
const cost = (days: Array<[string, string, string]>) => ({
  status: 'PRICED' as const, basis: 'ESTIMATE' as const, reason: null, onDemandCost: m('10'), youPay: m('5'), saved: m('5'), savedPercent: 50,
  coveragePercent: 98,
  days: days.map(([day, od, pay]) => ({ day, onDemandCost: m(od), youPay: m(pay), saved: m('0') })),
});
describe('DailyCostChart', () => {
  it('draws a pair of bars per day from the cost days, with the coverage in the caption', () => {
    const { container } = render(<DailyCostChart title="Daily cost, December" cost={cost([['2026-12-01', '4', '2'], ['2026-12-02', '5', '3']])} days={[]} />);
    expect(screen.getByRole('img', { name: /Daily cost, December/ })).toBeInTheDocument();
    expect(container.querySelectorAll('rect[fill="#CBD5E1"]')).toHaveLength(2);
    expect(container.querySelectorAll('rect[fill="#4F46E5"]')).toHaveLength(2);
    expect(screen.getByText(/98% of recorded hours priced/)).toBeInTheDocument();
    expect(screen.getByText(/Your AWS bill is final/)).toBeInTheDocument();
  });
  it('shades only the days that ran on fallback', () => {
    render(<DailyCostChart title="t" cost={cost([['2026-12-01', '4', '2'], ['2026-12-02', '5', '3']])} days={[{ day: '2026-12-02', spot: 1, onDemand: 1, interruptions: 0, rebalance: 0, fallbackHours: 2 }, { day: '2026-12-01', spot: 1, onDemand: 1, interruptions: 0, rebalance: 0, fallbackHours: 0 }]} />);
    expect(screen.getAllByTestId('fallback-day')).toHaveLength(1);
  });
  it('says why there is no chart instead of drawing zeros', () => {
    const { rerender } = render(<DailyCostChart title="t" cost={{ ...cost([]), status: 'NOT_PRICED', reason: 'No Spot price for c5a.large' }} days={[]} />);
    expect(screen.getByText('No Spot price for c5a.large')).toBeInTheDocument();
    rerender(<DailyCostChart title="t" cost={cost([])} days={[]} />);
    expect(screen.getByText('No instance-hours recorded in this range yet.')).toBeInTheDocument();
  });
});
