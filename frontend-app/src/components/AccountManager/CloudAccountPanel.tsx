import React from 'react';
import type { CloudAccount } from '../../types/accountManager';
import type { StackVerdict } from '../../api/stackApi';
import { SidePanel } from '../Accounts/overlays';
import {
  BTN_DANGER_OUTLINE, BTN_SECONDARY, Banner, DetailList, FONT_MONO, MUTED, PanelHeading, ProviderLogo, SIZE_SM,
  Spinner, StatusLabel, type DetailItem,
} from '../Accounts/kit';
import {
  PROVIDER_NAME, STATUS_LABEL, STATUS_TONE, healthOf, idLabelOf, identifierOf, relativeTime,
  type FixKind, type Tone,
} from '../Accounts/accountHealth';
import type { useStackActions } from './useStackActions';

/**
 * Titles say what the stack check found ("The stack was deleted"), not how the check went. Tone is
 * split three ways: "busy, try again shortly" is not a failure, and colouring it as one sends people
 * looking for a problem that does not exist.
 */
const VERDICT: Record<StackVerdict, { title: string; tone: Tone }> = {
  HEALTHY: { title: 'The stack is healthy', tone: 'ok' },
  BUSY: { title: 'The stack is busy right now', tone: 'info' },
  NO_CFN_PERMISSION: { title: 'This account can’t be inspected yet', tone: 'warn' },
  STACK_DELETED: { title: 'The stack was deleted', tone: 'bad' },
  STACK_REPLACED: { title: 'A different stack has taken its place', tone: 'warn' },
  UNUPDATABLE: { title: 'AWS won’t update this stack', tone: 'bad' },
  ROLLBACK_STUCK: { title: 'A previous update is stuck', tone: 'bad' },
  NOT_STACK_MANAGED: { title: 'No stack created this role', tone: 'warn' },
  CONNECTION_BROKEN: { title: 'The connection itself is broken', tone: 'bad' },
  UNKNOWN: { title: 'The check didn’t complete', tone: 'neutral' },
};

/** First and last four characters; Copy still copies all of it. */
const masked = (value: string) => (value.length > 12 ? `${value.slice(0, 4)}••••${value.slice(-4)}` : '••••');

interface CloudAccountPanelProps {
  account: CloudAccount | null;
  onClose: () => void;
  onFix: (account: CloudAccount, kind: FixKind) => void;
  onEditBillingTable: (account: CloudAccount) => void;
  onRemove: (account: CloudAccount) => void;
  stack: ReturnType<typeof useStackActions>;
}

