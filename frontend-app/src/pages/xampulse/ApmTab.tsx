import React, { createContext, useContext, useEffect, useMemo, useState } from 'react';
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { ArrowLeft, Network } from 'lucide-react';
import { inPageState } from '../../utils/inPageNavigation';
import { useViewContext } from '../../hooks/xampulse/useViewContext';
import { useApmAwsCalls, useApmHosts, useApmPeerCalls, useApmService, useApmServiceCalls, useApmServiceChanges, useApmServices, useApmTrace, useApmTraces, useHostNames,
  useInstanceCandidates, useRules } from '../../hooks/xampulse/useXamPulseQueries';
import { AddFilter } from '../../components/XamPulse/ui/AddFilter';
import { ChangeList, changeMarkers } from '../../components/XamPulse/hosts/ChangeList';
import { TRACING, tracingCoverage } from '../../components/XamPulse/setup/tracing';
import { Card, Drawer, EmptyState, ErrorState, KpiTile, PageHead, SkeletonBlock } from '../../components/XamPulse/ui/ui';
import { TimeSeriesChart, type ChartSeries } from '../../components/XamPulse/charts/TimeSeriesChart';
import ServiceFlowMap, { isLoopbackKey, mapEdgeKey } from '../../components/XamPulse/apm/ServiceFlowMap';
import { TraceView } from '../../components/XamPulse/apm/TraceView';
import { TraceSetupHelp } from '../../components/XamPulse/apm/TraceSetupHelp';
import { SlowestEndpoints, slowestEndpointsNote } from '../../components/XamPulse/apm/SlowestEndpoints';
import { ErrorRate, TraceTable, pct } from '../../components/XamPulse/apm/ApmParts';
import { OperationDrawer, operationKeyOf } from '../../components/XamPulse/apm/OperationDrawer';
import { isCallOut } from '../../utils/xampulse/apmOperation';
import { xamPulseHostPath, xamPulsePath } from '../../constants/xampulseTabs';
import { formatAgo, formatClock, formatCount } from '../../utils/xampulse/format';
import { apmHostDimension, around, changePct, COMPARE_MIN_CALLS, edgeLabel, endpointChanges, endpointDelta, errorHealth, formatMs, formatPerMin, hostOfNode, hostsLine,
  mapServiceCounts, namedAddresses, opKey, p95AlertFor, parseHosts, slowestEndpoints, tracedBy, visibleMap } from '../../utils/xampulse/apm';
import type { FilterState } from '../../utils/xampulse/listFilters';
import { useOptionalTopbarDispatch } from '../../contexts/TopbarContext';
import type { XpApmComparison, XpApmMapEdge, XpApmMapNode, XpApmMember, XpApmOperation, XpApmOperationKey, XpApmOverview, XpApmPeerCalls, XpApmService, XpApmServiceCall, XpApmTraceRow } from '../../types/xampulse';
import '../../styles/xampulse-apm.css';

const withParams = (path: string, values: Record<string, string | number | undefined>): string => {
  const extra = new URLSearchParams();
  Object.entries(values).forEach(([k, v]) => { if (v !== undefined && v !== '') extra.set(k, String(v)); });
  const q = extra.toString();
  return q ? `${path}${path.includes('?') ? '&' : '?'}${q}` : path;
};

/** The URL keeps what is open (a service, a trace), so a link opens the same view. */
function useApmParams() {
  const [sp] = useSearchParams();
  const navigate = useNavigate();
  const location = useLocation();
  const num = (k: string) => { const v = Number(sp.get(k)); return Number.isInteger(v) && v > 0 ? v : undefined; };
  const set = (patch: Record<string, string | number | null>) => {
    const next = new URLSearchParams(location.search);
    Object.entries(patch).forEach(([k, v]) => { if (v === null || v === '') next.delete(k); else next.set(k, String(v)); });
    navigate({ pathname: location.pathname, search: `?${next.toString()}` }, { state: inPageState(location) });
  };
  // The open drawer's endpoint or call: its kind, name and held (0, 1 or 2), and a call's destination (an empty one is
  // left out of the URL), so a link opens the same one.
  const opName = sp.get('op');
  const opKind = sp.get('opKind');
  const opHeld = Number(sp.get('opHeld') ?? 0);
  const opBase = opName && opKind ? { kind: opKind, name: opName, held: [0, 1, 2].includes(opHeld) ? opHeld : 0 } : undefined;
  const op: XpApmOperationKey | undefined = opBase && isCallOut(opBase.kind) ? { ...opBase, dbSystem: sp.get('opDb') ?? '', peer: sp.get('opPeer') ?? '' } : opBase;
  // The hosts the page is narrowed to (none: every host), kept across the map, a service's page and back.
  const hostsParam = sp.get('hosts');
  const hosts = useMemo(() => parseHosts(hostsParam), [hostsParam]);
  return { service: sp.get('service') ?? undefined, serviceAccount: num('serviceAccount'), host: sp.get('host') ?? undefined, hosts,
    trace: sp.get('trace') ?? undefined, traceAccount: num('traceAccount'), at: sp.get('at') ?? undefined, op, set };
}

/** The hosts the page is narrowed to (none: every host): every read under it, the map's drawers too, keeps to them. */
const NO_HOSTS: readonly string[] = [];
const ApmHosts = createContext<readonly string[]>(NO_HOSTS);

/** The services list: requests, errors and latency of each, busiest first. */
const ServiceTable: React.FC<{ services: XpApmService[]; multiAccount: boolean; onOpen: (s: XpApmService) => void }> = ({ services, multiAccount, onOpen }) => (
  <div className="xp-table-wrap"><table className="xp-table">
    <caption className="xp-sr">Services with requests in this range, busiest first</caption>
    <thead><tr>
      <th scope="col">Service</th>{multiAccount && <th scope="col">Account</th>}
      <th scope="col" className="xp-num">Requests</th><th scope="col" className="xp-num">Errors</th>
      <th scope="col" className="xp-num" title="Half of the requests were faster than this">p50</th>
      <th scope="col" className="xp-num" title="95 of 100 requests were faster than this">p95</th>
      <th scope="col" className="xp-num">p99</th><th scope="col" className="xp-num">Hosts</th><th scope="col">Last request</th>
      <th scope="col" title="eBPF (Beyla) traces any process without code changes; an OpenTelemetry SDK or agent also sees the work inside it">Traced by</th>
    </tr></thead>
    <tbody>{services.map((s) => (
      <tr key={`${s.accountId}:${s.service}`}>
        <td><button type="button" className="xp-linkbtn" onClick={() => onOpen(s)}><strong>{s.service}</strong></button></td>
        {multiAccount && <td className="xp-muted">{s.accountId}</td>}
        <td className="xp-num">{formatPerMin(s.perMinute)}<span className="xp-muted" style={{ display: 'block', fontSize: 11 }}>{formatCount(s.calls)}</span></td>
        <td><ErrorRate errors={s.errors} calls={s.calls} /></td>
        <td className="xp-num xp-mono">{formatMs(s.p50Ms)}</td><td className="xp-num xp-mono">{formatMs(s.p95Ms)}</td><td className="xp-num xp-mono">{formatMs(s.p99Ms)}</td>
        <td className="xp-num">{s.hosts}</td><td className="xp-muted">{s.lastSeen ? formatAgo(s.lastSeen) : '—'}</td>
        <td className="xp-muted">{tracedBy(s)}</td>
      </tr>
    ))}</tbody>
  </table></div>
);

