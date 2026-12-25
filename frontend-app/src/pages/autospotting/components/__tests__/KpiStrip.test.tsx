import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import KpiStrip, { summarizeSavings } from '../KpiStrip';
import { row } from '../../__tests__/helpers';
import { costView, coveredFigure, periods, pricedFigure, unpricedFigure } from './costFixture';

describe('KpiStrip savings summary', () => {
  it('is one summary: what you save, what you pay against On-Demand, a forecast and the ledger', () => {
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} accruingNotFinal={null} cost={{ data: costView() }} />);
    expect(screen.getByText('What you save')).toBeInTheDocument();
    expect(screen.getByText('USD 21.60')).toBeInTheDocument();
    expect(screen.getByText('54.0% less than On-Demand')).toBeInTheDocument();
    expect(screen.getByText('USD 18.40')).toBeInTheDocument();
    expect(screen.getByText('USD 40.00')).toBeInTheDocument();
    expect(screen.getByText(/Forecast for the groups listed/)).toBeInTheDocument();
    expect(screen.queryByTestId('kpi-ledger')).not.toBeInTheDocument();
    expect(screen.queryByText(/Not tracked/)).not.toBeInTheDocument();
    expect(screen.queryByText('Accruing MTD (not final)')).not.toBeInTheDocument();
    expect(screen.getByRole('img', { name: /You pay USD 18\.40 of USD 40\.00 On-Demand/ })).toBeInTheDocument();
  });
  it('switches the period', async () => {
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} cost={{ data: costView() }} />);
    await userEvent.click(screen.getByRole('button', { name: 'Today' }));
    expect(screen.getByRole('button', { name: 'Today' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText('USD 0.72')).toBeInTheDocument();
  });
  it('says Not priced with the reason, never 0, when the account cannot be priced', () => {
    const v = costView();
    v.account.MONTH_TO_DATE = unpricedFigure('No Spot price for c5a.large in ap-south-1a');
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} cost={{ data: v }} />);
    expect(screen.getAllByText('Not priced').length).toBeGreaterThan(0);
    expect(screen.getByText('No Spot price for c5a.large in ap-south-1a')).toBeInTheDocument();
  });
  it('counts unpriced groups apart', () => {
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, }), row({ state: 'ACTIVE', managed: true, id: 'g-2', savingsUnknown: true, monthlySavings: null })]} partial={false} cost={{ data: costView() }} />);
    expect(screen.getByTestId('kpi-unpriced')).toHaveTextContent('Not priced1 group');
  });
  it('labels the forecast as potential savings when there is no cost estimate (GCP)', () => {
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} />);
    expect(screen.getByText('Potential monthly savings')).toBeInTheDocument();
    expect(screen.queryByTestId('cost-figures')).not.toBeInTheDocument();
    expect(screen.getByText(/It is not what you saved so far/)).toBeInTheDocument();
  });
  it('shows the ledger figure beside its own label when it is tracked', () => {
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} accruingNotFinal={9.73} cost={{ data: costView() }} />);
    expect(screen.getByTestId('kpi-ledger')).toHaveTextContent('USD 9.73');
    expect(screen.getByTestId('kpi-ledger')).toHaveTextContent('Accruing (not final)');
  });
  it('labels every money figure an Estimate (PD-21) and keeps the AWS bill as the final figure', () => {
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} cost={{ data: costView() }} />);
    expect(screen.getAllByText('Estimate').length).toBeGreaterThan(0);
    expect(screen.getByTestId('cost-explanation')).toHaveTextContent('Your AWS bill is the final figure.');
  });
  it('F9: counts a group in fallback as USD 0 and shows its forecast apart, never in the total', () => {
    const rows = [
      row({ id: 'g-1', name: 'sl', state: 'FALLBACK', monthlySavings: 29.86 }),
      row({ id: 'g-2', name: 'sf', state: 'FALLBACK', monthlySavings: 29.86 }),
    ];
    expect(summarizeSavings(rows)).toEqual({ total: 0, unpriced: 0, paused: 2, expectedPaused: 59.72 });
    render(<KpiStrip rows={rows} partial={false} cost={{ data: costView() }} />);
    expect(screen.getByText('USD 0.00/mo')).toBeInTheDocument();
    expect(screen.queryByText('USD 59.72')).not.toBeInTheDocument();
    expect(screen.getByTestId('kpi-paused')).toHaveTextContent(
      'Paused: 2 groups in fallback or reverted (sl, sf), saving USD 0 now. What you save counts only hours already run on Spot. Expected when back on Spot: USD 59.72/mo (not included).');
  });
  it('F9: adds only the groups on Spot; a reverted group adds 0', () => {
    const rows = [row({ id: 'g-1', state: 'ACTIVE', monthlySavings: 10 }), row({ id: 'g-2', state: 'REVERTED', monthlySavings: 5 })];
    expect(summarizeSavings(rows)).toEqual({ total: 10, unpriced: 0, paused: 1, expectedPaused: 5 });
  });
  it('#1: says what the paused group saved earlier on Spot is included, with the same figure as the table row', () => {
    const v = costView();
    v.groups[0] = { ...v.groups[0], groupId: 'g-3', groupKey: 'eu-west-1/batch-asg', periods: periods(
      pricedFigure('3.00', '1.00', '2.00', 66), pricedFigure('80.00', '45.32', '34.68', 43), pricedFigure('80.00', '45.32', '34.68', 43)) };
    const rows = [row({ id: 'g-9', name: 'web-asg', state: 'ACTIVE', managed: true, monthlySavings: 10 }),
      row({ id: 'g-3', name: 'batch-asg', state: 'FALLBACK', managed: true, monthlySavings: 29.86 })];
    render(<KpiStrip rows={rows} partial={false} cost={{ data: v }} />);
    const note = screen.getByTestId('kpi-paused');
    expect(note).toHaveTextContent('batch-asg), saving USD 0 now.');
    expect(note).toHaveTextContent('What you save includes USD 34.68 they saved on Spot earlier in this period.');
    expect(note).toHaveTextContent('The forecast counts them as USD 0. Expected when back on Spot: USD 29.86/mo (not included).');
    expect(note).not.toHaveTextContent('counted as USD 0.');
  });
  it('#1: follows the period when it names what the paused group saved', async () => {
    const v = costView();
    v.groups[0] = { ...v.groups[0], groupId: 'g-3', periods: periods(
      pricedFigure('3.00', '1.00', '2.00', 66), pricedFigure('80.00', '45.32', '34.68', 43), pricedFigure('80.00', '45.32', '34.68', 43)) };
    render(<KpiStrip rows={[row({ id: 'g-3', name: 'batch-asg', state: 'FALLBACK', managed: true, monthlySavings: 5 })]} partial={false} cost={{ data: v }} />);
    await userEvent.click(screen.getByRole('button', { name: 'Today' }));
    expect(screen.getByTestId('kpi-paused')).toHaveTextContent('includes USD 2.00 they saved on Spot');
  });
  it('#2: a group that is not managed is not in the total or the group count', () => {
    const rows = [
      row({ id: 'g-1', name: 'web-asg', state: 'ACTIVE', managed: true, monthlySavings: 10 }),
      row({ id: 'g-4', name: 'search-asg', state: 'UNMANAGED', managed: false, monthlySavings: 23.12 }),
    ];
    expect(summarizeSavings(rows)).toEqual({ total: 10, unpriced: 0, paused: 0, expectedPaused: null });
    expect(summarizeSavings([rows[1]])).toEqual({ total: null, unpriced: 0, paused: 0, expectedPaused: null });
    render(<KpiStrip rows={rows} partial={false} cost={{ data: costView() }} />);
    expect(screen.getByText('1 group')).toBeInTheDocument();
    expect(screen.queryByText('2 groups')).not.toBeInTheDocument();
    expect(screen.getByText('USD 10.00/mo')).toBeInTheDocument();
  });
  it('#4: one period toggle in the summary, driven from outside so the table can follow it', async () => {
    const seen: string[] = [];
    const { rerender } = render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} cost={{ data: costView() }} period="MONTH_TO_DATE" onPeriodChange={p => seen.push(p)} />);
    await userEvent.click(screen.getByRole('button', { name: 'Today' }));
    expect(seen).toEqual(['TODAY']);
    expect(screen.getByRole('button', { name: 'This month so far' })).toHaveAttribute('aria-pressed', 'true');
    rerender(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true, })]} partial={false} cost={{ data: costView() }} period="TODAY" onPeriodChange={p => seen.push(p)} />);
    expect(screen.getByRole('button', { name: 'Today' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText('USD 0.72')).toBeInTheDocument();
  });
  it('shows the coverage of the estimate and the no-hours text instead of "No usage"', () => {
    const v = costView();
    v.account.MONTH_TO_DATE = coveredFigure('40.00', '18.40', '21.60', 54, 75, 100);
    const { rerender } = render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true })]} partial={false} cost={{ data: v }} />);
    expect(screen.getByTestId('coverage-note')).toHaveTextContent('Based on 75% of recorded hours');
    v.account.MONTH_TO_DATE = coveredFigure('0', '0', '0', null, null, 0, 'No instance-hours recorded yet');
    rerender(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true })]} partial={false} cost={{ data: v }} />);
    expect(screen.getByText('No instance-hours recorded yet')).toBeInTheDocument();
    expect(screen.queryByText('No usage in this period')).not.toBeInTheDocument();
  });
  it('leaves removed groups out of the count and the totals', () => {
    const rows = [
      row({ id: 'g-1', name: 'live', state: 'ACTIVE', managed: true, monthlySavings: 10 }),
      row({ id: 'g-9', name: 'gone', state: 'GONE', managed: true, removedFromAws: true, monthlySavings: null }),
    ];
    expect(summarizeSavings(rows).total).toBe(10);
    render(<KpiStrip rows={rows} partial={false} />);
    expect(screen.getByText('1 group')).toBeInTheDocument();
  });
  it('says so when the saved figure includes groups removed from AWS', () => {
    const v = costView();
    v.groups = [{ groupId: 'g-9', groupKey: 'r/gone', periods: costView().account, removed: true } as any];
    render(<KpiStrip rows={[row({ state: 'ACTIVE', managed: true })]} partial={false} cost={{ data: v }} />);
    expect(screen.getByTestId('removed-note')).toHaveTextContent('removed from AWS');
  });
  it('F9: a group paused from fallback saves USD 0 and is left out of the total', () => {
    const rows = [
      row({ id: 'g-1', name: 'sf', state: 'PAUSED', managed: true, monthlySavings: 29.86, stateView: { state: 'PAUSED', configMode: 'MANAGED', inFallback: true, pausedFromState: 'FALLBACK', pauseReason: 'DRIFT', lastOperationId: null } }),
    ];
    expect(summarizeSavings(rows)).toEqual({ total: 0, unpriced: 0, paused: 1, expectedPaused: 29.86 });
  });
});
