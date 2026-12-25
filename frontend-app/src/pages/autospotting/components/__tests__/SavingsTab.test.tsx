import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen } from '@testing-library/react';
import { installFetch, renderWithProviders, row } from '../../__tests__/helpers';
import SavingsTab from '../SavingsTab';
import { costView, coveredFigure } from './costFixture';

afterEach(() => vi.unstubAllGlobals());

describe('SavingsTab cost block', () => {
  it("shows the group's own cost figures from the cost estimate", async () => {
    installFetch([
      { match: /\/accounts\/7\/cost$/, responses: [{ body: costView() }] },
      { match: /\/accounts\/7\/groups\/g-1\/savings$/, responses: [{ body: [] }] },
    ]);
    renderWithProviders(<SavingsTab row={row({ id: 'g-1', state: 'ACTIVE' })} accountId={7} />);
    expect(await screen.findByText('USD 40.00')).toBeInTheDocument();
    expect(screen.getByText('USD 21.60')).toBeInTheDocument();
    expect(screen.getByText('Your cost and savings')).toBeInTheDocument();
  });

  it('shows Not priced and the reason for a group with an unknown price', async () => {
    installFetch([
      { match: /\/accounts\/7\/cost$/, responses: [{ body: costView() }] },
      { match: /\/accounts\/7\/groups\/g-2\/savings$/, responses: [{ body: [] }] },
    ]);
    renderWithProviders(<SavingsTab row={row({ id: 'g-2', state: 'ACTIVE' })} accountId={7} />);
    expect(await screen.findByText('No Spot price for c5a.large in ap-south-1a')).toBeInTheDocument();
  });

  it('has no cost block for a Google Cloud group', () => {
    installFetch([{ match: /\/savings$/, responses: [{ body: [] }] }]);
    renderWithProviders(<SavingsTab row={row({ provider: 'GCP' })} accountId={7} />);
    expect(screen.queryByTestId('cost-figures')).not.toBeInTheDocument();
  });
  it('shows the estimate with the share of recorded hours it covers, and the not-priced reason', async () => {
    const v = costView();
    v.groups[0].periods.MONTH_TO_DATE = coveredFigure('40.00', '18.40', '21.60', 54, 75, 100, '2 instances with no recorded type, left out of the estimate');
    installFetch([
      { match: /\/accounts\/7\/cost$/, responses: [{ body: v }] },
      { match: /\/accounts\/7\/groups\/g-1\/savings$/, responses: [{ body: [] }] },
    ]);
    renderWithProviders(<SavingsTab row={row({ id: 'g-1', state: 'ACTIVE' })} accountId={7} />);
    expect(await screen.findByTestId('coverage-note')).toHaveTextContent('Based on 75% of recorded hours');
    expect(screen.getAllByText('Estimate').length).toBeGreaterThan(0);
    expect(screen.getByText(/2 instances with no recorded type/)).toBeInTheDocument();
  });
});
