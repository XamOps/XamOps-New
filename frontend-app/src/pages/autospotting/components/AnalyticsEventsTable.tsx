/**
 * The Analytics "Events" sub-tab: the received events for the range, 25 per page with Previous and Next. Times
 * are IST. Clicking a row opens its full details. "Type not recorded" and "No instance (launch failed)" are muted: they say the value was not recorded.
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
  const [openId, setOpenId] = useState<number | null>(null);
  useEffect(() => setPage(0), [from, to, accountId]);
  useEffect(() => setOpenId(null), [page, from, to, accountId]);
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
            {items.map(e => {
              const open = openId === e.id;
              return (
                <React.Fragment key={e.id}>
                  <tr className={`${TR} cursor-pointer`} onClick={() => setOpenId(open ? null : e.id)}>
                    <td className={TD}>
                      <button
                        type="button"
                        aria-expanded={open}
                        aria-label={`Details of ${e.outcome} at ${istText(e.occurredAt)}`}
                        onClick={ev => { ev.stopPropagation(); setOpenId(open ? null : e.id); }}
                        className="rounded text-left hover:text-indigo-700 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300"
                      >
                        {istText(e.occurredAt)}
                      </button>
                    </td>
                    <td className={TD}>{e.groupKey}</td>
                    <td className={TD}>{e.outcome}</td>
                    <td className={TD}>{e.instanceId ?? ''}</td>
                    <td className={TD}><Cell value={e.instanceType} /></td>
                    <td className={TD}><Cell value={e.zone} /></td>
                  </tr>
                  {open && (
                    <tr className="bg-indigo-50/40">
                      <td colSpan={6} className={`${TD} text-[12px]`}>
                        <dl role="region" aria-label="Event details" className="grid grid-cols-2 gap-x-6 gap-y-1 sm:grid-cols-4">
                          {([
                            ['Event type', e.eventType],
                            ['Outcome', e.outcome],
                            ['Time (IST)', istText(e.occurredAt)],
                            ['Group', e.groupKey],
                            ['Instance', e.instanceId ?? 'None'],
                            ['Instance type', e.instanceType ?? 'Type not recorded'],
                            ['Zone', e.zone ?? 'Zone not recorded'],
                            ['Lifecycle', e.lifecycle ?? 'Not recorded'],
                            ['Source', e.source],
                          ] as const).map(([k, v]) => (
                            <div key={k}>
                              <dt className={`text-[11px] font-semibold uppercase tracking-wide ${MUTED}`}>{k}</dt>
                              <dd><Cell value={v} /></dd>
                            </div>
                          ))}
                        </dl>
                      </td>
                    </tr>
                  )}
                </React.Fragment>
              );
            })}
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
