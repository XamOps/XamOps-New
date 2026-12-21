import React, { useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { ExternalLink } from 'lucide-react';
import { isXpDemo } from '../../../api/xampulseApi';
import { xampulseSetupApi } from '../../../api/xampulseSetupApi';
import { useAzureSetup } from '../../../hooks/xampulse/useXamPulseQueries';
import { Card, ErrorState, SkeletonBlock, StatusPill, friendlyError } from '../ui/ui';
import { SnippetBlock } from './OnboardingWizard';
import { formatAgo } from '../../../utils/xampulse/format';
import type { XpAccountRef, XpAzureSetup, XpAzureVm } from '../../../types/xampulse';

const AGENT_PILL = { ACTIVE: 'ok', PENDING: 'info', STALE: 'warn', REVOKED: 'crit', NONE: 'nodata' } as const;
const AGENT_LABEL = { ACTIVE: 'reporting', PENDING: 'waiting for first report', STALE: 'not reporting', REVOKED: 'revoked', NONE: 'no agent' } as const;

/** XamPulse runs on Linux VMs for now; Azure says which OS each VM has. */
export const isLinuxVm = (vm: XpAzureVm): boolean => vm.osType?.toLowerCase() === 'linux';

/** The VMs a plan would name: the saved ones, changed by the boxes ticked or cleared since. */
export function planOf(setup: XpAzureSetup, draft: ReadonlySet<string> | null): string[] {
  const ids = draft ?? new Set(setup.vms.filter((v) => v.planned).map((v) => v.vmId));
  return setup.vms.map((v) => v.vmId).filter((id) => ids.has(id));
}

/** Why a VM cannot be ticked, or undefined when it can. A VM already in the plan can always be taken out. */
export function cannotPlan(vm: XpAzureVm, admin: boolean): string | undefined {
  if (!admin) return 'Only administrators can change which VMs XamPulse watches.';
  if (vm.planned) return undefined;
  if (vm.name === undefined) return 'Azure no longer lists this VM.';
  if (!isLinuxVm(vm)) return 'XamPulse runs on Linux VMs for now.';
  return undefined;
}

const VmRow: React.FC<{ vm: XpAzureVm; checked: boolean; admin: boolean; onToggle: (on: boolean) => void }> = ({ vm, checked, admin, onToggle }) => {
  const blocked = cannotPlan(vm, admin);
  const label = vm.name ?? vm.vmId;
  const status = vm.agent.status;
  return (
    <tr>
      <td>
        <input type="checkbox" checked={checked} disabled={!admin || (blocked !== undefined && !checked)} title={blocked}
          aria-label={`Watch ${label}`} onChange={(e) => onToggle(e.target.checked)} />
      </td>
      <td>
        <span className="xp-cell-name">{label}</span>
        <span className="xp-cell-sub">{vm.name === undefined
          ? 'Azure no longer lists this VM. Untick it to take it out of the plan.'
          : [vm.resourceGroup, vm.location, vm.size].filter(Boolean).join(' · ')}</span>
      </td>
      <td>{vm.osType ?? 'unknown'}{vm.name !== undefined && !isLinuxVm(vm) && <span className="xp-cell-sub">Not supported yet</span>}</td>
      <td>{vm.powerState ?? 'unknown'}</td>
      <td>
        <span className={`xp-pill xp-pill--${AGENT_PILL[status]}`}>{AGENT_LABEL[status]}</span>
        {vm.agent.version && <span className="xp-cell-sub">Agent {vm.agent.version}{vm.agent.lastSeenAt ? ` · seen ${formatAgo(vm.agent.lastSeenAt)}` : ''}</span>}
        {vm.agent.install?.result === 'failed' && (
          <span className="xp-cell-sub xp-install-failed">Last install failed: {vm.agent.install.detail ?? 'see the installer\'s output on the VM'}</span>
        )}
      </td>
      <td>{vm.portalUrl
        ? <a href={vm.portalUrl} target="_blank" rel="noopener noreferrer" aria-label={`Open ${label} in the Azure portal`}>Portal <ExternalLink size={12} aria-hidden="true" /></a>
        : <span className="xp-muted">{'—'}</span>}</td>
    </tr>
  );
};

/** What blocks or limits the VM list right now: a failed read, a list that is not complete, or none read yet. */
const ListNotes: React.FC<{ s: XpAzureSetup }> = ({ s }) => <>
  {s.problem && (
    <div className={`xp-banner xp-banner--${s.problem.code === 'THROTTLED' || s.problem.code === 'UNAVAILABLE' ? 'warn' : 'crit'}`} role="alert">
      <strong>XamOps could not read this subscription's VMs.</strong> {s.problem.message}
      {s.listedAt && <> The list below is from {formatAgo(s.listedAt)}.</>}
    </div>
  )}
  {!s.listedAt && !s.problem && (
    <div className="xp-banner xp-banner--info" role="status">XamOps is reading this subscription's VMs from Azure. They appear here within a minute.</div>
  )}
  {s.listedAt && !s.listComplete && (
    <div className="xp-banner xp-banner--warn" role="note">This subscription has more VMs than XamOps lists at once, so some are missing below.</div>
  )}
</>;

const Commands: React.FC<{ c: NonNullable<XpAzureSetup['commands']>; release: string | undefined }> = ({ c, release }) => (
  <Card title="Install the agent" id="xp-azure-install">
    {!release && (
      <div className="xp-banner xp-banner--warn" role="note" style={{ marginBottom: 12 }}>
        <strong>Nothing installs yet.</strong> This XamOps server has no agent release for Azure VMs, so the installer checks in
        and leaves each VM as it is. Your plan is saved; VMs install the agent on their next check once a release is named.
      </div>
    )}
    <p className="xp-muted" style={{ marginTop: 0 }}>
      The installer checks the agent release's signature, then checks with XamOps every 30 minutes, so a change to the plan or
      to tracing reaches each VM within the half hour, and a VM taken out of the plan removes its agent.
    </p>
    {c.cloudShell ? <>
      <p className="xp-muted">
        Run this in Azure Cloud Shell (Bash). It runs the installer on the VMs in the plan through Azure Run Command, with your
        own sign-in: XamOps keeps read-only access to the subscription.
      </p>
      <SnippetBlock title="Azure Cloud Shell" text={c.cloudShell} />
    </> : (
      <p className="xp-muted" role="note">There is no Cloud Shell command yet: Azure's VM list does not show the VMs in the plan. Use the command below on each VM, or come back once the list is read.</p>
    )}
    {(c.notInCommand?.length ?? 0) > 0 && c.cloudShell && (
      <p className="xp-muted" role="note">
        Not in the Cloud Shell command: <span className="xp-mono">{c.notInCommand!.join(', ')}</span>. Azure's VM list does not
        show {c.notInCommand!.length === 1 ? 'it' : 'them'} yet, or the name cannot be used in the command. Run the command below on {c.notInCommand!.length === 1 ? 'that VM' : 'each of them'}.
      </p>
    )}
    <p className="xp-muted">On one VM, over SSH:</p>
    <SnippetBlock title="On one VM" text={c.onVm} />
    <p className="xp-muted">To add a VM later, save the plan and run the Cloud Shell command again. A VM that already runs the agent only checks in again.</p>
    <details>
      <summary>Remove the agent from a VM by hand</summary>
      <p className="xp-muted">Taking a VM out of the plan removes the agent within 30 minutes. To remove it at once, run this on the VM:</p>
      <SnippetBlock title="Uninstall" text={c.uninstall} />
    </details>
  </Card>
);

/**
 * Setup for an Azure connection: tick the Linux VMs XamPulse watches, save the plan, then run the install command from
 * Azure Cloud Shell. The list is the subscription's VMs as XamOps last read them; the server reads it in the background,
 * so this polls.
 */
export const AzureSetup: React.FC<{ account: XpAccountRef; admin: boolean; onDisconnect: () => void }> = ({ account, admin, onDisconnect }) => {
  const q = useAzureSetup(account.cloudAccountId);
  const client = useQueryClient();
  const [draft, setDraft] = useState<Set<string> | null>(null);
  const save = useMutation({
    mutationFn: (vmIds: string[]) => xampulseSetupApi.azurePlan(account.cloudAccountId, vmIds),
    onSuccess: (s) => {
      setDraft(null);
      client.setQueryData(['xp', isXpDemo() ? 'demo' : 'live', 'azure-setup', account.cloudAccountId], s);
      void client.invalidateQueries({ queryKey: ['xp'] });
    },
  });
  const s = q.data;
  const saved = useMemo(() => (s ? planOf(s, null) : []), [s]);
  const chosen = useMemo(() => (s ? planOf(s, draft) : []), [s, draft]);
  if (q.isLoading) return <SkeletonBlock height={300} />;
  if (q.error || !s) return <ErrorState error={q.error} onRetry={() => { void q.refetch(); }} />;

  const changed = chosen.length !== saved.length || chosen.some((id) => !saved.includes(id));
  const toggle = (vm: XpAzureVm, on: boolean) => {
    const next = new Set(chosen);
    if (on) next.add(vm.vmId); else next.delete(vm.vmId);
    setDraft(next);
  };
  const disconnected = s.state === 'DISCONNECTED';
  const reporting = s.vms.filter((v) => v.planned && v.agent.status === 'ACTIVE').length;
  const planned = s.vms.filter((v) => v.planned).length;
  const health = s.state === 'CONNECTED' ? 'OK' : s.state === 'DEGRADED' ? 'WARN' : 'NO_DATA';

  return (
    <>
      <Card title="Azure subscription" id="xp-azure-sub">
        <div className="xp-row" style={{ gap: 10, flexWrap: 'wrap' }}>
          <StatusPill health={health} label={s.state.replaceAll('_', ' ').toLowerCase()} />
          <span className="xp-mono">{s.subscriptionId}</span>
          <span className="xp-spacer" />
          <span className="xp-status-line">{s.listedAt ? `VM list read ${formatAgo(s.listedAt)}` : 'VM list not read yet'}</span>
        </div>
        <p className="xp-muted" style={{ marginBottom: 0 }}>
          {planned === 0 ? 'No VMs are in the plan yet. Tick the Linux VMs XamPulse should watch, then save.'
            : `${planned} VM${planned === 1 ? '' : 's'} in the plan · ${reporting} reporting.`}
        </p>
        {disconnected && <p className="xp-muted">This subscription is disconnected. Save a plan to connect it again.</p>}
      </Card>
      <ListNotes s={s} />
      <Card title="VMs" id="xp-azure-vms" actions={admin && (
        <button type="button" className="xp-btn xp-btn--primary" disabled={!changed || chosen.length === 0 || save.isPending}
          title={chosen.length === 0 ? 'Tick at least one VM. To stop watching every VM, disconnect instead.' : undefined}
          onClick={() => save.mutate(chosen)}>{save.isPending ? 'Saving' : 'Save plan'}</button>
      )}>
        {s.vms.length === 0 ? <p className="xp-muted" style={{ margin: 0 }}>{s.listedAt ? 'Azure lists no VMs in this subscription.' : 'No VMs yet.'}</p> : (
          <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">VMs in this subscription</caption>
            <thead><tr><th scope="col"><span className="xp-sr">Watch</span></th><th scope="col">VM</th><th scope="col">OS</th><th scope="col">Power</th><th scope="col">Agent</th><th scope="col">Azure portal</th></tr></thead>
            <tbody>{s.vms.map((vm) => <VmRow key={vm.vmId} vm={vm} checked={chosen.includes(vm.vmId)} admin={admin} onToggle={(on) => toggle(vm, on)} />)}</tbody>
          </table></div>
        )}
        {changed && <p className="xp-muted" role="status">{chosen.length} VM{chosen.length === 1 ? '' : 's'} ticked. Save the plan to keep the change.</p>}
        {save.error && <p className="xp-err" role="alert">{friendlyError(save.error)}</p>}
        {!admin && <p className="xp-muted">Only administrators can change which VMs XamPulse watches.</p>}
      </Card>
      {s.commands && <Commands c={s.commands} release={s.agentRelease} />}
      {!s.commands && !s.agentRelease && (
        <p className="xp-muted" role="note">This XamOps server has no agent release for Azure VMs yet. You can save a plan now; nothing installs until a release is named.</p>
      )}
      {!disconnected && planned > 0 && (
        <div className="xp-row">
          <button type="button" className="xp-btn xp-btn--danger" disabled={!admin} onClick={onDisconnect} title={admin ? undefined : 'Only administrators can disconnect'}>Disconnect</button>
        </div>
      )}
    </>
  );
};
