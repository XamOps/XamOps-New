import React from 'react';
import type { GroupRow } from '../../../api/autospottingApi';
import { isManagedRow } from './savingsPause';
import { FALLBACK_WAIT_TEXT, plainStateOf, type RowAction } from './plainState';
import { StateDot } from './StateBadge';
import ShortName from './ShortName';
import { BTN_PRIMARY, BTN_SECONDARY, CARD, CARD_TITLE, MUTED } from './theme';
/** The groups that need the customer: Paused, On-Demand for now and Needs attention. One sentence and one button each. */
export function attentionRows(rows: GroupRow[]): GroupRow[] {
  return rows.filter(r => isManagedRow(r) && plainStateOf(r).bucket === 'attention');
}
const AttentionList: React.FC<{ rows: GroupRow[]; onAction: RowAction; onOpen: (row: GroupRow) => void }> = ({ rows, onAction, onOpen }) => {
  const items = attentionRows(rows);
  const managed = rows.filter(isManagedRow);
  const allSaving = managed.length > 0 && managed.every(r => plainStateOf(r).bucket === 'saving');
  return (
    <section aria-label="Needs your attention" className={`${CARD} h-full p-5`}>
      <p className={CARD_TITLE}>Needs your attention</p>
      {items.length === 0 ? (
        <p className={`mt-3 text-[13px] ${MUTED}`} data-testid="attention-empty">
          {allSaving ? 'Nothing needs you. Every managed group is saving.' : managed.length === 0 ? 'Nothing needs you. No group is managed yet.' : 'Nothing needs you right now.'}
        </p>
      ) : (
        <ul className="mt-3 divide-y divide-neutral-100">
          {items.map(r => {
            const plain = plainStateOf(r);
            const next = plain.next;
            const text = r.state === 'FALLBACK' || r.stateView?.state === 'FALLBACK' ? FALLBACK_WAIT_TEXT : plain.reason;
            return (
              <li key={r.id ?? `${r.location}/${r.groupKey}`} className="flex items-start gap-3 py-3" data-testid="attention-item">
                <span className="mt-1.5"><StateDot dot={plain.dot} /></span>
                <div className="min-w-0 flex-1">
                  <button type="button" onClick={() => onOpen(r)} className="max-w-full rounded text-left text-indigo-700 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-600">
                    <ShortName name={r.name} />
                  </button>
                  <p className="mt-0.5 text-[13px] text-neutral-600">{`${plain.label}. ${text}`}</p>
                </div>
                {next && (
                  <button type="button" onClick={() => onAction(r, next)} className={`shrink-0 ${next.primary ? BTN_PRIMARY : BTN_SECONDARY}`}>
                    {next.label}
                  </button>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </section>
  );
};
export default AttentionList;