/** How one endpoint moved against the same window earlier: its p95 change, and its error rate when that moved. */
const CompareCell: React.FC<{ op: XpApmOperation; before?: XpApmOperation; label: string }> = ({ op, before, label }) => {
  const d = endpointDelta(op, before);
  if (d.kind === 'skip') return <td />;
  if (d.kind === 'new') return <td><span className="xp-pill xp-pill--info" title={`No requests ${label}`}>new</span></td>;
  if (d.kind === 'thin') return <td className="xp-muted" title={`Only ${d.callsBefore} requests ${label}: too few to compare`}>—</td>;
  const p = d.p95Pct;
  return (
    <td className="xp-apm-delta">
      {p != null && (
        <span data-status={d.slower ? 'warning' : undefined} className={d.faster ? 'xp-apm-delta--better' : !d.slower ? 'xp-muted' : undefined}
          title={`p95 ${formatMs(d.p95Before)} ${label}, ${formatMs(op.p95Ms)} now`}>
          {p > 0 ? '+' : p < 0 ? '−' : '±'}{Math.abs(p)}%
        </span>
      )}
      {(d.moreErrors || d.fewerErrors) && (
        <span data-status={d.moreErrors ? 'critical' : undefined} className={d.fewerErrors ? 'xp-apm-delta--better' : undefined} style={{ display: 'block', fontSize: 11.5 }}>
          errors {pct(d.errBefore)} → {pct(op.errorPct)}
        </span>
      )}
    </td>
  );
};

/** Rows per page in the Endpoints and jobs and Calls out tables. */
export const OPERATIONS_PER_PAGE = 15;

/**
 * A service's endpoints and jobs, or its calls out, OPERATIONS_PER_PAGE at a time. The page is kept while the data
 * refreshes (clamped when the list shrinks); the caller's `key` starts it over for another service or host.
 */
export const OperationTable: React.FC<{ ops: XpApmOperation[]; label: string; out?: boolean; minutes: number; compare?: { label: string; before: Map<string, XpApmOperation> };
  /** Opens a row's drawer; the folded row of the least busy is no one operation and does not open. */
  onOpen?: (o: XpApmOperation) => void }> = ({ ops, label, out, minutes, compare, onOpen }) => {
  const [page, setPage] = useState(0);
  const pages = Math.max(1, Math.ceil(ops.length / OPERATIONS_PER_PAGE));
  const current = Math.min(page, pages - 1);
  const start = current * OPERATIONS_PER_PAGE;
  const shown = ops.slice(start, start + OPERATIONS_PER_PAGE);
  return <>
  <div className="xp-table-wrap"><table className="xp-table">
    <caption className="xp-sr">{label}</caption>
    <thead><tr>
      <th scope="col">{out ? 'Call' : 'Endpoint or job'}</th><th scope="col" className="xp-num">Calls</th><th scope="col" className="xp-num">Errors</th>
      <th scope="col" className="xp-num">p50</th><th scope="col" className="xp-num">p95</th><th scope="col" className="xp-num">p99</th>
      {compare && <th scope="col" title={`p95 against the same hours ${compare.label}, judged only with ${COMPARE_MIN_CALLS}+ requests in both`}>vs {compare.label}</th>}
      <th scope="col" title={out ? 'Time in this call, as a share of the time the service spent on its requests and jobs' : 'Share of the time the service spent on its requests and jobs'}>Time</th>
    </tr></thead>
    <tbody>{shown.map((o) => (
      <tr key={`${o.kind}:${o.name}:${o.dbSystem ?? ''}:${o.peer ?? ''}:${o.held ? 1 : 0}${o.fromItself ? 1 : 0}`} className={o.folded ? 'xp-apm-folded' : undefined}
        data-clickable={onOpen && !o.folded ? 'true' : undefined}
        onClick={onOpen && !o.folded ? (event) => { if (!(event.target as HTMLElement).closest('a, button')) onOpen(o); } : undefined}>
        <td>{o.folded ? <span className="xp-muted" title="The least busy, beyond what is listed one by one: their calls, errors and time are exact, their percentiles over all of them">{o.name}</span>
          : onOpen ? <button type="button" className="xp-linkbtn" onClick={() => onOpen(o)} title="Its errors, related logs, where it ran and example requests">{o.name}</button> : o.name}
          {out && (o.dbSystem || o.peer) ? <span className="xp-muted"> · {[o.dbSystem, o.peer].filter(Boolean).join(' on ')}</span> : null}
          {!out && o.kind !== 'SERVER' ? <span className="xp-muted"> · {o.kind === 'CONSUMER' ? 'message' : 'job'}</span> : null}
          {o.fromItself
            ? <span className="xp-pill xp-pill--info" style={{ marginLeft: 6 }} title="The service called itself over loopback (127.0.0.1), such as its own health check: not a request from anyone, so it is left out of its requests and response times">from itself</span>
            : o.held ? <span className="xp-pill xp-pill--info" style={{ marginLeft: 6 }} title="Held open by design (SockJS polling or streaming, a WebSocket): its duration is how long the connection stayed open, so it is left out of the service's response times">held open</span> : null}</td>
        <td className="xp-num">{formatPerMin(o.calls / Math.max(1, minutes))}<span className="xp-muted" style={{ display: 'block', fontSize: 11 }}>{formatCount(o.calls)}</span></td>
        <td><ErrorRate errors={o.errors} calls={o.calls} /></td>
        <td className="xp-num xp-mono">{formatMs(o.p50Ms)}</td><td className="xp-num xp-mono">{formatMs(o.p95Ms)}</td><td className="xp-num xp-mono">{formatMs(o.p99Ms)}</td>
        {compare && <CompareCell op={o} before={compare.before.get(opKey(o))} label={compare.label} />}
        <td style={{ minWidth: 120 }}><span className="xp-apm-share"><span style={{ width: `${Math.min(100, o.timeSharePct)}%` }} aria-hidden="true" /></span>
          <span className="xp-muted" style={{ fontSize: 11.5 }}>{pct(o.timeSharePct)}</span></td>
      </tr>
    ))}</tbody>
  </table></div>
  {pages > 1 && (
    <nav className="xp-pagination" aria-label={out ? 'Calls out pages' : 'Endpoint and job pages'}>
      <span className="xp-pagination__range" role="status">{start + 1}–{start + shown.length} of {ops.length}</span>
      <button type="button" className="xp-btn xp-btn--sm" disabled={current === 0} onClick={() => setPage(current - 1)}>Previous</button>
      <button type="button" className="xp-btn xp-btn--sm" disabled={current >= pages - 1} onClick={() => setPage(current + 1)}>Next</button>
    </nav>
  )}
  </>;
};

