import React from 'react';
import { useQuery } from '@tanstack/react-query';
import { AutoSpottingApiError, getAudit, type AuditEntry } from '../../../api/autospottingApi';
import { reasonForError } from './reasons';
import { IstTime } from './IstTime';
import { BTN_SECONDARY, EmptyState, MUTED, Notice, TABLE, TD_SM, TH_SM, THEAD_ROW, TR } from './theme';
interface AuditTabProps {
  accountId: number | null;
  groupId: string | null;
  /** Highlighted in the list when the entry belongs to it. */
  operationId?: string | null;
}
/** The group's audit entries from the audit query endpoint (the controller's own access check decides who sees them). */
export const AuditTab: React.FC<AuditTabProps> = ({ accountId, groupId, operationId }) => {
  const q = useQuery<AuditEntry[]>({
    queryKey: ['autospotting', 'audit', accountId, groupId],
    queryFn: () => getAudit(accountId as number, { groupId: groupId as string }),
    enabled: accountId != null && !!groupId,
  });
  if (accountId == null || !groupId) {
    return <EmptyState icon="mdi:file-document-outline" title="No audit entries to show" />;
  }
  if (q.isLoading) {
    return <p role="status" className={MUTED}>Loading audit trail</p>;
  }
  if (q.isError) {
    const text = q.error instanceof AutoSpottingApiError ? reasonForError(q.error) : "XamOps couldn't load the audit trail.";
    return (
      <Notice tone="danger" role="alert">
        <p>{text}</p>
        <button type="button" onClick={() => void q.refetch()} className={`mt-2 ${BTN_SECONDARY}`}>
          Retry
        </button>
      </Notice>
    );
  }
  const entries = q.data ?? [];
  if (entries.length === 0) {
    return <EmptyState icon="mdi:file-document-outline" title="No audit entries for this group yet" />;
  }
  return (
    <div className="overflow-x-auto">
      <table className={TABLE}>
        <caption className="sr-only">Audit trail</caption>
        <thead>
          <tr className={THEAD_ROW}>
            <th scope="col" className={TH_SM}>Time</th>
            <th scope="col" className={TH_SM}>Action</th>
            <th scope="col" className={TH_SM}>Outcome</th>
            <th scope="col" className={TH_SM}>Actor</th>
            <th scope="col" className={TH_SM}>Error</th>
          </tr>
        </thead>
        <tbody>
          {entries.map(e => {
            const hit = !!operationId && e.operationId === operationId;
            return (
              <tr key={e.id} data-highlight={hit ? 'true' : undefined} className={`${TR} ${hit ? 'bg-indigo-50/60' : ''}`}>
                <td className={`${TD_SM} whitespace-nowrap`}>
                  <IstTime value={e.occurredAt} />
                </td>
                <td className={TD_SM}>
                  {e.action}
                  {e.operationId && <div className="font-mono text-[11px] text-[rgba(0,0,0,0.55)]">{e.operationId}</div>}
                </td>
                <td className={TD_SM}>{e.outcome}</td>
                <td className={TD_SM}>{e.actorRole ? `${e.actorType} (${e.actorRole})` : e.actorType}</td>
                <td className={TD_SM}>{e.errorCode ?? '--'}</td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
};
export default AuditTab;
