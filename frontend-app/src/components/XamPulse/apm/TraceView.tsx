import React, { useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { ChevronDown, ChevronRight } from 'lucide-react';
import { seriesColor } from '../charts/TimeSeriesChart';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulseContainerPath, xamPulseHostPath } from '../../../constants/xampulseTabs';
import { formatClock } from '../../../utils/xampulse/format';
import { around, formatAxisMs, formatMs, spanReadout, spanWhat, timeShares, waterfall, waterfallAxis } from '../../../utils/xampulse/apm';
import type { XpApmSpan, XpApmTrace } from '../../../types/xampulse';

/** One colour per service, in the order services first appear in the trace. */
export function serviceColors(spans: XpApmSpan[]): Map<string, string> {
  const out = new Map<string, string>();
  [...spans].sort((a, b) => a.startMs - b.startMs).forEach((s) => {
    if (!out.has(s.service)) out.set(s.service, seriesColor(out.size));
  });
  return out;
}

/** The logs a span's process wrote: its container's when known, else its host's. */
export const logQuery = (s: Pick<XpApmSpan, 'instanceId' | 'containerName'>): string =>
  s.containerName ? `container:${s.containerName}` : `instance:${s.instanceId}`;

const Field: React.FC<{ label: string; children: React.ReactNode }> = ({ label, children }) => (
  <><dt>{label}</dt><dd>{children}</dd></>
);

/** Everything about one span: what it did, where it ran, its error and its attributes. */
const SpanDetail: React.FC<{ span: XpApmSpan; selfMs: number; accountId: number }> = ({ span: s, selfMs, accountId }) => {
  const ctx = useViewContext();
  const attrs = Object.entries(s.attributes).sort(([a], [b]) => a.localeCompare(b));
  const res = Object.entries(s.resource).sort(([a], [b]) => a.localeCompare(b));
  return (
    <section className="xp-span" aria-label={`Span ${s.name}`}>
      <h3 className="xp-span__title">{s.name}</h3>
      <p className="xp-muted" style={{ margin: '0 0 8px', fontSize: 12.5 }}>{spanWhat(s)} in <strong>{s.service}</strong></p>
      {s.status === 'ERROR' && (
        <div className="xp-banner xp-banner--crit" role="alert">
          <strong>Failed</strong>{s.exceptionType ? `: ${s.exceptionType}` : ''}{s.exceptionMessage ? ` — ${s.exceptionMessage}` : s.statusMessage ? ` — ${s.statusMessage}` : ''}
        </div>
      )}
      <dl className="xp-span__facts">
        <Field label="Started">{formatClock(s.ts, true)} (+{formatMs(s.startMs)})</Field>
        <Field label="Took">{formatMs(s.durationMs)}{selfMs < s.durationMs ? <span className="xp-muted"> · {formatMs(selfMs)} itself</span> : null}</Field>
        {s.httpMethod && <Field label="HTTP">{s.httpMethod} {s.httpRoute ?? s.urlPath ?? ''}{s.httpStatus ? ` → ${s.httpStatus}` : ''}</Field>}
        {s.peer && <Field label="Remote">{s.peer}</Field>}
        {s.dbSystem && <Field label="Database">{s.dbSystem}{s.dbName ? ` · ${s.dbName}` : ''}</Field>}
        {s.messagingSystem && <Field label="Messaging">{s.messagingSystem}</Field>}
        {s.instanceId && (
          <Field label="Host">
            <Link to={ctx.link(xamPulseHostPath(s.instanceId, accountId), around(s.ts, 15 * 60_000, 15 * 60_000))} title="Its CPU, memory, disk and network around this span">{s.instanceId}</Link>
            {' · '}<Link to={ctx.link('/xampulse/logs', { q: logQuery(s), ...around(s.ts, 2 * 60_000, s.durationMs + 2 * 60_000) })}>logs then</Link>
          </Field>
        )}
        {s.instanceId && s.containerName && (
          <Field label="Container"><Link to={ctx.link(xamPulseContainerPath(s.instanceId, s.containerName, accountId), around(s.ts, 15 * 60_000, 15 * 60_000))}>{s.containerName}</Link></Field>
        )}
        {!s.containerName && s.containerId && <Field label="Container">{s.containerId.slice(0, 12)}</Field>}
      </dl>
      {s.dbStatement && <><h4>Statement</h4><pre className="xp-span__code">{s.dbStatement}</pre></>}
      {s.exceptionStack && (
        <details className="xp-span__stack"><summary>Stack trace</summary><pre className="xp-span__code">{s.exceptionStack}</pre></details>
      )}
      {attrs.length > 0 && (
        <details className="xp-span__attrs" open>
          <summary>Attributes ({attrs.length})</summary>
          <table className="xp-table xp-table--compact"><caption className="xp-sr">Span attributes</caption>
            <tbody>{attrs.map(([k, v]) => <tr key={k}><th scope="row" className="xp-mono">{k}</th><td className="xp-mono">{v}</td></tr>)}</tbody>
          </table>
        </details>
      )}
      {res.length > 0 && (
        <details className="xp-span__attrs">
          <summary>Process and host ({res.length})</summary>
          <table className="xp-table xp-table--compact"><caption className="xp-sr">Resource attributes</caption>
            <tbody>{res.map(([k, v]) => <tr key={k}><th scope="row" className="xp-mono">{k}</th><td className="xp-mono">{v}</td></tr>)}</tbody>
          </table>
        </details>
      )}
    </section>
  );
};

