import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';

vi.mock('../../contexts/AccountContext', async importOriginal => ({
  ...(await importOriginal<typeof import('../../contexts/AccountContext')>()),
  useAccounts: () => ({ selectedAccountIds: ['sub-1'] }),
}));
vi.mock('../../contexts/TopbarContext', () => ({
  useTopbar: () => ({ setActions: vi.fn(), clearActions: vi.fn() }),
}));

import AzureReservationsPage from '../AzureReservationsPage';

let body: unknown;
beforeEach(() => {
  vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify(body), {
    status: 200, headers: { 'Content-Type': 'application/json' },
  })));
});
afterEach(() => vi.unstubAllGlobals());

describe('AzureReservationsPage permission state', () => {
  it('lists each missing role once, with the scopes folded under Technical details', async () => {
    body = {
      reservations: [], savingsPlans: [], recommendations: [],
      inventoryUnavailableReason: 'XamOps does not yet have permission to read reservations and savings plans for this Azure tenant.',
      inventoryMissingRoles: ['Reservations Reader', 'Savings plan Reader'],
    };
    render(<MemoryRouter><AzureReservationsPage /></MemoryRouter>);

    expect(await screen.findByText('Permission needed')).toBeInTheDocument();
    expect(screen.getAllByText('Reservations Reader').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Savings plan Reader').length).toBeGreaterThan(0);
    expect(screen.getByText('Technical details')).toBeInTheDocument();
    expect(screen.queryByText(/Azure denied access/)).toBeNull();
  });

  it('keeps the plain empty state when Azure answered with nothing', async () => {
    body = { reservations: [], savingsPlans: [], recommendations: [] };
    render(<MemoryRouter><AzureReservationsPage /></MemoryRouter>);
    expect(await screen.findByText('No Reservation Data Available')).toBeInTheDocument();
    expect(screen.queryByText('Permission needed')).toBeNull();
  });
});
