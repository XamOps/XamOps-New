/**
 * What can be connected, grouped, each with one line on what it gives, how it is set up and how
 * long that takes, and what is already connected.
 */
import React, { useState } from 'react';
import { Link } from 'react-router-dom';
import type { CloudAccount } from '../../types/accountManager';
import type { useAppIntegrations } from '../../hooks/useAppIntegrations';
import { Banner, FAINT, FONT_BODY, INK, MUTED, ProviderTag, Spinner } from '../Accounts/kit';
import { PROVIDER_TAG } from '../Accounts/accountHealth';

export type PickId = 'aws' | 'gcp' | 'azure' | 'github' | 'jenkins' | 'xamsecure';
export const PICK_IDS: PickId[] = ['aws', 'gcp', 'azure', 'github', 'jenkins', 'xamsecure'];

export const PICK_NAME: Record<PickId, string> = {
  aws: 'Amazon Web Services',
  gcp: 'Google Cloud',
  azure: 'Microsoft Azure',
  github: 'GitHub Actions',
  jenkins: 'Jenkins server',
  xamsecure: 'XamSecure on AWS',
};

export const PICK_TAG: Record<PickId, string> = {
  aws: PROVIDER_TAG.AWS,
  gcp: PROVIDER_TAG.GCP,
  azure: PROVIDER_TAG.Azure,
  github: PROVIDER_TAG.GitHub,
  jenkins: PROVIDER_TAG.Jenkins,
  xamsecure: PROVIDER_TAG.AWS,
};

interface CardProps {
  tag: string;
  title: string;
  description: string;
  method: string;
  status?: React.ReactNode;
  onClick?: () => void;
  href?: string;
  disabled?: boolean;
  busy?: boolean;
}

const CARD = 'block w-full rounded border bg-white p-3.5 text-left transition-colors hover:!transform-none hover:!shadow-none focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1f4fd1]';

const Card: React.FC<CardProps> = ({ tag, title, description, method, status, onClick, href, disabled, busy }) => {
  const body = (
    <span className="grid grid-cols-[44px_minmax(0,1fr)] gap-x-3">
      <ProviderTag tag={tag} size="lg" />
      <span className="min-w-0">
        <span className={`flex items-center gap-2 text-[14px] font-semibold ${INK}`}>
          {title}
          {busy && <Spinner />}
        </span>
        <span className={`mt-0.5 block text-[12.5px] ${MUTED}`}>{description}</span>
        <span className={`mt-1 block text-[12px] ${FAINT}`}>{method}</span>
        {status && <span className={`mt-1 block text-[12px] font-medium ${INK}`}>{status}</span>}
      </span>
    </span>
  );
  const cls = `${CARD} ${disabled ? 'cursor-not-allowed border-[#e4e4e4] opacity-55' : 'border-[#e4e4e4] hover:border-[#111]'}`;
  if (href && !disabled) return <Link to={href} className={cls}>{body}</Link>;
  return (
    <button type="button" onClick={onClick} disabled={disabled || busy} aria-disabled={disabled || undefined} className={cls}>
      {body}
    </button>
  );
};

const Group: React.FC<{ title: string; children: React.ReactNode }> = ({ title, children }) => (
  <section className="mb-6" aria-label={title}>
    <h2 className={`mb-2 mt-0 text-[13px] font-semibold ${MUTED} ${FONT_BODY}`}>{title}</h2>
    <div className="grid gap-2.5 sm:grid-cols-2 xl:grid-cols-3">{children}</div>
  </section>
);

const connectedCount = (accounts: CloudAccount[], provider: string) => {
  const n = accounts.filter((a) => a.provider === provider && a.status === 'CONNECTED').length;
  return n ? `${n} connected` : undefined;
};

interface ProviderPickerProps {
  accounts: CloudAccount[];
  githubCount: number;
  jenkinsCount: number;
  /** AWS accounts with XamSecure on, of all AWS accounts; null while loading, 'error' when it failed. */
  xamsecure: { protected: number; total: number } | null | 'error';
  apps: ReturnType<typeof useAppIntegrations>;
  onPick: (id: PickId) => void;
}

