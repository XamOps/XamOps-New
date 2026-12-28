import React, { useState } from 'react';
import { AutoSpottingApiError, type AsConnection, type AsQuickCreate } from '../../../api/autospottingApi';
import { useAsVerifyPolling, useEnableAsOnly } from '../../../hooks/autospotting/useAsConnection';
import {
  AS_BTN_PRIMARY,
  AS_BTN_SECONDARY,
  AS_LINK,
  AS_MONO,
  AS_PANEL,
  AS_TEXT,
  AS_TEXT_MUTED,
  AS_TEXT_SECONDARY,
  asDotClass,
  type AsDot,
} from './asOnlyStyles';
import { reasonForError } from './reasons';

/** States in which the setup panel is shown (design 6.3, section 17 OQ-45). */
export function needsAsPanel(c: AsConnection | undefined): boolean {
  if (!c || !c.available || c.access === 'FULL') return false;
  if (c.access === 'READ_ONLY') return true;
  // AUTOSPOTTING_ONLY: the panel stays for the connected-but-blocked and re-check cases.
  return c.state === 'STACK_UNREADABLE' || c.permissionsVerified === false || !c.eventsEnabled;
}

/**
 * What the role can do, each with the IAM actions that back it. EnableAutoSpottingOnlyPanel.test.tsx checks every action
 * against cloudformation/xamops-autospotting-only-role.yml, so this text cannot drift from the role.
 */
export const AS_ROLE_CAPABILITIES: Array<{ text: string; actions: string[] }> = [
  { text: "Change an Auto Scaling group's instance settings", actions: ['autoscaling:UpdateAutoScalingGroup'] },
  { text: 'Add and remove the XamOps marker tags', actions: ['autoscaling:CreateOrUpdateTags', 'autoscaling:DeleteTags'] },
  { text: "Launch from the group's own launch templates", actions: ['ec2:RunInstances'] },
  { text: 'Hand EC2 the instance-profile roles you list in the AWS form', actions: ['iam:PassRole'] },
];
const CAN = AS_ROLE_CAPABILITIES.map(c => c.text);
const CANNOT = ['Delete resources', 'Terminate instances', 'Create users or roles', 'Read data in your storage'];
/** The plain failure sentence for a failure code; never a raw provider message. */
export function failureMessage(c: Pick<AsConnection, 'failureCode' | 'missingActions'>): string | null {
  switch (c.failureCode) {
    case 'ROLE_NOT_ASSUMABLE':
      return 'XamOps could not use the role yet. The stack may still be creating, or RoleNameSuffix or ExternalId was changed from what the link set.';
    case 'PERMISSIONS_MISSING':
      return `The role exists but is missing: ${(c.missingActions ?? []).join(', ') || 'some actions'}`;
    case 'LINK_EXPIRED':
      return 'This link expired. Create a new one.';
    case 'PROBE_UNAVAILABLE':
      return 'Could not check right now. Trying again.';
    case 'STACK_FAILED':
      return 'AWS could not create the stack. Open the stack events in the AWS console, then create a new link.';
    case 'STACK_NOT_FOUND':
      return 'XamOps can use the role but cannot find the stack that created it.';
    case 'STACK_READ_FAILED':
      return 'XamOps can use the role but could not read the stack.';
    case 'ROLE_EXPIRED':
      return 'The role stayed missing for 30 days, so the connection was closed. Create a new link to connect again.';
    default:
      return null;
  }
}

const Dot: React.FC<{ kind: AsDot }> = ({ kind }) => <span aria-hidden="true" className={asDotClass(kind)} />;

const Step: React.FC<{ n: number; dot: AsDot; label: string; status: string; children?: React.ReactNode }> = ({ n, dot, label, status, children }) => (
  <li className="flex items-start gap-3 py-2">
    <span className="mt-[5px]"><Dot kind={dot} /></span>
    <div className="min-w-0">
      <p className={`text-[13px] font-semibold ${AS_TEXT}`}>
        {n}. {label}
        <span className={`ml-2 text-[12px] font-medium ${AS_TEXT_MUTED}`}>{status}</span>
      </p>
      {children}
    </div>
  </li>
);

/** A white notice with a grey border and a state square; no tinted background. */
const Note: React.FC<{ dot: AsDot; title: string; role?: 'status' | 'alert'; children?: React.ReactNode }> = ({ dot, title, role = 'status', children }) => (
  <div role={role} aria-label={title} className="mt-4 flex items-start gap-3 rounded-md border border-neutral-200 bg-white px-3 py-2.5">
    <span className="mt-[5px]"><Dot kind={dot} /></span>
    <div className={`text-[13px] ${AS_TEXT_SECONDARY}`}>
      <p className={`font-semibold ${AS_TEXT}`}>{title}</p>
      {children}
    </div>
  </div>
);

