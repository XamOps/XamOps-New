import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { DiskUsageCard, diskTree, dockerRepositories, growth, imageRepository } from './DiskUsageCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpDiskFilesystem, XpHostDisk } from '../../../types/xampulse';

const GIB = 1024 ** 3;
const MIB = 1024 ** 2;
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

/** A first scan: nothing earlier to compare with. */
const firstScan = () => {
  const r = root();
  return root({ measuredBytesAtStart: null, entries: r.entries.map((e) => ({ ...e, bytesAtStart: null })) });
};

type Docker = NonNullable<XpHostDisk['docker']>;

const docker = (over: Partial<Docker> = {}): Docker => ({
  measuredAt: new Date(TO - 6 * 60_000).toISOString(),
  kinds: [
    { kind: 'images', totalBytes: 38 * GIB, reclaimableBytes: 35 * GIB }, { kind: 'volumes', totalBytes: 0.4 * GIB, reclaimableBytes: 0.4 * GIB },
    { kind: 'logs', totalBytes: 66 * MIB, reclaimableBytes: 0 },
  ],
  items: [
    { name: 'akshay172/media-ops-service:4dec', kind: 'image', inUse: true, bytes: 829 * MIB },
    { name: 'akshay172/media-ops-service:28oct', kind: 'image', inUse: false, bytes: 822 * MIB },
    { name: 'akshay172/xamops-service:4dec2', kind: 'image', inUse: true, bytes: 668 * MIB },
    { name: 'akshay172/xamops-service:4dec1', kind: 'image', inUse: false, bytes: 668 * MIB },
    { name: 'akshay172/xamops-service:29oct', kind: 'image', inUse: false, bytes: 660 * MIB },
    { name: 'pg-data', kind: 'volume', inUse: false, bytes: 400 * MIB },
  ],
  repositories: [
    { name: 'akshay172/xamops-service', inUseImages: 1, unusedImages: 15, inUseBytes: 668 * MIB, unusedBytes: 9.4 * GIB },
    { name: 'akshay172/media-ops-service', inUseImages: 1, unusedImages: 3, inUseBytes: 829 * MIB, unusedBytes: 2.1 * GIB },
    { name: 'other', inUseImages: 0, unusedImages: 4, inUseBytes: 0, unusedBytes: 300 * MIB },
  ],
  ...over,
});