/** One service: requests, errors and latency over time, its endpoints, what it calls, its hosts and its traces. */
const ServiceView: React.FC<{ accountId: number; service: string; onBack: () => void; onTrace: (r: XpApmTraceRow) => void;
  /** The endpoint whose drawer is open, and opening or closing one. */
  op?: XpApmOperationKey; onOp: (op: XpApmOperationKey | null) => void;
  /** A trace drawer is open over the page: the endpoint's drawer waits under it and comes back when it closes. */
  traceOpen: boolean }> = ({ accountId, service, onBack, onTrace, op, onOp, traceOpen }) => {
  const ctx = useViewContext();
  const hosts = useContext(ApmHosts);
  const names = useHostNames(hosts.length ? [accountId] : []).data ?? {};
  const q = useApmService(accountId, service, ctx.from, ctx.to, hosts);
  const [list, setList] = useState<'slowest' | 'failed' | 'search'>('slowest');
  const [minMs, setMinMs] = useState('');
  const [operation, setOperation] = useState('');
  const search = useApmTraces(accountId, ctx.from, ctx.to, { service, operation: operation || undefined, minMs: Number(minMs) || undefined, instanceIds: hosts, sort: 'SLOWEST', limit: 50 },
    list === 'search');
  const minutes = Math.max(1, (ctx.toMs - ctx.fromMs) / 60_000);
  // Another service or host starts the endpoint and calls-out tables over at their first page.
  const pageKey = `${accountId}:${service}:${hosts.join(',')}`;
  const changes = useApmServiceChanges(accountId, service, ctx.from, ctx.to, hosts);
  const markers = useMemo(() => changeMarkers(changes.data), [changes.data]);
  // The slowest endpoints by p95, against the service's p95 alert when one watches it. Without access to alerts (or
  // before they load) there is simply no line.
  const slow = useMemo(() => slowestEndpoints(q.data?.endpoints ?? []), [q.data]);
  const accountIds = useMemo(() => [accountId], [accountId]);
  const rules = useRules(accountIds);
  const p95Alert = useMemo(() => p95AlertFor(rules.data, accountId, service, hosts), [rules.data, accountId, service, hosts]);
  const hasChanges = (changes.data?.length ?? 0) > 0;
  const showSlow = slow.length >= 2;
  // Compared with the same hours yesterday by default (when the range allows it), last week, or nothing.
  const [compareWith, setCompareWith] = useState<string | null>(null);
  const comparisons: XpApmComparison[] = q.data?.comparisons ?? [];
  const cmp = compareWith === 'off' ? undefined : comparisons.find((c) => c.label === (compareWith ?? comparisons[0]?.label));
  const before = useMemo(() => new Map((cmp?.endpoints ?? []).map((o) => [opKey(o), o])), [cmp]);
  const moved = useMemo(() => (cmp && q.data ? endpointChanges(q.data.endpoints, cmp.endpoints) : []), [cmp, q.data]);
  // The open call's row, for its destination as the table shows it (with the name its address was looked up as).
  const callRow = op && isCallOut(op.kind) ? q.data?.callsOut.find((o) => {
    const k = operationKeyOf(o);
    return !o.folded && k.kind === op.kind && k.name === op.name && k.held === op.held && k.dbSystem === op.dbSystem && k.peer === op.peer;
  }) : undefined;
  const series = useMemo(() => {
    const pts = q.data?.series ?? [];
    const req: ChartSeries[] = [
      { key: 'req', name: 'Requests per minute', points: pts.map((p) => [p.t, p.perMinute]) },
      { key: 'err', name: 'Errors per minute', points: pts.map((p) => [p.t, p.errorsPerMinute]), color: 'var(--xp-crit, #dc2626)' },
    ];
    const lat: ChartSeries[] = [
      { key: 'p50', name: 'p50', points: pts.map((p) => [p.t, p.p50Ms ?? null]) },
      { key: 'p95', name: 'p95', points: pts.map((p) => [p.t, p.p95Ms ?? null]) },
      { key: 'p99', name: 'p99', points: pts.map((p) => [p.t, p.p99Ms ?? null]), dashed: true },
    ];
    return { req, lat };
  }, [q.data]);
  const s = q.data?.summary;
  return (
    <div className="xp-apm">
      <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={onBack}><ArrowLeft size={13} aria-hidden="true" /> All services</button>
      <h1 className="xp-h1" style={{ margin: '10px 0 2px' }}>{service}</h1>
      {hosts.length > 0 && (
        <p className="xp-muted" style={{ margin: 0 }}>
          {hosts.length === 1 ? 'On host ' : `On ${hosts.length} hosts: `}
          {hosts.map((h, i) => <React.Fragment key={h}>{i ? ', ' : ''}<Link to={ctx.link(xamPulseHostPath(h, accountId))}>{names[h] ?? h}</Link></React.Fragment>)} only
        </p>
      )}
      {q.isLoading && <SkeletonBlock height={260} label="Loading the service" />}
      {q.error && (q.error.status === 404
        ? <Card><EmptyState title="No spans from this service in this range" body="Widen the time range, or check that the app still sends traces." /></Card>
        : <ErrorState error={q.error} onRetry={() => { void q.refetch(); }} />)}
      {q.data && (
        <>
          <div className="xp-grid xp-grid--kpi">
            <KpiTile label="Requests" value={s ? formatPerMin(s.perMinute) : '—'}
              hint={s ? `${formatCount(s.calls)} in the range${cmp && changePct(s.perMinute, cmp.summary?.perMinute) ? ` · ${changePct(s.perMinute, cmp.summary?.perMinute)} vs ${cmp.label}` : ''}` : 'No requests in the range'} />
            <KpiTile label="Errors" value={s ? <ErrorRate errors={s.errors} calls={s.calls} /> : '—'} hint={s ? `${formatCount(s.errors)} failed` : undefined}
              tone={s && errorHealth(s.errorPct, s.calls) === 'CRIT' ? 'red' : s && errorHealth(s.errorPct, s.calls) === 'WARN' ? 'amber' : 'green'} />
            <KpiTile label="p95 latency" value={formatMs(s?.p95Ms)}
              hint={s ? `p50 ${formatMs(s.p50Ms)} · p99 ${formatMs(s.p99Ms)}${cmp && changePct(s.p95Ms, cmp.summary?.p95Ms) ? ` · ${changePct(s.p95Ms, cmp.summary?.p95Ms)} vs ${cmp.label}` : ''}` : undefined} />
            <KpiTile label="Slowest" value={formatMs(s?.maxMs)} hint={s ? `on ${s.hosts} host${s.hosts === 1 ? '' : 's'}` : undefined} />
          </div>
          <div className="xp-grid xp-grid--2">
            <Card title="Requests and errors"><TimeSeriesChart showLegend series={series.req} height={180} format={(v) => `${v.toFixed(v < 10 ? 1 : 0)}/min`} ariaLabel="Requests and errors per minute" fromMs={ctx.fromMs} toMs={ctx.toMs} markers={markers} /></Card>
            <Card title="Latency"><TimeSeriesChart showLegend series={series.lat} height={180} format={(v) => formatMs(v)} ariaLabel="Latency p50, p95 and p99" fromMs={ctx.fromMs} toMs={ctx.toMs} markers={markers} /></Card>
          </div>
          {(hasChanges || showSlow) && (
            <div className={hasChanges && showSlow ? 'xp-grid xp-grid--2' : undefined}>
              {hasChanges && (
                <Card title="What changed where it runs" actions={<span className="xp-muted" style={{ fontSize: 12 }}>Marked on the charts above</span>}>
                  <ChangeList changes={changes.data ?? []} limit={6} />
                  {(changes.data?.length ?? 0) > 6 && <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>and {(changes.data?.length ?? 0) - 6} earlier; each host&apos;s page lists all of them with what followed.</p>}
                </Card>
              )}
              {showSlow && (
                <Card title="Slowest endpoints">
                  <p className="xp-muted xp-ep__note">{slowestEndpointsNote(p95Alert)}</p>
                  <SlowestEndpoints ops={slow} minutes={minutes} alert={p95Alert} onOpen={(o) => onOp(operationKeyOf(o))} />
                </Card>
              )}
            </div>
          )}
          <Card title="Endpoints and jobs" actions={comparisons.length > 0 && (
            <div className="xp-seg" role="group" aria-label="Compare with">
              {comparisons.map((c) => <button key={c.label} type="button" aria-pressed={cmp?.label === c.label} onClick={() => setCompareWith(c.label)}>vs {c.label}</button>)}
              <button type="button" aria-pressed={!cmp} onClick={() => setCompareWith('off')}>No comparison</button>
            </div>
          )}>
            {cmp && q.data.endpoints.length > 0 && (
              moved.length
                ? <div className="xp-apm-moved" role="status"><strong>Changed most against the same hours {cmp.label}:</strong>
                    <ul>{moved.map((m) => <li key={`${m.what}:${m.name}`} data-status={m.what === 'more errors' ? 'critical' : m.what === 'slower' ? 'warning' : undefined}>{m.text}</li>)}</ul></div>
                : <p className="xp-muted" style={{ margin: '0 0 8px', fontSize: 12.5 }}>No endpoint changed much against the same hours {cmp.label} (at least {COMPARE_MIN_CALLS} requests in both, and 25% and 10 ms, or 2 points of errors).</p>
            )}
            {q.data.endpoints.length ? <OperationTable key={pageKey} ops={q.data.endpoints} label="Endpoints and jobs of this service, most time first" minutes={minutes}
                compare={cmp ? { label: cmp.label, before } : undefined} onOpen={(o) => onOp(operationKeyOf(o))} />
              : <p className="xp-muted" style={{ margin: 0 }}>No requests or jobs started in this service in the range.</p>}
            {q.data.endpoints.some((o) => o.held) && (
              <p className="xp-muted" style={{ margin: '8px 0 0', fontSize: 12 }}>
                Listed but left out of the service&apos;s requests, response times and slowest requests: <em>held open</em> requests wait for messages
                by design (SockJS polling and streaming, WebSockets), and <em>from itself</em> are calls the service made to itself over loopback, such as
                its own health check.
              </p>
            )}
          </Card>
          <Card title="Calls out">
            {q.data.callsOut.length ? <OperationTable key={pageKey} out ops={q.data.callsOut} label="Calls this service made to databases, queues and other services" minutes={minutes}
                onOpen={(o) => onOp(operationKeyOf(o))} />
              : <p className="xp-muted" style={{ margin: 0 }}>No calls to databases, queues or other services were seen.</p>}
          </Card>
          <Card title="Requests" actions={(
            <div className="xp-seg" role="group" aria-label="Which requests">
              {([['slowest', 'Slowest'], ['failed', 'Failed'], ['search', 'Search']] as const).map(([id, label]) => (
                <button key={id} type="button" aria-pressed={list === id} onClick={() => setList(id)}>{label}</button>
              ))}
            </div>
          )}>
            {list === 'slowest' && <TraceTable rows={q.data.slowest} label="Slowest requests" onOpen={onTrace} empty="No requests in this range." />}
            {list === 'failed' && <TraceTable rows={q.data.failed} label="Failed requests, newest first" onOpen={onTrace} empty="No failed requests in this range." />}
            {list === 'search' && (
              <>
                <div className="xp-row" style={{ gap: 8, marginBottom: 10, flexWrap: 'wrap' }}>
                  <label className="xp-muted" htmlFor="xp-apm-op">Endpoint</label>
                  <select id="xp-apm-op" className="xp-input" value={operation} onChange={(e) => setOperation(e.target.value)}>
                    <option value="">Any</option>
                    {q.data.endpoints.map((o) => <option key={o.name} value={o.name}>{o.name}</option>)}
                  </select>
                  <label className="xp-muted" htmlFor="xp-apm-min">Slower than (ms)</label>
                  <input id="xp-apm-min" className="xp-input" inputMode="numeric" style={{ width: 100 }} value={minMs} onChange={(e) => setMinMs(e.target.value.replace(/[^0-9]/g, ''))} />
                </div>
                {search.isLoading ? <SkeletonBlock height={120} label="Searching requests" />
                  : search.error ? <ErrorState error={search.error} compact onRetry={() => { void search.refetch(); }} />
                    : <TraceTable rows={search.data ?? []} label="Matching requests, slowest first" onOpen={onTrace} empty="No request matches." />}
              </>
            )}
          </Card>
          {q.data.hosts.length > 0 && (
            <Card title="Hosts">
              <ul className="xp-apm-hosts">
                {q.data.hosts.map((h) => (
                  <li key={h.instanceId}><Link to={ctx.link(xamPulseHostPath(h.instanceId, accountId))} className="xp-mono">{h.instanceId}</Link>
                    <span className="xp-muted"> · {formatCount(h.calls)} requests{h.errors ? `, ${formatCount(h.errors)} failed` : ''}</span></li>
                ))}
              </ul>
            </Card>
          )}
        </>
      )}
      {op && !traceOpen && (
        <OperationDrawer accountId={accountId} service={service} hosts={hosts} op={op} onClose={() => onOp(null)} onTrace={onTrace} onOpenEndpoint={onOp}
          destination={callRow ? [callRow.dbSystem, callRow.peer].filter(Boolean).join(' on ') || undefined : undefined}
          compare={cmp ? { label: cmp.label, before: before.get(`${op.kind}:${op.name}`) } : undefined} />
      )}
    </div>
  );
};

