import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { TopbarProvider } from '../contexts/TopbarContext';
import type { CloudAccount, JenkinsConfig } from '../types/accountManager';

const removeAccount = vi.fn();
const manager = {
  accounts: [] as CloudAccount[],
  githubConfigs: [] as { id: number; owner: string; repo: string }[],
  jenkinsConfigs: [] as JenkinsConfig[],
  isLoading: false,
  isGithubLoading: false,
  isJenkinsLoading: false,
  removeAccount,
  removeGitHubConfig: vi.fn(),
  removeJenkinsConfig: vi.fn(),
  verifyAccount: vi.fn(),
  updateBillingTable: vi.fn(),
};
vi.mock('../hooks/useAccountManager', () => ({ useAccountManager: () => manager }));
vi.mock('../hooks/useAppIntegrations', () => ({
  useAppIntegrations: () => ({
    slack: { connected: false }, gchat: { connected: false }, loading: false, busy: null,
    connectSlack: vi.fn(), connectGchat: vi.fn(), disconnect: vi.fn(), reload: vi.fn(),
  }),
}));
vi.mock('../api/autospottingApi', () => ({
  getDeletionCheck: vi.fn().mockResolvedValue({ blocking: [], stillConverted: [] }),
}));
vi.mock('goey-toast', () => ({ gooeyToast: { success: vi.fn(), error: vi.fn(), warning: vi.fn() } }));

import AccountManagerPage from './AccountManagerPage';

const renderPage = (path = '/account-manager') =>
  render(
    <MemoryRouter initialEntries={[path]}>
      <TopbarProvider>
        <AccountManagerPage />
      </TopbarProvider>
    </MemoryRouter>,
  );

const aws = (patch: Partial<CloudAccount> = {}): CloudAccount => ({
  id: '418273650921', dbId: 1, name: 'Xammer Production', provider: 'AWS', status: 'CONNECTED',
  access: 'read-write', awsBillingSource: 'OWN_CUR', externalId: '6f1c2d3e-aaaa-bbbb-cccc-1234567890ab',
  roleArn: 'arn:aws:iam::418273650921:role/XamOpsReadWriteRole', ...patch,
});