const disk = (over: Partial<XpHostDisk> = {}): XpHostDisk => ({ instanceId: 'i-1', from: '', to: '', filesystems: [root()], docker: docker(), ...over });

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
    expect(growth(10 * GIB + 200 * MIB, 10 * GIB, 100 * GIB)).toEqual({ text: '+200 MB', tone: 'none' });
    expect(growth(9 * GIB, 10 * GIB, 100 * GIB)?.tone).toBe('muted');
  });

  it('opens the path to the biggest folders, puts each size beside its share, and shows what was not measured', () => {
    render(<DiskUsageCard q={q(disk())} toMs={TO} />);
    const table = screen.getByRole('table', { name: 'The biggest folders and files on /' });
    const varRow = within(table).getByRole('button', { name: 'Close /var' }).closest('tr');
    expect(varRow).toHaveTextContent('/var60.0 GB72%+4.00 GB'); // name, size, share of the 83 GB used, change
    expect(within(table).getByText('lib/docker')).toBeInTheDocument();
    expect(within(table).queryByText('lib')).toBeNull(); // /usr is under 20%: closed
    fireEvent.click(within(table).getByRole('button', { name: 'Open /usr' }));
    expect(within(table).getByText('lib')).toBeInTheDocument();
    expect(within(table).getByText('file')).toBeInTheDocument();
    expect(within(table).getByRole('button', { name: 'Docker, see below' })).toBeInTheDocument();
    expect(within(table).getByText('Not measured').closest('tr')).toHaveTextContent('3.00 GB3.6%');
    expect(within(table).getByRole('columnheader', { name: 'Change in range' })).toBeInTheDocument();
    expect(screen.getByText(/measured 80.0 GB of 83.0 GB used/)).toBeInTheDocument();
  });

  it('leaves the change column out until there is an earlier measurement to compare with', () => {
    render(<DiskUsageCard q={q(disk({ filesystems: [firstScan()], docker: null }))} toMs={TO} />);
    const table = screen.getByRole('table', { name: 'The biggest folders and files on /' });
    expect(within(table).queryByRole('columnheader', { name: 'Change in range' })).toBeNull();
    expect(within(table).getAllByRole('columnheader')).toHaveLength(3);
    expect(within(table).getByText('Docker')).toBeInTheDocument(); // no Docker section to point to
  });

  it("shows Docker's space as one bar, its images by repository with what no container uses, and how to delete those", () => {
    render(<DiskUsageCard q={q(disk())} toMs={TO} />);
    const section = screen.getByRole('region', { name: 'Docker' });
    expect(within(section).getByText(/38.5 GB in all, 35.4 GB of it used by no container/)).toBeInTheDocument();
    const legend = within(section).getByRole('list', { name: "Parts of Docker's space" });
    expect(legend).toHaveTextContent('Images in use 3.00 GB');
    expect(legend).toHaveTextContent('Images no container uses 35.0 GB');
    expect(legend).toHaveTextContent('Volumes 410 MB(all unused)');

    const repos = within(section).getByRole('table', { name: 'Docker images by repository' });
    const rows = within(repos).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('akshay172/xamops-service1 in use · 15 unused668 MB9.40 GB');
    expect(rows[3]).toHaveTextContent('Other repositories4 unused—300 MB');
    expect(within(rows[3]).queryByRole('button')).toBeNull(); // the rest added up: nothing to open

    fireEvent.click(within(repos).getByRole('button', { name: 'Open akshay172/xamops-service' }));
    expect(within(repos).getByText('4dec2').closest('tr')).toHaveTextContent('4dec2in use668 MB');
    expect(within(repos).getByText('29oct').closest('tr')).toHaveTextContent('29octunused660 MB');
    expect(within(repos).getByText('and 13 smaller ones, not listed')).toBeInTheDocument();

    const others = within(section).getByRole('table', { name: "Docker's biggest volumes, logs and container layers" });
    expect(within(others).getByText('pg-data').closest('tr')).toHaveTextContent('volumeunused400 MB');
    expect(within(section).getByText(/deletes the images no container uses, about 35.0 GB/)).toBeInTheDocument();
    expect(within(section).queryByText(/older than 1.8.1/)).toBeNull();
  });

  it('shows the first repositories and the rest on request', () => {
    const many = Array.from({ length: 11 }, (_, i) => ({ name: `team/app${i}`, inUseImages: 0, unusedImages: 1, inUseBytes: 0, unusedBytes: (20 - i) * MIB }));
    render(<DiskUsageCard q={q(disk({ docker: docker({ repositories: many }) }))} toMs={TO} />);
    const repos = screen.getByRole('table', { name: 'Docker images by repository' });
    expect(within(repos).getAllByRole('row')).toHaveLength(1 + 8);
    fireEvent.click(screen.getByRole('button', { name: 'Show all 11 repositories' }));
    expect(within(repos).getAllByRole('row')).toHaveLength(1 + 11);
  });

  it('groups the biggest images by repository for an agent older than 1.8.1, and says the counts are partial', () => {
    const d = docker({ repositories: [] });
    const { repos, complete } = dockerRepositories(d);
    expect(complete).toBe(false);
    expect(repos.map((r) => [r.name, r.inUseImages, r.unusedImages])).toEqual([
      ['akshay172/xamops-service', 1, 2], ['akshay172/media-ops-service', 1, 1],
    ]);
    render(<DiskUsageCard q={q(disk({ docker: d }))} toMs={TO} />);
    expect(screen.getByText(/older than 1.8.1, which counts every image/)).toBeInTheDocument();
  });

  it('works with a backend that does not send repositories yet, as when UAT ships the frontend first', () => {
    const { repositories: _, ...old } = docker();
    const { repos, complete } = dockerRepositories(old);
    expect(complete).toBe(false);
    expect(repos.map((r) => r.name)).toEqual(['akshay172/xamops-service', 'akshay172/media-ops-service']);
    render(<DiskUsageCard q={q(disk({ docker: old }))} toMs={TO} />);
    expect(screen.getByRole('table', { name: 'Docker images by repository' })).toHaveTextContent('akshay172/xamops-service');
  });

  it('takes the tag off an image name, a registry port included', () => {
    expect(imageRepository('akshay172/xamops-service:4dec')).toBe('akshay172/xamops-service');
    expect(imageRepository('registry:5000/team/app:2')).toBe('registry:5000/team/app');
    expect(imageRepository('registry:5000/team/app')).toBe('registry:5000/team/app');
    expect(imageRepository('untagged 0123456789ab')).toBe('untagged');
  });

  it('says when a scan was cut short, and when a host needs the newer agent', () => {
    const { unmount } = render(<DiskUsageCard q={q(disk({ filesystems: [root({ complete: false })], docker: null }))} toMs={TO} />);
    expect(screen.getByText('Scan cut short')).toBeInTheDocument();
    unmount();
    render(<DiskUsageCard q={q(disk({ filesystems: [], docker: null }))} toMs={TO} />);
    expect(screen.getByText(/Needs XamPulse agent 1.8.0 or later/)).toBeInTheDocument();
  });
});
