import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import KytteCustomersAdmin from '../KytteCustomersAdmin';
import type { CustomerDetail, Overview } from '../../../api/kytteAdminApi';

const api = vi.hoisted(() => ({
  overview: vi.fn(), customer: vi.fn(), create: vi.fn(), update: vi.fn(), remove: vi.fn(),
  createKey: vi.fn(), revokeKey: vi.fn(), linkKey: vi.fn(), createGroup: vi.fn(), setGroupId: vi.fn(), inviteMember: vi.fn(),
}));

vi.mock('../../../api/kytteAdminApi', async importOriginal => {
  const real = await importOriginal<typeof import('../../../api/kytteAdminApi')>();
  return { ...real, kytteAdmin: api };
});

const caps = {
  createKey: true, revokeKey: true, createGroup: false, assignKeyToGroup: false, inviteMember: false,
  waitingOn: { createGroup: 'POST /v2/groups', assignKeyToGroup: 'POST /v2/agent-keys with group_id', inviteMember: 'POST /v2/groups/{id}/members' },
};

const acme = {
  id: 1, name: 'Acme Retail', awsAccountId: '318204771930', contactEmail: null, plan: 'GROWTH' as const, status: 'ACTIVE' as const,
  agentLimit: 10, activeKeys: 1, groupState: 'NOT_CREATED' as const, kytteGroupId: null, lastUsedAt: null, createdAt: null,
  onboarding: { customer: true, group: false, key: true, sending: false },
};

const overview: Overview = { kytteConfigured: true, kytteError: null, ingestUrl: 'https://connect.kytte.ai', capabilities: caps, customers: [acme], unlinkedKeys: [] };

const detail: CustomerDetail = {
  ...acme, kytteError: null, capabilities: caps,
  keys: [{ id: 7, name: 'support-agent', prefix: 'kyt_a_abc', agentName: 'support-agent', createdAt: null, revokedAt: null, lastUsedAt: null, inKytte: true }],
  setup: { ingestUrl: 'https://connect.kytte.ai', agentName: 'support-agent', install: 'pip install aigie==0.14.4', env: 'KYTTE_URL=https://connect.kytte.ai', python: 'from aigie import Aigie' },
};

const openCustomer = async () => {
  const user = userEvent.setup();
  const onNotice = vi.fn();
  render(<KytteCustomersAdmin onNotice={onNotice} />);
  await user.click(await screen.findByText('Acme Retail'));
  await screen.findByRole('tablist');
  return { user, onNotice };
};

beforeEach(() => {
  Object.values(api).forEach(f => f.mockReset());
  api.overview.mockResolvedValue(overview);
  api.customer.mockResolvedValue(detail);
});

describe('KytteCustomersAdmin', () => {
  it('lists customers with their onboarding progress and key use', async () => {
    render(<KytteCustomersAdmin onNotice={vi.fn()} />);
    const row = (await screen.findByText('Acme Retail')).closest('tr')!;
    expect(within(row).getByText('2 of 4')).toBeInTheDocument();
    expect(within(row).getByText('1 / 10')).toBeInTheDocument();
    expect(within(row).getByText('Not linked')).toBeInTheDocument();
  });

  it('issues a key only after the confirm, and shows the key once', async () => {
    api.createKey.mockResolvedValue({
      key: { ...detail.keys[0], id: 8, name: 'billing-bot' }, secret: 'kyt_a_secret_value', groupAssigned: false,
      setup: { ...detail.setup, env: 'KYTTE_TOKEN=kyt_a_secret_value' },
    });
    const { user, onNotice } = await openCustomer();
    await user.click(screen.getByRole('tab', { name: /Agent keys/ }));
    await user.type(screen.getByPlaceholderText('support-agent'), 'billing-bot');
    await user.click(screen.getByRole('button', { name: /Issue key/ }));
    const dialog = screen.getByRole('dialog');
    expect(api.createKey).not.toHaveBeenCalled();
    await user.click(within(dialog).getByRole('button', { name: 'Issue key' }));
    await waitFor(() => expect(api.createKey).toHaveBeenCalledWith(1, 'billing-bot', ''));
    expect(await screen.findByText('kyt_a_secret_value')).toBeInTheDocument();
    expect(onNotice).toHaveBeenCalledWith('Key billing-bot issued');
    expect(screen.getByText(/Waiting on Kytte: POST \/v2\/agent-keys with group_id/)).toBeInTheDocument();
  });

  it('asks before revoking a key', async () => {
    api.revokeKey.mockResolvedValue(null);
    const { user } = await openCustomer();
    await user.click(screen.getByRole('tab', { name: /Agent keys/ }));
    await user.click(screen.getByRole('button', { name: 'Revoke' }));
    const dialog = screen.getByRole('dialog');
    expect(within(dialog).getByText(/cannot be undone/)).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(api.revokeKey).not.toHaveBeenCalled();
    await user.click(screen.getByRole('button', { name: 'Revoke' }));
    await user.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Revoke key' }));
    await waitFor(() => expect(api.revokeKey).toHaveBeenCalledWith(1, 7));
  });

  it('shows group creation as waiting on Kytte and lets an admin record a group made in Kytte', async () => {
    api.setGroupId.mockResolvedValue({ ...detail, kytteGroupId: 'ed6cbb98-ad9c', groupState: 'LINKED' });
    const { user } = await openCustomer();
    await user.click(screen.getByRole('tab', { name: 'Kytte group' }));
    expect(screen.getByText(/Waiting on Kytte: POST \/v2\/groups$/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Create group in Kytte' })).not.toBeInTheDocument();
    await user.type(screen.getByPlaceholderText('ed6cbb98-...'), 'ed6cbb98-ad9c');
    await user.click(screen.getByRole('button', { name: 'Save group id' }));
    await waitFor(() => expect(api.setGroupId).toHaveBeenCalledWith(1, 'ed6cbb98-ad9c'));
  });

  it('adds a customer to XamOps', async () => {
    api.create.mockResolvedValue({ ...detail, id: 2, name: 'Globex Health' });
    const user = userEvent.setup();
    const onNotice = vi.fn();
    render(<KytteCustomersAdmin onNotice={onNotice} />);
    await screen.findByText('Acme Retail');
    await user.click(screen.getByRole('button', { name: /Add customer/ }));
    await user.type(screen.getByLabelText(/Customer name/), 'Globex Health');
    await user.click(screen.getByRole('button', { name: 'Save customer' }));
    await waitFor(() => expect(api.create).toHaveBeenCalledWith({ name: 'Globex Health', awsAccountId: '', contactEmail: '', plan: 'STARTER' }));
    expect(onNotice).toHaveBeenCalledWith('Globex Health added as a trial customer');
  });
});
