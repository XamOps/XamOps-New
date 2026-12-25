import React from 'react';
import { Icon } from '@iconify/react';
import { BUCKETS, type StateBucket } from './plainState';
import { INPUT } from './theme';
export interface FilterValues {
  region: string;
  /** A plain-state bucket id, or {@link REMOVED_FILTER}. Empty is All. */
  state: string;
  q: string;
}
export const EMPTY_FILTERS: FilterValues = { region: '', state: '', q: '' };
/** The State filter value for groups removed from AWS; they are hidden from the table until it is chosen. */
export const REMOVED_FILTER = 'removed';
const VALID = new Set<string>([...BUCKETS.filter(b => b.id !== 'all').map(b => b.id), REMOVED_FILTER]);
/** A `state` URL value the filter knows; anything else (an old raw state, a typo) is ignored. */
export const parseStateFilter = (raw: string | null): string => (raw && VALID.has(raw) ? raw : '');
interface FiltersProps {
  values: FilterValues;
  locations: string[];
  locationLabel: string;
  onChange: (next: FilterValues) => void;
  /** Rows per bucket, for the counts on the segments. */
  counts: Record<StateBucket | 'all', number>;
}
/**
 * The Groups tab filter: five plain states with counts (All, Saving, Needs attention, Starting, Not managed, Not
 * supported), "Removed from AWS" when there are such groups, a region select and search. In the URL query string.
 */
export const Filters: React.FC<FiltersProps> = ({ values, locations, locationLabel, onChange, counts }) => {
  const set = (patch: Partial<FilterValues>) => onChange({ ...values, ...patch });
  const current = values.state || 'all';
  const segs = [...BUCKETS, ...(counts.removed > 0 ? [{ id: 'removed' as const, label: 'Removed from AWS' }] : [])];
  return (
    <div role="search" className="mb-4 flex flex-wrap items-center gap-3">
      <div role="group" aria-label="State" className="inline-flex overflow-hidden rounded-md border border-neutral-300 bg-white">
        {segs.map(b => {
          const n = counts[b.id as StateBucket | 'all'] ?? 0;
          const on = current === b.id;
          return (
            <button
              key={b.id}
              type="button"
              aria-pressed={on}
              onClick={() => set({ state: b.id === 'all' ? '' : b.id })}
              className={`h-9 border-r border-neutral-200 px-3 text-[13px] font-semibold last:border-r-0 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-neutral-900 ${
                on ? 'bg-neutral-900 text-white' : 'text-neutral-900 hover:bg-neutral-100'
              }`}
            >
              {b.label} <span className={on ? 'text-neutral-300' : 'text-neutral-500'}>{n}</span>
            </button>
          );
        })}
      </div>
      <label className="flex items-center gap-2 text-[12px] font-medium text-neutral-600">
        {locationLabel}
        <select value={values.region} onChange={e => set({ region: e.target.value })} className={`${INPUT} h-9 cursor-pointer py-0`}>
          <option value="">All</option>
          {locations.map(l => (
            <option key={l} value={l}>
              {l}
            </option>
          ))}
        </select>
      </label>
      <label className="relative ml-auto">
        <span className="sr-only">Search</span>
        <Icon icon="mdi:magnify" width={14} aria-hidden="true" className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-neutral-500" />
        <input type="search" placeholder="Search groups" className={`${INPUT} h-9 w-56 py-0 pl-8`} value={values.q} onChange={e => set({ q: e.target.value })} />
      </label>
    </div>
  );
};
export default Filters;
