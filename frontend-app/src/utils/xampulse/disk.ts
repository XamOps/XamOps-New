/**
 * Disk space wording and rules, the same as the backend's (DiskSpace.java): a filesystem 90% or more in use is fully
 * utilized, 75% filling up, under 20% of 10 GB or more under-utilized (space paid for that sits empty). The demo uses
 * the rules too, so it reads like a real fleet. Pure functions, unit-tested.
 */
import type { XpDisk, XpDiskFleet, XpDiskStatus, XpHostRow } from '../../types/xampulse';
import { formatBytes } from './format';

export const DISK_FULL_PCT = 90;
export const DISK_HIGH_PCT = 75;
export const DISK_UNDER_PCT = 20;
export const DISK_UNDER_MIN_BYTES = 10 * 1024 ** 3;

export const DISK_STATUS: Record<XpDiskStatus, { label: string; tone: 'crit' | 'warn' | 'ok' | 'info'; hint: string }> = {
  FULL: { label: 'Fully utilized', tone: 'crit', hint: '90% or more in use: add space or clean up before it fills.' },
  HIGH: { label: 'Filling up', tone: 'warn', hint: '75% to 90% in use.' },
  OK: { label: 'Healthy', tone: 'ok', hint: '20% to 75% in use.' },
  UNDER: { label: 'Under-utilized', tone: 'info', hint: 'Under 20% of 10 GB or more in use: space you pay for sits empty.' },
};

/** A filesystem's status from its share in use and its size. */
export function diskStatusOf(usedPct: number, sizeBytes: number): XpDiskStatus {
  if (usedPct >= DISK_FULL_PCT) return 'FULL';
  if (usedPct >= DISK_HIGH_PCT) return 'HIGH';
  return usedPct < DISK_UNDER_PCT && sizeBytes >= DISK_UNDER_MIN_BYTES ? 'UNDER' : 'OK';
}

/** A host's status: its fullest filesystem when that one is filling up, else UNDER when the host as a whole is. */
export function hostDiskStatus(disks: XpDisk[]): XpDiskStatus | null {
  if (!disks.length) return null;
  if (disks.some((d) => d.status === 'FULL')) return 'FULL';
  if (disks.some((d) => d.status === 'HIGH')) return 'HIGH';
  const used = disks.reduce((s, d) => s + d.usedBytes, 0);
  const free = disks.reduce((s, d) => s + d.freeBytes, 0);
  const size = disks.reduce((s, d) => s + d.sizeBytes, 0);
  const pct = used + free === 0 ? 0 : (used * 100) / (used + free);
  return pct < DISK_UNDER_PCT && size >= DISK_UNDER_MIN_BYTES ? 'UNDER' : 'OK';
}

/** "24.0 GB of 30.0 GB", or undefined when the host sent no sizes. */
export function diskLine(usedBytes: number | null | undefined, sizeBytes: number | null | undefined): string | undefined {
  return usedBytes == null || sizeBytes == null || sizeBytes <= 0 ? undefined : `${formatBytes(usedBytes)} of ${formatBytes(sizeBytes)}`;
}

/** Disk space across hosts (the fleet endpoint's reading): sizes added up, hosts per status, fullest and least used. */
export function diskFleet(rows: XpHostRow[], listed = 5): XpDiskFleet {
  const sized = rows.filter((r) => (r.diskSizeBytes ?? 0) > 0);
  const byStatus: Record<XpDiskStatus, number> = { FULL: 0, HIGH: 0, OK: 0, UNDER: 0 };
  sized.forEach((r) => { if (r.diskStatus) byStatus[r.diskStatus] += 1; });
  const sizeBytes = sized.reduce((s, r) => s + (r.diskSizeBytes ?? 0), 0);
  const usedBytes = sized.reduce((s, r) => s + (r.diskUsedBytes ?? 0), 0);
  const host = (r: XpHostRow) => ({ accountId: r.accountId, instanceId: r.instanceId, name: r.name, sizeBytes: r.diskSizeBytes ?? 0,
    usedBytes: r.diskUsedBytes ?? 0, fullestPct: r.diskPct, status: r.diskStatus ?? null });
  return {
    servers: sized.length, sizeBytes, usedBytes, unusedBytes: Math.max(0, sizeBytes - usedBytes), byStatus,
    fullest: sized.filter((r) => r.diskPct != null).sort((a, b) => (b.diskPct ?? 0) - (a.diskPct ?? 0)).slice(0, listed).map(host),
    underUsed: sized.filter((r) => r.diskStatus === 'UNDER')
      .sort((a, b) => ((b.diskSizeBytes ?? 0) - (b.diskUsedBytes ?? 0)) - ((a.diskSizeBytes ?? 0) - (a.diskUsedBytes ?? 0))).slice(0, listed).map(host),
  };
}
