import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { ContainerProcessesCard, processCpu } from './ContainerProcessesCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerProcesses } from '../../../types/xampulse';

const GIB = 1024 ** 3;
const procs = (over: Partial<XpContainerProcesses> = {}): XpContainerProcesses => ({
  instanceId: 'i-1', container: 'shop', reported: true, at: '2026-12-10T09:59:30Z', hostMemoryBytes: 8 * GIB, hostCpus: 4,
  processes: [
    { pid: 101, name: 'java', user: 'app', cpuPct: 25, memPct: 30, memBytes: 0.3 * 8 * GIB },
    { pid: 102, name: 'sh', user: 'app', cpuPct: null, memPct: 1.5, memBytes: 0.015 * 8 * GIB },
  ],
  ...over,
});
const q = (data: XpContainerProcesses): UseQueryResult<XpContainerProcesses, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpContainerProcesses, XpApiError>;

describe('ContainerProcessesCard', () => {
  it('shows CPU in the container page\'s unit: one core is 100%', () => {
    expect(processCpu({ pid: 1, name: 'java', cpuPct: 25 }, 4)).toBe(100);
    expect(processCpu({ pid: 1, name: 'java', cpuPct: 25 }, null)).toBe(25);
    expect(processCpu({ pid: 1, name: 'sh', cpuPct: null }, 4)).toBeNull();
  });

  it('lists its processes, busiest first, and says what a dash means', () => {
    render(<ContainerProcessesCard q={q(procs())} />);
    const rows = within(screen.getByRole('table', { name: /Processes in the container/ })).getAllByRole('row');
    expect(rows[0]).toHaveTextContent('CPU');
    expect(rows[0]).not.toHaveTextContent('of host');
    expect(rows[1]).toHaveTextContent('java #101app100%2.40 GB30.0%');
    expect(rows[2]).toHaveTextContent('sh #102app—123 MB1.5%');
    expect(screen.getByText(/under the agent's reporting threshold/)).toHaveTextContent("100% is one of the host's 4 vCPUs.");
  });

  it('falls back to a share of the host when its vCPU count is unknown', () => {
    render(<ContainerProcessesCard q={q(procs({ hostCpus: null }))} />);
    expect(screen.getByRole('columnheader', { name: 'CPU (of host)' })).toBeInTheDocument();
    expect(within(screen.getAllByRole('row')[1]).getByText('25%')).toBeInTheDocument();
  });

  it('tells "not measured" from "nothing big enough to report"', () => {
    const { unmount } = render(<ContainerProcessesCard q={q(procs({ reported: false, processes: [] }))} />);
    expect(screen.getByText(/sent no process data in the 10 minutes before the end of the range/)).toBeInTheDocument();
    unmount();
    render(<ContainerProcessesCard q={q(procs({ processes: [] }))} />);
    expect(screen.getByText(/None of its processes used 0.5% of the host's CPU or 1% of its memory/)).toBeInTheDocument();
  });
});
