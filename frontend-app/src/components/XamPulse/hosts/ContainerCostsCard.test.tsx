import { describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { UseQueryResult } from '@tanstack/react-query';
import { ContainerCostsCard, usdCents } from './ContainerCostsCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerCosts } from '../../../types/xampulse';

vi.mock('../../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ link: (p: string) => p }) }));

const GIB = 1024 ** 3;
const costs = (over: Partial<XpContainerCosts> = {}): XpContainerCosts => ({
  instanceId: 'i-1', instanceType: 'm5.xlarge', vcpus: 4, memoryGiB: 16, hourlyUsd: 0.192, monthlyUsd: 140.16, priceBasis: 'ON_DEMAND_LIST', cpuWeight: 0.651, coverage: 1,
  containers: [
    { name: 'shop', cores: 1, memoryBytes: 4 * GIB, cpuPct: 25, memPct: 25, sharePct: 25, monthlyUsd: 35.04 },
    { name: 'billing', cores: 1, memoryBytes: 0, cpuPct: 25, memPct: 0, sharePct: 16.3, monthlyUsd: 22.81 },
  ],
  othersCount: 0, rest: { name: 'Host programs and unused capacity', cpuPct: 50, memPct: 75, sharePct: 58.7, monthlyUsd: 82.31 },
  notes: ['Each container pays its average share. The price is split 65% for CPU and 35% for memory at OpenCost\'s default rates (one vCPU costs as much as about 7.5 GiB).'],
  ...over,
});
const q = (data: XpContainerCosts): UseQueryResult<XpContainerCosts, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpContainerCosts, XpApiError>;
const show = (c: XpContainerCosts) => render(<MemoryRouter><ContainerCostsCard q={q(c)} accountId={7} instanceId="i-1" /></MemoryRouter>);
const table = () => screen.getByRole('table', { name: /price split over its containers/ });

describe('ContainerCostsCard', () => {
  it('splits the price over its containers, links each to its page, and ends with the rest so the rows add up', () => {
    show(costs());
    expect(screen.getByText('Instance').parentElement).toHaveTextContent('m5.xlarge · 4 vCPU · 16 GiB');
    expect(screen.getByText('List price').parentElement).toHaveTextContent('$0.1920/h');
    expect(screen.getByText('Paid for CPU').parentElement).toHaveTextContent('65%');
    const rows = within(table()).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('shop1.00 vCPU25%4.00 GB25%25.0%$35.04');
    expect(within(rows[1]).getByRole('link', { name: 'shop' })).toHaveAttribute('href', '/xampulse/containers/i-1/shop?xpAccount=7');
    expect(rows[2]).toHaveTextContent('billing1.00 vCPU25%0 B0%16.3%$22.81');
    expect(rows[3]).toHaveTextContent('Host programs and unused capacity');
    expect(rows[3]).toHaveTextContent('58.7%$82.31');
    expect(within(rows[3]).queryByRole('link')).toBeNull();
    expect(screen.getByText(/65% for CPU and 35% for memory/)).toBeInTheDocument();
  });

  it('without a price shows the shares only and makes no dollar figure up', () => {
    show(costs({ hourlyUsd: null, monthlyUsd: null, containers: [{ name: 'shop', cores: 1, memoryBytes: 4 * GIB, cpuPct: 25, memPct: 25, sharePct: 25, monthlyUsd: null }], rest: null }));
    expect(screen.getByText('List price').parentElement).toHaveTextContent('not stated');
    expect(screen.queryByRole('columnheader', { name: 'Per month' })).toBeNull();
    expect(screen.queryByText(/\$/)).toBeNull();
  });

  it('folds the smallest into one row, and shows nothing for a host that ran no containers', () => {
    const { unmount } = show(costs({ others: { name: '3 more containers', cores: 0.6, memoryBytes: GIB, cpuPct: 7.5, memPct: 6.3, sharePct: 7.1, monthlyUsd: 9.95 }, othersCount: 3 }));
    expect(within(table()).getByText('3 more containers')).toBeInTheDocument();
    unmount();
    const { container } = show(costs({ containers: [], rest: null, notes: ['No container reported on this host in this range.'] }));
    expect(container).toBeEmptyDOMElement();
  });

  it('writes dollars to the cent and an unknown as a dash', () => {
    expect(usdCents(1234.5)).toBe('$1,234.50');
    expect(usdCents(null)).toBe('—');
  });
});