interface Props {
  accountId: number;
  connection: AsConnection;
  /** Test hook: the poll interval in ms. */
  pollMs?: number;
}

/**
 * "Enable AutoSpotting only" (design 6.3): one panel on a read-only account with the role, the three steps with
 * status squares, and the states of the connection (waiting, probing, permissions missing, expired link, role
 * missing, stack unreadable). The stack link carries a secret, so it lives in this component's state only.
 */
const EnableAutoSpottingOnlyPanel: React.FC<Props> = ({ accountId, connection: c, pollMs }) => {
  const enable = useEnableAsOnly(accountId);
  const [link, setLink] = useState<AsQuickCreate | null>(null);
  const [error, setError] = useState<string | null>(null);
  const waiting = c.state === 'PENDING' && c.failureCode !== 'LINK_EXPIRED' && c.canManage;
  const verify = useAsVerifyPolling(accountId, waiting, pollMs);
  const checking = verify.isPending;

  const create = () => {
    setError(null);
    enable.mutate(undefined, {
      onSuccess: q => {
        setLink(q);
        window.open(q.url, '_blank', 'noopener,noreferrer');
      },
      onError: e => setError(e instanceof AutoSpottingApiError ? reasonForError(e) : 'Request failed. Try again.'),
    });
  };

  const expired = c.failureCode === 'LINK_EXPIRED';
  const roleMissing = c.state === 'ROLE_MISSING';
  const unreadable = c.state === 'STACK_UNREADABLE';
  const connected = c.state === 'CONNECTED';
  const permissionsMissing = connected && c.permissionsVerified === false;
  const eventsOff = connected && !c.eventsEnabled;
  const settingUp = c.state === 'PENDING' && (c.setupStatus === 'SETTING_UP' || c.failureCode === 'STACK_CREATING');
  const pendingFailure = c.state === 'PENDING' && !settingUp ? failureMessage(c) : null;
  const started = c.state === 'PENDING' || connected || link !== null;

  let step3: { dot: AsDot; status: string; text: string | null };
  if (connected && !permissionsMissing) step3 = { dot: 'connected', status: 'Connected', text: null };
  else if (permissionsMissing) step3 = { dot: 'attention', status: 'Permissions missing', text: null };
  else if (settingUp) step3 = { dot: 'probing', status: 'Setting up', text: 'AWS is still creating the stack. This can take a few minutes. XamOps checks every 10 seconds.' };
  else if (expired) step3 = { dot: 'failure', status: 'Link expired', text: failureMessage(c) };
  else if (pendingFailure) step3 = { dot: 'failure', status: 'Not detected yet', text: pendingFailure };
  else if (c.state === 'PENDING') step3 = { dot: 'probing', status: 'Checking', text: null };
  else step3 = { dot: 'waiting', status: 'Waiting', text: null };

  const heading = roleMissing ? 'AutoSpotting access was removed' : unreadable ? 'AutoSpotting is connected but blocked' : 'Enable AutoSpotting only';
  const canManage = c.canManage;

  return (
    <section aria-label="Enable AutoSpotting only" className={`${AS_PANEL} mb-5 p-5`}>
      <h2 className={`text-[18px] font-semibold ${AS_TEXT}`} style={{ fontFamily: "'Barlow Condensed', 'Plus Jakarta Sans', system-ui, sans-serif" }}>
        {heading}
      </h2>
      <p className={`mt-1 text-[13px] ${AS_TEXT_SECONDARY}`}>
        XamOps stays read-only in this account. This adds one role that can change Auto Scaling groups, and nothing else.
      </p>

      {roleMissing && (
        <Note dot="attention" title="AutoSpotting access to this account was removed">
          <p className="mt-1">
            Groups already on Spot stay on Spot and XamOps cannot change them until the stack is recreated. The same link reuses the stored
            ExternalId.
          </p>
        </Note>
      )}
      {unreadable && (
        <Note dot="attention" title="Conversions are paused">
          <p className="mt-1">{failureMessage(c) ?? 'XamOps can use the role but the stack is not healthy.'}</p>
        </Note>
      )}
      {permissionsMissing && (
        <Note dot="attention" title="The role is missing permissions">
          <p className="mt-1">{`The role exists but is missing: ${(c.missingActions ?? []).join(', ') || 'some actions'}`}</p>
          <p className="mt-1">Update the stack in the AWS console, then check again. XamOps does not change groups until the check passes.</p>
        </Note>
      )}
      {eventsOff && (
        <Note dot="attention" title="The event path is not deployed">
          <p className="mt-1">No region is covered and XamOps cannot convert groups. Update the stack so it creates the event path.</p>
        </Note>
      )}

      <div className="mt-4 grid gap-4 sm:grid-cols-2">
        <div>
          <h3 className={`text-[12px] font-semibold uppercase tracking-wide ${AS_TEXT_MUTED}`}>What the role can do</h3>
          <ul className={`mt-1 list-disc pl-5 text-[13px] ${AS_TEXT_SECONDARY}`}>{CAN.map(t => <li key={t}>{t}</li>)}</ul>
        </div>
        <div>
          <h3 className={`text-[12px] font-semibold uppercase tracking-wide ${AS_TEXT_MUTED}`}>It cannot</h3>
          <ul className={`mt-1 list-disc pl-5 text-[13px] ${AS_TEXT_SECONDARY}`}>{CANNOT.map(t => <li key={t}>{t}</li>)}</ul>
        </div>
      </div>

      {!canManage ? (
        <p className={`mt-4 text-[13px] font-semibold ${AS_TEXT}`}>Ask an account owner to enable this.</p>
      ) : (
        <>
          <ol className="mt-4 divide-y divide-neutral-100 border-y border-neutral-100" aria-label="Setup steps">
            <Step n={1} dot={started ? 'connected' : 'waiting'} label="Open AWS and create the stack" status={connected ? 'Done' : started ? 'Link issued' : 'Not started'}>
              {link && (
                <p className={`mt-1 text-[12px] ${AS_TEXT_MUTED}`}>
                  Did the AWS page not open?{' '}
                  <a href={link.url} target="_blank" rel="noopener noreferrer" className={AS_LINK}>Open the link</a>
                  {link.stackName && <span className={AS_MONO}>{` ${link.stackName}`}</span>}
                </p>
              )}
            </Step>
            <Step n={2} dot={connected ? 'connected' : 'waiting'} label="Tick the IAM acknowledgement and choose Create stack" status={connected ? 'Done' : 'In AWS'} />
            <Step n={3} dot={step3.dot} label="XamOps detects the role" status={step3.status}>
              {step3.text && <p className={`mt-1 text-[13px] ${AS_TEXT_SECONDARY}`} role={step3.dot === 'failure' ? 'alert' : 'status'}>{step3.text}</p>}
            </Step>
          </ol>
          <p className={`mt-3 text-[12px] ${AS_TEXT_MUTED}`}>
            The link carries a secret. Do not share this page or the link.
          </p>
          <p className={`mt-2 text-[12px] ${AS_TEXT_SECONDARY}`}>
            The role can pass to EC2 only the instance-profile roles you list in the AWS form. Listing them is required when a group's launch
            template uses an instance profile; leave the list blank and the role cannot pass any role. The stack also creates the event path (a
            small Lambda, an event bus, rules and queues in each region); typically under USD 1/month. Spot needs the EC2 Spot service-linked role
            (created automatically if missing).
          </p>
          <details className="mt-3">
            <summary className={`cursor-pointer text-[13px] font-semibold ${AS_TEXT}`}>Limit what AutoSpotting can touch</summary>
            <p className={`mt-2 text-[13px] ${AS_TEXT_SECONDARY}`}>
              These can be set only in the AWS console form: <span className={AS_MONO}>AllowedRegions</span>, <span className={AS_MONO}>RequireOptInTag</span> (the
              tag <span className={AS_MONO}>xamops:autospotting = enabled</span>) and <span className={AS_MONO}>AutoSpottingPassRoleArns</span>. A group tagged{' '}
              <span className={AS_MONO}>xamops:never-touch</span> is never changed.
            </p>
          </details>
          {error && (
            <p role="alert" className="mt-3 text-[13px] font-semibold text-red-700">{error}</p>
          )}
          <div className="mt-4 flex flex-wrap items-center gap-3">
            {!connected && !expired && (
              <button type="button" className={AS_BTN_PRIMARY} onClick={create} disabled={enable.isPending}>
                {roleMissing || c.state === 'DISCONNECTED' ? 'Open AWS CloudFormation again' : 'Open AWS CloudFormation'}
              </button>
            )}
            {(expired || c.state === 'DISCONNECTED') && (
              <button type="button" className={AS_BTN_SECONDARY} onClick={create} disabled={enable.isPending}>Create a new link</button>
            )}
            {(c.state === 'PENDING' || permissionsMissing || unreadable) && (
              <button type="button" className={AS_BTN_SECONDARY} onClick={() => verify.mutate()} disabled={checking || (permissionsMissing && !c.recheckAvailable)}>
                {permissionsMissing ? 'Check again' : 'Check now'}
              </button>
            )}
            {link?.templateUrl && (
              <a href={link.templateUrl} target="_blank" rel="noopener noreferrer" className={`${AS_LINK} text-[13px]`}>View template</a>
            )}
          </div>
          {c.throttled && <p className={`mt-2 text-[12px] ${AS_TEXT_MUTED}`}>XamOps checked a moment ago. Try again in a few seconds.</p>}
        </>
      )}
    </section>
  );
};

export default EnableAutoSpottingOnlyPanel;
