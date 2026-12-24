import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { XpLogRow } from '../../../types/xampulse';
import { formatClock } from '../../../utils/xampulse/format';
import { foldLogRows, type LogListItem, type LogRepeat } from '../../../utils/xampulse/logLine';
import { SeverityBadge } from '../ui/ui';
import { LogMessage } from '../logs/LogMessage';

/** Which rows to render for a scroll position. Pure so it can be tested with 100k rows. */
export function computeWindow(scrollTop: number, viewport: number, rowH: number, total: number, overscan = 8): { start: number; end: number } {
  const start = Math.max(0, Math.floor(scrollTop / rowH) - overscan);
  const end = Math.min(total, Math.ceil((scrollTop + viewport) / rowH) + overscan);
  return { start, end };
}

/** A row's height: one line of message, or wrapped to three. */
export const LOG_ROW_H = { line: 36, wrap: 60 } as const;

/** A list's height for `rows` rows: their own height, at least `min` rows, at most `max` px; more rows scroll. */
export const logListHeight = (rows: number, wrap: boolean, max: number, min = 3): number =>
  Math.min(max, Math.max(min, rows) * (wrap ? LOG_ROW_H.wrap : LOG_ROW_H.line) + 2);

interface Props {
  rows: XpLogRow[];
  selectedId?: string | null;
  /** The row picked; `repeat` says how many lines it stands for when repeats are folded into it. */
  onSelect: (row: XpLogRow, repeat?: LogRepeat) => void;
  wrap?: boolean;
  /** Fold repeats of one kind of line from one source into one row with a count (foldLogRows). */
  fold?: boolean;
  /** Host names by instance id; a host without one shows its id. */
  hostNames?: Readonly<Record<string, string>>;
  height?: number;
  /** When true the newest row is at the top and a "Jump to latest" button appears after scrolling away. */
  followTop?: boolean;
  onNearEnd?: () => void;
  emptyText?: string;
  label: string;
}

const repeatText = (r: LogRepeat): string => `${r.count} lines like this from ${formatClock(r.oldestTs)} to ${formatClock(r.newestTs)}`;

/**
 * Virtualised log list with a roving selection (j/k, arrows, Enter) and grid semantics. Each row: the time, the level
 * (a red or amber rail too), the source (service or container, and the host by name), then the message without the
 * prefix its app wrote (LogMessage), and ×N when repeats are folded into it.
 */
export const VirtualLogList: React.FC<Props> = ({ rows, selectedId, onSelect, wrap = false, fold = false, hostNames, height = 560, followTop = false, onNearEnd, emptyText = 'No log lines match.', label }) => {
  const rowH = wrap ? LOG_ROW_H.wrap : LOG_ROW_H.line;
  const items = useMemo<LogListItem[]>(() => (fold ? foldLogRows(rows) : rows.map((row) => ({ row }))), [rows, fold]);
  const boxRef = useRef<HTMLDivElement>(null);
  const [scrollTop, setScrollTop] = useState(0);
  const [active, setActive] = useState(0);
  const { start, end } = computeWindow(scrollTop, height, rowH, items.length);

  useEffect(() => { if (active >= items.length) setActive(Math.max(0, items.length - 1)); }, [items.length, active]);

  const scrollToIndex = useCallback((i: number) => {
    const box = boxRef.current;
    if (!box) return;
    const top = i * rowH;
    if (top < box.scrollTop) box.scrollTop = top;
    else if (top + rowH > box.scrollTop + height) box.scrollTop = top + rowH - height;
  }, [rowH, height]);

  const move = (delta: number) => {
    const next = Math.min(items.length - 1, Math.max(0, active + delta));
    setActive(next);
    scrollToIndex(next);
  };

  const pick = (it: LogListItem) => onSelect(it.row, it.repeat);
  const onKeyDown = (e: React.KeyboardEvent<HTMLDivElement>) => {
    if (e.key === 'j' || e.key === 'ArrowDown') { e.preventDefault(); move(1); }
    else if (e.key === 'k' || e.key === 'ArrowUp') { e.preventDefault(); move(-1); }
    else if (e.key === 'PageDown') { e.preventDefault(); move(Math.floor(height / rowH)); }
    else if (e.key === 'PageUp') { e.preventDefault(); move(-Math.floor(height / rowH)); }
    else if (e.key === 'Home') { e.preventDefault(); move(-items.length); }
    else if (e.key === 'End') { e.preventDefault(); move(items.length); }
    else if ((e.key === 'Enter' || e.key === ' ') && items[active]) { e.preventDefault(); pick(items[active]); }
  };

  if (items.length === 0) {
    return <div className="xp-logbox" style={{ height: 'auto', minHeight: 120 }}><p className="xp-muted" style={{ padding: 16, margin: 0 }}>{emptyText}</p></div>;
  }

  const visible = items.slice(start, end);
  return (
    <div style={{ position: 'relative' }}>
      <div ref={boxRef} className="xp-logbox" style={{ height }} role="grid" aria-label={label} aria-rowcount={items.length} tabIndex={0}
        aria-activedescendant={items[active] ? `xp-lr-${items[active].row.id}` : undefined}
        onKeyDown={onKeyDown}
        onScroll={(e) => {
          const el = e.currentTarget;
          setScrollTop(el.scrollTop);
          if (onNearEnd && el.scrollTop + height > el.scrollHeight - rowH * 10) onNearEnd();
        }}>
        <div style={{ height: items.length * rowH, position: 'relative' }} role="rowgroup">
          {visible.map((it, k) => {
            const i = start + k;
            const r = it.row;
            const host = hostNames?.[r.instanceId];
            return (
              <div key={r.id} id={`xp-lr-${r.id}`} role="row" aria-rowindex={i + 1} aria-selected={selectedId === r.id || (i === active && selectedId == null)}
                className="xp-logrow" data-sev={r.severity} data-wrap={wrap} style={{ top: i * rowH, height: rowH, boxShadow: i === active ? 'inset 0 0 0 1px color-mix(in srgb, var(--xp-series-1) 60%, transparent)' : undefined }}
                onClick={() => { setActive(i); pick(it); }}>
                <span role="gridcell" className="ts">{formatClock(r.ts, true)}</span>
                <span role="gridcell"><SeverityBadge severity={r.severity} /></span>
                <span role="gridcell" className="svc" title={[r.service, r.container ? `container ${r.container}` : null, host ? `${host} (${r.instanceId})` : r.instanceId].filter(Boolean).join(' · ')}>
                  <span>{r.service || r.container || (r.containerId ? r.containerId.slice(0, 12) : '')}</span><small>{host ?? r.instanceId}</small>
                </span>
                <span role="gridcell" className="body">
                  <LogMessage row={r} whole={wrap} />
                  {it.repeat && <em className="xp-logrow__rep" title={repeatText(it.repeat)}>×{it.repeat.count}<span className="xp-sr"> lines like this</span></em>}
                </span>
              </div>
            );
          })}
        </div>
      </div>
      {followTop && scrollTop > rowH * 3 && (
        <button type="button" className="xp-btn xp-btn--primary" style={{ position: 'absolute', right: 16, top: 12 }} onClick={() => { if (boxRef.current) boxRef.current.scrollTop = 0; setActive(0); }}>Jump to latest</button>
      )}
    </div>
  );
};
