/**
 * Connect an Azure subscription: details, the PowerShell setup script, its JSON output, then review
 * and connect. Running it again for a subscription XamOps already has replaces that subscription's
 * credentials, which is how an expired secret or a missing cost export is fixed.
 */
import React, { useEffect, useMemo, useState } from 'react';
import type { CloudAccount } from '../../types/accountManager';
import type { AzureCredentials } from '../../types/addAccount';
import { connectAzureSubscription } from '../../api/accountOnboardingApi';
import { FlowFrame, FlowSuccess, StepForm } from './FlowFrame';
import {
  BTN_SECONDARY, Banner, CodeBlock, EditButton, ExternalIcon, Field, FONT_MONO, KeyValueList, MUTED, SIZE_SM,
  TEXTAREA, TextField, ToneIcon,
} from '../Accounts/kit';

const STEPS = [
  { title: 'Subscription details', hint: 'Name and ID' },
  { title: 'Run the setup script', hint: 'PowerShell in Cloud Shell' },
  { title: 'Credentials', hint: 'Paste the script output' },
  { title: 'Review and connect', hint: 'Confirm and save' },
];

const SCRIPT_URL = 'https://xamops-azure-connector1.s3.ap-south-1.amazonaws.com/setup-xamops-connection1.ps';
const GUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** snake_case and kebab-case keys from the script become camelCase. */
const toCamel = (s: string): string => s.replace(/[-_]([a-z])/gi, (_, c: string) => c.toUpperCase());

interface Parsed {
  error: string | null;
  credentials?: Omit<AzureCredentials, 'accountName'>;
}

function parseCredentials(json: string, subscriptionId: string): Parsed {
  if (!json.trim()) return { error: 'Paste the JSON the script printed.' };
  let raw: Record<string, unknown>;
  try {
    raw = JSON.parse(json);
  } catch {
    return { error: 'This isn’t valid JSON. Paste everything between the braces, including them.' };
  }
  const c: Record<string, string> = {};
  Object.entries(raw ?? {}).forEach(([k, v]) => { if (typeof v === 'string') c[toCamel(k)] = v; });
  const missing = (['tenantId', 'subscriptionId', 'clientId', 'clientSecret'] as const).filter((f) => !c[f]);
  if (missing.length) return { error: `The output is missing ${missing.join(', ')}. Run the script again and copy all of it.` };
  if (subscriptionId && c.subscriptionId.toLowerCase() !== subscriptionId.toLowerCase()) {
    return { error: `These credentials are for subscription ${c.subscriptionId}, not ${subscriptionId}. Run the script in the right subscription, or go back and change the ID.` };
  }
  return {
    error: null,
    credentials: {
      tenantId: c.tenantId,
      subscriptionId: c.subscriptionId,
      clientId: c.clientId,
      clientSecret: c.clientSecret,
      // The backend creates the cost export from these and reports them missing when absent.
      billingResourceGroup: c.billingResourceGroup,
      billingStorageAccountId: c.billingStorageAccountId,
      principalId: c.principalId,
      access: c.access,
    },
  };
}

interface AzureFlowProps {
  existingAccounts: CloudAccount[];
  onAddAnother: () => void;
  /** Set when the Accounts page sends a subscription here to fix it ("Run setup again"). */
  initialSubscriptionId?: string;
}

