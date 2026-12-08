import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, within, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';

const apiFetch = vi.hoisted(() => vi.fn());
vi.mock('../../utils/apiClient', () => ({ apiFetch }));

import BillOpsAdminInvoiceDetailPage from '../BillOpsAdminInvoiceDetailPage';

/**
 * Private pricing applied from the charges tree: setting a rate on a row, and taking it
 * off again.
 *
 * <p>What these pin is the wiring — which row carries the remove control, the scope it
 * sends, the endpoint and method each control calls, and that removing one returns the row
 * to offering a rate.
 *
 * <p>What they cannot pin is the reason removal was unreachable in the first place: the
 * button rendered past the right edge of its column, inside the table wrapper's
 * horizontal overflow. jsdom performs no layout, so every assertion here passed while the
 * control was invisible. That part is held by the stylesheet instead — the rate, its
 * remove button and the discount checkbox are laid out on two lines precisely so they
 * cannot overflow the column, with a comment there saying why.
 */

const INVOICE_URL = '/api/admin/invoices/166';

const line = (over: Partial<Record<string, unknown>> = {}) => ({
  id: 1,
  serviceName: 'Amazon Elastic Compute Cloud',
  regionName: 'ap-south-1',
  usageType: 'APS3-NatGateway-Hours',
  resourceName: '$0.056 per NAT Gateway Hour',
  usageQuantity: '1422',
  unit: 'Hrs',
  cost: 79.63,
  ...over,
});

/** A draft with one priced usage type, as it looks after a rate has been applied. */
const pricedInvoice = {
  id: 166,
  invoiceNumber: 'INV-166',
  invoiceDate: '2026-10-01',
  billingPeriod: '2026-09',
  status: 'DRAFT',
  clientName: 'Example Client',
  accountName: 'example-account',
  provider: 'AWS',
  awsAccountId: '605134457560',
  gcpProjectId: 'N/A',
  azureSubscriptionId: 'N/A',
  preDiscountTotal: 108.07,
  discountAmount: 0,
  taxAmount: 19.45,
  amount: 127.52,
  privatePricedTotal: 108.07,
  discountShieldedTotal: 108.07,
  dataSource: 'CUR',
  lineItems: [line({
    cost: 108.07, privateUnitRate: 0.076, privateRateUnit: 'Hrs',
    originalCost: 79.63, discountShielded: true,
  })],
  discounts: [],
  privatePricing: [{
    id: 42,
    serviceName: 'Amazon Elastic Compute Cloud',
    regionName: 'ap-south-1',
    usageType: 'APS3-NatGateway-Hours',
    scopeLabel: 'Amazon Elastic Compute Cloud · ap-south-1 · APS3-NatGateway-Hours',
    unitRate: 0.076,
    rateUnit: 'Hrs',
    excludeFromOverallDiscount: true,
    lineCount: 1,
    skippedLineCount: 0,
    originalAmount: 79.63,
    pricedAmount: 108.07,
    description: '$0.076 per Hrs · 1 line · shielded from overall discount',
  }],
};

/** The same draft before any rate was applied. */
const plainInvoice = {
  ...pricedInvoice,
  preDiscountTotal: 79.63,
  amount: 93.96,
  taxAmount: 14.33,
  privatePricedTotal: 0,
  discountShieldedTotal: 0,
  lineItems: [line()],
  privatePricing: [],
};

const ok = (body: unknown) => ({ ok: true, status: 200, json: async () => body });

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/billops-admin-invoice-detail?id=166']}>
      <BillOpsAdminInvoiceDetailPage />
    </MemoryRouter>,
  );
}

/** Renders, then opens the tree down to the usage type row the rate in these tests sits on. */
async function expandToUsageType() {
  renderPage();
  await userEvent.click(await screen.findByRole('button', { name: /Expand all/i }));
  return screen.findByText('APS3-NatGateway-Hours');
}

const rowOf = (text: string) =>
  (screen.getByText(text).closest('tr')) as HTMLElement;

