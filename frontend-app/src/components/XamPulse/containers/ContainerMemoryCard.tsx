import React from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerMemory } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '../charts/TimeSeriesChart';
import { formatBytes, formatPct, NO_DATA } from '../../../utils/xampulse/format';

export type MemPartKind = 'app' | 'other' | 'used' | 'room';
export interface MemPart { kind: MemPartKind; bytes: number }

const PART: Record<MemPartKind, { label: string; color: string; opacity?: number; hint: string }> = {
  app: { label: 'Its processes', color: 'var(--xp-info)', hint: 'What its processes allocated for themselves: heaps, stacks (resident, not file-backed).' },
  other: { label: 'Rest of its usage', color: 'var(--xp-accent)', opacity: 0.55, hint: 'File cache it uses actively, and kernel memory charged to it (sockets, page tables).' },
  used: { label: 'Used', color: 'var(--xp-info)', hint: 'What its memory limit applies to (docker stats\' MEM USAGE).' },
  room: { label: 'Room to its limit', color: 'var(--xp-surface2)', hint: 'How much more it can use before the kernel stops a process in it (out of memory).' },
};

/**
 * The bar's parts, in order: its processes' own memory and the rest of its usage (or Used alone, when the split is not
 * known), then the room left to its limit. Parts are never made up: a split is shown only when both sides are measured.
 */
export function containerMemoryParts(m: XpContainerMemory): { parts: MemPart[]; scale: number } | null {
  const used = m.usedBytes;
  if (used == null || !(used > 0)) return null;
  const limit = !m.noLimit && m.limitBytes != null && m.limitBytes > 0 ? m.limitBytes : null;
  const parts: MemPart[] = m.appBytes != null && m.otherBytes != null
    ? [{ kind: 'app', bytes: m.appBytes }, { kind: 'other', bytes: m.otherBytes }]
    : [{ kind: 'used', bytes: used }];
  if (limit != null && limit > used) parts.push({ kind: 'room', bytes: limit - used });
  return { parts, scale: Math.max(used, limit ?? 0) };
}

/** The headline: how much it uses against its limit (or that none is set), in one sentence. */
export function memoryHeadline(m: XpContainerMemory): string {
  if (m.usedBytes == null) return 'Its memory use was not reported in the last 15 minutes of the range.';
  if (!m.noLimit && m.limitBytes) return `Uses ${formatBytes(m.usedBytes)} of its ${formatBytes(m.limitBytes)} limit (${formatPct((m.usedBytes / m.limitBytes) * 100)}).`;
  return `Uses ${formatBytes(m.usedBytes)}. No memory limit is set: it can grow until the host runs out.`;
}

/** What the split says, or why there is none. */
function splitNote(m: XpContainerMemory): string | null {
  if (m.usedBytes == null) return null;
  if (m.appBytes != null && m.otherBytes != null) {
    return `Its processes hold ${formatBytes(m.appBytes)} themselves; the other ${formatBytes(m.otherBytes)} is file cache in active use and kernel memory charged to it.`;
  }
  if (m.appBytes != null) {
    return `Its processes' memory (${formatBytes(m.appBytes)}) is more than its usage: forked workers count the memory they share once each, so no split is shown.`;
  }
  return 'How that splits between its processes and file cache needs XamPulse agent 1.8.0 or later, which counts the 15 biggest memory users on a host.';
}

const BLUE = 'var(--xp-series-1)';
const PINK = 'var(--xp-series-2)';

/**
 * "Where does this container's memory go?" Its usage against its limit, split into its processes' own memory and the
 * rest (file cache in use, kernel memory), with its whole file cache and swap beside it (both overlap usage, never
 * added to it), its Java heaps, and the same over the range.
 */
