import React from 'react';
import type { AnalyticsInsights, GroupRow } from '../../../api/autospottingApi';
import { isManagedRow } from './savingsPause';
import ShortName from './ShortName';
import { CARD, CARD_TITLE, MUTED } from './theme';
/** Spot share by group: name, bar and %. Live counts of managed groups only; a group with no counts is listed as Not tracked. */
const SpotShareList: React.FC<{ rows: GroupRow[]; insights: AnalyticsInsights | null | undefined }> = ({ rows, insights }) => {
  const counts = new Map((insights?.groups ?? []).map(g => [g.groupId, g]));
  const managed = rows.filter(isManagedRow);
  return (
    <section aria-label="Spot share by group" className={`${CARD} p-5`}>
      <p className={CARD_TITLE}>Spot share by group</p>
      {managed.length === 0 ? (
        <p className={`mt-3 text-[13px] ${MUTED}`}>No group is managed yet.</p>
      ) : (
        <ul className="mt-3 grid gap-x-10 gap-y-3 md:grid-cols-2">
          {managed.map(r => {
            const g = r.id ? counts.get(r.id) : undefined;
            const spot = g?.spotNow ?? null;
            const od = g?.onDemandNow ?? null;
            const total = spot !== null && od !== null ? spot + od : 0;
            const pct = total > 0 && spot !== null ? Math.round((spot / total) * 100) : null;
            return (
              <li key={r.id ?? `${r.location}/${r.groupKey}`} data-testid="spot-share-item">
                <div className="flex items-center justify-between gap-3 text-[13px]">
                  <ShortName name={r.name} max={26} />
                  <span className="shrink-0 font-semibold tabular-nums">{pct === null ? <span className={MUTED}>Not tracked</span> : `${pct}%`}</span>
                </div>
                <div className="mt-1.5 h-1 w-full rounded-sm bg-neutral-200" role="img" aria-label={pct === null ? 'Not tracked' : `${pct} percent on Spot`}>
                  <div className="h-1 rounded-sm bg-green-600" style={{ width: `${pct ?? 0}%` }} />
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
};
export default SpotShareList;
