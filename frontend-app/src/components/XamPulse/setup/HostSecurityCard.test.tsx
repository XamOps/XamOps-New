import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { HostSecurityCard } from './HostSecurityCard';
import { xampulseHostSecurityApi } from '../../../api/xampulseHostSecurityApi';
import { XpApiError } from '../../../api/xampulseErrors';
import type { XpHostSecurity } from '../../../types/xampulse';

vi.mock('../../../api/xampulseApi', async () => {
  const errors = await vi.importActual<typeof import('../../../api/xampulseErrors')>('../../../api/xampulseErrors');
  return { isXpDemo: () => false, XpApiError: errors.XpApiError };
});
vi.mock('../../../api/xampulseHostSecurityApi', () => ({
  xampulseHostSecurityApi: { get: vi.fn(), saveAllowList: vi.fn() },
}));

const api = vi.mocked(xampulseHostSecurityApi);
const MASKED = 'An account redaction rule masks IP addresses in logs, so SSH brute force, login after failures and password login from the internet cannot be judged on this account.';

const view = (over: Partial<XpHostSecurity> = {}): XpHostSecurity => ({
  enabled: true,
  notificationsEnabled: false,
  rules: [
    { key: 'ssh-brute-force', title: 'SSH brute force from one address', severity: 'HIGH' },
    { key: 'ssh-login-after-failures', title: 'SSH login after repeated failures', severity: 'CRITICAL' },
  ],
  allowList: { cidrs: [{ value: '203.0.113.0/24', note: 'office' }], users: [{ value: 'deploy', note: null }] },
  coverage: {
    status: 'PARTIAL', ipRules: 'JUDGED', hostCount: 2, coveredCount: 1, notCoveredCount: 1, unknownCount: 0,
    message: '1 of 2 hosts are judged by the host rules. 1 host is not covered.', checkedAt: '2026-03-01T10:00:00Z',
    hosts: [
      { instanceId: 'i-covered', status: 'COVERED' },
      { instanceId: 'i-t0', status: 'NOT_COVERED_T0', message: 'Not covered: collection level T0 sends no logs.' },
    ],
  },
  ...over,
});

function draw(admin = true) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(<QueryClientProvider client={client}><HostSecurityCard accountId={42} admin={admin} /></QueryClientProvider>);
}

beforeEach(() => {
  api.get.mockReset().mockResolvedValue(view());
  api.saveAllowList.mockReset();
});
afterEach(() => cleanup());

describe('HostSecurityCard', () => {
  it('renders nothing while the host rules are off', async () => {
    api.get.mockResolvedValue({ enabled: false });
    const { container } = draw();
    await waitFor(() => expect(api.get).toHaveBeenCalledWith(42));
    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it('renders nothing when the endpoint is 404', async () => {
    api.get.mockRejectedValue(new XpApiError('XP_NOT_FOUND', 'Not found.', 404));
    const { container } = draw();
    await waitFor(() => expect(api.get).toHaveBeenCalled());
    await waitFor(() => expect(container).toBeEmptyDOMElement());
  });

  it('shows the observe banner, the rules and the coverage with T0 as not covered', async () => {
    draw();
    expect(await screen.findByText('Observe period: findings and incidents are recorded; no email or chat is sent.')).toBeInTheDocument();
    const rules = screen.getByRole('list', { name: 'Host security rules list' });
    expect(within(rules).getByText('SSH login after repeated failures')).toBeInTheDocument();
    expect(within(rules).getByText('CRITICAL')).toBeInTheDocument();
    const hosts = screen.getByRole('list', { name: 'Host coverage' });
    expect(within(hosts).getByText('Not covered (collection level T0)')).toBeInTheDocument();
    expect(within(hosts).getByText('Covered')).toBeInTheDocument();
    expect(screen.getByText('1 of 2 hosts are judged by the host rules. 1 host is not covered.')).toBeInTheDocument();
  });

  it('hides the observe banner once notifications are on', async () => {
    api.get.mockResolvedValue(view({ notificationsEnabled: true }));
    draw();
    await screen.findByRole('list', { name: 'Host coverage' });
    expect(screen.queryByText(/Observe period/)).not.toBeInTheDocument();
  });

  it('shows the redaction message when IP rules cannot be judged', async () => {
    const v = view();
    api.get.mockResolvedValue({ ...v, coverage: { ...v.coverage!, ipRules: 'CANNOT_JUDGE', ipRulesMessage: MASKED } });
    draw();
    expect(await screen.findByText(MASKED)).toBeInTheDocument();
  });

  it('shows that the rules could not run instead of covered', async () => {
    const v = view();
    const NOT_RUN = 'The host rules could not run: the SSH failure read failed (brute force, login after failures) (ClickHouseException).';
    api.get.mockResolvedValue({
      ...v,
      coverage: {
        ...v.coverage!, status: 'RULES_NOT_RUN', coveredCount: 0, notCoveredCount: 2, rulesRun: 'FAILED', rulesRunMessage: NOT_RUN,
        hosts: [{ instanceId: 'i-covered', status: 'RULES_NOT_RUN' }, v.coverage!.hosts[1]],
      },
    });
    draw();
    expect(await screen.findByRole('alert')).toHaveTextContent(NOT_RUN);
    const hosts = screen.getByRole('list', { name: 'Host coverage' });
    expect(within(hosts).getByText('Rules could not run')).toBeInTheDocument();
    expect(within(hosts).queryByText('Covered')).not.toBeInTheDocument();
  });
  it('lets an admin edit and save both lists', async () => {
    api.saveAllowList.mockResolvedValue({ cidrs: [], users: [] });
    draw();
    const nets = await screen.findByRole('group', { name: 'Allowed network' });
    const save = screen.getByRole('button', { name: 'Save allow-lists' });
    expect(save).toBeDisabled();
    fireEvent.click(within(nets).getByRole('button', { name: 'Add' }));
    fireEvent.change(screen.getByLabelText('Allowed network 2'), { target: { value: ' 198.51.100.7 ' } });
    fireEvent.change(screen.getByLabelText('Allowed network 2 note'), { target: { value: 'bastion' } });
    fireEvent.click(screen.getByRole('button', { name: 'Remove Allowed user 1' }));
    fireEvent.click(save);
    await waitFor(() => expect(api.saveAllowList).toHaveBeenCalledWith(42, {
      cidrs: [{ value: '203.0.113.0/24', note: 'office' }, { value: '198.51.100.7', note: 'bastion' }],
      users: [],
    }));
    await waitFor(() => expect(api.get).toHaveBeenCalledTimes(2));
  });

  it('shows every server validation error', async () => {
    api.saveAllowList.mockRejectedValue(new XpApiError('XP_INVALID_REQUEST', "Network '0.0.0.0/0' must be ...", 400, 'r1',
      { errors: ["Network '0.0.0.0/0' must be ...", "User 'a b' must be ..."] }));
    draw();
    fireEvent.change(await screen.findByLabelText('Allowed network 1'), { target: { value: '0.0.0.0/0' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save allow-lists' }));
    const alert = await screen.findByRole('alert');
    expect(within(alert).getByText("Network '0.0.0.0/0' must be ...")).toBeInTheDocument();
    expect(within(alert).getByText("User 'a b' must be ...")).toBeInTheDocument();
  });

  it('is read only for a non-admin', async () => {
    draw(false);
    const nets = await screen.findByRole('list', { name: 'Allowed network' });
    expect(within(nets).getByText('203.0.113.0/24')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Save allow-lists' })).not.toBeInTheDocument();
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument();
    expect(screen.getByText('Only administrators can change the allow-lists.')).toBeInTheDocument();
  });
});
