import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AzureSetup, cannotPlan, planOf } from './AzureSetup';
import type { XpAccountRef, XpAzureSetup, XpAzureVm } from '../../../types/xampulse';

const mocks = vi.hoisted(() => ({ azurePlan: vi.fn(), useAzureSetup: vi.fn() }));
vi.mock('../../../api/xampulseSetupApi', () => ({ xampulseSetupApi: { azurePlan: mocks.azurePlan } }));
vi.mock('../../../hooks/xampulse/useXamPulseQueries', () => ({ useAzureSetup: mocks.useAzureSetup }));

const SUB = '11111111-2222-3333-4444-555555555555';
const vmId = (n: number): string => `aaaaaaaa-0000-0000-0000-${n.toString().padStart(12, '0')}`;
const account: XpAccountRef = { cloudAccountId: 8, name: 'Azure prod', state: 'PLANNED', demo: false, provider: 'AZURE', azureSubscriptionId: SUB };

function vm(n: number, patch: Partial<XpAzureVm> = {}): XpAzureVm {
  return {
    hostId: `az-${vmId(n)}`, vmId: vmId(n), name: `web-${n}`, resourceGroup: 'rg-app', location: 'centralindia', size: 'Standard_B2s',
    osType: 'Linux', powerState: 'running', planned: false, agent: { status: 'NONE' },
    portalUrl: `https://portal.azure.com/#@tenant/resource/subscriptions/${SUB}/resourceGroups/rg-app/providers/Microsoft.Compute/virtualMachines/web-${n}/overview`,
    ...patch,
  };
}

function setup(patch: Partial<XpAzureSetup> = {}): XpAzureSetup {
  return {
    state: 'PLANNED', subscriptionId: SUB, listedAt: new Date(Date.now() - 60_000).toISOString(), listComplete: true, agentRelease: '1.9.0',
    vms: [vm(1, { planned: true, agent: { status: 'ACTIVE', version: '1.9.0', lastSeenAt: new Date().toISOString() } }), vm(2), vm(3, { osType: 'Windows', name: 'win-3' })],
    commands: {
      scriptUrl: 'https://uat.example.com/agentinstall/xampulse-azure.sh',
      cloudShell: `az account set --subscription '${SUB}'\nfor vm in 'rg-app/web-1'; do echo "== \${vm}"; done`,
      onVm: "curl -fsSL 'https://uat.example.com/agentinstall/xampulse-azure.sh' -o xampulse-azure.sh && sudo bash xampulse-azure.sh",
      uninstall: 'sudo systemctl disable --now xampulse-recheck.timer',
    },
    ...patch,
  };
}

let data: XpAzureSetup;
const refetch = vi.fn();

function view(admin = true, onDisconnect = vi.fn()) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(<QueryClientProvider client={client}><AzureSetup account={account} admin={admin} onDisconnect={onDisconnect} /></QueryClientProvider>);
}

beforeEach(() => {
  data = setup();
  mocks.useAzureSetup.mockImplementation(() => ({ data, isLoading: false, error: null, refetch }));
  mocks.azurePlan.mockReset();
});
afterEach(cleanup);

