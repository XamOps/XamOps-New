import React from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerDisk } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '../charts/TimeSeriesChart';
import { formatBytes, formatClock, NO_DATA } from '../../../utils/xampulse/format';

const MIB = 1024 * 1024;
/** Growth worth saying in words: a log that grew a megabyte in the range is being written; a layer, 100 MiB. */
export const LOG_GROWTH_NOTE = MIB;
export const LAYER_GROWTH_NOTE = 100 * MIB;

/** Its size now, "under" the smallest listed item when the scan did not list it, or not known. */
export function diskSize(bytes: number | null | undefined, under: number | null | undefined): string {
  if (bytes != null) return formatBytes(bytes);
  if (under != null) return `under ${formatBytes(under)}`;
  return NO_DATA;
}

/** How much it grew (or shrank) since the range's first scan; null when that is not known. */
export function diskGrowth(now: number | null | undefined, atStart: number | null | undefined): number | null {
  return now != null && atStart != null ? now - atStart : null;
}

/** A size series as growth since its first point (bytes added; below 0 when it shrank, as a rotated log does). */
export function growthPoints(pts: [number, number][] | null | undefined): [number, number][] {
  if (!pts || pts.length === 0) return [];
  const first = pts[0][1];
  return pts.map(([t, v]) => [t, v - first]);
}

function growthText(d: number | null): string {
  if (d == null) return 'Not measured at the start of the range';
  if (Math.abs(d) < 1024) return 'Unchanged in this range';
  return `${d > 0 ? '+' : '−'}${formatBytes(Math.abs(d))} in this range`;
}

/**
 * "Is it filling the disk?" What the container keeps on the host's disk, from the agent's Docker disk scan: its
 * writable layer (files written outside its volumes, gone when it is replaced) and its log file, now and how they grew.
 * A size the scan did not list is "under" the smallest it did; a host without a scan says so instead of showing 0.
 */
export const ContainerDiskCard: React.FC<{ q: UseQueryResult<XpContainerDisk, XpApiError>; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ q, fromMs, toMs, markers, onBrush }) => {
  const title = 'What it keeps on disk';
  if (q.isLoading) return <SkeletonBlock height={120} label="Loading what it keeps on disk" />;
  if (q.error) return <Card title={title} id="xp-cdisk"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const d = q.data;
  if (!d) return null;
  if (!d.scanned) {
    return (
      <Card title={title} id="xp-cdisk">
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
          No Docker disk scan from this host at the end of this range. It comes with XamPulse agent 1.8.0 and later, every 15 minutes, on hosts that run Docker.
        </p>
      </Card>
    );
  }
  const layerGrew = diskGrowth(d.writableBytes, d.writableBytesAtStart);
  const logGrew = diskGrowth(d.logBytes, d.logBytesAtStart);
  // Growth since the range's first scan, both on one axis: drawn as sizes, a log of gigabytes hides a day's growth.
  const series: ChartSeries[] = ([['writable', 'Writable layer', 'var(--xp-series-1)'], ['logs', 'Log file', 'var(--xp-series-2)']] as const)
    .map(([key, name, color]) => ({ key, name, color, points: growthPoints(d.series?.[key]) }))
    .filter((x) => x.points.length > 1);
  // A rotated or truncated log shrinks: the axis then reaches below zero instead of cutting the line off.
  const low = Math.min(0, ...series.flatMap((x) => x.points.map(([, v]) => v ?? 0)));
  // Nothing grew or shrank by a kilobyte: the tiles already say "Unchanged", a flat chart adds nothing.
  const moved = series.some((x) => x.points.some(([, v]) => Math.abs(v ?? 0) >= 1024));
  const unlisted = d.underBytes != null && (d.writableBytes == null || d.logBytes == null);
  return (
    <Card title={title} id="xp-cdisk">
      <div className="xp-depth-tiles">
        <div className="xp-depth-tile" title="Files it wrote outside its volumes. They are lost when the container is replaced, and they take space on the host's disk until then.">
          <span className="xp-depth-tile__label">Writable layer</span>
          <span className="xp-depth-tile__v">{diskSize(d.writableBytes, d.underBytes)}</span>
          <span className="xp-depth-tile__s">{growthText(layerGrew)}</span>
        </div>
        <div className="xp-depth-tile" title="Its folder under Docker's data root, which holds its log file (json-file and local log drivers) and the rotated ones.">
          <span className="xp-depth-tile__label">Log file</span>
          <span className="xp-depth-tile__v">{diskSize(d.logBytes, d.underBytes)}</span>
          <span className="xp-depth-tile__s">{growthText(logGrew)}</span>
        </div>
      </div>
      <p className="xp-muted" style={{ margin: '8px 0 0', fontSize: 12 }}>
        From the agent&apos;s disk scan at {d.at ? formatClock(d.at).slice(0, 5) : NO_DATA}{unlisted ? '. The scan lists only the host\'s 25 biggest Docker items; "under" means this one was smaller than all of them' : ''}.
      </p>
      {logGrew != null && logGrew >= LOG_GROWTH_NOTE && (
        <p style={{ margin: '8px 0 0', fontSize: 12.5 }}>
          Its log grew {formatBytes(logGrew)} in this range. Without a max-size for its log driver it grows until the disk is full: set <span className="xp-mono">max-size</span> and <span className="xp-mono">max-file</span> under log-opts in /etc/docker/daemon.json, or <span className="xp-mono">--log-opt</span> when it is started.
        </p>
      )}
      {layerGrew != null && layerGrew >= LAYER_GROWTH_NOTE && (
        <p style={{ margin: '8px 0 0', fontSize: 12.5 }}>
          Its writable layer grew {formatBytes(layerGrew)}: something in it writes files outside its volumes (temporary files, caches, logs written to files). Mount a volume for them, or clean them up.
        </p>
      )}
      {moved && (
        <div style={{ marginTop: 12 }}>
          <h3 className="xp-depth-chart__title">Growth in this range</h3>
          <p className="xp-depth-chart__hint">Bytes added since the range&apos;s first scan; the scan runs every 15 minutes.</p>
          <TimeSeriesChart showLegend={series.length > 1} series={series} height={120} format={formatBytes} yScale="binary" yMin={low < 0 ? low : undefined} ariaLabel="Growth of its writable layer and log file in this range"
            fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
        </div>
      )}
    </Card>
  );
};

export default ContainerDiskCard;
