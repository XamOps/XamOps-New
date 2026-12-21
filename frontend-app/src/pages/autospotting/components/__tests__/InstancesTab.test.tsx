import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import InstancesTab, { instancesSummary } from '../InstancesTab';

afterEach(() => vi.unstubAllGlobals());

const item = (id: string, lifecycle: string, state = 'InService') => ({
  instanceId: id,
  instanceType: 'c7g.medium',
  lifecycle,
  availabilityZone: 'ap-south-1a',
  lifecycleState: state,
  healthStatus: 'Healthy',
  launchTime: '2026-11-17T08:00:00Z',
  protectedFromScaleIn: false,
});
const list = (items: ReturnType<typeof item>[], summary: Record<string, number>) => ({
  groupKey: 'ap-south-1/web',
  asOf: '2026-11-17T10:00:00Z',
  summary,
  items,
});
const URL_RE = /\/accounts\/7\/groups\/instances\?groupKey=ap-south-1%2Fweb$/;

describe('InstancesTab', () => {
  it('summarises the counts in words', () => {
    expect(instancesSummary({ total: 2, onDemand: 1, spot: 1, unknown: 0 })).toBe('2 instances: 1 On-Demand, 1 Spot');
    expect(instancesSummary({ total: 1, onDemand: 0, spot: 1, unknown: 0 })).toBe('1 instance: 1 Spot');
    expect(instancesSummary({ total: 3, onDemand: 1, spot: 1, unknown: 1 })).toBe('3 instances: 1 On-Demand, 1 Spot, 1 unknown');
    expect(instancesSummary({ total: 0, onDemand: 0, spot: 0, unknown: 0 })).toBe('0 instances');
  });
  it('lists every instance with a Spot or On-Demand badge, its zone, state, health and launch time', async () => {
    const { calls } = installFetch([
      {
        match: URL_RE,
        responses: [{ body: list([item('i-od', 'ON_DEMAND'), item('i-spot', 'SPOT', 'Pending')], { total: 2, onDemand: 1, spot: 1, unknown: 0 }) }],
      },
    ]);
    renderWithProviders(<InstancesTab accountId={7} groupKey="ap-south-1/web" />);
    expect(await screen.findByText('2 instances: 1 On-Demand, 1 Spot')).toBeInTheDocument();
    const od = screen.getByRole('row', { name: /i-od/ });
    expect(within(od).getByText('On-Demand')).toBeInTheDocument();
    expect(within(od).getByText('InService')).toHaveClass('text-emerald-700');
    expect(within(od).getByText('ap-south-1a')).toBeInTheDocument();
    expect(within(od).getByText('Healthy')).toBeInTheDocument();
    const spot = screen.getByRole('row', { name: /i-spot/ });
    expect(within(spot).getByText('Spot')).toHaveClass('text-indigo-700');
    expect(within(spot).getByText('Pending')).toHaveClass('text-amber-800');
    expect(calls[0].url).toMatch(URL_RE);
  });
  it('shows an unknown purchase option in amber', async () => {
    installFetch([{ match: URL_RE, responses: [{ body: list([item('i-x', 'UNKNOWN')], { total: 1, onDemand: 0, spot: 0, unknown: 1 }) }] }]);
    renderWithProviders(<InstancesTab accountId={7} groupKey="ap-south-1/web" />);
    expect(await screen.findByText('1 instance: 1 unknown')).toBeInTheDocument();
    expect(screen.getByText('Unknown')).toHaveClass('text-amber-800');
  });
  it('says so when the group has no instances', async () => {
    installFetch([{ match: URL_RE, responses: [{ body: list([], { total: 0, onDemand: 0, spot: 0, unknown: 0 }) }] }]);
    renderWithProviders(<InstancesTab accountId={7} groupKey="ap-south-1/web" />);
    expect(await screen.findByText('No instances in this group right now.')).toBeInTheDocument();
    expect(screen.queryByRole('table')).not.toBeInTheDocument();
  });
  it('shows the server error, not an empty list, and Retry reads again past the cache', async () => {
    const user = userEvent.setup();
    const { calls } = installFetch([
      {
        match: URL_RE,
        responses: [
          { status: 502, body: { code: 'CLOUD_READ_FAILED', detail: "XamOps couldn't read this group's instances right now (PERMISSION)." } },
          { body: list([item('i-od', 'ON_DEMAND')], { total: 1, onDemand: 1, spot: 0, unknown: 0 }) },
        ],
      },
    ]);
    renderWithProviders(<InstancesTab accountId={7} groupKey="ap-south-1/web" />);
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent("couldn't read this group's instances right now (PERMISSION)");
    expect(screen.queryByText('No instances in this group right now.')).not.toBeInTheDocument();
    await user.click(within(alert).getByRole('button', { name: 'Retry' }));
    expect(await screen.findByText('1 instance: 1 On-Demand')).toBeInTheDocument();
    await waitFor(() => expect(calls).toHaveLength(2));
    expect(calls[1].headers['Cache-Control']).toBe('no-cache');
  });
});
