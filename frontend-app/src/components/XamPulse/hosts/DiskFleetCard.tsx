import React from 'react';
import { Link } from 'react-router-dom';
import { HardDrive } from 'lucide-react';
import { Card, TonePill } from '../ui/ui';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { useHostsDiskSpace } from '../../../hooks/xampulse/useXamPulseQueries';
import { xamPulseHostPath } from '../../../constants/xampulseTabs';
import { formatBytes } from '../../../utils/xampulse/format';
import { DISK_STATUS, diskLine } from '../../../utils/xampulse/disk';
import type { XpDiskFleetHost, XpDiskStatus } from '../../../types/xampulse';

const ORDER: XpDiskStatus[] = ['FULL', 'HIGH', 'OK', 'UNDER'];

/** A host in one of the card's lists: its name to its storage section, its space and its status. */
const HostLine: React.FC<{ h: XpDiskFleetHost; unused?: boolean }> = ({ h, unused }) => {
  const ctx = useViewContext();
  const s = h.status ? DISK_STATUS[h.status] : undefined;
  return (
    <li>
      <Link to={`${ctx.link(xamPulseHostPath(h.instanceId, h.accountId))}#storage`}>{h.name}</Link>
      <span className="xp-muted"> · {unused ? `${formatBytes(h.sizeBytes - h.usedBytes)} unused of ${formatBytes(h.sizeBytes)}` : `${h.fullestPct == null ? '—' : `${Math.round(h.fullestPct)}%`} · ${diskLine(h.usedBytes, h.sizeBytes) ?? ''}`}</span>
      {s && h.status !== 'OK' && <> <TonePill tone={s.tone}>{s.label}</TonePill></>}
    </li>
  );
};

/**
 * Disk space across every host of the accounts (not one page of the list): how much there is, how much is used, how
 * many hosts are fully utilized, filling up, healthy or under-utilized, drawn as one bar each, and which hosts are
 * fullest or leave the most space unused.
 */
export const DiskFleetCard: React.FC = () => {
  const ctx = useViewContext();
  const q = useHostsDiskSpace(ctx.effectiveAccountIds);
  const f = q.data;
  if (!f || f.servers === 0) return null;
  const usedPct = f.sizeBytes ? (f.usedBytes * 100) / f.sizeBytes : 0;
  return (
    <Card title={<span className="xp-row" style={{ gap: 6 }}><HardDrive size={14} aria-hidden="true" /> Disk space</span>} id="xp-disk-fleet"
      actions={<span className="xp-hint">{f.servers} server{f.servers === 1 ? '' : 's'} · live 15-minute window</span>}>
      <div className="xp-disk-fleet">
        <div className="xp-disk-fleet__totals">
          <div><span className="xp-disk-fleet__n">{formatBytes(f.sizeBytes)}</span><span className="xp-muted">total size</span></div>
          <div><span className="xp-disk-fleet__n">{formatBytes(f.usedBytes)}</span><span className="xp-muted">used ({Math.round(usedPct)}%)</span></div>
          <div><span className="xp-disk-fleet__n">{formatBytes(f.unusedBytes)}</span><span className="xp-muted">unused</span></div>
        </div>
        <div className="xp-disk-bar" role="img" aria-label={`Fleet disk space: ${formatBytes(f.usedBytes)} used of ${formatBytes(f.sizeBytes)}`}>
          <span className="xp-disk-bar__used" data-level={usedPct >= 90 ? 'crit' : usedPct >= 75 ? 'warn' : 'ok'} style={{ width: `${Math.min(100, usedPct)}%` }} />
        </div>
        <h4 className="xp-disk-fleet__h">Servers by disk status</h4>
        <div className="xp-disk-status" role="list" aria-label="Servers by disk status">
          {ORDER.map((st) => {
            const n = f.byStatus[st] ?? 0;
            return (
              <div key={st} role="listitem" className="xp-disk-status__row" title={DISK_STATUS[st].hint}>
                <span className="xp-disk-status__label"><TonePill tone={DISK_STATUS[st].tone}>{DISK_STATUS[st].label}</TonePill></span>
                <span className="xp-disk-status__track" aria-hidden="true">
                  <span className="xp-disk-status__fill" data-tone={DISK_STATUS[st].tone} style={{ width: `${(n * 100) / f.servers}%` }} />
                </span>
                <span className="xp-disk-status__n">{n}</span>
              </div>
            );
          })}
        </div>
        <div className="xp-disk-fleet__lists">
          {f.fullest.length > 0 && <div><h4 className="xp-disk-fleet__h">Fullest</h4><ul>{f.fullest.map((h) => <HostLine key={`${h.accountId}:${h.instanceId}`} h={h} />)}</ul></div>}
          {f.underUsed.length > 0 && <div><h4 className="xp-disk-fleet__h">Most space unused</h4><ul>{f.underUsed.map((h) => <HostLine key={`${h.accountId}:${h.instanceId}`} h={h} unused />)}</ul></div>}
        </div>
      </div>
    </Card>
  );
};

export default DiskFleetCard;
