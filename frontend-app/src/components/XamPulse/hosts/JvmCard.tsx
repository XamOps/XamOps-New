import React, { useState } from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpHealth, XpHostJvms, XpJvm } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock, StatusPill } from '../ui/ui';
import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '../charts/TimeSeriesChart';
import { formatAgo, formatBytes, formatCount, formatPct, NO_DATA } from '../../../utils/xampulse/format';

/** The predefined alerts' default limits ("Java heap nearly full", "Java stuck in garbage collection"). */
export const HEAP_FLOOR_CRIT = 90;
export const GC_SHARE_CRIT = 20;
const HEAP_FLOOR_WARN = 75;
const GC_SHARE_WARN = 5;
/** A JVM not reported for this long before the range's end has stopped (or restarted under another name). */
const STOPPED_AFTER_MS = 3 * 60_000;

export interface JvmVerdict { health: XpHealth; label: string; why: string }

/**
 * How a JVM is doing, judged as the predefined alerts judge it: the heap's lowest point in the last 5 minutes (right
 * after a collection) and the share of that time spent collecting. Heap in use alone says little: it climbs to the
 * maximum and drops back with every collection.
 */
export function jvmVerdict(j: XpJvm, toMs: number): JvmVerdict {
  const seen = j.lastSeen ? Date.parse(j.lastSeen) : NaN;
  if (Number.isFinite(seen) && toMs - seen > STOPPED_AFTER_MS) {
    return { health: 'NO_DATA', label: 'Stopped', why: `Not reported since ${formatAgo(j.lastSeen, toMs)}: it stopped, crashed or restarted under another name.` };
  }
  const floor = j.heapFloorPct;
  const gc = j.gcSharePct;
  if (floor != null && floor >= HEAP_FLOOR_CRIT) {
    return { health: 'CRIT', label: 'Heap full', why: `The heap never went below ${formatPct(floor)} of its maximum in the last 5 minutes, even right after garbage collection. OutOfMemoryError follows.` };
  }
  if (gc != null && gc >= GC_SHARE_CRIT) {
    return { health: 'CRIT', label: 'Stuck in GC', why: `${formatPct(gc)} of the last 5 minutes went to garbage collection: requests stall meanwhile.` };
  }
  if (floor != null && floor >= HEAP_FLOOR_WARN) {
    return { health: 'WARN', label: 'Heap filling', why: `Even right after garbage collection, ${formatPct(floor)} of the heap stays in use.` };
  }
  if (gc != null && gc >= GC_SHARE_WARN) {
    return { health: 'WARN', label: 'Busy GC', why: `${formatPct(gc, 1)} of the last 5 minutes went to garbage collection.` };
  }
  if (floor == null && gc == null) {
    return { health: 'NO_DATA', label: 'Not judged', why: 'Not enough recent data to judge the heap and garbage collection.' };
  }
  return { health: 'OK', label: 'Healthy', why: 'Garbage collection frees memory and takes little time.' };
}

const RANK: Record<XpHealth, number> = { CRIT: 0, WARN: 1, OK: 2, NO_DATA: 3 };

function uptime(sec: number | null): string {
  if (sec == null || !Number.isFinite(sec)) return NO_DATA;
  if (sec < 3600) return `${Math.max(1, Math.round(sec / 60))}m`;
  if (sec < 86_400) return `${Math.floor(sec / 3600)}h ${Math.floor((sec % 3600) / 60)}m`;
  return `${Math.floor(sec / 86_400)}d ${Math.floor((sec % 86_400) / 3600)}h`;
}

/** Heap in use as a share of the maximum, and the share of time spent collecting garbage, per step (both %). */
export function jvmSeries(j: XpJvm): ChartSeries[] {
  const heap: [number, number | null][] = j.series.map((p) => [p.t * 1000,
    p.heapUsedBytes != null && p.heapMaxBytes != null && p.heapMaxBytes > 0 ? Math.min(100, (p.heapUsedBytes / p.heapMaxBytes) * 100) : null]);
  const gc: [number, number | null][] = j.series.map((p) => [p.t * 1000, p.gcSharePct]);
  const out: ChartSeries[] = [];
  if (heap.some((p) => p[1] != null)) out.push({ key: 'heap', name: 'Heap in use (% of maximum)', color: 'var(--xp-accent)', points: heap });
  if (gc.some((p) => p[1] != null)) out.push({ key: 'gc', name: 'Time in garbage collection', color: 'var(--xp-warn)', points: gc });
  return out;
}

