import React from 'react';
import { Link } from 'react-router-dom';
import { Drawer, ErrorState, SkeletonBlock } from '../ui/ui';
import { useHostExplain } from '../../../hooks/xampulse/useXamPulseQueries';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulseContainerPath, xamPulseServicePath } from '../../../constants/xampulseTabs';
import { formatClock } from '../../../utils/xampulse/format';
import type { XpExplain, XpExplainContributor } from '../../../types/xampulse';

const num = (v?: number) => (v == null ? '—' : `${Math.round(v * 10) / 10}`);

const placeOf = (c: XpExplainContributor): string => {
  if (c.kind === 'CONTAINER') return 'Container';
  if (c.kind === 'OPERATION') return `Service ${c.where ?? ''}`;
  if (!c.where) return 'On the host';
  return c.where.endsWith('.service') ? `Service ${c.where}` : `Container ${c.where}`;
};

/** What grew: each process or container, its usual against its highest in the spike minutes. */
const Contributors: React.FC<{ x: XpExplain; accountId: number }> = ({ x, accountId }) => {
  const ctx = useViewContext();
  if (!x.contributors.length) return <p className="xp-muted" style={{ margin: 0 }}>No process, container or request used more than usual in these minutes.</p>;
  const containerOf = (c: XpExplainContributor) => (c.kind === 'CONTAINER' ? c.name : c.kind === 'PROCESS' && c.where && !c.where.endsWith('.service') ? c.where : null);
  const linkOf = (c: XpExplainContributor): string | null => {
    if (c.kind === 'OPERATION') return c.where ? ctx.link(xamPulseServicePath(c.where, accountId, x.instanceId)) : null;
    const container = containerOf(c);
    return container ? ctx.link(xamPulseContainerPath(x.instanceId, container, accountId)) : null;
  };
  return (
    <div className="xp-table-wrap"><table className="xp-table">
      <caption className="xp-sr">Processes, containers and requests that used more than usual, largest change first</caption>
      <thead><tr><th scope="col">What</th><th scope="col">Where</th><th scope="col" className="xp-num">Usually</th><th scope="col" className="xp-num">During</th>
        <th scope="col" className="xp-num">Change</th><th scope="col">Unit</th></tr></thead>
      <tbody>{x.contributors.map((c) => {
        const link = linkOf(c);
        return (
          <tr key={`${c.kind}:${c.name}:${c.where ?? ''}`}>
            <td>{c.kind === 'PROCESS' ? 'Process ' : c.kind === 'OPERATION' ? 'Request ' : ''}<strong>{c.name}</strong>{c.processes > 1 ? <span className="xp-muted"> ×{c.processes}</span> : null}</td>
            <td>{link ? <Link to={link}>{placeOf(c)}</Link> : placeOf(c)}</td>
            <td className="xp-num xp-mono">{num(c.usual)}</td>
            <td className="xp-num xp-mono">{num(c.during)}</td>
            <td className="xp-num xp-mono" data-status={(c.change ?? 0) >= 10 ? 'warning' : undefined}>+{num(c.change)}</td>
            <td className="xp-muted" style={{ fontSize: 12 }}>{c.unit}</td>
          </tr>
        );
      })}</tbody>
    </table></div>
  );
};

/**
 * Explain this spike: the worst minute of CPU or memory in the chart's range, what it usually is, and what grew in the
 * minutes around it against the hour before (processes and containers, ranked), then what else Investigate supports
 * in those minutes. Every number is measured; "usually" is the median of the hour before.
 */
export const ExplainPanel: React.FC<{ accountId: number; instanceId: string; signal: 'CPU' | 'MEMORY'; onClose: () => void;
  onSection?: (section: string) => void }> = ({ accountId, instanceId, signal, onClose, onSection }) => {
  const ctx = useViewContext();
  const q = useHostExplain(accountId, instanceId, ctx.from, ctx.to, signal, true);
  const what = signal === 'CPU' ? 'CPU' : 'memory';
  const zoom = (x: XpExplain) => {
    if (!x.spikeFrom || !x.spikeTo) return;
    // The spike with half an hour before it, so the climb and the usual level are both on screen.
    ctx.update({ range: null, absFrom: new Date(Date.parse(x.spikeFrom) - 30 * 60_000).toISOString(), absTo: new Date(Date.parse(x.spikeTo) + 10 * 60_000).toISOString() });
  };
  return (
    <Drawer title={<strong>Explain the {what} peak</strong>} onClose={onClose} label={`Explain the ${what} peak`}>
      {q.isLoading && <SkeletonBlock height={220} label={`Looking at what changed around the ${what} peak`} />}
      {q.error && <ErrorState error={q.error} onRetry={() => { void q.refetch(); }} />}
      {q.data && (
        <div className="xp-explain">
          <div className="xp-banner" role="status"><strong>{q.data.verdict}</strong></div>
          {q.data.peakAt && (
            <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
              Worst minute {formatClock(q.data.peakAt)}. Compared: {q.data.spikeFrom && formatClock(q.data.spikeFrom)}–{q.data.spikeTo && formatClock(q.data.spikeTo)} with the hour before
              ({q.data.normalFrom && formatClock(q.data.normalFrom)}–{q.data.normalTo && formatClock(q.data.normalTo)}). Narrow the chart (drag across it) to explain another peak.
            </p>
          )}
          <section aria-label="What grew">
            <h3>What grew</h3>
            <Contributors x={q.data} accountId={accountId} />
          </section>
          {q.data.alsoSeen.length > 0 && (
            <section aria-label="Also in these minutes">
              <h3>Also in these minutes</h3>
              <ul className="xp-explain__also">
                {q.data.alsoSeen.map((h) => (
                  <li key={h.code}>
                    <strong>{h.title}</strong>{h.confidence ? <span className="xp-muted"> · {h.confidence.toLowerCase()} confidence</span> : null}
                    {h.evidence.length > 0 && <ul>{h.evidence.slice(0, 3).map((e) => <li key={e}>{e}</li>)}</ul>}
                    <span className="xp-row" style={{ gap: 8 }}>
                      {h.section && onSection && <button type="button" className="xp-linkbtn" onClick={() => { onClose(); onSection(h.section!); }}>Open {h.section}</button>}
                      {h.logsQuery && q.data!.spikeFrom && <Link to={ctx.link('/xampulse/logs', { q: h.logsQuery, range: null, absFrom: new Date(Date.parse(q.data!.spikeFrom) - 5 * 60_000).toISOString(), absTo: q.data!.spikeTo })}>Show the lines</Link>}
                    </span>
                  </li>
                ))}
              </ul>
            </section>
          )}
          {q.data.notes.length > 0 && <ul className="xp-explain__notes">{q.data.notes.map((n) => <li key={n}>{n}</li>)}</ul>}
          {q.data.spikeFrom && q.data.spikeTo && (
            <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
              <button type="button" className="xp-btn" onClick={() => zoom(q.data!)}>Zoom the charts to these minutes</button>
              <Link className="xp-btn" to={ctx.link('/xampulse/logs', { q: `instance:${instanceId}`, range: null, absFrom: q.data.spikeFrom, absTo: q.data.spikeTo })}>Logs in these minutes</Link>
            </div>
          )}
        </div>
      )}
    </Drawer>
  );
};

export default ExplainPanel;
