import { describe, it, expect, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import type { WastedResource } from '../../types/waste';

const resources: WastedResource[] = [
  {
    resourceId: 'vol-1',
    resourceName: 'Xammer.com',
    resourceType: 'EBS Volume',
    region: 'ap-south-2',
    reason: 'Unattached Volume',
    monthlySavings: 1.09,
  },
  {
    resourceId: 'db-1',
    resourceName: 'db-1',
    resourceType: 'RDS Instance',
    region: 'ap-south-1',
    reason: 'Idle RDS Instance',
    monthlySavings: 0,
    savingsUnknown: true,
  },
];

vi.mock('../../contexts/AccountContext', () => ({
  useAccounts: () => ({ selectedAccountIds: ['acct-1'] }),
}));

vi.mock('../../hooks/useWasteData', () => ({
  useWasteData: () => ({
    wastedResources: resources,
    isLoading: false,
    isRefreshing: false,
    error: null,
    loadWastedResources: vi.fn(),
  }),
}));

import WastePage from '../WastePage';
import { TopbarProvider } from '../../contexts/TopbarContext';

describe('WastePage price basis', () => {
  it('says the costs are regional AWS list prices, before discounts', () => {
    render(
      <TopbarProvider>
        <WastePage />
      </TopbarProvider>,
    );
    const note = screen.getByTestId('waste-price-basis');
    expect(note).toHaveTextContent("AWS on-demand list prices for each resource's own region");
    expect(note).toHaveTextContent('re-checked at least monthly');
    expect(note).toHaveTextContent('before discounts, credits, Savings Plans, Reserved Instances and taxes');
    expect(note).not.toHaveTextContent('us-east-1');
  });
});
