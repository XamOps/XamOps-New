import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';

vi.mock('../../../../contexts/TopbarContext', () => ({ useTopbar: () => ({ setActions: () => {}, clearActions: () => {} }) }));
vi.mock('goey-toast', () => ({ gooeyToast: { success: vi.fn(), error: vi.fn() } }));

import CommitmentsView from '../CommitmentsView';

afterEach(() => vi.unstubAllGlobals());

const coverage = {
  collected_at: '2026-11-17T10:00:00Z',
  total_ri_utilization_percent: 78.5,
  total_sp_utilization_percent: 85.2,
  ri_coverages: [{ instance_type: 'm5.large', region: 'us-east-1', availability_zone: 'us-east-1a', coverage_percent: 92 }],
  sp_coverages: [{ plan_type: 'Compute Savings Plan', coverage_percent: 87.5 }],
};

describe('CommitmentsView', () => {
  it('loads the saved RI/SP setting from the v2 endpoint', async () => {
    const fx = installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: coverage }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: true, riSpUtilizationThreshold: 75 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} />, '/autospotting?view=commitments');
    expect(await screen.findByText('75%')).toBeInTheDocument();
    expect(await screen.findByRole('switch')).toBeChecked();
    const urls = fx.calls.map(c => c.url);
    expect(urls.some(u => u.includes('/api/autospotting/v2/accounts/7/commitments/coverage'))).toBe(true);
    // The shell never reads the legacy paths.
    expect(urls.some(u => u.includes('/api/autospotting/settings/') || u.includes('/analytics/risp-coverage/'))).toBe(false);
  });

  it('saves through the v2 PUT with the intent header and an idempotency key', async () => {
    const fx = installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: coverage }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: false, riSpUtilizationThreshold: 90 } }] },
      {
        method: 'PUT',
        match: /\/accounts\/7\/commitments\/settings\/risp-respect$/,
        responses: [{ body: { respectRiSpCommitments: true, riSpUtilizationThreshold: 90 } }],
      },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} />, '/autospotting?view=commitments');
    await screen.findByText('Respect RI/SP Commitments');
    // The switch appears only once the settings request has answered; under CI load that is after the coverage.
    await userEvent.click(await screen.findByRole('switch'));
    await userEvent.click(screen.getByRole('button', { name: 'Save settings' }));
    // A confirm says what will change before anything is saved.
    expect(screen.getByRole('alertdialog', { name: 'Save these settings?' })).toBeInTheDocument();
    expect(fx.calls.some(c => c.method === 'PUT')).toBe(false);
    await userEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(fx.calls.some(c => c.method === 'PUT')).toBe(true));
    const put = fx.calls.find(c => c.method === 'PUT')!;
    expect(put.url).toContain('/api/autospotting/v2/accounts/7/commitments/settings/risp-respect');
    expect(put.headers['X-XamOps-Intent']).toBe('autospotting');
    expect(put.headers['Idempotency-Key']).toBeTruthy();
    expect(put.body).toEqual({ respectRiSpCommitments: true, riSpUtilizationThreshold: 90 });
  });

  it('asks for an account when none is selected', () => {
    renderWithProviders(<CommitmentsView accountId={null} />);
    expect(screen.getByText(/Select an AWS account/)).toBeInTheDocument();
  });
  it('shows the real utilization and never an invented 0.0%', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: coverage }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: true, riSpUtilizationThreshold: 75 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} />, '/autospotting?view=commitments');
    expect(await screen.findByText('78.5%')).toBeInTheDocument();
    expect(screen.getByText('85.2%')).toBeInTheDocument();
    expect(screen.queryByText(/0\.0%/)).not.toBeInTheDocument();
    // coverage is labelled as coverage; "Utilization" is not used for it
    expect(screen.queryByText(/Utilization:/)).not.toBeInTheDocument();
  });
  it('shows Not available when the backend sends no utilization', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: { collected_at: '2026-11-17T10:00:00Z' } }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: true, riSpUtilizationThreshold: 75 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} />, '/autospotting?view=commitments');
    expect((await screen.findAllByText('Not available')).length).toBe(2);
    expect(screen.queryByText(/0\.0%/)).not.toBeInTheDocument();
  });
  const withCommitments = { ...coverage, has_commitments: true, has_ri: true, has_sp: true, ri_utilization_percent: 70, sp_utilization_percent: 90 };
  it('shows no waste or strategy card, and says so, when the account has no RIs or Savings Plans', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: { collected_at: '2026-11-17T10:00:00Z', has_commitments: false, has_ri: false, has_sp: false } }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: true, riSpUtilizationThreshold: 75 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} accountLabel="NK8" />, '/autospotting?view=commitments');
    expect(await screen.findByTestId('risp-none')).toHaveTextContent('No Reserved Instances or Savings Plans found in this account. Checked 17 Nov 2026, 3:30:00 pm IST.');
    // The empty tables, the utilization placeholders and the big icons are gone; the Protect settings stay.
    expect(screen.queryByText('RI Coverage')).not.toBeInTheDocument();
    expect(screen.queryByText('SP Coverage')).not.toBeInTheDocument();
    expect(screen.queryByText(/Utilization charts will appear/)).not.toBeInTheDocument();
    expect(screen.queryByText(/No active RI coverage/)).not.toBeInTheDocument();
    expect(document.querySelector('svg')).toBeNull();
    expect(screen.getByText('Protect my commitments')).toBeInTheDocument();
    expect(screen.queryByText('Commitment Waste')).not.toBeInTheDocument();
    expect(screen.queryByText(/Unused RIs/)).not.toBeInTheDocument();
    expect(screen.queryByText('AutoSpotting Strategy')).not.toBeInTheDocument();
    expect(screen.queryByText(/100\.0%/)).not.toBeInTheDocument();
  });
  it('says there is nothing to protect when Respect is on and no commitments exist, and not when unknown', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: { collected_at: '2026-11-17T10:00:00Z', has_commitments: false, has_ri: false, has_sp: false } }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: true, riSpUtilizationThreshold: 75 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} accountLabel="NK8" />, '/autospotting?view=commitments');
    expect(await screen.findByText('No effect today, because the account has no commitments.')).toBeInTheDocument();
  });
  it('shows no nothing-to-protect note when commitment data is unknown', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: { collected_at: '2026-11-17T10:00:00Z', has_commitments: null } }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: true, riSpUtilizationThreshold: 75 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} accountLabel="NK8" />, '/autospotting?view=commitments');
    await screen.findByText('Protect my commitments');
    expect(screen.queryByText('No effect today, because the account has no commitments.')).not.toBeInTheDocument();
  });
  it('shows the account name, never N/A', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: withCommitments }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: false, riSpUtilizationThreshold: 90 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} accountLabel="NK8" />, '/autospotting?view=commitments');
    expect(await screen.findByText('Account: NK8')).toBeInTheDocument();
    expect(screen.queryByText(/N\/A/)).not.toBeInTheDocument();
  });
  it('the strategy follows the toggle: off ignores commitments; on (before saving) uses the threshold', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: withCommitments }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: false, riSpUtilizationThreshold: 95 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} accountLabel="NK8" />, '/autospotting?view=commitments');
    expect(await screen.findByTestId('risp-strategy')).toHaveTextContent('Respect RI/SP is off. Spot is used whatever your commitments cover.');
    // The switch appears only once the settings request has answered; under CI load that is after the coverage.
    await userEvent.click(await screen.findByRole('switch'));
    // average of 78.5 and 85.2 is about 81.8, below the 95% threshold
    expect(screen.getByTestId('risp-strategy')).toHaveTextContent('Respect RI/SP is on at 95%. Your RI and SP figures average 81.8%, below it, so On-Demand is used');
  });
  it('shows unused RIs from the real utilization, not from coverage', async () => {
    installFetch([
      { match: /\/accounts\/7\/commitments\/coverage$/, responses: [{ body: withCommitments }] },
      { match: /\/accounts\/7\/commitments\/settings$/, responses: [{ body: { respectRiSpCommitments: false, riSpUtilizationThreshold: 90 } }] },
    ]);
    renderWithProviders(<CommitmentsView accountId={7} />, '/autospotting?view=commitments');
    expect(await screen.findByText('30.0%')).toBeInTheDocument(); // 100 - 70 utilization
  });
});
