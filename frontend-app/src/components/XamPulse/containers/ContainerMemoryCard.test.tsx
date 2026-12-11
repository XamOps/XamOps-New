import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { ContainerMemoryCard, containerMemoryParts, memoryHeadline } from './ContainerMemoryCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerMemory } from '../../../types/xampulse';

const GIB = 1024 ** 3;
const TO = Date.parse('2026-12-10T10:00:00Z');
const FROM = TO - 3_600_000;
const mem = (over: Partial<XpContainerMemory> = {}): XpContainerMemory => ({
  instanceId: 'i-1', container: 'shop', at: '2026-12-10T09:59:30Z', usedBytes: 3 * GIB, limitBytes: 4 * GIB, noLimit: false,
  appBytes: 2.5 * GIB, otherBytes: 0.5 * GIB, swapBytes: 0, fileCacheBytes: 1.25 * GIB,
  jvms: [{ name: 'shop', heapUsedBytes: GIB, heapCommittedBytes: 1.5 * GIB, heapMaxBytes: 3.8 * GIB, metaspaceBytes: 0.2 * GIB }],
  findings: [], stepSec: 60, series: { used: [[FROM, 2.8 * GIB], [TO, 3 * GIB]], app: [[FROM, 2.3 * GIB], [TO, 2.5 * GIB]] },
  ...over,
});
const q = (data: XpContainerMemory): UseQueryResult<XpContainerMemory, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpContainerMemory, XpApiError>;

describe('ContainerMemoryCard', () => {
  it('splits its usage into its processes and the rest, then the room to its limit, and never invents a split', () => {
    expect(containerMemoryParts(mem())).toEqual({ scale: 4 * GIB, parts: [{ kind: 'app', bytes: 2.5 * GIB }, { kind: 'other', bytes: 0.5 * GIB }, { kind: 'room', bytes: GIB }] });
    expect(containerMemoryParts(mem({ appBytes: 3.4 * GIB, otherBytes: null }))?.parts.map((p) => p.kind)).toEqual(['used', 'room']);
    expect(containerMemoryParts(mem({ noLimit: true, limitBytes: null }))?.parts.map((p) => p.kind)).toEqual(['app', 'other']);
    expect(containerMemoryParts(mem({ usedBytes: null }))).toBeNull();
  });

  it('says its use against its limit, or that it has none', () => {
    expect(memoryHeadline(mem())).toBe('Uses 3.00 GB of its 4.00 GB limit (75%).');
    expect(memoryHeadline(mem({ noLimit: true, limitBytes: null }))).toBe('Uses 3.00 GB. No memory limit is set: it can grow until the host runs out.');
    expect(memoryHeadline(mem({ usedBytes: null }))).toMatch(/not reported/);
  });

  it('shows the split, file cache and swap beside it (not added), and Java\'s heap against the limit', () => {
    render(<ContainerMemoryCard q={q(mem())} fromMs={FROM} toMs={TO} />);
    expect(screen.getByRole('img', { name: 'Its processes 2.50 GB, Rest of its usage 512 MB, Room to its limit 1.00 GB' })).toBeInTheDocument();
    expect(screen.getByText(/Its processes hold 2.50 GB themselves; the other 512 MB is file cache in active use/)).toBeInTheDocument();
    expect(screen.getByText('File cache').parentElement).toHaveTextContent('1.25 GB');
    expect(screen.getByText('In swap').parentElement).toHaveTextContent('0 B');
    const jvm = within(screen.getByRole('table', { name: 'Java heaps in the container' })).getAllByRole('row')[1];
    expect(jvm).toHaveTextContent('shop1.00 GB1.50 GB3.80 GB95%205 MB');
    expect(within(jvm).getByText('95%')).toHaveAttribute('data-status', 'warning');
    expect(screen.getByText('Over the range')).toBeInTheDocument();
  });

  it('explains why there is no split: an older agent, or forked workers counting shared memory more than once', () => {
    const { unmount } = render(<ContainerMemoryCard q={q(mem({ appBytes: null, otherBytes: null, jvms: [], series: {} }))} fromMs={FROM} toMs={TO} />);
    expect(screen.getByText(/needs XamPulse agent 1.8.0 or later/)).toBeInTheDocument();
    expect(screen.queryByText('Over the range')).toBeNull();
    unmount();
    render(<ContainerMemoryCard q={q(mem({ appBytes: 3.4 * GIB, otherBytes: null, noLimit: true, limitBytes: null, jvms: [] }))} fromMs={FROM} toMs={TO} />);
    expect(screen.getByText(/forked workers count the memory they share once each/)).toBeInTheDocument();
    expect(screen.queryByRole('columnheader', { name: 'Max of limit' })).toBeNull();
  });
});
