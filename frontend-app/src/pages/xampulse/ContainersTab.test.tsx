import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import ContainersTab from './ContainersTab';
import type { XpContainerRow } from '../../types/xampulse';

const mocks = vi.hoisted(() => ({ containers: vi.fn(), names: vi.fn() }));

vi.mock('../../hooks/xampulse/useViewContext', () => ({
  useViewContext: () => ({ effectiveAccountIds: [9], absTo: undefined, toMs: Date.now(), link: (p: string) => p }),
}));
vi.mock('../../hooks/xampulse/useXamPulseQueries', () => ({
  useContainers: () => mocks.containers(),
  useHostNames: () => mocks.names(),
  useXpAccounts: () => ({ data: [] }),
}));

const AZURE = 'az-a1c2da5e-6fb0-4ee5-9686-f36de5768f6d';
const EC2 = 'i-0abc1234def567890';

function row(instanceId: string, name: string, restarts = 0): XpContainerRow {
  return {
    accountId: 9, instanceId, containerId: `${name}0123456789abcdef`, name, image: 'nginx:alpine', cpuPct: 0.02, memBytes: 3.5e6,
    memLimitBytes: 4.1e9, memLimitIsHost: true, restarts, lastSeenAt: new Date().toISOString(), errors: 0,
  };
}

function draw(items: XpContainerRow[], names: Record<string, string> | undefined) {
  mocks.containers.mockReturnValue({ data: { items, page: 0, size: 50, total: items.length }, isLoading: false, error: null, refetch: vi.fn() });
  mocks.names.mockReturnValue({ data: names });
  render(<MemoryRouter><ContainersTab /></MemoryRouter>);
}

beforeEach(() => vi.clearAllMocks());
afterEach(() => cleanup());

describe('ContainersTab host column', () => {
  it('names the host, an Azure VM or an EC2 server, with its id under the name', () => {
    draw([row(AZURE, 'xp-web'), row(EC2, 'api')], { [AZURE]: 'xp-test-1', [EC2]: 'web-prod-1' });

    const azureRow = screen.getByRole('link', { name: 'xp-web' }).closest('tr') as HTMLElement;
    expect(within(azureRow).getByRole('link', { name: 'xp-test-1' })).toHaveAttribute('href', expect.stringContaining(AZURE));
    expect(within(azureRow).getByText(AZURE)).toBeInTheDocument();
    const ec2Row = screen.getByRole('link', { name: 'api' }).closest('tr') as HTMLElement;
    expect(within(ec2Row).getByRole('link', { name: 'web-prod-1' })).toBeInTheDocument();
  });

  it('shows the id alone for a host without a name, or while names are loading', () => {
    draw([row(AZURE, 'xp-web')], undefined);

    const r = screen.getByRole('link', { name: 'xp-web' }).closest('tr') as HTMLElement;
    expect(within(r).getByRole('link', { name: AZURE })).toBeInTheDocument();
    expect(within(r).getAllByText(AZURE)).toHaveLength(1);
  });

  it('names the host of the container to look at first in the summary', () => {
    draw([{ ...row(AZURE, 'xp-web', 4), lastSeenAt: new Date(Date.now() - 3_600_000).toISOString() }], { [AZURE]: 'xp-test-1' });

    expect(screen.getByText(/needs attention: xp-web on xp-test-1 \(/)).toBeInTheDocument();
  });
});