/**
 * A trace's spans on one time axis: a legend of its services (in the order they first appear, when there are two or
 * more), a span / time header with even steps and gridlines through every row, each span as a bar from its start,
 * coloured by service, its duration on the right, and under it the hovered (else the selected) span's timing in words,
 * so a service is named in text as well as by colour. A span with spans under it folds them away.
 */
export const TraceWaterfall: React.FC<{ trace: Pick<XpApmTrace, 'spans' | 'durationMs'>; colors: Map<string, string>; selectedId: string;
  onSelect: (spanId: string) => void }> = ({ trace, colors, selectedId, onSelect }) => {
  const [collapsed, setCollapsed] = useState<Set<string>>(new Set());
  const [hover, setHover] = useState<string | null>(null);
  const rows = useMemo(() => waterfall(trace.spans, collapsed), [trace.spans, collapsed]);
  const axis = useMemo(() => waterfallAxis(trace.durationMs), [trace.durationMs]);
  const toggle = (id: string) => setCollapsed((c) => { const n = new Set(c); if (n.has(id)) n.delete(id); else n.add(id); return n; });
  const steps = axis.ticks.length - 1;
  const read = trace.spans.find((s) => s.spanId === hover) ?? trace.spans.find((s) => s.spanId === selectedId);
  const pos = (ms: number) => (ms / axis.maxMs) * 100;
  return (
    <div className="xp-wfv">
      {colors.size > 1 && (
        <ul className="xp-wf-legend" aria-label="Services in this trace, in the order they first appear">
          {[...colors.entries()].map(([service, color]) => (
            <li key={service}><i style={{ background: color }} aria-hidden="true" />{service}</li>
          ))}
        </ul>
      )}
      <div className="xp-wf" role="tree" aria-label="Spans of this trace, in the order they started" onMouseLeave={() => setHover(null)}
        style={{ '--xp-wf-step': `${100 / steps}%` } as React.CSSProperties}>
        <div className="xp-wf__row xp-wf__row--axis" aria-hidden="true">
          <span className="xp-wf__name">Span</span>
          <div className="xp-wf__track">
            {axis.ticks.map((t) => <em key={t} style={{ left: `${pos(t)}%` }}>{formatAxisMs(t)}</em>)}
          </div>
          <span className="xp-wf__dur">Time</span>
        </div>
        {rows.map((r) => {
          const s = r.span;
          const left = Math.min(pos(s.startMs), 99.7);
          const width = Math.min(Math.max(0.3, pos(s.durationMs)), 100 - left);
          return (
            <div key={s.spanId} role="treeitem" aria-level={r.depth + 1} aria-selected={selectedId === s.spanId}
              aria-expanded={r.children ? !collapsed.has(s.spanId) : undefined} onMouseEnter={() => setHover(s.spanId)}
              className={`xp-wf__row${selectedId === s.spanId ? ' xp-wf__row--sel' : ''}${hover === s.spanId ? ' xp-wf__row--on' : ''}${s.status === 'ERROR' ? ' xp-wf__row--err' : ''}`}>
              <div className="xp-wf__name" style={{ paddingLeft: 4 + r.depth * 14 }}>
                {r.children > 0
                  ? <button type="button" className="xp-wf__toggle" onClick={() => toggle(s.spanId)} aria-label={`${collapsed.has(s.spanId) ? 'Show' : 'Hide'} the ${r.children} span${r.children === 1 ? '' : 's'} under ${s.name}`}>
                      {collapsed.has(s.spanId) ? <ChevronRight size={12} aria-hidden="true" /> : <ChevronDown size={12} aria-hidden="true" />}
                    </button>
                  : <span className="xp-wf__toggle" aria-hidden="true" />}
                <span className="xp-wf__svc" style={{ background: colors.get(s.service) }} aria-hidden="true" />
                <button type="button" className="xp-wf__label" onClick={() => onSelect(s.spanId)} onFocus={() => setHover(s.spanId)} onBlur={() => setHover(null)}
                  title={`${s.name} (${s.service})`} aria-label={`${s.name} in ${s.service}, ${formatMs(s.durationMs)}${s.status === 'ERROR' ? ', failed' : ''}`}>
                  {s.name}
                </button>
              </div>
              <div className="xp-wf__track" aria-hidden="true">
                <span className="xp-wf__bar" style={{ left: `${left}%`, width: `${width}%`, background: colors.get(s.service) }} />
              </div>
              <div className="xp-wf__dur xp-mono">{formatMs(s.durationMs)}</div>
            </div>
          );
        })}
      </div>
      <p className="xp-wf-readout">{read ? spanReadout(read, trace.durationMs) : ''}</p>
    </div>
  );
};

