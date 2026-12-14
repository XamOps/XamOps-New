import React from 'react';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpHostNetHealth, XpNetLevel } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { SERIES_COLORS, TimeSeriesChart, type ChartMarker, type ChartSeries } from '../charts/TimeSeriesChart';
import { formatCount, formatPct, NO_DATA } from '../../../utils/xampulse/format';

type Tone = 'ok' | 'warn' | 'crit' | undefined;
const tone = (l: XpNetLevel | null | undefined): Tone => (l === 'CRITICAL' ? 'crit' : l === 'WARNING' ? 'warn' : l === 'OK' ? 'ok' : undefined);

/** Packets or events per second: 0.02/s, 1.4/s, 320/s. */
export function formatPerSec(v: number): string {
  return `${v < 0.1 ? v.toFixed(3) : v < 10 ? v.toFixed(2) : Math.round(v).toLocaleString()}/s`;
}
const pctFmt = (v: number): string => `${v.toFixed(v < 1 ? 2 : v < 10 ? 1 : 0)}%`;

/** A counter's total over the range, or "not reported" when the host did not send it (never shown as 0). */
const count = (v: number | null | undefined): string => (v == null ? NO_DATA : formatCount(v));

const Tile: React.FC<{ label: string; value: React.ReactNode; sub: React.ReactNode; t?: Tone; title?: string }> = ({ label, value, sub, t, title }) => (
  <div className="xp-depth-tile" data-tone={t === 'ok' ? undefined : t} title={title}>
    <span className="xp-depth-tile__label">{label}</span>
    <span className="xp-depth-tile__v">{value}</span>
    <span className="xp-depth-tile__s">{sub}</span>
  </div>
);

const NOT_REPORTED = 'Not reported by this host';

/**
 * "Is the network the problem?" The four things that break connections without showing in bytes per second: segments
 * TCP had to send again, connections the kernel refused because a server's accept queue was full, packets the interface
 * dropped or got wrong, and how full the connection-tracking table is (when full, new connections are dropped). Judged
 * with the same thresholds as Throttle Radar; a counter the host does not send is said to be missing, never shown as 0.
 */