/** The remote addresses an outside node stands for (none for AWS APIs, whose panel lists AWS services instead). */
export function peersOf(node: XpApmMapNode): string[] {
  const parts = node.id.split(':');
  // A named API: its name and every address it was reached at (the tracer recorded those calls by address).
  if (parts[0] === 'ext' || parts[0] === 'queue') return [...new Set([parts.slice(2).join(':'), ...namedAddresses(node)])].filter(Boolean);
  if (parts[0] === 'db') return [parts.slice(3).join(':')].filter(Boolean);
  if (parts[0] === 'ext-more') return (node.members ?? []).map((m) => m.label);
  return [];
}

/**
 * What was asked of an outside node (or of one AWS service, endpoint by endpoint): each caller's requests with their
 * outcome (failed, or no response seen when the tracer could not read the answer), status codes and the latest
 * failure's message, latency and when, with an example trace and the caller's logs then.
 */
const PeerCallsTable: React.FC<{ accountId: number; data: XpApmPeerCalls; heading: string; onTrace: (r: XpApmTraceRow) => void }> = ({ accountId, data, heading, onTrace }) => {
  const ctx = useViewContext();
  const unknown = data.calls.some((c) => c.noResponse > 0);
  const byEndpoint = data.calls.some((c) => c.peer);
  return (
    <div className="xp-apm-sel__members">
      <h4>{heading}</h4>
      <div className="xp-table-wrap"><table className="xp-table xp-table--compact">
        <caption className="xp-sr">{byEndpoint ? 'Requests made, endpoint by endpoint, failed first' : 'Requests made to this address, most first'}</caption>
        <thead><tr><th scope="col">From</th>{byEndpoint && <th scope="col">Endpoint</th>}<th scope="col">Request</th><th scope="col" className="xp-num">Calls</th><th scope="col">Outcome</th>
          <th scope="col" className="xp-num">p50</th><th scope="col" className="xp-num">p95</th><th scope="col">Last</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
        <tbody>{data.calls.map((c) => {
          const ok = c.calls - c.failed - c.noResponse;
          const at = c.exampleAt ? Date.parse(c.exampleAt) : undefined;
          return (
            <tr key={`${c.caller}:${c.peer ?? ''}:${c.request}`}>
              <td>{c.caller}</td>
              {byEndpoint && <td className="xp-mono" style={{ whiteSpace: 'normal', overflowWrap: 'anywhere' }}>{c.peer ?? '—'}</td>}
              <td className="xp-mono" style={{ whiteSpace: 'normal', overflowWrap: 'anywhere' }}>{c.request}</td>
              <td className="xp-num">{formatCount(c.calls)}</td>
              <td style={{ whiteSpace: 'normal' }}>
                {c.failed > 0 && <span data-status="critical">{formatCount(c.failed)} failed{c.statusCodes.length ? ` (${c.statusCodes.join(', ')})` : ''}</span>}
                {c.failed > 0 && (c.noResponse > 0 || ok > 0) && ' · '}
                {c.noResponse > 0 && <span className="xp-muted" title="The request was seen but not its answer (an eBPF tracer cannot read some HTTPS, such as HTTP/2): the outcome is unknown">{formatCount(c.noResponse)} no response seen</span>}
                {c.noResponse > 0 && ok > 0 && ' · '}
                {ok > 0 && <span>{formatCount(ok)} ok{!c.failed && c.statusCodes.length ? ` (${c.statusCodes.join(', ')})` : ''}</span>}
                {c.errorMessage && <span className="xp-muted xp-apm-errmsg" title={c.errorMessage}>{c.errorMessage}</span>}
              </td>
              <td className="xp-num xp-mono">{formatMs(c.p50Ms)}</td><td className="xp-num xp-mono">{formatMs(c.p95Ms)}</td>
              <td className="xp-muted">{c.lastSeen ? formatClock(c.lastSeen) : '—'}</td>
              <td style={{ whiteSpace: 'nowrap' }}>
                {c.exampleTraceId && c.exampleAt && (
                  <button type="button" className="xp-linkbtn" onClick={() => onTrace({ accountId, traceId: c.exampleTraceId!, spanId: '', ts: c.exampleAt!, service: c.caller,
                    name: c.request, durationMs: 0, status: c.exampleFailed ? 'ERROR' : 'UNSET' })}>{c.exampleFailed ? 'A failed one' : 'An example'}</button>
                )}
                {at !== undefined && <>{' · '}<Link to={ctx.link('/xampulse/logs', { q: `container:${c.caller}`, ...around(at, 2 * 60_000, 2 * 60_000) })}>{c.caller}&apos;s logs then</Link></>}
              </td>
            </tr>
          );
        })}</tbody>
      </table></div>
      {unknown && (
        <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12 }}>
          <em>No response seen</em>: the call went out, but the tracer could not read the answer (eBPF tracing cannot read some HTTPS, such as
          HTTP/2), so it is not counted as failed. The caller&apos;s logs at that time say what happened; the OpenTelemetry agent in the app
          records the outcome itself.
        </p>
      )}
    </div>
  );
};

