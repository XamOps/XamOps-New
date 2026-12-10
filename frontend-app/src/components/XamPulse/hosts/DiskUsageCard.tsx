import React, { useState } from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpDiskEntry, XpDiskFilesystem, XpDockerDiskItem, XpDockerDiskKind, XpHostDisk } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock, TonePill } from '../ui/ui';
import { formatAgo, formatBytes, formatPct } from '../../../utils/xampulse/format';

/** Folders holding at least this share of what was measured start opened, so the path to the biggest is visible. */
const OPEN_SHARE = 0.2;
const MIB = 1024 ** 2;
const GIB = 1024 ** 3;

export interface DiskNode { entry: XpDiskEntry; depth: number; name: string; children: DiskNode[] }

const under = (p: string, mount: string): boolean => mount === '/' || p === mount || p.startsWith(`${mount}/`);

const parentOf = (p: string): string => {
  const i = p.lastIndexOf('/');
  return i <= 0 ? '/' : p.slice(0, i);
};

/**
 * The reported folders and files of a filesystem as a tree, biggest first: each one under the nearest reported folder
 * above it (a folder too small to report leaves its big child one level up, named by the rest of its path).
 */
export function diskTree(fs: XpDiskFilesystem): DiskNode[] {
  const nodes = new Map<string, DiskNode>();
  const roots: DiskNode[] = [];
  for (const e of [...fs.entries].sort((a, b) => a.path.length - b.path.length)) {
    let parent: DiskNode | undefined;
    for (let p = parentOf(e.path); p !== fs.mountpoint && under(p, fs.mountpoint); p = parentOf(p)) {
      parent = nodes.get(p);
      if (parent) break;
    }
    const base = parent ? parent.entry.path : fs.mountpoint;
    const name = parent ? e.path.slice(base.length + 1) : e.path;
    const node: DiskNode = { entry: e, depth: parent ? parent.depth + 1 : 0, name, children: [] };
    nodes.set(e.path, node);
    (parent ? parent.children : roots).push(node);
  }
  const sort = (list: DiskNode[]) => {
    list.sort((a, b) => b.entry.bytes - a.entry.bytes || a.entry.path.localeCompare(b.entry.path));
    list.forEach((n) => sort(n.children));
  };
  sort(roots);
  return roots;
}

/** How much an entry grew over the range: "+1.2 GB", "-300 MB", "no change", or nothing without an earlier scan. */
export function growth(bytes: number, atStart: number | null, sizeBytes: number | null): { text: string; tone: 'warn' | 'muted' | 'none' } | null {
  if (atStart == null) return null;
  const d = bytes - atStart;
  if (Math.abs(d) < MIB) return { text: 'no change', tone: 'none' };
  if (d < 0) return { text: `−${formatBytes(-d)}`, tone: 'muted' };
  const big = d >= GIB || (sizeBytes != null && d >= sizeBytes * 0.01);
  return { text: `+${formatBytes(d)}`, tone: big ? 'warn' : 'none' };
}

const Growth: React.FC<{ g: ReturnType<typeof growth> }> = ({ g }) => {
  if (!g) return <span className="xp-muted">{'—'}</span>;
  return <span className={g.tone === 'muted' ? 'xp-muted' : undefined} style={g.tone === 'warn' ? { color: 'var(--xp-warn)', fontWeight: 600 } : undefined}>{g.text}</span>;
};

const TYPE_NOTE: Record<XpDiskEntry['type'], string | null> = { dir: null, file: 'file', docker: 'Docker' };

const Rows: React.FC<{ nodes: DiskNode[]; fs: XpDiskFilesystem; total: number; open: Set<string>; toggle: (p: string) => void }> = ({ nodes, fs, total, open, toggle }) => (
  <>
    {nodes.map((n) => {
      const share = total > 0 ? (n.entry.bytes / total) * 100 : 0;
      const isOpen = open.has(n.entry.path);
      return (
        <React.Fragment key={n.entry.path}>
          <tr>
            <td style={{ paddingLeft: 8 + n.depth * 18 }}>
              {n.children.length > 0 ? (
                <button type="button" className="xp-linkbtn" aria-expanded={isOpen} onClick={() => toggle(n.entry.path)} title={n.entry.path}
                  aria-label={`${isOpen ? 'Close' : 'Open'} ${n.entry.path}`}>
                  <span aria-hidden="true" style={{ display: 'inline-block', width: 12 }}>{isOpen ? '▾' : '▸'}</span>
                  <span className="xp-mono">{n.name}</span>
                </button>
              ) : (
                <span className="xp-mono" title={n.entry.path} style={{ paddingLeft: 12 }}>{n.name}</span>
              )}
              {TYPE_NOTE[n.entry.type] && <span className="xp-chip" style={{ marginLeft: 6 }}>{TYPE_NOTE[n.entry.type]}</span>}
            </td>
            <td style={{ minWidth: 120 }}>
              <div className="xp-disk-bar" aria-hidden="true" style={{ height: 6 }}>
                <span className="xp-disk-bar__used" data-level="ok" style={{ width: `${Math.min(100, share)}%`, background: n.entry.type === 'docker' ? 'var(--xp-info)' : undefined }} />
              </div>
            </td>
            <td className="xp-mono">{formatBytes(n.entry.bytes)}</td>
            <td className="xp-mono">{formatPct(share, share < 10 ? 1 : 0)}</td>
            <td className="xp-mono"><Growth g={growth(n.entry.bytes, n.entry.bytesAtStart, fs.sizeBytes)} /></td>
          </tr>
          {isOpen && <Rows nodes={n.children} fs={fs} total={total} open={open} toggle={toggle} />}
        </React.Fragment>
      );
    })}
  </>
);

