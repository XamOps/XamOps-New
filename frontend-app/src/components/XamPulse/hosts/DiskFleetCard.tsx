import React from 'react';
import { Link } from 'react-router-dom';
import { CheckCircle2, HardDrive } from 'lucide-react';
import { Card, TonePill } from '../ui/ui';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { useHostsDiskSpace } from '../../../hooks/xampulse/useXamPulseQueries';
import { xamPulseHostPath } from '../../../constants/xampulseTabs';
import { formatBytes } from '../../../utils/xampulse/format';
import { DISK_STATUS, diskLine } from '../../../utils/xampulse/disk';
import type { XpDiskFleet, XpDiskFleetHost, XpDiskStatus } from '../../../types/xampulse';

/** The bar's and the legend's order: the most urgent first. */
const ORDER: XpDiskStatus[] = ['FULL', 'HIGH', 'OK', 'UNDER'];
/** Hosts named under "Needs a look"; the table below lists every host. */
const MAX_LISTED = 3;

const pctOf = (part: number, whole: number) => (whole > 0 ? (part * 100) / whole : 0);

/** "348 GB" with the unit set smaller, as on the KPI tiles. */
const Amount: React.FC<{ bytes: number }> = ({ bytes }) => {
  const [value, unit] = formatBytes(bytes).split(' ');
  return <>{value}{unit && <span className="xp-dfleet__unit">{unit}</span>}</>;
};

/** The hosts worth a look, the most urgent first: fully utilized, filling up, then under-utilized. Healthy ones are left out. */
export function needsALook(f: XpDiskFleet): XpDiskFleetHost[] {
  const filling = f.fullest.filter((h) => h.status === 'FULL' || h.status === 'HIGH');
  return [...filling, ...f.underUsed.filter((h) => h.status === 'UNDER')].slice(0, MAX_LISTED);
}

/** A host to look at: its name (to its storage section), its space, its share in use and its status. */
const HostRow: React.FC<{ h: XpDiskFleetHost; href: string; withId: boolean }> = ({ h, href, withId }) => {
  const s = h.status ? DISK_STATUS[h.status] : undefined;
  const pct = h.fullestPct ?? pctOf(h.usedBytes, h.sizeBytes);
  const detail = h.status === 'UNDER'
    ? `${formatBytes(h.sizeBytes - h.usedBytes)} unused of ${formatBytes(h.sizeBytes)}`
    : diskLine(h.usedBytes, h.sizeBytes);
  return (
    <li className="xp-dfleet__host">
      <span className="xp-dfleet__who">
        <Link to={href} className="xp-dfleet__name">{h.name}</Link>
        <span className="xp-dfleet__detail">{withId && `${h.instanceId} · `}{detail}</span>
      </span>
      <span className="xp-dfleet__mini" data-status={h.status ?? undefined} role="img" aria-label={`${h.name}: ${Math.round(pct)}% in use`}>
        <i style={{ width: `${Math.min(100, pct)}%` }} />
      </span>
      <span className="xp-dfleet__pct">{Math.round(pct)}%</span>
      <span>{s && <TonePill tone={s.tone}>{s.label}</TonePill>}</span>
    </li>
  );
};

/**
 * Disk space across every host of the accounts (not one page of the list), as three readings side by side: the space
 * used, the servers by status (one bar split by status, with a legend of counts), and the few hosts worth a look.
 */
export const DiskFleetView: React.FC<{ f: XpDiskFleet; hrefFor: (h: XpDiskFleetHost) => string }> = ({ f, hrefFor }) => {
  const usedPct = pctOf(f.usedBytes, f.sizeBytes);
  const meter: XpDiskStatus = usedPct >= 90 ? 'FULL' : usedPct >= 75 ? 'HIGH' : 'OK';
  const count = (st: XpDiskStatus) => f.byStatus[st] ?? 0;
  const label = (st: XpDiskStatus) => DISK_STATUS[st].label;
  const listed = needsALook(f);
  const toLook = count('FULL') + count('HIGH') + count('UNDER');
  const sameName = (h: XpDiskFleetHost) => listed.filter((o) => o.name === h.name).length > 1;
  return (
    <Card title={<span className="xp-row" style={{ gap: 6 }}><HardDrive size={14} aria-hidden="true" /> Disk space</span>} id="xp-disk-fleet"
      actions={<span className="xp-dfleet__scope">{f.servers} server{f.servers === 1 ? '' : 's'} · live 15-minute window</span>}>
      <div className="xp-dfleet">
        <div className="xp-dfleet__sec">
          <h3 className="xp-dfleet__label">Space used</h3>
          <div className="xp-dfleet__value"><span><Amount bytes={f.usedBytes} /></span><span className="xp-dfleet__of">of {formatBytes(f.sizeBytes)}</span></div>
          <span className="xp-dfleet__meter" data-status={meter} role="img" aria-label={`Fleet disk space: ${formatBytes(f.usedBytes)} used of ${formatBytes(f.sizeBytes)}`}>
            <i style={{ width: `${Math.min(100, usedPct)}%` }} />
          </span>
          <p className="xp-dfleet__cap">{Math.round(usedPct)}% used · {formatBytes(f.unusedBytes)} unused</p>
        </div>

        <div className="xp-dfleet__sec">
          <h3 className="xp-dfleet__label">Servers by status</h3>
          <div className="xp-dfleet__value"><span>{count('OK')}</span><span className="xp-dfleet__of">of {f.servers} healthy</span></div>
          <span className="xp-dfleet__seg" role="img"
            aria-label={`Servers by disk status: ${ORDER.map((st) => `${count(st)} ${label(st).toLowerCase()}`).join(', ')}`}>
            {ORDER.filter((st) => count(st) > 0).map((st) => (
              <span key={st} data-status={st} style={{ flexGrow: count(st) }}
                title={`${label(st)}: ${count(st)} of ${f.servers} (${Math.round(pctOf(count(st), f.servers))}%). ${DISK_STATUS[st].hint}`} />
            ))}
          </span>
          <ul className="xp-dfleet__legend" aria-label="Servers by disk status">
            {ORDER.map((st) => (
              <li key={st} data-zero={count(st) === 0 || undefined} title={DISK_STATUS[st].hint}>
                <span className="xp-dfleet__sw" data-status={st} aria-hidden="true" />{label(st)}<span className="xp-dfleet__n">{count(st)}</span>
              </li>
            ))}
          </ul>
        </div>

        <div className="xp-dfleet__sec">
          <h3 className="xp-dfleet__label">Needs a look{toLook > 0 && <span className="xp-dfleet__count">{toLook}</span>}</h3>
          {listed.length > 0 ? (
            <ul className="xp-dfleet__hosts" aria-label="Hosts that need a look">
              {listed.map((h) => <HostRow key={`${h.accountId}:${h.instanceId}`} h={h} href={hrefFor(h)} withId={sameName(h)} />)}
            </ul>
          ) : (
            <p className="xp-dfleet__ok"><CheckCircle2 size={14} aria-hidden="true" />No server is filling up or sitting mostly empty.</p>
          )}
          {toLook > listed.length && <p className="xp-dfleet__more">and {toLook - listed.length} more: see the Disk column below</p>}
        </div>
      </div>
    </Card>
  );
};

export const DiskFleetCard: React.FC = () => {
  const ctx = useViewContext();
  const q = useHostsDiskSpace(ctx.effectiveAccountIds);
  const f = q.data;
  if (!f || f.servers === 0) return null;
  return <DiskFleetView f={f} hrefFor={(h) => `${ctx.link(xamPulseHostPath(h.instanceId, h.accountId))}#storage`} />;
};

export default DiskFleetCard;
