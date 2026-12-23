import React, { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import { Plus, Search, X } from 'lucide-react';
import {
  clearDimension, setMode, setValues, toggleValue, type FilterDimension, type FilterMode, type FilterState,
} from '../../../utils/xampulse/listFilters';

/** The space kept between a shifted panel and the edges of its visible area. */
const EDGE = 16;

/** The nearest ancestor that clips its content sideways, or null when only the viewport does. */
function clippingParent(el: HTMLElement): HTMLElement | null {
  for (let p = el.parentElement; p && p !== document.body; p = p.parentElement) {
    if (/auto|scroll|hidden|clip/.test(getComputedStyle(p).overflowX)) return p;
  }
  return null;
}

/** One dimension's values: a search over the labels, Include / Exclude, "Select all" and a checkbox per value. */
const ValuePane: React.FC<{ dimension: FilterDimension; filters: FilterState; onChange: (next: FilterState) => void; emptyText: string }> = ({ dimension, filters, onChange, emptyText }) => {
  const [query, setQuery] = useState('');
  const { key, label, options, mono, includeOnly } = dimension;
  const mode: FilterMode = filters[key]?.mode ?? 'include';
  const selected = filters[key]?.values ?? [];
  const needle = query.trim().toLowerCase();
  const visible = needle ? options.filter((o) => `${o.label} ${o.detail ?? ''}`.toLowerCase().includes(needle)) : options;
  const allChecked = visible.length > 0 && visible.every((o) => selected.includes(o.value));
  const onSelectAll = () => {
    const shown = visible.map((o) => o.value);
    onChange(setValues(filters, key, allChecked ? selected.filter((v) => !shown.includes(v)) : [...selected, ...shown]));
  };

  return (
    <div className="xp-af__pane">
      <div className="xp-af__head">
        <div className="xp-af__search">
          <Search size={13} strokeWidth={1.75} aria-hidden="true" />
          <input className="xp-input" aria-label={`Search ${label.toLowerCase()} values`} placeholder="Search" value={query} onChange={(e) => setQuery(e.target.value)} autoFocus />
        </div>
        {!includeOnly && (
          <select className="xp-select" aria-label="Include or exclude" value={mode} onChange={(e) => onChange(setMode(filters, key, e.target.value as FilterMode))}>
            <option value="include">Include</option>
            <option value="exclude">Exclude</option>
          </select>
        )}
      </div>
      <div className="xp-af__list">
        {visible.length > 0 && (
          <div className="xp-af__all">
            <label className="xp-af__row"><input type="checkbox" checked={allChecked} onChange={onSelectAll} />Select all</label>
            {selected.length > 0 && <button type="button" className="xp-linkbtn" onClick={() => onChange(clearDimension(filters, key))}>Clear</button>}
          </div>
        )}
        {visible.length === 0 ? <p className="xp-af__none">{options.length ? 'No matches' : emptyText}</p> : (
          <ul aria-label={`${label} values`}>
            {visible.map((o) => (
              <li key={o.value}>
                <label className={o.detail ? 'xp-af__row xp-af__row--two' : 'xp-af__row'}>
                  <input type="checkbox" checked={selected.includes(o.value)} onChange={() => onChange(toggleValue(filters, key, o.value))} />
                  {o.detail ? (
                    // The space keeps the two lines apart in the checkbox's accessible name; the column layout hides it.
                    <span className="xp-af__text">
                      <span className="xp-af__label" title={o.label}>{o.label}</span>{' '}
                      <span className="xp-af__detail" title={o.detail}>{o.detail}</span>
                    </span>
                  ) : <span className="xp-af__label" data-mono={mono ? 'true' : undefined} title={o.label}>{o.label}</span>}
                  <span className="xp-af__count">{o.count.toLocaleString()}</span>
                </label>
              </li>
            ))}
          </ul>
        )}
      </div>
    </div>
  );
};

/** "Field: value" for a chip; exclusions read "Field is not value", and more than one value adds "+N". */
function chipText(dimension: FilterDimension, mode: FilterMode, values: readonly string[]): { short: string; full: string } {
  const labels = values.map((v) => dimension.options.find((o) => o.value === v)?.label ?? v);
  const lead = `${dimension.label}${mode === 'exclude' ? ' is not' : ':'}`;
  return { short: `${labels[0]}${labels.length > 1 ? ` +${labels.length - 1}` : ''}`, full: `${lead} ${labels.join(', ')}` };
}

/** An entry in the left list whose right pane the page draws itself (the Logs page's Date range). */
export interface AddFilterPane {
  key: string;
  label: string;
  /** Shown as the badge when above 0. */
  count?: number;
  /** Draws the pane; `close` shuts the popover. */
  render: (close: () => void) => React.ReactNode;
}

/**
 * "+ Add filter": a two-pane popover, the XamPulse take on the XamLens "More filters" panel. The left list holds the
 * dimensions with a badge of selected values, the first one chosen on open; the right pane holds that dimension's
 * values. Each dimension with values shows as a removable chip after the button, then "Clear filters".
 *
 * Closes on an outside click and on Escape (focus goes back to the button). The panel opens under the button; when
 * that runs past the right edge of its visible area (the nearest clipping container, clipped to the viewport) it moves
 * left until EDGE is free. The search box's autofocus can scroll that container sideways before the panel is placed,
 * so the placement puts its scrollLeft back first.
 */
export const AddFilter: React.FC<{
  dimensions: FilterDimension[];
  filters: FilterState;
  onChange: (next: FilterState) => void;
  disabled?: boolean;
  /** Off when the page shows the selections itself (the Logs page's query chips). */
  chips?: boolean;
  /** What the value pane says when a dimension has no values at all. */
  emptyText?: string;
  /** A value list sized to 10 values, then a scroll bar, for dimensions with many values (the Logs page lists every value in use). */
  tall?: boolean;
  /** Extra entries after the dimensions, each with a pane the page draws. */
  panes?: AddFilterPane[];
}> = ({ dimensions, filters, onChange, disabled, chips: showChips = true, emptyText = 'Nothing on this page to filter by', tall, panes = [] }) => {
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState<string | null>(null);
  const [shift, setShift] = useState(0);
  const wrapper = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLDivElement>(null);
  const scrollLeftAtOpen = useRef(0);
  const panelId = useId();
  const currentPane = panes.find((p) => p.key === active);
  const current = currentPane ? undefined : dimensions.find((d) => d.key === active) ?? dimensions[0];
  const shownPane = currentPane ?? (current ? undefined : panes[0]);
  const close = () => { setOpen(false); trigger.current?.focus(); };

  useEffect(() => {
    if (!open) return undefined;
    const onDown = (e: MouseEvent) => { if (wrapper.current && !wrapper.current.contains(e.target as Node)) setOpen(false); };
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.stopPropagation();
      setOpen(false);
      trigger.current?.focus();
    };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    return () => { document.removeEventListener('mousedown', onDown); document.removeEventListener('keydown', onKey); };
  }, [open]);

  // Before paint, so a shifted panel never shows at its first place.
  useLayoutEffect(() => {
    const viewport = document.documentElement.clientWidth;
    if (!open || !panel.current || !wrapper.current || viewport === 0) { setShift(0); return; }
    let minX = 0;
    let maxX = viewport;
    const clip = clippingParent(wrapper.current);
    if (clip) {
      if (clip.scrollLeft !== scrollLeftAtOpen.current) clip.scrollLeft = scrollLeftAtOpen.current;
      const box = clip.getBoundingClientRect();
      minX = Math.max(minX, box.left + clip.clientLeft);
      maxX = Math.min(maxX, box.left + clip.clientLeft + clip.clientWidth);
    }
    const left = wrapper.current.getBoundingClientRect().left;
    const right = left + panel.current.offsetWidth;
    setShift(right <= maxX - EDGE ? 0 : Math.max(minX + EDGE - left, maxX - EDGE - right));
  }, [open]);

  const toggleOpen = () => {
    if (!open) {
      setActive(null);
      const clip = wrapper.current && clippingParent(wrapper.current);
      scrollLeftAtOpen.current = clip ? clip.scrollLeft : 0;
    }
    setOpen(!open);
  };

  const chips = !showChips ? [] : dimensions.filter((d) => (filters[d.key]?.values.length ?? 0) > 0);

  return <>
    <div className={tall ? 'xp-af xp-af--tall' : 'xp-af'} ref={wrapper}>
      <button ref={trigger} type="button" className="xp-btn xp-btn--ghost" aria-expanded={open} aria-haspopup="dialog"
        aria-controls={open ? panelId : undefined} onClick={toggleOpen} disabled={disabled}>
        <Plus size={14} aria-hidden="true" />Add filter
      </button>
      {open && (
        <div ref={panel} id={panelId} className="xp-af__panel" role="dialog" aria-label="Add filter" style={shift === 0 ? undefined : { left: shift }}>
          <ul className="xp-af__dims" aria-label="Filter by">
            {dimensions.map((d) => {
              const count = filters[d.key]?.values.length ?? 0;
              return (
                <li key={d.key}>
                  <button type="button" aria-pressed={d.key === current?.key} onClick={() => setActive(d.key)}>
                    <span className="xp-af__dim">{d.label}</span>
                    {count > 0 && <span className="xp-af__badge" aria-label={`${count} selected`}>{count}</span>}
                  </button>
                </li>
              );
            })}
            {panes.map((p) => (
              <li key={p.key}>
                <button type="button" aria-pressed={p.key === shownPane?.key} onClick={() => setActive(p.key)}>
                  <span className="xp-af__dim">{p.label}</span>
                  {(p.count ?? 0) > 0 && <span className="xp-af__badge" aria-label={`${p.count} selected`}>{p.count}</span>}
                </button>
              </li>
            ))}
          </ul>
          {current && <ValuePane key={current.key} dimension={current} filters={filters} onChange={onChange} emptyText={emptyText} />}
          {shownPane && <div key={shownPane.key} className="xp-af__pane">{shownPane.render(close)}</div>}
        </div>
      )}
    </div>
    {chips.length > 0 && (
      <ul className="xp-af-chips" aria-label="Active filters">
        {chips.map((d) => {
          const { mode, values } = filters[d.key];
          const text = chipText(d, mode, values);
          return (
            <li key={d.key} className="xp-af-chip" title={text.full}>
              <span><b>{d.label}{mode === 'exclude' ? ' is not' : ':'}</b> <span data-mono={d.mono ? 'true' : undefined}>{text.short}</span></span>
              <button type="button" aria-label={`Remove ${d.label} filter`} onClick={() => onChange(clearDimension(filters, d.key))}><X size={12} aria-hidden="true" /></button>
            </li>
          );
        })}
        <li><button type="button" className="xp-linkbtn xp-af-clear" onClick={() => onChange({})}>Clear filters</button></li>
      </ul>
    )}
  </>;
};
