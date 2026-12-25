import React from 'react';
import type { GitHubConfig, JenkinsConfig } from '../../types/accountManager';
import type { AppConnection, AppId } from '../../hooks/useAppIntegrations';
import { SidePanel } from '../Accounts/overlays';
import {
  BTN_DANGER_OUTLINE, BTN_SECONDARY, Banner, DetailList, ExternalIcon, MUTED, PanelHeading, ProviderTag, SIZE_SM,
  StatusLabel, type DetailItem,
} from '../Accounts/kit';
import { PROVIDER_TAG, STATUS_LABEL, STATUS_TONE, jenkinsHealthOf, relativeTime } from '../Accounts/accountHealth';

/** The host of a saved Jenkins URL, for the panel title; the URL itself when it does not parse. */
export const jenkinsHost = (url: string): string => {
  try {
    return new URL(url).host || url;
  } catch {
    return url;
  }
};

const RemoveButton: React.FC<{ label: string; onClick: () => void }> = ({ label, onClick }) => (
  <button type="button" onClick={onClick} className={`${BTN_DANGER_OUTLINE} ${SIZE_SM} ml-auto`}>{label}</button>
);

export const GitHubPanel: React.FC<{ config: GitHubConfig; onClose: () => void; onRemove: (c: GitHubConfig) => void }> = ({
  config, onClose, onRemove,
}) => {
  const url = `https://github.com/${encodeURIComponent(config.owner)}/${encodeURIComponent(config.repo)}`;
  return (
    <SidePanel
      isOpen
      onClose={onClose}
      leading={<ProviderTag tag={PROVIDER_TAG.GitHub} size="lg" />}
      title={`${config.owner}/${config.repo}`}
      subtitle={<><span>GitHub Actions</span><span aria-hidden="true">·</span><StatusLabel tone="ok">Connected</StatusLabel></>}
      footer={
        <>
          <a href={url} target="_blank" rel="noopener noreferrer" className={`${BTN_SECONDARY} ${SIZE_SM}`}>
            View on GitHub <ExternalIcon />
          </a>
          <RemoveButton label="Remove" onClick={() => onRemove(config)} />
        </>
      }
    >
      <PanelHeading>Connection</PanelHeading>
      <DetailList items={[
        { term: 'Owner', value: config.owner, mono: true },
        { term: 'Repository', value: config.repo, mono: true },
        { term: 'Signs in with', value: 'Personal access token' },
      ]} />
      <PanelHeading>What XamOps reads</PanelHeading>
      <p className={`text-[13px] ${MUTED}`}>Workflow runs and their results for this repository, shown in CI/CD Pipelines.</p>
    </SidePanel>
  );
};

export const JenkinsPanel: React.FC<{ config: JenkinsConfig; onClose: () => void; onRemove: (c: JenkinsConfig) => void }> = ({
  config, onClose, onRemove,
}) => {
  const health = jenkinsHealthOf(config);
  const items: DetailItem[] = [
    { term: 'Address', value: config.jenkinsUrl, mono: true, copy: config.jenkinsUrl },
    { term: 'Username', value: config.username, mono: true },
    { term: 'Signs in with', value: 'API token' },
  ];
  if (config.lastSyncedAt) items.push({ term: 'Last synced', value: relativeTime(config.lastSyncedAt) });
  return (
    <SidePanel
      isOpen
      onClose={onClose}
      leading={<ProviderTag tag={PROVIDER_TAG.Jenkins} size="lg" />}
      title={jenkinsHost(config.jenkinsUrl)}
      subtitle={
        <>
          <span>Jenkins server</span>
          <span aria-hidden="true">·</span>
          <StatusLabel tone={STATUS_TONE[health.status]}>{STATUS_LABEL[health.status]}</StatusLabel>
        </>
      }
      footer={
        <>
          {/* Never a link to a quarantined URL. */}
          {!health.blocked && (
            <a href={config.jenkinsUrl} target="_blank" rel="noopener noreferrer" className={`${BTN_SECONDARY} ${SIZE_SM}`}>
              Open Jenkins <ExternalIcon />
            </a>
          )}
          <RemoveButton label="Remove" onClick={() => onRemove(config)} />
        </>
      }
    >
      {health.blocked && (
        <Banner tone="bad" title="Requests to this server are turned off" className="mt-3">
          <p>{health.note}</p>
          <p>Remove it, then add the server again with its HTTPS base address.</p>
        </Banner>
      )}
      <PanelHeading>Connection</PanelHeading>
      <DetailList items={items} />
      <PanelHeading>What XamOps reads</PanelHeading>
      <p className={`text-[13px] ${MUTED}`}>Build jobs and their results, shown in CI/CD Pipelines.</p>
    </SidePanel>
  );
};

export const APP_META: Record<AppId, { name: string; tag: string; place: string }> = {
  slack: { name: 'Slack', tag: PROVIDER_TAG.Slack, place: 'Workspace' },
  gchat: { name: 'Google Chat', tag: PROVIDER_TAG.GoogleChat, place: 'Space' },
};

export const AppPanel: React.FC<{ app: AppId; connection: AppConnection; onClose: () => void; onDisconnect: (app: AppId) => void }> = ({
  app, connection, onClose, onDisconnect,
}) => {
  const meta = APP_META[app];
  const where = app === 'slack' ? connection.workspaceId : connection.spaceName;
  const items: DetailItem[] = [];
  if (where) items.push({ term: meta.place, value: where, mono: app === 'slack' });
  if (connection.updatedAt) items.push({ term: 'Connected', value: relativeTime(connection.updatedAt) });
  return (
    <SidePanel
      isOpen
      onClose={onClose}
      leading={<ProviderTag tag={meta.tag} size="lg" />}
      title={meta.name}
      subtitle={<><span>App</span><span aria-hidden="true">·</span><StatusLabel tone="ok">Connected</StatusLabel></>}
      footer={<RemoveButton label="Disconnect" onClick={() => onDisconnect(app)} />}
    >
      {items.length > 0 && (
        <>
          <PanelHeading>Connection</PanelHeading>
          <DetailList items={items} />
        </>
      )}
      <PanelHeading>What it’s for</PanelHeading>
      <p className={`text-[13px] ${MUTED}`}>Your support messages and ticket updates arrive in {meta.name}. The connection is yours, not your team’s.</p>
    </SidePanel>
  );
};
