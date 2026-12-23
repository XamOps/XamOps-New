import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import KpiStrip, { summarizeSavings } from '../KpiStrip';
import { row } from '../../__tests__/helpers';
import { costView } from './costFixture';

describe('KpiStrip cost row', () => {
  it('keeps the three KPIs and adds the account cost figures', () => {
    render(<KpiStrip rows={[row()]} partial={false} accruingNotFinal={null} cost={{ data: costView() }} />);
    expect(screen.getByText('Accruing MTD (not final)')).toBeInTheDocument();
    expect(screen.getByText('Not tracked')).toBeInTheDocument();
    expect(screen.getByText(/Potential monthly savings/)).toBeInTheDocument();
    expect(screen.getByText("What you'd pay on On-Demand")).toBeInTheDocument();
    expect(screen.getByText('USD 40.00')).toBeInTheDocument();
    expect(screen.getByText('USD 21.60')).toBeInTheDocument();
    expect(screen.queryByTestId('cost-ledger')).not.toBeInTheDocument();
  });

  it('labels the forecast as potential savings and points to the measured figures', () => {
    render(<KpiStrip rows={[row()]} partial={false} accruingNotFinal={null} />);
    expect(screen.getByText('Potential monthly savings')).toBeInTheDocument();
    expect(screen.getByText(/Forecast for the groups listed\. Measured savings are in the cost card below and on the Analytics tab\./)).toBeInTheDocument();
    expect(screen.queryByText(/Est\. monthly savings/)).not.toBeInTheDocument();
  });
  it('has no cost row without cost data (GCP)', () => {
    render(<KpiStrip rows={[row()]} partial={false} />);
    expect(screen.queryByTestId('cost-figures')).not.toBeInTheDocument();
  });

  it('shows the ledger line beside its own label when the writer is on', () => {
    const v = costView();
    v.ledger = { enabled: true, mtd: { amount: '9.73', currency: 'USD' }, label: 'Accruing (not final)', reason: null };
    render(<KpiStrip rows={[row()]} partial={false} accruingNotFinal={9.73} cost={{ data: v }} />);
    expect(screen.getByTestId('cost-ledger')).toHaveTextContent('USD 9.73');
  });
  it('F9: counts a group in fallback as USD 0 and shows its forecast apart, never in the total', () => {
    const rows = [
      row({ id: 'g-1', name: 'sl', state: 'FALLBACK', monthlySavings: 29.86 }),
      row({ id: 'g-2', name: 'sf', state: 'FALLBACK', monthlySavings: 29.86 }),
    ];
    expect(summarizeSavings(rows)).toEqual({ total: 0, unpriced: 0, paused: 2, expectedPaused: 59.72 });
    render(<KpiStrip rows={rows} partial={false} cost={{ data: costView() }} />);
    expect(screen.getByText('USD 0.00')).toBeInTheDocument();
    expect(screen.queryByText('USD 59.72')).not.toBeInTheDocument();
    expect(screen.getByTestId('kpi-paused')).toHaveTextContent(
      'Paused: 2 groups in fallback or reverted, counted as USD 0. Expected when back on Spot: USD 59.72/mo (not included).');
    expect(screen.getByTestId('paused-savings')).toHaveTextContent(/Paused: in fallback or reverted: sl, sf\. These groups save USD 0 now/);
  });
  it('F9: adds only the groups on Spot; a reverted group adds 0', () => {
    const rows = [row({ id: 'g-1', state: 'ACTIVE', monthlySavings: 10 }), row({ id: 'g-2', state: 'REVERTED', monthlySavings: 5 })];
    expect(summarizeSavings(rows)).toEqual({ total: 10, unpriced: 0, paused: 1, expectedPaused: 5 });
  });
});
