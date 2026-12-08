import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, within, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';

const topbar = vi.hoisted(() => ({ setActions: () => {}, clearActions: () => {} }));
vi.mock('../../contexts/TopbarContext', () => ({ useTopbar: () => topbar }));
const apiFetch = vi.hoisted(() => vi.fn());
vi.mock('../../utils/apiClient', () => ({ apiFetch }));

import BillOpsAdminInvoicesPage from '../BillOpsAdminInvoicesPage';

/**
 * "Manage accounts" on the invoices page: every account is listed with its defaults, a
 * default discount is saved per account, and a saved rate can be removed.
 */

const DEFAULTS_URL = '/api/admin/invoices/account-defaults';

const omni = {
  cloudAccountId: 1,
  accountName: 'Omni TTL',
  accountId: '036440838380',
  provider: 'AWS',
  clientName: 'Omni',
  invoiceOnly: false,
  discountPercent: null,
  discountUpdatedAt: null,
  rates: [{
    id: 7,
    serviceName: 'Amazon Elastic Compute Cloud',
    regionName: 'ap-south-1',
    usageType: null,
    lineScope: false,
    lineDescription: null,
    scopeLabel: 'Amazon Elastic Compute Cloud · ap-south-1',
    unitRate: 0.15,
    rateUnit: 'Hrs',
    excludeFromOverallDiscount: true,
    sourceInvoiceId: 166,
    savedAt: '2026-04-12T08:00:00Z',
  }],
};

const gsa = {
  cloudAccountId: 2,
  accountName: 'GSA Electronics',
  accountId: '080310056820',
  provider: 'AWS',
  clientName: 'GSA',
  invoiceOnly: true,
  discountPercent: null,
  discountUpdatedAt: null,
  rates: [],
};

const ok = (body: unknown) => ({ ok: true, status: 200, json: async () => body });

describe('BillOps admin invoices — Manage accounts', () => {
  beforeEach(() => {
    localStorage.clear();
    apiFetch.mockReset();
    apiFetch.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url === DEFAULTS_URL) return ok([gsa, omni]);
      if (url === `${DEFAULTS_URL}/2/discount` && init?.method === 'PUT') {
        return ok({ ...gsa, discountPercent: 10 });
      }
      if (url === `${DEFAULTS_URL}/1/private-pricing/7` && init?.method === 'DELETE') {
        return ok({ ...omni, rates: [] });
      }
      if (url.startsWith('/api/admin/invoices?')) return ok([]);
      if (url.startsWith('/api/billops/support/accounts')) return ok([]);
      return { ok: false, status: 404, json: async () => null };
    });
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  const openDialog = async () => {
    render(
      <MemoryRouter initialEntries={['/billops-admin-invoices']}>
        <BillOpsAdminInvoicesPage />
      </MemoryRouter>,
    );
    await userEvent.click(screen.getByRole('button', { name: /Manage accounts/i }));
    const dialog = await screen.findByRole('dialog', { name: /Manage accounts/i });
    await within(dialog).findByText('Omni TTL');
    return dialog;
  };

  it('lists every account, invoice-only ones included', async () => {
    const dialog = await openDialog();

    expect(within(dialog).getByText('GSA Electronics')).toBeInTheDocument();
    expect(within(dialog).getByText('Invoice only')).toBeInTheDocument();
    expect(within(dialog).getByText(/2 accounts · 1 with defaults/)).toBeInTheDocument();
  });

  it('saves a default discount for one account', async () => {
    const dialog = await openDialog();

    const input = within(dialog).getByLabelText('Default discount for GSA Electronics');
    await userEvent.type(input, '10');
    const row = input.closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiFetch).toHaveBeenCalledWith(
        `${DEFAULTS_URL}/2/discount`,
        expect.objectContaining({ method: 'PUT', body: JSON.stringify({ percentage: 10 }) }),
      );
    });
    // Saved: the value is now the account's, and it can be removed.
    expect(await within(row).findByRole('button', { name: 'Remove' })).toBeInTheDocument();
    expect(within(dialog).getByLabelText('Default discount for GSA Electronics')).toHaveValue(10);
  });

  it('refuses a discount over 100 without calling the server', async () => {
    const dialog = await openDialog();

    const input = within(dialog).getByLabelText('Default discount for GSA Electronics');
    await userEvent.type(input, '150');
    const row = input.closest('tr') as HTMLElement;
    await userEvent.click(within(row).getByRole('button', { name: 'Save' }));

    expect(within(row).getByRole('alert')).toHaveTextContent('Enter a discount between 0 and 100.');
    expect(apiFetch).not.toHaveBeenCalledWith(`${DEFAULTS_URL}/2/discount`, expect.anything());
  });

  it('removes a saved rate', async () => {
    const dialog = await openDialog();

    await userEvent.click(within(dialog).getByRole('button', { name: /1 rate/ }));
    expect(within(dialog).getByText('Amazon Elastic Compute Cloud · ap-south-1')).toBeInTheDocument();
    expect(within(dialog).getByText(/\/ Hrs · shielded from the overall discount/)).toBeInTheDocument();

    await userEvent.click(within(dialog).getByRole('button', {
      name: 'Remove the saved rate on Amazon Elastic Compute Cloud · ap-south-1',
    }));

    await waitFor(() => {
      expect(apiFetch).toHaveBeenCalledWith(
        `${DEFAULTS_URL}/1/private-pricing/7`,
        expect.objectContaining({ method: 'DELETE' }),
      );
    });
    await waitFor(() => {
      expect(within(dialog).queryByText('Amazon Elastic Compute Cloud · ap-south-1')).toBeNull();
    });
  });
});
