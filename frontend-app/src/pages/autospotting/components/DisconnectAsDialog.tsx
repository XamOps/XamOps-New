import React, { useState } from 'react';
import { AutoSpottingApiError, type AsConnection, type ManagedGroupRef } from '../../../api/autospottingApi';
import { useDisconnectAsConnection } from '../../../hooks/autospotting/useAsConnection';
import AsDialog from './AsDialog';
import { AS_BTN_DANGER, AS_BTN_SECONDARY, AS_MONO, AS_TEXT_MUTED, AS_TEXT_SECONDARY } from './asOnlyStyles';
import { reasonForError } from './reasons';

interface Props {
  accountId: number;
  connection: AsConnection;
  onClose: () => void;
  /** Opens the account's Revert all flow; shown when groups block the disconnect. */
  onRevertAll?: () => void;
}

const List: React.FC<{ groups: ManagedGroupRef[] }> = ({ groups }) => (
  <ul className="divide-y divide-neutral-100 overflow-hidden rounded-md border border-neutral-200">
    {groups.map(g => (
      <li key={g.groupId} className="flex items-center justify-between gap-3 px-3 py-2 text-[13px]">
        <span className={`truncate ${AS_MONO}`}>{g.groupKey}</span>
        <span className={`shrink-0 text-[12px] ${AS_TEXT_MUTED}`}>{g.state.toLowerCase()}</span>
      </li>
    ))}
  </ul>
);

/**
 * Confirm "Disconnect AutoSpotting". A 409 AS_ONLY_GROUPS_MANAGED lists the groups that block it (still on Spot) and
 * the ones left converted, with a Revert all action. In ROLE_MISSING the owner confirms that XamOps can no longer
 * change the groups (OQ-49).
 */
const DisconnectAsDialog: React.FC<Props> = ({ accountId, connection, onClose, onRevertAll }) => {
  const disconnect = useDisconnectAsConnection(accountId);
  const [lists, setLists] = useState<{ blocking: ManagedGroupRef[]; stillConverted: ManagedGroupRef[] } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [confirmed, setConfirmed] = useState(false);
  const roleMissing = connection.state === 'ROLE_MISSING';

  const submit = () => {
    setError(null);
    disconnect.mutate(
      { confirmRoleMissing: roleMissing && confirmed },
      {
        onSuccess: onClose,
        onError: e => {
          if (e instanceof AutoSpottingApiError && e.code === 'AS_ONLY_GROUPS_MANAGED') {
            const b = (e.body ?? {}) as { blocking?: ManagedGroupRef[]; stillConverted?: ManagedGroupRef[] };
            setLists({ blocking: b.blocking ?? [], stillConverted: b.stillConverted ?? [] });
          } else setError(e instanceof AutoSpottingApiError ? reasonForError(e) : 'Request failed. Try again.');
        },
      },
    );
  };

  return (
    <AsDialog
      title="Disconnect AutoSpotting"
      summary="XamOps will stop using the AutoSpotting role in this account."
      onClose={onClose}
      busy={disconnect.isPending}
      footer={
        <>
          <button type="button" className={AS_BTN_SECONDARY} onClick={onClose}>Cancel</button>
          {lists && onRevertAll && (
            <button type="button" className={AS_BTN_SECONDARY} onClick={onRevertAll}>Revert all</button>
          )}
          <button
            type="button"
            className={AS_BTN_DANGER}
            onClick={submit}
            disabled={disconnect.isPending || (roleMissing && !confirmed)}
          >
            Disconnect
          </button>
        </>
      }
    >
      <p className={`text-[13px] ${AS_TEXT_SECONDARY}`}>
        The account stays connected read-only. The AutoSpotting stack and role stay in your AWS account until you delete the stack there.
      </p>
      {roleMissing && (
        <label className="mt-3 flex items-start gap-2 text-[13px]">
          <input type="checkbox" className="mt-0.5 h-4 w-4 accent-indigo-600" checked={confirmed} onChange={e => setConfirmed(e.target.checked)} />
          <span>I understand XamOps can no longer change groups that are already on Spot. They stay on Spot.</span>
        </label>
      )}
      {error && <p role="alert" className="mt-3 text-[13px] font-semibold text-red-700">{error}</p>}
      {lists && lists.blocking.length > 0 && (
        <section className="mt-4">
          <h3 className="mb-2 text-[13px] font-semibold text-red-700">Revert these groups first</h3>
          <List groups={lists.blocking} />
        </section>
      )}
      {lists && lists.stillConverted.length > 0 && (
        <section className="mt-4">
          <h3 className="mb-1 text-[13px] font-semibold text-amber-700">Still converted</h3>
          <p className={`mb-2 text-[13px] ${AS_TEXT_MUTED}`}>These stay as they are and cannot be reverted from XamOps after you disconnect.</p>
          <List groups={lists.stillConverted} />
        </section>
      )}
    </AsDialog>
  );
};

export default DisconnectAsDialog;
