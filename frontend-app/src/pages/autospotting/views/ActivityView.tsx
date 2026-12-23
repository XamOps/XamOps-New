/**
 * Activity view (design-ux-ops.md section 2.2, plan-phase-14 task 14.2, PD-08): the account's audit rows,
 * newest first, with the outcome of each (a dry run is `WOULD_DO`). Reads `autospotting_audit` through the
 * v2 audit endpoint, at most 200 rows. The steps of one operation (FALLBACK QUEUED, FALLBACK, FALLBACK_APPLIED,
 * FALLBACK_ENTER, or ENABLE then OP_ENABLE_VERIFIED) show as one row that expands to every audit row (F10).
 */
import React, { useState } from 'react';
import { useAudit } from '../../../hooks/autospotting/useAudit';
import { AutoSpottingApiError, type AuditEntry } from '../../../api/autospottingApi';
import { RANGE_OPTIONS, lastDays } from './dateRange';
import { IstTime } from '../components/IstTime';
import { BTN_PRIMARY, CARD, CARD_TITLE, EmptyState, MUTED, Notice, TABLE, TD, TH, THEAD_ROW, TR, rangeButtonClass } from '../components/theme';

const LIMIT = 100;

/** Outcome chip tint; the outcome text is always shown. */
function outcomeClass(outcome: string): string {
  const o = outcome.toUpperCase();
  if (o === 'SUCCESS' || o === 'SUCCEEDED' || o === 'OK') return 'border-emerald-200 bg-emerald-50 text-emerald-700';
  if (o.includes('FAIL') || o.includes('ERROR') || o === 'DENIED' || o === 'REJECTED') return 'border-red-200 bg-red-50 text-red-700';
  if (o === 'WOULD_DO') return 'border-amber-200 bg-amber-50 text-amber-800';
  return 'border-[rgba(0,0,0,0.12)] bg-white text-[rgba(0,0,0,0.65)]';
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
const isFailure = (outcome: string): boolean => outcomeClass(outcome).includes('red');
const OutcomeChip: React.FC<{ e: AuditEntry }> = ({ e }) => (
  <>
    <span className={`rounded border px-1.5 py-0.5 text-[11px] font-semibold ${outcomeClass(e.outcome)}`}>{e.outcome}</span>
    {e.errorCode && <span className={`ml-2 text-[11px] ${MUTED}`}>{e.errorCode}</span>}
  </>
);
const OperationRows: React.FC<{ op: ActivityOperation }> = ({ op }) => {
  const [open, setOpen] = useState(false);
  const newest = op.steps[0];
  const shown = op.steps.find(s => isFailure(s.outcome)) ?? newest;
  const multi = op.steps.length > 1;
  return (
    <>
      <tr className={TR}>
        <td className={`${TD} whitespace-nowrap ${MUTED}`}><IstTime value={newest.occurredAt} /></td>
        <td className={`${TD} font-medium`}>
          {multi ? actionFamily(newest.action) : newest.action}
          {multi && (
            <button
              type="button"
              aria-expanded={open}
              onClick={() => setOpen(o => !o)}
              className="ml-2 rounded border border-indigo-200 bg-indigo-50 px-1.5 py-0.5 text-[11px] font-semibold text-indigo-700 hover:bg-indigo-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300"
            >
              {`${op.steps.length} steps`}
            </button>
          )}
        </td>
        <td className={TD}><OutcomeChip e={shown} /></td>
        <td className={`${TD} font-mono text-[12px]`}>{newest.groupKey ?? ''}</td>
        <td className={`${TD} ${MUTED}`}>{newest.actorType}</td>
      </tr>
      {multi && open && [...op.steps].reverse().map(s => (
        <tr key={s.id} className="bg-indigo-50/30 text-[12px]" data-testid="activity-step">
          <td className={`${TD} whitespace-nowrap pl-8 ${MUTED}`}><IstTime value={s.occurredAt} /></td>
          <td className={TD}>
            {s.action}
            <span className={`block text-[11px] ${MUTED}`}>
              {[s.eventType, s.operationId && `operation ${s.operationId}`, s.planId && `plan ${s.planId}`, s.actorRole]
                .filter(Boolean).join(' · ')}
            </span>
          </td>
          <td className={TD}><OutcomeChip e={s} /></td>
          <td className={`${TD} font-mono text-[12px]`}>{s.groupKey ?? ''}</td>
          <td className={`${TD} ${MUTED}`}>{s.actorType}</td>
        </tr>
      ))}
    </>
  );
};
const ActivityView: React.FC<{ accountId: number | null; groupId?: string }> = ({ accountId, groupId }) => {
  const [days, setDays] = useState<number>(30);
  const { from, to } = lastDays(days);
  const q = useAudit(accountId, { groupId, from, to, limit: LIMIT });

  if (accountId === null) {
    return <EmptyState icon="mdi:account-search-outline" title="Select an AWS account to see its activity." />;
  }

  let body: React.ReactNode;
  if (q.isLoading) {
    body = (
      <div role="status" aria-label="Loading activity" className={`${CARD} space-y-3 p-5`}>
        {[0, 1, 2].map(i => (
          <div key={i} className="h-4 animate-pulse rounded bg-[rgba(0,0,0,0.06)]" />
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
            {`Showing the latest ${LIMIT} entries. Choose a shorter range to see earlier ones.`}
          </Notice>
        )}
        <div className={`${CARD} overflow-x-auto`}>
          <table className={TABLE}>
            <thead>
              <tr className={THEAD_ROW}>
                <th scope="col" className={TH}>Time</th>
                <th scope="col" className={TH}>Action</th>
                <th scope="col" className={TH}>Outcome</th>
                <th scope="col" className={TH}>Group</th>
                <th scope="col" className={TH}>By</th>
              </tr>
            </thead>
            <tbody>
              {groupOperations(q.data).map(op => <OperationRows key={op.key} op={op} />)}
            </tbody>
          </table>
        </div>
      </>
    );
  }

  return (
    <section aria-label="Activity" className="space-y-4">
      <div className={`${CARD} flex items-center gap-2 px-4 py-3`}>
        <span className={`mr-1 ${CARD_TITLE}`}>Range (UTC day)</span>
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
      {body}
    </section>
  );
};

export default ActivityView;
