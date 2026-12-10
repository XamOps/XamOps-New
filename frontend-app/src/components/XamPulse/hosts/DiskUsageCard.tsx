import React, { useState } from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpDiskEntry, XpDiskFilesystem, XpDockerDiskItem, XpDockerDiskKind, XpDockerRepository, XpHostDisk } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock, TonePill } from '../ui/ui';
import { formatAgo, formatBytes, formatPct } from '../../../utils/xampulse/format';

/** Folders holding at least this share of what was measured start opened, so the path to the biggest is visible. */
const OPEN_SHARE = 0.2;
/** Repositories shown before "Show all". */
const REPOS_SHOWN = 8;
const MIB = 1024 ** 2;
const GIB = 1024 ** 3;
const DOCKER_ID = 'xp-disk-docker';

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

/** The size beside a bar of its share, the bar as long as the share. */
const Share: React.FC<{ share: number; color?: string }> = ({ share, color }) => (
  <div className="xp-du__share">
    <div className="xp-disk-bar" aria-hidden="true">
      <span className="xp-disk-bar__used" data-level="ok" style={{ width: `${Math.min(100, Math.max(0, share))}%`, background: color }} />
    </div>
    <span className="xp-mono xp-du__pct">{formatPct(share, share < 10 ? 1 : 0)}</span>
  </div>
);

const scrollToDocker = () => document.getElementById(DOCKER_ID)?.scrollIntoView?.({ behavior: 'smooth', block: 'start' });

const Rows: React.FC<{ nodes: DiskNode[]; fs: XpDiskFilesystem; total: number; open: Set<string>; toggle: (p: string) => void; change: boolean; dockerBelow: boolean }> = (props) => {
  const { nodes, fs, total, open, toggle, change, dockerBelow } = props;
  return (
    <>
      {nodes.map((n) => {
        const share = total > 0 ? (n.entry.bytes / total) * 100 : 0;
        const isOpen = open.has(n.entry.path);
        return (
          <React.Fragment key={n.entry.path}>
            <tr>
              <td>
                <div className="xp-du__name" style={{ paddingLeft: n.depth * 20 }}>
                  {n.children.length > 0 ? (
                    <button type="button" className="xp-du__toggle" aria-expanded={isOpen} onClick={() => toggle(n.entry.path)} title={n.entry.path}
                      aria-label={`${isOpen ? 'Close' : 'Open'} ${n.entry.path}`}>
                      <span className="xp-du__chev" aria-hidden="true">{isOpen ? '▾' : '▸'}</span>
                      <span className="xp-mono">{n.name}</span>
                    </button>
                  ) : (
                    <>
                      <span className="xp-du__chev" aria-hidden="true" />
                      <span className="xp-mono" title={n.entry.path}>{n.name}</span>
                    </>
                  )}
                  {n.entry.type === 'file' && <span className="xp-label">file</span>}
                  {n.entry.type === 'docker' && (dockerBelow
                    ? <button type="button" className="xp-label" onClick={scrollToDocker} title="Docker's own accounting of this folder">Docker, see below</button>
                    : <span className="xp-label">Docker</span>)}
                </div>
              </td>
              <td className="xp-mono xp-du__num">{formatBytes(n.entry.bytes)}</td>
              <td><Share share={share} color={n.entry.type === 'docker' ? 'var(--xp-info)' : undefined} /></td>
              {change && <td className="xp-mono xp-du__num"><Growth g={growth(n.entry.bytes, n.entry.bytesAtStart, fs.sizeBytes)} /></td>}
            </tr>
            {isOpen && <Rows {...props} nodes={n.children} />}
          </React.Fragment>
        );
      })}
    </>
  );
};