describe('BillOps admin invoice detail — private pricing in the charges tree', () => {
  beforeEach(() => {
    apiFetch.mockReset();
    apiFetch.mockImplementation(async (url: string) => {
      if (url === INVOICE_URL) return ok(pricedInvoice);
      return { ok: false, status: 404, json: async () => null };
    });
    // The page fetches a live USD→INR rate for a display-only line.
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 503, json: async () => null })));
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it('offers a remove control on the row that carries the rate', async () => {
    await expandToUsageType();

    const remove = within(rowOf('APS3-NatGateway-Hours'))
      .getByRole('button', { name: /Remove the rate on/i });

    expect(remove).toBeEnabled();
  });

  it('removes the rate through the private-pricing endpoint when that control is used', async () => {
    await expandToUsageType();

    apiFetch.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url === `${INVOICE_URL}/private-pricing/42` && init?.method === 'DELETE') {
        return ok(plainInvoice);
      }
      if (url === INVOICE_URL) return ok(pricedInvoice);
      return { ok: false, status: 404, json: async () => null };
    });

    await userEvent.click(within(rowOf('APS3-NatGateway-Hours'))
      .getByRole('button', { name: /Remove the rate on/i }));

    await waitFor(() => {
      expect(apiFetch).toHaveBeenCalledWith(
        `${INVOICE_URL}/private-pricing/42`,
        expect.objectContaining({ method: 'DELETE' }),
      );
    });

    // The charge is back at provider cost, and the rate control is on offer again.
    await waitFor(() => {
      expect(within(rowOf('APS3-NatGateway-Hours'))
        .queryByRole('button', { name: /Remove the rate on/i })).toBeNull();
    });
    expect(within(rowOf('APS3-NatGateway-Hours'))
      .getByRole('button', { name: /Set rate/i })).toBeInTheDocument();
  });

  it('puts the discount checkbox on the priced row, checked, and can clear it', async () => {
    await expandToUsageType();

    const shield = within(rowOf('APS3-NatGateway-Hours'))
      .getByRole('checkbox', { name: /Exclude .* from the overall discount/i });
    expect(shield).toBeChecked();

    apiFetch.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url === `${INVOICE_URL}/private-pricing/42` && init?.method === 'PATCH') {
        return ok({ ...pricedInvoice, discountShieldedTotal: 0,
          privatePricing: [{ ...pricedInvoice.privatePricing[0], excludeFromOverallDiscount: false }] });
      }
      if (url === INVOICE_URL) return ok(pricedInvoice);
      return { ok: false, status: 404, json: async () => null };
    });

    await userEvent.click(shield);

    await waitFor(() => {
      expect(apiFetch).toHaveBeenCalledWith(
        `${INVOICE_URL}/private-pricing/42`,
        expect.objectContaining({
          method: 'PATCH',
          body: JSON.stringify({ excludeFromOverallDiscount: false }),
        }),
      );
    });
  });

  it('scopes the rate to the row it was set from', async () => {
    apiFetch.mockImplementation(async (url: string) => {
      if (url === INVOICE_URL) return ok(plainInvoice);
      return { ok: false, status: 404, json: async () => null };
    });
    await expandToUsageType();

    await userEvent.click(within(rowOf('APS3-NatGateway-Hours'))
      .getByRole('button', { name: /Set rate/i }));

    await userEvent.type(screen.getByLabelText(/Your rate \(USD\)/i), '0.076');

    apiFetch.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url === `${INVOICE_URL}/private-pricing` && init?.method === 'POST') return ok(pricedInvoice);
      if (url === INVOICE_URL) return ok(plainInvoice);
      return { ok: false, status: 404, json: async () => null };
    });

    await userEvent.click(screen.getByRole('button', { name: /Apply rate/i }));

    await waitFor(() => {
      expect(apiFetch).toHaveBeenCalledWith(
        `${INVOICE_URL}/private-pricing`,
        expect.objectContaining({
          method: 'POST',
          // The region is the stored value, not the "Global" label the tree shows when a
          // charge carries no region.
          body: JSON.stringify({
            serviceName: 'Amazon Elastic Compute Cloud',
            regionName: 'ap-south-1',
            usageType: 'APS3-NatGateway-Hours',
            unitRate: 0.076,
            rateUnit: 'Hrs',
            excludeFromOverallDiscount: true,
          }),
        }),
      );
    });
  });

  it('shows the rate and the provider cost it replaced on the charge line', async () => {
    await expandToUsageType();

    const charge = rowOf('$0.056 per NAT Gateway Hour');
    // Phrased as the detail bill phrases it, unit included, so the page and the
    // customer's bill describe one rate the same way.
    expect(within(charge).getByText(/\$0\.076 per Hrs/)).toBeInTheDocument();
    expect(within(charge).getByText(/was \$79\.63/)).toBeInTheDocument();
    expect(within(charge).getByText('$108.07')).toBeInTheDocument();
  });

  it('has no Private pricing tab: rates are set from the charges tree', async () => {
    renderPage();
    await screen.findByRole('tab', { name: /Charges by service/i });

    expect(screen.queryByRole('tab', { name: /Private pricing/i })).toBeNull();
    expect(screen.getByRole('tab', { name: /Discounts/i })).toBeInTheDocument();
  });
});

