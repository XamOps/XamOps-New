import React, { useEffect, useState } from 'react';
import { DialogShell } from '../Accounts/overlays';
import { BTN_PRIMARY, BTN_SECONDARY, Banner, SIZE_MD, Spinner, TextField } from '../Accounts/kit';
import type { CloudAccount } from '../../types/accountManager';

/** project.dataset.table, each part non-empty. */
export function billingTableError(value: string): string | null {
  const trimmed = value.trim();
  if (!trimmed) return 'Enter the BigQuery billing export table.';
  const parts = trimmed.split('.');
  if (parts.length !== 3 || parts.some((p) => !p.trim())) return 'Use the format project.dataset.table.';
  return null;
}

interface BillingTableDialogProps {
  account: CloudAccount | null;
  onClose: () => void;
  onSave: (accountDbId: number, billingTable: string) => Promise<{ success: boolean; error?: string }>;
  onSaved: (account: CloudAccount) => void;
}

/** Sets or changes the BigQuery billing export table a GCP project's costs are read from. */
const BillingTableDialog: React.FC<BillingTableDialogProps> = ({ account, onClose, onSave, onSaved }) => {
  const [value, setValue] = useState('');
  const [touched, setTouched] = useState(false);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (account) {
      setValue(account.billingExportTable ?? '');
      setTouched(false);
      setError(null);
    }
  }, [account]);

  const formatError = billingTableError(value);

  const save = async (e?: React.FormEvent) => {
    e?.preventDefault();
    setTouched(true);
    if (!account || formatError) return;
    setSaving(true);
    setError(null);
    const result = await onSave(account.dbId, value.trim());
    setSaving(false);
    if (result.success) onSaved(account);
    else setError(result.error ?? 'Could not save the billing table.');
  };

  return (
    <DialogShell
      isOpen={!!account}
      onClose={onClose}
      busy={saving}
      title={account?.billingExportTable ? 'Change billing export table' : 'Set billing export table'}
      footer={
        <>
          <button type="button" onClick={onClose} disabled={saving} className={`${BTN_SECONDARY} ${SIZE_MD}`}>Cancel</button>
          <button type="submit" form="billing-table-form" disabled={saving} className={`${BTN_PRIMARY} ${SIZE_MD}`}>
            {saving && <Spinner className="border-white/40 border-t-white" />}
            Save table
          </button>
        </>
      }
    >
      <p className="mb-3">
        Costs for {account?.name} are read from this table. In the Google Cloud console, open Billing, then Billing export,
        then BigQuery export, and copy the table name.
      </p>
      <form id="billing-table-form" onSubmit={save} noValidate>
        <TextField
          id="billing-table"
          label="BigQuery billing export table"
          value={value}
          onChange={setValue}
          placeholder="project.billing_export.gcp_billing_export_v1_XXXXXX"
          hint="Format: project.dataset.table. A new export can take up to 24 hours to appear."
          error={touched ? formatError : null}
          mono
          autoFocus
        />
      </form>
      {error && <Banner tone="bad" live>{error}</Banner>}
    </DialogShell>
  );
};

export default BillingTableDialog;
