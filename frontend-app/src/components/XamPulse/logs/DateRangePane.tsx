import React, { useState } from 'react';

/** The widest window the server answers interactively (xampulse.limits.max-range-days). */
export const MAX_RANGE_DAYS = 30;
const DAY = 86_400_000;

/** An ISO instant as a `datetime-local` value (local time, to the minute). */
export function toLocalInput(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
}

/** A `datetime-local` value (read as local time) as epoch ms, or NaN. */
export function fromLocalInput(value: string): number {
  return value ? new Date(value).getTime() : Number.NaN;
}

/** Why a From / To pair cannot be applied, or null when it can. */
export function rangeProblem(fromMs: number, toMs: number): string | null {
  if (Number.isNaN(fromMs) || Number.isNaN(toMs)) return 'Pick both a start and an end.';
  if (toMs <= fromMs) return 'The end must be after the start.';
  if (toMs - fromMs > MAX_RANGE_DAYS * DAY) return `Pick at most ${MAX_RANGE_DAYS} days.`;
  return null;
}

/** Midnight to midnight (local) of the day `offset` days from today. */
function dayRange(offset: number): [number, number] {
  const start = new Date();
  start.setHours(0, 0, 0, 0);
  start.setDate(start.getDate() + offset);
  const end = new Date(start);
  end.setDate(end.getDate() + 1);
  return [start.getTime(), end.getTime()];
}

/**
 * The "Date" pane of the Logs page's "Add filter": a From / To window in local time that replaces the page's relative
 * range (the top bar then shows "Custom range", whose cross goes back to a relative range, as "Reset" here does).
 */
export const DateRangePane: React.FC<{
  from: string;
  to: string;
  custom: boolean;
  onApply: (fromIso: string, toIso: string) => void;
  onReset: () => void;
}> = ({ from, to, custom, onApply, onReset }) => {
  const [start, setStart] = useState(() => toLocalInput(from));
  const [end, setEnd] = useState(() => toLocalInput(to));
  const [tried, setTried] = useState(false);
  const problem = rangeProblem(fromLocalInput(start), fromLocalInput(end));
  const apply = (a: number, b: number) => onApply(new Date(a).toISOString(), new Date(b).toISOString());
  const pickDay = (offset: number) => { const [a, b] = dayRange(offset); setStart(toLocalInput(new Date(a).toISOString())); setEnd(toLocalInput(new Date(b).toISOString())); apply(a, b); };

  return (
    <form className="xp-af__date" onSubmit={(e) => { e.preventDefault(); setTried(true); if (!problem) apply(fromLocalInput(start), fromLocalInput(end)); }}>
      <div className="xp-row" role="group" aria-label="Quick dates">
        <button type="button" className="xp-btn xp-btn--sm" onClick={() => pickDay(0)}>Today</button>
        <button type="button" className="xp-btn xp-btn--sm" onClick={() => pickDay(-1)}>Yesterday</button>
      </div>
      <label className="xp-af__field">From
        <input className="xp-input" type="datetime-local" value={start} onChange={(e) => setStart(e.target.value)} />
      </label>
      <label className="xp-af__field">To
        <input className="xp-input" type="datetime-local" value={end} onChange={(e) => setEnd(e.target.value)} />
      </label>
      <p className="xp-af__hint">Local time · up to {MAX_RANGE_DAYS} days</p>
      {tried && problem && <p className="xp-err" role="alert">{problem}</p>}
      <div className="xp-row">
        <button type="submit" className="xp-btn xp-btn--primary xp-btn--sm">Apply</button>
        {custom && <button type="button" className="xp-linkbtn" onClick={onReset}>Reset to last 1h</button>}
      </div>
    </form>
  );
};