/**
 * One trace: a waterfall of its spans (each under the span that started it, bars on the trace's time axis, coloured by
 * service), where its time went, and the selected span's details. Errors are marked on the row and the bar.
 */
export const TraceView: React.FC<{ trace: XpApmTrace }> = ({ trace }) => {
  const ctx = useViewContext();
  const colors = useMemo(() => serviceColors(trace.spans), [trace.spans]);
  const shares = useMemo(() => timeShares(trace.spans, trace.durationMs).slice(0, 5), [trace.spans, trace.durationMs]);
  const all = useMemo(() => waterfall(trace.spans), [trace.spans]);
  const firstError = trace.spans.find((s) => s.status === 'ERROR');
  const [selected, setSelected] = useState<string>(() => firstError?.spanId ?? all[0]?.span.spanId ?? '');
  const sel = all.find((r) => r.span.spanId === selected) ?? all[0];
  const root = all[0]?.span;
  const startMs = Date.parse(trace.start);
  const logsLink = ctx.link('/xampulse/logs', { q: `trace_id:${trace.traceId}`, range: null,
    absFrom: new Date(startMs - 5 * 60_000).toISOString(), absTo: new Date(startMs + trace.durationMs + 5 * 60_000).toISOString() });
  // Where the request started: that server at that minute, and what it logged then (no trace id needed in the logs).
  const where = all.find((r) => r.span.instanceId)?.span;

  return (
    <div className="xp-trace">
      <div className="xp-trace__head">
        <p style={{ margin: 0 }}>
          <strong>{root?.name}</strong> in {root?.service} took <strong>{formatMs(trace.durationMs)}</strong>
          {' · '}{trace.spans.length} span{trace.spans.length === 1 ? '' : 's'} in {trace.services} service{trace.services === 1 ? '' : 's'}
          {trace.errors > 0 ? <span className="xp-pill xp-pill--crit" style={{ marginLeft: 8 }}>{trace.errors} failed</span> : null}
        </p>
        <p className="xp-muted xp-mono" style={{ margin: '2px 0 0', fontSize: 11.5 }}>{formatClock(trace.start, true)} · trace {trace.traceId}</p>
        {trace.notes.map((n) => <p key={n} className="xp-muted" style={{ margin: '4px 0 0', fontSize: 12 }}>{n}</p>)}
        <div className="xp-row" style={{ gap: 8, marginTop: 8, flexWrap: 'wrap' }}>
          {where?.instanceId && (
            <>
              <Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulseHostPath(where.instanceId, trace.accountId), around(trace.start, 15 * 60_000, 15 * 60_000))}
                title="CPU, memory, disk and network of the server the request started on, 15 minutes either side">Server at that time</Link>
              <Link className="xp-btn xp-btn--sm" to={ctx.link('/xampulse/logs', { q: logQuery(where), ...around(trace.start, 2 * 60_000, trace.durationMs + 2 * 60_000) })}
                title="Everything its process logged from 2 minutes before to 2 minutes after">Logs {where.containerName ? `of ${where.containerName}` : 'on that server'} then</Link>
            </>
          )}
          <Link className="xp-btn xp-btn--sm xp-btn--ghost" to={logsLink} title="Only lines that print this trace id (an app with the OpenTelemetry agent, or one that logs it)">Logs with this trace id</Link>
        </div>
      </div>

      {shares.length > 1 && (
        <section aria-label="Where the time went" className="xp-trace__shares">
          <h3>Where the time went</h3>
          <ul>
            {shares.map((t) => (
              <li key={t.key}>
                <span className="xp-trace__share-bar" style={{ width: `${Math.max(2, t.pct)}%`, background: colors.get(t.service) }} aria-hidden="true" />
                <span><strong>{formatMs(t.selfMs)}</strong> ({Math.round(t.pct)}%) {t.name} <span className="xp-muted">in {t.service}{t.count > 1 ? `, ${t.count} times` : ''}</span></span>
              </li>
            ))}
          </ul>
        </section>
      )}

      <TraceWaterfall trace={trace} colors={colors} selectedId={sel?.span.spanId ?? ''} onSelect={setSelected} />
      {sel && <SpanDetail span={sel.span} selfMs={sel.selfMs} accountId={trace.accountId} />}
    </div>
  );
};

export default TraceView;
