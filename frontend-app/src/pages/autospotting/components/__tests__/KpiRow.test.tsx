import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import KpiRow from '../KpiRow';
import { summarizeSavings } from '../savingsPause';
import { row } from '../../__tests__/helpers';
import { costView, coveredFigure, periods, pricedFigure, unpricedFigure } from './costFixture';
const month = { monthName: 'December', day: 25 };
const active = (over: Record<string, unknown> = {}) => row({ state: 'ACTIVE', managed: true, ...over });
describe('KpiRow', () => {
  it('shows the five figures from the account data: saved this month against On-Demand, the forecast, Spot now, attention, interruptions', () => {
    const insights = { groups: [{ groupId: 'g-1', spotNow: 3, onDemandNow: 1 }] } as never;
    render(<KpiRow rows={[active()]} cost={costView()} month={month} insights={insights} interruptions7d={4} />);
    expect(within(screen.getByTestId('kpi-saved')).getByText('USD 21.60')).toBeInTheDocument();
    expect(screen.getByTestId('kpi-saved')).toHaveTextContent('vs USD 40.00 at On-Demand, 1 to 25 Dec');
    expect(within(screen.getByTestId('kpi-forecast')).getByText(/USD 820/)).toBeInTheDocument();
    expect(screen.getByTestId('kpi-spot')).toHaveTextContent('75%');
    expect(screen.getByTestId('kpi-spot')).toHaveTextContent('3 of 4 instances in managed groups');
    expect(screen.getByTestId('kpi-attention')).toHaveTextContent('0');
    expect(screen.getByTestId('kpi-interruptions')).toHaveTextContent('4');
  });
  it('PD-21: every money figure is an Estimate and the AWS bill is the final figure; the ledger is kept apart', () => {
    render(<KpiRow rows={[active()]} cost={costView()} month={month} accruingNotFinal={9.73} />);
    expect(screen.getAllByText('Estimate').length).toBeGreaterThanOrEqual(2);
    expect(screen.getByTestId('cost-explanation')).toHaveTextContent('Your AWS bill is the final figure.');
    expect(screen.getByTestId('kpi-ledger')).toHaveTextContent('USD 9.73');
    expect(screen.getByTestId('kpi-ledger')).toHaveTextContent('Accruing (not final)');
    expect(within(screen.getByTestId('kpi-saved')).queryByText(/9\.73/)).toBeNull();
  });
  it('says Not tracked, never 0, when there is no source: no live counts, interruptions not tracked', () => {
    render(<KpiRow rows={[active()]} cost={costView()} month={month} insights={null} interruptions7d={null} />);
    expect(screen.getByTestId('kpi-spot')).toHaveTextContent('Not tracked');
    expect(screen.getByTestId('kpi-interruptions')).toHaveTextContent('Not tracked');
  });
  it('says Not priced with the reason, never 0, when the month cannot be priced', () => {
    const v = costView();
    v.account.MONTH_TO_DATE = unpricedFigure('No Spot price for c5a.large in ap-south-1a');
    render(<KpiRow rows={[active()]} cost={v} month={month} />);
    expect(within(screen.getByTestId('kpi-saved')).getByText('Not priced')).toBeInTheDocument();
    expect(screen.getByText('No Spot price for c5a.large in ap-south-1a')).toBeInTheDocument();
  });
  it('shows the coverage of the estimate and the no-hours text instead of "No usage"', () => {
    const v = costView();
    v.account.MONTH_TO_DATE = coveredFigure('40.00', '18.40', '21.60', 54, 75, 100);
    const { rerender } = render(<KpiRow rows={[active()]} cost={v} month={month} />);
    expect(screen.getByTestId('coverage-note')).toHaveTextContent('Based on 75% of recorded hours');
    v.account.MONTH_TO_DATE = coveredFigure('0', '0', '0', null, null, 0, 'No instance-hours recorded yet');
    rerender(<KpiRow rows={[active()]} cost={v} month={month} />);
    expect(screen.getByText('No instance-hours recorded yet')).toBeInTheDocument();
  });
  it('F9: a group in fallback adds USD 0 to Saves per month and its forecast is shown apart, never in the total', () => {
    const rows = [row({ id: 'g-1', name: 'sl', state: 'FALLBACK', monthlySavings: 29.86 }), row({ id: 'g-2', name: 'sf', state: 'FALLBACK', monthlySavings: 29.86 })];
    expect(summarizeSavings(rows)).toEqual({ total: 0, unpriced: 0, paused: 2, expectedPaused: 59.72 });
    render(<KpiRow rows={rows} cost={costView()} month={month} />);
    expect(within(screen.getByTestId('kpi-forecast')).getByText(/USD 0\.00/)).toBeInTheDocument();
    expect(screen.queryByText('USD 59.72')).not.toBeInTheDocument();
    expect(screen.getByTestId('kpi-paused').querySelector('summary')).toHaveTextContent('2 groups paused or on fallback save USD 0 now · details');
    expect(screen.getByTestId('kpi-paused-detail')).toHaveTextContent(
      'Paused: 2 groups in fallback or reverted (sl, sf), saving USD 0 now. Saved this month counts only hours already run on Spot. Expected when back on Spot: USD 59.72/mo (not included).');
    expect(screen.getByTestId('kpi-attention')).toHaveTextContent('2');
    expect(screen.getByTestId('kpi-attention')).toHaveTextContent('sl, sf');
  });
  it('F9: names what the paused group saved earlier on Spot, from the same figure as the table row', () => {
    const v = costView();
    v.groups[0] = { ...v.groups[0], groupId: 'g-3', groupKey: 'eu-west-1/batch-asg', periods: periods(
      pricedFigure('3.00', '1.00', '2.00', 66), pricedFigure('80.00', '45.32', '34.68', 43), pricedFigure('80.00', '45.32', '34.68', 43)) };
    const rows = [row({ id: 'g-9', name: 'web-asg', state: 'ACTIVE', managed: true, monthlySavings: 10 }),
      row({ id: 'g-3', name: 'batch-asg', state: 'FALLBACK', managed: true, monthlySavings: 29.86 })];
    render(<KpiRow rows={rows} cost={v} month={month} />);
    expect(screen.getByTestId('kpi-paused-detail')).toHaveTextContent('Saved this month includes USD 34.68 they saved on Spot earlier.');
  });
  it('an unmanaged group is not in the total, the count or the attention list', () => {
    const rows = [
      active({ id: 'g-1', name: 'web-asg', monthlySavings: 10 }),
      row({ id: 'g-4', name: 'search-asg', state: 'UNMANAGED', managed: false, monthlySavings: 23.12 }),
    ];
    expect(summarizeSavings(rows)).toEqual({ total: 10, unpriced: 0, paused: 0, expectedPaused: null });
    expect(summarizeSavings([rows[1]])).toEqual({ total: null, unpriced: 0, paused: 0, expectedPaused: null });
    render(<KpiRow rows={rows} cost={costView()} month={month} />);
    expect(screen.getByTestId('kpi-groups')).toHaveTextContent('1 group');
    expect(within(screen.getByTestId('kpi-forecast')).getByText(/USD 10\.00/)).toBeInTheDocument();
    expect(screen.queryByText(/23\.12/)).toBeNull();
  });
  it('counts a group paused from fallback as USD 0 (F9)', () => {
    const rows = [row({ id: 'g-1', name: 'sf', state: 'PAUSED', managed: true, monthlySavings: 29.86, stateView: { state: 'PAUSED', configMode: 'MANAGED', inFallback: true, pausedFromState: 'FALLBACK', pauseReason: 'DRIFT', lastOperationId: null } })];
    expect(summarizeSavings(rows)).toEqual({ total: 0, unpriced: 0, paused: 1, expectedPaused: 29.86 });
  });
  it('leaves removed groups out, and says when Saved this month includes them', () => {
    const rows = [active({ id: 'g-1', monthlySavings: 10 }), row({ id: 'g-9', name: 'gone', state: 'GONE', managed: true, removedFromAws: true, monthlySavings: null })];
    expect(summarizeSavings(rows).total).toBe(10);
    const v = costView();
    v.groups = [{ groupId: 'g-9', groupKey: 'r/gone', periods: costView().account, removed: true } as never];
    render(<KpiRow rows={rows} cost={v} month={month} />);
    expect(screen.getByTestId('kpi-groups')).toHaveTextContent('1 group');
    expect(screen.getByTestId('removed-note')).toHaveTextContent('removed from AWS');
  });
  it('without a cost estimate (GCP) the forecast is the headline and the page says it is not what was saved', () => {
    render(<KpiRow rows={[active()]} cost={null} month={month} />);
    expect(screen.getByText(/Potential savings per month/)).toBeInTheDocument();
    expect(screen.getByTestId('kpi-saved')).toHaveTextContent('Not tracked');
    expect(screen.getByTestId('cost-explanation')).toHaveTextContent('It is not what you saved so far');
  });
  it('marks the figures (partial) when a region could not be read', () => {
    render(<KpiRow rows={[active()]} cost={costView()} month={month} partial />);
    expect(screen.getByTestId('kpi-groups')).toHaveTextContent('1 group (partial)');
  });
});
