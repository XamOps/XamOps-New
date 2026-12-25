import React from 'react';
import { ChevronIcon, FAINT, INK, MUTED } from '../Accounts/kit';

export interface Column<T> {
  key: string;
  header: string;
  cell: (row: T) => React.ReactNode;
  /** Hidden below this breakpoint, so the table stays readable on a narrow screen. */
  hideBelow?: 'md' | 'lg';
  className?: string;
}

interface ConnectionsTableProps<T> {
  rows: T[];
  columns: Column<T>[];
  rowKey: (row: T) => string;
  /** The row's name for its open button, read by screen readers. */
  rowLabel: (row: T) => string;
  onOpen: (row: T) => void;
  selectedKey?: string | null;
  loading?: boolean;
  empty: React.ReactNode;
  caption: string;
}

const HIDE: Record<'md' | 'lg', string> = { md: 'hidden md:table-cell', lg: 'hidden lg:table-cell' };

/**
 * One row per connection; clicking anywhere on a row opens its details. The first cell holds a real
 * button, so the rows are reachable by keyboard and named for screen readers.
 */
export function ConnectionsTable<T>({
  rows, columns, rowKey, rowLabel, onOpen, selectedKey, loading, empty, caption,
}: ConnectionsTableProps<T>) {
  if (!loading && rows.length === 0) return <div className="rounded border border-[#e4e4e4]">{empty}</div>;
  return (
    // relative: the screen-reader-only caption and header text are absolutely positioned, and without
    // it they escape this scroll box and widen the whole page on a narrow screen.
    <div className="relative overflow-x-auto rounded border border-[#e4e4e4]">
      <table className="w-full border-collapse text-left">
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr>
            {columns.map((c) => (
              <th
                key={c.key}
                scope="col"
                className={`whitespace-nowrap border-b border-[#e4e4e4] bg-[#fafafa] px-3 py-2 text-[12px] font-semibold ${MUTED} ${c.hideBelow ? HIDE[c.hideBelow] : ''}`}
              >
                {c.header}
              </th>
            ))}
            <th scope="col" className="w-8 border-b border-[#e4e4e4] bg-[#fafafa]"><span className="sr-only">Open</span></th>
          </tr>
        </thead>
        <tbody>
          {loading
            ? [0, 1, 2].map((i) => (
                <tr key={i}>
                  <td colSpan={columns.length + 1} className="border-b border-[#e4e4e4] px-3 py-3 last:border-b-0">
                    <span className="block h-5 animate-pulse rounded bg-[#f3f3f3] motion-reduce:animate-none" />
                  </td>
                </tr>
              ))
            : rows.map((row) => {
                const key = rowKey(row);
                const selected = key === selectedKey;
                return (
                  <tr
                    key={key}
                    onClick={() => onOpen(row)}
                    className={`cursor-pointer [&:last-child>td]:border-b-0 ${selected ? 'bg-[#f3f3f3]' : 'hover:bg-[#fafafa]'}`}
                  >
                    {columns.map((c, i) => (
                      <td
                        key={c.key}
                        className={`border-b border-[#e4e4e4] px-3 py-2.5 align-middle text-[13.5px] ${INK} ${c.hideBelow ? HIDE[c.hideBelow] : ''} ${c.className ?? ''}`}
                      >
                        {i === 0 ? (
                          <button
                            type="button"
                            aria-label={`${rowLabel(row)}, open details`}
                            className="block w-full rounded-sm text-left hover:!transform-none hover:!shadow-none focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1f4fd1]"
                          >
                            {c.cell(row)}
                          </button>
                        ) : (
                          c.cell(row)
                        )}
                      </td>
                    ))}
                    <td className={`border-b border-[#e4e4e4] pr-2 text-right ${FAINT}`}>
                      <ChevronIcon className="inline-block" />
                    </td>
                  </tr>
                );
              })}
        </tbody>
      </table>
    </div>
  );
}

/** Provider tag, then the name with a smaller second line. */
export const NameCell: React.FC<{ tag: React.ReactNode; name: string; sub?: React.ReactNode }> = ({ tag, name, sub }) => (
  <span className="flex min-w-0 items-center gap-2">
    {tag}
    <span className="min-w-0">
      <span className={`block truncate font-semibold ${INK}`}>{name}</span>
      {sub && <span className={`block truncate text-[12px] font-normal ${FAINT}`}>{sub}</span>}
    </span>
  </span>
);