describe('AccountManagerPage', () => {
  beforeEach(() => {
    manager.accounts = [];
    manager.githubConfigs = [];
    manager.jenkinsConfigs = [];
    removeAccount.mockReset();
  });

  it('lists a GCP project without a billing table under Needs action, with its fix', () => {
    manager.accounts = [
      aws(),
      { id: 'xammer-analytics', dbId: 2, name: 'GCP Analytics', provider: 'GCP', status: 'CONNECTED', billingSource: 'OWN_EXPORT' },
    ];
    renderPage();

    const needs = screen.getByRole('region', { name: /1 connection needs action/i });
    expect(within(needs).getByText('GCP Analytics')).toBeInTheDocument();
    expect(within(needs).getByText(/Costs aren’t shown for this project/)).toBeInTheDocument();
    expect(within(needs).getByRole('button', { name: 'Set billing table' })).toBeInTheDocument();

    const table = screen.getByRole('table', { name: 'Cloud accounts' });
    const row = within(table).getByRole('button', { name: /GCP Analytics, open details/ }).closest('tr')!;
    expect(within(row).getByText('Action needed')).toBeInTheDocument();
    expect(within(row).getByText('Not set')).toBeInTheDocument();
  });

  it('filters the table and says how many rows are shown', async () => {
    manager.accounts = [
      aws(),
      aws({ id: '592018334760', dbId: 3, name: 'Xammer Staging', access: 'read-only' }),
      { id: '3f2c9a41-7d0e-4b6a-9c58-21e7b4a0d913', dbId: 4, name: 'Azure Enterprise', provider: 'Azure', status: 'CONNECTED', access: 'Read', azureCostExportConfigured: true },
    ];
    renderPage();
    expect(screen.getByText('Showing 3 of 3')).toBeInTheDocument();

    await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Access' }), 'read-only');
    expect(screen.getByText('Showing 2 of 3')).toBeInTheDocument();
    expect(screen.queryByText('Xammer Production')).not.toBeInTheDocument();

    await userEvent.type(screen.getByRole('searchbox', { name: 'Search connections' }), '3f2c');
    expect(screen.getByText('Showing 1 of 3')).toBeInTheDocument();
    expect(screen.getByText('Azure Enterprise')).toBeInTheDocument();
  });

  it('asks for the account name typed out before removing it', async () => {
    manager.accounts = [aws()];
    removeAccount.mockResolvedValue(true);
    renderPage();

    await userEvent.click(screen.getByRole('button', { name: /Xammer Production, open details/ }));
    const panel = await screen.findByRole('dialog', { name: 'Xammer Production' });
    expect(within(panel).getByText('arn:aws:iam::418273650921:role/XamOpsReadWriteRole')).toBeInTheDocument();
    await userEvent.click(within(panel).getByRole('button', { name: 'Remove' }));

    const dialog = await screen.findByRole('dialog', { name: 'Remove Xammer Production?' });
    expect(within(dialog).getByText(/invoices and agreements, including finalised ones/)).toBeInTheDocument();
    const confirm = within(dialog).getByRole('button', { name: 'Remove account' });
    expect(confirm).toBeDisabled();

    await userEvent.type(within(dialog).getByRole('textbox'), 'Xammer Production');
    expect(confirm).toBeEnabled();
    await userEvent.click(confirm);
    await waitFor(() => expect(removeAccount).toHaveBeenCalledWith(expect.objectContaining({ dbId: 1 })));
  });

  it('quarantines a blocked Jenkins server instead of linking to it', async () => {
    manager.jenkinsConfigs = [{
      id: 7, jenkinsUrl: 'https://jenkins.example.com', username: 'svc', connectionStatus: 'BLOCKED',
      statusMessage: 'Jenkins URL points to a blocked internal or metadata address.',
    }];
    renderPage('/account-manager?tab=cicd');

    const table = screen.getByRole('table', { name: 'CI/CD connections' });
    expect(within(table).getByText('Action needed')).toBeInTheDocument();
    expect(within(table).getByText(/blocked internal or metadata/)).toBeInTheDocument();

    await userEvent.click(within(table).getByRole('button', { name: /jenkins.example.com, open details/ }));
    const panel = await screen.findByRole('dialog', { name: 'jenkins.example.com' });
    expect(within(panel).getByText('Requests to this server are turned off')).toBeInTheDocument();
    expect(within(panel).queryByRole('link', { name: /Open Jenkins/ })).not.toBeInTheDocument();
  });

  it('quarantines an unsafe URL shape even with an older backend response', () => {
    manager.jenkinsConfigs = [{ id: 8, jenkinsUrl: 'http://xamops-service:8081/actuator/env?x=', username: 'svc' }];
    renderPage('/account-manager?tab=cicd');
    const table = screen.getByRole('table', { name: 'CI/CD connections' });
    expect(within(table).getByText('Action needed')).toBeInTheDocument();
    expect(within(table).getByText(/unsupported format/)).toBeInTheDocument();
  });

  it('keeps the Jenkins link for a healthy server', async () => {
    manager.jenkinsConfigs = [{ id: 9, jenkinsUrl: 'https://jenkins.example.com', username: 'svc', connectionStatus: 'SYNCED', lastSyncedAt: new Date().toISOString() }];
    renderPage('/account-manager?tab=cicd');

    await userEvent.click(screen.getByRole('button', { name: /jenkins.example.com, open details/ }));
    const panel = await screen.findByRole('dialog', { name: 'jenkins.example.com' });
    expect(within(panel).getByRole('link', { name: /Open Jenkins/ })).toHaveAttribute('href', 'https://jenkins.example.com');
  });

  it('offers one way to add a connection when there are none', () => {
    renderPage();
    expect(screen.getByText('No cloud accounts yet')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Add account' })).toHaveAttribute('href', '/add-account');
  });
});
