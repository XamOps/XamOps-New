import React from 'react';
import { durationWords } from '../alerts/watches';
import { formatAxisMs, formatMs, formatPerMin, SLOWEST_MIN_CALLS, type P95Alert } from '../../../utils/xampulse/apm';
import type { XpApmOperation } from '../../../types/xampulse';

/** Where a value sits on the bars' scale, as a CSS left or width. */
const at = (ms: number, top: number): string => `${Math.min(100, Math.max(0, (ms / top) * 100))}%`;

/**
 * A service's slowest endpoints: each one's p95 as a bar from the same zero, slowest first, its p95 and its requests a
 * minute. With the service's p95 alert, its threshold is a red dashed line across the bars and a p95 above it is marked
 * in red and in words; without one there is no line (no objective is made up). A row opens the endpoint's drawer.
 */
export const SlowestEndpoints: React.FC<{ ops: XpApmOperation[]; minutes: number; alert: P95Alert | null; onOpen?: (o: XpApmOperation) => void }> = ({ ops, minutes, alert, onOpen }) => {
  // The scale reaches past the alert line, so the line and its label stay inside the bars' column.
  const top = Math.max(0.001, ...ops.map((o) => o.p95Ms ?? 0), alert ? alert.valueMs * 1.15 : 0);
  const line = alert ? (alert.valueMs / top) * 100 : null;
  const labelEdge = line == null ? undefined : line < 18 ? 'start' : line > 82 ? 'end' : undefined;
  const alertWords = alert
    ? `The ${alert.rule} alert fires when the service's p95 is above ${formatAxisMs(alert.valueMs)} over ${durationWords(alert.window)}: an endpoint past the line is slower than that.`
    : undefined;
  return (
    <div className="xp-table-wrap">
      <table className="xp-ep">
        <caption className="xp-sr">Slowest endpoints of this service by p95, slowest first{alert ? `, against the p95 alert at ${formatAxisMs(alert.valueMs)}` : ''}</caption>
        <colgroup><col className="xp-ep__c-name" /><col /><col className="xp-ep__c-num" /><col className="xp-ep__c-num" /></colgroup>
        <thead>
          <tr>
            <th scope="col">Endpoint</th>
            <th scope="col" className="xp-ep__bars">
              {line != null && alert && (
                <span className="xp-ep__track xp-ep__track--head" title={alertWords}>
                  <b style={{ left: `${line}%` }} data-edge={labelEdge}>p95 alert {formatAxisMs(alert.valueMs)}</b>
                  <em style={{ left: `${line}%` }} aria-hidden="true" />
                </span>
              )}
              <span className="xp-sr">p95 as a bar</span>
            </th>
            <th scope="col" className="xp-num" title="95 of 100 requests were faster than this">p95</th>
            <th scope="col" className="xp-num">Requests</th>
          </tr>
        </thead>
        <tbody>
          {ops.map((o, i) => {
            const p95 = o.p95Ms ?? 0;
            const over = alert != null && p95 > alert.valueMs;
            return (
              <tr key={`${o.kind}:${o.name}`} data-clickable={onOpen ? 'true' : undefined} data-first={i === 0 ? 'true' : undefined}
                title={`${o.name}: p95 ${formatMs(o.p95Ms)} · p50 ${formatMs(o.p50Ms)} · p99 ${formatMs(o.p99Ms)} · ${o.calls.toLocaleString()} requests`}
                onClick={onOpen ? (event) => { if (!(event.target as HTMLElement).closest('a, button')) onOpen(o); } : undefined}>
                <td className="xp-ep__name">
                  {onOpen ? <button type="button" className="xp-linkbtn" onClick={() => onOpen(o)}>{o.name}</button> : o.name}
                </td>
                <td className="xp-ep__bars">
                  <span className="xp-ep__track" aria-hidden="true">
                    <span className="xp-ep__bar" style={{ width: at(p95, top) }} />
                    {line != null && <em style={{ left: `${line}%` }} />}
                  </span>
                </td>
                <td className="xp-num xp-ep__p95">
                  <span data-status={over ? 'critical' : undefined}>{formatMs(o.p95Ms)}</span>
                  {over && <span className="xp-sr"> (above the p95 alert)</span>}
                </td>
                <td className="xp-num xp-ep__rate">{formatPerMin(o.calls / Math.max(1, minutes))}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
};

/** The line under the card's title: what is ranked, and what the red line is (or that there is none). */
export function slowestEndpointsNote(alert: P95Alert | null): string {
  const what = `p95 of each endpoint with at least ${SLOWEST_MIN_CALLS} requests in the range`;
  return alert
    ? `${what} · the red dashes are the service's p95 alert, ${formatAxisMs(alert.valueMs)}`
    : `${what} · no p95 alert watches this service, so no line is drawn`;
}

export default SlowestEndpoints;
