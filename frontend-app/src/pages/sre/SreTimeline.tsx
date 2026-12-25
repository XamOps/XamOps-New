import React from 'react';
import { formatTime } from './SreBits';
import { foldedLabel, foldTimeline, TimelineEntry } from './sreModel';

/**
 * An incident's events, oldest first, with repeated alert events folded into one expandable line.
 * `limit` keeps only the most recent rows (the list's expanded row).
 */
export const FoldedTimeline: React.FC<{ entries: TimelineEntry[] | null | undefined; dark: boolean; limit?: number }> = ({ entries, dark, limit }) => {
  const ink = dark ? 'text-[rgba(255,255,255,0.9)]' : 'text-[rgba(0,0,0,0.88)]';
  const muted = dark ? 'text-[rgba(255,255,255,0.55)]' : 'text-[rgba(0,0,0,0.5)]';
  const all = foldTimeline(entries);
  const rows = limit !== undefined && all.length > limit ? all.slice(all.length - limit) : all;
  if (rows.length === 0) return <p className={`text-[13px] ${muted}`}>No events yet.</p>;
  return (
    <ol className="space-y-1.5 text-[13px]">
      {rows.map((row, i) => row.type === 'event' ? (
        <li key={i} className="flex flex-wrap gap-x-3">
          <span className={`whitespace-nowrap ${muted}`}>{formatTime(row.entry.ts)}</span>
          <span className={`uppercase text-[11px] pt-0.5 ${muted}`}>{row.entry.kind}</span>
          <span className={ink}>{row.entry.text}</span>
        </li>
      ) : (
        <li key={i}>
          <details>
            <summary className={`cursor-pointer ${ink}`}>
              <span className={`uppercase text-[11px] mr-2 ${muted}`}>{row.kind}</span>
              {foldedLabel(row)}
            </summary>
            <ol className="mt-1 ml-4 space-y-1">
              {row.entries.map((e, j) => (
                <li key={j} className="flex flex-wrap gap-x-3">
                  <span className={`whitespace-nowrap ${muted}`}>{formatTime(e.ts)}</span>
                  <span className={ink}>{e.text}</span>
                </li>
              ))}
            </ol>
          </details>
        </li>
      ))}
    </ol>
  );
};
