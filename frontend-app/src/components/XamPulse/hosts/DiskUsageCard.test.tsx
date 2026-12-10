import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { DiskUsageCard, diskTree, growth } from './DiskUsageCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpDiskFilesystem, XpHostDisk } from '../../../types/xampulse';

const GIB = 1024 ** 3;
const TO = Date.parse('2026-12-10T10:00:00Z');

const root = (over: Partial<XpDiskFilesystem> = {}): XpDiskFilesystem => ({
  mountpoint: '/', sizeBytes: 100 * GIB, usedBytes: 83 * GIB, measuredBytes: 80 * GIB, measuredBytesAtStart: 76 * GIB, notMeasuredBytes: 3 * GIB,
  measuredAt: new Date(TO - 6 * 60_000).toISOString(), complete: true, scanSeconds: 12.4,
  entries: [
    { path: '/var', type: 'dir', bytes: 60 * GIB, bytesAtStart: 56 * GIB },
    { path: '/var/lib/docker', type: 'docker', bytes: 50 * GIB, bytesAtStart: 46 * GIB },
    { path: '/swapfile', type: 'file', bytes: 4 * GIB, bytesAtStart: 4 * GIB },
    { path: '/usr', type: 'dir', bytes: 8 * GIB, bytesAtStart: null },
    { path: '/usr/lib', type: 'dir', bytes: 5 * GIB, bytesAtStart: 5.5 * GIB },
  ],
  ...over,
});

const disk = (over: Partial<XpHostDisk> = {}): XpHostDisk => ({
  instanceId: 'i-1', from: '', to: '', filesystems: [root()],
  docker: {
    measuredAt: new Date(TO - 6 * 60_000).toISOString(),
    kinds: [
      { kind: 'images', totalBytes: 20 * GIB, reclaimableBytes: 12 * GIB }, { kind: 'volumes', totalBytes: 10 * GIB, reclaimableBytes: 0 },
      { kind: 'logs', totalBytes: 18 * GIB, reclaimableBytes: 0 },
    ],
    items: [
      { name: 'billops', kind: 'logs', inUse: true, bytes: 17 * GIB },
      { name: 'app:1', kind: 'image', inUse: false, bytes: 9 * GIB },
    ],
  },
  ...over,
});

const q = (data: XpHostDisk | undefined): UseQueryResult<XpHostDisk, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpHostDisk, XpApiError>;

describe('DiskUsageCard', () => {
  it('nests each entry under the nearest reported folder above it, biggest first', () => {
    const t = diskTree(root());
    expect(t.map((n) => n.name)).toEqual(['/var', '/usr', '/swapfile']);
    expect(t[0].children.map((n) => n.name)).toEqual(['lib/docker']); // /var/lib was too small to report on its own
    expect(t[0].children[0].depth).toBe(1);
    expect(t[1].children[0].name).toBe('lib');
    const data = diskTree({ ...root(), mountpoint: '/data', entries: [{ path: '/data/a', type: 'dir', bytes: 2, bytesAtStart: null }, { path: '/data/a/b', type: 'dir', bytes: 1, bytesAtStart: null }] });
    expect(data[0].name).toBe('/data/a');
    expect(data[0].children[0].name).toBe('b');
  });

  it('says how much an entry grew over the range, and flags a big growth', () => {
    expect(growth(10 * GIB, null, 100 * GIB)).toBeNull();
    expect(growth(10 * GIB, 10 * GIB, 100 * GIB)?.text).toBe('no change');
    expect(growth(14 * GIB, 10 * GIB, 100 * GIB)).toEqual({ text: '+4.00 GB', tone: 'warn' });
    expect(growth(10 * GIB + 200 * 1024 ** 2, 10 * GIB, 100 * GIB)).toEqual({ text: '+200 MB', tone: 'none' });
    expect(growth(9 * GIB, 10 * GIB, 100 * GIB)?.tone).toBe('muted');
  });

  it('opens the path to the biggest folders, shows what was not measured, and Docker with what no container uses', () => {
    render(<DiskUsageCard q={q(disk())} toMs={TO} />);
    const table = screen.getByRole('table', { name: 'The biggest folders and files on /' });
    expect(within(table).getByRole('button', { name: 'Close /var' })).toHaveAttribute('aria-expanded', 'true');
    expect(within(table).getByText('lib/docker')).toBeInTheDocument();
    expect(within(table).getByText('Docker')).toBeInTheDocument();
    expect(within(table).getByRole('button', { name: 'Close /var' }).closest('tr')).toHaveTextContent('+4.00 GB');
    expect(within(table).queryByText('lib')).toBeNull(); // /usr is under 20%: closed
    fireEvent.click(within(table).getByRole('button', { name: 'Open /usr' }));
    expect(within(table).getByText('lib')).toBeInTheDocument();
    expect(within(table).getByText('Not measured').closest('tr')).toHaveTextContent('3.00 GB');
    expect(screen.getByText(/measured 80.0 GB of 83.0 GB used/)).toBeInTheDocument();

    expect(screen.getByText(/48.0 GB in all, 12.0 GB of it used by no container/)).toBeInTheDocument();
    const kinds = screen.getByRole('table', { name: /by kind/ });
    expect(within(kinds).getByText('Container logs')).toBeInTheDocument();
    const items = screen.getByRole('table', { name: /biggest images/ });
    expect(within(items).getByText('unused')).toBeInTheDocument();
  });

  it('says when a scan was cut short, and when a host needs the newer agent', () => {
    const { unmount } = render(<DiskUsageCard q={q(disk({ filesystems: [root({ complete: false })], docker: null }))} toMs={TO} />);
    expect(screen.getByText('Scan cut short')).toBeInTheDocument();
    unmount();
    render(<DiskUsageCard q={q(disk({ filesystems: [], docker: null }))} toMs={TO} />);
    expect(screen.getByText(/Needs XamPulse agent 1.8.0 or later/)).toBeInTheDocument();
  });
});