const PeerCalls: React.FC<{ accountId: number; peers: string[]; caller?: string; onTrace: (r: XpApmTraceRow) => void }> = ({ accountId, peers, caller, onTrace }) => {
  const ctx = useViewContext();
  const q = useApmPeerCalls(accountId, ctx.from, ctx.to, peers, caller, useContext(ApmHosts));
  if (q.isLoading) return <SkeletonBlock height={90} label="Loading what was called" />;
  if (q.error) return <ErrorState error={q.error} compact onRetry={() => { void q.refetch(); }} />;
  if (!q.data || !q.data.calls.length) return <p className="xp-muted" style={{ margin: 0 }}>No calls in this range.</p>;
  return <PeerCallsTable accountId={accountId} data={q.data} onTrace={onTrace}
    heading={`${caller ? 'Observed operations on this connection' : 'What was called'}${q.data.recognized ? ` · ${q.data.recognized}` : ''}`} />;
};

/** What was asked of one AWS service, endpoint by endpoint (so region by region), and why calls failed. */
const AwsCalls: React.FC<{ accountId: number; service: string; caller?: string; onTrace: (r: XpApmTraceRow) => void }> = ({ accountId, service, caller, onTrace }) => {
  const ctx = useViewContext();
  const q = useApmAwsCalls(accountId, ctx.from, ctx.to, service, caller, useContext(ApmHosts));
  if (q.isLoading) return <SkeletonBlock height={90} label={`Loading what was asked of AWS ${service}`} />;
  if (q.error) return <ErrorState error={q.error} compact onRetry={() => { void q.refetch(); }} />;
  if (!q.data || !q.data.calls.length) return <p className="xp-muted" style={{ margin: '6px 0 0' }}>No calls to AWS {service}{caller ? ` from ${caller}` : ''} in this range.</p>;
  return <PeerCallsTable accountId={accountId} data={q.data} onTrace={onTrace}
    heading={`What was asked of AWS ${service}${caller ? ` by ${caller}` : ''}, endpoint by endpoint`} />;
};

/** The AWS services an "AWS APIs" node stands for; each opens what was asked of it, region by region. */
const AwsMembers: React.FC<{ members: XpApmMember[]; minutes: number; accountId?: number; caller?: string; heading: string; note?: string;
  onTrace: (r: XpApmTraceRow) => void }> = ({ members, minutes, accountId, caller, heading, note, onTrace }) => {
  const [open, setOpen] = useState<string | null>(null);
  return (
    <div className="xp-apm-sel__members">
      <h4>{heading}</h4>
      <p className="xp-muted" style={{ margin: '0 0 6px', fontSize: 12 }}>{note ? `${note} ` : ''}Select a service for what was asked of it, region by region, and why calls failed.</p>
      <div className="xp-table-wrap"><table className="xp-table xp-table--compact">
        <caption className="xp-sr">AWS services represented by this node, busiest first</caption>
        <thead><tr><th scope="col">Service</th><th scope="col" className="xp-num">Calls</th><th scope="col" className="xp-num">Failed</th><th scope="col" className="xp-num">p95</th></tr></thead>
        <tbody>{members.slice(0, 40).map((m) => {
          const service = m.label.split(' \u00b7 ')[0];
          return (
            <tr key={m.label} aria-selected={open === service}>
              <td><button type="button" className="xp-linkbtn" aria-pressed={open === service} onClick={() => setOpen(open === service ? null : service)}>{m.label}</button></td>
              <td className="xp-num">{formatPerMin(m.calls / minutes)}</td>
              <td className="xp-num" data-status={m.errors ? 'critical' : undefined}>{m.errors ? formatCount(m.errors) : '—'}</td><td className="xp-num xp-mono">{formatMs(m.p95Ms)}</td>
            </tr>
          );
        })}</tbody>
      </table></div>
      {open && accountId !== undefined && <AwsCalls accountId={accountId} service={open} caller={caller} onTrace={onTrace} />}
    </div>
  );
};

/** Operations on one parent-linked service-to-service connection, loaded only after its line is selected. */
const ServiceConnectionCalls: React.FC<{ accountId: number; caller: string; callee: string; onTrace: (r: XpApmTraceRow) => void; heading?: string }> = ({ accountId, caller, callee, onTrace,
  heading = 'Observed operations on this connection' }) => {
  const ctx = useViewContext();
  const q = useApmServiceCalls(accountId, caller, callee, ctx.from, ctx.to, true, useContext(ApmHosts));
  if (q.isLoading) return <SkeletonBlock height={100} label="Loading connected operations" />;
  if (q.error) return <ErrorState error={q.error} compact onRetry={() => { void q.refetch(); }} />;
  if (!q.data?.calls.length) return <p className="xp-muted" style={{ margin: 0 }}>No parent-linked server operation was received for this connection. The line may have been inferred from its destination and port, or the downstream span may be missing.</p>;
  return (
    <div className="xp-apm-sel__members">
      <h4>{heading}</h4>
      <div className="xp-table-wrap"><table className="xp-table xp-table--compact">
        <caption className="xp-sr">Operations called from {caller} to {callee}, busiest first</caption>
        <thead><tr><th scope="col">Endpoint or operation</th><th scope="col" className="xp-num">Calls</th><th scope="col">Outcome</th>
          <th scope="col" className="xp-num">p50</th><th scope="col" className="xp-num">p95</th><th scope="col">Last</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
        <tbody>{q.data.calls.map((c: XpApmServiceCall) => {
          const ok = Math.max(0, c.calls - c.errors);
          return (
            <tr key={c.request}>
              <td className="xp-mono" style={{ whiteSpace: 'normal', overflowWrap: 'anywhere' }}>{c.request}</td>
              <td className="xp-num">{formatCount(c.calls)}</td>
              <td>{c.errors > 0 && <span data-status="critical">{formatCount(c.errors)} failed</span>}
                {c.errors > 0 && ok > 0 && ' · '}{ok > 0 && <span>{formatCount(ok)} completed</span>}
                {c.statusCodes.length > 0 && <span className="xp-muted"> · HTTP {c.statusCodes.join(', ')}</span>}</td>
              <td className="xp-num xp-mono">{formatMs(c.p50Ms)}</td><td className="xp-num xp-mono">{formatMs(c.p95Ms)}</td>
              <td className="xp-muted">{c.lastSeen ? formatClock(c.lastSeen) : '—'}</td>
              <td>{c.exampleTraceId && c.exampleAt && <button type="button" className="xp-linkbtn" onClick={() => onTrace({ accountId,
                traceId: c.exampleTraceId!, spanId: '', ts: c.exampleAt!, service: callee, name: c.request, durationMs: 0,
                status: c.exampleFailed ? 'ERROR' : 'UNSET' })}>{c.exampleFailed ? 'A failed one' : 'An example'}</button>}</td>
            </tr>
          );
        })}</tbody>
      </table></div>
    </div>
  );
};

