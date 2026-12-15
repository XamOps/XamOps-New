import React, { useState } from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpDiskPerf, XpHostDiskPerf } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '../charts/TimeSeriesChart';
import { formatClock, formatDateTime, NO_DATA } from '../../../utils/xampulse/format';

/** Milliseconds per operation: 0.42 ms, 3.1 ms, 18 ms. */
export function formatMs(v: number | null | undefined): string {
  if (v == null || !Number.isFinite(v)) return NO_DATA;
  return `${v < 1 ? v.toFixed(2) : v < 10 ? v.toFixed(1) : Math.round(v).toLocaleString()} ms`;
}

/** Operations per second: 0.4/s, 12/s, 3,400/s. */
export function formatIops(v: number | null | undefined): string {
  if (v == null || !Number.isFinite(v)) return NO_DATA;
  return `${v < 10 ? v.toFixed(1) : Math.round(v).toLocaleString()}/s`;
}

/** A moment in the range, to the minute: the clock alone in a range under a day, with the date otherwise. */
export function momentIn(ms: number, fromMs: number, toMs: number): string {
  return toMs - fromMs > 20 * 3600_000 ? formatDateTime(ms).slice(0, -3) : formatClock(ms).slice(0, 5);
}

const formatQueue = (v: number | null | undefined): string => (v == null || !Number.isFinite(v) ? NO_DATA : v < 10 ? v.toFixed(2) : v.toFixed(1));
const formatBusy = (v: number | null | undefined): string => (v == null || !Number.isFinite(v) ? NO_DATA : `${v.toFixed(v < 10 ? 1 : 0)}%`);

/** The disk shown first: the one doing the most operations over the range (ties: by name). */
export function busiestDisk(disks: XpDiskPerf[]): string | null {
  if (!disks.length) return null;
  const ops = (d: XpDiskPerf) => (d.readIops ?? 0) + (d.writeIops ?? 0);
  return [...disks].sort((a, b) => ops(b) - ops(a) || a.device.localeCompare(b.device))[0].device;
}

const series = (d: XpDiskPerf, spec: [key: string, name: string, color: string][]): ChartSeries[] =>
  spec.filter(([k]) => (d.series[k]?.length ?? 0) > 0).map(([key, name, color]) => ({ key, name, color, points: d.series[key] }));

const READ = 'var(--xp-series-1)';
const WRITE = 'var(--xp-series-2)';

const Chart: React.FC<{ title: string; hint: string; s: ChartSeries[]; format: (v: number) => string; max?: number; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ title, hint, s, format, max, fromMs, toMs, markers, onBrush }) => (
  <div className="xp-depth-chart">
    <h3 className="xp-depth-chart__title">{title}</h3>
    <p className="xp-depth-chart__hint">{hint}</p>
    {s.length === 0
      ? <p className="xp-muted" style={{ margin: '14px 0', fontSize: 12 }}>Not reported for this disk.</p>
      : <TimeSeriesChart showLegend series={s} height={150} format={format} yMax={max} ariaLabel={title} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />}
  </div>
);

/**
 * "Is the disk slow, or just busy?" For each whole disk: how long a read and a write took on average over the range,
 * operations per second, how busy it was and how many I/Os waited at once. Then, for the chosen disk, the same over
 * time. Nothing here is judged against a fixed number: what is normal depends on the volume type (SSD or HDD).
 */
