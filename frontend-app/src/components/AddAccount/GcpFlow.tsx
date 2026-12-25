/**
 * Connect a Google Cloud project: details, the Cloud Shell script and its key, the billing export,
 * then review and connect. The backend checks the key against the project when connecting, and
 * reports the access level it found.
 */
import React, { useState } from 'react';
import type { CloudAccount } from '../../types/accountManager';
import type { AccessType } from '../../types/addAccount';
import { connectGcpProject } from '../../api/accountOnboardingApi';
import { gcpAccessLabel } from '../AccountManager/gcpAccessLabel';
import { billingTableError } from '../AccountManager/BillingTableDialog';
import { GcpAccessOptions } from './AccessLevelOptions';
import { FlowFrame, FlowSuccess, StepForm } from './FlowFrame';
import {
  BTN_SECONDARY, Banner, CodeBlock, EditButton, ExternalIcon, Field, FONT_MONO, KeyValueList, LINK, MUTED, OptionCard,
  SIZE_SM, TEXTAREA, TextField,
} from '../Accounts/kit';

const SCRIPT_URL = 'https://xamops-gcp-sa.s3.ap-south-1.amazonaws.com/create_serviceaccount.sh';

const STEPS = [
  { title: 'Project details', hint: 'Name, project and access' },
  { title: 'Service account', hint: 'Run in Cloud Shell' },
  { title: 'Billing export', hint: 'Where costs come from' },
  { title: 'Review and connect', hint: 'Confirm and save' },
];

/**
 * The export-table choice always maps to OWN_EXPORT. XAMMER_EXPORT reads costs through the same
 * path, so there is no reason to make the operator pick between them here; it is still shown for
 * accounts created that way. XAMMER_CSP_DATASET must stay separate: picking it for an export-backed
 * project shows zero spend on every cost widget.
 */
type BillingSource = 'OWN_EXPORT' | 'XAMMER_CSP_DATASET';

/** Google Cloud project IDs: 6 to 30 lowercase letters, digits and hyphens; legacy ones carry a domain prefix. */
const PROJECT_ID = /^([a-z][a-z0-9.-]*:)?[a-z][a-z0-9-]{4,28}[a-z0-9]$/;

interface ParsedKey {
  error: string | null;
  projectId?: string;
  clientEmail?: string;
}

function parseKey(json: string): ParsedKey {
  if (!json.trim()) return { error: 'Paste the contents of the key file.' };
  try {
    const key = JSON.parse(json);
    if (key?.type !== 'service_account' || !key.project_id || !key.private_key || !key.client_email) {
      return { error: 'This isn’t a service account key. It needs type, project_id, private_key and client_email.' };
    }
    return { error: null, projectId: key.project_id, clientEmail: key.client_email };
  } catch {
    return { error: 'This isn’t valid JSON. Paste the whole file, including the braces.' };
  }
}

interface GcpFlowProps {
  existingAccounts: CloudAccount[];
  onAddAnother: () => void;
}

