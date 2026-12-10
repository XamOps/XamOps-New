import React from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpHostMemory, XpMemoryKind, XpMemoryOwner } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock, TonePill } from '../ui/ui';
import { SERIES_COLORS, TimeSeriesChart, type ChartMarker, type ChartSeries } from '../charts/TimeSeriesChart';
import { formatBytes, formatPct } from '../../../utils/xampulse/format';

/** Swap this full, with something in it, is worth saying: the next spike has nowhere to go. */
export const SWAP_FULL_PCT = 80;

interface KindStyle { label: string; color: string; opacity?: number; hint: string; held: boolean }

/** How each part of RAM is drawn, in bar order: what apps and the kernel hold, then cache handed back on demand, then free. */
export const MEMORY_KINDS: Record<XpMemoryKind, KindStyle> = {
  apps: { label: 'Apps', color: 'var(--xp-info)', held: true, hint: 'What processes allocated for themselves (heaps, stacks), containers included.' },
  shared: { label: 'Shared', color: 'var(--xp-violet)', held: true, hint: 'tmpfs files (/dev/shm, /run) and memory processes share.' },
  kernel: { label: 'Kernel', color: 'var(--xp-warn)', held: true, hint: 'Kernel memory that is not a cache: page tables, stacks, unreclaimable slab.' },
  other: { label: 'Other', color: 'var(--xp-nodata)', held: true, hint: 'What the kernel does not itemise: huge pages, drivers.' },
  file_cache: { label: 'File cache', color: 'var(--xp-accent)', opacity: 0.55, held: false, hint: 'Recently read files kept in RAM; handed back as soon as apps need memory.' },
  kernel_cache: { label: 'Kernel cache', color: 'var(--xp-accent)', opacity: 0.3, held: false, hint: 'File names and attributes the kernel keeps (dentries, inodes); handed back too.' },
  free: { label: 'Free', color: 'var(--xp-surface2)', held: false, hint: 'Not used at all.' },
};
const ORDER: XpMemoryKind[] = ['apps', 'shared', 'kernel', 'other', 'file_cache', 'kernel_cache', 'free'];

export interface MemorySplit { total: number; held: number; cache: number; free: number; parts: { kind: XpMemoryKind; bytes: number }[] }

/** The RAM in bar order, and what is held (apps and kernel), cache (handed back on demand) and free. */
export function memorySplit(m: XpHostMemory): MemorySplit | null {
  if (!m.totalBytes || m.kinds.length === 0) return null;
  const by = new Map(m.kinds.map((k) => [k.kind, k.bytes]));
  const parts = ORDER.filter((k) => by.has(k)).map((k) => ({ kind: k, bytes: by.get(k) ?? 0 }));
  const sum = (f: (k: XpMemoryKind) => boolean) => parts.filter((p) => f(p.kind)).reduce((a, p) => a + p.bytes, 0);
  return { total: m.totalBytes, held: sum((k) => MEMORY_KINDS[k].held), cache: sum((k) => k === 'file_cache' || k === 'kernel_cache'), free: sum((k) => k === 'free'), parts };
}

const ownerLabel = (o: Pick<XpMemoryOwner, 'name' | 'type'>) => (o.type === 'other' ? 'Everything else' : o.name);
const ownerKind = (o: Pick<XpMemoryOwner, 'type'>) => (o.type === 'container' ? 'container' : o.type === 'process' ? 'program' : '');

/** The biggest owners' memory in RAM over the range, one line each. */
export function ownerSeries(m: XpHostMemory): ChartSeries[] {
  return m.history
    .filter((h) => h.points.some((p) => p.residentBytes != null))
    .map((h, i) => ({
      key: `${h.type}:${h.name}`, name: ownerLabel(h), color: SERIES_COLORS[i % SERIES_COLORS.length], dashed: h.type === 'other',
      points: h.points.map((p): [number, number | null] => [p.t * 1000, p.residentBytes]),
    }));
}

const Swap: React.FC<{ m: XpHostMemory }> = ({ m }) => {
  if (m.swapTotalBytes == null || m.swapUsedBytes == null) {
    return <p className="xp-muted" style={{ margin: '10px 0 0', fontSize: 12.5 }}>This host has no swap: when RAM runs out, the kernel stops a process (out of memory).</p>;
  }
  const pct = m.swapTotalBytes > 0 ? (m.swapUsedBytes / m.swapTotalBytes) * 100 : 0;
  const holders = m.owners.filter((o) => o.swapBytes > 0).sort((a, b) => b.swapBytes - a.swapBytes).slice(0, 3);
  const full = pct >= SWAP_FULL_PCT && m.swapUsedBytes > 0;
  return (
    <div style={{ marginTop: 12 }}>
      <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        <strong>Swap</strong>
        <span className="xp-mono">{formatBytes(m.swapUsedBytes)} of {formatBytes(m.swapTotalBytes)} in use ({formatPct(pct)})</span>
        {full && <TonePill tone="warn">Nearly full</TonePill>}
      </div>
      <div className="xp-disk-bar" style={{ marginTop: 6 }} role="img" aria-label={`Swap: ${formatBytes(m.swapUsedBytes)} of ${formatBytes(m.swapTotalBytes)} in use`}>
        <span className="xp-disk-bar__used" data-level={full ? 'warn' : 'ok'} style={{ width: `${Math.min(100, pct)}%` }} />
      </div>
      {holders.length > 0 && (
        <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12.5 }}>
          In swap: {holders.map((o) => `${ownerLabel(o)} ${formatBytes(o.swapBytes)}`).join(', ')}.
          {full && ' Swapped-out memory comes back slowly when it is touched, and the next memory spike has no swap left: the kernel then stops a process.'}
        </p>
      )}
    </div>
  );
};

