import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, last, planDto, renderWithProviders, row } from '../../__tests__/helpers';
import { awsAdapter } from '../../adapters/awsAdapter';
import PlanDialog from '../PlanDialog';
import RevertDialog from '../RevertDialog';

afterEach(() => vi.unstubAllGlobals());

const est = (profile: string, savings: number | null, blocked = false) => ({
  profile,
  monthlySavings: blocked ? 0 : savings,
  priceSources: blocked ? [] : [{ source: 'AWS Price List', version: 'v7', asOf: '2026-11-01' }],
  label: 'Estimate',
});

const bodyWith = (over: Record<string, unknown> = {}) => ({
  current: { desired: 4 },
  target: {},
  diff: [{ field: 'onDemandBaseCapacity', from: '4', to: '1' }],
  onDemandFloor: { baseCapacity: 1, onDemandCount: 2 },
  feeBasis: { contractId: null, reason: 'NO_CONTRACT' },
  revertPath: { program: 'REVERT', method: 'RESTORE_SNAPSHOT', exact: true },
  rollout: { method: 'REFRESH', instancesToReplace: 4, surge: 1, durationRange: '10-20 min', headroom: 'ok' },
  estimates: [est('conservative', 300), est('balanced', 450), est('aggressive', 600)],
  ...over,
});

const setup = (
  plan = planDto({ body: bodyWith() }),
  opts: { confirm?: Array<{ status?: number; body: unknown } | 'network-error'>; r?: ReturnType<typeof row>; dryRun?: boolean } = {},
) => {
  const fx = installFetch([
    { method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: plan }] },
    {
      method: 'POST',
      match: /\/confirm/,
      responses: opts.confirm ?? [{ status: 202, body: { operationId: 'op-9', status: 'QUEUED' } }],
    },
  ]);
  const onConfirmed = vi.fn();
  const onClose = vi.fn();
  const view = renderWithProviders(
    <PlanDialog
      accountId={7}
      row={opts.r ?? row()}
      kind="ENABLE"
      adapter={awsAdapter}
      dryRun={opts.dryRun}
      onClose={onClose}
      onConfirmed={onConfirmed}
      retryDelayMs={0}
    />,
  );
  return { ...fx, ...view, onConfirmed, onClose };
};

