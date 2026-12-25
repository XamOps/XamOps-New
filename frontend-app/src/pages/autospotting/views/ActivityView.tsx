/**
 * Activity view (design-ux-ops.md section 2.2, plan-phase-14 task 14.2, PD-08, redesign): the account's audit rows,
 * newest first, one sentence per action with who and when (IST). The steps of one operation (FALLBACK QUEUED,
 * FALLBACK, FALLBACK_APPLIED, FALLBACK_ENTER, or ENABLE then OP_ENABLE_VERIFIED) show as one row that expands to every
 * audit row (F10). Codes, steps and ids sit behind "Show codes". Filter by group, outcome, search, and export CSV of
 * the rows loaded (the audit endpoint returns at most 200).
 */
import React, { useMemo, useState } from 'react';
import { useAudit } from '../../../hooks/autospotting/useAudit';
import { AutoSpottingApiError, type AuditEntry } from '../../../api/autospottingApi';
import { RANGE_OPTIONS, lastDays } from './dateRange';
import { IstTime } from '../components/IstTime';
import { auditSentence } from '../components/plainWords';
import { actorLabel } from '../components/timeline';
import TableTools from '../components/TableTools';
import { downloadCsv, toCsv } from '../utils/csv';
import { formatISTPrecise } from '../../../utils/timeUtils';
import { BTN_PRIMARY, BTN_SECONDARY, CARD, CARD_TITLE, EmptyState, MUTED, Notice, TABLE, TD, TH, THEAD_ROW, TR, rangeButtonClass } from '../components/theme';

const LIMIT = 200;

/** Outcome of an audit row in words: succeeded, failed, a dry run, or the stored word. */
function outcomeClass(outcome: string): string {
  const o = outcome.toUpperCase();
  if (o === 'SUCCESS' || o === 'SUCCEEDED' || o === 'OK') return 'success';
  if (o.includes('FAIL') || o.includes('ERROR') || o === 'DENIED' || o === 'REJECTED') return 'red';
  if (o === 'WOULD_DO') return 'dry';
  return 'other';
}

/** The operation an action belongs to: `OP_ENABLE_VERIFIED` and `ENABLE` are both ENABLE. */
export const actionFamily = (action: string): string => action.toUpperCase().replace(/^OP_/, '').split(/[ _]/)[0];
/** Steps of one operation are at most this far apart when the audit rows carry no operation id. */
const STEP_WINDOW_MS = 10 * 60 * 1000;
/** One row of the Activity table: the steps of one operation, newest first. */
export interface ActivityOperation { key: string; steps: AuditEntry[] }
const sameOp = (op: AuditEntry[], e: AuditEntry): boolean => {
  const head = op[0];
  if ((head.groupId ?? head.groupKey) !== (e.groupId ?? e.groupKey)) return false;
  if (head.operationId && e.operationId) return head.operationId === e.operationId;
  if (head.planId && e.planId && head.planId !== e.planId) return false;
  if (actionFamily(head.action) !== actionFamily(e.action)) return false;
  if (op.some(s => s.action === e.action && s.eventType === e.eventType)) return false;
  const last = op[op.length - 1];
  return Math.abs(Date.parse(last.occurredAt) - Date.parse(e.occurredAt)) <= STEP_WINDOW_MS;
};
/**
 * Group adjacent audit rows (newest first) into operations: same group, and the same operation id, or the
 * same action family within {@link STEP_WINDOW_MS} with no step (action and event type) repeated. Every audit row is kept.
 */