export const NetHealthCard: React.FC<{ q: UseQueryResult<XpHostNetHealth, XpApiError>; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ q, fromMs, toMs, markers, onBrush }) => {
  if (q.isLoading) return <SkeletonBlock height={140} label="Loading network health" />;
  if (q.error) return <Card title="Network health" id="xp-net-health"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const h = q.data;
  if (!h) return null;
  const { tcp, nic, conntrack } = h;
  const s = (spec: [key: string, name: string][]): ChartSeries[] => spec.filter(([k]) => (h.series[k]?.length ?? 0) > 0)
    .map(([key, name], i) => ({ key, name, color: SERIES_COLORS[i % SERIES_COLORS.length], points: h.series[key] }));
  const retrans = s([['retrans_pct', 'Sent again']]);
  // Queue full is part of the total and often equal to it: drawn dashed so the total stays visible under it.
  const listen = s([['listen_drops', 'Refused (all reasons)'], ['listen_overflows', 'Of which: queue full']]).map((x) => (x.key === 'listen_overflows' ? { ...x, dashed: true } : x));
  const nicSeries = s([['nic_errors_in', 'Errors in'], ['nic_errors_out', 'Errors out'], ['nic_dropped_in', 'Dropped in'], ['nic_dropped_out', 'Dropped out']]);
  const table = s([['conntrack_pct', 'Table in use']]);
  const nicKnown = nic && [nic.errorsIn, nic.errorsOut, nic.droppedIn, nic.droppedOut].some((v) => v != null);
  const nicTone: Tone = nicKnown && ((nic?.errorsIn ?? 0) + (nic?.errorsOut ?? 0) > 0) ? 'warn' : undefined;
  const listenKnown = tcp && (tcp.listenDrops != null || tcp.listenOverflows != null);

  return (
    <Card title="Network health" id="xp-net-health">
      <div className="xp-depth-tiles">
        <Tile label="TCP sent again" t={tcp?.enoughTraffic ? tone(tcp.retransLevel) : undefined}
          title="Segments TCP had to send again because no acknowledgement came: packet loss on the way, or a peer too slow to answer. 2% is worth a look, 5% hurts."
          value={!tcp ? NO_DATA : tcp.enoughTraffic && tcp.retransPct != null ? pctFmt(tcp.retransPct) : 'Too little traffic'}
          sub={!tcp ? NOT_REPORTED : `${count(tcp.retransmitted)} of ${count(tcp.segmentsOut)} segments${tcp.enoughTraffic ? '' : '; judged from 10,000'}`} />
        <Tile label="Connections refused" t={listenKnown ? tone(tcp?.listenLevel) : undefined}
          title="Connections the kernel dropped before a server accepted them. Queue full: the server did not accept them fast enough (its listen backlog overflowed)."
          value={listenKnown ? count(tcp?.listenDrops ?? tcp?.listenOverflows) : NO_DATA}
          sub={listenKnown ? (tcp?.listenOverflows != null ? `${count(tcp.listenOverflows)} because the accept queue was full` : 'in the range') : NOT_REPORTED} />
        <Tile label="Interface errors" t={nicTone}
          title="Packets the instance's own interfaces received or sent wrong. On EC2 these should stay at 0."
          value={nicKnown ? count((nic?.errorsIn ?? 0) + (nic?.errorsOut ?? 0)) : NO_DATA}
          sub={nicKnown ? `in ${count(nic?.errorsIn)} · out ${count(nic?.errorsOut)}` : NOT_REPORTED} />
        <Tile label="Interface drops"
          title="Packets the interfaces dropped: a full receive queue, or packets of a kind the kernel does not handle. A few are normal; a rise is what matters. The AWS allowance chart below says when EC2 itself dropped packets."
          value={nicKnown ? count((nic?.droppedIn ?? 0) + (nic?.droppedOut ?? 0)) : NO_DATA}
          sub={nicKnown ? `in ${count(nic?.droppedIn)} · out ${count(nic?.droppedOut)}` : NOT_REPORTED} />
        <Tile label="Connection table" t={tone(conntrack?.level)}
          title="Connections the kernel's firewall tracks (nf_conntrack), against the table's size. When it is full, new connections are dropped. 80% is worth a look, 95% is critical."
          value={conntrack?.count != null && conntrack.max ? formatPct((conntrack.count / conntrack.max) * 100, 0) : NO_DATA}
          sub={conntrack?.count != null && conntrack.max
            ? `${count(conntrack.count)} of ${count(conntrack.max)} now${conntrack.peakPct != null ? `, fullest ${formatPct(conntrack.peakPct, 0)}` : ''}`
            : 'Not tracked on this host, or not reported'} />
      </div>
      {(retrans.length + listen.length + nicSeries.length + table.length) > 0 && (
        <div className="xp-depth-charts">
          {retrans.length > 0 && (
            <div className="xp-depth-chart">
              <h3 className="xp-depth-chart__title">TCP segments sent again</h3>
              <p className="xp-depth-chart__hint">Share of segments sent. Steps with under 1,000 segments are left out: too few to mean anything.</p>
              <TimeSeriesChart showLegend series={retrans} height={150} format={pctFmt} refLines={[{ value: 2, label: '2%: worth a look' }]} ariaLabel="TCP segments sent again" fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
            </div>
          )}
          {listen.length > 0 && (
            <div className="xp-depth-chart">
              <h3 className="xp-depth-chart__title">Connections refused</h3>
              <p className="xp-depth-chart__hint">Per second. Queue full is part of the total, not added to it.</p>
              <TimeSeriesChart showLegend series={listen} height={150} format={formatPerSec} ariaLabel="Connections refused" fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
            </div>
          )}
          {nicSeries.length > 0 && (
            <div className="xp-depth-chart">
              <h3 className="xp-depth-chart__title">Interface errors and drops</h3>
              <p className="xp-depth-chart__hint">Packets per second on the instance&apos;s own interfaces (no loopback, bridges or container veths).</p>
              <TimeSeriesChart showLegend series={nicSeries} height={150} format={formatPerSec} ariaLabel="Interface errors and drops" fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
            </div>
          )}
          {table.length > 0 && (
            <div className="xp-depth-chart">
              <h3 className="xp-depth-chart__title">Connection table in use</h3>
              <p className="xp-depth-chart__hint">Tracked connections against the table&apos;s size at the time.</p>
              <TimeSeriesChart showLegend series={table} height={150} format={pctFmt} yMax={100} refLines={[{ value: 80, label: '80%' }]} ariaLabel="Connection table in use" fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />
            </div>
          )}
        </div>
      )}
    </Card>
  );
};

export default NetHealthCard;
