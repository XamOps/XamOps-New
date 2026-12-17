import React from 'react';
import { Link } from 'react-router-dom';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerRequests } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { TimeSeriesChart, type ChartMarker, type ChartSeries } from '../charts/TimeSeriesChart';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulsePath, xamPulseServicePath } from '../../../constants/xampulseTabs';
import { errorHealth, formatMs, formatPerMin } from '../../../utils/xampulse/apm';
import { formatCount, NO_DATA } from '../../../utils/xampulse/format';

const pctFmt = (v: number): string => `${v.toFixed(v === 0 ? 0 : v < 1 ? 2 : v < 10 ? 1 : 0)}%`;
const BLUE = 'var(--xp-series-1)';

/** Time summed over many requests: 850 ms, 12.4 s, 18 min, 7.5 h, 1,204 h. */
export function formatTotalTime(ms: number): string {
  if (ms < 60_000) return formatMs(ms);
  const min = ms / 60_000;
  if (min < 60) return `${min.toFixed(min < 10 ? 1 : 0)} min`;
  const h = min / 60;
  return `${h < 10 ? h.toFixed(1) : Math.round(h).toLocaleString()} h`;
}

/**
 * Why a container shows no requests, in one sentence: the host's tracer does not say which container a request ran in,
 * other containers on the host were traced and this one served none, or nothing on the host was traced at all.
 */
export function notTracedText(r: Pick<XpContainerRequests, 'hostTagged' | 'hostUntagged'>): { title: string; body: string; apm: boolean } {
  if (r.hostTagged > 0) {
    return { title: 'No requests started in this container in this range.', apm: false,
      body: `Other containers on this host served ${formatCount(r.hostTagged)} traced requests, so its tracing works: this one received none, or only health checks.` };
  }
  if (r.hostUntagged > 0) {
    return { title: 'This host\'s tracer does not say which container a request ran in.', apm: true,
      body: `The host served ${formatCount(r.hostUntagged)} traced requests in this range, but their spans name no container, so they cannot be counted per container. The APM page shows them per service.` };
  }
  return { title: 'No traced requests on this host in this range.', apm: false,
    body: 'Requests show here when the host\'s tracer (eBPF, no code change) or the app\'s OpenTelemetry SDK sends spans. Tracing is turned on in Setup.' };
}

/** Latency on an axis: zero is "0 ms", not "0.00 ms". */
const msAxis = (v: number): string => (v === 0 ? '0 ms' : formatMs(v));

type Tone = 'warn' | 'crit' | undefined;
const errTone = (pct: number, n: number): Tone => { const h = errorHealth(pct, n); return h === 'CRIT' ? 'crit' : h === 'WARN' ? 'warn' : undefined; };

const Tile: React.FC<{ label: string; value: React.ReactNode; sub: React.ReactNode; t?: Tone; title: string }> = ({ label, value, sub, t, title }) => (
  <div className="xp-depth-tile" data-tone={t} title={title}>
    <span className="xp-depth-tile__label">{label}</span>
    <span className="xp-depth-tile__v">{value}</span>
    <span className="xp-depth-tile__s">{sub}</span>
  </div>
);

/**
 * "Is it serving well?" The requests and jobs that started in this container, counted as the APM pages count them
 * (entry spans, without requests held open by design and loopback health checks): how many, how many failed, how slow,
 * over the range, and its busiest operations. Each links to its service's APM page for traces.
 */