/** The selected map line: aggregate traffic plus the concrete operations observed on that caller-to-callee path. */
const EdgeDetails: React.FC<{ o: XpApmOverview; edge: XpApmMapEdge; minutes: number; onClose: () => void; onTrace: (r: XpApmTraceRow) => void;
  onOpen?: (accountId: number, service: string) => void; onAddHost?: (instanceId: string) => void }> = ({ o, edge, minutes, onClose, onTrace, onOpen, onAddHost }) => {
  const ctx = useViewContext();
  const from = o.nodes.find((n) => n.id === edge.from);
  const to = o.nodes.find((n) => n.id === edge.to);
  if (!from || !to) return null;
  const accountId = from.accountId ?? to.accountId;
  const caller = from.kind === 'SERVICE' ? from.service : undefined;
  const callee = to.kind === 'SERVICE' ? to.service : undefined;
  const peers = peersOf(to).slice(0, 50);
  const aws = to.id.startsWith('aws:');
  // A host outside the hosts in view stands for its services: the line's operations are those between each of them and
  // the other end.
  const fromHost = hostOfNode(from);
  const toHost = hostOfNode(to);
  const outside = fromHost ?? toHost;
  const pairs: [string, string][] = fromHost && callee ? (from.members ?? []).slice(0, 5).map((m) => [m.label, callee])
    : toHost && caller ? (to.members ?? []).slice(0, 5).map((m) => [caller, m.label]) : [];
  const infraHref = accountId !== undefined && caller && !outside ? withParams(ctx.link(xamPulsePath('infrastructure'), { accountIds: [accountId] }), {
    view: 'layers', traffic: caller, trafficAccount: accountId, peer: to.kind === 'EXTERNAL' ? 'Internet' : to.label,
  }) : null;
  return (
    <section className="xp-apm-sel" aria-label={`Selected connection: ${from.label} to ${to.label}`}>
      <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        <strong>{from.label} → {to.label}</strong>
        <span className="xp-muted">{edgeLabel(edge, minutes)}</span>
        <span className="xp-spacer" />
        {infraHref && <Link className="xp-btn xp-btn--sm" to={infraHref}><Network size={13} aria-hidden="true" /> View network traffic</Link>}
        {outside && onAddHost && <button type="button" className="xp-btn xp-btn--sm" onClick={() => onAddHost(outside)}>Add {(fromHost ? from : to).label} to the view</button>}
        <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={onClose}>Clear connection</button>
      </div>
      <div className="xp-apm-sel__cols">
        {from.kind === 'ENTRY' && (
          <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
            <p className="xp-muted" style={{ margin: 0 }}>
              {fromHost
                ? `Requests ${to.label} took from services on ${from.label}, a host outside the hosts in view.`
                : `Requests ${to.label} took from ${from.label}, with no traced service before them.${from.note ? ` ${from.note}` : ''}`}
            </p>
            {callee && accountId !== undefined && onOpen && (
              <button type="button" className="xp-btn xp-btn--sm" onClick={() => onOpen(accountId, callee)}>Open {callee} for its endpoints</button>
            )}
          </div>
        )}
        {accountId !== undefined && caller && callee && <ServiceConnectionCalls accountId={accountId} caller={caller} callee={callee} onTrace={onTrace} />}
        {accountId !== undefined && pairs.map(([a, b]) => (
          <ServiceConnectionCalls key={`${a}>${b}`} accountId={accountId} caller={a} callee={b} onTrace={onTrace} heading={`Observed operations from ${a} to ${b}`} />
        ))}
        {accountId !== undefined && caller && !callee && peers.length > 0 && <PeerCalls accountId={accountId} peers={peers} caller={caller} onTrace={onTrace} />}
        {aws && to.members && to.members.length > 0 && (
          <AwsMembers members={to.members} minutes={minutes} accountId={accountId} caller={caller} onTrace={onTrace}
            heading="AWS services represented by this node" note="These member totals cover all callers represented by the grouped AWS node." />
        )}
        {!callee && peers.length === 0 && !aws && !outside && from.kind !== 'ENTRY' && <p className="xp-muted" style={{ margin: 0 }}>No operation-level details were recorded for this connection.</p>}
      </div>
    </section>
  );
};

