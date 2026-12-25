import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import CostFigures, { COST_EXPLANATION } from '../CostFigures';
import { MONEY_LABELS } from '../MoneyLabel';
import { costView, coveredFigure, periods, pricedFigure, unpricedFigure } from './costFixture';

describe('CostFigures', () => {
  it('shows the three labelled numbers for the month so far with the Estimate label and the explanation', () => {
    render(<CostFigures periods={costView().groups[0].periods} />);
    expect(screen.getByText("What you'd pay on On-Demand")).toBeInTheDocument();
    expect(screen.getByText('What you pay now')).toBeInTheDocument();
    expect(screen.getByText('You save')).toBeInTheDocument();
    expect(screen.getByText('USD 40.00')).toBeInTheDocument();
    expect(screen.getByText('USD 18.40')).toBeInTheDocument();
    expect(screen.getByText('USD 21.60')).toBeInTheDocument();
    expect(screen.getByText('54.0% less than On-Demand')).toBeInTheDocument();
    expect(screen.getAllByText('Estimate')).toHaveLength(3);
    expect(screen.getByText(COST_EXPLANATION)).toBeInTheDocument();
    expect(screen.getByTestId('cost-figures')).toHaveAttribute('title', expect.stringContaining('On-Demand'));
  });

  it('uses only the five existing money labels', () => {
    expect(MONEY_LABELS).toHaveLength(5);
  });

  it('switches between today, this month so far and the projected month', async () => {
    render(<CostFigures periods={costView().groups[0].periods} />);
    await userEvent.click(screen.getByRole('button', { name: 'Today' }));
    expect(screen.getByText('USD 1.60')).toBeInTheDocument();
    expect(screen.getByText('USD 0.72')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Projected month' }));
    expect(screen.getByText('USD 100')).toBeInTheDocument();
    expect(screen.getByText('USD 144')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Projected month' })).toHaveAttribute('aria-pressed', 'true');
  });

  it('shows Not priced with the reason, never 0, when a price is unknown', () => {
    render(<CostFigures periods={costView().groups[1].periods} />);
    expect(screen.getAllByText('Not priced')).toHaveLength(3);
    expect(screen.getByText('No Spot price for c5a.large in ap-south-1a')).toBeInTheDocument();
    expect(screen.queryByText(/USD 0/)).not.toBeInTheDocument();
    expect(screen.queryByText('Estimate')).not.toBeInTheDocument();
  });

  it('says so when the figures could not be loaded', () => {
    render(<CostFigures periods={undefined} />);
    expect(screen.getByText(/Not priced/)).toBeInTheDocument();
  });

  it('shows the ledger figure only when the writer is on, with its own label', () => {
    const p = periods(pricedFigure('1', '1', '0', 0), pricedFigure('1', '1', '0', 0), pricedFigure('1', '1', '0', 0));
    const { rerender } = render(
      <CostFigures periods={p} ledger={{ enabled: false, mtd: null, label: null, reason: 'Ledger is off in this environment' }} />,
    );
    expect(screen.queryByTestId('cost-ledger')).not.toBeInTheDocument();
    rerender(
      <CostFigures
        periods={p}
        ledger={{ enabled: true, mtd: { amount: '9.73', currency: 'USD' }, label: 'Accruing (not final)', reason: null }}
      />,
    );
    expect(screen.getByTestId('cost-ledger')).toHaveTextContent('USD 9.73');
    expect(screen.getByText('Accruing (not final)')).toBeInTheDocument();
  });

  it('notes how many groups were left out of an account figure', () => {
    render(<CostFigures periods={costView().account} />);
    expect(screen.getByText('1 group not priced and left out')).toBeInTheDocument();
  });

  it('keeps a not-priced reason visible', () => {
    render(<CostFigures periods={periods(unpricedFigure('Platform unknown'), unpricedFigure('Platform unknown'), unpricedFigure('Platform unknown'))} />);
    expect(screen.getByText('Platform unknown')).toBeInTheDocument();
  });
  it('F9: names the paused groups and says they save USD 0 now', () => {
    render(<CostFigures periods={costView().account} paused={['ap-south-1/sl']} />);
    expect(screen.getByTestId('paused-savings')).toHaveTextContent('Paused: in fallback or reverted: ap-south-1/sl. This group saves USD 0 now');
  });
  it('shows the estimate label with the share of recorded hours it is based on', () => {
    const p = periods(pricedFigure('1', '1', '0', 0), coveredFigure('40.00', '18.40', '21.60', 54, 75, 100), pricedFigure('1', '1', '0', 0));
    render(<CostFigures periods={p} />);
    expect(screen.getAllByText('Estimate').length).toBeGreaterThan(0);
    expect(screen.getByTestId('coverage-note')).toHaveTextContent('Based on 75% of recorded hours');
  });
  it('says no instance-hours were recorded yet, not "No usage in this period", for a priced zero', () => {
    const p = periods(pricedFigure('1', '1', '0', 0), coveredFigure('0', '0', '0', null, null, 0, 'No instance-hours recorded yet'), pricedFigure('1', '1', '0', 0));
    render(<CostFigures periods={p} />);
    expect(screen.getByText('No instance-hours recorded yet')).toBeInTheDocument();
    expect(screen.queryByText('No usage in this period')).not.toBeInTheDocument();
  });
  it('keeps "No usage in this period" for hours that ran but saved nothing to compare', () => {
    const p = periods(pricedFigure('1', '1', '0', 0), pricedFigure('0', '0', '0', null), pricedFigure('1', '1', '0', 0));
    render(<CostFigures periods={p} />);
    expect(screen.getByText('No usage in this period')).toBeInTheDocument();
  });
});
