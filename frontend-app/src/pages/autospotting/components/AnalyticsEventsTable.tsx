/**
 * The Analytics "Events" sub-tab: the received events for the range, 25 per page with Previous and Next. Times
 * are IST. "Type not recorded" and "No instance (launch failed)" are muted: they say the value was not recorded.
 */
import React, { useEffect, useState } from 'react';
import { useAnalyticsEvents } from '../../../hooks/autospotting/useAnalyticsEvents';
import { BTN_PRIMARY, BTN_SECONDARY, CARD, CARD_TITLE, MUTED, Notice, TABLE, TD, TH, THEAD_ROW, TR } from './theme';
import { istText } from './AnalyticsInsightsPanel';

export const EVENTS_PAGE_SIZE = 25;
const NOT_RECORDED = new Set(['Type not recorded', 'Zone not recorded', 'No instance (launch failed)']);
const Cell: React.FC<{ value: string | null }> = ({ value }) =>
  value && NOT_RECORDED.has(value) ? <span className={`italic ${MUTED}`}>{value}</span> : <>{value ?? ''}</>;

const AnalyticsEventsTable: React.FC<{ accountId: number | null; from: string; to: string; onTotal?: (total: number) => void }> = ({
  accountId, from, to, onTotal,
}) => {
  const [page, setPage] = useState(0);
  useEffect(() => setPage(0), [from, to, accountId]);
  const q = useAnalyticsEvents(accountId, from, to, page, EVENTS_PAGE_SIZE);
  const total = q.data?.total;
  useEffect(() => {
    if (total !== undefined) onTotal?.(total);
  }, [total, onTotal]);
  if (q.isLoading) {
    return (
      <div role="status" aria-label="Loading events" className={`${CARD} space-y-3 p-5`}>
        {[0, 1, 2].map(i => <div key={i} className="h-4 animate-pulse rounded bg-[rgba(0,0,0,0.06)]" />)}
      </div>
    );
  }
  if (q.isError || !q.data) {
    return (
      <Notice tone="danger" role="alert" className="py-4">
        <p className="font-semibold">Couldn't load the events.</p>
        <button type="button" onClick={() => void q.refetch()} className={`mt-3 ${BTN_PRIMARY}`}>Retry</button>
      </Notice>
    );
  }
  const { items, size } = q.data;
  const first = items.length === 0 ? 0 : page * size + 1;
  const last = page * size + items.length;
  const hasNext = last < q.data.total;
  return (
    <div className={`${CARD} overflow-x-auto`}>
      <p className={`px-5 pt-4 ${CARD_TITLE}`}>Received events</p>
      {items.length === 0 ? (
        <p className={`px-5 py-4 text-[12px] ${MUTED}`}>No events in this range.</p>
      ) : (
        <table className={TABLE} aria-label="Received events">
          <thead>
            <tr className={THEAD_ROW}>
              <th scope="col" className={TH}>Time (IST)</th>
              <th scope="col" className={TH}>Group</th>
              <th scope="col" className={TH}>Event</th>
              <th scope="col" className={TH}>Instance</th>
              <th scope="col" className={TH}>Type</th>
              <th scope="col" className={TH}>Zone</th>
            </tr>
          </thead>
          <tbody>
            {items.map(e => (
              <tr key={e.id} className={TR}>
                <td className={TD}>{istText(e.occurredAt)}</td>
                <td className={TD}>{e.groupKey}</td>
                <td className={TD}>{e.outcome}</td>
                <td className={TD}>{e.instanceId ?? ''}</td>
                <td className={TD}><Cell value={e.instanceType} /></td>
                <td className={TD}><Cell value={e.zone} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <div className="flex flex-wrap items-center gap-3 border-t border-[rgba(0,0,0,0.06)] px-5 py-3 text-[12px]">
        <span aria-live="polite" className={MUTED}>{`Showing ${first} to ${last} of ${q.data.total}`}</span>
        {q.data.capped && <span className={MUTED}>Only the newest 2000 events in this range are listed.</span>}
        <div className="ml-auto flex gap-2">
          <button type="button" className={BTN_SECONDARY} disabled={page === 0} onClick={() => setPage(p => Math.max(0, p - 1))}>Previous</button>
          <button type="button" className={BTN_SECONDARY} disabled={!hasNext} onClick={() => setPage(p => p + 1)}>Next</button>
        </div>
      </div>
    </div>
  );
};
export default AnalyticsEventsTable;