export function groupOperations(entries: AuditEntry[]): ActivityOperation[] {
  const ops: ActivityOperation[] = [];
  for (const e of entries) {
    const cur = ops[ops.length - 1];
    if (cur && sameOp(cur.steps, e)) cur.steps.push(e);
    else ops.push({ key: String(e.id), steps: [e] });
  }
  return ops;
}
const isFailure = (outcome: string): boolean => outcomeClass(outcome) === 'red';
const OUTCOMES = [
  { value: 'success', label: 'Worked' },
  { value: 'red', label: 'Failed' },
  { value: 'dry', label: 'Dry run' },
  { value: 'other', label: 'Other' },
];
const Codes: React.FC<{ e: AuditEntry }> = ({ e }) => (
  <span className="mt-0.5 block break-all font-mono text-[11px] text-neutral-500" data-testid="activity-codes">
    {[e.action, e.outcome, e.errorCode, e.eventType, e.operationId && `operation ${e.operationId}`, e.planId && `plan ${e.planId}`, e.actorRole]
      .filter(Boolean).join(' \u00b7 ')}
  </span>
);
const OperationRows: React.FC<{ op: ActivityOperation; showCodes: boolean }> = ({ op, showCodes }) => {
  const [open, setOpen] = useState(false);
  const newest = op.steps[0];
  const shown = op.steps.find(s => isFailure(s.outcome)) ?? newest;
  const multi = op.steps.length > 1;
  return (
    <>
      <tr className={TR}>
        <td className={`${TD} whitespace-nowrap font-mono text-[12px] ${MUTED}`}><IstTime value={newest.occurredAt} /></td>
        <td className={`${TD} font-mono text-[12px]`}>{newest.groupKey ?? ''}</td>
        <td className={`${TD} whitespace-normal`}>
          <span className={isFailure(shown.outcome) ? 'font-semibold text-red-700' : ''}>{auditSentence(shown)}</span>
          {multi && showCodes && (
            <button
              type="button"
              aria-expanded={open}
              onClick={() => setOpen(o => !o)}
              className="ml-2 rounded border border-neutral-300 bg-white px-1.5 py-0.5 text-[11px] font-semibold text-neutral-900 hover:bg-neutral-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900"
            >
              {`${op.steps.length} steps`}
            </button>
          )}
          {showCodes && <Codes e={shown} />}
        </td>
        <td className={`${TD} ${MUTED}`}>{actorLabel(newest.actorType, newest.actorRole)}</td>
      </tr>
      {multi && showCodes && open && [...op.steps].reverse().map(s => (
        <tr key={s.id} className="bg-neutral-50 text-[12px]" data-testid="activity-step">
          <td className={`${TD} whitespace-nowrap pl-8 font-mono ${MUTED}`}><IstTime value={s.occurredAt} /></td>
          <td className={`${TD} font-mono`}>{s.groupKey ?? ''}</td>
          <td className={`${TD} whitespace-normal`}>
            {auditSentence(s)}
            <Codes e={s} />
          </td>
          <td className={`${TD} ${MUTED}`}>{actorLabel(s.actorType, s.actorRole)}</td>
        </tr>
      ))}
    </>
  );
};
const ActivityView: React.FC<{ accountId: number | null; groupId?: string }> = ({ accountId, groupId }) => {
  const [days, setDays] = useState<number>(30);
  const [group, setGroup] = useState('');
  const [outcome, setOutcome] = useState('');
  const [search, setSearch] = useState('');
  const [showCodes, setShowCodes] = useState(false);
  const { from, to } = lastDays(days);
  const q = useAudit(accountId, { groupId, from, to, limit: LIMIT });
  const all = q.data ?? [];
  const entries = useMemo(() => {
    const needle = search.trim().toLowerCase();
    return all.filter(e => {
      if (group && e.groupKey !== group) return false;
      if (outcome && outcomeClass(e.outcome) !== outcome) return false;
      if (needle && ![e.groupKey, auditSentence(e), e.action, e.operationId].some(v => (v ?? '').toLowerCase().includes(needle))) return false;
      return true;
    });
  }, [all, group, outcome, search]);
  const groupKeys = useMemo(() => [...new Set(all.map(e => e.groupKey).filter((k): k is string => !!k))].sort(), [all]);
  if (accountId === null) {
    return <EmptyState icon="mdi:account-search-outline" title="Select an AWS account to see its activity." />;
  }
  const exportCsv = () =>
    downloadCsv(
      `autospotting-activity-${from}-to-${to}.csv`,
      toCsv(
        ['When (IST)', 'Group', 'What happened', 'By', 'Action', 'Outcome', 'Error code', 'Operation', 'Plan'],
        entries.map(e => [formatISTPrecise(e.occurredAt), e.groupKey, auditSentence(e), actorLabel(e.actorType, e.actorRole), e.action, e.outcome, e.errorCode, e.operationId, e.planId]),
      ),
    );
  let body: React.ReactNode;
  if (q.isLoading) {
    body = (
      <div role="status" aria-label="Loading activity" className={`${CARD} space-y-3 p-5`}>
        {[0, 1, 2].map(i => (
          <div key={i} className="h-4 animate-pulse rounded bg-neutral-100" />
        ))}
      </div>
    );
  } else if (q.isError || !q.data) {
    const requestId = q.error instanceof AutoSpottingApiError ? q.error.requestId : null;
    body = (
      <Notice tone="danger" role="alert" className="py-4">
        <p className="font-semibold">Couldn't load activity.</p>
        {requestId && <p className="mt-1">{`Request id ${requestId}`}</p>}
        <button type="button" onClick={() => void q.refetch()} className={`mt-3 ${BTN_PRIMARY}`}>
          Retry
        </button>
      </Notice>
    );
  } else if (q.data.length === 0) {
    body = <EmptyState icon="mdi:history" title="No activity in this range." />;
  } else {
    body = (
      <>
        {q.data.length >= LIMIT && (
          <Notice tone="warning" role="status">
            {`Showing the latest ${LIMIT} entries. Choose a shorter range to see earlier ones. Filters and export cover these ${LIMIT}.`}
          </Notice>
        )}
        {entries.length === 0 ? (
          <EmptyState icon="mdi:filter-off-outline" title="No activity matches these filters." />
        ) : (
          <div className={`${CARD} overflow-x-auto`}>
            <table className={TABLE}>
              <thead>
                <tr className={THEAD_ROW}>
                  <th scope="col" className={TH}>When (IST)</th>
                  <th scope="col" className={TH}>Group</th>
                  <th scope="col" className={TH}>What happened</th>
                  <th scope="col" className={TH}>By</th>
                </tr>
              </thead>
              <tbody>
                {groupOperations(entries).map(op => <OperationRows key={op.key} op={op} showCodes={showCodes} />)}
              </tbody>
            </table>
          </div>
        )}
      </>
    );
  }
  return (
    <section aria-label="Activity" className="space-y-4">
      <div className={`${CARD} flex flex-wrap items-center gap-2 px-4 py-3`}>
        <span className={`mr-1 ${CARD_TITLE}`}>Range (IST day)</span>
        {RANGE_OPTIONS.map(o => (
          <button
            key={o.days}
            type="button"
            aria-pressed={days === o.days}
            onClick={() => setDays(o.days)}
            className={rangeButtonClass(days === o.days)}
          >
            {o.label}
          </button>
        ))}
      </div>
      <TableTools
        filters={[
          { id: 'group', label: 'Group', value: group, onChange: setGroup, options: groupKeys.map(g => ({ value: g, label: g })) },
          { id: 'outcome', label: 'Outcome', value: outcome, onChange: setOutcome, options: OUTCOMES },
        ]}
        search={search}
        onSearch={setSearch}
        onExport={exportCsv}
        exportDisabled={entries.length === 0}
      >
        <button type="button" aria-pressed={showCodes} onClick={() => setShowCodes(s => !s)} className={BTN_SECONDARY}>
          {showCodes ? 'Hide codes' : 'Show codes'}
        </button>
      </TableTools>
      {body}
    </section>
  );
};
export default ActivityView;
