import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { DiskPerfCard, busiestDisk, formatIops, formatMs, momentIn } from './DiskPerfCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpDiskPerf, XpHostDiskPerf } from '../../../types/xampulse';

const TO = Date.parse('2026-12-10T10:00:00Z');
const FROM = TO - 3_600_000;

const disk = (device: string, over: Partial<XpDiskPerf> = {}): XpDiskPerf => ({
  device, readMs: 0.42, writeMs: 1.25, readIops: 12, writeIops: 140, busyPct: 9.5, queue: 0.12, peakReadMs: 0.9, peakReadAt: TO - 600_000,
  peakWriteMs: 4.2, peakWriteAt: TO - 1_200_000, peakQueue: 0.8,
  series: { read_ms: [[FROM, 0.4], [TO, 0.45]], write_ms: [[FROM, 1.1], [TO, 1.3]], read_iops: [[FROM, 10], [TO, 14]], write_iops: [[FROM, 130], [TO, 150]], busy_pct: [[FROM, 9], [TO, 10]], queue: [[FROM, 0.1], [TO, 0.14]] },
  ...over,
});
const perf = (disks: XpDiskPerf[]): XpHostDiskPerf => ({ instanceId: 'i-1', from: new Date(FROM).toISOString(), to: new Date(TO).toISOString(), stepSec: 60, disks });
const q = (data: XpHostDiskPerf | undefined, over: Partial<UseQueryResult<XpHostDiskPerf, XpApiError>> = {}): UseQueryResult<XpHostDiskPerf, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}), ...over }) as unknown as UseQueryResult<XpHostDiskPerf, XpApiError>;

describe('DiskPerfCard', () => {
  it('formats time per operation and operations per second for reading, and never shows a missing value as 0', () => {
    expect(formatMs(0.423)).toBe('0.42 ms');
    expect(formatMs(3.14)).toBe('3.1 ms');
    expect(formatMs(18.6)).toBe('19 ms');
    expect(formatMs(null)).toBe('—');
    expect(formatIops(0.44)).toBe('0.4/s');
    expect(formatIops(3400.2)).toBe('3,400/s');
    expect(formatIops(undefined)).toBe('—');
  });

  it('opens on the disk doing the most operations', () => {
    expect(busiestDisk([disk('nvme0n1', { readIops: 5, writeIops: 20 }), disk('nvme1n1', { readIops: 400, writeIops: 900 })])).toBe('nvme1n1');
    expect(busiestDisk([disk('xvdb', { readIops: null, writeIops: null }), disk('xvda', { readIops: null, writeIops: null })])).toBe('xvda');
    expect(busiestDisk([])).toBeNull();
  });

  it('names the peak time with the date only when the range is longer than a day', () => {
    const at = new Date(2026, 11, 10, 9, 41, 30).getTime();
    expect(momentIn(at, at - 3_600_000, at + 60_000)).toBe('09:41');
    expect(momentIn(at, at - 7 * 86_400_000, at)).toMatch(/Dec 10 09:41$/);
  });

  it('lists every disk with its latency and load, and charts the busiest; another disk is one click away', () => {
    render(<DiskPerfCard q={q(perf([disk('nvme0n1', { readIops: 1, writeIops: 2 }), disk('nvme1n1', { writeMs: 14.6, readIops: 400, writeIops: 1200, busyPct: 88, queue: 3.2 })]))} fromMs={FROM} toMs={TO} />);
    const table = screen.getByRole('table', { name: /Disk latency and load over the range/ });
    const rows = within(table).getAllByRole('row');
    expect(rows).toHaveLength(3);
    expect(rows[2]).toHaveTextContent('nvme1n1');
    expect(rows[2]).toHaveTextContent('15 ms');
    expect(rows[2]).toHaveTextContent('1,200/s');
    expect(rows[2]).toHaveTextContent('3.20');
    expect(rows[2]).toHaveTextContent('88%');
    expect(within(rows[2]).getByRole('button', { name: 'nvme1n1' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText('Time per operation, nvme1n1')).toBeInTheDocument();
    fireEvent.click(within(rows[1]).getByRole('button', { name: 'nvme0n1' }));
    expect(screen.getByText('Time per operation, nvme0n1')).toBeInTheDocument();
    expect(screen.getByText(/100% here is not full/)).toBeInTheDocument();
  });

  it('shows unknown values as a dash, a disk without a series as not reported, and a host without counters says so', () => {
    const { unmount } = render(<DiskPerfCard q={q(perf([disk('xvda', { readMs: null, writeMs: null, busyPct: null, queue: null, peakWriteMs: null, series: { read_iops: [[FROM, 3], [TO, 4]] } })]))} fromMs={FROM} toMs={TO} />);
    const row = within(screen.getByRole('table')).getAllByRole('row')[1];
    expect(row).toHaveTextContent('xvda');
    expect(within(row).getAllByText('—')).toHaveLength(5); // per read, per write, slowest writes, queue, busy
    expect(row).toHaveTextContent('140/s');
    expect(screen.queryByRole('button', { name: 'xvda' })).toBeNull(); // one disk: nothing to choose
    expect(screen.getAllByText('Not reported for this disk.').length).toBe(3);
    unmount();
    render(<DiskPerfCard q={q(perf([]))} fromMs={FROM} toMs={TO} />);
    expect(screen.getByText(/sent no disk counters in this range/)).toBeInTheDocument();
  });

  it('keeps an error to its own card, with a retry', () => {
    render(<DiskPerfCard q={q(undefined, { error: { message: 'boom', status: 503 } as unknown as XpApiError })} fromMs={FROM} toMs={TO} />);
    expect(screen.getByRole('heading', { name: 'Disk latency and load' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /retry/i })).toBeInTheDocument();
  });
});
