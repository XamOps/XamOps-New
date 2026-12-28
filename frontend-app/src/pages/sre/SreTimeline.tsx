import React from 'react';
import { formatTime } from './SreBits';
import { foldedLabel, foldTimeline, TimelineEntry } from './sreModel';

/**
 * An incident's events, oldest first, with repeated alert events folded into one expandable line.
 * `limit` keeps only the most recent rows (the list's expanded row).
 */
export const FoldedTimeline: React.FC<{ entries: TimelineEntry[] | null | undefined; dark?: boolean; limit?: number }> = ({ entries, limit }) => {
  const kind = 'xp-muted xp-t-xs uppercase';
  const all = foldTimeline(entries);
  const rows = limit !== undefined && all.length > limit ? all.slice(all.length - limit) : all;
  if (rows.length === 0) return <p className="xp-muted xp-t-md">No events yet.</p>;
  return (
    <ol className="space-y-1.5 xp-t-md">
      {rows.map((row, i) => row.type === 'event' ? (
        <li key={i} className="flex flex-wrap gap-x-3">
          <span className="whitespace-nowrap xp-muted">{formatTime(row.entry.ts)}</span>
          <span className={`${kind} pt-0.5`}>{row.entry.kind}</span>
          <span>{row.entry.text}</span>
        </li>
      ) : (
        <li key={i}>
          <details>
            <summary className="cursor-pointer">
              <span className={`${kind} mr-2`}>{row.kind}</span>
              {foldedLabel(row)}
            </summary>
            <ol className="mt-1 ml-4 space-y-1">
              {row.entries.map((e, j) => (
                <li key={j} className="flex flex-wrap gap-x-3">
                  <span className="whitespace-nowrap xp-muted">{formatTime(e.ts)}</span>
                  <span>{e.text}</span>
                </li>
              ))}
            </ol>
          </details>
        </li>
      ))}
    </ol>
  );
};