const Filesystem: React.FC<{ fs: XpDiskFilesystem; toMs: number; dockerBelow: boolean }> = ({ fs, toMs, dockerBelow }) => {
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
  // The change column only once there is an earlier measurement to compare with.
  const change = fs.measuredBytesAtStart != null || fs.entries.some((e) => e.bytesAtStart != null);
  const g = fs.measuredBytes != null ? growth(fs.measuredBytes, fs.measuredBytesAtStart, fs.sizeBytes) : null;
  const notMeasured = fs.notMeasuredBytes != null && fs.notMeasuredBytes >= 64 * MIB ? fs.notMeasuredBytes : null;
  return (
    <div className="xp-disks__row" style={{ marginBottom: 18 }}>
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
          <table className="xp-table xp-table--compact xp-du">
            <caption className="xp-sr">The biggest folders and files on {fs.mountpoint}</caption>
            <colgroup>
              <col />
              <col style={{ width: 100 }} />
              <col style={{ width: '34%' }} />
              {change && <col style={{ width: 140 }} />}
            </colgroup>
            <thead>
              <tr>
                <th scope="col">Folder or file</th>
                <th scope="col" className="xp-num">Size</th>
                <th scope="col">Of used</th>
                {change && <th scope="col" className="xp-num">Change in range</th>}
              </tr>
            </thead>
            <tbody>
              <Rows nodes={tree} fs={fs} total={total} open={open} toggle={toggle} change={change} dockerBelow={dockerBelow} />
              {notMeasured != null && (
                <tr>
                  <td title="Home folders and /tmp, which the agent is not allowed to read; files deleted while a process still holds them open; filesystem overhead.">
                    <div className="xp-du__name"><span className="xp-du__chev" aria-hidden="true" /><span className="xp-muted">Not measured</span></div>
                  </td>
                  <td className="xp-mono xp-du__num">{formatBytes(notMeasured)}</td>
                  <td>{total > 0 ? <Share share={(notMeasured / total) * 100} color="var(--xp-nodata)" /> : null}</td>
                  {change && <td />}
                </tr>
              )}
            </tbody>
          </table>
        </div>
      )}
      {notMeasured != null && fs.usedBytes != null && notMeasured >= Math.max(GIB, fs.usedBytes * 0.1) && (
        <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
          {formatBytes(notMeasured)} could not be measured: home folders and /tmp (the agent is not allowed to read them), or files that were
          deleted while a process still holds them open (<span className="xp-mono">sudo lsof +L1</span> lists those; restarting that process frees the space).
        </p>
      )}
    </div>
  );
};

/** The repository of an image name: "registry:5000/team/app" of "registry:5000/team/app:2"; untagged images are one group. */
export function imageRepository(name: string): string {
  if (name.startsWith('untagged ')) return 'untagged';
  const colon = name.lastIndexOf(':');
  return colon > name.lastIndexOf('/') ? name.slice(0, colon) : name;
}

/**
 * Docker's images by repository, the most that could be deleted first: as the agent counts every image (1.8.1 and
 * later), else from the biggest items an older agent sends (then partial: complete is false). An older backend sends
 * no repositories at all: the same as an older agent.
 */
export function dockerRepositories(d: NonNullable<XpHostDisk['docker']>): { repos: XpDockerRepository[]; complete: boolean } {
  const counted = d.repositories ?? [];
  if (counted.length > 0) return { repos: counted, complete: true };
  const by = new Map<string, XpDockerRepository>();
  for (const it of d.items.filter((i) => i.kind === 'image')) {
    const name = imageRepository(it.name);
    const r = by.get(name) ?? { name, inUseImages: 0, unusedImages: 0, inUseBytes: 0, unusedBytes: 0 };
    if (it.inUse) { r.inUseImages += 1; r.inUseBytes += it.bytes; } else { r.unusedImages += 1; r.unusedBytes += it.bytes; }
    by.set(name, r);
  }
  const repos = [...by.values()].sort((a, b) => b.unusedBytes - a.unusedBytes || b.inUseBytes - a.inUseBytes || a.name.localeCompare(b.name));
  return { repos, complete: false };
}

const repoLabel = (name: string) => (name === 'untagged' ? 'Untagged images' : name === 'other' ? 'Other repositories' : name);

