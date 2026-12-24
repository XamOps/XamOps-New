import React, { useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { ChevronDown, ChevronRight } from 'lucide-react';
import { isXpDemo, xampulseApi } from '../../../api/xampulseApi';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { useApmOperation, useHostNames, useLogPatterns, useLogSearch } from '../../../hooks/xampulse/useXamPulseQueries';
import { Drawer, EmptyState, ErrorState, KpiTile, SeverityBadge, SkeletonBlock, TonePill } from '../ui/ui';
import { TimeSeriesChart, type ChartSeries } from '../charts/TimeSeriesChart';
import { VirtualLogList, logListHeight } from '../tables/VirtualLogList';
import { templateToQuery } from '../logs/PatternList';
import { LogMessage } from '../logs/LogMessage';
import { ErrorRate, TraceTable } from './ApmParts';
import { xamPulseHostPath } from '../../../constants/xampulseTabs';
import { around, errorHealth, formatMs, formatPerMin } from '../../../utils/xampulse/apm';
import { formatAgo, formatClock, formatCount } from '../../../utils/xampulse/format';
import { quoteIfNeeded } from '../../../utils/xampulse/filterDsl';
import {
  STILL_FAILING_MS, callerLabel, destinationText, failureState, isCallOut, logTraceIds, operationKindLabel, operationSummary, placesLogQuery, shortType,
  traceLogQuery, whereText,
} from '../../../utils/xampulse/apmOperation';
import type {
  XpApmErrorGroup, XpApmOperation, XpApmOperationDetail, XpApmOperationKey, XpApmTraceRow, XpLogPattern, XpLogRow, XpScope,
} from '../../../types/xampulse';

export { operationKeyOf } from '../../../utils/xampulse/apmOperation';

/** Patterns listed per log group; the rest are one click away in Logs. */
const PATTERNS_SHOWN = 6;
const TWO_MIN = 2 * 60_000;

/** An example a failure group or a log line points at, as the trace drawer opens it. */
const traceOf = (accountId: number, service: string, name: string, traceId: string, ts: string, failed: boolean): XpApmTraceRow => (
  { accountId, traceId, spanId: '', ts, service, name, durationMs: 0, status: failed ? 'ERROR' : 'UNSET' });

/** The lines around one log line, the line itself marked; and the request it was written in when it carries a trace id. */
const LineContext: React.FC<{ row: XpLogRow; service: string; onTrace: (r: XpApmTraceRow) => void }> = ({ row, service, onTrace }) => {
  const ctx = useViewContext();
  const q = useQuery({ queryKey: ['xp', isXpDemo() ? 'demo' : 'live', 'logctx', row.accountId, row.id, 5], queryFn: () => xampulseApi.logContext(row.accountId, row.id, 5, 5), retry: false });
  const lines = q.data ? [...q.data.before, q.data.anchor, ...q.data.after] : [];
  return (
    <div className="xp-apm-op__context" aria-label="Around the selected line">
      {q.isLoading && <SkeletonBlock height={90} label="Loading the lines around it" />}
      {q.error && <ErrorState error={q.error} compact onRetry={() => { void q.refetch(); }} />}
      {q.data && (
        <div className="xp-code" style={{ maxHeight: 220 }}>
          {lines.map((r) => (
            <div key={r.id} data-anchor={r.id === row.id ? 'true' : undefined}><span className="xp-muted">{formatClock(r.ts, true)}</span> <span className={`xp-sev--${r.severity}`}>{r.severity}</span> <LogMessage row={r} /></div>
          ))}
        </div>
      )}
      <div className="xp-row" style={{ gap: 8, marginTop: 6 }}>
        {row.traceId && /^[0-9a-f]{32}$/.test(row.traceId) && (
          <button type="button" className="xp-btn xp-btn--sm" onClick={() => onTrace(traceOf(row.accountId, service, 'Request', row.traceId!, row.ts, false))}>Open its request</button>
        )}
        <Link className="xp-btn xp-btn--sm" to={ctx.link('/xampulse/logs', { q: `instance:${quoteIfNeeded(row.instanceId)}`, ...around(row.ts, TWO_MIN, TWO_MIN) })}>
          This host&apos;s logs then
        </Link>
      </div>
    </div>
  );
};

/** One log pattern: its severity, template and count (and change, where it means something), its lines on demand. */
const PatternRow: React.FC<{ p: XpLogPattern; scope: XpScope; query: string; showChange: boolean; service: string; onTrace: (r: XpApmTraceRow) => void }> = ({ p, scope, query, showChange, service, onTrace }) => {
  const ctx = useViewContext();
  const [open, setOpen] = useState(false);
  const [selected, setSelected] = useState<XpLogRow | null>(null);
  const lineQuery = `${query} ${templateToQuery(p.template)}`.trim();
  const change = !showChange ? null : p.isNew ? 'new in this range' : p.deltaPct != null && p.deltaPct !== 0 ? `${p.deltaPct > 0 ? '+' : '−'}${Math.abs(p.deltaPct)}% vs the period before` : null;
  return (
    <li className="xp-apm-op__item">
      <span className="xp-row" style={{ gap: 8 }}><SeverityBadge severity={p.severity} /><span className="xp-apm-op__meta">{formatCount(p.count)} line{p.count === 1 ? '' : 's'}{change ? ` · ${change}` : ''}</span></span>
      <code className="xp-apm-op__tpl" title={p.template}>{p.template.length > 220 ? `${p.template.slice(0, 219)}…` : p.template}</code>
      <span className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        <button type="button" className="xp-btn xp-btn--sm" aria-expanded={open} onClick={() => { setOpen(!open); setSelected(null); }}>
          {open ? <ChevronDown size={13} aria-hidden="true" /> : <ChevronRight size={13} aria-hidden="true" />} {open ? 'Hide lines' : 'Show lines'}
        </button>
        <Link className="xp-btn xp-btn--sm" to={ctx.link('/xampulse/logs', { q: lineQuery })}>Open in Logs</Link>
      </span>
      {open && <PatternLines scope={scope} query={lineQuery} selectedId={selected?.id} onSelect={(r) => setSelected(selected?.id === r.id ? null : r)} />}
      {open && selected && <LineContext row={selected} service={service} onTrace={onTrace} />}
    </li>
  );
};

const PatternLines: React.FC<{ scope: XpScope; query: string; selectedId?: string; onSelect: (r: XpLogRow) => void }> = ({ scope, query, selectedId, onSelect }) => {
  const search = useLogSearch(scope, query, true);
  const hostNames = useHostNames(scope.accountIds);
  const rows = useMemo(() => (search.data?.pages ?? []).flatMap((pg) => pg.rows), [search.data]);
  if (search.isLoading) return <SkeletonBlock height={120} label="Loading its lines" />;
  if (search.error) return <ErrorState error={search.error} compact onRetry={() => { void search.refetch(); }} />;
  return (
    <VirtualLogList rows={rows} selectedId={selectedId} onSelect={onSelect} hostNames={hostNames.data} height={logListHeight(rows.length, false, 240)} label="Lines of this pattern"
      emptyText="No lines of this pattern in the range." onNearEnd={() => { if (search.hasNextPage && !search.isFetchingNextPage) void search.fetchNextPage(); }} />
  );
};

/** A group of related log lines, as patterns (the Logs page's grouping), with what the group is and is not. */
const LogGroup: React.FC<{ title: string; note: React.ReactNode; scope: XpScope; query: string; empty: React.ReactNode; showChange: boolean; service: string;
  onTrace: (r: XpApmTraceRow) => void }> = ({ title, note, scope, query, empty, showChange, service, onTrace }) => {
  const ctx = useViewContext();
  const patterns = useLogPatterns(scope, query, !!query);
  const list = patterns.data?.patterns ?? [];
  return (
    <div className="xp-apm-op__group">
      <h4>{title}</h4>
      <p className="xp-apm-op__note">{note}</p>
      {!query ? <p className="xp-muted" style={{ margin: 0 }}>{empty}</p>
        : patterns.isLoading ? <SkeletonBlock height={80} label={`Loading ${title.toLowerCase()}`} />
          : patterns.error ? <ErrorState error={patterns.error} compact onRetry={() => { void patterns.refetch(); }} />
            : list.length === 0 ? <p className="xp-muted" style={{ margin: 0 }}>{empty}</p> : (
              <>
                <ul className="xp-apm-op__list" aria-label={title}>
                  {list.slice(0, PATTERNS_SHOWN).map((p) => <PatternRow key={p.patternId} p={p} scope={scope} query={query} showChange={showChange} service={service} onTrace={onTrace} />)}
                </ul>
                <p className="xp-apm-op__note" style={{ marginTop: 6 }}>
                  {list.length > PATTERNS_SHOWN ? `${list.length - PATTERNS_SHOWN} more pattern${list.length - PATTERNS_SHOWN === 1 ? '' : 's'}. ` : ''}
                  <Link to={ctx.link('/xampulse/logs', { q: query })}>Open all of them in Logs</Link>
                </p>
              </>
            )}
    </div>
  );
};

/** One kind of failure: what it says, how many and where, whether it still happens, and its requests and logs. */
const ErrorGroupItem: React.FC<{ g: XpApmErrorGroup; d: XpApmOperationDetail; toMs: number; onTrace: (r: XpApmTraceRow) => void }> = ({ g, d, toMs, onTrace }) => {
  const ctx = useViewContext();
  const [open, setOpen] = useState(false);
  const state = failureState(g, toMs);
  const share = d.summary.errors ? Math.min(100, Math.round((g.count * 100) / d.summary.errors)) : 0;
  // The trace list carries the type and status, not the message: matched on those two.
  const requests = d.failed.filter((r) => (r.exceptionType ?? '') === (g.exceptionType ?? '') && (r.httpStatus ?? 0) === (g.httpStatus ?? 0));
  const logPlace = g.containerName ? `container:${quoteIfNeeded(g.containerName)}` : g.instanceId ? `instance:${quoteIfNeeded(g.instanceId)}` : '';
  const type = shortType(g.exceptionType);
  const unit = isCallOut(d.kind) ? 'calls' : 'requests';
  return (
    <li className="xp-apm-op__item">
      <span className="xp-row" style={{ gap: 6, flexWrap: 'wrap' }}>
        {g.httpStatus != null && <TonePill tone="crit">{g.httpStatus}</TonePill>}
        {type && <span title={g.exceptionType}><TonePill tone="crit">{type}</TonePill></span>}
        <span title={`Seen in the last ${STILL_FAILING_MS / 60_000} minutes of the range counts as still failing`}>
          <TonePill tone={state.still ? 'warn' : 'nodata'}>{state.still ? 'Still failing' : g.lastSeen ? `Stopped ${formatAgo(g.lastSeen, toMs)}` : 'Last time unknown'}</TonePill>
        </span>
      </span>
      {g.message
        ? <code className="xp-apm-op__tpl" title={g.sample ?? g.message}>{g.message}</code>
        : <span className="xp-muted">No error message was recorded{g.httpStatus ? `; the response was ${g.httpStatus}` : ''}.</span>}
      {g.sample && g.sample !== g.message && <span className="xp-apm-op__note">Latest: {g.sample}</span>}
      <span className="xp-apm-op__meta">
        {[`${formatCount(g.count)} failure${g.count === 1 ? '' : 's'} (${share}% of failures)`, whereText(g),
          g.firstSeen ? `first ${formatAgo(g.firstSeen, toMs)}` : null, g.lastSeen ? `last ${formatAgo(g.lastSeen, toMs)}` : null].filter(Boolean).join(' · ')}
      </span>
      <span className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        {g.exampleTraceId && g.exampleAt && (
          <button type="button" className="xp-btn xp-btn--sm" onClick={() => onTrace(traceOf(d.accountId, d.service, d.name, g.exampleTraceId!, g.exampleAt!, true))}>The latest one</button>
        )}
        {requests.length > 0 && (
          <button type="button" className="xp-btn xp-btn--sm" aria-expanded={open} onClick={() => setOpen(!open)}>
            {open ? <ChevronDown size={13} aria-hidden="true" /> : <ChevronRight size={13} aria-hidden="true" />} {open ? 'Hide' : 'Show'} its recent {unit} ({requests.length})
          </button>
        )}
        {logPlace && g.lastSeen && (
          <Link className="xp-btn xp-btn--sm" to={ctx.link('/xampulse/logs', { q: `${logPlace} severity:>=warn`, ...around(g.lastSeen, TWO_MIN, TWO_MIN) })}
            title="Warnings and errors where most of these failed, from 2 minutes before the latest one to 2 minutes after">Logs then</Link>
        )}
      </span>
      {open && <TraceTable rows={requests} label={`Recent failed ${unit} of this kind (same exception type and status)`} onOpen={onTrace} empty=""
        what={isCallOut(d.kind) ? 'Call' : undefined} />}
    </li>
  );
};

const Section: React.FC<{ title: string; children: React.ReactNode }> = ({ title, children }) => (
  <section className="xp-apm-op__section" aria-label={title}><h3>{title}</h3>{children}</section>
);

/** What a call out sent, from its latest span: the SQL or the request path, the database and the messaging system. */
const CallSent: React.FC<{ d: XpApmOperationDetail }> = ({ d }) => {
  const c = d.call;
  const facts: [string, string][] = [
    ...(d.dbSystem ? [['Database system', d.dbSystem] as [string, string]] : []),
    ...(c?.dbName ? [['Database', c.dbName] as [string, string]] : []),
    ...(c?.messagingSystem ? [['Messaging system', c.messagingSystem] as [string, string]] : []),
    ...(d.peer ? [['Address', d.peer] as [string, string]] : []),
  ];
  if (!c?.statement && !c?.path && !facts.length) {
    return <p className="xp-muted" style={{ margin: 0 }}>The tracer recorded no statement, path or destination for this call.</p>;
  }
  return (
    <>
      {c?.statement && <><span className="xp-apm-op__meta">Latest statement, as the tracer recorded it</span><pre className="xp-code xp-apm-op__sql">{c.statement}</pre></>}
      {c?.path && <><span className="xp-apm-op__meta">Latest request path (no query string)</span><code className="xp-apm-op__tpl">{c.path}</code></>}
      {facts.length > 0 && (
        <dl className="xp-dl">{facts.map(([k, v]) => <React.Fragment key={k}><dt>{k}</dt><dd>{v}</dd></React.Fragment>)}</dl>
      )}
    </>
  );
};

/** The endpoints and jobs of the service a call out was made in, busiest first; each opens its own drawer. */
const Callers: React.FC<{ d: XpApmOperationDetail; onOpenEndpoint?: (op: XpApmOperationKey) => void }> = ({ d, onOpenEndpoint }) => {
  const callers = d.callers ?? [];
  const total = callers.reduce((n, c) => n + c.calls, 0);
  const sample = d.callersSample ?? 1;
  if (!callers.length) return <p className="xp-muted" style={{ margin: 0 }}>Its spans are no longer kept, so the requests it was made in cannot be read.</p>;
  return (
    <>
      <div className="xp-table-wrap"><table className="xp-table">
        <caption className="xp-sr">Endpoints and jobs this call was made in, most calls first</caption>
        <thead><tr><th scope="col">Endpoint or job</th><th scope="col" className="xp-num">Calls</th><th scope="col" className="xp-num">Errors</th>
          <th scope="col" className="xp-num" title="This call's own p95 when made from there">p95 of the call</th></tr></thead>
        <tbody>{callers.map((c) => (
          <tr key={`${c.kind ?? ''}:${c.name ?? ''}:${c.held}`}>
            <td>{c.name && c.kind && onOpenEndpoint
              ? <button type="button" className="xp-linkbtn" onClick={() => onOpenEndpoint({ kind: c.kind!, name: c.name!, held: c.held })}>{c.name}</button>
              : <span className={c.name ? undefined : 'xp-muted'} title={c.name ? undefined : 'Made with no request or job of this service around it in the same trace, such as a scheduled task an eBPF tracer sees on its own'}>{callerLabel(c)}</span>}</td>
            <td className="xp-num">{formatCount(c.calls)}<span className="xp-muted" style={{ display: 'block', fontSize: 11 }}>{total ? Math.round((c.calls * 100) / total) : 0}%</span></td>
            <td className="xp-num"><ErrorRate errors={c.errors} calls={c.calls} /></td>
            <td className="xp-num xp-mono">{formatMs(c.p95Ms)}</td>
          </tr>
        ))}</tbody>
      </table></div>
      <p className="xp-apm-op__note" style={{ marginTop: 6 }}>
        Each call is matched to the latest request or job of {d.service} that started before it in the same trace.
        {sample > 1 ? ` Counted from one trace in ${sample} for this range, then scaled up: narrow the range for exact numbers.` : ''}
      </p>
    </>
  );
};

const Body: React.FC<{ d: XpApmOperationDetail; compare?: { label: string; before?: XpApmOperation }; onTrace: (r: XpApmTraceRow) => void;
  hosts: readonly string[]; onOpenEndpoint?: (op: XpApmOperationKey) => void }> = ({ d, compare, onTrace, hosts, onOpenEndpoint }) => {
  const ctx = useViewContext();
  const [list, setList] = useState<'slowest' | 'failed'>(d.failed.length ? 'failed' : 'slowest');
  const s = d.summary;
  const out = isCallOut(d.kind);
  const what = out ? 'call' : 'endpoint';
  const unknown = d.call?.noResponse ?? 0;
  const toMs = Date.parse(d.to);
  const minutes = Math.max(1, (toMs - Date.parse(d.from)) / 60_000);
  const scope: XpScope = useMemo(() => ({ accountIds: [d.accountId], from: d.from, to: d.to, ...(hosts.length ? { resource: { instanceIds: [...hosts] } } : {}) }),
    [d.accountId, d.from, d.to, hosts]);
  const series = useMemo(() => {
    const req: ChartSeries[] = [
      { key: 'req', name: isCallOut(d.kind) ? 'Calls per minute' : 'Requests per minute', points: d.series.map((p) => [p.t, p.perMinute]) },
      { key: 'err', name: 'Errors per minute', points: d.series.map((p) => [p.t, p.errorsPerMinute]), color: 'var(--xp-crit, #dc2626)' },
    ];
    const lat: ChartSeries[] = [
      { key: 'p50', name: 'p50', points: d.series.map((p) => [p.t, p.p50Ms ?? null]) },
      { key: 'p95', name: 'p95', points: d.series.map((p) => [p.t, p.p95Ms ?? null]) },
      { key: 'p99', name: 'p99', points: d.series.map((p) => [p.t, p.p99Ms ?? null]), dashed: true },
    ];
    return { req, lat };
  }, [d.series, d.kind]);
  const traceIds = logTraceIds(d);
  const where = placesLogQuery(d.places);
  const top = d.places[0];
  const concentrated = d.places.length > 1 && top && top.errors > 0 && top.errors * 2 >= s.errors;
  const health = errorHealth(s.errorPct, s.calls);
  const ranOn = new Set(d.places.map((p) => p.instanceId)).size;
  return (
    <>
      <p className="xp-apm-op__lead" role="status">{operationSummary(d, toMs, compare)}</p>
      {s.held && (
        <p className="xp-apm-op__note" style={{ margin: 0 }}>
          {s.fromItself
            ? 'The service called this itself over loopback (127.0.0.1), such as its own health check, so it is left out of the service\'s requests and response times.'
            : 'Held open by design (SockJS polling or streaming, a WebSocket): its duration is how long the connection stayed open, so it is left out of the service\'s response times and slowest requests.'}
        </p>
      )}
      {unknown > 0 && (
        <p className="xp-apm-op__note" style={{ margin: 0 }}>
          <em>No response seen</em> ({formatCount(unknown)}): the call went out, but the tracer could not read the answer (eBPF tracing cannot read some
          HTTPS, such as HTTP/2), so the outcome is unknown and they are not counted as failed. The caller&apos;s logs at that time say what happened.
        </p>
      )}
      <div className="xp-grid xp-grid--kpi">
        <KpiTile label={out ? 'Calls' : 'Requests'} value={formatPerMin(s.calls / minutes)} hint={`${formatCount(s.calls)} in the range`} />
        <KpiTile label="Errors" value={<ErrorRate errors={s.errors} calls={s.calls} />} hint={`${formatCount(s.errors)} failed`}
          tone={health === 'CRIT' ? 'red' : health === 'WARN' ? 'amber' : 'green'} />
        <KpiTile label="p95 latency" value={formatMs(s.p95Ms)} hint={`p50 ${formatMs(s.p50Ms)} · p99 ${formatMs(s.p99Ms)}`} />
        <KpiTile label="Slowest" value={formatMs(s.maxMs)} hint={`on ${ranOn} host${ranOn === 1 ? '' : 's'}`} />
      </div>
      <div className="xp-apm-op__charts">
        <TimeSeriesChart showLegend series={series.req} height={140} format={(v) => `${v.toFixed(v < 10 ? 1 : 0)}/min`}
          ariaLabel={`${out ? 'Calls' : 'Requests'} and errors per minute of this ${what}`} fromMs={ctx.fromMs} toMs={ctx.toMs} />
        <TimeSeriesChart showLegend series={series.lat} height={140} format={(v) => formatMs(v)} ariaLabel={`Latency p50, p95 and p99 of this ${what}`} fromMs={ctx.fromMs} toMs={ctx.toMs} />
      </div>

      {out && <Section title="What it sent"><CallSent d={d} /></Section>}
      {out && <Section title="Which endpoints make this call"><Callers d={d} onOpenEndpoint={onOpenEndpoint} /></Section>}

      {s.errors > 0 && (
        <Section title="What the errors are">
          {d.errors.length ? (
            <ul className="xp-apm-op__list" aria-label="Failures, grouped by what they say">
              {d.errors.map((g) => <ErrorGroupItem key={`${g.exceptionType ?? ''}|${g.message ?? ''}|${g.httpStatus ?? 0}`} g={g} d={d} toMs={toMs} onTrace={onTrace} />)}
            </ul>
          ) : (
            <p className="xp-muted" style={{ margin: 0 }}>The failures were counted, but their spans are no longer kept (past the account&apos;s trace retention), so what they said cannot be read.</p>
          )}
          <p className="xp-apm-op__note" style={{ marginTop: 6 }}>Grouped by exception type, message and HTTP status; numbers and ids in the message are shown as #.</p>
        </Section>
      )}

      <Section title="Related logs">
        <LogGroup title={out ? 'Logged by the requests that made these calls' : 'Logged by these requests'} scope={scope} query={traceLogQuery(traceIds)}
          showChange={false} service={d.service} onTrace={onTrace}
          note={out
            ? `Lines that carry the trace id of the request around one of the ${traceIds.length} example call${traceIds.length === 1 ? '' : 's'} below: written while handling it, in any service.`
            : `Lines that carry the trace id of one of the ${traceIds.length} example request${traceIds.length === 1 ? '' : 's'} below. These are exactly about this endpoint.`}
          empty={traceIds.length
            ? 'None of these requests\' trace ids appear in the logs. The app has to write the trace id into its log lines for this to find them; the OpenTelemetry agent does, an eBPF tracer cannot.'
            : 'No example requests to look up.'} />
        <LogGroup title={`Warnings and errors from ${where ? (where.by === 'container' ? `the container${where.values.length === 1 ? '' : 's'} it ran in` : `the host${where.values.length === 1 ? '' : 's'} it ran on`) : 'where it ran'}`}
          scope={scope} query={where?.query ?? ''} showChange service={d.service} onTrace={onTrace}
          note={where
            ? <>Everything logged at WARN or above by {where.values.join(', ')} in this range. {where.by === 'container' ? 'These containers' : 'These hosts'} also serve other requests, so not every line is about this {what}; &ldquo;new&rdquo; marks a pattern that did not appear in the period before.</>
            : 'Where it ran is not known.'}
          empty="No warnings or errors there in this range." />
      </Section>

      <Section title={out ? 'Where it was called from' : 'Where it ran'}>
        <div className="xp-table-wrap"><table className="xp-table">
          <caption className="xp-sr">{out ? 'Hosts and containers this call was made from' : 'Hosts and containers this endpoint ran on'}, most failures first</caption>
          <thead><tr><th scope="col">Host</th><th scope="col">Container</th><th scope="col" className="xp-num">{out ? 'Calls' : 'Requests'}</th><th scope="col" className="xp-num">Errors</th><th scope="col" className="xp-num">p95</th></tr></thead>
          <tbody>{d.places.map((p, i) => (
            <tr key={`${p.instanceId}:${p.containerId ?? ''}`}>
              <td className="xp-mono"><Link to={ctx.link(xamPulseHostPath(p.instanceId, d.accountId))}>{p.instanceId}</Link>
                {i === 0 && concentrated && <> <span title={`Half or more of this ${what}'s failures were here`}><TonePill tone="warn">most failures</TonePill></span></>}</td>
              <td className="xp-mono xp-muted">{p.containerName ?? p.containerId?.slice(0, 12) ?? '—'}</td>
              <td className="xp-num">{formatCount(p.calls)}</td>
              <td className="xp-num"><ErrorRate errors={p.errors} calls={p.calls} /><span className="xp-muted" style={{ display: 'block', fontSize: 11 }}>{formatCount(p.errors)}</span></td>
              <td className="xp-num xp-mono">{formatMs(p.p95Ms)}</td>
            </tr>
          ))}</tbody>
        </table></div>
        {!d.places.length && <p className="xp-muted" style={{ margin: 0 }}>Its spans are no longer kept, so where it ran cannot be read.</p>}
      </Section>

      <Section title={out ? 'Example calls' : 'Example requests'}>
        <div className="xp-seg" role="group" aria-label={out ? 'Which example calls' : 'Which example requests'} style={{ alignSelf: 'flex-start' }}>
          <button type="button" aria-pressed={list === 'failed'} onClick={() => setList('failed')}>Latest failed</button>
          <button type="button" aria-pressed={list === 'slowest'} onClick={() => setList('slowest')}>Slowest</button>
        </div>
        {out
          ? list === 'failed'
            ? <TraceTable rows={d.failed} what="Call" label="Latest failed calls; each opens the request it was made in" onOpen={onTrace} empty="No failed calls in this range." />
            : <TraceTable rows={d.slowest} what="Call" label="Slowest calls; each opens the request it was made in" onOpen={onTrace} empty="No calls in this range." />
          : list === 'failed'
            ? <TraceTable rows={d.failed} label="Latest failed requests of this endpoint" onOpen={onTrace} empty="No failed requests in this range." />
            : <TraceTable rows={d.slowest} label="Slowest requests of this endpoint" onOpen={onTrace}
                empty={s.held ? 'Held-open requests are slow by design, so they are not listed as slowest.' : 'No requests in this range.'} />}
      </Section>
    </>
  );
};

/**
 * One endpoint or job of a service, or one of its calls out, in a drawer: what failed and why (failures grouped as the
 * Logs page groups lines), its numbers and trend, the logs related to it, where it ran and examples. A call out also
 * says what it sent and which endpoints make it (each opens its own drawer). Opening a request shows its trace.
 */
const NO_HOSTS: readonly string[] = [];

export const OperationDrawer: React.FC<{
  accountId: number; service: string; op: XpApmOperationKey;
  /** The hosts the page is narrowed to (none: every host the service ran on). */
  hosts?: readonly string[];
  /** Where a call out went, as its row shows it (with the name it was looked up as); else from its key. */
  destination?: string;
  /** The same window earlier, and this endpoint's numbers then (none when it had no requests). */
  compare?: { label: string; before?: XpApmOperation };
  onClose: () => void; onTrace: (r: XpApmTraceRow) => void;
  /** Opens one of the service's endpoints in this drawer instead (from a call out's list of where it was made). */
  onOpenEndpoint?: (op: XpApmOperationKey) => void;
}> = ({ accountId, service, hosts = NO_HOSTS, op, destination, compare, onClose, onTrace, onOpenEndpoint }) => {
  const ctx = useViewContext();
  const q = useApmOperation(accountId, service, op, ctx.from, ctx.to, hosts);
  const out = isCallOut(op.kind);
  const to = destination ?? destinationText(op.dbSystem, op.peer);
  const kind = operationKindLabel(op.kind);
  const title = (
    <div>
      <span className="xp-eyebrow">{out ? `${kind} out of ${service}` : `${kind} of ${service}`}{hosts.length === 1 ? ` on ${hosts[0]}` : hosts.length > 1 ? ` on ${hosts.length} hosts` : ''}</span>
      <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
        <strong className="xp-mono xp-apm-op__name">{op.name}</strong>
        {out && <span className="xp-muted">to {to}</span>}
        {op.held === 1 && <TonePill tone="info">held open</TonePill>}
        {op.held === 2 && <TonePill tone="info">from itself</TonePill>}
      </div>
    </div>
  );
  return (
    <Drawer title={title} label={out ? `${kind} ${op.name} to ${to}` : `${kind} ${op.name}`} onClose={onClose}>
      {q.isLoading && <SkeletonBlock height={320} label={out ? 'Loading the call' : 'Loading the endpoint'} />}
      {q.error && (q.error.status === 404
        ? <EmptyState title={out ? 'No calls like this in this range' : 'No requests to it in this range'} body={`Widen the time range, or pick another ${out ? 'call' : 'endpoint'}.`} />
        : <ErrorState error={q.error} onRetry={() => { void q.refetch(); }} />)}
      {q.data && <Body d={q.data} compare={out ? undefined : compare} onTrace={onTrace} hosts={hosts} onOpenEndpoint={onOpenEndpoint} />}
    </Drawer>
  );
};
