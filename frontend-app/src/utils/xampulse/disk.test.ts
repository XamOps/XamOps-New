import { describe, expect, it } from 'vitest';
import { DISK_STATUS, diskFleet, diskLine, diskStatusOf, hostDiskStatus } from './disk';
import type { XpDisk, XpHostRow } from '../../types/xampulse';

const GB = 1024 ** 3;
const disk = (mountpoint: string, sizeGb: number, usedGb: number, freeGb: number): XpDisk => {
  const usedPct = Math.round((usedGb * 1000) / (usedGb + freeGb)) / 10;
  return { mountpoint, sizeBytes: sizeGb * GB, usedBytes: usedGb * GB, freeBytes: freeGb * GB, usedPct, status: diskStatusOf(usedPct, sizeGb * GB) };
};
const row = (id: string, pct: number | null, sizeGb?: number, usedGb?: number, status?: XpHostRow['diskStatus']): XpHostRow => ({
  accountId: 1, instanceId: id, name: id, region: 'ap-south-1', platform: 'linux', state: 'running', health: 'OK', score: 90,
  cpuPct: 10, memPct: 20, diskPct: pct, netInBps: null, netOutBps: null, load1: null, cpuSpark: [], lastSeenAt: null, agentStatus: 'ACTIVE',
  collectionLevel: 'T1', tags: {}, diskSizeBytes: sizeGb == null ? undefined : sizeGb * GB, diskUsedBytes: usedGb == null ? undefined : usedGb * GB, diskStatus: status,
});

describe('disk space', () => {
  it('names a filesystem fully utilized, filling up, healthy or under-utilized, as the backend does', () => {
    expect(diskStatusOf(90, 100 * GB)).toBe('FULL');
    expect(diskStatusOf(75, 100 * GB)).toBe('HIGH');
    expect(diskStatusOf(20, 100 * GB)).toBe('OK');
    expect(diskStatusOf(19.9, 100 * GB)).toBe('UNDER');
    expect(diskStatusOf(5, 8 * GB)).toBe('OK'); // a small root volume is not wasted space
    expect(DISK_STATUS.FULL.label).toBe('Fully utilized');
    expect(DISK_STATUS.UNDER.label).toBe('Under-utilized');
  });

  it('judges a host by its fullest filesystem, else by its space as a whole', () => {
    expect(hostDiskStatus([disk('/', 30, 12, 18), disk('/data', 500, 470, 5)])).toBe('FULL');
    expect(hostDiskStatus([disk('/', 30, 12, 18), disk('/data', 250, 30, 220)])).toBe('UNDER');
    expect(hostDiskStatus([])).toBeNull();
    expect(diskLine(24 * GB, 30 * GB)).toBe('24.0 GB of 30.0 GB');
    expect(diskLine(null, 30 * GB)).toBeUndefined();
  });

  it('adds the fleet up and lists the fullest hosts and those leaving the most space unused', () => {
    const f = diskFleet([row('i-full', 98, 500, 490, 'FULL'), row('i-ok', 40, 100, 40, 'OK'), row('i-under', 8, 1000, 80, 'UNDER'),
      row('i-small', 10, 30, 3, 'UNDER'), row('i-nodata', null)]);
    expect(f.servers).toBe(4);
    expect(f.sizeBytes).toBe(1630 * GB);
    expect(f.unusedBytes).toBe(1017 * GB);
    expect(f.byStatus).toEqual({ FULL: 1, HIGH: 0, OK: 1, UNDER: 2 });
    expect(f.fullest[0].instanceId).toBe('i-full');
    expect(f.underUsed.map((h) => h.instanceId)).toEqual(['i-under', 'i-small']);
  });
});