describe('PlanDialog', () => {
  it('shows what changes, the estimate with its label and price sources, and the revert path', async () => {
    setup();
    expect(await screen.findByText('What changes')).toBeInTheDocument();
    expect(screen.getByText('onDemandBaseCapacity')).toBeInTheDocument();
    expect(screen.getAllByText('Estimate').length).toBeGreaterThan(0);
    expect(screen.getAllByText(/AWS Price List, v7, as of 2026-11-01/).length).toBeGreaterThan(0);
    expect(screen.getByText('Original configuration will be saved.')).toBeInTheDocument();
    expect(screen.getByText('Revert restores the saved original configuration.')).toBeInTheDocument();
    expect(screen.getByText(/On-Demand floor: 1 base/)).toBeInTheDocument();
  });

  it('preselects Conservative when it is available', async () => {
    const { calls } = setup();
    await screen.findByText('What changes');
    expect(screen.getByRole('radio', { name: /Conservative/ })).toBeChecked();
    expect((calls.find(c => c.method === 'POST')!.body as Record<string, unknown>).profileId).toBe('conservative');
  });

  it('GR-09 at desired 2: Conservative and Balanced are disabled with the reason and nothing is preselected', async () => {
    const plan = planDto({
      body: bodyWith({
        current: { desired: 2 },
        estimates: [est('conservative', 0, true), est('balanced', 0, true), est('aggressive', 120)],
      }),
    });
    const { calls } = setup(plan);
    const user = userEvent.setup();
    await screen.findByText('What changes');
    const conservative = screen.getByRole('radio', { name: /Conservative/ });
    const balanced = screen.getByRole('radio', { name: /Balanced/ });
    const aggressive = screen.getByRole('radio', { name: /Aggressive/ });
    expect(conservative).toBeDisabled();
    expect(balanced).toBeDisabled();
    expect(aggressive).toBeEnabled();
    expect(screen.getAllByText(/At the current size of 2, this profile would keep every instance On-Demand/).length).toBeGreaterThanOrEqual(2);
    expect(conservative).not.toBeChecked();
    expect(balanced).not.toBeChecked();
    expect(aggressive).not.toBeChecked();
    expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
    expect(screen.getByText('Choose a profile.')).toBeInTheDocument();

    // A new profile click creates a superseding plan and enables Confirm.
    await user.click(aggressive);
    await waitFor(() => expect(calls.filter(c => c.method === 'POST' && /\/plans$/.test(c.url))).toHaveLength(2));
    expect((last(calls.filter(c => /\/plans$/.test(c.url)))!.body as Record<string, unknown>).profileId).toBe('aggressive');
    await waitFor(() => expect(screen.getByRole('button', { name: 'Confirm' })).toBeEnabled());
  });

  it('shows "No AutoSpotting fee applies" for NO_CONTRACT', async () => {
    setup(planDto({ body: bodyWith({ feeBasis: { contractId: null, reason: 'NO_CONTRACT' } }) }));
    expect(await screen.findByText('No AutoSpotting fee applies to this group.')).toBeInTheDocument();
  });

  it('shows "No AutoSpotting fee applies" for NO_FEE_ACCOUNT', async () => {
    setup(planDto({ body: bodyWith({ feeBasis: { contractId: null, reason: 'NO_FEE_ACCOUNT' } }) }));
    expect(await screen.findByText('No AutoSpotting fee applies to this group.')).toBeInTheDocument();
  });

  it('shows the share, cap and the contract-in-force sentence when a contract applies', async () => {
    setup(planDto({ body: bodyWith({ feeBasis: { contractId: 'c-1', sharePct: 20, monthlyCap: 500 } }) }));
    expect(await screen.findByText(/20% share, monthly cap USD 500/)).toBeInTheDocument();
    expect(screen.getByText(/The fee follows your AutoSpotting contract in force each month/)).toBeInTheDocument();
  });

  it('keeps Confirm disabled until every warning is ticked, reachable by keyboard', async () => {
    const r = row({ warnings: [{ id: 'w1', code: 'W1', text: 'Instances will be replaced.' }, { id: 'w2', code: 'W2', text: 'Capacity may dip.' }] });
    setup(planDto({ body: bodyWith(), warningIds: ['w1', 'w2'] }), { r });
    const user = userEvent.setup();
    await screen.findByText('Instances will be replaced.');
    const confirm = screen.getByRole('button', { name: 'Confirm' });
    expect(confirm).toBeDisabled();
    const first = screen.getByRole('checkbox', { name: 'Instances will be replaced.' });
    first.focus();
    await user.keyboard(' ');
    expect(first).toBeChecked();
    expect(confirm).toBeDisabled();
    await user.click(screen.getByRole('checkbox', { name: 'Capacity may dip.' }));
    expect(confirm).toBeEnabled();
  });

  describe('replacement safety and burstable alternatives (D-23-09, F-23-04)', () => {
    const policyDiff = [
      { field: 'instanceMaintenancePolicy', from: 'none', to: 'min 100 / max 200' },
      { field: 'onDemandBaseCapacity', from: '4', to: '1' },
    ];
    const t3Options = (over: Record<string, unknown> = {}) => ({
      allowBurstable: false,
      burstableApplicable: true,
      burstableAlternatives: ['t3a.micro', 't3a.small'],
      burstableAdded: [],
      ...over,
    });
    const rePlanSetup = (first: unknown, second: unknown) => {
      const fx = installFetch([
        { method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: first }, { status: 201, body: second }] },
        { method: 'POST', match: /\/confirm/, responses: [{ status: 202, body: { operationId: 'op-9', status: 'QUEUED' } }] },
      ]);
      renderWithProviders(
        <PlanDialog accountId={7} row={row()} kind="ENABLE" adapter={awsAdapter} onClose={vi.fn()}
          onConfirmed={vi.fn()} retryDelayMs={0} />,
      );
      return fx;
    };

    it('shows the maintenance policy row in plain words with the XamOps-added target and the explanation', async () => {
      setup(planDto({ body: bodyWith({ diff: policyDiff }), warningIds: [] }));
      expect(await screen.findByText('Replacement safety (instance maintenance policy)')).toBeInTheDocument();
      expect(screen.getByText('Not set')).toBeInTheDocument();
      expect(screen.getByText('Min 100% / Max 200%, added by XamOps')).toBeInTheDocument();
      expect(screen.getByText(/The group can briefly run up to twice its size\. XamOps removes this setting when you revert\./))
        .toBeInTheDocument();
    });

    it("shows a customer's own policy as Unchanged, without the XamOps explanation", async () => {
      setup(planDto({
        body: bodyWith({ diff: [{ field: 'instanceMaintenancePolicy', from: 'min 90 / max 150', to: 'unchanged' }] }),
        warningIds: [],
      }));
      expect(await screen.findByText('Replacement safety (instance maintenance policy)')).toBeInTheDocument();
      expect(screen.getByText('Min 90% / Max 150%')).toBeInTheDocument();
      expect(screen.getByText('Unchanged')).toBeInTheDocument();
      expect(screen.queryByText(/added by XamOps/)).not.toBeInTheDocument();
      expect(screen.queryByText(/briefly run up to twice its size/)).not.toBeInTheDocument();
    });
    it('shows no policy explanation when the plan does not touch the policy', async () => {
      setup();
      await screen.findByText('What changes');
      expect(screen.queryByText(/briefly run up to twice its size/)).not.toBeInTheDocument();
    });

    it('takes the warning text from the plan, so an overshoot warning is readable and needs its tick', async () => {
      const text = 'While AWS replaces instances, this group can briefly run up to twice its desired size.';
      setup(planDto({
        body: bodyWith({ diff: policyDiff, eligibility: { blockers: [], warnings: [{ id: 'w-imp-overshoot-1', code: 'IMP_OVERSHOOT', text }] } }),
        warningIds: ['w-imp-overshoot-1'],
      }));
      const tick = await screen.findByRole('checkbox', { name: text });
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
      await userEvent.setup().click(tick);
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeEnabled();
    });

    it('explains the CPU-credit trade-off in plain words next to an unchecked burstable control', async () => {
      setup(planDto({ body: bodyWith({ options: t3Options() }) }));
      const box = await screen.findByRole('checkbox', { name: /Allow burstable alternatives \(for example t3a for t3\)/ });
      expect(box).not.toBeChecked();
      expect(screen.getByText(/earn CPU credits while they are idle and spend them when they are busy/)).toBeInTheDocument();
      expect(screen.getByText(/it slows down, or in unlimited mode you are charged extra/)).toBeInTheDocument();
    });

    it('has no burstable control for a group that is not burstable', async () => {
      setup(planDto({ body: bodyWith({ options: t3Options({ burstableApplicable: false, burstableAlternatives: [] }) }) }));
      await screen.findByText('What changes');
      expect(screen.queryByRole('checkbox', { name: /burstable/i })).not.toBeInTheDocument();
      expect(screen.queryByText(/CPU credits/)).not.toBeInTheDocument();
    });

    it('checking the control re-plans with allowBurstable true, keeps the profile and clears acknowledgments', async () => {
      const first = planDto({ body: bodyWith({ options: t3Options() }) });
      const text = 'You allowed burstable instance types (t3a.micro). They earn CPU credits while idle.';
      const second = planDto({
        planId: 'p-2',
        body: bodyWith({
          options: t3Options({ allowBurstable: true, burstableAdded: ['t3a.micro'] }),
          eligibility: { blockers: [], warnings: [{ id: 'w-burstable-credits-1', code: 'BURSTABLE_CREDITS', text }] },
        }),
        warningIds: ['w-burstable-credits-1'],
      });
      const { calls } = rePlanSetup(first, second);
      const user = userEvent.setup();
      await user.click(await screen.findByRole('checkbox', { name: /Allow burstable alternatives/ }));
      await waitFor(() => expect(calls.filter(c => /\/plans$/.test(c.url))).toHaveLength(2));
      expect(last(calls.filter(c => /\/plans$/.test(c.url))).body).toMatchObject({
        kind: 'ENABLE',
        profileId: 'conservative',
        options: { allowBurstable: true },
      });
      expect(await screen.findByRole('checkbox', { name: text })).not.toBeChecked();
      expect(screen.getByRole('checkbox', { name: /Allow burstable alternatives/ })).toBeChecked();
      expect(screen.getByText('Burstable types added: t3a.micro')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
    });

    it('offers "Allow and re-plan" when the plan is blocked for lack of compatible types', async () => {
      const blockedText = 'No other instance type is compatible with this group, so Spot can\'t be diversified.';
      const first = planDto({
        body: bodyWith({
          options: t3Options(),
          eligibility: { blockers: [{ code: 'NO_COMPATIBLE_TYPES', text: blockedText }], warnings: [] },
        }),
      });
      const second = planDto({ planId: 'p-2', body: bodyWith({ options: t3Options({ allowBurstable: true }) }) });
      const { calls } = rePlanSetup(first, second);
      const user = userEvent.setup();
      expect(await screen.findByText(`Blocked: ${blockedText}`)).toBeInTheDocument();
      expect(screen.getByText('This group can convert if you allow burstable alternatives.')).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
      // One control for the choice while the group is blocked: the button, not the checkbox as well.
      expect(screen.queryByRole('checkbox', { name: /Allow burstable alternatives/ })).not.toBeInTheDocument();
      await user.click(screen.getByRole('button', { name: 'Allow and re-plan' }));
      await waitFor(() => expect(calls.filter(c => /\/plans$/.test(c.url))).toHaveLength(2));
      expect(last(calls.filter(c => /\/plans$/.test(c.url))).body).toMatchObject({ options: { allowBurstable: true } });
      await waitFor(() => expect(screen.queryByText(`Blocked: ${blockedText}`)).not.toBeInTheDocument());
      expect(screen.queryByRole('button', { name: 'Allow and re-plan' })).not.toBeInTheDocument();
    });

    it('sends no options until the customer chooses, so the last confirmed choice applies', async () => {
      const { calls } = setup(planDto({ body: bodyWith({ options: t3Options() }) }));
      await screen.findByText('What changes');
      expect((calls.find(c => c.method === 'POST')!.body as Record<string, unknown>).options).toBeUndefined();
    });
  });
  describe('Custom profile', () => {
    const customOptions = {
      allowBurstable: false,
      burstableApplicable: false,
      selectableTypes: ['m5.large', 'm5a.large', 'c5.large'],
      originalType: 'm5.large',
    };
    const named = planDto({ body: bodyWith({ options: customOptions }) });
    const customPlan = planDto({ planId: 'p-2', version: 2, body: bodyWith({ options: customOptions, estimates: [] }) });
    const customSetup = (second: unknown = customPlan) => {
      const fx = installFetch([
        { method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: named }, { status: 201, body: second }] },
        { method: 'POST', match: /\/confirm/, responses: [{ status: 202, body: { operationId: 'op-9', status: 'QUEUED' } }] },
      ]);
      renderWithProviders(
        <PlanDialog accountId={7} row={row()} kind="ENABLE" adapter={awsAdapter} onClose={vi.fn()}
          onConfirmed={vi.fn()} retryDelayMs={0} />,
      );
      return fx;
    };
    it('offers Custom on AWS and keeps Confirm disabled until the custom plan is reviewed', async () => {
      const user = userEvent.setup();
      const fx = customSetup();
      await user.click(await screen.findByRole('radio', { name: /Custom/ }));
      expect(screen.getByLabelText('On-Demand base capacity')).toHaveValue('1');
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
      expect(screen.getByText('Review the custom plan first.')).toBeInTheDocument();
      expect(fx.calls.filter(c => c.url.endsWith('/plans'))).toHaveLength(1);
    });
    it('sends base, percentage and the chosen types with profileId custom, then Confirm works', async () => {
      const user = userEvent.setup();
      const fx = customSetup();
      await user.click(await screen.findByRole('radio', { name: /Custom/ }));
      const base = screen.getByLabelText('On-Demand base capacity');
      await user.clear(base);
      await user.type(base, '2');
      const pct = screen.getByLabelText('On-Demand % above base');
      await user.clear(pct);
      await user.type(pct, '25');
      await user.click(screen.getByRole('checkbox', { name: 'c5.large' }));
      await user.click(screen.getByRole('button', { name: 'Review custom plan' }));
      await waitFor(() => expect(fx.calls.filter(c => c.url.endsWith('/plans'))).toHaveLength(2));
      const req = last(fx.calls.filter(c => c.url.endsWith('/plans'))).body as Record<string, unknown>;
      expect(req.profileId).toBe('custom');
      expect(req.custom).toEqual({ onDemandBase: 2, onDemandPercentageAboveBase: 25, instanceTypes: ['m5.large', 'm5a.large'] });
      await waitFor(() => expect(screen.getByRole('button', { name: 'Confirm' })).toBeEnabled());
      // Editing after the review goes back to needing a review.
      await user.clear(pct);
      await user.type(pct, '30');
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
      expect(screen.getByRole('button', { name: 'Review custom plan' })).toBeEnabled();
    });
    it('refuses a base of 0 with a share, a base at the group size, and the current type unchecked', async () => {
      const user = userEvent.setup();
      customSetup();
      await user.click(await screen.findByRole('radio', { name: /Custom/ }));
      const base = screen.getByLabelText('On-Demand base capacity');
      await user.clear(base);
      await user.type(base, '0');
      expect(screen.getByRole('alert')).toHaveTextContent(/at least 1 On-Demand/);
      expect(screen.getByRole('button', { name: 'Review custom plan' })).toBeDisabled();
      await user.clear(base);
      await user.type(base, '4');
      expect(screen.getByRole('alert')).toHaveTextContent(/every instance On-Demand/);
      expect(screen.getByRole('checkbox', { name: /m5\.large current, stays On-Demand/ })).toBeDisabled();
    });
    it('is not offered on GCP', async () => {
      installFetch([{ method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: named }] }]);
      const { gcpAdapter } = await import('../../adapters/gcpAdapter');
      renderWithProviders(
        <PlanDialog accountId={7} row={row({ provider: 'GCP' })} kind="ENABLE" adapter={gcpAdapter} onClose={vi.fn()}
          onConfirmed={vi.fn()} retryDelayMs={0} />,
      );
      await screen.findByRole('radio', { name: /Conservative/ });
      expect(screen.queryByRole('radio', { name: /Custom/ })).not.toBeInTheDocument();
    });
  });
  describe('instance types on a standard profile', () => {
    const tc = (type: string, selected: boolean, over: Record<string, unknown> = {}) => ({
      type, vcpu: 1, memoryMib: 2048, architecture: 'arm64', burstable: false, spotPerHour: 0.012,
      onDemandPerHour: 0.0363, selected, current: type === 'c7g.medium', original: type === 'c7g.medium', ...over,
    });
    const choices = (picked: string[]) =>
      ['c7g.medium', 'c6g.medium', 'c6gd.medium', 'm6g.medium', 'c8g.medium'].map(t => tc(t, picked.includes(t)));
    const opts = (picked: string[]) => ({
      allowBurstable: false,
      burstableApplicable: false,
      selectableTypes: ['c7g.medium', 'c6g.medium', 'c6gd.medium', 'm6g.medium', 'c8g.medium'],
      originalType: 'c7g.medium',
      typeChoices: choices(picked),
    });
    const RECOMMENDED = ['c7g.medium', 'c6g.medium', 'c6gd.medium', 'm6g.medium'];
    const first = planDto({ body: bodyWith({ options: opts(RECOMMENDED) }) });
    const typesSetup = (responses: Array<{ status?: number; body: unknown }>) => {
      const fx = installFetch([
        { method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: first }, ...responses] },
        { method: 'POST', match: /\/confirm/, responses: [{ status: 202, body: { operationId: 'op-9', status: 'QUEUED' } }] },
      ]);
      renderWithProviders(
        <PlanDialog accountId={7} row={row()} kind="ENABLE" adapter={awsAdapter} onClose={vi.fn()}
          onConfirmed={vi.fn()} retryDelayMs={0} />,
      );
      return fx;
    };
    const plans = (fx: ReturnType<typeof installFetch>) => fx.calls.filter(c => /\/plans$/.test(c.url));
    it('shows the picker for Conservative with the selector\'s types ticked and the extra eligible type unticked', async () => {
      typesSetup([]);
      await screen.findByText('What changes');
      expect(screen.getByRole('heading', { name: 'Instance types' })).toBeInTheDocument();
      for (const t of ['c6g.medium', 'c6gd.medium', 'm6g.medium']) expect(screen.getByRole('checkbox', { name: t })).toBeChecked();
      expect(screen.getByRole('checkbox', { name: 'c8g.medium' })).not.toBeChecked();
      expect(screen.getByRole('checkbox', { name: /c7g\.medium current, stays On-Demand/ })).toBeDisabled();
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeEnabled();
    });
    it('unticking a type and reviewing sends options.instanceTypes without it and no custom; Confirm waits for the review', async () => {
      const user = userEvent.setup();
      const reviewed = planDto({ planId: 'p-2', version: 2, body: bodyWith({ options: opts(['c7g.medium', 'c6g.medium', 'c6gd.medium']) }) });
      const fx = typesSetup([{ status: 201, body: reviewed }]);
      await screen.findByText('What changes');
      await user.click(screen.getByRole('checkbox', { name: 'm6g.medium' }));
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
      expect(screen.getByText('Review the selected instance types first.')).toBeInTheDocument();
      expect(plans(fx)).toHaveLength(1);
      await user.click(screen.getByRole('button', { name: 'Review selection' }));
      await waitFor(() => expect(plans(fx)).toHaveLength(2));
      const req = last(plans(fx)).body as Record<string, unknown>;
      expect(req.profileId).toBe('conservative');
      expect(req.custom).toBeUndefined();
      expect(req.options).toEqual({ instanceTypes: ['c7g.medium', 'c6g.medium', 'c6gd.medium'] });
      await waitFor(() => expect(screen.getByRole('button', { name: 'Confirm' })).toBeEnabled());
      expect(screen.queryByRole('button', { name: 'Review selection' })).not.toBeInTheDocument();
    });
    it('adds a type the selector left out, and a profile switch carries the edited list', async () => {
      const user = userEvent.setup();
      const fx = typesSetup([{ status: 201, body: planDto({ planId: 'p-2', version: 2, body: bodyWith({ options: opts([...RECOMMENDED, 'c8g.medium']) }) }) }]);
      await screen.findByText('What changes');
      await user.click(screen.getByRole('checkbox', { name: 'c8g.medium' }));
      await user.click(screen.getByRole('radio', { name: /Balanced/ }));
      await waitFor(() => expect(plans(fx)).toHaveLength(2));
      const req = last(plans(fx)).body as Record<string, unknown>;
      expect(req.profileId).toBe('balanced');
      expect(req.options).toEqual({ instanceTypes: [...RECOMMENDED, 'c8g.medium'] });
    });
    it('a list reviewed in Custom is carried into a named-profile re-plan', async () => {
      const user = userEvent.setup();
      const customPlan = planDto({ planId: 'p-2', version: 2, body: bodyWith({ options: opts(['c7g.medium', 'c6g.medium', 'c8g.medium']) }) });
      const fx = typesSetup([{ status: 201, body: customPlan }, { status: 201, body: first }]);
      await screen.findByText('What changes');
      await user.click(screen.getByRole('radio', { name: /Custom/ }));
      const form = screen.getByRole('group', { name: 'Custom profile settings' });
      await user.click(within(form).getByRole('checkbox', { name: 'c8g.medium' }));
      await user.click(within(form).getByRole('checkbox', { name: 'c6gd.medium' }));
      await user.click(within(form).getByRole('checkbox', { name: 'm6g.medium' }));
      await user.click(within(form).getByRole('button', { name: /Review/ }));
      await waitFor(() => expect(plans(fx)).toHaveLength(2));
      await user.click(screen.getByRole('radio', { name: /Balanced/ }));
      await waitFor(() => expect(plans(fx)).toHaveLength(3));
      const req = last(plans(fx)).body as Record<string, unknown>;
      expect(req.profileId).toBe('balanced');
      expect(req.options).toEqual({ instanceTypes: ['c7g.medium', 'c6g.medium', 'c8g.medium'] });
    });
    it('Reset to recommended sends an empty list', async () => {
      const user = userEvent.setup();
      const fx = typesSetup([{ status: 201, body: first }]);
      await screen.findByText('What changes');
      await user.click(screen.getByRole('button', { name: 'Reset to recommended' }));
      await waitFor(() => expect(plans(fx)).toHaveLength(2));
      expect((last(plans(fx)).body as Record<string, unknown>).options).toEqual({ instanceTypes: [] });
    });
    it('shows the server\'s 422 when a type breaks the rules', async () => {
      const user = userEvent.setup();
      typesSetup([{ status: 422, body: { code: 'INSTANCE_TYPES_INVALID', detail: 'These instance types do not fit this group: c8g.medium.' } }]);
      await screen.findByText('What changes');
      await user.click(screen.getByRole('checkbox', { name: 'c8g.medium' }));
      await user.click(screen.getByRole('button', { name: 'Review selection' }));
      expect(await screen.findByText(/do not fit this group: c8g\.medium/)).toBeInTheDocument();
    });
    it('shows the list read-only with the note for an attribute-based group, and Custom sends no types', async () => {
      const user = userEvent.setup();
      const abs = planDto({ body: bodyWith({ options: { ...opts(RECOMMENDED), typesAttributeBased: true } }) });
      const fx = installFetch([
        { method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: abs }, { status: 201, body: abs }] },
      ]);
      renderWithProviders(
        <PlanDialog accountId={7} row={row()} kind="ENABLE" adapter={awsAdapter} onClose={vi.fn()}
          onConfirmed={vi.fn()} retryDelayMs={0} />,
      );
      await screen.findByText('What changes');
      expect(screen.getByText(/AWS chooses instance types for this group from its attribute requirements/)).toBeInTheDocument();
      for (const t of ['c6g.medium', 'c8g.medium']) expect(screen.getByRole('checkbox', { name: t })).toBeDisabled();
      expect(screen.queryByRole('button', { name: 'Reset to recommended' })).not.toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'Confirm' })).toBeEnabled();
      await user.click(screen.getByRole('radio', { name: /Custom/ }));
      const form = screen.getByRole('group', { name: 'Custom profile settings' });
      expect(within(form).queryByRole('checkbox')).not.toBeInTheDocument();
      expect(within(form).getByText(/AWS chooses instance types/)).toBeInTheDocument();
      await user.click(within(form).getByRole('button', { name: /Review/ }));
      await waitFor(() => expect(fx.calls.filter(c => /\/plans$/.test(c.url))).toHaveLength(2));
      const req = last(fx.calls.filter(c => /\/plans$/.test(c.url))).body as { custom?: { instanceTypes?: unknown } };
      expect(req.custom?.instanceTypes ?? null).toBeNull();
    });
    it('is replaced by the Custom form\'s own picker when Custom is chosen', async () => {
      const user = userEvent.setup();
      typesSetup([]);
      await screen.findByText('What changes');
      await user.click(screen.getByRole('radio', { name: /Custom/ }));
      expect(screen.queryByRole('heading', { name: 'Instance types' })).not.toBeInTheDocument();
      const form = screen.getByRole('group', { name: 'Custom profile settings' });
      expect(within(form).getByRole('checkbox', { name: 'c8g.medium' })).not.toBeChecked();
      expect(within(form).getByRole('checkbox', { name: 'c6g.medium' })).toBeChecked();
    });
  });
  it('requires the 100% Spot opt-in before Confirm', async () => {
    setup(planDto({ body: bodyWith(), requiresFullSpotOptin: true }));
    const user = userEvent.setup();
    await screen.findByText('What changes');
    expect(screen.getByRole('button', { name: 'Confirm' })).toBeDisabled();
    await user.click(screen.getByRole('checkbox', { name: /100% Spot/ }));
    expect(screen.getByRole('button', { name: 'Confirm' })).toBeEnabled();
  });

  it('confirms with the plan version and acks, then reports the operation id (202)', async () => {
    const r = row({ warnings: [{ id: 'w1', code: 'W1', text: 'Instances will be replaced.' }] });
    const { calls, onConfirmed } = setup(planDto({ version: 3, body: bodyWith(), warningIds: ['w1'] }), { r });
    const user = userEvent.setup();
    await user.click(await screen.findByRole('checkbox', { name: 'Instances will be replaced.' }));
    await user.click(screen.getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(onConfirmed).toHaveBeenCalledWith('op-9'));
    const confirm = calls.find(c => /\/confirm/.test(c.url))!;
    expect(confirm.body).toMatchObject({ planVersion: 3, acknowledgedWarningIds: ['w1'], fullSpotOptIn: false });
    expect(confirm.headers['Idempotency-Key']).toBeTruthy();
    expect(confirm.headers['X-XamOps-Intent']).toBe('autospotting');
  });

  it('retries a lost confirm with the same Idempotency-Key', async () => {
    const { calls, onConfirmed } = setup(planDto({ body: bodyWith() }), {
      confirm: ['network-error', { status: 202, body: { operationId: 'op-3', status: 'QUEUED' } }],
    });
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(onConfirmed).toHaveBeenCalledWith('op-3'));
    const keys = calls.filter(c => /\/confirm/.test(c.url)).map(c => c.headers['Idempotency-Key']);
    expect(keys).toHaveLength(2);
    expect(keys[0]).toBe(keys[1]);
  });

  it('409 PLAN_STALE: "The group changed" and a Refresh plan that re-plans with the same profile', async () => {
    const { calls } = setup(planDto({ body: bodyWith() }), {
      confirm: [{ status: 409, body: { code: 'PLAN_STALE', detail: 'x' } }],
    });
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('The group changed')).toBeInTheDocument();
    expect(screen.getByText('The group changed after this plan was made.')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'Refresh plan' }));
    await waitFor(() => expect(calls.filter(c => /\/plans$/.test(c.url))).toHaveLength(2));
    expect((last(calls.filter(c => /\/plans$/.test(c.url)))!.body as Record<string, unknown>).profileId).toBe('conservative');
  });

  it('422 ACK_REQUIRED shows the acknowledgment message', async () => {
    setup(planDto({ body: bodyWith() }), { confirm: [{ status: 422, body: { code: 'ACK_REQUIRED' } }] });
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('Tick every acknowledgment before confirming.')).toBeInTheDocument();
  });

  it('403 AS_FORBIDDEN_ROLE shows the view-only message', async () => {
    setup(planDto({ body: bodyWith() }), { confirm: [{ status: 403, body: { code: 'AS_FORBIDDEN_ROLE' } }] });
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('Your role can view this plan but not confirm it.')).toBeInTheDocument();
  });

  it('a switch refusal names the switch and offers no retry', async () => {
    setup(planDto({ body: bodyWith() }), { confirm: [{ status: 409, body: { code: 'AS_SWITCH_ENGAGED', switch: 'GLOBAL' } }] });
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'Confirm' }));
    expect(await screen.findByText('AutoSpotting changes are paused for GLOBAL.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /Retry/ })).toBeNull();
  });

  it('shows the Dry run banner and "Run dry run" on a dry-run plan', async () => {
    setup(planDto({ body: bodyWith(), dryRun: true }));
    expect(await screen.findByText('Dry run')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Run dry run' })).toBeInTheDocument();
  });

  it('swaps Confirm for Refresh plan once the plan has expired', async () => {
    setup(planDto({ body: bodyWith(), expiresAt: new Date(Date.now() - 1000).toISOString() }));
    expect(await screen.findByRole('button', { name: 'Refresh plan' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Confirm' })).toBeNull();
  });

  it('renders an unpriced estimate as Not priced, never 0', async () => {
    setup(planDto({ body: bodyWith({ estimates: [est('conservative', null), est('balanced', null), est('aggressive', null)] }) }));
    await screen.findByText('What changes');
    expect(screen.getAllByText('Not priced').length).toBeGreaterThanOrEqual(3);
    expect(screen.queryByText(/USD 0/)).toBeNull();
  });

  it('is an accessible dialog: Esc closes it and Tab stays inside', async () => {
    const { onClose } = setup();
    const user = userEvent.setup();
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAttribute('aria-modal', 'true');
    expect(dialog).toHaveAttribute('aria-labelledby');
    expect(dialog).toHaveAttribute('aria-describedby');
    for (let i = 0; i < 25; i++) {
      await user.tab();
      expect(dialog.contains(document.activeElement)).toBe(true);
    }
    await user.keyboard('{Escape}');
    expect(onClose).toHaveBeenCalled();
  });
});

describe('RevertDialog', () => {
  const setupRevert = (
    createResponse: { status?: number; body: unknown },
    r = row({ state: 'ACTIVE', managed: true }),
  ) => {
    const fx = installFetch([
      { method: 'POST', match: /\/plans$/, responses: [createResponse] },
      { method: 'POST', match: /\/confirm/, responses: [{ status: 202, body: { operationId: 'op-r', status: 'QUEUED' } }] },
    ]);
    const onConfirmed = vi.fn();
    renderWithProviders(
      <RevertDialog accountId={7} row={r} adapter={awsAdapter} onClose={() => {}} onConfirmed={onConfirmed} retryDelayMs={0} />,
    );
    return { ...fx, onConfirmed };
  };

  it('leads with "Exact restore is not possible" when the snapshot is inexact', async () => {
    setupRevert({ status: 201, body: planDto({ kind: 'REVERT', body: bodyWith({ revertPath: { exact: false } }) }) });
    expect(await screen.findByText('Exact restore is not possible')).toBeInTheDocument();
  });

  it('says the restore is exact when it is', async () => {
    setupRevert({ status: 201, body: planDto({ kind: 'REVERT', body: bodyWith() }) });
    expect(await screen.findByText('Revert restores the saved original configuration exactly.')).toBeInTheDocument();
  });

  it('REVERT_NEEDS_PERMISSION shows the remediation with an Update stack link', async () => {
    setupRevert({ status: 409, body: { code: 'REVERT_NEEDS_PERMISSION', detail: 'x' } });
    expect(await screen.findByRole('link', { name: 'Update stack' })).toBeInTheDocument();
    expect(screen.getByText(/Revert needs a permission/)).toBeInTheDocument();
  });

  it('AS_SWITCH_UNREADABLE shows the held-revert text', async () => {
    setupRevert({ status: 503, body: { code: 'AS_SWITCH_UNREADABLE' } });
    expect(
      await screen.findByText("AutoSpotting can't read its safety switches right now; revert is held until it can"),
    ).toBeInTheDocument();
  });

  it('REVERT_FROM_FAILED needs its acknowledgment before Revert enables', async () => {
    const { onConfirmed, calls } = setupRevert({
      status: 201,
      body: planDto({ kind: 'REVERT', body: bodyWith(), warningIds: ['REVERT_FROM_FAILED'] }),
    }, row({ state: 'FAILED', managed: true }));
    const user = userEvent.setup();
    const ack = await screen.findByRole('checkbox', { name: /failed state/ });
    expect(screen.getByRole('button', { name: 'Revert' })).toBeDisabled();
    await user.click(ack);
    await user.click(screen.getByRole('button', { name: 'Revert' }));
    await waitFor(() => expect(onConfirmed).toHaveBeenCalledWith('op-r'));
    expect(calls.find(c => /\/confirm/.test(c.url))!.body).toMatchObject({ acknowledgedWarningIds: ['REVERT_FROM_FAILED'] });
  });
});
