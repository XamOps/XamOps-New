import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, planDto, renderWithProviders, row } from './helpers';
vi.mock('../../../contexts/AccountContext', () => ({
  useAccounts: () => ({
    accounts: [{ id: '123456789012', dbId: 7, name: 'Prod', provider: 'AWS', status: 'CONNECTED' }],
    selectedAccountIds: ['123456789012'],
  }),
}));
import AutoSpottingPage from '../AutoSpottingPage';
import { useLocation } from 'react-router-dom';
afterEach(() => vi.unstubAllGlobals());
const cfg = {
  shellEnabled: true,
  dryRun: false,
  engagedSwitches: [],
  providers: { AWS: { enabled: true, conversionsEnabled: true, allowlistOnly: false, v2MutationsEnabled: true, beta: true } },
};
const detail = {
  group: row(),
  configMode: null,
  driftStatus: null,
  lastErrorCode: null,
  transitions: [],
  currentOperation: null,
};
const Search: React.FC = () => <output data-testid="search">{useLocation().search}</output>;
const instances = {
  groupKey: 'us-east-1/web-asg',
  asOf: '2026-11-17T10:00:00Z',
  summary: { total: 2, onDemand: 1, spot: 1, unknown: 0 },
  items: [
    { instanceId: 'i-od', instanceType: 'm5.large', lifecycle: 'ON_DEMAND', availabilityZone: 'us-east-1a',
      lifecycleState: 'InService', healthStatus: 'Healthy', launchTime: '2026-11-17T08:00:00Z', protectedFromScaleIn: false },
    { instanceId: 'i-spot', instanceType: 'm5a.large', lifecycle: 'SPOT', availabilityZone: 'us-east-1b',
      lifecycleState: 'InService', healthStatus: 'Healthy', launchTime: '2026-11-17T09:00:00Z', protectedFromScaleIn: false },
  ],
};
const longPlan = planDto({
  body: {
    current: { desired: 4 },
    target: {},
    diff: [
      { field: 'overrides', from: 'm5.large', to: 'm5.large,m5a.large,m6i.large,m6a.large,m5n.large,r5.large,m7i.large' },
      { field: 'onDemandBaseCapacity', from: '4', to: '1' },
    ],
    onDemandFloor: { baseCapacity: 1, onDemandCount: 2 },
    feeBasis: { contractId: null, reason: 'NO_CONTRACT' },
    revertPath: { program: 'REVERT', method: 'RESTORE_SNAPSHOT', exact: true },
    rollout: null,
    estimates: [],
  },
});
const mount = (route = '/autospotting?view=groups', groups = [row()]) => {
  return mountWith(route, groups);
};
const mountWith = (route: string, groups: ReturnType<typeof row>[]) => {
  const fx = installFetch([
    { match: /\/groups\/instances\?groupKey=/, responses: [{ body: instances }] },
    { method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: longPlan }] },
    { match: /\/v2\/config$/, responses: [{ body: cfg }] },
    {
      match: /\/accounts\/7\/groups$/,
      responses: [{ body: { items: groups, partial: false, failedLocations: [], asOf: '2026-11-17T00:00:00Z' } }],
    },
    { match: /\/accounts\/7\/groups\/g-1$/, responses: [{ body: detail }] },
  ]);
  const view = renderWithProviders(
    <>
      <AutoSpottingPage />
      <Search />
    </>,
    route,
  );
  return { ...view, ...fx };
};
describe('AutoSpotting detail drawer', () => {
  it('opens a labelled dialog from a row, focuses its close button and writes ?group=', async () => {
    mount();
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'web-asg' }));
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    expect(drawer).toHaveAttribute('aria-modal', 'true');
    expect(drawer).toHaveAttribute('aria-labelledby');
    // Every group shows all five tabs, and the drawer opens on Overview.
    expect(within(drawer).getAllByRole('tab').map(t => t.textContent)).toEqual(['Overview', 'Instances', 'Settings', 'Timeline', 'Savings']);
    expect(within(drawer).getByRole('tab', { name: 'Overview' })).toHaveAttribute('aria-selected', 'true');
    expect(within(drawer).getByRole('button', { name: 'Close' })).toHaveFocus();
    expect(screen.getByTestId('search')).toHaveTextContent('group=');
  });
  it('is 580px from lg up and a full-width sheet below it, and widens while a plan is reviewed', async () => {
    mount('/autospotting?view=groups&group=g-1');
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    expect(drawer).toHaveClass('lg:w-[min(580px,92vw)]', 'w-full');
    expect(drawer).not.toHaveClass('lg:w-[min(960px,92vw)]');
    await userEvent.click(within(drawer).getByRole('button', { name: 'Review plan' }));
    await within(drawer).findByText('What changes');
    expect(screen.getByRole('dialog', { name: /Review plan: web-asg/ })).toHaveClass('lg:w-[min(960px,92vw)]');
  });
  it('lists the instances of an unmanaged group by its key, with Spot and On-Demand marked', async () => {
    const { calls } = mount('/autospotting?view=groups&group=us-east-1%2Fweb-asg', [row({ id: null, state: 'ACTIVE', managed: true })]);
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    await user.click(within(drawer).getByRole('tab', { name: 'Instances' }));
    expect(await within(drawer).findByText('2 instances: 1 On-Demand, 1 Spot')).toBeInTheDocument();
    expect(within(drawer).getByRole('row', { name: /i-spot/ })).toHaveTextContent('Spot');
    expect(within(drawer).getByRole('row', { name: /i-od/ })).toHaveTextContent('On-Demand');
    expect(calls.find(c => c.url.includes('/groups/instances'))!.url).toMatch(
      /\/accounts\/7\/groups\/instances\?groupKey=us-east-1%2Fweb-asg$/,
    );
  });
  it('opens on load from ?group= and closes with the X, clearing the param and returning focus to the row', async () => {
    mount('/autospotting?view=groups&group=g-1');
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    await user.click(within(drawer).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByTestId('search')).not.toHaveTextContent('group=');
    expect(screen.getByRole('button', { name: 'web-asg' })).toHaveFocus();
  });
  it('closes on Escape and returns focus to the row that opened it', async () => {
    mount();
    const user = userEvent.setup();
    const opener = await screen.findByRole('button', { name: 'web-asg' });
    await user.click(opener);
    await screen.findByRole('dialog', { name: 'web-asg' });
    await user.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(opener).toHaveFocus();
    expect(screen.getByTestId('search')).not.toHaveTextContent('group=');
  });
  it('closes when the backdrop is clicked', async () => {
    mount('/autospotting?view=groups&group=g-1');
    const user = userEvent.setup();
    await screen.findByRole('dialog', { name: 'web-asg' });
    const backdrop = document.body.querySelector<HTMLElement>('div.fixed.inset-0[aria-hidden="true"]');
    await user.click(backdrop!);
    expect(screen.queryByRole('dialog')).toBeNull();
  });
  it('opens the plan inside the drawer; Escape goes back to the details and focus returns to the action', async () => {
    mount('/autospotting?view=groups&group=g-1');
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    const enable = within(drawer).getByRole('button', { name: 'Review plan' });
    await user.click(enable);
    // The same drawer now shows the plan view: no second modal layer.
    const planDrawer = await screen.findByRole('dialog', { name: /Review plan: web-asg/ });
    expect(planDrawer).toBe(drawer);
    expect(document.querySelector('[class*="z-[90]"]')).toBeNull();
    expect(screen.getAllByRole('dialog')).toHaveLength(1);
    expect(within(drawer).getByTestId('as-drawer-view')).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'Back to group details' })).toHaveFocus();
    expect(await within(drawer).findByText('What changes')).toBeInTheDocument();
    expect(within(drawer).getByRole('button', { name: 'Confirm' })).toBeInTheDocument();
    await user.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog', { name: /Review plan: web-asg/ })).toBeNull());
    expect(screen.getByRole('dialog', { name: 'web-asg' })).toBeInTheDocument();
    expect(screen.getByTestId('search')).toHaveTextContent('group=');
    await waitFor(() => expect(within(screen.getByRole('dialog')).getByRole('button', { name: 'Review plan' })).toHaveFocus());
    // A second Escape closes the drawer.
    await user.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });
  it('Back returns to the details and a backdrop click while reviewing does not drop the plan', async () => {
    mount('/autospotting?view=groups&group=g-1');
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    await user.click(within(drawer).getByRole('button', { name: 'Review plan' }));
    await within(drawer).findByText('What changes');
    const backdrop = document.body.querySelector<HTMLElement>('div.fixed.inset-0[aria-hidden="true"]');
    await user.click(backdrop!);
    expect(screen.getByRole('dialog', { name: /Review plan: web-asg/ })).toBeInTheDocument();
    await user.click(within(drawer).getByRole('button', { name: 'Back to group details' }));
    expect(await screen.findByRole('dialog', { name: 'web-asg' })).toBeInTheDocument();
    expect(within(screen.getByRole('dialog')).getByRole('tab', { name: 'Overview' })).toBeInTheDocument();
  });
  it('shows a long override list in the plan as wrapping chips with Field, Current and Target, never cut off', async () => {
    mount('/autospotting?view=groups&group=g-1');
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    await user.click(within(drawer).getByRole('button', { name: 'Review plan' }));
    const table = await within(drawer).findByRole('table', { name: 'Current and target configuration' });
    expect(within(table).getAllByRole('columnheader').map(h => h.textContent)).toEqual(['Field', 'Current', 'Target']);
    expect(table).toHaveClass('table-fixed');
    expect(table.parentElement).not.toHaveClass('overflow-x-auto');
    const chips = within(table).getAllByRole('listitem').map(li => li.textContent);
    expect(chips).toEqual(['m5.large', 'm5a.large', 'm6i.large', 'm6a.large', 'm5n.large', 'r5.large', 'm7i.large']);
    for (const cell of within(table).getAllByRole('cell')) {
      expect(cell).toHaveClass('break-words');
      expect(cell.className).not.toMatch(/truncate|whitespace-nowrap/);
    }
  });
  it('opens Switch back inside the drawer too', async () => {
    const managed = row({ state: 'ACTIVE', managed: true });
    mountWith('/autospotting?view=groups&group=g-1', [managed]);
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    await user.click(within(drawer).getByRole('button', { name: 'Switch back to On-Demand' }));
    expect(await screen.findByRole('dialog', { name: /Revert: web-asg/ })).toBe(drawer);
    expect(screen.getAllByRole('dialog')).toHaveLength(1);
  });
});
