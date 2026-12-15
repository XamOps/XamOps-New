import React from 'react';
import { Link } from 'react-router-dom';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulseHostPath } from '../../../constants/xampulseTabs';
import { formatClock } from '../../../utils/xampulse/format';
import { around, errorHealth, formatMs } from '../../../utils/xampulse/apm';
import type { XpApmTraceRow } from '../../../types/xampulse';

/** A share as the APM pages write it: one decimal under 10%, whole numbers above. */
export const pct = (v: number) => `${v < 10 && v > 0 ? v.toFixed(1) : Math.round(v)}%`;

/** An error rate, marked warning or critical as errorHealth judges it; a dash with no calls. */
export const ErrorRate: React.FC<{ errors: number; calls: number }> = ({ errors, calls }) => {
  const r = calls ? (errors * 100) / calls : 0;
  const h = errorHealth(r, calls);
  return <span className="xp-num" data-status={h === 'CRIT' ? 'critical' : h === 'WARN' ? 'warning' : undefined}>{calls ? pct(r) : '—'}</span>;
};

/**
 * Requests or jobs (or calls out, with what="Call"), each opening its trace: when, what, how long, the result, the
 * trace's size and the host.
 */
export const TraceTable: React.FC<{ rows: XpApmTraceRow[]; label: string; onOpen: (r: XpApmTraceRow) => void; empty: string; what?: string }> = ({ rows, label, onOpen, empty, what = 'Request or job' }) => {
  const ctx = useViewContext();
  return rows.length === 0 ? <p className="xp-muted" style={{ margin: 0 }}>{empty}</p> : (
    <div className="xp-table-wrap"><table className="xp-table">
      <caption className="xp-sr">{label}</caption>
      <thead><tr><th scope="col">When</th><th scope="col">{what}</th><th scope="col" className="xp-num">Took</th><th scope="col">Result</th><th scope="col">Size</th><th scope="col">Host</th></tr></thead>
      <tbody>{rows.map((r) => (
        <tr key={r.traceId}>
          <td className="xp-mono xp-muted">{formatClock(r.ts)}</td>
          <td><button type="button" className="xp-linkbtn" onClick={() => onOpen(r)}>{r.name}</button>{r.containerName ? <span className="xp-muted"> · {r.containerName}</span> : null}</td>
          <td className="xp-num xp-mono">{formatMs(r.durationMs)}</td>
          <td>{r.status === 'ERROR'
            ? <span className="xp-pill xp-pill--crit">{r.httpStatus ? `${r.httpStatus} ` : ''}{r.exceptionType ? r.exceptionType.split('.').pop() : 'Failed'}</span>
            : <span className="xp-muted">{r.httpStatus ?? 'OK'}</span>}</td>
          <td className="xp-muted">{r.spans != null ? `${r.spans} spans${r.services && r.services > 1 ? `, ${r.services} services` : ''}` : '—'}</td>
          <td className="xp-mono xp-muted">{r.instanceId
            ? <Link to={ctx.link(xamPulseHostPath(r.instanceId, r.accountId), around(r.ts, 15 * 60_000, 15 * 60_000))} title="The server's CPU, memory and logs around this request">{r.instanceId}</Link>
            : '—'}</td>
        </tr>
      ))}</tbody>
    </table></div>
  );
};
