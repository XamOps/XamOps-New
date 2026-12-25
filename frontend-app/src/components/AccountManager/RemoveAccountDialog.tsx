import React from 'react';
import { ConfirmDialog } from '../Accounts/overlays';
import { FONT_MONO } from '../Accounts/kit';
import type { CloudAccount } from '../../types/accountManager';

interface RemoveAccountDialogProps {
  account: CloudAccount | null;
  busy: boolean;
  error: string | null;
  onCancel: () => void;
  onConfirm: (account: CloudAccount) => void;
}

const LEFT_BEHIND: Record<string, (a: CloudAccount) => React.ReactNode> = {
  AWS: (a) => (
    <>
      The role in your AWS account stays until you delete its stack
      {a.stackName ? <> (<span className={FONT_MONO}>{a.stackName}</span>)</> : null}.
    </>
  ),
  GCP: () => 'The service account stays in your project until you delete it.',
  Azure: () => 'The service principal stays in your tenant until you delete it.',
};

/**
 * Removal cascades into billing: the backend deletes the account's invoices and agreements with it,
 * finalised ones included, so the dialog lists what goes and asks for the name typed out. An
 * account whose setup never finished holds none of that, so it only asks.
 */
const RemoveAccountDialog: React.FC<RemoveAccountDialogProps> = ({ account, busy, error, onCancel, onConfirm }) => {
  const unfinished = account?.status === 'PENDING';
  const noun = account?.provider === 'GCP' ? 'project' : account?.provider === 'Azure' ? 'subscription' : 'account';
  return (
    <ConfirmDialog
      isOpen={!!account}
      title={account ? `Remove ${account.name}?` : ''}
      confirmLabel={`Remove ${noun}`}
      danger
      busy={busy}
      error={error}
      typeToConfirm={account && !unfinished ? account.name : undefined}
      onCancel={onCancel}
      onConfirm={() => account && onConfirm(account)}
    >
      {account && unfinished ? (
        <p>Setup of this {noun} never finished, so XamOps holds no data for it. Removing it deletes the pending entry.</p>
      ) : account ? (
        <>
          <p>XamOps stops reading this {noun} straight away. This also permanently deletes what XamOps holds for it:</p>
          <ul className="my-2.5 list-disc space-y-0.5 pl-5 text-[#111]">
            <li>Its invoices and agreements, including finalised ones</li>
            <li>Labels, report schedules and rightsizing history</li>
            <li>AutoSpotting settings and savings history</li>
            <li>Kubernetes cluster settings and agent data</li>
            <li>Your team’s access to it</li>
          </ul>
          <p>{LEFT_BEHIND[account.provider]?.(account)} This can’t be undone.</p>
        </>
      ) : null}
    </ConfirmDialog>
  );
};

export default RemoveAccountDialog;