const AzureFlow: React.FC<AzureFlowProps> = ({ existingAccounts, onAddAnother, initialSubscriptionId = '' }) => {
  const [step, setStep] = useState(0);
  const [touched, setTouched] = useState(false);
  const [name, setName] = useState('');
  const [subscriptionInput, setSubscriptionInput] = useState(initialSubscriptionId);
  const [json, setJson] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [submitError, setSubmitError] = useState<string | null>(null);
  const [done, setDone] = useState<{ warning?: string } | null>(null);

  const subscriptionId = subscriptionInput.trim();
  const existing = existingAccounts.find((a) => a.provider === 'Azure' && a.id?.toLowerCase() === subscriptionId.toLowerCase());

  // Re-running setup renames the subscription to whatever is typed, so start from its current name.
  useEffect(() => {
    if (existing && !name.trim()) setName(existing.name);
    // Only when the matched subscription changes; typing a name must not be overwritten.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [existing?.dbId]);
  const parsed = useMemo(() => parseCredentials(json, subscriptionId), [json, subscriptionId]);
  const errors = {
    name: name.trim() ? null : 'Enter a name.',
    subscription: GUID.test(subscriptionId) ? null : 'Subscription IDs look like 00000000-0000-0000-0000-000000000000.',
  };
  const goTo = (next: number) => {
    setTouched(false);
    setStep(next);
  };

  if (done) {
    return (
      <FlowSuccess
        title={`${name.trim()} is connected`}
        message="Azure accepted the service principal’s credentials. Role assignments can take a few minutes to apply, so the first data may lag."
        warning={done.warning}
        summary={[
          { label: 'Provider', value: 'Microsoft Azure' },
          { label: 'Subscription ID', value: subscriptionId, mono: true },
          { label: 'Access', value: 'Read-only' },
          { label: 'Cost data', value: done.warning ? 'Not set up' : 'Cost Management export' },
        ]}
        onAddAnother={onAddAnother}
        accountsHref="/account-manager"
      />
    );
  }

  const c = parsed.credentials;
  const found: [string, string | undefined, boolean][] = c
    ? [
        ['Tenant ID', c.tenantId, true],
        ['Subscription ID', c.subscriptionId, true],
        ['Client ID', c.clientId, true],
        ['Client secret', c.clientSecret ? 'Present' : undefined, true],
        ['Billing storage account', c.billingStorageAccountId, false],
        ['Billing resource group', c.billingResourceGroup, false],
      ]
    : [];

  return (
    <FlowFrame steps={STEPS} current={step}>
      {step === 0 && (
        <StepForm
          key="details"
          title="Subscription details"
          lead="Connect one Azure subscription."
          submitLabel="Continue"
          onSubmit={() => {
            setTouched(true);
            if (!errors.name && !errors.subscription) goTo(1);
          }}
        >
          <TextField id="az-name" label="Account name" value={name} onChange={setName} placeholder="e.g. Enterprise production" hint="Shown across XamOps." error={touched ? errors.name : null} />
          <TextField
            id="az-subscription"
            label="Subscription ID"
            value={subscriptionInput}
            onChange={setSubscriptionInput}
            placeholder="00000000-0000-0000-0000-000000000000"
            hint="In the Azure portal, under Subscriptions."
            error={touched ? errors.subscription : null}
            mono
          />
          {existing && !errors.subscription && (
            <Banner tone="info" title={`XamOps already has this subscription as ${existing.name}`}>
              Running the setup again replaces its credentials and renames it to the name above. Use this to fix an expired
              secret or a missing cost export.
            </Banner>
          )}
        </StepForm>
      )}

      {step === 1 && (
        <StepForm
          key="script"
          title="Run the setup script"
          lead="Open Azure Cloud Shell, choose PowerShell, and run these in order. The script creates a service principal with Reader on the subscription, and a storage account for the cost export."
          submitLabel="Continue"
          onBack={() => goTo(0)}
          onSubmit={() => goTo(2)}
        >
          <a href="https://shell.azure.com/" target="_blank" rel="noopener noreferrer" className={`${BTN_SECONDARY} ${SIZE_SM} mb-3`}>
            Open Azure Cloud Shell <ExternalIcon />
          </a>
          <CodeBlock title="1. Sign in" code="Connect-AzAccount -UseDeviceAuthentication" />
          <CodeBlock title="2. Pick the subscription" code={`Set-AzContext -Subscription "${subscriptionId}"`} />
          <CodeBlock title="3. Download the script" code={`Invoke-WebRequest -Uri "${SCRIPT_URL}" -OutFile "setup-xamops-connection.ps1"`} />
          <CodeBlock title="4. Run it" code={'. .\\setup-xamops-connection.ps1'} className="mb-0" />
        </StepForm>
      )}

      {step === 2 && (
        <StepForm
          key="credentials"
          title="Credentials"
          lead="The script prints a JSON block at the end. Paste all of it here. XamOps stores the client secret encrypted and never shows it again."
          submitLabel="Continue"
          onBack={() => goTo(1)}
          onSubmit={() => {
            setTouched(true);
            if (!parsed.error) goTo(3);
          }}
        >
          <Field id="az-json" label="Script output (JSON)" error={touched || (json.trim() && parsed.error?.startsWith('These credentials')) ? parsed.error : null}>
            {(describedBy, invalid) => (
              <textarea
                id="az-json"
                rows={8}
                value={json}
                onChange={(e) => setJson(e.target.value)}
                placeholder={'{\n  "tenant_id": "…",\n  "subscription_id": "…",\n  "client_id": "…",\n  "client_secret": "…"\n}'}
                aria-describedby={describedBy}
                aria-invalid={invalid || undefined}
                spellCheck={false}
                className={`${TEXTAREA} resize-y`}
              />
            )}
          </Field>
          {c && (
            <ul className="m-0 list-none rounded border border-[#e4e4e4] p-0">
              {found.map(([label, value, required]) => (
                <li key={label} className="grid grid-cols-[18px_150px_minmax(0,1fr)] items-center gap-2 border-b border-[#e4e4e4] px-3 py-2 text-[13px] last:border-b-0">
                  <ToneIcon tone={value ? 'ok' : required ? 'bad' : 'warn'} />
                  <span className={MUTED}>{label}</span>
                  <span className={`min-w-0 truncate ${value && label !== 'Client secret' ? `${FONT_MONO} text-[12.5px]` : ''}`}>
                    {value ?? 'Not in the output'}
                  </span>
                </li>
              ))}
            </ul>
          )}
          {c && !c.billingStorageAccountId && (
            <Banner tone="warn" title="No billing storage account in the output" className="mt-3">
              Without it XamOps can’t create the cost export, so spend won’t show for this subscription. Check that the
              script finished without errors.
            </Banner>
          )}
        </StepForm>
      )}

      {step === 3 && c && (
        <StepForm
          key="review"
          title="Review and connect"
          lead="XamOps asks Azure for a token with these credentials before saving them, then creates the cost export."
          submitLabel={submitting ? 'Connecting…' : existing ? 'Update subscription' : 'Connect subscription'}
          submitting={submitting}
          onBack={() => goTo(2)}
          onSubmit={async () => {
            setSubmitting(true);
            setSubmitError(null);
            const result = await connectAzureSubscription({ ...c, accountName: name.trim() });
            setSubmitting(false);
            if (result.ok) setDone({ warning: result.warning });
            else setSubmitError(result.error ?? 'Could not connect the subscription.');
          }}
        >
          <KeyValueList
            rows={[
              { label: 'Name', value: name.trim(), action: <EditButton what="name" onClick={() => goTo(0)} /> },
              { label: 'Subscription ID', value: c.subscriptionId, mono: true, action: <EditButton what="subscription" onClick={() => goTo(0)} /> },
              { label: 'Tenant ID', value: c.tenantId, mono: true, action: <EditButton what="credentials" onClick={() => goTo(2)} /> },
              { label: 'Client ID', value: c.clientId, mono: true, action: <EditButton what="credentials" onClick={() => goTo(2)} /> },
              { label: 'Access', value: 'Read-only (Reader)' },
            ]}
          />
          {existing && (
            <Banner tone="info">This replaces the credentials of {existing.name}.</Banner>
          )}
          {submitError && <Banner tone="bad" live title="XamOps couldn’t connect the subscription" className="mt-3">{submitError}</Banner>}
        </StepForm>
      )}
    </FlowFrame>
  );
};

export default AzureFlow;
