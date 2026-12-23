import React, { useState } from 'react';
import { useStateful } from '../../../hooks/autospotting/useStateful';
import type { StatefulSlot, StatefulStatus } from '../../../api/autospottingApi';
import { reasonForError } from './reasons';
import { ACK_LABEL, CHECKLIST, SLOT_STATE_LABEL, statefulFix } from './statefulText';
import { IstTime } from './IstTime';
import { BTN_PRIMARY, BTN_SECONDARY, CARD, CHECKBOX, MUTED, Notice, TABLE, TD_SM, TH_SM, THEAD_ROW, TR } from './theme';
interface Props {
  accountId: number | null;
  groupId: string;
  /** Inside the plan dialog: shorter, no handoff list. */
  compact?: boolean;
  /** Called after the declaration changed, so a plan can be read again. */
  onChanged?: () => void;
}
/** Slots that need the customer's attention: nobody claimed the volume (PD-26). */
export function strandedSlots(slots: StatefulSlot[]): StatefulSlot[] {
  return slots.filter(s => s.state === 'STRANDED');
}
const BADGE = 'inline-block whitespace-nowrap rounded-full border px-2 py-0.5 text-[11px] font-semibold';
function slotClass(state: string): string {
  if (state === 'ATTACHED') return 'border-emerald-200 bg-emerald-50 text-emerald-700';
  if (state === 'STRANDED') return 'border-red-200 bg-red-50 text-red-700';
  if (state === 'AVAILABLE') return 'border-indigo-200 bg-indigo-50 text-indigo-700';
  return 'border-amber-200 bg-amber-50 text-amber-800';
}
/**
 * Data protection of one AWS group (stateful design 7.3, PD-17): the declaration with its acknowledgements and the
 * "this group is stateless" choice, the checklist for creating the data volumes, the checks that pass or block, the
 * slots and the recent moves. It renders nothing while the feature is off or not available to the account, so a
 * non-stateful account sees no change (AC-SF-01).
 */
