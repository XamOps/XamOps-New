/**
 * Finishes, or repeats, the connection of an AWS account whose stack has been deployed: XamOps
 * assumes the role with the account's External ID and reads the account once.
 */
import React, { useEffect, useState } from 'react';
import type { CloudAccount, VerificationDetails } from '../../types/accountManager';
import { DialogShell } from '../Accounts/overlays';
import { BTN_PRIMARY, BTN_SECONDARY, Banner, KeyValueList, SIZE_MD, Spinner, TextField } from '../Accounts/kit';
import { roleNameFor } from '../../hooks/useAwsOnboarding';

interface VerificationModalProps {
  isOpen: boolean;
  account: CloudAccount | null;
  onClose: () => void;
  onVerify: (details: VerificationDetails) => Promise<{ success: boolean; error?: string }>;
  onVerified?: (account: CloudAccount) => void;
}

/** The role name out of arn:aws:iam::123456789012:role/Name. */
const roleFromArn = (arn?: string | null): string => (arn ? arn.split(':role/')[1]?.split('/').pop() ?? '' : '');

const VerificationModal: React.FC<VerificationModalProps> = ({ isOpen, account, onClose, onVerify, onVerified }) => {
  const [awsAccountId, setAwsAccountId] = useState('');
  const [roleName, setRoleName] = useState('');
  const [touched, setTouched] = useState(false);
  const [isVerifying, setIsVerifying] = useState(false);
  const [error, setError] = useState('');

  // Prefill from what XamOps already knows: a failed account kept its ID and role.
  useEffect(() => {
    if (isOpen && account) {
      setAwsAccountId(/^\d{12}$/.test(account.id ?? '') ? account.id : '');
      setRoleName(roleFromArn(account.roleArn) || roleNameFor(account.access === 'read-write' ? 'read-write' : 'read-only'));
      setTouched(false);
      setError('');
    }
  }, [isOpen, account]);

  const idError = /^\d{12}$/.test(awsAccountId.trim()) ? null : 'Enter the 12-digit account ID, numbers only.';
  const roleError = roleName.trim() ? null : 'Enter the role name.';

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setTouched(true);
    if (idError || roleError || !account) return;
    setIsVerifying(true);
    setError('');
    const result = await onVerify({ awsAccountId: awsAccountId.trim(), roleName: roleName.trim(), externalId: account.externalId });
    setIsVerifying(false);
    if (result.success) {
      onVerified?.(account);
      onClose();
    } else {
      setError(result.error || 'Verification failed.');
    }
  };

  const retry = account?.status === 'FAILED';

  return (
    <DialogShell
      isOpen={isOpen}
      onClose={onClose}
      busy={isVerifying}
      title={account ? `${retry ? 'Verify' : 'Finish connecting'} ${account.name}` : ''}
      footer={
        <>
          <button type="button" onClick={onClose} disabled={isVerifying} className={`${BTN_SECONDARY} ${SIZE_MD}`}>Cancel</button>
          <button type="submit" form="verification-form" disabled={isVerifying} className={`${BTN_PRIMARY} ${SIZE_MD}`}>
            {isVerifying && <Spinner className="border-white/40 border-t-white" />}
            {isVerifying ? 'Verifying…' : 'Verify and connect'}
          </button>
        </>
      }
    >
      <p className="mb-3">
        Enter the values from the CloudFormation stack’s Outputs tab. XamOps signs in with the role and the External ID
        below, then reads the account once.
      </p>
      {account?.externalId && (
        <KeyValueList rows={[{ label: 'External ID', value: account.externalId, mono: true, copy: account.externalId }]} className="mb-4" />
      )}
      <form id="verification-form" onSubmit={handleSubmit} noValidate>
        <TextField
          id="verify-account-id"
          label="AWS account ID"
          value={awsAccountId}
          onChange={setAwsAccountId}
          placeholder="123456789012"
          hint="12 digits. In the AWS console, under your name at the top right."
          error={touched ? idError : null}
          inputMode="numeric"
          maxLength={12}
          mono
          autoFocus
        />
        <TextField
          id="verify-role-name"
          label="IAM role name"
          value={roleName}
          onChange={setRoleName}
          hint={account?.roleArn
            ? 'The role XamOps last signed in with.'
            : 'Prefilled with the standard template’s role. Check it against the stack’s Outputs tab.'}
          error={touched ? roleError : null}
          mono
        />
      </form>
      {error && <Banner tone="bad" live title="XamOps couldn’t sign in with this role">{error}</Banner>}
    </DialogShell>
  );
};

export default VerificationModal;
