import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import SetupTab from './SetupTab';
import { xampulseSetupApi } from '../../api/xampulseSetupApi';
import type { XpLogSource, XpSetupOverview } from '../../types/xampulse';

const mocks = vi.hoisted(() => ({
  accountId: vi.fn(),
  admin: vi.fn(),
  setup: vi.fn(),
  azure: vi.fn(),
  sources: vi.fn(),
}));

vi.mock('../../api/xampulseApi', () => ({ isXpDemo: () => false }));
vi.mock('../../api/xampulseSetupApi', () => ({
  xampulseSetupApi: {
    seedDemo: vi.fn(), setAppTracing: vi.fn(), setTraceHeaders: vi.fn(), saveSources: vi.fn(), setCollection: vi.fn(),
  },
}));
vi.mock('../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ effectiveAccountIds: [mocks.accountId()] }) }));
vi.mock('../../components/XamPulse/shell/useXamTabAccess', () => ({ useIsXpAdmin: () => mocks.admin() }));
vi.mock('../../hooks/xampulse/useXamPulseQueries', () => ({
  useXpAccounts: () => ({ data: [
    { cloudAccountId: 42, awsAccountId: '111122223333', name: 'Production', state: 'CONNECTED', demo: false },
    { cloudAccountId: 43, awsAccountId: '444455556666', name: 'Development', state: 'CONNECTED', demo: false },
    { cloudAccountId: 44, name: 'Azure prod', state: 'PLANNED', demo: false, provider: 'AZURE', azureSubscriptionId: '11111111-2222-3333-4444-555555555555' },
  ] }),
  useSetupOverview: () => mocks.setup(),
  useXpStatus: () => ({ data: { enabled: true, demoAvailable: false, azure: mocks.azure() } }),
  useUsage: () => ({ data: undefined, isLoading: false, error: null }),
  useAudit: () => ({ data: undefined, isLoading: false, error: null }),
  useInstanceCandidates: () => ({ data: undefined, isLoading: false, error: null }),
  useSources: () => mocks.sources(),
}));
vi.mock('../../components/XamPulse/setup/AddEc2Flow', () => ({
  AddEc2Flow: ({ accountId, overview, preselect, onClose }: { accountId: number; overview: XpSetupOverview; preselect: string[]; onClose: () => void }) => <section aria-label="Add EC2 flow"><span>{overview.instances.inScope} retained</span><span data-testid="add-preselect">{preselect.join(',')}</span><label>Account draft<input aria-label="Add account draft" defaultValue={accountId} /></label><button type="button" onClick={onClose}>Close add</button></section>,
}));
vi.mock('../../components/XamPulse/setup/ManageExistingEc2', () => ({
  ManageExistingEc2: ({ accountId, onClose }: { accountId: number; onClose: () => void }) => <section aria-label="Manage existing flow"><label>Account draft<input aria-label="Manage account draft" defaultValue={accountId} /></label><button type="button" onClick={onClose}>Close manage</button></section>,
}));
vi.mock('../../components/XamPulse/setup/AzureSetup', () => ({
  AzureSetup: ({ account }: { account: { cloudAccountId: number } }) => <section aria-label="Azure setup">{account.cloudAccountId}</section>,
}));
vi.mock('../../components/XamPulse/changes/ChangeEventsCard', () => ({
  ChangeEventsCard: ({ accountId, admin }: { accountId: number; admin: boolean }) => <section aria-label="Deploy and change events">{accountId}:{String(admin)}</section>,
}));
vi.mock('../../components/XamPulse/setup/HostSecurityCard', () => ({
  HostSecurityCard: ({ accountId, admin }: { accountId: number; admin: boolean }) => <section aria-label="Host security rules">{accountId}:{String(admin)}</section>,
}));
vi.mock('../../components/XamPulse/setup/OnboardingWizard', () => ({
  OnboardingWizard: ({ preselect }: { preselect: string[] }) => <section aria-label="First-time onboarding"><span data-testid="wizard-preselect">{preselect.join(',')}</span></section>,
  SnippetBlock: () => null,
}));

function overview(state: XpSetupOverview['state'] = 'CONNECTED'): XpSetupOverview {
  return {
    state, demo: false, homeRegion: 'us-east-1',
    regions: [{ region: 'us-east-1', candidateInstances: 7, stackState: 'OK', targetMode: 'TAG', covered: 6, reporting: 6, configured: true, targetInstanceIds: [], tagKey: 'XamPulse', tagValue: 'enabled' }],
    instances: { total: 7, ssmManaged: 7, inScope: 6, enrolled: 6, reporting: 6, notCovered: 1 }, coveragePct: 100, lastDataAt: null,
  };
}

function draw(path = '/xampulse/setup?view=connect') {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const tree = () => <QueryClientProvider client={client}><MemoryRouter initialEntries={[path]}><Routes><Route path="/xampulse/setup" element={<SetupTab />} /></Routes></MemoryRouter></QueryClientProvider>;
  const rendered = render(tree());
  return () => rendered.rerender(tree());
}

beforeEach(() => {
  mocks.accountId.mockReturnValue(42);
  mocks.admin.mockReturnValue(true);
  mocks.azure.mockReturnValue(false);
  mocks.setup.mockReturnValue({ data: overview(), isLoading: false, error: null, refetch: vi.fn() });
  mocks.sources.mockReturnValue({ data: undefined, isLoading: false, error: null, refetch: vi.fn() });
  vi.mocked(xampulseSetupApi.saveSources).mockReset().mockResolvedValue([]);
});
afterEach(() => cleanup());

describe('SetupTab EC2 target actions', () => {
  it('separates additive, replacement, and disconnect controls', async () => {
    draw();
    expect(await screen.findByRole('button', { name: 'Add EC2' })).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Manage existing' })).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Disconnect' })).toBeEnabled();
    expect(screen.queryByText('Change what is monitored')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Add EC2' }));
    expect(screen.getByRole('region', { name: 'Add EC2 flow' })).toHaveTextContent('6 retained');
    fireEvent.click(screen.getByRole('button', { name: 'Close add' }));
    expect(await screen.findByRole('button', { name: 'Manage existing' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Manage existing' }));
    expect(screen.getByRole('region', { name: 'Manage existing flow' })).toBeInTheDocument();
  });

  it('routes connected Infrastructure selections into Add EC2 without opening replacement management', async () => {
    const first = 'i-00000000000000007';
    const second = 'i-00000000000000008';
    draw(`/xampulse/setup?view=connect&enable=${first},${second}`);

    expect(await screen.findByRole('region', { name: 'Add EC2 flow' })).toBeInTheDocument();
    expect(screen.getByTestId('add-preselect')).toHaveTextContent(`${first},${second}`);
    expect(screen.queryByRole('region', { name: 'Manage existing flow' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'First-time onboarding' })).toBeNull();
  });

  it('keeps Infrastructure preselection in the full wizard for first-time setup', async () => {
    const selected = 'i-00000000000000007';
    mocks.setup.mockReturnValue({ data: overview('PLANNED'), isLoading: false, error: null, refetch: vi.fn() });
    draw(`/xampulse/setup?view=connect&enable=${selected}`);

    expect(await screen.findByRole('region', { name: 'First-time onboarding' })).toBeInTheDocument();
    expect(screen.getByTestId('wizard-preselect')).toHaveTextContent(selected);
    expect(screen.queryByRole('region', { name: 'Add EC2 flow' })).toBeNull();
  });

  it('remounts additive and replacement drafts when the selected account changes', async () => {
    const rerenderSetup = draw();
    fireEvent.click(await screen.findByRole('button', { name: 'Add EC2' }));
    fireEvent.change(screen.getByRole('textbox', { name: 'Add account draft' }), { target: { value: 'stale account 42 selection' } });

    mocks.accountId.mockReturnValue(43);
    rerenderSetup();
    expect(screen.getByRole('textbox', { name: 'Add account draft' })).toHaveValue('43');

    fireEvent.click(screen.getByRole('button', { name: 'Close add' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Manage existing' }));
    fireEvent.change(screen.getByRole('textbox', { name: 'Manage account draft' }), { target: { value: 'stale account 43 replacement' } });

    mocks.accountId.mockReturnValue(42);
    rerenderSetup();
    expect(screen.getByRole('textbox', { name: 'Manage account draft' })).toHaveValue('42');
  });

  it('offers Reconnect for a disconnected account and keeps Add and Manage unavailable', async () => {
    mocks.setup.mockReturnValue({ data: overview('DISCONNECTED'), isLoading: false, error: null, refetch: vi.fn() });
    draw('/xampulse/setup?view=connect&enable=i-00000000000000007');

    expect(await screen.findByRole('button', { name: 'Reconnect' })).toBeEnabled();
    expect(screen.queryByRole('button', { name: 'Add EC2' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Manage existing' })).toBeNull();
    expect(screen.getByRole('note')).toHaveTextContent(/Reconnect the account before adding EC2 instances/);
    expect(screen.queryByRole('region', { name: 'Add EC2 flow' })).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Reconnect' }));
    expect(await screen.findByRole('region', { name: 'First-time onboarding' })).toBeInTheDocument();
  });

  it('disables target changes while the account is deploying, including deep links', async () => {
    const deploying = overview('DEPLOYING');
    deploying.regions[0].stackState = 'DEPLOYING';
    mocks.setup.mockReturnValue({ data: deploying, isLoading: false, error: null, refetch: vi.fn() });
    draw('/xampulse/setup?view=connect&enable=i-00000000000000007');

    expect(await screen.findByRole('button', { name: 'Add EC2' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Manage existing' })).toBeDisabled();
    expect(screen.getByRole('note')).toHaveTextContent(/Wait for the account stack deployment to finish/);
    expect(screen.queryByRole('region', { name: 'Add EC2 flow' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'Manage existing flow' })).toBeNull();
  });

  it('blocks Add for an existing failed stack and links to repair it instead of creating another', async () => {
    const failed = overview('CONNECTED');
    failed.regions[0].stackState = 'FAILED';
    mocks.setup.mockReturnValue({ data: failed, isLoading: false, error: null, refetch: vi.fn() });
    draw();

    expect(await screen.findByRole('button', { name: 'Add EC2' })).toBeDisabled();
    expect(screen.getByRole('note')).toHaveTextContent(/Repair or delete the failed existing stack/);
    expect(screen.getByRole('link', { name: 'Open the existing stack list.' })).toHaveAttribute('href', expect.stringContaining('cloudformation'));
    expect(screen.queryByRole('region', { name: 'Add EC2 flow' })).toBeNull();
  });

  it('does not let a non-admin deep link bypass the gated controls', async () => {
    mocks.admin.mockReturnValue(false);
    draw('/xampulse/setup?view=connect&enable=i-00000000000000007');

    expect(await screen.findByRole('button', { name: 'Add EC2' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Manage existing' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Disconnect' })).toBeDisabled();
    expect(screen.queryByRole('region', { name: 'Add EC2 flow' })).toBeNull();
  });
});

describe('SetupTab for an Azure subscription', () => {
  it('shows the Azure setup instead of the AWS onboarding, without Storage or Trust', async () => {
    mocks.accountId.mockReturnValue(44);
    draw('/xampulse/setup?view=connect&enable=i-00000000000000007');

    expect(await screen.findByRole('region', { name: 'Azure setup' })).toHaveTextContent('44');
    expect(screen.queryByRole('region', { name: 'First-time onboarding' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'Add EC2 flow' })).toBeNull();
    const sections = screen.getByRole('group', { name: 'Setup sections' });
    expect(sections).not.toHaveTextContent('Storage');
    expect(sections).not.toHaveTextContent('Trust');
    expect(sections).toHaveTextContent('Agents');
  });

  it('falls back to Connect when a link asks an Azure subscription for an AWS-only section', async () => {
    mocks.accountId.mockReturnValue(44);
    draw('/xampulse/setup?view=storage');
    expect(await screen.findByRole('region', { name: 'Azure setup' })).toBeInTheDocument();
  });

  it('keeps every section for an AWS account', async () => {
    draw();
    const sections = await screen.findByRole('group', { name: 'Setup sections' });
    expect(sections).toHaveTextContent('Storage');
    expect(sections).toHaveTextContent('Trust');
  });

  it('names Azure subscriptions in the account hint only while the server has Azure on', () => {
    mocks.accountId.mockReturnValue(99);
    draw();
    expect(screen.getByText('Choose an AWS account in the bar above.')).toBeInTheDocument();
    cleanup();
    mocks.azure.mockReturnValue(true);
    draw();
    expect(screen.getByText('Choose an AWS account or Azure subscription in the bar above.')).toBeInTheDocument();
  });
});

describe('SetupTab log sources', () => {
  const saved = (list: XpLogSource[]) => mocks.sources.mockReturnValue({ data: list, isLoading: false, error: null, refetch: vi.fn() });
  const SYSTEM: XpLogSource = { id: 1, kind: 'SYSTEM', paths: [], enabled: true, redaction: [] };

  it('offers Docker to an Azure subscription, whose plan saves only SYSTEM, and saves it switched on', async () => {
    mocks.accountId.mockReturnValue(44);
    saved([SYSTEM]);
    draw('/xampulse/setup?view=sources');

    const docker = await screen.findByRole('checkbox', { name: 'Enable DOCKER source' });
    expect(docker).not.toBeChecked();
    expect(screen.getByText('Docker container logs and container metrics')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save changes' })).toBeNull();

    fireEvent.click(docker);
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(xampulseSetupApi.saveSources).toHaveBeenCalledTimes(1));
    expect(vi.mocked(xampulseSetupApi.saveSources).mock.calls[0]).toEqual([44, [
      SYSTEM,
      { kind: 'DOCKER', paths: [], enabled: true, redaction: [] },
    ]]);
  });

  it('shows a saved Docker source once, as it was saved', async () => {
    saved([SYSTEM, { id: 2, kind: 'DOCKER', paths: [], enabled: true, redaction: [] }]);
    draw('/xampulse/setup?view=sources');

    expect(await screen.findByRole('checkbox', { name: 'Enable DOCKER source' })).toBeChecked();
    expect(screen.getAllByRole('checkbox', { name: /^Enable DOCKER/ })).toHaveLength(1);
  });

  it('with nothing saved shows SYSTEM on, as the agent collects it, so switching Docker on keeps system logs', async () => {
    saved([]);
    draw('/xampulse/setup?view=sources');

    expect(await screen.findByRole('checkbox', { name: 'Enable SYSTEM source' })).toBeChecked();
    expect(screen.getByText('System logs and journald')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Enable DOCKER source' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    await waitFor(() => expect(xampulseSetupApi.saveSources).toHaveBeenCalledTimes(1));
    expect(vi.mocked(xampulseSetupApi.saveSources).mock.calls[0][1].map((s) => [s.kind, s.enabled])).toEqual([['SYSTEM', true], ['DOCKER', true]]);
  });

  it('keeps showing the paths of a custom source', async () => {
    saved([SYSTEM, { id: 3, kind: 'CUSTOM', paths: ['/var/log/app/*.log'], enabled: true, redaction: [] }]);
    draw('/xampulse/setup?view=sources');

    expect(await screen.findByRole('checkbox', { name: 'Enable CUSTOM source /var/log/app/*.log' })).toBeChecked();
    expect(screen.getByText('/var/log/app/*.log')).toBeInTheDocument();
  });
  it('shows the deploy and change events card for the selected account after the APM card', async () => {
    saved([SYSTEM]);
    draw('/xampulse/setup?view=sources');
    const card = await screen.findByRole('region', { name: 'Deploy and change events' });
    expect(card).toHaveTextContent('42:true');
    const apm = screen.getByText('Application traces (APM)');
    expect(apm.compareDocumentPosition(card) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });
});
