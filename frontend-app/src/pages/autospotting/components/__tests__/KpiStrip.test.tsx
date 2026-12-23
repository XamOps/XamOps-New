import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import KpiStrip from '../KpiStrip';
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
});