const Filesystem: React.FC<{ fs: XpDiskFilesystem; toMs: number }> = ({ fs, toMs }) => {
  const tree = diskTree(fs);
  const total = fs.usedBytes ?? fs.measuredBytes ?? 0;
  const [open, setOpen] = useState<Set<string>>(() => {
    const s = new Set<string>();
    const walk = (list: DiskNode[]) => list.forEach((n) => {
      if (total > 0 && n.entry.bytes / total >= OPEN_SHARE && n.children.length > 0) {
        s.add(n.entry.path);
        walk(n.children);
      }
    });
    walk(tree);
    return s;
  });
  const toggle = (p: string) => setOpen((prev) => {
    const next = new Set(prev);
    if (next.has(p)) next.delete(p); else next.add(p);
    return next;
  });
  const g = fs.measuredBytes != null ? growth(fs.measuredBytes, fs.measuredBytesAtStart, fs.sizeBytes) : null;
  return (
    <div className="xp-disks__row" style={{ marginBottom: 14 }}>
      <div className="xp-disks__head">
        <strong className="xp-mono">{fs.mountpoint}</strong>
        <span className="xp-muted">
          measured {formatBytes(fs.measuredBytes)}{fs.usedBytes != null ? ` of ${formatBytes(fs.usedBytes)} used` : ''}
          {fs.measuredAt ? ` · ${formatAgo(fs.measuredAt, toMs)}` : ''}{fs.scanSeconds != null ? ` (took ${Math.max(1, Math.round(fs.scanSeconds))} s)` : ''}
        </span>
        <span className="xp-spacer" />
        {g && g.text !== 'no change' && <span className="xp-mono" title="Change in what was measured since the range's first scan"><Growth g={g} /> in range</span>}
        {fs.complete === false && (
          <span title="The scan ran out of time before it had measured everything, so these sizes are too small. It tries again in 15 minutes.">
            <TonePill tone="warn">Scan cut short</TonePill>
          </span>
        )}
      </div>
      {tree.length === 0 ? (
        <p className="xp-muted" style={{ margin: '4px 0 0', fontSize: 12.5 }}>Nothing here takes more than 64 MB or half a percent of what was measured.</p>
      ) : (
        <div className="xp-table-wrap">
          <table className="xp-table xp-table--compact">
            <caption className="xp-sr">The biggest folders and files on {fs.mountpoint}</caption>
            <thead>
              <tr><th scope="col">Folder or file</th><th scope="col"><span className="xp-sr">Share</span></th><th scope="col">Size</th><th scope="col">Of used</th><th scope="col">Change in range</th></tr>
            </thead>
            <tbody>
              <Rows nodes={tree} fs={fs} total={total} open={open} toggle={toggle} />
              {fs.notMeasuredBytes != null && fs.notMeasuredBytes >= 64 * MIB && (
                <tr>
                  <td style={{ paddingLeft: 20 }} title="Home folders and /tmp, which the agent is not allowed to read; files deleted while a process still holds them open; filesystem overhead.">
                    <span className="xp-muted">Not measured</span>
                  </td>
                  <td />
                  <td className="xp-mono">{formatBytes(fs.notMeasuredBytes)}</td>
                  <td className="xp-mono">{total > 0 ? formatPct((fs.notMeasuredBytes / total) * 100, 1) : '—'}</td>
                  <td />
                </tr>
              )}
            </tbody>
          </table>
        </div>
      )}
      {fs.notMeasuredBytes != null && fs.usedBytes != null && fs.notMeasuredBytes >= Math.max(GIB, fs.usedBytes * 0.1) && (
        <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
          {formatBytes(fs.notMeasuredBytes)} could not be measured: home folders and /tmp (the agent is not allowed to read them), or files that were
          deleted while a process still holds them open (<span className="xp-mono">sudo lsof +L1</span> lists those; restarting that process frees the space).
        </p>
      )}
    </div>
  );
};

