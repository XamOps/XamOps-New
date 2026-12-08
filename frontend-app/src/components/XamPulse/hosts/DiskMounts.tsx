import React from 'react';
import { Card, TonePill } from '../ui/ui';
import { formatBytes } from '../../../utils/xampulse/format';
import { DISK_STATUS } from '../../../utils/xampulse/disk';
import type { XpDisk } from '../../../types/xampulse';

const level = (pct: number) => (pct >= 90 ? 'crit' : pct >= 75 ? 'warn' : 'ok');

/**
 * A host's filesystems now, as df reads them: each one's size, used and free space, its share in use drawn as a bar,
 * and whether it is fully utilized, filling up, healthy or under-utilized.
 */
export const DiskMounts: React.FC<{ disks: XpDisk[] }> = ({ disks }) => (
  <Card title="Disk space" id="xp-disks">
    <ul className="xp-disks" aria-label="Filesystems, with their size and use">
      {disks.map((d) => {
        const pct = Math.round(d.usedPct);
        const s = DISK_STATUS[d.status];
        return (
          <li key={d.mountpoint} className="xp-disks__row">
            <div className="xp-disks__head">
              <strong className="xp-mono">{d.mountpoint}</strong>
              <span className="xp-muted">{[d.device, d.type].filter(Boolean).join(' · ')}</span>
              <span className="xp-spacer" />
              <span title={s.hint}><TonePill tone={s.tone}>{s.label}</TonePill></span>
            </div>
            <div className="xp-disk-bar" role="img" aria-label={`${d.mountpoint}: ${formatBytes(d.usedBytes)} used of ${formatBytes(d.sizeBytes)}, ${pct}% in use`}>
              <span className="xp-disk-bar__used" data-level={level(d.usedPct)} style={{ width: `${Math.min(100, d.usedPct)}%` }} />
            </div>
            <div className="xp-disks__nums">
              <span><strong>{formatBytes(d.usedBytes)}</strong> used</span>
              <span><strong>{formatBytes(d.freeBytes)}</strong> free</span>
              <span><strong>{formatBytes(d.sizeBytes)}</strong> size</span>
              <span><strong>{pct}%</strong> in use</span>
            </div>
          </li>
        );
      })}
    </ul>
    <p className="xp-muted" style={{ margin: '8px 0 0', fontSize: 12 }}>
      Read as <span className="xp-mono">df</span> reads it: the size includes the space Linux keeps for root, so used and free can add up to a
      little less. Snap packages and read-only mounts are left out; a disk mounted twice is counted once.
    </p>
  </Card>
);

export default DiskMounts;
