/**
 * The Insights "Events" sub-tab: the received events for the range, with filters (group, event type), search and a CSV
 * export, 25 per page. Filters and export work on the events loaded (the backend lists the newest 2000 of a range; the
 * note says so). Times are IST. Clicking a row opens its full details. "Type not recorded" and "No instance (launch
 * failed)" are muted: they say the value was not recorded.
 */
import React, { useEffect, useMemo, useState } from 'react';
import { useAllAnalyticsEvents } from '../../../hooks/autospotting/useAllAnalyticsEvents';
import { istText } from './AnalyticsInsightsPanel';
import TableTools from './TableTools';
import { downloadCsv, toCsv } from '../utils/csv';
import { BTN_PRIMARY, BTN_SECONDARY, CARD, CARD_TITLE, MUTED, Notice, TABLE, TD, TH, THEAD_ROW, TR } from './theme';
export const EVENTS_PAGE_SIZE = 25;
const NOT_RECORDED = new Set(['Type not recorded', 'Zone not recorded', 'No instance (launch failed)']);
const Cell: React.FC<{ value: string | null }> = ({ value }) =>
  value && NOT_RECORDED.has(value) ? <span className={`italic ${MUTED}`}>{value}</span> : <>{value ?? ''}</>;

const AnalyticsEventsTable: React.FC<{ accountId: number | null; from: string; to: string; onTotal?: (total: number) => void }> = ({
  accountId, from, to, onTotal,
}) => {
  const [page, setPage] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  const [group, setGroup] = useState('');
  const [type, setType] = useState('');
  const [search, setSearch] = useState('');
  const q = useAllAnalyticsEvents(accountId, from, to);
  const total = q.data?.total;
  useEffect(() => setPage(0), [from, to, accountId, group, type, search]);
  useEffect(() => setOpenId(null), [page, from, to, accountId, group, type, search]);
  useEffect(() => {
    if (total !== undefined) onTotal?.(total);
  }, [total, onTotal]);
  const all = q.data?.items ?? [];
  const items = useMemo(() => {
    const needle = search.trim().toLowerCase();
    return all.filter(e => {
      if (group && e.groupKey !== group) return false;
      if (type && e.eventType !== type) return false;
      if (needle && ![e.groupKey, e.eventType, e.outcome, e.instanceId, e.instanceType, e.zone].some(v => (v ?? '').toLowerCase().includes(needle))) return false;
      return true;
    });
  }, [all, group, type, search]);
  const groups = useMemo(() => [...new Set(all.map(e => e.groupKey))].sort(), [all]);
  const types = useMemo(() => [...new Set(all.map(e => e.eventType))].sort(), [all]);
  const exportCsv = () =>
    downloadCsv(
      `autospotting-events-${from}-to-${to}.csv`,
      toCsv(
        ['Time (IST)', 'Group', 'Event', 'Event type', 'Instance', 'Instance type', 'Zone', 'Lifecycle', 'Source'],
        items.map(e => [istText(e.occurredAt), e.groupKey, e.outcome, e.eventType, e.instanceId, e.instanceType, e.zone, e.lifecycle, e.source]),
      ),
    );
  if (q.isLoading) {
    return (
      <div role="status" aria-label="Loading events" className={`${CARD} space-y-3 p-5`}>
        {[0, 1, 2].map(i => <div key={i} className="h-4 animate-pulse rounded bg-neutral-100" />)}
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
  const size = EVENTS_PAGE_SIZE;
  const shown = items.slice(page * size, page * size + size);
  const first = shown.length === 0 ? 0 : page * size + 1;
  const last = page * size + shown.length;
  const hasNext = last < items.length;
  const loadedAll = all.length >= q.data.total;
  return (
    <div className={`${CARD} overflow-x-auto`}>
      <div className="flex flex-wrap items-center gap-3 px-5 pt-4">
        <p className={CARD_TITLE}>Received events</p>
        <div className="ml-auto min-w-0 flex-1">
          <TableTools
            filters={[
              { id: 'group', label: 'Group', value: group, onChange: setGroup, options: groups.map(g => ({ value: g, label: g })) },
              { id: 'type', label: 'Event', value: type, onChange: setType, options: types.map(t => ({ value: t, label: t })) },
            ]}
            search={search}
            onSearch={setSearch}
            onExport={exportCsv}
            exportDisabled={items.length === 0}
          />
        </div>
      </div>
      {shown.length === 0 ? (
        <p className={`px-5 py-4 text-[12px] ${MUTED}`}>{all.length === 0 ? 'No events in this range.' : 'No events match these filters.'}</p>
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
            {shown.map(e => {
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
                        className="rounded text-left hover:text-neutral-900 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900"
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
                    <tr className="bg-neutral-100">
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
      <div className="flex flex-wrap items-center gap-3 border-t border-neutral-100 px-5 py-3 text-[12px]">
        <span aria-live="polite" className={MUTED}>{`Showing ${first} to ${last} of ${items.length}`}</span>
        {(items.length !== all.length) && <span className={MUTED}>{`${all.length} events loaded.`}</span>}
        {(q.data.capped || !loadedAll) && (
          <span className={MUTED}>{`Filters and export cover the newest ${all.length} of ${q.data.total} events${q.data.capped ? ' (the page lists at most the newest 2000)' : ''}.`}</span>
        )}
        <div className="ml-auto flex gap-2">
          <button type="button" className={BTN_SECONDARY} disabled={page === 0} onClick={() => setPage(p => Math.max(0, p - 1))}>Previous</button>
          <button type="button" className={BTN_SECONDARY} disabled={!hasNext} onClick={() => setPage(p => p + 1)}>Next</button>
        </div>
      </div>
    </div>
  );
};
export default AnalyticsEventsTable;
