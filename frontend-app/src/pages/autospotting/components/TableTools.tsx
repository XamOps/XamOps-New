import React from 'react';
import { Icon } from '@iconify/react';
import { BTN_SECONDARY, INPUT } from './theme';
export interface SelectFilter {
  id: string;
  label: string;
  value: string;
  options: Array<{ value: string; label: string }>;
  onChange: (v: string) => void;
}
/** Filters, search and "Export CSV" for the Events and Activity tables. */
const TableTools: React.FC<{
  filters: SelectFilter[];
  search: string;
  onSearch: (v: string) => void;
  onExport: () => void;
  exportDisabled?: boolean;
  /** Extra controls on the right, e.g. "Show codes". */
  children?: React.ReactNode;
}> = ({ filters, search, onSearch, onExport, exportDisabled, children }) => (
  <div role="search" className="flex flex-wrap items-center gap-3">
    {filters.map(f => (
      <label key={f.id} className="flex items-center gap-2 text-[12px] font-medium text-neutral-600">
        {f.label}
        <select value={f.value} onChange={e => f.onChange(e.target.value)} className={`${INPUT} h-9 cursor-pointer py-0`}>
          <option value="">All</option>
          {f.options.map(o => (
            <option key={o.value} value={o.value}>{o.label}</option>
          ))}
        </select>
      </label>
    ))}
    <label className="relative">
      <span className="sr-only">Search</span>
      <Icon icon="mdi:magnify" width={14} aria-hidden="true" className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-neutral-500" />
      <input type="search" placeholder="Search" value={search} onChange={e => onSearch(e.target.value)} className={`${INPUT} h-9 w-48 py-0 pl-8`} />
    </label>
    <div className="ml-auto flex items-center gap-2">
      {children}
      <button type="button" onClick={onExport} disabled={exportDisabled} className={BTN_SECONDARY}>
        <Icon icon="mdi:download" width={14} aria-hidden="true" />
        Export CSV
      </button>
    </div>
  </div>
);
export default TableTools;