const imagesText = (r: XpDockerRepository) =>
  [r.inUseImages > 0 ? `${r.inUseImages} in use` : '', r.unusedImages > 0 ? `${r.unusedImages} unused` : ''].filter(Boolean).join(' · ');

interface Segment { key: string; label: string; bytes: number; unused?: number; color: string; opacity?: number; hint: string }

/** Docker's space in bar order: images in use, images nothing uses, then the rest. */
function dockerSegments(d: NonNullable<XpHostDisk['docker']>): Segment[] {
  const k = new Map(d.kinds.map((x) => [x.kind, x]));
  const total = (kind: XpDockerDiskKind) => k.get(kind)?.totalBytes ?? 0;
  const unused = (kind: XpDockerDiskKind) => Math.min(total(kind), k.get(kind)?.reclaimableBytes ?? 0);
  return [
    { key: 'images-used', label: 'Images in use', bytes: total('images') - unused('images'), color: 'var(--xp-info)', hint: 'What the images containers run from take, every layer once.' },
    { key: 'images-unused', label: 'Images no container uses', bytes: unused('images'), color: 'var(--xp-info)', opacity: 0.5, hint: 'Images no container, running or stopped, was created from: they could be deleted.' },
    { key: 'containers', label: 'Container layers', bytes: total('containers'), unused: unused('containers'), color: 'var(--xp-violet)', hint: 'Files containers wrote outside their volumes. Unused: those of stopped containers.' },
    { key: 'volumes', label: 'Volumes', bytes: total('volumes'), unused: unused('volumes'), color: 'var(--xp-accent)', hint: 'Data containers keep. Unused: volumes no container refers to.' },
    { key: 'build_cache', label: 'Build cache', bytes: total('build_cache'), unused: unused('build_cache'), color: 'var(--xp-nodata)', hint: 'Left behind by docker build. Unused: what no build is using.' },
    { key: 'logs', label: 'Container logs', bytes: total('logs'), color: 'var(--xp-warn)', hint: 'What containers wrote to stdout and stderr. Rotate them with the log options max-size and max-file.' },
  ].filter((s) => s.bytes >= MIB);
}

const ITEM_KIND: Record<XpDockerDiskItem['kind'], string> = { image: 'image', container: 'container layer', logs: 'logs', volume: 'volume' };