export const ContainerMemoryCard: React.FC<{ q: UseQueryResult<XpContainerMemory, XpApiError>; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ q, fromMs, toMs, markers, onBrush }) => {
  const title = 'Where its memory goes';
  if (q.isLoading) return <SkeletonBlock height={140} label="Loading where its memory goes" />;
  if (q.error) return <Card title={title} id="xp-cmem"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const m = q.data;
  if (!m) return null;
  const split = containerMemoryParts(m);
  const pct = (b: number) => (split ? (b / split.scale) * 100 : 0);
  const series: ChartSeries[] = ([['used', 'Used', BLUE, false], ['app', 'Its processes', PINK, false], ['file_cache', 'File cache (overlaps)', 'var(--xp-nodata)', true]] as const)
    .filter(([k]) => (m.series?.[k]?.length ?? 0) > 0)
    .map(([key, name, color, dashed]) => ({ key, name, color, dashed, points: m.series?.[key] ?? [] }));
  const limit = !m.noLimit && m.limitBytes ? m.limitBytes : null;
  const jvms = m.jvms ?? [];
  const note = splitNote(m);
  return (
    <Card title={title} id="xp-cmem">
      <p style={{ margin: '0 0 8px', fontSize: 13 }}>{memoryHeadline(m)}</p>
      {split && (
        <>
          <div className="xp-membar" role="img" aria-label={split.parts.map((p) => `${PART[p.kind].label} ${formatBytes(p.bytes)}`).join(', ')}>
            {split.parts.map((p) => (
              <span key={p.kind} className="xp-membar__seg" title={`${PART[p.kind].label}: ${formatBytes(p.bytes)}. ${PART[p.kind].hint}`}
                style={{ width: `${pct(p.bytes)}%`, background: PART[p.kind].color, opacity: PART[p.kind].opacity }} />
            ))}
          </div>
          <ul className="xp-membar-legend" aria-label="Parts of its memory">
            {split.parts.map((p) => (
              <li key={p.kind} title={PART[p.kind].hint}>
                <span className="xp-swatch" aria-hidden="true" style={{ background: PART[p.kind].color, opacity: PART[p.kind].opacity }} />
                {PART[p.kind].label} <span className="xp-mono">{formatBytes(p.bytes)}</span>
              </li>
            ))}
          </ul>
        </>
      )}
      {note && <p className="xp-muted" style={{ margin: '8px 0 0', fontSize: 12.5 }}>{note}</p>}
      <dl className="xp-depth-facts">
        <div title="All file cache charged to it, active or not. It overlaps Used, so it is not added: the kernel takes the inactive part back when memory is short.">
          <dt>File cache</dt><dd className="xp-mono">{m.fileCacheBytes != null ? formatBytes(m.fileCacheBytes) : NO_DATA}</dd>
        </div>
        <div title="Its processes' memory moved to swap (agent 1.8.0 and later). Requests that touch it wait for the disk.">
          <dt>In swap</dt><dd className="xp-mono">{m.swapBytes != null ? formatBytes(m.swapBytes) : NO_DATA}</dd>
        </div>
      </dl>
      {jvms.length > 0 && (
        <div className="xp-table-wrap" style={{ marginTop: 12 }}>
          <table className="xp-table xp-table--compact">
            <caption className="xp-sr">Java heaps in the container</caption>
            <thead>
              <tr>
                <th scope="col">Java</th>
                <th scope="col" className="xp-num">Heap used</th>
                <th scope="col" className="xp-num" title="Heap Java has reserved; not all of it need be in RAM">Committed</th>
                <th scope="col" className="xp-num" title="The most the heap may grow to (-Xmx)">Max</th>
                {limit != null && <th scope="col" className="xp-num" title="Max heap against the container's memory limit">Max of limit</th>}
                <th scope="col" className="xp-num" title="Class metadata, outside the heap">Metaspace</th>
              </tr>
            </thead>
            <tbody>
              {jvms.map((j, i) => {
                const share = limit != null && j.heapMaxBytes != null ? (j.heapMaxBytes / limit) * 100 : null;
                return (
                  <tr key={`${j.name}-${i}`}>
                    <td className="xp-mono">{j.name}</td>
                    <td className="xp-num xp-mono">{formatBytes(j.heapUsedBytes)}</td>
                    <td className="xp-num xp-mono">{formatBytes(j.heapCommittedBytes)}</td>
                    <td className="xp-num xp-mono">{formatBytes(j.heapMaxBytes)}</td>
                    {limit != null && <td className="xp-num xp-mono" data-status={share != null && share >= 100 ? 'critical' : share != null && share >= 90 ? 'warning' : undefined}>{formatPct(share)}</td>}
                    <td className="xp-num xp-mono">{formatBytes(j.metaspaceBytes)}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
      {series.length > 0 && (
        <div style={{ marginTop: 12 }}>
          <strong style={{ fontSize: 13 }}>Over the range</strong>
          <TimeSeriesChart showLegend series={series} height={160} format={formatBytes} yScale="binary" ariaLabel="Container memory over the range"
            refLines={limit != null ? [{ value: limit, label: `Limit ${formatBytes(limit)}` }] : undefined} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
        </div>
      )}
    </Card>
  );
};

export default ContainerMemoryCard;