const StatefulPanel: React.FC<Props> = ({ accountId, groupId, compact = false, onChanged }) => {
  const s = useStateful(accountId, groupId);
  const [acks, setAcks] = useState<string[] | null>(null);
  const [instanceStore, setInstanceStore] = useState(false);
  const status = s.status;
  if (!status || !status.featureEnabled || !status.accountAllowed) return null;
  const shown = acks ?? status.acknowledgements;
  const toggle = (code: string) =>
    setAcks(prev => {
      const base = prev ?? status.acknowledgements;
      return base.includes(code) ? base.filter(a => a !== code) : [...base, code];
    });
  const required = status.requiredAcknowledgements.length > 0 ? status.requiredAcknowledgements : DEFAULT_ACKS;
  const declared = status.state === 'DECLARED' || status.state === 'ACTIVE' || status.state === 'DISABLING';
  const protectedNow = status.state === 'ACTIVE' || status.state === 'DISABLING';
  const act = async (call: () => Promise<boolean>) => {
    if (await call()) {
      setAcks(null);
      onChanged?.();
    }
  };
  const declare = () =>
    act(() =>
      s.declare({ declared: true, statelessAcknowledged: false, dataOnInstanceStore: instanceStore, acknowledgements: shown }),
    );
  const stateless = () =>
    act(() => s.declare({ declared: false, statelessAcknowledged: true, dataOnInstanceStore: false, acknowledgements: [] }));
  const stranded = strandedSlots(status.slots);
  return (
    <section aria-label="Data protection" className={`${CARD} mt-4 p-4 text-[13px]`}>
      <h3 className="text-[13px] font-semibold">Data protection for stateful workloads</h3>
      <p className={`mt-1 ${MUTED}`}>
        {stateText(status)} XamOps keeps the data on separate data volumes and moves them to the new instance. It never deletes
        a volume or a snapshot.
      </p>
      {s.error != null && (
        <Notice tone="danger" role="alert" className="mt-3">
          {reasonForError(s.error)}
        </Notice>
      )}
      {stranded.length > 0 && (
        <Notice tone="warning" role="status" icon="mdi:harddisk" className="mt-3">
          <p className="font-semibold">A data volume is waiting for an instance</p>
          <p className="mt-1">
            {stranded.map(x => x.name).join(', ')} has had no instance to attach to for a while. It stays here until you
            resolve it. XamOps does not delete it.
          </p>
        </Notice>
      )}
      {status.blockers.length > 0 && (
        <Notice tone="danger" icon="mdi:block-helper" className="mt-3">
          <ul className="space-y-2">
            {status.blockers.map(b => (
              <li key={b.id}>
                <p className="font-medium">{`Blocked: ${b.text}`}</p>
                {statefulFix(b.code) && <p className={MUTED}>{statefulFix(b.code)}</p>}
              </li>
            ))}
          </ul>
        </Notice>
      )}
      {status.warnings.length > 0 && (
        <Notice tone="info" className="mt-3">
          <ul className="space-y-2">
            {status.warnings.map(w => (
              <li key={w.id}>
                <p>{w.text}</p>
                {statefulFix(w.code) && <p className={MUTED}>{statefulFix(w.code)}</p>}
              </li>
            ))}
          </ul>
        </Notice>
      )}
      {!protectedNow && (
        <>
          <details className="mt-3" open={!compact}>
            <summary className="cursor-pointer font-semibold">Checklist: prepare the data volumes</summary>
            <ol className="mt-2 list-decimal space-y-1 pl-5">
              {CHECKLIST.map(item => (
                <li key={item}>{item}</li>
              ))}
            </ol>
            <p className={`mt-2 ${MUTED}`}>{`Up to ${status.maxSlots} data volumes per group, ${status.maxVolumesPerSlot} per slot.`}</p>
          </details>
          <fieldset className="mt-3 space-y-2">
            <legend className="font-semibold">Acknowledgements</legend>
            {required.map(code => (
              <label key={code} className="flex cursor-pointer items-start gap-2">
                <input type="checkbox" className={CHECKBOX} checked={shown.includes(code)} onChange={() => toggle(code)} />
                <span>{ACK_LABEL[code] ?? code}</span>
              </label>
            ))}
            <label className="flex cursor-pointer items-start gap-2">
              <input type="checkbox" className={CHECKBOX} checked={instanceStore} onChange={() => setInstanceStore(v => !v)} />
              <span>Some of this group's data is on instance store (it cannot be kept).</span>
            </label>
          </fieldset>
          <div className="mt-3 flex flex-wrap items-center gap-3">
            <button type="button" className={BTN_PRIMARY} disabled={s.loading || !required.every(c => shown.includes(c))} onClick={declare}>
              {declared ? 'Update declaration' : 'Declare this group stateful'}
            </button>
            <button type="button" className={BTN_SECONDARY} disabled={s.loading} onClick={stateless}>
              This group is stateless
            </button>
            {declared && (
              <button type="button" className={BTN_SECONDARY} disabled={s.loading} onClick={() => act(s.clear)}>
                Remove declaration
              </button>
            )}
          </div>
        </>
      )}
      {protectedNow && status.state !== 'DISABLING' && (
        <div className="mt-3">
          <button type="button" className={BTN_SECONDARY} disabled={s.loading} onClick={() => act(s.disable)}>
            Turn off data protection
          </button>
          <p className={`mt-1 ${MUTED}`}>The group stays on Spot. XamOps removes its two lifecycle hooks and its group tag.</p>
        </div>
      )}
      {status.slots.length > 0 && (
        <div className="mt-4 overflow-x-auto rounded-lg border border-[rgba(0,0,0,0.08)]">
          <table className={TABLE}>
            <caption className="sr-only">Data volumes</caption>
            <thead>
              <tr className={THEAD_ROW}>
                <th scope="col" className={TH_SM}>Slot</th>
                <th scope="col" className={TH_SM}>Zone</th>
                <th scope="col" className={TH_SM}>State</th>
                <th scope="col" className={TH_SM}>Instance</th>
                <th scope="col" className={TH_SM}>Volume</th>
              </tr>
            </thead>
            <tbody>
              {status.slots.map(x => (
                <tr key={x.name} className={TR}>
                  <td className={TD_SM}>{x.name}</td>
                  <td className={TD_SM}>{x.az}</td>
                  <td className={TD_SM}>
                    <span className={`${BADGE} ${slotClass(x.state)}`}>{SLOT_STATE_LABEL[x.state] ?? x.state}</span>
                  </td>
                  <td className={TD_SM}>{x.owner ?? '--'}</td>
                  <td className={TD_SM}>{x.volumeIds.join(', ')}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {!compact && status.handoffs.length > 0 && <HandoffList status={status} />}
    </section>
  );
};
const DEFAULT_ACKS = [
  'ACK_ROOT_NOT_PRESERVED',
  'ACK_AZ_BOUND',
  'ACK_APP_FLUSH',
  'ACK_WRITE_PAUSE',
  'ACK_XAMOPS_OUTAGE',
  'ACK_PERMISSIONS',
  'ACK_APP_NOT_AUTOSTART',
  'ACK_SLOTS_INTERCHANGEABLE',
];
function stateText(status: StatefulStatus): string {
  switch (status.state) {
    case 'ACTIVE':
      return 'This group is protected.';
    case 'DECLARED':
      return 'This group is declared stateful and is not converted yet.';
    case 'DISABLING':
      return 'Data protection is being removed.';
    case 'STATELESS':
      return 'You confirmed this group is stateless.';
    default:
      return 'This group has no data protection.';
  }
}
/** The recent moves of data volumes, newest first: what happened and why a move stopped. */
export const HandoffList: React.FC<{ status: StatefulStatus }> = ({ status }) => (
  <div className="mt-4 overflow-x-auto rounded-lg border border-[rgba(0,0,0,0.08)]">
    <table className={TABLE}>
      <caption className="sr-only">Data volume moves</caption>
      <thead>
        <tr className={THEAD_ROW}>
          <th scope="col" className={TH_SM}>When</th>
          <th scope="col" className={TH_SM}>Cause</th>
          <th scope="col" className={TH_SM}>Decision</th>
          <th scope="col" className={TH_SM}>Result</th>
        </tr>
      </thead>
      <tbody>
        {status.handoffs.map(h => (
          <tr key={h.id} className={TR}>
            <td className={`${TD_SM} whitespace-nowrap ${MUTED}`}><IstTime value={h.createdAt} /></td>
            <td className={TD_SM}>{h.trigger.replace(/_/g, ' ').toLowerCase()}</td>
            <td className={TD_SM}>{h.decision ?? '--'}</td>
            <td className={TD_SM}>{h.status === 'FAILED' ? `Stopped: ${h.errorCode ?? 'failed'}` : h.status.toLowerCase()}</td>
          </tr>
        ))}
      </tbody>
    </table>
  </div>
);
export default StatefulPanel;
