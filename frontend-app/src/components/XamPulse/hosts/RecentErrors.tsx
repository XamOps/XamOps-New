import React, { useState } from 'react';
import { Link } from 'react-router-dom';
import { Card, Drawer } from '../ui/ui';
import { formatClock } from '../../../utils/xampulse/format';
import type { XpLogRow } from '../../../types/xampulse';

/** How many lines the card shows before "View all". */
export const RECENT_ERRORS_PREVIEW = 5;

/** A line is worth an expand toggle when it is more than a couple of rows or carries a stack trace. */
const isLong = (body: string): boolean => body.length > 160 || body.includes('\n');

const ErrorLine: React.FC<{ r: XpLogRow; open?: boolean; onToggle?: () => void }> = ({ r, open = false, onToggle }) => (
  <li>
    <div className="xp-errlist__head">
      <span className="xp-muted">{formatClock(r.ts)}</span>
      <span className={`xp-sev--${r.severity}`}>{r.severity}</span>
      {(r.container || r.service) && <span className="xp-muted xp-errlist__src">{r.container ?? r.service}</span>}
    </div>
    <div className="xp-errlist__body" data-open={open}>{r.body}</div>
    {onToggle && isLong(r.body) && (
      <button type="button" className="xp-linkbtn xp-errlist__toggle" aria-expanded={open} onClick={onToggle}>{open ? 'Show less' : 'Show full line'}</button>
    )}
  </li>
);

/**
 * Recent errors on a host: the newest few, each cut to two lines, so a stack trace does not stretch the page.
 * "View all" opens a side panel with every line the summary returned; each can be expanded to its full text.
 */
export const RecentErrors: React.FC<{ rows: XpLogRow[]; logsLink: string }> = ({ rows, logsLink }) => {
  const [panel, setPanel] = useState(false);
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set());
  const toggle = (id: string) => setExpanded((prev) => {
    const next = new Set(prev);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });
  const shown = rows.slice(0, RECENT_ERRORS_PREVIEW);
  return (
    <Card title="Recent errors" id="xp-herr" actions={<Link className="xp-btn" to={logsLink}>Open in Logs</Link>}>
      {rows.length === 0 ? <p className="xp-muted" style={{ margin: 0 }}>No warnings or errors in this range.</p> : (
        <>
          <ul className="xp-errlist">{shown.map((r) => <ErrorLine key={r.id} r={r} />)}</ul>
          <div className="xp-row" style={{ marginTop: 10, gap: 10 }}>
            <button type="button" className="xp-btn xp-btn--sm" onClick={() => setPanel(true)}>
              {rows.length > shown.length ? `View all ${rows.length}` : 'View full lines'}
            </button>
            {rows.length > shown.length && <span className="xp-muted" style={{ fontSize: 12 }}>Showing the newest {shown.length} of {rows.length}</span>}
          </div>
        </>
      )}
      {panel && (
        <Drawer title={<strong>Recent errors <span className="xp-muted" style={{ fontWeight: 400 }}>({rows.length})</span></strong>} label="Recent errors" onClose={() => setPanel(false)}>
          <ul className="xp-errlist">
            {rows.map((r) => <ErrorLine key={r.id} r={r} open={expanded.has(r.id)} onToggle={() => toggle(r.id)} />)}
          </ul>
          <div><Link className="xp-btn" to={logsLink}>Open in Logs</Link></div>
        </Drawer>
      )}
    </Card>
  );
};

export default RecentErrors;