const CloudAccountPanel: React.FC<CloudAccountPanelProps> = ({ account, onClose, onFix, onEditBillingTable, onRemove, stack }) => {
  if (!account) return null;

  const health = healthOf(account);
  const id = identifierOf(account);
  const isAws = account.provider === 'AWS';
  const inFlight = stack.checking?.dbId === account.dbId ? stack.checking : null;
  const check = stack.check?.dbId === account.dbId ? stack.check : null;
  const gcpSource = account.billingSource ?? (account.cspManaged ? 'XAMMER_CSP_DATASET' : 'OWN_EXPORT');
  const gcpUsesTable = account.provider === 'GCP' && gcpSource !== 'XAMMER_CSP_DATASET';

  const connection: DetailItem[] = [
    { term: idLabelOf(account.provider), value: id || 'Not known yet', mono: !!id, copy: id || undefined },
    {
      term: 'Access',
      value: (
        <>
          {health.access.label}
          {account.autoSpottingAccess === 'AUTOSPOTTING_ONLY' && (
            <span className="ml-2 inline-flex items-center rounded border border-[#E5E5E5] bg-white px-1.5 py-0.5 align-middle text-[11px] font-medium text-[#525252]">
              Read-only + AutoSpotting
            </span>
          )}
          {health.access.detail && <span className={`block text-[12px] ${MUTED}`}>{health.access.detail}</span>}
        </>
      ),
    },
  ];
  if (isAws) {
    connection.push({
      term: 'IAM role',
      value: account.roleArn || 'Not verified yet',
      mono: !!account.roleArn,
      copy: account.roleArn || undefined,
    });
    if (account.externalId) {
      connection.push({ term: 'External ID', value: masked(account.externalId), mono: true, copy: account.externalId });
    }
    if (account.stackName) {
      connection.push({
        term: 'Stack',
        value: (
          <>
            <span className={FONT_MONO}>{account.stackName}</span>
            <span className={`block text-[12px] ${MUTED}`}>
              {[account.stackRegion, account.stackStatus, account.stackCheckedAt && `checked ${relativeTime(account.stackCheckedAt)}`]
                .filter(Boolean)
                .join(' · ')}
            </span>
          </>
        ),
      });
    }
  }
  if (account.provider === 'GCP') {
    if (account.gcpServiceAccountEmail) {
      connection.push({ term: 'Service account', value: account.gcpServiceAccountEmail, mono: true, copy: account.gcpServiceAccountEmail });
    }
    if (account.gcpAuthMode) {
      connection.push({ term: 'Signs in with', value: account.gcpAuthMode === 'KEY' ? 'Service account key' : 'Workload identity federation' });
    }
  }
  if (account.provider === 'Azure') {
    if (account.azureTenantId) connection.push({ term: 'Tenant ID', value: account.azureTenantId, mono: true, copy: account.azureTenantId });
    connection.push({ term: 'Signs in with', value: 'Service principal' });
  }

  const cost: DetailItem[] = [{ term: 'Source', value: health.cost.label === '—' ? 'Not reported' : health.cost.label }];
  if (gcpUsesTable) {
    cost.push({
      term: 'Billing table',
      value: account.billingExportTable || 'Not set',
      mono: !!account.billingExportTable,
    });
  }

  const fix = health.problem?.fix;
  // aria-disabled rather than disabled while busy: a disabled button drops keyboard focus out of the panel.
  const footerButton = (label: string, onClick: () => void, busy = false) => (
    <button
      type="button"
      onClick={() => { if (!busy && !inFlight) onClick(); }}
      aria-disabled={busy || undefined}
      className={`${BTN_SECONDARY} ${SIZE_SM} aria-disabled:cursor-progress aria-disabled:opacity-60`}
    >
      {busy && <Spinner />}
      {label}
    </button>
  );

  return (
    <SidePanel
      isOpen
      onClose={onClose}
      leading={<ProviderLogo provider={account.provider} size="lg" />}
      title={account.name}
      subtitle={
        <>
          <span>{PROVIDER_NAME[account.provider] ?? account.provider}</span>
          <span aria-hidden="true">·</span>
          <StatusLabel tone={STATUS_TONE[health.status]}>{STATUS_LABEL[health.status]}</StatusLabel>
        </>
      }
      footer={
        <>
          {isAws && account.status === 'CONNECTED' && footerButton('Update stack', () => void stack.updateStack(account), !!inFlight?.forUpdate)}
          {isAws && account.status !== 'PENDING' && !!account.id && footerButton('Check stack', () => void stack.checkStack(account), !!inFlight && !inFlight.forUpdate)}
          {gcpUsesTable && account.billingExportTable && footerButton('Change billing table', () => onEditBillingTable(account))}
          <button type="button" onClick={() => onRemove(account)} className={`${BTN_DANGER_OUTLINE} ${SIZE_SM} ml-auto`}>
            Remove
          </button>
        </>
      }
    >
      {health.problem && (
        <Banner
          tone={health.status === 'pending' ? 'warn' : 'bad'}
          title={health.problem.title}
          className="mt-3"
          action={fix && (
            <button type="button" onClick={() => onFix(account, fix.kind)} className={`${BTN_SECONDARY} ${SIZE_SM}`}>
              {fix.label}
            </button>
          )}
        >
          {health.problem.detail}
        </Banner>
      )}
      {!health.problem && health.cost.state === 'waiting' && (
        <Banner tone="info" title="Costs aren’t in yet" className="mt-3">{health.cost.detail}</Banner>
      )}

      {check && (
        <Banner
          tone={VERDICT[check.result.verdict]?.tone ?? 'neutral'}
          title={VERDICT[check.result.verdict]?.title ?? 'Stack check'}
          live
          className="mt-3"
          action={
            check.result.verdict !== 'NOT_STACK_MANAGED' && check.result.verdict !== 'CONNECTION_BROKEN' && check.result.verdict !== 'HEALTHY' ? (
              <button type="button" onClick={() => void stack.openGuide(account, check.result)} className={`${BTN_SECONDARY} ${SIZE_SM}`}>
                Show manual update steps
              </button>
            ) : undefined
          }
        >
          <p>{check.result.detail}</p>
          {check.result.remedy && <p className="text-[#111]">{check.result.remedy}</p>}
          {(check.result.stackName || check.result.stackStatus) && (
            <p className={`${FONT_MONO} text-[12px]`}>
              {[check.result.stackName, check.result.stackStatus, check.result.stackRegion].filter(Boolean).join(' · ')}
            </p>
          )}
        </Banner>
      )}

      <PanelHeading>Connection</PanelHeading>
      <DetailList items={connection} />

      <PanelHeading>Cost data</PanelHeading>
      <DetailList items={cost} />
      {health.cost.detail && <p className={`mt-1.5 text-[12.5px] ${MUTED}`}>{health.cost.detail}</p>}
    </SidePanel>
  );
};

export default CloudAccountPanel;