const GcpFlow: React.FC<GcpFlowProps> = ({ existingAccounts, onAddAnother }) => {
  const [step, setStep] = useState(0);
  const [touched, setTouched] = useState(false);
  const [name, setName] = useState('');
  const [projectId, setProjectId] = useState('');
  const [access, setAccess] = useState<AccessType>('read-only');
  const [keyJson, setKeyJson] = useState('');
  const [billingSource, setBillingSource] = useState<BillingSource>('OWN_EXPORT');
  const [billingTable, setBillingTable] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [done, setDone] = useState<{ gcpAccessType?: string } | null>(null);

  const pid = projectId.trim();
  const duplicate = existingAccounts.find((a) => a.provider === 'GCP' && a.id === pid);
  const key = parseKey(keyJson);
  const errors = {
    name: name.trim() ? null : 'Enter a name.',
    projectId: !PROJECT_ID.test(pid)
      ? 'Use the project ID, not its name or number: 6 to 30 lowercase letters, digits and hyphens.'
      : duplicate ? `This project is already connected as ${duplicate.name}.` : null,
    table: billingSource === 'OWN_EXPORT' && billingTable.trim() ? billingTableError(billingTable) : null,
  };
  const command = `bash <(curl -s ${SCRIPT_URL}) ${pid || 'YOUR_PROJECT_ID'}${access === 'read-write' ? ' read-write' : ''}`;
  const goTo = (next: number) => {
    setTouched(false);
    setStep(next);
  };

  if (done) {
    const detected = gcpAccessLabel(done.gcpAccessType);
    const weaker = access === 'read-write' && done.gcpAccessType === 'READ_ONLY';
    return (
      <FlowSuccess
        title={`${name.trim()} is connected`}
        message={
          billingSource === 'XAMMER_CSP_DATASET'
            ? 'XamOps checked the service account. Costs come from Xammer’s billing dataset after its next sync.'
            : billingTable.trim()
              ? 'XamOps checked the service account. Costs appear once the billing export table has data, which can take up to 24 hours.'
              : 'XamOps checked the service account.'
        }
        warning={
          weaker
            ? 'The service account only has read-only permissions. Run the script again with read-write to let XamOps act on this project.'
            : billingSource === 'OWN_EXPORT' && !billingTable.trim()
              ? 'No billing table is set, so costs won’t show yet. Add it from Accounts once the export exists.'
              : undefined
        }
        summary={[
          { label: 'Provider', value: 'Google Cloud' },
          { label: 'Project ID', value: pid, mono: true },
          { label: 'Access', value: detected ?? (access === 'read-write' ? 'Read & write' : 'Read-only') },
          { label: 'Cost data', value: billingSource === 'XAMMER_CSP_DATASET' ? 'Xammer billing dataset' : billingTable.trim() || 'Not set', mono: billingSource === 'OWN_EXPORT' && !!billingTable.trim() },
        ]}
        onAddAnother={onAddAnother}
        accountsHref="/account-manager"
      />
    );
  }

  return (
    <FlowFrame steps={STEPS} current={step}>
      {step === 0 && (
        <StepForm
          key="details"
          title="Project details"
          lead="Connect one Google Cloud project."
          submitLabel="Continue"
          onSubmit={() => {
            setTouched(true);
            if (!errors.name && !errors.projectId) goTo(1);
          }}
        >
          <TextField id="gcp-name" label="Account name" value={name} onChange={setName} placeholder="e.g. Analytics production" hint="Shown across XamOps." error={touched ? errors.name : null} />
          <TextField
            id="gcp-project"
            label="Project ID"
            value={projectId}
            onChange={setProjectId}
            placeholder="my-project-123"
            hint="Lowercase, as in the project picker. Not the project number."
            error={touched || duplicate ? errors.projectId : null}
            mono
          />
          <GcpAccessOptions value={access} onChange={setAccess} />
        </StepForm>
      )}

      {step === 1 && (
        <StepForm
          key="sa"
          title="Service account"
          lead={
            <>
              Open Cloud Shell in project <span className={FONT_MONO}>{pid}</span> and run this. It turns on the APIs XamOps
              reads, creates the <span className={FONT_MONO}>xamops</span> service account, and saves a key file.
            </>
          }
          submitLabel="Continue"
          onBack={() => goTo(0)}
          onSubmit={() => {
            setTouched(true);
            if (!key.error) goTo(2);
          }}
        >
          <CodeBlock title="Cloud Shell" code={command} />
          <a href="https://shell.cloud.google.com/" target="_blank" rel="noopener noreferrer" className={`${BTN_SECONDARY} ${SIZE_SM}`}>
            Open Cloud Shell <ExternalIcon />
          </a>
          <Banner tone="neutral" title="Who can run it" className="mb-5 mt-4">
            Project Owner, or someone with Project IAM Admin, Service Account Admin, Service Account Key Admin and Service
            Usage Admin.{access === 'read-write' && ' Read and write also needs Role Administrator and Compute Viewer.'}
          </Banner>
          <Field
            id="gcp-key"
            label="Service account key (JSON)"
            hint={<>Paste the whole of <span className={FONT_MONO}>xamops-{pid || 'PROJECT_ID'}-key.json</span>. The script prints its path. XamOps stores it encrypted and never shows it again.</>}
            error={touched ? key.error : null}
          >
            {(describedBy, invalid) => (
              <textarea
                id="gcp-key"
                rows={7}
                value={keyJson}
                onChange={(e) => setKeyJson(e.target.value)}
                placeholder={'{\n  "type": "service_account",\n  "project_id": "…",\n  "private_key": "…",\n  "client_email": "xamops@…"\n}'}
                aria-describedby={describedBy}
                aria-invalid={invalid || undefined}
                spellCheck={false}
                className={`${TEXTAREA} resize-y`}
              />
            )}
          </Field>
          {!key.error && key.projectId && key.projectId !== pid && (
            <Banner tone="warn" title="This key is from another project">
              It belongs to <span className={FONT_MONO}>{key.projectId}</span>, not <span className={FONT_MONO}>{pid}</span>. That
              works only if its service account has access to {pid}. The script creates one in {pid} itself.
            </Banner>
          )}
        </StepForm>
      )}

      {step === 2 && (
        <StepForm
          key="billing"
          title="Billing export"
          lead="Choose where XamOps reads this project’s costs from."
          submitLabel="Continue"
          onBack={() => goTo(1)}
          onSubmit={() => {
            setTouched(true);
            if (!errors.table) goTo(3);
          }}
        >
          <div className="mb-4 grid gap-2">
            <OptionCard
              name="gcp-billing"
              value="OWN_EXPORT"
              checked={billingSource === 'OWN_EXPORT'}
              onSelect={() => setBillingSource('OWN_EXPORT')}
              title="BigQuery billing export"
              description="Costs come from your billing export table in BigQuery."
            />
            <OptionCard
              name="gcp-billing"
              value="XAMMER_CSP_DATASET"
              checked={billingSource === 'XAMMER_CSP_DATASET'}
              onSelect={() => { setBillingSource('XAMMER_CSP_DATASET'); setBillingTable(''); }}
              title="Billed through Xammer"
              description="Costs come from Xammer’s billing dataset. No table needed. Choose this only if Xammer bills this project; otherwise every cost widget shows zero."
            />
          </div>
          {billingSource === 'OWN_EXPORT' && (
            <>
              <TextField
                id="gcp-table"
                label="Billing export table"
                optional
                value={billingTable}
                onChange={setBillingTable}
                placeholder="project.billing_export.gcp_billing_export_v1_XXXXXX"
                hint="Format: project.dataset.table. You can add it later from Accounts."
                error={touched ? errors.table : null}
                mono
              />
              <ol className={`m-0 list-decimal space-y-1 pl-5 text-[13px] ${MUTED}`}>
                <li>
                  In the Google Cloud console, open{' '}
                  <a href="https://console.cloud.google.com/billing" target="_blank" rel="noopener noreferrer" className={LINK}>Billing</a>,
                  then Billing export, then BigQuery export.
                </li>
                <li>Edit Standard usage cost, pick a project and a dataset (for example billing_export), and save.</li>
                <li>Share the dataset with the xamops service account as BigQuery Data Viewer.</li>
                <li>Copy the table name. A new export can take up to 24 hours to appear.</li>
              </ol>
            </>
          )}
        </StepForm>
      )}

      {step === 3 && (
        <StepForm
          key="review"
          title="Review and connect"
          lead="XamOps checks the service account against the project when you connect."
          submitLabel={submitting ? 'Connecting…' : 'Connect project'}
          submitting={submitting}
          onBack={() => goTo(2)}
          onSubmit={async () => {
            setSubmitting(true);
            setSubmitError(null);
            const result = await connectGcpProject({
              accountName: name.trim(),
              projectId: pid,
              accessType: access,
              serviceAccountKey: keyJson.trim(),
              billingSource,
              billingExportTable: billingTable.trim() || undefined,
            });
            setSubmitting(false);
            if (result.ok) setDone({ gcpAccessType: result.gcpAccessType });
            else setSubmitError(result.error ?? 'Could not connect the project.');
          }}
        >
          <KeyValueList
            rows={[
              { label: 'Name', value: name.trim(), action: <EditButton what="name" onClick={() => goTo(0)} /> },
              { label: 'Project ID', value: pid, mono: true, action: <EditButton what="project id" onClick={() => goTo(0)} /> },
              { label: 'Access', value: access === 'read-write' ? 'Read & write' : 'Read-only', action: <EditButton what="access" onClick={() => goTo(0)} /> },
              { label: 'Service account', value: key.clientEmail ?? '—', mono: true, action: <EditButton what="service account" onClick={() => goTo(1)} /> },
              {
                label: 'Cost data',
                value: billingSource === 'XAMMER_CSP_DATASET' ? 'Xammer billing dataset' : billingTable.trim() || 'No table yet',
                mono: billingSource === 'OWN_EXPORT' && !!billingTable.trim(),
                action: <EditButton what="cost data" onClick={() => goTo(2)} />,
              },
            ]}
          />
          {billingSource === 'OWN_EXPORT' && !billingTable.trim() && (
            <Banner tone="warn" title="No billing table">You can connect now, but costs won’t show until you add one.</Banner>
          )}
          {submitError && <Banner tone="bad" live title="XamOps couldn’t connect the project" className="mt-3">{submitError}</Banner>}
        </StepForm>
      )}
    </FlowFrame>
  );
};

export default GcpFlow;
