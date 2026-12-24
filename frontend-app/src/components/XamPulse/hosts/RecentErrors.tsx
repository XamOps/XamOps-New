import React, { useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { Card, Drawer } from '../ui/ui';
import { formatClock } from '../../../utils/xampulse/format';
import type { XpLogRow } from '../../../types/xampulse';
import { foldLogRows, parsedRow, type LogRepeat } from '../../../utils/xampulse/logLine';
import { LogMessage } from '../logs/LogMessage';

/** How many lines the card shows before "View all". */
export const RECENT_ERRORS_PREVIEW = 5;

/** A line is worth an expand toggle when its message is more than a couple of rows or carries a stack trace. */
const isLong = (r: XpLogRow): boolean => { const m = parsedRow(r).message; return m.length > 160 || m.includes('\n'); };

const ErrorLine: React.FC<{ r: XpLogRow; repeat?: LogRepeat; open?: boolean; onToggle?: () => void }> = ({ r, repeat, open = false, onToggle }) => (
  <li>
    <div className="xp-errlist__head">
      <span className="xp-muted">{formatClock(r.ts)}</span>
      <span className={`xp-sev--${r.severity}`}>{r.severity}</span>
      {(r.container || r.service) && <span className="xp-muted xp-errlist__src">{r.container ?? r.service}</span>}
      {repeat && <em className="xp-logrow__rep" title={`${repeat.count} lines like this from ${formatClock(repeat.oldestTs)} to ${formatClock(repeat.newestTs)}`}>×{repeat.count}<span className="xp-sr"> lines like this</span></em>}
    </div>
    <div className="xp-errlist__body" data-open={open}><LogMessage row={r} whole /></div>
    {onToggle && isLong(r) && (
      <button type="button" className="xp-linkbtn xp-errlist__toggle" aria-expanded={open} onClick={onToggle}>{open ? 'Show less' : 'Show full line'}</button>
    )}
  </li>
);

/**
 * Recent errors on a host: the newest few, each cut to two lines, so a stack trace does not stretch the page, and
 * repeats of one kind of line folded into one with a count (foldLogRows). "View all" opens a side panel with every
 * line the summary returned; each can be expanded to its full text.
 */
export const RecentErrors: React.FC<{ rows: XpLogRow[]; logsLink: string }> = ({ rows, logsLink }) => {
  const [panel, setPanel] = useState(false);
  const [expanded, setExpanded] = useState<Set<string>>(() => new Set());
  const toggle = (id: string) => setExpanded((prev) => {
    const next = new Set(prev);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });
  const shown = useMemo(() => foldLogRows(rows).slice(0, RECENT_ERRORS_PREVIEW), [rows]);
  const covered = shown.reduce((n, it) => n + (it.repeat?.count ?? 1), 0);
  return (
    <Card title="Recent errors" id="xp-herr" actions={<Link className="xp-btn" to={logsLink}>Open in Logs</Link>}>
      {rows.length === 0 ? <p className="xp-muted" style={{ margin: 0 }}>No warnings or errors in this range.</p> : (
        <>
          <ul className="xp-errlist">{shown.map((it) => <ErrorLine key={it.row.id} r={it.row} repeat={it.repeat} />)}</ul>
          <div className="xp-row" style={{ marginTop: 10, gap: 10 }}>
            <button type="button" className="xp-btn xp-btn--sm" onClick={() => setPanel(true)}>
              {rows.length > covered ? `View all ${rows.length}` : 'View full lines'}
            </button>
            {rows.length > covered && <span className="xp-muted" style={{ fontSize: 12 }}>Showing the newest {covered} of {rows.length}</span>}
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