/** The selected map node: what it is, its calls in and out, what a grouped node stands for, and a way in. */
const MapDetails: React.FC<{ o: XpApmOverview; node: XpApmMapNode; minutes: number; onOpen: (accountId: number, service: string) => void; onClose: () => void;
  onTrace: (r: XpApmTraceRow) => void; onAddHost?: (instanceId: string) => void }> = ({ o, node, minutes, onOpen, onClose, onTrace, onAddHost }) => {
  const ctx = useViewContext();
  const label = useMemo(() => new Map(o.nodes.map((n) => [n.id, n.label])), [o.nodes]);
  const into = o.edges.filter((e) => e.to === node.id);
  const out = o.edges.filter((e) => e.from === node.id);
  const svc = node.kind === 'SERVICE' ? o.services.find((s) => s.accountId === node.accountId && s.service === node.service) : undefined;
  const infraHref = node.kind === 'SERVICE' && node.service && node.accountId ? withParams(ctx.link(xamPulsePath('infrastructure'), { accountIds: [node.accountId] }), {
    view: 'layers', traffic: node.service, trafficAccount: node.accountId,
  }) : null;
  const what = node.note ? node.note : node.kind === 'ENTRY' ? 'Entry point (what sent the services requests with no traced service before them)'
    : node.kind === 'SERVICE' ? (node.system ? 'System process' : 'Service') : node.kind === 'DATABASE' ? 'Database (seen from the calls to it)'
    : node.kind === 'QUEUE' ? 'Queue (seen from the messages sent to it)'
    : namedAddresses(node).length ? 'Remote API (named from the DNS lookups on its callers\' hosts)' : 'Remote host (seen from the calls to it)';
  const host = hostOfNode(node);
  const membersAre = host ? [node.kind === 'ENTRY' ? 'Services on this host that sent requests' : 'Services on this host that answered', 'Service']
    : node.id.startsWith('aws:') ? ['AWS services called', 'Service'] : node.id.startsWith('ext-more:') ? ['Hosts', 'Host']
    : node.id.startsWith('in-more:') ? ['Callers', 'Caller'] : node.id.startsWith('in:') ? ['Sent from', 'Address'] : ['Reached at', 'Address'];
  const row = (e: typeof o.edges[number], other: string) => (
    <li key={`${e.from}>${e.to}`}>{label.get(other) ?? other}: {e.measured ? '' : '≈'}{formatPerMin(e.calls / minutes)}
      {e.errors ? <span data-status="critical"> · {((e.errors * 100) / Math.max(1, e.calls)).toFixed(1)}% failed</span> : null}
      {e.p95Ms != null ? <span className="xp-muted"> · p95 {formatMs(e.p95Ms)}</span> : null}</li>
  );
  return (
    <section className="xp-apm-sel" aria-label={`Selected: ${node.label}`}>
      <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        <strong>{node.label}</strong><span className="xp-muted">{what}</span>
        {svc && <span className="xp-muted">· {formatPerMin(svc.perMinute)} · <span data-status={errorHealth(svc.errorPct, svc.calls) === 'CRIT' ? 'critical' : undefined}>{svc.errorPct}% errors</span> · p95 {formatMs(svc.p95Ms)} · {tracedBy(svc)}</span>}
        <span className="xp-spacer" />
        {node.kind === 'SERVICE' && node.service && node.accountId && (
          <button type="button" className="xp-btn xp-btn--sm xp-btn--primary" onClick={() => onOpen(node.accountId!, node.service!)}>Open {node.service}</button>
        )}
        {infraHref && <Link className="xp-btn xp-btn--sm" to={infraHref}><Network size={13} aria-hidden="true" /> View network traffic</Link>}
        {host && onAddHost && <button type="button" className="xp-btn xp-btn--sm xp-btn--primary" onClick={() => onAddHost(host)}>Add to the view</button>}
        {host && node.accountId !== undefined && <Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulseHostPath(host, node.accountId))}>Open host</Link>}
        <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={onClose}>Clear selection</button>
      </div>
      <div className="xp-apm-sel__cols">
        {into.length > 0 && <div><h4>Application ingress · called by</h4><ul>{into.map((e) => row(e, e.from))}</ul></div>}
        {out.length > 0 && <div><h4>{node.kind === 'ENTRY' ? 'Sent requests to' : 'Application egress · calls'}</h4><ul>{out.map((e) => row(e, e.to))}</ul></div>}
        {node.accountId !== undefined && peersOf(node).length > 0 && <PeerCalls accountId={node.accountId} peers={peersOf(node).slice(0, 50)} onTrace={onTrace} />}
        {node.id.startsWith('aws:') && node.members && node.members.length > 0 && (
          <AwsMembers members={node.members} minutes={minutes} accountId={node.accountId} onTrace={onTrace} heading={membersAre[0]} />
        )}
        {!node.id.startsWith('aws:') && node.members && node.members.length > 0 && (
          <div className="xp-apm-sel__members">
            <h4>{membersAre[0]}</h4>
            <table className="xp-table xp-table--compact"><caption className="xp-sr">What this node stands for, busiest first</caption>
              <thead><tr><th scope="col">{membersAre[1]}</th><th scope="col" className="xp-num">Calls</th><th scope="col" className="xp-num">Failed</th><th scope="col" className="xp-num">p95</th></tr></thead>
              <tbody>{node.members.slice(0, 40).map((m) => (
                <tr key={m.label}><td>{m.label}</td><td className="xp-num">{formatPerMin(m.calls / minutes)}</td>
                  <td className="xp-num" data-status={m.errors ? 'critical' : undefined}>{m.errors ? formatCount(m.errors) : '—'}</td><td className="xp-num xp-mono">{formatMs(m.p95Ms)}</td></tr>
              ))}</tbody>
            </table>
            {node.members.length > 40 && <p className="xp-muted" style={{ fontSize: 12 }}>and {node.members.length - 40} more</p>}
          </div>
        )}
      </div>
    </section>
  );
};

/**
 * APM: the services that send traces, the map of who calls whom (and the databases, queues and remote hosts they use),
 * each service's endpoints, latency and errors, and every request as a trace across the services it touched.
 */
/**
 * Whether every server that reports also runs the application tracer, from the install document's reports. An empty or
 * thin map then says why: "8 of 8 servers run it", or which ones do not and the reason each gave.
 */
const TracingCoverageLine: React.FC<{ accountId: number | undefined }> = ({ accountId }) => {
  const ctx = useViewContext();
  const q = useInstanceCandidates(accountId);
  if (!q.data) return null;
  const c = tracingCoverage(q.data.items);
  if (c.servers === 0) return null;
  const setup = <Link to={ctx.link(`${xamPulsePath('setup')}?view=agents`)}>Setup, Agents</Link>;
  if (c.notTraced.length === 0 && c.unreported === 0) {
    return <p className="xp-status-line xp-apm-coverage" role="status">Application tracing runs on {c.traced === 1 ? 'the only server' : `all ${c.traced} servers`}.</p>;
  }
  const shown = c.notTraced.slice(0, 4);
  return (
    <div className="xp-banner xp-banner--warn xp-apm-coverage" role="status">
      <strong>Application tracing runs on {c.traced} of {c.servers} servers.</strong>{' '}
      {shown.map((n, k) => <span key={n.instanceId}>{k > 0 ? '; ' : ''}{n.name} ({n.instanceId}): {TRACING[n.state]?.label ?? n.state}{n.reason ? `, ${n.reason}` : ''}</span>)}
      {c.notTraced.length > shown.length && <span>; {c.notTraced.length - shown.length} more</span>}
      {c.unreported > 0 && <span>{c.notTraced.length ? '. ' : ''}{c.unreported} not reported yet (their install document reports within 30 minutes of a stack update)</span>}
      . See {setup}.
    </div>
  );
};