describe('BillOps admin invoice detail — save rates as the account default', () => {
  const SAVE_URL = `${INVOICE_URL}/private-pricing/save-as-account-default`;
  const DEFAULTS_URL = '/api/admin/invoices/account-defaults/9';

  /** The draft has a level rate (42) and a single-charge rate (43); the account has one other saved rate. */
  const preview = {
    invoiceId: 166,
    cloudAccountId: 9,
    accountName: 'example-account',
    savedRateCount: 2,
    draftRates: [
      {
        pricingId: 42, scopeLabel: 'Amazon Elastic Compute Cloud · ap-south-1 · APS3-NatGateway-Hours',
        lineScope: false, unitRate: 0.076, rateUnit: 'Hrs', excludeFromOverallDiscount: true,
        fromAccountDefault: false, saveable: true, reason: null, replacesSaved: true,
      },
      {
        pricingId: 43, scopeLabel: 'Amazon Simple Storage Service · ap-south-1 · APS3-TimedStorage-ByteHrs · $0.025 per GB - first 50 TB',
        lineScope: true, unitRate: 0.01, rateUnit: 'GB-Mo', excludeFromOverallDiscount: true,
        fromAccountDefault: false, saveable: true, reason: null, replacesSaved: false,
      },
      {
        pricingId: 44, scopeLabel: 'Amazon Simple Storage Service · charge #7',
        lineScope: true, unitRate: 0.02, rateUnit: 'GB-Mo', excludeFromOverallDiscount: true,
        fromAccountDefault: false, saveable: false, reason: 'its charge is no longer on this draft.', replacesSaved: false,
      },
    ],
    otherSavedRates: [{
      id: 50, scopeLabel: 'Amazon Relational Database Service', lineScope: false,
      unitRate: 0.5, rateUnit: 'Hrs', excludeFromOverallDiscount: false,
      serviceName: 'Amazon Relational Database Service', regionName: null, usageType: null,
      lineDescription: null, sourceInvoiceId: 100, savedAt: null,
    }],
  };

  beforeEach(() => {
    apiFetch.mockReset();
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 503, json: async () => null })));
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  const openDialog = async () => {
    renderPage();
    await waitFor(() => expect(apiFetch).toHaveBeenCalledWith(DEFAULTS_URL, expect.anything()));
    await userEvent.click(await screen.findByRole('button', { name: /Save as account default/i }));
    const dialog = await screen.findByRole('dialog', { name: /Save rates for example-account/i });
    await within(dialog).findByText('Rates on this draft');
    return dialog;
  };

  it('lists the draft rates ticked, the unsaveable ones greyed out, and other saved rates unticked', async () => {
    apiFetch.mockImplementation(async (url: string) => {
      if (url === INVOICE_URL) return ok({ ...pricedInvoice, cloudAccountId: 9 });
      if (url === DEFAULTS_URL) return ok({ cloudAccountId: 9, rates: [{ id: 1 }, { id: 50 }] });
      if (url === SAVE_URL) return ok(preview);
      return { ok: false, status: 404, json: async () => null };
    });
    const dialog = await openDialog();

    expect(within(dialog).getByRole('checkbox', { name: /Save Amazon Elastic Compute Cloud/ })).toBeChecked();
    const tier = within(dialog).getByRole('checkbox', { name: /Save Amazon Simple Storage Service · ap-south-1/ });
    expect(tier).toBeChecked();
    expect(within(dialog).getAllByText('Single charge').length).toBeGreaterThanOrEqual(1);

    const gone = within(dialog).getByRole('checkbox', { name: /charge #7 can't be saved/ });
    expect(gone).toBeDisabled();
    expect(gone).not.toBeChecked();
    expect(within(dialog).getByText(/Not saved: its charge is no longer on this draft/)).toBeInTheDocument();

    expect(within(dialog).getByRole('checkbox', { name: /Keep Amazon Relational Database Service/ })).not.toBeChecked();
    expect(within(dialog).getByText('2 rates will be saved · 1 saved rate removed')).toBeInTheDocument();
  });

  it('saves only what is ticked, keeps what the admin chose to keep, and reports it', async () => {
    apiFetch.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url === INVOICE_URL) return ok({ ...pricedInvoice, cloudAccountId: 9 });
      if (url === DEFAULTS_URL) return ok({ cloudAccountId: 9, rates: [{ id: 1 }, { id: 50 }] });
      if (url === SAVE_URL && init?.method === 'POST') return ok({ saved: 1, kept: 1, removed: 1 });
      if (url === SAVE_URL) return ok(preview);
      return { ok: false, status: 404, json: async () => null };
    });
    const dialog = await openDialog();

    // Untick the level rate; keep the RDS rate the draft doesn't have.
    await userEvent.click(within(dialog).getByRole('checkbox', { name: /Save Amazon Elastic Compute Cloud/ }));
    await userEvent.click(within(dialog).getByRole('checkbox', { name: /Keep Amazon Relational Database Service/ }));
    expect(within(dialog).getByText('The rate saved for these charges now will be removed.')).toBeInTheDocument();
    expect(within(dialog).getByText('2 rates will be saved · 1 saved rate removed')).toBeInTheDocument();

    await userEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

    await waitFor(() => {
      expect(apiFetch).toHaveBeenCalledWith(SAVE_URL, expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ pricingIds: [43], keepRuleIds: [50] }),
      }));
    });
    expect(await screen.findByText(
      '2 rates saved for example-account (1 kept from before). New drafts for this account start with them. 1 previously saved rate was removed.',
    )).toBeInTheDocument();
  });

  it('shows the server’s refusal in the dialog', async () => {
    apiFetch.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url === INVOICE_URL) return ok({ ...pricedInvoice, cloudAccountId: 9 });
      if (url === DEFAULTS_URL) return ok({ cloudAccountId: 9, rates: [] });
      if (url === SAVE_URL && init?.method === 'POST') {
        return { ok: false, status: 409, json: async () => ({ message: '"A" and "B" cover the same charges, so only one of them can be saved. Untick one.' }) };
      }
      if (url === SAVE_URL) return ok(preview);
      return { ok: false, status: 404, json: async () => null };
    });
    const dialog = await openDialog();

    await userEvent.click(within(dialog).getByRole('checkbox', { name: /Keep Amazon Relational Database Service/ }));
    await userEvent.click(within(dialog).getByRole('button', { name: 'Save' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('cover the same charges');
  });

  it('is not offered when neither the invoice nor the account has rates', async () => {
    apiFetch.mockImplementation(async (url: string) => {
      if (url === INVOICE_URL) return ok({ ...plainInvoice, cloudAccountId: 9 });
      if (url === DEFAULTS_URL) return ok({ cloudAccountId: 9, rates: [] });
      return { ok: false, status: 404, json: async () => null };
    });
    renderPage();

    await screen.findByRole('tab', { name: /Charges by service/i });
    await waitFor(() => expect(apiFetch).toHaveBeenCalledWith(DEFAULTS_URL, expect.anything()));
    expect(screen.queryByRole('button', { name: /Save as account default/i })).toBeNull();
  });
});

