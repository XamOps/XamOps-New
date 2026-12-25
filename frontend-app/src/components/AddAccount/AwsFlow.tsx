/**
 * Connect an AWS account in four steps: details (account ID first), cost data, create the IAM
 * role (console, CLI or Terraform), then test and connect.
 *
 * The stack link is generated when the flow reaches the role step, which saves the account as
 * Pending; the test assumes the role and saves it as Connected. Where EventBridge is set up the
 * stack also reports in on its own, and the flow finishes as soon as it does.
 */
import React, { useEffect, useMemo, useState } from 'react';
import type { CloudAccount } from '../../types/accountManager';
import type { AccessType } from '../../types/addAccount';
import { stackKeyOf, useAwsOnboarding } from '../../hooks/useAwsOnboarding';
import CurSourceSelector, { type CurSourceSelection } from './CurSourceSelector';
import { AwsAccessOptions } from './AccessLevelOptions';
import { FlowFrame, FlowSuccess, StepForm } from './FlowFrame';
import { awsCliCommand, parseStackLink, terraformSnippet } from './awsStackCommands';
import {
  BTN_SECONDARY, Banner, CodeBlock, ExternalIcon, FONT_MONO, INK, KeyValueList, MUTED, SIZE_MD, SIZE_SM,
  Spinner, TextField, ToneIcon,
} from '../Accounts/kit';

const STEPS = [
  { title: 'Account details', hint: 'Name, ID and access' },
  { title: 'Cost data', hint: 'Where billing data lives' },
  { title: 'Create the IAM role', hint: 'Console, CLI or Terraform' },
  { title: 'Test and connect', hint: 'XamOps signs in once' },
];

type Method = 'console' | 'cli' | 'terraform';

const COST_LABEL: Record<string, string> = {
  OWN_CUR: 'New Cost and Usage Report in this account',
  EXISTING_CUR: 'Existing Cost and Usage Report',
  XAMMER_MPA_CUR: 'Billed through Xammer',
  COST_EXPLORER_ONLY: 'Cost Explorer API',
};

/** AWS shows account IDs as 1234-5678-9012; accept that and spaces. */
const normaliseAccountId = (value: string) => value.replace(/[\s-]/g, '');

interface AwsFlowProps {
  existingAccounts: CloudAccount[];
  onAddAnother: () => void;
}