const ApmTab: React.FC = () => {
  const ctx = useViewContext();
  const p = useApmParams();
  const traced = useApmHosts(ctx.effectiveAccountIds, ctx.from, ctx.to);
  // A server from before the host filter has no host list (404) and would ignore the hosts: then the page shows every
  // host, and says so, rather than numbers it did not narrow.
  const canNarrow = !(traced.error && traced.error.status === 404);
  const picked = canNarrow ? p.hosts : NO_HOSTS;
  const overview = useApmServices(ctx.effectiveAccountIds, ctx.from, ctx.to, picked);
  const hostNames = useHostNames(ctx.effectiveAccountIds);
  const trace = useApmTrace(p.traceAccount, p.trace, p.at);
  const [focus, setFocus] = useState<string | null>(null);
  const [edgeFocus, setEdgeFocus] = useState<string | null>(null);
  // The host filter: every host that sent spans in the range, by name; the page shows those picked (none: every host).
  const tracedHosts = useMemo(() => traced.data ?? [], [traced.data]);
  const names = useMemo(() => hostNames.data ?? {}, [hostNames.data]);
  const hostDimension = useMemo(() => apmHostDimension(tracedHosts, picked, names), [tracedHosts, picked, names]);
  const hostFilters = useMemo((): FilterState => (picked.length ? { host: { mode: 'include', values: [...picked] } } : {}), [picked]);
  const setHosts = (list: readonly string[]) => { setFocus(null); setEdgeFocus(null); p.set({ hosts: list.length ? list.join(',') : null }); };
  const addHost = (instanceId: string) => setHosts([...picked, instanceId]);
  const narrowedTo = hostsLine(picked, tracedHosts, names);
  // A service opened on one host (a link from the network view) is read on that host; anything else on the hosts picked.
  const viewHosts = useMemo(() => (p.service && p.host ? [p.host] : picked), [p.service, p.host, picked]);
  const [showSystem, setShowSystem] = useState(false);
  const minutes = Math.max(1, (ctx.toMs - ctx.fromMs) / 60_000);
  const visible = useMemo(() => (overview.data ? visibleMap(overview.data, showSystem) : undefined), [overview.data, showSystem]);
  const counts = overview.data ? mapServiceCounts(overview.data) : { nonSystem: 0, receivingRequests: 0, outgoingOnly: 0, system: 0 };
  const systemCount = counts.system;
  const selected = visible?.nodes.find((n) => n.id === focus);
  const selectedEdge = visible?.edges.find((e) => mapEdgeKey(e) === edgeFocus);
  const pageSub = counts.nonSystem
    ? `${counts.nonSystem} non-system service${counts.nonSystem === 1 ? '' : 's'} sent spans in this range: ${counts.receivingRequests} received requests${counts.outgoingOnly ? ` and ${counts.outgoingOnly} only made outgoing calls` : ''}.${systemCount ? ` ${systemCount} system process${systemCount === 1 ? '' : 'es'} ${showSystem ? 'also shown' : 'hidden'}.` : ''} Select a service or connection for details.`
    : 'Requests followed through your services: endpoints, latency, errors, and what each request called.';
  // The XamOps top bar would title-case the URL's last segment ("Apm").
  const topbar = useOptionalTopbarDispatch();
  useEffect(() => {
    if (!topbar) return undefined;
    topbar.setTitle('APM');
    return () => topbar.setTitle(null);
  }, [topbar]);
  const openTrace = (r: XpApmTraceRow) => p.set({ trace: r.traceId, traceAccount: r.accountId, at: r.ts });
  const noOp = { op: null, opKind: null, opHeld: null, opDb: null, opPeer: null };
  const openService = (accountId: number, service: string) => p.set({ service, serviceAccount: accountId, host: null, ...noOp });
  const multiAccount = ctx.effectiveAccountIds.length > 1;

  return (
    <ApmHosts.Provider value={viewHosts}>
      {p.service && p.serviceAccount
        ? <ServiceView accountId={p.serviceAccount} service={p.service} onBack={() => p.set({ service: null, serviceAccount: null, host: null, ...noOp })} onTrace={openTrace}
            op={p.op} traceOpen={!!(p.trace && p.traceAccount)}
            onOp={(o) => p.set(o ? { op: o.name, opKind: o.kind, opHeld: o.held || null, opDb: o.dbSystem || null, opPeer: o.peer || null } : noOp)} />
        : (
          <div className="xp-apm">
            <PageHead sub={pageSub} />
            {!canNarrow && p.hosts.length > 0 && (
              <p className="xp-status-line" role="status">This server cannot narrow APM to some hosts yet, so every host is shown. It can once XamPulse is updated.</p>
            )}
            {canNarrow && (tracedHosts.length > 1 || picked.length > 0) && (
              <div className="xp-apm-toolbar">
                <AddFilter dimensions={[hostDimension]} filters={hostFilters} onChange={(next) => setHosts(next.host?.values ?? [])}
                  disabled={!traced.data && !picked.length} emptyText="No host sent traces in this range" />
                {narrowedTo && (
                  <p className="xp-status-line" role="status">
                    {narrowedTo} Calls to and from services on other hosts are drawn as those hosts.
                  </p>
                )}
              </div>
            )}
            {!multiAccount && <TracingCoverageLine accountId={ctx.effectiveAccountIds[0]} />}
            {overview.isLoading && <SkeletonBlock height={320} label="Loading services" />}
            {overview.error && <ErrorState error={overview.error} onRetry={() => { void overview.refetch(); }} />}
            {overview.data && overview.data.services.length === 0 && (picked.length
              ? <Card><EmptyState title={`No traces from ${picked.length === 1 ? 'this host' : 'these hosts'} in this range`}
                  body="Pick other hosts or widen the time range. A host sends traces once its apps take requests and the tracer runs there (see Setup, Agents)."
                  action={<button type="button" className="xp-btn" onClick={() => setHosts([])}>Show every host</button>} /></Card>
              : <Card><EmptyState title="No traces in this range" body={<TraceSetupHelp />}
                  action={<Link className="xp-btn" to={ctx.link(xamPulsePath('setup'))}>Open Setup</Link>} /></Card>
            )}
            {overview.data && visible && overview.data.services.length > 0 && (
              <>
                <Card title={<span className="xp-row" style={{ gap: 6 }}><Network size={14} aria-hidden="true" /> Service map</span>}
                  actions={systemCount > 0 && (
                    <button type="button" className="xp-btn xp-btn--sm" aria-pressed={showSystem} onClick={() => { setShowSystem((v) => !v); setFocus(null); setEdgeFocus(null); }}
                      title="Host daemons and agents (dockerd, the SSM agent, XamPulse's own collector...) that an eBPF tracer traces along with your apps">
                      {showSystem ? 'Hide' : 'Show'} system processes ({systemCount})
                    </button>
                  )}>
                  <ServiceFlowMap overview={visible} minutes={minutes} focus={focus} edgeFocus={edgeFocus}
                    onSelect={(n) => { setEdgeFocus(null); setFocus(n.id === focus ? null : n.id); }}
                    onSelectEdge={(e) => { setFocus(null); const key = mapEdgeKey(e); setEdgeFocus(key === edgeFocus ? null : key); }} />
                  {selected
                    ? <MapDetails o={visible} node={selected} minutes={minutes} onOpen={openService} onClose={() => setFocus(null)} onTrace={openTrace} onAddHost={addHost} />
                    : selectedEdge
                      ? <EdgeDetails o={visible} edge={selectedEdge} minutes={minutes} onClose={() => setEdgeFocus(null)} onTrace={openTrace} onOpen={openService} onAddHost={addHost} />
                      : <p className="xp-muted" style={{ margin: '10px 0 0', fontSize: 12 }}>
                          {isLoopbackKey(focus)
                            ? 'Loopback: calls to 127.0.0.1, which stay on the caller\'s own host. These calls were not linked to a traced service, so the map shows the port, not a guess at what listens there. Select a port for its calls. '
                            : 'Select a card for its calls in and out, or a line for the endpoints and operations seen on it. '}
                          Left to right: entry points (what sent the services requests with no traced service before them, named from the account&apos;s AWS network where it can be), services, databases and queues, and egress (everything else they call, drawn from the calls to it). AWS APIs are one card, and the quietest hosts and callers are folded into one. {overview.data.notes.join(' ')}
                        </p>}
                </Card>
                <Card title="Services receiving requests">
                  {visible.services.length
                    ? <ServiceTable services={visible.services} multiAccount={multiAccount} onOpen={(s) => openService(s.accountId, s.service)} />
                    : <p className="xp-muted" style={{ margin: 0 }}>Only system processes sent traces in this range.</p>}
                </Card>
              </>
            )}
          </div>
        )}
      {p.trace && p.traceAccount && (
        <Drawer title={<strong>Trace</strong>} label="Trace" onClose={() => p.set({ trace: null, traceAccount: null, at: null })}>
          {trace.isLoading && <SkeletonBlock height={300} label="Loading the trace" />}
          {trace.error && (trace.error.status === 404
            ? <EmptyState title="Trace not found" body="It may be older than the account's retention, or its spans have not arrived yet." />
            : <ErrorState error={trace.error} onRetry={() => { void trace.refetch(); }} />)}
          {trace.data && <TraceView trace={trace.data} />}
        </Drawer>
      )}
    </ApmHosts.Provider>
  );
};

export default ApmTab;