describe('AzureSetup', () => {
  it('lists the VMs with their plan, agent and portal link', () => {
    view();
    const rows = within(screen.getByRole('table', { name: 'VMs in this subscription' })).getAllByRole('row').slice(1);
    expect(rows).toHaveLength(3);
    expect(within(rows[0]).getByRole('checkbox', { name: 'Watch web-1' })).toBeChecked();
    expect(within(rows[0]).getByText('reporting')).toBeInTheDocument();
    expect(within(rows[0]).getByRole('link', { name: 'Open web-1 in the Azure portal' })).toHaveAttribute('href', expect.stringContaining('portal.azure.com'));
    expect(within(rows[1]).getByRole('checkbox', { name: 'Watch web-2' })).not.toBeChecked();
    expect(screen.getByText('1 VM in the plan · 1 reporting.')).toBeInTheDocument();
  });

  it('never lets a Windows VM into the plan', () => {
    view();
    const box = screen.getByRole('checkbox', { name: 'Watch win-3' });
    expect(box).toBeDisabled();
    expect(box).toHaveAttribute('title', 'XamPulse runs on Linux VMs for now.');
    expect(screen.getByText('Not supported yet')).toBeInTheDocument();
  });

  it('saves exactly the ticked VMs and shows the commands', async () => {
    mocks.azurePlan.mockResolvedValue(setup());
    view();
    const save = screen.getByRole('button', { name: 'Save plan' });
    expect(save).toBeDisabled();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Watch web-2' }));
    expect(screen.getByText('2 VMs ticked. Save the plan to keep the change.')).toBeInTheDocument();
    fireEvent.click(save);
    await waitFor(() => expect(mocks.azurePlan).toHaveBeenCalledWith(8, [vmId(1), vmId(2)]));
    expect(screen.getByLabelText('Azure Cloud Shell')).toHaveTextContent(`az account set --subscription '${SUB}'`);
    expect(screen.getByLabelText('On one VM')).toHaveTextContent('sudo bash xampulse-azure.sh');
  });

  it('refuses an empty plan and points to Disconnect', () => {
    view();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Watch web-1' }));
    const save = screen.getByRole('button', { name: 'Save plan' });
    expect(save).toBeDisabled();
    expect(save).toHaveAttribute('title', 'Tick at least one VM. To stop watching every VM, disconnect instead.');
  });

  it('shows the server\'s refusal', async () => {
    mocks.azurePlan.mockRejectedValue(new Error('web-2 is not a VM of this subscription, as Azure listed it.'));
    view();
    fireEvent.click(screen.getByRole('checkbox', { name: 'Watch web-2' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save plan' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('web-2 is not a VM of this subscription, as Azure listed it.');
  });

  it('names the planned VMs the Cloud Shell command leaves out', () => {
    data = setup();
    data.commands = { ...data.commands!, notInCommand: [vmId(4)] };
    view();
    expect(screen.getByText(vmId(4))).toBeInTheDocument();
    expect(screen.getByText(/Run the command below on that VM\./)).toBeInTheDocument();
  });

  it('offers only the one-VM command when no planned VM can be named in Cloud Shell', () => {
    data = setup();
    data.commands = { ...data.commands!, cloudShell: undefined, notInCommand: [vmId(1)] };
    view();
    expect(screen.queryByLabelText('Azure Cloud Shell')).not.toBeInTheDocument();
    expect(screen.getByText(/There is no Cloud Shell command yet/)).toBeInTheDocument();
    expect(screen.getByLabelText('On one VM')).toBeInTheDocument();
  });

  it('says plainly that nothing installs while the server names no Azure release', () => {
    data = setup({ agentRelease: undefined });
    view();
    expect(screen.getByText('Nothing installs yet.')).toBeInTheDocument();
  });

  it('shows a failed read in XamOps\' words and keeps the last list', () => {
    data = setup({ problem: { code: 'ACCESS', message: 'The app registration cannot list VMs. Give it the Reader role on the subscription.' } });
    view();
    const alert = screen.getByRole('alert');
    expect(alert).toHaveTextContent('XamOps could not read this subscription\'s VMs.');
    expect(alert).toHaveTextContent('Give it the Reader role on the subscription.');
    expect(screen.getAllByRole('row')).toHaveLength(4);
  });

  it('says the list is on its way before the first read', () => {
    data = setup({ listedAt: undefined, vms: [], commands: undefined });
    view();
    expect(screen.getByRole('status')).toHaveTextContent('XamOps is reading this subscription\'s VMs from Azure.');
    expect(screen.queryByRole('button', { name: 'Disconnect' })).not.toBeInTheDocument();
  });

  it('keeps a planned VM Azure no longer lists, so it can be taken out', () => {
    data = setup({ vms: [vm(1, { planned: true }), vm(4, { planned: true, name: undefined, resourceGroup: undefined, size: undefined, osType: undefined, powerState: undefined, portalUrl: undefined })] });
    view();
    const box = screen.getByRole('checkbox', { name: `Watch ${vmId(4)}` });
    expect(box).toBeChecked();
    expect(box).toBeEnabled();
    expect(screen.getByText('Azure no longer lists this VM. Untick it to take it out of the plan.')).toBeInTheDocument();
  });

  it('is read-only for a viewer', () => {
    view(false);
    expect(screen.queryByRole('button', { name: 'Save plan' })).not.toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: 'Watch web-2' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Disconnect' })).toBeDisabled();
  });

  it('offers Disconnect to an administrator', () => {
    const onDisconnect = vi.fn();
    view(true, onDisconnect);
    fireEvent.click(screen.getByRole('button', { name: 'Disconnect' }));
    expect(onDisconnect).toHaveBeenCalled();
  });
});

describe('plan rules', () => {
  it('keeps the list order and starts from the saved plan', () => {
    const s = setup();
    expect(planOf(s, null)).toEqual([vmId(1)]);
    expect(planOf(s, new Set([vmId(2), vmId(1)]))).toEqual([vmId(1), vmId(2)]);
  });
  it('says why a VM cannot be ticked', () => {
    expect(cannotPlan(vm(1), true)).toBeUndefined();
    expect(cannotPlan(vm(1, { osType: 'Windows' }), true)).toBe('XamPulse runs on Linux VMs for now.');
    expect(cannotPlan(vm(1, { osType: undefined }), true)).toBe('XamPulse runs on Linux VMs for now.');
    expect(cannotPlan(vm(1, { planned: true, osType: 'Windows' }), true)).toBeUndefined();
    expect(cannotPlan(vm(1), false)).toBe('Only administrators can change which VMs XamPulse watches.');
  });
});