const ProviderPicker: React.FC<ProviderPickerProps> = ({ accounts, githubCount, jenkinsCount, xamsecure, apps, onPick }) => {
  const [appNote, setAppNote] = useState<{ ok: boolean; message: string } | null>(null);

  const connectApp = async (app: 'slack' | 'gchat') => {
    setAppNote(null);
    const result = app === 'slack' ? await apps.connectSlack() : await apps.connectGchat();
    if (result.message) setAppNote({ ok: result.ok, message: result.message });
  };

  const xamsecureStatus = xamsecure === 'error'
    ? 'Status unavailable'
    : xamsecure === null
      ? 'Checking…'
      : xamsecure.total === 0
        ? 'Connect an AWS account first'
        : `${xamsecure.protected} of ${xamsecure.total} AWS accounts protected`;

  return (
    <div>
      <p className={`mb-5 mt-0 text-[13.5px] ${MUTED}`}>Choose what to connect. You can add more later.</p>

      <Group title="Cloud accounts">
        <Card tag={PICK_TAG.aws} title={PICK_NAME.aws} description="Costs, usage and inventory through a cross-account IAM role." method="CloudFormation stack · about 5 minutes" status={connectedCount(accounts, 'AWS')} onClick={() => onPick('aws')} />
        <Card tag={PICK_TAG.gcp} title={PICK_NAME.gcp} description="Costs from your BigQuery billing export, inventory through a service account." method="Cloud Shell script · about 10 minutes" status={connectedCount(accounts, 'GCP')} onClick={() => onPick('gcp')} />
        <Card tag={PICK_TAG.azure} title={PICK_NAME.azure} description="Costs and inventory through a service principal with Reader access." method="PowerShell script · about 10 minutes" status={connectedCount(accounts, 'Azure')} onClick={() => onPick('azure')} />
      </Group>

      <Group title="CI/CD">
        <Card tag={PICK_TAG.github} title={PICK_NAME.github} description="Workflow runs and deployments for one repository." method="Personal access token · about 2 minutes" status={githubCount ? `${githubCount} connected` : undefined} onClick={() => onPick('github')} />
        <Card tag={PICK_TAG.jenkins} title={PICK_NAME.jenkins} description="Build jobs and failures from your Jenkins server." method="API token · about 2 minutes" status={jenkinsCount ? `${jenkinsCount} connected` : undefined} onClick={() => onPick('jenkins')} />
      </Group>

      <Group title="Security">
        <Card
          tag={PICK_TAG.xamsecure}
          title={PICK_NAME.xamsecure}
          description="Misconfiguration, vulnerability and threat findings for a connected AWS account."
          method="CloudFormation stack per account"
          status={xamsecureStatus}
          onClick={() => onPick('xamsecure')}
        />
        <Card tag={PROVIDER_TAG.GCP} title="XamSecure on Google Cloud" description="Security findings for Google Cloud projects." method="Not available yet" disabled />
        <Card tag={PROVIDER_TAG.Azure} title="XamSecure on Azure" description="Security findings for Azure subscriptions." method="Not available yet" disabled />
      </Group>

      <Group title="Apps">
        <Card
          tag={PROVIDER_TAG.Slack}
          title="Slack"
          description="Your support messages and ticket updates in Slack."
          method={apps.slack.connected ? 'Manage it under Accounts, Apps' : 'Sign in with Slack · about 1 minute'}
          status={apps.slack.connected ? 'Connected' : undefined}
          busy={apps.busy === 'slack'}
          href={apps.slack.connected ? '/account-manager?tab=apps' : undefined}
          onClick={() => void connectApp('slack')}
          disabled={apps.loading}
        />
        <Card
          tag={PROVIDER_TAG.GoogleChat}
          title="Google Chat"
          description="Your support messages and ticket updates in a Google Chat space."
          method={apps.gchat.connected ? 'Manage it under Accounts, Apps' : 'Sign in with Google · about 1 minute'}
          status={apps.gchat.connected ? `Connected${apps.gchat.spaceName ? `: ${apps.gchat.spaceName}` : ''}` : undefined}
          busy={apps.busy === 'gchat'}
          href={apps.gchat.connected ? '/account-manager?tab=apps' : undefined}
          onClick={() => void connectApp('gchat')}
          disabled={apps.loading}
        />
        <Card tag={PROVIDER_TAG.Teams} title="Microsoft Teams" description="Support messages in a Teams channel." method="Not available yet" disabled />
      </Group>
      {appNote && <Banner tone={appNote.ok ? 'ok' : 'bad'} live className="-mt-3">{appNote.message}</Banner>}
    </div>
  );
};

export default ProviderPicker;