describe('BillOps admin invoice detail — rates from the account’s saved ones', () => {
  const skipped = [{
    id: 7,
    scopeLabel: 'Amazon Simple Storage Service · ap-south-1 · APS3-TimedStorage-ByteHrs · $0.025 per GB - first 50 TB',
    lineScope: true, unitRate: 0.01, rateUnit: 'GB-Mo', reason: 'No charge on this draft matches it.',
  }];

  beforeEach(() => {
    apiFetch.mockReset();
    vi.stubGlobal('fetch', vi.fn(async () => ({ ok: false, status: 503, json: async () => null })));
  });

  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  const serve = (invoice: unknown) => apiFetch.mockImplementation(async (url: string) => {
    if (url === INVOICE_URL) return ok(invoice);
    return { ok: false, status: 404, json: async () => null };
  });

  it('lists the saved rates the draft was created without, with why', async () => {
    serve({ ...pricedInvoice, skippedDefaultRates: skipped });
    renderPage();

    const notice = await screen.findByText(/1 saved rate for this account wasn.t applied to this draft/);
    const alert = notice.closest('[role="status"]') as HTMLElement;
    expect(within(alert).getByText(skipped[0].scopeLabel)).toBeInTheDocument();
    expect(within(alert).getByText('Single charge')).toBeInTheDocument();
    expect(within(alert).getByText('No charge on this draft matches it.')).toBeInTheDocument();
  });

  it('no longer shows them once the invoice is finalized', async () => {
    serve({ ...pricedInvoice, status: 'FINALIZED', skippedDefaultRates: skipped });
    renderPage();

    await screen.findByRole('tab', { name: /Charges by service/i });
    expect(screen.queryByText(/saved rate for this account/)).toBeNull();
  });

  it('tags a rate that came from the saved ones', async () => {
    serve({ ...pricedInvoice, privatePricing: [{ ...pricedInvoice.privatePricing[0], fromAccountDefault: true }] });
    await expandToUsageType();

    expect(within(rowOf('APS3-NatGateway-Hours')).getByText('Saved')).toBeInTheDocument();
  });
});