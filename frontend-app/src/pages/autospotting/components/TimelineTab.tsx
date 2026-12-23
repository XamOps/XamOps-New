import React, { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AutoSpottingApiError, getAudit, type AuditEntry, type GroupDetail } from '../../../api/autospottingApi';
import type { ProviderAdapter } from '../adapters/types';
import ProgressTab from './ProgressTab';
import { IstTime } from './IstTime';
import { mergeTimeline, type TimelineEntry } from './timeline';
import { describeState } from './groupState';
import { reasonForError } from './reasons';
import { BTN_SECONDARY, EmptyState, MUTED, Notice } from './theme';
import { HandoffList } from './StatefulPanel';
import { useStateful } from '../../../hooks/autospotting/useStateful';
/** The group's audit rows (the audit endpoint's own access check decides who sees them). */
export function useGroupAudit(accountId: number | null, groupId: string | null) {
  return useQuery<AuditEntry[]>({
    queryKey: ['autospotting', 'audit', accountId, groupId],
    queryFn: () => getAudit(accountId as number, { groupId: groupId as string }),
    enabled: accountId != null && !!groupId,
  });
}
/** The merged timeline of a group. `loading` and `error` are the audit read's; the history is always there. */
export function useTimeline(accountId: number | null, groupId: string | null, detail: GroupDetail | undefined) {
  const audit = useGroupAudit(accountId, groupId);
  const entries = mergeTimeline(detail ?? { transitions: [] }, audit.data ?? []);
  return { entries, audit };
}
export const EntryLine: React.FC<{ e: TimelineEntry; showCodes: boolean }> = ({ e, showCodes }) => (
  <li className="py-3" data-testid="timeline-entry">
    <p className={`text-[13px] ${e.failed ? 'font-semibold text-red-700' : 'text-neutral-900'}`}>{e.sentence}</p>
    <p className={`mt-0.5 text-[12px] ${MUTED}`}>
      {e.by} · <IstTime value={e.at} />
    </p>
    {showCodes && e.codes.length > 0 && (
      <p className="mt-1 break-all font-mono text-[11px] text-neutral-500" data-testid="timeline-codes">{e.codes.join(' · ')}</p>
    )}
  </li>
);
interface Props {
  accountId: number | null;
  groupId: string | null;
  detail: GroupDetail;
  adapter: ProviderAdapter;
  operationId: string | null;
}
/**
 * Timeline: History, Progress and Audit merged into one list of sentences with who and when (IST). Codes and ids sit
 * behind "Show codes". The live operation stays on top while one runs.
 */
export const TimelineTab: React.FC<Props> = ({ accountId, groupId, detail, adapter, operationId }) => {
  const [showCodes, setShowCodes] = useState(false);
  const { entries, audit } = useTimeline(accountId, groupId, detail);
  // Data volume moves of a stateful group (stateful design 10): AWS only, shown while the feature is on for the group.
  const statefulGroup = adapter.provider === 'AWS' && !!groupId;
  const stateful = useStateful(accountId, statefulGroup ? groupId : null, statefulGroup);
  const moves = stateful.status?.featureEnabled && stateful.status.handoffs.length > 0 ? stateful.status : null;
  return (
    <div className="space-y-4 text-[13px]">
      {operationId && (
        <ProgressTab accountId={accountId} operationId={operationId} adapter={adapter} groupState={detail.group.stateView?.state ?? detail.group.state} />
      )}
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className={MUTED} data-testid="history-now">{`Now: ${describeState(detail).sentence}`}</p>
        <button type="button" aria-pressed={showCodes} onClick={() => setShowCodes(s => !s)} className={BTN_SECONDARY}>
          {showCodes ? 'Hide codes' : 'Show codes'}
        </button>
      </div>
      {audit.isError && (
        <Notice tone="warning" role="alert">
          <p>{audit.error instanceof AutoSpottingApiError ? reasonForError(audit.error) : "XamOps couldn't load the audit trail. State changes are shown below."}</p>
          <button type="button" onClick={() => void audit.refetch()} className={`mt-2 ${BTN_SECONDARY}`}>Retry</button>
        </Notice>
      )}
      {audit.isLoading && entries.length === 0 ? (
        <p role="status" className={MUTED}>Loading the timeline</p>
      ) : entries.length === 0 ? (
        <EmptyState icon="mdi:timeline-clock-outline" title="Nothing has happened to this group yet" />
      ) : (
        <ul className="divide-y divide-neutral-100">
          {entries.map(e => <EntryLine key={e.key} e={e} showCodes={showCodes} />)}
        </ul>
      )}
      {moves && <HandoffList status={moves} />}
    </div>
  );
};
export default TimelineTab;