export const ContainerRequestsCard: React.FC<{ q: UseQueryResult<XpContainerRequests, XpApiError>; accountId: number; instanceId: string; fromMs: number; toMs: number; markers?: ChartMarker[]; onBrush?: (a: number, b: number) => void }> = ({ q, accountId, instanceId, fromMs, toMs, markers, onBrush }) => {
  const ctx = useViewContext();
  const title = 'Requests it served';
  if (q.isLoading) return <SkeletonBlock height={120} label="Loading its requests" />;
  if (q.error) return <Card title={title} id="xp-creq" className="xp-creq"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const r = q.data;
  if (!r) return null;
  if (!r.traced || r.requests <= 0) {
    const why = notTracedText(r);
    const action = why.apm
      ? <Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulsePath('apm'))}>Open APM</Link>
      : r.hostTagged > 0 ? undefined : <Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulsePath('setup'))}>Open Setup</Link>;
    return (
      <Card title={title} id="xp-creq" className="xp-creq" actions={action}>
        <p style={{ margin: 0, fontSize: 13 }}>{why.title}</p>
        <p className="xp-muted" style={{ margin: '4px 0 0', fontSize: 12.5 }}>{why.body}</p>
      </Card>
    );
  }
  const minutes = Math.max(1, (toMs - fromMs) / 60_000);
  const errPct = (r.errors * 100) / r.requests;
  const series = (key: string, name: string, scale = 1): ChartSeries[] => ((r.series?.[key]?.length ?? 0) > 0
    ? [{ key, name, color: BLUE, points: (r.series?.[key] ?? []).map(([t, v]) => [t, v * scale] as [number, number]) }] : []);
  const rate = series('rate', 'Requests per minute', 60);
  const errors = series('error_pct', 'Failed');
  const p95 = series('p95_ms', 'p95');
  const services = r.services ?? [];
  const ops = r.operations ?? [];
  const svcLink = (name: string) => ctx.link(xamPulseServicePath(name, accountId, instanceId));
  const chart = (t: string, hint: string, s: ChartSeries[], format: (v: number) => string, extra: { yMax?: number } = {}) => (
    <div className="xp-depth-chart">
      <h3 className="xp-depth-chart__title">{t}</h3>
      <p className="xp-depth-chart__hint">{hint}</p>
      {s.length === 0 ? <p className="xp-muted" style={{ margin: '12px 0', fontSize: 12 }}>No data for this range.</p>
        : <TimeSeriesChart series={s} height={130} format={format} yMax={extra.yMax} ariaLabel={t} fromMs={fromMs} toMs={toMs} markers={markers} onBrush={onBrush} />}
    </div>
  );
  return (
    <Card title={title} id="xp-creq" className="xp-creq">
      <p className="xp-muted" style={{ margin: '0 0 10px', fontSize: 12.5 }}>
        Requests and jobs that started in it, counted as the APM pages count them (no health checks, no connections held open by design).
        {services.length > 0 && <> Traced as {services.map((s, i) => (
          <React.Fragment key={s.name}>{i > 0 ? (i === services.length - 1 ? ' and ' : ', ') : ''}<Link to={svcLink(s.name)}>{s.name}</Link></React.Fragment>
        ))}.</>}
      </p>
      <div className="xp-depth-tiles">
        <Tile label="Requests" value={formatCount(r.requests)} sub={`${formatPerMin(r.requests / minutes)} over the range`}
          title="Requests and jobs that started in this container in the range." />
        <Tile label="Failed" t={errTone(errPct, r.requests)} value={pctFmt(errPct)} sub={`${formatCount(r.errors)} of ${formatCount(r.requests)}`}
          title="Requests whose span ended with an error status (HTTP 5xx on a server, an exception). 1% is worth a look, 5% hurts." />
        <Tile label="p95 latency" value={r.p95Ms != null ? formatMs(r.p95Ms) : NO_DATA}
          sub={`p50 ${r.p50Ms != null ? formatMs(r.p50Ms) : NO_DATA} · p99 ${r.p99Ms != null ? formatMs(r.p99Ms) : NO_DATA}`}
          title="95 of every 100 requests finished within this time; p50 is the typical request, p99 the slowest one in a hundred." />
      </div>
      <div className="xp-depth-charts" data-cols="3">
        {chart('Requests', 'Per minute.', rate, formatPerMin)}
        {chart('Failed', 'Share of requests that failed, per step with requests.', errors, pctFmt)}
        {chart('p95 latency', '95 of every 100 requests finished within this.', p95, msAxis)}
      </div>
      {ops.length > 0 && (
        <div className="xp-table-wrap" style={{ marginTop: 12 }}>
          <table className="xp-table xp-table--compact">
            <caption className="xp-sr">Its busiest operations by total time</caption>
            <thead>
              <tr>
                <th scope="col" title="Busiest first: the operations it spent the most time in">Operation</th>
                <th scope="col" className="xp-num">Requests</th>
                <th scope="col" className="xp-num">Failed</th>
                <th scope="col" className="xp-num" title="95 of every 100 finished within this">p95</th>
                <th scope="col" className="xp-num" title="Time spent in it over the range: requests times their average duration">Total time</th>
              </tr>
            </thead>
            <tbody>
              {ops.map((o) => {
                const pct = o.requests > 0 ? (o.errors * 100) / o.requests : 0;
                const t = errTone(pct, o.requests);
                return (
                  <tr key={`${o.service}|${o.name}`}>
                    <td>
                      <Link to={svcLink(o.service)} title={`Open ${o.service} in APM`}>{o.name}</Link>
                      {services.length > 1 && <span className="xp-muted"> · {o.service}</span>}
                    </td>
                    <td className="xp-num xp-mono">{formatCount(o.requests)}</td>
                    <td className="xp-num xp-mono" data-status={t === 'crit' ? 'critical' : t === 'warn' ? 'warning' : undefined}>{o.errors > 0 ? pctFmt(pct) : '0%'}</td>
                    <td className="xp-num xp-mono">{o.p95Ms != null ? formatMs(o.p95Ms) : NO_DATA}</td>
                    <td className="xp-num xp-mono">{formatTotalTime(o.timeMs)}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
      {r.hostUntagged > 0 && (
        <p className="xp-muted" style={{ margin: '10px 0 0', fontSize: 12 }}>
          Another {formatCount(r.hostUntagged)} requests on this host have spans that name no container; they are not counted here.
        </p>
      )}
    </Card>
  );
};

export default ContainerRequestsCard;