const AwsFlow: React.FC<AwsFlowProps> = ({ existingAccounts, onAddAnother }) => {
  const aws = useAwsOnboarding();
  const [step, setStep] = useState(0);
  const [touched, setTouched] = useState(false);
  const [name, setName] = useState('');
  const [accountIdInput, setAccountIdInput] = useState('');
  const [access, setAccess] = useState<AccessType>('read-only');
  // Only "Create a report in this account" is offered today (see CurSourceSelector's OPTIONS).
  // When the other options come back, default to COST_EXPLORER_ONLY again.
  const [curSource, setCurSource] = useState<CurSourceSelection>({ billingSource: 'OWN_CUR' });
  const [method, setMethod] = useState<Method>('console');
  const [opened, setOpened] = useState(false);
  const [roleName, setRoleName] = useState('');
  const [test, setTest] = useState<{ ok: boolean; error?: string } | null>(null);
  const [done, setDone] = useState<'auto' | 'manual' | null>(null);

  const accountId = normaliseAccountId(accountIdInput);
  const input = { accountName: name, accessType: access, curSource };
  const staleStack = !!aws.stack && aws.stack.key !== stackKeyOf(input);
  const launch = useMemo(() => (aws.stack ? parseStackLink(aws.stack.url) : null), [aws.stack]);

  const duplicate = existingAccounts.find((a) => a.provider === 'AWS' && a.status !== 'PENDING' && a.id === accountId);
  const errors = {
    name: name.trim() ? null : 'Enter a name.',
    accountId: !/^\d{12}$/.test(accountId)
      ? 'Enter the 12-digit account ID, numbers only.'
      : duplicate
        ? `This account is already connected as ${duplicate.name}.${duplicate.status === 'FAILED' ? ' Verify it again from Accounts.' : ''}`
        : null,
  };

  // Reaching the role step generates the stack (once per set of inputs).
  useEffect(() => {
    if (step === 2 && !aws.preparing && (!aws.stack || staleStack)) {
      setOpened(false);
      void aws.prepareStack(input).then((s) => { if (s) setRoleName(s.roleName); });
    }
    // input is rebuilt every render; its parts are the real dependencies.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [step, staleStack]);

  // The stack reported in on its own: done, whichever step this is.
  useEffect(() => {
    if (aws.autoConnected && !done) setDone('auto');
  }, [aws.autoConnected, done]);

  const goTo = (next: number) => {
    setTouched(false);
    setStep(next);
  };

  if (done) {
    const connectedId = aws.autoConnectedAccountId || accountId;
    const otherAccount = done === 'auto' && aws.autoConnectedAccountId && aws.autoConnectedAccountId !== accountId;
    return (
      <FlowSuccess
        title={`${name.trim()} is connected`}
        message={
          <>
            {done === 'auto' ? 'The stack reported in and XamOps verified the role.' : 'XamOps signed in with the role and read the account.'}{' '}
            {curSource.billingSource === 'OWN_CUR' && 'Costs come from Cost Explorer until the first Cost and Usage Report arrives, within 24 hours.'}
          </>
        }
        warning={otherAccount ? `The stack reported in from account ${aws.autoConnectedAccountId}, not ${accountId}, so XamOps connected ${aws.autoConnectedAccountId}.` : undefined}
        summary={[
          { label: 'Provider', value: 'Amazon Web Services' },
          { label: 'Account ID', value: connectedId, mono: true },
          { label: 'Access', value: access === 'read-write' ? 'Read & write' : 'Read-only' },
          { label: 'IAM role', value: aws.stack?.roleName ?? roleName, mono: true },
        ]}
        onAddAnother={onAddAnother}
        accountsHref="/account-manager"
      />
    );
  }

  const listening = aws.autoConnectStatus === 'listening' || aws.autoConnectStatus === 'slow';
  const waitingBanner = aws.autoConnectStatus === 'listening' ? (
    <Banner tone="info" title="Waiting for the stack" className="mt-4">
      XamOps finishes on its own when the stack reaches CREATE_COMPLETE, usually in 1 to 3 minutes. You can also test the
      connection yourself at any point.
    </Banner>
  ) : aws.autoConnectStatus === 'slow' ? (
    <Banner tone="warn" title="This is taking longer than usual" className="mt-4">
      Still listening: if the stack completes, XamOps connects on its own. If it rolled back, check its Events tab in
      CloudFormation.
    </Banner>
  ) : aws.autoConnectStatus === 'stopped' ? (
    <Banner tone="neutral" title="Stopped waiting for the stack" className="mt-4">
      Check that it reached CREATE_COMPLETE in CloudFormation, then test the connection.
    </Banner>
  ) : null;

  return (
    <FlowFrame steps={STEPS} current={step}>
      {step === 0 && (
        <StepForm
          key="details"
          title="Account details"
          lead="Name the account the way your team refers to it."
          submitLabel="Continue"
          onSubmit={() => {
            setTouched(true);
            if (!errors.name && !errors.accountId) goTo(1);
          }}
        >
          <TextField id="aws-name" label="Account name" value={name} onChange={setName} placeholder="e.g. Payments production" hint="Shown across XamOps." error={touched ? errors.name : null} />
          <TextField
            id="aws-account-id"
            label="AWS account ID"
            value={accountIdInput}
            onChange={setAccountIdInput}
            placeholder="123456789012"
            hint="12 digits. In the AWS console, under your name at the top right."
            error={touched || duplicate ? errors.accountId : null}
            inputMode="numeric"
            maxLength={14}
            mono
          />
          <AwsAccessOptions value={access} onChange={setAccess} />
          {staleStack && (
            <Banner tone="warn" title="These changes need a new stack">
              XamOps already generated a stack for the earlier settings. Continuing generates a new one; if you deployed the
              old one, delete it in CloudFormation.
            </Banner>
          )}
        </StepForm>
      )}

      {step === 1 && (
        <StepForm
          key="cost"
          title="Cost data"
          lead="XamOps reads detailed costs from a Cost and Usage Report. Choose where this account’s report lives."
          submitLabel="Continue"
          onBack={() => goTo(0)}
          onSubmit={() => goTo(2)}
        >
          <CurSourceSelector value={curSource} onChange={setCurSource} />
        </StepForm>
      )}

      {step === 2 && (
        <StepForm
          key="role"
          title="Create the IAM role"
          lead={
            <>
              One role lets XamOps read {name.trim() || 'this account'}. You need permission to create IAM roles and
              CloudFormation stacks in account <span className={FONT_MONO}>{accountId}</span>.
            </>
          }
          submitLabel="Continue"
          submitDisabled={!aws.stack || aws.preparing}
          onBack={() => goTo(1)}
          onSubmit={() => goTo(3)}
        >
          {aws.preparing && (
            <p className={`flex items-center gap-2 text-[13px] ${MUTED}`}><Spinner label="Preparing the stack" /> Preparing the stack…</p>
          )}
          {!aws.preparing && aws.prepareError && (
            <Banner
              tone="bad"
              live
              title="XamOps couldn’t prepare the stack"
              action={
                <button type="button" onClick={() => void aws.prepareStack(input)} className={`${BTN_SECONDARY} ${SIZE_SM}`}>Try again</button>
              }
            >
              {aws.prepareError}
            </Banner>
          )}
          {!aws.preparing && aws.stack && (
            <>
              <KeyValueList
                rows={[
                  { label: 'Role name', value: aws.stack.roleName, mono: true, copy: aws.stack.roleName },
                  { label: 'External ID', value: aws.stack.externalId, mono: true, copy: aws.stack.externalId },
                  ...(launch
                    ? [
                        { label: 'Stack name', value: launch.stackName, mono: true, copy: launch.stackName },
                        { label: 'Region', value: launch.region, mono: true },
                      ]
                    : []),
                ]}
              />

              <div role="tablist" aria-label="Setup method" className="mb-3 inline-flex overflow-hidden rounded border border-[#d4d4d4]">
                {([
                  ['console', 'AWS console'],
                  ['cli', 'AWS CLI'],
                  ['terraform', 'Terraform'],
                ] as [Method, string][])
                  .filter(([m]) => m === 'console' || launch)
                  .map(([m, label]) => (
                    <button
                      key={m}
                      type="button"
                      role="tab"
                      aria-selected={method === m}
                      onClick={() => setMethod(m)}
                      className={`border-r border-[#d4d4d4] px-3 py-1.5 text-[12.5px] font-semibold last:border-r-0 hover:!transform-none hover:!shadow-none focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-[#1f4fd1] ${
                        method === m ? 'bg-[#111] text-white' : `bg-white ${MUTED} hover:text-[#111]`
                      }`}
                    >
                      {label}
                    </button>
                  ))}
              </div>

              {(method === 'console' || !launch) && (
                <>
                  <ol className={`m-0 mb-3 list-decimal space-y-1 pl-5 text-[13.5px] ${INK}`}>
                    <li>Sign in to AWS account <span className={FONT_MONO}>{accountId}</span> in this browser.</li>
                    <li>Open the stack below. The template, stack name and parameters are filled in.</li>
                    <li>Tick the box that allows CloudFormation to create IAM resources with custom names, then choose Create stack.</li>
                  </ol>
                  <a
                    href={aws.stack.url}
                    target="_blank"
                    rel="noopener noreferrer"
                    onClick={() => setOpened(true)}
                    className={`${BTN_SECONDARY} ${SIZE_MD}`}
                  >
                    Open CloudFormation in AWS <ExternalIcon />
                  </a>
                </>
              )}
              {method === 'cli' && launch && (
                <CodeBlock title={`Run in a terminal signed in to account ${accountId}`} code={awsCliCommand(launch)} />
              )}
              {method === 'terraform' && launch && (
                <>
                  <CodeBlock title="main.tf" code={terraformSnippet(launch)} />
                  <p className={`m-0 text-[12px] ${MUTED}`}>Apply it with credentials for account <span className={FONT_MONO}>{accountId}</span>.</p>
                </>
              )}

              {(opened || method !== 'console') && waitingBanner}
              <p className={`mb-0 mt-4 text-[12.5px] ${MUTED}`}>
                Accounts lists {name.trim()} as Pending until the role is verified.
              </p>
            </>
          )}
        </StepForm>
      )}

      {step === 3 && (
        <StepForm
          key="test"
          title="Test and connect"
          lead="XamOps signs in the way it always will, with the role and the External ID, then reads the account once."
          submitLabel={aws.verifying ? 'Testing…' : test && !test.ok ? 'Test again' : 'Test and connect'}
          submitting={aws.verifying}
          submitDisabled={!roleName.trim()}
          onBack={() => goTo(2)}
          onSubmit={async () => {
            setTest(null);
            const result = await aws.verify(accountId, roleName.trim());
            setTest(result);
            if (result.ok) setDone('manual');
          }}
        >
          <KeyValueList
            rows={[
              { label: 'Name', value: name.trim() },
              { label: 'Account ID', value: accountId, mono: true },
              { label: 'Access', value: access === 'read-write' ? 'Read & write' : 'Read-only' },
              { label: 'Cost data', value: COST_LABEL[curSource.billingSource] ?? curSource.billingSource },
              { label: 'IAM role', value: roleName, mono: true },
            ]}
          />

          <ul className="m-0 list-none rounded border border-[#e4e4e4] p-0">
            <li className="grid grid-cols-[18px_minmax(0,1fr)] gap-2 px-3 py-2.5 text-[13px]">
              {aws.verifying ? <Spinner className="mt-0.5" /> : <ToneIcon tone={test ? (test.ok ? 'ok' : 'bad') : 'neutral'} className="mt-0.5" />}
              <div>
                <span className={INK}>Sign in with the XamOps role and read the account</span>
                <p className={`m-0 mt-0.5 text-[12.5px] ${MUTED}`}>
                  {test && !test.ok ? 'Failed' : `Assume ${roleName || 'the role'} in ${accountId} with the External ID`}
                </p>
              </div>
            </li>
          </ul>

          {test && !test.ok && (
            <Banner
              tone="bad"
              live
              title="XamOps couldn’t sign in with the role"
              className="mt-3"
              action={<button type="button" onClick={() => goTo(2)} className={`${BTN_SECONDARY} ${SIZE_SM}`}>Back to setup</button>}
            >
              <p>{test.error}</p>
              <ul className="m-0 mt-1 list-disc space-y-0.5 pl-4">
                <li>The stack hasn’t finished: check that it shows CREATE_COMPLETE.</li>
                <li>The stack was created in another AWS account than <span className={FONT_MONO}>{accountId}</span>.</li>
                <li>The ExternalId parameter was edited. It must be <span className={FONT_MONO}>{aws.stack?.externalId}</span>.</li>
                <li>The template was changed, so the role has another name. Set it below.</li>
              </ul>
            </Banner>
          )}

          {listening && waitingBanner}

          <details className="mt-4 text-[13px]">
            <summary className={`cursor-pointer select-none ${MUTED} hover:text-[#111]`}>Deployed a modified template?</summary>
            <div className="mt-3">
              <TextField
                id="aws-role-name"
                label="IAM role name"
                value={roleName}
                onChange={setRoleName}
                hint="The role the stack created, from its Outputs tab."
                mono
              />
            </div>
          </details>
        </StepForm>
      )}
    </FlowFrame>
  );
};

export default AwsFlow;