const DOCKER_KIND: Record<XpDockerDiskKind, { label: string; hint: string }> = {
  images: { label: 'Images', hint: 'Every layer once. Could be freed: images no container uses.' },
  containers: { label: 'Container layers', hint: 'Files containers wrote outside their volumes. Could be freed: those of stopped containers.' },
  volumes: { label: 'Volumes', hint: 'Data containers keep. Could be freed: volumes no container refers to.' },
  build_cache: { label: 'Build cache', hint: 'Left behind by docker build. Could be freed: what no build is using.' },
  logs: { label: 'Container logs', hint: 'What containers wrote to stdout and stderr. Rotate them with the log options max-size and max-file.' },
};
const ITEM_KIND: Record<XpDockerDiskItem['kind'], string> = { image: 'image', container: 'container layer', logs: 'logs', volume: 'volume' };

const Docker: React.FC<{ d: NonNullable<XpHostDisk['docker']>; toMs: number }> = ({ d, toMs }) => {
  const total = d.kinds.reduce((a, k) => a + k.totalBytes, 0);
  const reclaim = d.kinds.reduce((a, k) => a + k.reclaimableBytes, 0);
  return (
    <div style={{ marginTop: 6 }}>
      <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        <strong>Docker</strong>
        <span className="xp-muted">{formatBytes(total)} in all{reclaim >= MIB ? `, ${formatBytes(reclaim)} of it used by no container` : ''} · {formatAgo(d.measuredAt, toMs)}</span>
      </div>
      <div className="xp-grid xp-grid--2" style={{ marginTop: 8 }}>
        <div className="xp-table-wrap">
          <table className="xp-table xp-table--compact">
            <caption className="xp-sr">Docker's disk use by kind</caption>
            <thead><tr><th scope="col">Kind</th><th scope="col">Size</th><th scope="col">Used by no container</th></tr></thead>
            <tbody>
              {d.kinds.map((k) => (
                <tr key={k.kind}>
                  <td title={DOCKER_KIND[k.kind]?.hint}>{DOCKER_KIND[k.kind]?.label ?? k.kind}</td>
                  <td className="xp-mono">{formatBytes(k.totalBytes)}</td>
                  <td className="xp-mono">{k.kind === 'logs' ? '—' : formatBytes(k.reclaimableBytes)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {d.items.length > 0 && (
          <div className="xp-table-wrap">
            <table className="xp-table xp-table--compact">
              <caption className="xp-sr">Docker's biggest images, container layers, logs and volumes</caption>
              <thead><tr><th scope="col">Biggest</th><th scope="col">What</th><th scope="col">Size</th></tr></thead>
              <tbody>
                {d.items.map((it) => (
                  <tr key={`${it.kind}:${it.name}`}>
                    <td>
                      <span className="xp-mono">{it.name}</span>
                      {!it.inUse && <span className="xp-chip" style={{ marginLeft: 6 }}>{it.kind === 'image' || it.kind === 'volume' ? 'unused' : 'stopped'}</span>}
                    </td>
                    <td>{ITEM_KIND[it.kind] ?? it.kind}</td>
                    <td className="xp-mono">{formatBytes(it.bytes)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
      <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
        As <span className="xp-mono">docker system df</span> counts it; an image&apos;s size here is what it does not share with other images.
        <span className="xp-mono"> docker system df -v</span> on the host lists each one.
      </p>
    </div>
  );
};

/**
 * "What is filling this disk?" The biggest folders and files of each filesystem (down to three levels, as du -x counts
 * them), how they changed over the range, what could not be measured, and Docker's own accounting with what no container
 * uses. Measured by the agent every 15 minutes; a host whose agent predates this says so instead of showing zeros.
 */
export const DiskUsageCard: React.FC<{ q: UseQueryResult<XpHostDisk, XpApiError>; toMs: number }> = ({ q, toMs }) => {
  if (q.isLoading) return <SkeletonBlock height={160} label="Loading what is using the disk" />;
  if (q.error) return <Card title="What is using the disk" id="xp-disk-usage"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const d = q.data;
  if (!d || (d.filesystems.length === 0 && !d.docker)) {
    return (
      <Card title="What is using the disk" id="xp-disk-usage">
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
          Needs XamPulse agent 1.8.0 or later on this host. It measures the biggest folders and Docker&apos;s images, volumes and logs every 15
          minutes, so the first measurement arrives a few minutes after this host&apos;s agent updates.
        </p>
      </Card>
    );
  }
  return (
    <Card title="What is using the disk" id="xp-disk-usage">
      <p className="xp-muted" style={{ margin: '0 0 10px', fontSize: 12 }}>
        Measured every 15 minutes the way <span className="xp-mono">du -x</span> measures it: folders and files of at least 64 MB, down to three levels.
        Change in range compares with the first measurement in the selected range.
      </p>
      {d.filesystems.map((fs) => <Filesystem key={fs.mountpoint} fs={fs} toMs={toMs} />)}
      {d.docker && <Docker d={d.docker} toMs={toMs} />}
    </Card>
  );
};

export default DiskUsageCard;
