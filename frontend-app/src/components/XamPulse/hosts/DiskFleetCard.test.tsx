import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { DiskFleetView, needsALook } from './DiskFleetCard';
import type { XpDiskFleet, XpDiskFleetHost } from '../../../types/xampulse';

const GIB = 1024 ** 3;
const host = (name: string, instanceId: string, sizeGib: number, usedGib: number, status: XpDiskFleetHost['status']): XpDiskFleetHost =>
  ({ accountId: 1, instanceId, name, sizeBytes: sizeGib * GIB, usedBytes: usedGib * GIB, fullestPct: (usedGib * 100) / sizeGib, status });

const uat = host('XamOps-UAT-Application', 'i-056a54676c53bbd0f', 100, 84, 'HIGH');
const redis = host('XamOps-ProdDB-Redis', 'i-09e0d0e2039cce0cd', 200, 128, 'OK');
const app1 = host('xamops-prod-app-10jun', 'i-05e840592fa4502a3', 200, 64, 'OK');
const app2 = host('xamops-prod-app-10jun', 'i-0f4acc2743481ecaa', 200, 64, 'OK');
const nk8 = host('nk8-prod-system-Node', 'i-00c80faef4001ab17', 60, 7, 'UNDER');

/** As the fleet endpoint answers: the 5 fullest whatever their status, and the 5 leaving the most space unused. */
const fleet = (all: XpDiskFleetHost[], byStatus: XpDiskFleet['byStatus']): XpDiskFleet => {
  const size = all.reduce((a, h) => a + h.sizeBytes, 0);
  const used = all.reduce((a, h) => a + h.usedBytes, 0);
  return {
    servers: all.length, sizeBytes: size, usedBytes: used, unusedBytes: size - used, byStatus,
    fullest: [...all].sort((a, b) => (b.fullestPct ?? 0) - (a.fullestPct ?? 0)).slice(0, 5),
    underUsed: all.filter((h) => h.status === 'UNDER').slice(0, 5),
  };
};

const show = (f: XpDiskFleet) => render(
  <MemoryRouter><DiskFleetView f={f} hrefFor={(h) => `/xampulse/hosts/${h.instanceId}#storage`} /></MemoryRouter>,
);

describe('DiskFleetCard', () => {
  it('reads as three figures: the space used, the servers by status and the hosts to look at', () => {
    show(fleet([uat, redis, app1, app2, nk8], { FULL: 0, HIGH: 1, OK: 3, UNDER: 1 }));
    const card = screen.getByRole('region', { name: 'Disk space' });
    expect(card).toHaveTextContent('5 servers · live 15-minute window');
    expect(within(card).getByRole('img', { name: 'Fleet disk space: 347 GB used of 760 GB' })).toBeInTheDocument();
    expect(within(card).getByText('46% used · 413 GB unused')).toBeInTheDocument();

    expect(within(card).getByText('of 5 healthy').parentElement).toHaveTextContent(/^3of 5 healthy$/);
    const bar = within(card).getByRole('img', { name: /^Servers by disk status:/ });
    expect(bar).toHaveAccessibleName('Servers by disk status: 0 fully utilized, 1 filling up, 3 healthy, 1 under-utilized');
    expect([...bar.children].map((s) => s.getAttribute('data-status'))).toEqual(['HIGH', 'OK', 'UNDER']); // nothing drawn for 0
    const legend = within(card).getByRole('list', { name: 'Servers by disk status' });
    expect(within(legend).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Fully utilized0', 'Filling up1', 'Healthy3', 'Under-utilized1']);
  });

  it('names only the hosts that are filling up or mostly empty, the most urgent first, healthy ones left to the table', () => {
    show(fleet([uat, redis, app1, app2, nk8], { FULL: 0, HIGH: 1, OK: 3, UNDER: 1 }));
    const list = screen.getByRole('list', { name: 'Hosts that need a look' });
    const rows = within(list).getAllByRole('listitem');
    expect(rows.map((r) => within(r).getByRole('link').textContent)).toEqual(['XamOps-UAT-Application', 'nk8-prod-system-Node']);
    expect(rows[0]).toHaveTextContent('84.0 GB of 100 GB');
    expect(rows[0]).toHaveTextContent('84%');
    expect(rows[0]).toHaveTextContent('Filling up');
    expect(within(rows[0]).getByRole('link')).toHaveAttribute('href', '/xampulse/hosts/i-056a54676c53bbd0f#storage');
    expect(rows[1]).toHaveTextContent('53.0 GB unused of 60.0 GB');
    expect(rows[1]).toHaveTextContent('Under-utilized');
    expect(screen.getByText('Needs a look')).toHaveTextContent('Needs a look2');
    expect(screen.queryByText(/more: see the Disk column/)).not.toBeInTheDocument();
  });

  it('lists at most three, says how many more there are, and tells same-named hosts apart by instance id', () => {
    const full1 = host('media-encoder', 'i-0a1b2c3d4e5f60718', 500, 470, 'FULL');
    const full2 = host('media-encoder', 'i-0b2c3d4e5f6071829', 500, 460, 'FULL');
    const f = fleet([full1, full2, uat, redis, nk8], { FULL: 2, HIGH: 1, OK: 1, UNDER: 1 });
    expect(needsALook(f).map((h) => h.instanceId)).toEqual([full1.instanceId, full2.instanceId, uat.instanceId]);
    show(f);
    const rows = within(screen.getByRole('list', { name: 'Hosts that need a look' })).getAllByRole('listitem');
    expect(rows).toHaveLength(3);
    expect(rows[0]).toHaveTextContent('i-0a1b2c3d4e5f60718 · 470 GB of 500 GB');
    expect(rows[1]).toHaveTextContent('i-0b2c3d4e5f6071829 · 460 GB of 500 GB');
    expect(rows[2]).not.toHaveTextContent(uat.instanceId); // its name is its own
    expect(screen.getByText('and 1 more: see the Disk column below')).toBeInTheDocument();
  });

  it('says so when no host needs a look', () => {
    show(fleet([redis, app1, app2], { FULL: 0, HIGH: 0, OK: 3, UNDER: 0 }));
    expect(screen.queryByRole('list', { name: 'Hosts that need a look' })).not.toBeInTheDocument();
    expect(screen.getByText('No server is filling up or sitting mostly empty.')).toBeInTheDocument();
    expect(screen.getByText('Needs a look')).toHaveTextContent(/^Needs a look$/);
  });
});