export const DiskPerfCard: React.FC<{ q: UseQueryResult<XpHostDiskPerf, XpApiError>; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ q, fromMs, toMs, markers, onBrush }) => {
  const [picked, setPicked] = useState<string | null>(null);
  if (q.isLoading) return <SkeletonBlock height={140} label="Loading disk latency" />;
  if (q.error) return <Card title="Disk latency and load" id="xp-disk-perf"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const disks = q.data?.disks ?? [];
  if (disks.length === 0) {
    return (
      <Card title="Disk latency and load" id="xp-disk-perf">
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>This host sent no disk counters in this range, so how fast its disks answered is not known.</p>
      </Card>
    );
  }
  const shown = disks.find((d) => d.device === picked) ?? disks.find((d) => d.device === busiestDisk(disks)) ?? disks[0];
  const many = disks.length > 1;
  return (
    <Card title="Disk latency and load" id="xp-disk-perf">
      <p className="xp-muted" style={{ margin: '0 0 10px', fontSize: 12.5 }}>
        Time per read and write is what an application waits for each disk operation, averaged over the range. EBS SSD volumes (gp3, io2) usually
        answer in a few milliseconds and HDD volumes (st1, sc1) in tens; a rise against this disk&apos;s own normal is what matters.
      </p>
      <div className="xp-table-wrap">
        <table className="xp-table xp-table--compact">
          <caption className="xp-sr">Disk latency and load over the range{many ? '; choose a disk to chart it' : ''}</caption>
          <thead>
            <tr>
              <th scope="col">Disk</th>
              <th scope="col" className="xp-num" title="Average time one read took">Per read</th>
              <th scope="col" className="xp-num" title="Average time one write took">Per write</th>
              <th scope="col" className="xp-num" title="The slowest step's average write time, and when">Slowest writes</th>
              <th scope="col" className="xp-num">Reads</th>
              <th scope="col" className="xp-num">Writes</th>
              <th scope="col" className="xp-num" title="Average I/Os in flight at once (iostat aqu-sz)">Queue</th>
              <th scope="col" className="xp-num" title="Share of time with at least one I/O in flight">Busy</th>
            </tr>
          </thead>
          <tbody>
            {disks.map((d) => {
              const on = d.device === shown.device;
              return (
                <tr key={d.device} data-selected={many && on ? 'true' : undefined}>
                  <td>
                    {many
                      ? <button type="button" className="xp-depth-pick" aria-pressed={on} onClick={() => setPicked(d.device)}><span className="xp-mono">{d.device}</span></button>
                      : <span className="xp-mono">{d.device}</span>}
                  </td>
                  <td className="xp-num xp-mono">{formatMs(d.readMs)}</td>
                  <td className="xp-num xp-mono">{formatMs(d.writeMs)}</td>
                  <td className="xp-num xp-mono">
                    {d.peakWriteMs != null ? <>{formatMs(d.peakWriteMs)}{d.peakWriteAt != null && <span className="xp-muted"> at {momentIn(d.peakWriteAt, fromMs, toMs)}</span>}</> : NO_DATA}
                  </td>
                  <td className="xp-num xp-mono">{formatIops(d.readIops)}</td>
                  <td className="xp-num xp-mono">{formatIops(d.writeIops)}</td>
                  <td className="xp-num xp-mono">{formatQueue(d.queue)}</td>
                  <td className="xp-num xp-mono">{formatBusy(d.busyPct)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      <div className="xp-depth-charts" aria-label={`${shown.device} over the range`}>
        <Chart title={many ? `Time per operation, ${shown.device}` : 'Time per operation'} hint="Average per step. A step with no reads or writes has no time to show."
          s={series(shown, [['read_ms', 'Read', READ], ['write_ms', 'Write', WRITE]])} format={formatMs} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
        <Chart title="Operations per second" hint="Reads and writes completed (IOPS)."
          s={series(shown, [['read_iops', 'Reads', READ], ['write_iops', 'Writes', WRITE]])} format={formatIops} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
        <Chart title="Queue depth" hint="I/Os in flight at once. Rising with the time per operation: the disk or its limit is the bottleneck."
          s={series(shown, [['queue', 'Queue', READ]])} format={formatQueue} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
        <Chart title="Busy" hint="Time with any I/O in flight. SSD and EBS volumes run many at once, so 100% here is not full."
          s={series(shown, [['busy_pct', 'Busy', READ]])} format={formatBusy} max={100} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
      </div>
    </Card>
  );
};

export default DiskPerfCard;