const Repositories: React.FC<{ d: NonNullable<XpHostDisk['docker']> }> = ({ d }) => {
  const { repos, complete } = dockerRepositories(d);
  const [open, setOpen] = useState<Set<string>>(new Set());
  const [all, setAll] = useState(false);
  if (repos.length === 0) return null;
  const shown = all ? repos : repos.slice(0, REPOS_SHOWN);
  const toggle = (name: string) => setOpen((prev) => {
    const next = new Set(prev);
    if (next.has(name)) next.delete(name); else next.add(name);
    return next;
  });
  return (
    <div className="xp-table-wrap" style={{ marginTop: 14 }}>
      <table className="xp-table xp-table--compact xp-du">
        <caption className="xp-sr">Docker images by repository</caption>
        <colgroup><col /><col style={{ width: 190 }} /><col style={{ width: 110 }} /><col style={{ width: 170 }} /></colgroup>
        <thead>
          <tr>
            <th scope="col">Images by repository</th>
            <th scope="col">Images</th>
            <th scope="col" className="xp-num">In use</th>
            <th scope="col" className="xp-num">No container uses</th>
          </tr>
        </thead>
        <tbody>
          {shown.map((r) => {
            const tags = d.items.filter((it) => it.kind === 'image' && imageRepository(it.name) === r.name);
            const canOpen = tags.length > 0 && r.name !== 'other';
            const isOpen = canOpen && open.has(r.name);
            const missing = r.inUseImages + r.unusedImages - tags.length;
            return (
              <React.Fragment key={r.name}>
                <tr>
                  <td>
                    <div className="xp-du__name">
                      {canOpen ? (
                        <button type="button" className="xp-du__toggle" aria-expanded={isOpen} onClick={() => toggle(r.name)}
                          aria-label={`${isOpen ? 'Close' : 'Open'} ${repoLabel(r.name)}`}>
                          <span className="xp-du__chev" aria-hidden="true">{isOpen ? '▾' : '▸'}</span>
                          <span className={r.name === 'untagged' || r.name === 'other' ? 'xp-muted' : 'xp-mono'}>{repoLabel(r.name)}</span>
                        </button>
                      ) : (
                        <><span className="xp-du__chev" aria-hidden="true" /><span className={r.name === 'untagged' || r.name === 'other' ? 'xp-muted' : 'xp-mono'}>{repoLabel(r.name)}</span></>
                      )}
                    </div>
                  </td>
                  <td>{imagesText(r)}</td>
                  <td className="xp-mono xp-du__num">{r.inUseBytes > 0 ? formatBytes(r.inUseBytes) : <span className="xp-muted">—</span>}</td>
                  <td className="xp-mono xp-du__num">{r.unusedBytes > 0 ? formatBytes(r.unusedBytes) : <span className="xp-muted">—</span>}</td>
                </tr>
                {isOpen && tags.map((it) => (
                  <tr key={it.name} className="xp-du__sub">
                    <td>
                      <div className="xp-du__name" style={{ paddingLeft: 20 }}>
                        <span className="xp-du__chev" aria-hidden="true" />
                        <span className="xp-mono">{r.name === 'untagged' ? it.name.replace(/^untagged /, '') : it.name.slice(r.name.length + 1) || it.name}</span>
                      </div>
                    </td>
                    <td>{it.inUse ? <span className="xp-label xp-label--ok">in use</span> : <span className="xp-label">unused</span>}</td>
                    <td className="xp-mono xp-du__num">{it.inUse ? formatBytes(it.bytes) : ''}</td>
                    <td className="xp-mono xp-du__num">{it.inUse ? '' : formatBytes(it.bytes)}</td>
                  </tr>
                ))}
                {isOpen && missing > 0 && (
                  <tr className="xp-du__sub">
                    <td colSpan={4}>
                      <div className="xp-du__name xp-muted" style={{ paddingLeft: 20 }}><span className="xp-du__chev" aria-hidden="true" />and {missing} smaller {missing === 1 ? 'one' : 'ones'}, not listed</div>
                    </td>
                  </tr>
                )}
              </React.Fragment>
            );
          })}
        </tbody>
      </table>
      {repos.length > REPOS_SHOWN && (
        <button type="button" className="xp-linkbtn" style={{ marginTop: 6, fontSize: 12 }} onClick={() => setAll((v) => !v)}>
          {all ? 'Show fewer' : `Show all ${repos.length} repositories`}
        </button>
      )}
      {!complete && (
        <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
          From Docker&apos;s 25 biggest items only: this host&apos;s agent is older than 1.8.1, which counts every image.
        </p>
      )}
    </div>
  );
};

