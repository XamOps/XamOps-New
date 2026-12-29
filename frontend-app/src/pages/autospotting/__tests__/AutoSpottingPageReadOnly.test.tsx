import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders, row } from './helpers';
import { asConn } from '../components/__tests__/asConnectionFixture';
vi.mock('../../../contexts/AccountContext', () => ({
  useAccounts: () => ({
    accounts: [{ id: '123456789012', dbId: 7, name: 'Prod', provider: 'AWS', status: 'CONNECTED' }],
    selectedAccountIds: ['123456789012'],
  }),
}));
import AutoSpottingPage from '../AutoSpottingPage';
afterEach(() => vi.unstubAllGlobals());
const config = {
  shellEnabled: true, dryRun: false, engagedSwitches: [],
  providers: { AWS: { enabled: true, conversionsEnabled: true, allowlistOnly: false, v2MutationsEnabled: true, beta: true } },
};
const readOnly = { id: 'b', code: 'READ_ONLY_CONNECTION', text: 'This account is connected read-only' };
const groups = {
  items: [
    row({ id: 'g-1', name: 'web-asg', groupKey: 'us-east-1/web-asg', state: 'UNMANAGED', enableAllowed: false, monthlySavings: 450, blockers: [readOnly] }),
    row({ id: 'g-2', name: 'nodes-asg', groupKey: 'us-east-1/nodes-asg', state: 'UNMANAGED', enableAllowed: false, monthlySavings: 300, blockers: [readOnly, { id: 'c', code: 'KUBERNETES_NODES', text: 'Kubernetes node group' }] }),
  ],
  partial: false, failedLocations: [], asOf: '2026-11-17T00:00:00Z',
};
const mount = (route: string) => {
  installFetch([
    { match: /\/v2\/config$/, responses: [{ body: config }] },
    { match: /\/accounts\/7\/as-connection$/, responses: [{ body: asConn() }] },
    { match: /\/accounts\/7\/groups$/, responses: [{ body: groups }] },
  ]);
  return renderWithProviders(<AutoSpottingPage />, route);
};
describe('AutoSpottingPage on a read-only account that can enable AutoSpotting only', () => {
  it('shows the setup panel on Overview and no KPIs, charts or savings', async () => {
    mount('/autospotting');
    expect(await screen.findByRole('region', { name: 'Enable AutoSpotting only' })).toBeInTheDocument();
    expect(screen.queryByTestId('kpi-row')).toBeNull();
    expect(screen.queryByTestId('overview')).toBeNull();
    expect(screen.queryByText(/Could save|450|300/)).toBeNull();
  });
  it('shows the preview table on Groups: each group keeps its own reason, no read-only wording, no savings', async () => {
    mount('/autospotting?view=groups');
    await screen.findByText(/Preview\. Enable AutoSpotting only to change these/);
    expect(screen.queryByRole('region', { name: 'Enable AutoSpotting only' })).toBeNull();
    expect(screen.queryByText(/connected read-only/)).toBeNull();
    expect(screen.queryByText(/Could save/)).toBeNull();
    expect(within(screen.getByRole('row', { name: /web-asg/ })).getByText('Not on Spot yet. Enable AutoSpotting only to turn it on.')).toBeInTheDocument();
    expect(within(screen.getByRole('row', { name: /nodes-asg/ })).getByText('Kubernetes node groups are managed by nk8.')).toBeInTheDocument();
  });
});

describe('AutoSpotting-only connection menu and update guide', () => {
  const caps = { applicable: true, templateVersion: 'as-1', latestVersion: 'as-2', updateRequired: true, missing: [{ code: 'X', label: 'a new action' }] };
  const mountConnected = (canManage: boolean) => {
    const only = asConn({ access: 'AUTOSPOTTING_ONLY', state: 'CONNECTED', canManage, updateRequired: true, templateVersion: 'as-1' });
    return installFetch([
      { match: /\/v2\/config$/, responses: [{ body: config }] },
      { match: /\/accounts\/7\/as-connection$/, responses: [{ body: only }] },
      { match: /\/accounts\/7\/as-connection\/update-guide$/, responses: [{ body: { consoleUrl: 'https://console.aws.amazon.com/u', templateUrl: 't', currentVersion: 'as-1', latestVersion: 'as-2', parametersToKeep: [] } }] },
      { match: /\/accounts\/7\/stack-capabilities$/, responses: [{ body: caps }] },
      { match: /\/accounts\/7\/groups$/, responses: [{ body: groups }] },
    ]);
  };
  it('does not ask for the update guide when the user cannot manage the connection', async () => {
    const { calls } = mountConnected(false);
    renderWithProviders(<AutoSpottingPage />, '/autospotting');
    await screen.findByText('Update available');
    expect(calls.some(c => /update-guide/.test(c.url))).toBe(false);
  });
  it('asks for the update guide when the user can manage it, and offers Rotate ExternalId', async () => {
    const { calls } = mountConnected(true);
    renderWithProviders(<AutoSpottingPage />, '/autospotting');
    expect(await screen.findByRole('link', { name: 'Update' })).toHaveAttribute('href', 'https://console.aws.amazon.com/u');
    expect(calls.some(c => /update-guide/.test(c.url))).toBe(true);
  });
  it('shows the menu with Rotate ExternalId and Disconnect while the role is missing', async () => {
    installFetch([
      { match: /\/v2\/config$/, responses: [{ body: config }] },
      { match: /\/accounts\/7\/as-connection$/, responses: [{ body: asConn({ state: 'ROLE_MISSING', canManage: true }) }] },
      { match: /\/accounts\/7\/groups$/, responses: [{ body: groups }] },
    ]);
    renderWithProviders(<AutoSpottingPage />, '/autospotting');
    await screen.findByRole('region', { name: 'Enable AutoSpotting only' });
    await userEvent.click(await screen.findByRole('button', { name: 'AutoSpotting menu' }));
    expect(screen.getByRole('menuitem', { name: 'Rotate ExternalId' })).toBeInTheDocument();
    expect(screen.getByRole('menuitem', { name: 'Disconnect AutoSpotting' })).toBeInTheDocument();
  });
});
