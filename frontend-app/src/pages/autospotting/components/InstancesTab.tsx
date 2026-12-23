import React from 'react';
import { AutoSpottingApiError, type GroupInstance, type GroupInstances } from '../../../api/autospottingApi';
import { useGroupInstances } from '../../../hooks/autospotting/useGroupInstances';
import { useStateful } from '../../../hooks/autospotting/useStateful';
import { reasonForError } from './reasons';
import { IstTime } from './IstTime';
import { BTN_SECONDARY, MUTED, Notice, TABLE, TD_SM, TH_SM, THEAD_ROW, TR } from './theme';

const BADGE = 'inline-block whitespace-nowrap rounded-full border px-2 py-0.5 text-[11px] font-semibold';

const PURCHASE: Record<GroupInstance['lifecycle'], { label: string; cls: string }> = {
  SPOT: { label: 'Spot', cls: 'border-green-200 bg-green-50 text-green-700' },
  ON_DEMAND: { label: 'On-Demand', cls: 'border-neutral-200 bg-neutral-50 text-neutral-700' },
  UNKNOWN: { label: 'Unknown', cls: 'border-amber-200 bg-amber-50 text-amber-800' },
};

/** Auto Scaling lifecycle states: in service is good, the in-between states are amber, the rest grey. */
function stateClass(state: string | null): string {
  if (state === 'InService') return 'border-green-200 bg-green-50 text-green-700';
  if (state && /^(Pending|Terminating|Detaching|EnteringStandby|Warmed)/.test(state)) {
    return 'border-amber-200 bg-amber-50 text-amber-800';
  }
  return 'border-neutral-200 bg-neutral-50 text-neutral-700';
}

/** The name of the slot an instance owns, or null. */
export function slotOf(slots: { name: string; owner: string | null }[], instanceId: string): string | null {
  return slots.find(s => s.owner === instanceId)?.name ?? null;
}
const plural = (n: number, word: string) => `${n} ${word}${n === 1 ? '' : 's'}`;

/** "2 instances: 1 On-Demand, 1 Spot" (", N unknown" only when some are unknown). */
export function instancesSummary(s: GroupInstances['summary']): string {
  if (s.total === 0) return '0 instances';
  const parts: string[] = [];
  if (s.onDemand > 0) parts.push(`${s.onDemand} On-Demand`);
  if (s.spot > 0) parts.push(`${s.spot} Spot`);
  if (s.unknown > 0) parts.push(`${s.unknown} unknown`);
  return `${plural(s.total, 'instance')}: ${parts.join(', ')}`;
}


/**
 * Every instance in the group, read live from AWS (design-ux-ops.md drawer), with a clear Spot or On-Demand badge.
 * A failed read shows the reason and a retry, never an empty table.
 */
export const InstancesTab: React.FC<{ accountId: number | null; groupKey: string; groupId?: string }> = ({ accountId, groupKey, groupId }) => {
  const q = useGroupInstances(accountId, groupKey);
  // Stateful data preservation: which data volume each instance owns, and which serve without one (PD-22).
  const stateful = useStateful(accountId, groupId ?? null, !!groupId);
  const slots = stateful.status?.featureEnabled && stateful.status.state !== 'NONE' && stateful.status.state !== 'STATELESS'
    ? stateful.status.slots
    : null;
  if (q.isLoading) {
    return <p role="status" className={MUTED}>Loading instances</p>;
  }
  if (q.isError) {
    const text = q.error instanceof AutoSpottingApiError ? reasonForError(q.error) : "XamOps couldn't read this group's instances.";
    return (
      <Notice tone="danger" role="alert">
        <p>{text}</p>
        <button type="button" onClick={() => void q.refresh()} className={`mt-2 ${BTN_SECONDARY}`}>
          Retry
        </button>
      </Notice>
    );
  }
  const data = q.data;
  if (!data) return null;
  return (
    <div>
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <p className="font-semibold">{instancesSummary(data.summary)}</p>
        <button type="button" onClick={() => void q.refresh()} disabled={q.isFetching} className={BTN_SECONDARY}>
          {q.isFetching ? 'Refreshing' : 'Refresh'}
        </button>
      </div>
      {data.items.length === 0 ? (
        <p className={MUTED}>No instances in this group right now.</p>
      ) : (
        <div className="overflow-x-auto rounded-xl border border-neutral-200">
          <table className={TABLE}>
            <caption className="sr-only">Instances in this group</caption>
            <thead>
              <tr className={THEAD_ROW}>
                <th scope="col" className={TH_SM}>Instance ID</th>
                <th scope="col" className={TH_SM}>Type</th>
                <th scope="col" className={TH_SM}>Purchase</th>
                <th scope="col" className={TH_SM}>Zone</th>
                <th scope="col" className={TH_SM}>State</th>
                <th scope="col" className={TH_SM}>Health</th>
                <th scope="col" className={TH_SM}>Launched</th>
                {slots && <th scope="col" className={TH_SM}>Data volume</th>}
              </tr>
            </thead>
            <tbody>
              {data.items.map(i => (
                <tr key={i.instanceId} className={TR}>
                  <td className={`${TD_SM} font-medium [overflow-wrap:anywhere]`}>{i.instanceId}</td>
                  <td className={TD_SM}>{i.instanceType ?? '--'}</td>
                  <td className={TD_SM}>
                    <span className={`${BADGE} ${PURCHASE[i.lifecycle].cls}`}>{PURCHASE[i.lifecycle].label}</span>
                  </td>
                  <td className={TD_SM}>{i.availabilityZone ?? '--'}</td>
                  <td className={TD_SM}>
                    <span className={`${BADGE} ${stateClass(i.lifecycleState)}`}>{i.lifecycleState ?? '--'}</span>
                  </td>
                  <td className={TD_SM}>{i.healthStatus ?? '--'}</td>
                  <td className={`${TD_SM} ${MUTED}`}><IstTime value={i.launchTime} /></td>
                  {slots && (
                    <td className={TD_SM}>
                      {slotOf(slots, i.instanceId) ? (
                        slotOf(slots, i.instanceId)
                      ) : i.lifecycleState === 'InService' ? (
                        <span className={`${BADGE} border-amber-200 bg-amber-50 text-amber-800`}>Running without a data volume</span>
                      ) : (
                        '--'
                      )}
                    </td>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className={`mt-2 text-[11px] ${MUTED}`}>Read from AWS at <IstTime value={data.asOf} />.</p>
    </div>
  );
};

export default InstancesTab;