/** Volumes, logs and container layers among the biggest items: images are listed by repository above. */
const OtherItems: React.FC<{ items: XpDockerDiskItem[] }> = ({ items }) => {
  const rest = items.filter((it) => it.kind !== 'image').slice(0, REPOS_SHOWN);
  if (rest.length === 0) return null;
  return (
    <div className="xp-table-wrap" style={{ marginTop: 14 }}>
      <table className="xp-table xp-table--compact xp-du">
        <caption className="xp-sr">Docker's biggest volumes, logs and container layers</caption>
        <colgroup><col /><col style={{ width: 190 }} /><col style={{ width: 110 }} /><col style={{ width: 170 }} /></colgroup>
        <thead>
          <tr><th scope="col">Biggest volumes, logs and layers</th><th scope="col">What</th><th scope="col" className="xp-num">Size</th><th scope="col" /></tr>
        </thead>
        <tbody>
          {rest.map((it) => (
            <tr key={`${it.kind}:${it.name}`}>
              <td><div className="xp-du__name"><span className="xp-du__chev" aria-hidden="true" /><span className="xp-mono">{it.name}</span></div></td>
              <td>
                {ITEM_KIND[it.kind] ?? it.kind}
                {!it.inUse && <span className="xp-label" style={{ marginLeft: 6 }}>{it.kind === 'volume' ? 'unused' : 'stopped'}</span>}
              </td>
              <td className="xp-mono xp-du__num">{formatBytes(it.bytes)}</td>
              <td />
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
};

const Docker: React.FC<{ d: NonNullable<XpHostDisk['docker']>; toMs: number }> = ({ d, toMs }) => {
  const total = d.kinds.reduce((a, k) => a + k.totalBytes, 0);
  const reclaim = d.kinds.reduce((a, k) => a + Math.min(k.totalBytes, k.reclaimableBytes), 0);
  const segments = dockerSegments(d);
  const unusedImages = segments.find((s) => s.key === 'images-unused')?.bytes ?? 0;
  const pct = (b: number) => (total > 0 ? (b / total) * 100 : 0);
  return (
    <section id={DOCKER_ID} aria-label="Docker" style={{ marginTop: 6, scrollMarginTop: 80 }}>
      <div className="xp-disks__head">
        <strong>Docker</strong>
        <span className="xp-muted">
          {formatBytes(total)} in all{reclaim >= MIB ? `, ${formatBytes(reclaim)} of it used by no container` : ''} · {formatAgo(d.measuredAt, toMs)}
        </span>
      </div>
      {total > 0 && (
        <>
          <div className="xp-membar" style={{ marginTop: 8 }} role="img" aria-label={segments.map((s) => `${s.label} ${formatBytes(s.bytes)}`).join(', ')}>
            {segments.map((s) => (
              <span key={s.key} className="xp-membar__seg" title={`${s.label}: ${formatBytes(s.bytes)} (${formatPct(pct(s.bytes))}). ${s.hint}`}
                style={{ width: `${pct(s.bytes)}%`, background: s.color, opacity: s.opacity }} />
            ))}
          </div>
          <ul className="xp-membar-legend" aria-label="Parts of Docker's space">
            {segments.map((s) => (
              <li key={s.key} title={s.hint}>
                <span className="xp-swatch" aria-hidden="true" style={{ background: s.color, opacity: s.opacity }} />
                {s.label} <span className="xp-mono">{formatBytes(s.bytes)}</span>
                {s.unused != null && s.unused >= MIB && (
                  <span className="xp-muted">{s.unused >= s.bytes - MIB ? '(all unused)' : `(${formatBytes(s.unused)} unused)`}</span>
                )}
              </li>
            ))}
          </ul>
        </>
      )}
      <Repositories d={d} />
      <OtherItems items={d.items} />
      {unusedImages >= GIB && (
        <p style={{ margin: '10px 0 0', fontSize: 12.5 }}>
          <span className="xp-mono">docker image prune -a</span> on this host deletes the images no container uses, about {formatBytes(unusedImages)}.
          A container started later from one of them downloads it again.
        </p>
      )}
      <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
        As <span className="xp-mono">docker system df</span> counts it. An image&apos;s size is what it does not share with other images, so the old images of
        one repository can free more together than they add up to here. <span className="xp-mono">docker system df -v</span> on the host lists each one.
      </p>
    </section>
  );
};

/**
 * "What is filling this disk?" The biggest folders and files of each filesystem (down to three levels, as du -x counts
 * them), how they changed over the range, what could not be measured, and Docker's own accounting: what its space is,
 * and its images by repository with what no container uses. Measured by the agent every 15 minutes; a host whose agent
 * predates this says so instead of showing zeros.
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
      <p className="xp-muted" style={{ margin: '0 0 12px', fontSize: 12 }}>
        Measured every 15 minutes the way <span className="xp-mono">du -x</span> measures it: folders and files of at least 64 MB, down to three levels.
      </p>
      {d.filesystems.map((fs) => <Filesystem key={fs.mountpoint} fs={fs} toMs={toMs} dockerBelow={d.docker != null} />)}
      {d.docker && <Docker d={d.docker} toMs={toMs} />}
    </Card>
  );
};

export default DiskUsageCard;