/**
 * "Where does this host's memory go?" The RAM split as the kernel counts it (what apps and the kernel hold, the cache it
 * hands back on demand, what is free), the containers and programs holding it in RAM and in swap, and how the biggest of
 * them changed over the range. A host whose agent predates this says so instead of showing zeros.
 */
export const MemoryBreakdownCard: React.FC<{ q: UseQueryResult<XpHostMemory, XpApiError>; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ q, fromMs, toMs, markers, onBrush }) => {
  if (q.isLoading) return <SkeletonBlock height={140} label="Loading where the memory goes" />;
  if (q.error) return <Card title="Where the memory goes" id="xp-mem-split"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const m = q.data;
  const split = m ? memorySplit(m) : null;
  if (!m || !split) {
    return (
      <Card title="Where the memory goes" id="xp-mem-split">
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
          Needs XamPulse agent 1.8.0 or later on this host: it reads how the RAM is split and which containers and programs hold it, in RAM
          and in swap. It appears here within a minute of this host&apos;s agent updating.
        </p>
      </Card>
    );
  }
  const series = ownerSeries(m);
  const pct = (b: number) => (b / split.total) * 100;
  return (
    <Card title="Where the memory goes" id="xp-mem-split">
      <p className="xp-muted" style={{ margin: '0 0 8px', fontSize: 12.5 }}>
        Apps and the kernel hold <strong>{formatBytes(split.held)}</strong> of {formatBytes(split.total)} ({formatPct(pct(split.held))}).
        Another {formatBytes(split.cache)} is cache the kernel hands back as soon as apps need it, and {formatBytes(split.free)} is free.
      </p>
      <div className="xp-membar" role="img" aria-label={split.parts.map((p) => `${MEMORY_KINDS[p.kind].label} ${formatBytes(p.bytes)}`).join(', ')}>
        {split.parts.map((p) => (
          <span key={p.kind} className="xp-membar__seg" title={`${MEMORY_KINDS[p.kind].label}: ${formatBytes(p.bytes)} (${formatPct(pct(p.bytes))}). ${MEMORY_KINDS[p.kind].hint}`}
            style={{ width: `${pct(p.bytes)}%`, background: MEMORY_KINDS[p.kind].color, opacity: MEMORY_KINDS[p.kind].opacity }} />
        ))}
      </div>
      <ul className="xp-membar-legend" aria-label="Parts of the RAM">
        {split.parts.map((p) => (
          <li key={p.kind} title={MEMORY_KINDS[p.kind].hint}>
            <span className="xp-swatch" aria-hidden="true" style={{ background: MEMORY_KINDS[p.kind].color, opacity: MEMORY_KINDS[p.kind].opacity }} />
            {MEMORY_KINDS[p.kind].label} <span className="xp-mono">{formatBytes(p.bytes)}</span>
          </li>
        ))}
      </ul>
      <Swap m={m} />
      {m.owners.length > 0 && (
        <div className="xp-table-wrap" style={{ marginTop: 14 }}>
          <table className="xp-table xp-table--compact">
            <caption className="xp-sr">Containers and programs by the memory they hold</caption>
            <thead>
              <tr><th scope="col">Held by</th><th scope="col">In RAM</th><th scope="col">Share of RAM</th><th scope="col">In swap</th></tr>
            </thead>
            <tbody>
              {m.owners.map((o) => (
                <tr key={`${o.type}:${o.name}`}>
                  <td>
                    <span className={o.type === 'other' ? 'xp-muted' : undefined}>{ownerLabel(o)}</span>
                    {ownerKind(o) && <span className="xp-chip" style={{ marginLeft: 6 }}>{ownerKind(o)}</span>}
                  </td>
                  <td className="xp-mono">{formatBytes(o.residentBytes)}</td>
                  <td className="xp-mono">{formatPct(pct(o.residentBytes), 1)}</td>
                  <td className="xp-mono">{o.swapBytes > 0 ? formatBytes(o.swapBytes) : '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
            A container counts all its processes; a program outside containers, all processes of that name. Memory a process maps from files
            is cache, not counted here.
          </p>
        </div>
      )}
      {series.length > 0 && (
        <div style={{ marginTop: 12 }}>
          <strong style={{ fontSize: 13 }}>The biggest over the range</strong>
          <TimeSeriesChart showLegend series={series} height={170} format={formatBytes} yScale="binary" ariaLabel="Memory held by the biggest containers and programs"
            fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
        </div>
      )}
    </Card>
  );
};

export default MemoryBreakdownCard;