const Detail: React.FC<{ j: XpJvm; v: JvmVerdict; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ j, v, fromMs, toMs, markers, onBrush }) => {
  const series = jvmSeries(j);
  const facts: [string, string][] = [
    ['Heap in use', j.heapUsedBytes != null ? `${formatBytes(j.heapUsedBytes)} of ${formatBytes(j.heapMaxBytes)}` : NO_DATA],
    ['Reserved (committed)', formatBytes(j.heapCommittedBytes)],
    ['Lowest in 5 min', j.heapFloorPct != null ? `${formatPct(j.heapFloorPct)} of maximum` : NO_DATA],
    ['Garbage collection', j.gcSharePct != null ? `${formatPct(j.gcSharePct, 1)} of the last 5 min` : NO_DATA],
    ['Threads', j.threadsLive != null ? `${formatCount(j.threadsLive)}${j.threadsDaemon != null ? ` (${formatCount(j.threadsDaemon)} daemon)` : ''}` : NO_DATA],
    ['Metaspace', formatBytes(j.metaspaceBytes)],
  ];
  const about = [j.pid ? `pid ${j.pid}` : null, j.version ? `Java ${j.version}` : null, j.vm, j.main && j.main !== j.name ? j.main : null,
    j.uptimeSec != null ? `up ${uptime(j.uptimeSec)}` : null].filter(Boolean).join(' · ');
  return (
    <div className="xp-jvm__detail" aria-label={`${j.name} details`}>
      <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        <strong>{j.name}</strong><StatusPill health={v.health} label={v.label} />
        {j.container && j.container !== j.name && <span className="xp-chip">container {j.container}</span>}
      </div>
      {about && <div className="xp-muted xp-mono" style={{ fontSize: 11.5, marginTop: 4 }}>{about}</div>}
      <p className="xp-muted" style={{ margin: '6px 0 8px', fontSize: 12.5 }}>{v.why}</p>
      <div className="xp-verdict__facts" style={{ marginBottom: 10 }}>
        {facts.map(([k, val]) => <span key={k} className="xp-verdict__fact"><span>{k}</span><span>{val}</span></span>)}
      </div>
      {series.length === 0
        ? <p className="xp-muted" style={{ margin: 0 }}>No data for this range.</p>
        : <TimeSeriesChart showLegend series={series} height={170} yMax={100} format={(x) => `${x.toFixed(0)}%`} ariaLabel={`${j.name}: heap and garbage collection`}
            fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush}
            refLines={[{ value: HEAP_FLOOR_CRIT, label: 'heap alert' }, { value: GC_SHARE_CRIT, label: 'GC alert' }]} />}
    </div>
  );
};

/**
 * "Is a Java process running out of memory?" Every JVM on the host, worst first: heap against its maximum, how low it
 * gets after garbage collection, time spent collecting, threads. Read by the agent from each JVM's own performance
 * counters; a host without Java, or with an agent that predates this, says so instead of showing zeros.
 */
export const JvmCard: React.FC<{ q: UseQueryResult<XpHostJvms, XpApiError>; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ q, fromMs, toMs, markers, onBrush }) => {
  const [picked, setPicked] = useState<string | null>(null);
  if (q.isLoading) return <SkeletonBlock height={120} label="Loading Java processes" />;
  if (q.error) return <Card title="Java (JVM)" id="xp-jvm"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const jvms = (q.data?.jvms ?? []).map((j) => ({ j, v: jvmVerdict(j, toMs) }))
    .sort((a, b) => RANK[a.v.health] - RANK[b.v.health] || a.j.name.localeCompare(b.j.name));
  if (jvms.length === 0) {
    return (
      <Card title="Java (JVM)" id="xp-jvm">
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
          No Java process reported in this range. The agent reads each JVM&apos;s own performance counters: none were found because no Java runs
          here, the JVM was started with -XX:-UsePerfData, or this host&apos;s agent is older than the release that reads Java.
        </p>
      </Card>
    );
  }
  const selected = jvms.find((x) => x.j.name === picked) ?? jvms[0];
  return (
    <Card title="Java (JVM)" id="xp-jvm">
      <p className="xp-muted" style={{ margin: '0 0 8px', fontSize: 12 }}>
        Judged on the last 5 minutes: a heap that stays above {HEAP_FLOOR_CRIT}% even right after garbage collection, or more than {GC_SHARE_CRIT}% of the time
        spent collecting, comes before OutOfMemoryError. Select a process to see its history.
      </p>
      {jvms.length > 1 && (
        <div className="xp-table-wrap" style={{ marginBottom: 12 }}>
          <table className="xp-table xp-table--compact">
            <thead>
              <tr><th scope="col">Process</th><th scope="col">Status</th><th scope="col">Heap in use</th><th scope="col">Lowest in 5 min</th><th scope="col">GC time</th><th scope="col">Threads</th><th scope="col">Up</th></tr>
            </thead>
            <tbody>
              {jvms.map(({ j, v }) => (
                <tr key={j.name}>
                  <td>
                    <button type="button" className="xp-linkbtn" aria-pressed={j.name === selected.j.name} onClick={() => setPicked(j.name)}
                      style={j.name === selected.j.name ? { fontWeight: 600, textDecoration: 'none' } : undefined}>{j.name}</button>
                  </td>
                  <td><StatusPill health={v.health} label={v.label} /></td>
                  <td className="xp-mono">{j.heapUsedBytes != null ? `${formatBytes(j.heapUsedBytes)} / ${formatBytes(j.heapMaxBytes)}` : NO_DATA}</td>
                  <td className="xp-mono">{formatPct(j.heapFloorPct)}</td>
                  <td className="xp-mono">{formatPct(j.gcSharePct, 1)}</td>
                  <td className="xp-mono">{formatCount(j.threadsLive)}</td>
                  <td className="xp-mono">{uptime(j.uptimeSec)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <Detail j={selected.j} v={selected.v} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
    </Card>
  );
};
