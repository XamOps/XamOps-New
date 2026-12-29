import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import {
  kytteAdmin, KytteAdminError, PLAN_LABEL, PLAN_LIMITS,
  type CreatedKey, type CustomerDetail, type CustomerPlan, type CustomerStatus, type KytteCustomer, type Overview,
} from '../../api/kytteAdminApi';

/**
 * BillOps admin > AIOps Admin > Customers. Onboards Kytte Agent Observability customers from XamOps:
 * the customer record, its Kytte group, its agent keys and the SDK setup its developers follow.
 *
 * Issuing and revoking an agent key writes to Kytte (through the server, with Xammer's Kytte key, which
 * never reaches the browser). Both ask for confirmation first. Group steps that Kytte has no API for yet
 * are shown as waiting on Kytte, with the endpoint they need.
 */

const STATUS_STYLE: Record<CustomerStatus, { label: string; cls: string }> = {
  ACTIVE: { label: 'Active', cls: 'bg-emerald-50 text-emerald-700 border-emerald-200' },
  TRIAL: { label: 'Trial', cls: 'bg-blue-50 text-blue-700 border-blue-200' },
  SUSPENDED: { label: 'Suspended', cls: 'bg-red-50 text-red-700 border-red-200' },
};

const ERROR_TEXT: Record<string, string> = {
  kytte_not_configured: 'The Kytte API key is not set on the server, so keys cannot be read or issued.',
  kytte_unreachable: 'Kytte did not answer. Key status may be out of date.',
};
const kytteErrorText = (code: string | null) =>
  !code ? null : ERROR_TEXT[code] ?? `Kytte answered with an error (${code.replace('kytte_upstream_', 'HTTP ')}). Key status may be out of date.`;

const when = (iso: string | null) => {
  if (!iso) return 'never';
  const t = Date.parse(iso);
  if (Number.isNaN(t)) return '—';
  const mins = Math.round((Date.now() - t) / 60000);
  if (mins < 1) return 'just now';
  if (mins < 60) return `${mins}m ago`;
  const h = Math.round(mins / 60);
  if (h < 48) return `${h}h ago`;
  return `${Math.round(h / 24)}d ago`;
};

const errMsg = (e: unknown) => (e instanceof Error ? e.message : 'Something went wrong.');

const btn = 'inline-flex items-center gap-1 px-3 py-1.5 text-xs font-medium rounded-md disabled:opacity-40 disabled:cursor-not-allowed';
const btnPrimary = `${btn} bg-[rgba(0,0,0,0.88)] text-white hover:bg-black`;
const btnSecondary = `${btn} border border-[rgba(0,0,0,0.12)] text-[rgba(0,0,0,0.8)] hover:bg-[rgba(0,0,0,0.03)]`;
const btnDanger = `${btn} border border-red-200 text-red-700 hover:bg-red-50`;
const input = 'px-2 py-1.5 text-xs text-[rgba(0,0,0,0.88)] border border-[rgba(0,0,0,0.12)] rounded-md bg-white';
const fieldLabel = 'flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.55)]';

const Kpi: React.FC<{ label: string; value: React.ReactNode; hint?: string }> = ({ label, value, hint }) => (
  <div className="p-4 min-w-0">
    <p className="text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.5)] font-medium">{label}</p>
    <p className="mt-1 text-2xl font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">{value}</p>
    {hint && <p className="mt-0.5 text-[11px] text-[rgba(0,0,0,0.5)]">{hint}</p>}
  </div>
);

/** A step Kytte has no API for: says so, and names the endpoint XamOps is waiting on. */
const WaitingOnKytte: React.FC<{ endpoint?: string; children: React.ReactNode }> = ({ endpoint, children }) => (
  <div className="flex items-start gap-2 px-3 py-2 rounded-md border border-dashed border-[rgba(0,0,0,0.2)] bg-[rgba(0,0,0,0.02)] text-[11px] text-[rgba(0,0,0,0.65)]">
    <Icon icon="mdi:timer-sand" width={14} className="mt-px shrink-0" />
    <div>
      <p>{children}</p>
      {endpoint && <p className="mt-0.5 font-mono text-[10px] text-[rgba(0,0,0,0.5)]">Waiting on Kytte: {endpoint}</p>}
    </div>
  </div>
);

interface ConfirmProps {
  title: string;
  body: React.ReactNode;
  confirmLabel: string;
  danger?: boolean;
  busy?: boolean;
  onConfirm: () => void;
  onCancel: () => void;
}

const ConfirmDialog: React.FC<ConfirmProps> = ({ title, body, confirmLabel, danger, busy, onConfirm, onCancel }) => (
  <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/30" role="presentation">
    <div role="dialog" aria-modal="true" aria-labelledby="kytte-confirm-title" className="w-[420px] max-w-[92vw] bg-white rounded-xl shadow-xl border border-[rgba(0,0,0,0.12)]">
      <div className="px-5 pt-4 pb-3">
        <h4 id="kytte-confirm-title" className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">{title}</h4>
        <div className="mt-2 text-xs text-[rgba(0,0,0,0.7)] space-y-2">{body}</div>
      </div>
      <div className="px-5 py-3 border-t border-[rgba(0,0,0,0.08)] flex justify-end gap-2">
        <button className={btnSecondary} onClick={onCancel} disabled={busy}>Cancel</button>
        <button className={danger ? `${btn} bg-red-600 text-white hover:bg-red-700` : btnPrimary} onClick={onConfirm} disabled={busy}>
          {busy ? 'Working...' : confirmLabel}
        </button>
      </div>
    </div>
  </div>
);

const CopyBlock: React.FC<{ label: string; text: string }> = ({ label, text }) => {
  const [copied, setCopied] = useState(false);
  return (
    <div>
      <div className="flex items-center justify-between mb-1">
        <p className="text-[11px] text-[rgba(0,0,0,0.55)]">{label}</p>
        <button
          className="text-[11px] text-[rgba(0,0,0,0.6)] hover:text-black inline-flex items-center gap-1"
          onClick={() => {
            void navigator.clipboard?.writeText(text).then(() => {
              setCopied(true);
              window.setTimeout(() => setCopied(false), 1500);
            });
          }}
        >
          <Icon icon={copied ? 'mdi:check' : 'mdi:content-copy'} width={12} />{copied ? 'Copied' : 'Copy'}
        </button>
      </div>
      <pre className="px-3 py-2 rounded-md bg-[rgba(0,0,0,0.04)] border border-[rgba(0,0,0,0.08)] text-[11px] font-mono text-[rgba(0,0,0,0.85)] whitespace-pre-wrap break-all">{text}</pre>
    </div>
  );
};

const STEPS: { key: keyof KytteCustomer['onboarding']; label: string; hint: string }[] = [
  { key: 'customer', label: 'Customer added', hint: 'Recorded in XamOps.' },
  { key: 'group', label: 'Kytte group linked', hint: "Keeps this customer's data apart from everyone else's." },
  { key: 'key', label: 'Agent key issued', hint: 'One key per agent, so each can be revoked on its own.' },
  { key: 'sending', label: 'Agent sending data', hint: 'Kytte has seen the key in use.' },
];

const OnboardingDots: React.FC<{ steps: KytteCustomer['onboarding'] }> = ({ steps }) => {
  const done = STEPS.filter(s => steps[s.key]).length;
  return (
    <span className="inline-flex items-center gap-1.5" title={STEPS.map(s => `${steps[s.key] ? 'Done' : 'To do'}: ${s.label}`).join('\n')}>
      {STEPS.map(s => (
        <span key={s.key} className={`w-1.5 h-1.5 rounded-full ${steps[s.key] ? 'bg-emerald-500' : 'bg-[rgba(0,0,0,0.15)]'}`} />
      ))}
      <span className="text-[rgba(0,0,0,0.55)]">{done} of {STEPS.length}</span>
    </span>
  );
};

type Tab = 'onboarding' | 'keys' | 'group' | 'sdk' | 'settings';
const TABS: { id: Tab; label: string }[] = [
  { id: 'onboarding', label: 'Onboarding' },
  { id: 'keys', label: 'Agent keys' },
  { id: 'group', label: 'Kytte group' },
  { id: 'sdk', label: 'SDK setup' },
  { id: 'settings', label: 'Settings' },
];

interface DetailProps {
  customerId: number;
  overview: Overview;
  onClose: () => void;
  onChanged: () => void;
  onNotice: (message: string) => void;
}

const CustomerPanel: React.FC<DetailProps> = ({ customerId, overview, onClose, onChanged, onNotice }) => {
  const [detail, setDetail] = useState<CustomerDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [tab, setTab] = useState<Tab>('onboarding');
  const [busy, setBusy] = useState(false);
  const [actionError, setActionError] = useState<string | null>(null);

  const [keyName, setKeyName] = useState('');
  const [agentName, setAgentName] = useState('');
  const [confirmCreate, setConfirmCreate] = useState(false);
  const [created, setCreated] = useState<CreatedKey | null>(null);
  const [revokeId, setRevokeId] = useState<number | null>(null);
  const [linkKeyId, setLinkKeyId] = useState('');
  const [groupIdInput, setGroupIdInput] = useState('');
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [form, setForm] = useState<{ name: string; awsAccountId: string; contactEmail: string; plan: CustomerPlan; status: CustomerStatus; agentLimit: number } | null>(null);

  const load = useCallback(async () => {
    try {
      const d = await kytteAdmin.customer(customerId);
      setDetail(d);
      setError(null);
      setForm({
        name: d.name, awsAccountId: d.awsAccountId ?? '', contactEmail: d.contactEmail ?? '',
        plan: d.plan, status: d.status, agentLimit: d.agentLimit,
      });
      setGroupIdInput(d.kytteGroupId ?? '');
    } catch (e) {
      setError(errMsg(e));
    }
  }, [customerId]);

  useEffect(() => {
    setDetail(null);
    setCreated(null);
    setTab('onboarding');
    void load();
  }, [load]);

  const run = async (fn: () => Promise<unknown>, notice?: string) => {
    setBusy(true);
    setActionError(null);
    try {
      await fn();
      if (notice) onNotice(notice);
      await load();
      onChanged();
      return true;
    } catch (e) {
      const endpoint = e instanceof KytteAdminError && e.endpoint ? ` Waiting on Kytte: ${e.endpoint}.` : '';
      setActionError(errMsg(e) + endpoint);
      return false;
    } finally {
      setBusy(false);
    }
  };

  if (error) {
    return (
      <div className="p-4 border-t border-[rgba(0,0,0,0.08)] text-xs text-red-700" role="alert">
        Could not load this customer: {error}
      </div>
    );
  }
  if (!detail || !form) {
    return <div className="p-4 border-t border-[rgba(0,0,0,0.08)] text-xs text-[rgba(0,0,0,0.5)]">Loading customer...</div>;
  }

  const caps = detail.capabilities;
  const activeKeys = detail.keys.filter(k => !k.revokedAt);
  const atLimit = activeKeys.length >= detail.agentLimit;
  const keyNameOk = /^[A-Za-z0-9][A-Za-z0-9._-]{0,47}$/.test(keyName.trim());
  const agentNameOk = !agentName.trim() || /^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/.test(agentName.trim());
  const revoking = detail.keys.find(k => k.id === revokeId) ?? null;
  const nextStep = STEPS.find(s => !detail.onboarding[s.key]);

  return (
    <div className="border-t border-[rgba(0,0,0,0.08)] bg-[rgba(0,0,0,0.015)]" aria-label={`${detail.name} onboarding`}>
      <div className="px-4 pt-3 flex items-start justify-between gap-3">
        <div>
          <p className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">{detail.name}</p>
          <p className="text-[11px] text-[rgba(0,0,0,0.5)]">
            {PLAN_LABEL[detail.plan]} plan · {STATUS_STYLE[detail.status].label}
            {detail.awsAccountId && <> · AWS <span className="font-mono">{detail.awsAccountId}</span></>}
            {detail.contactEmail && <> · {detail.contactEmail}</>}
          </p>
        </div>
        <button onClick={onClose} aria-label="Close customer" className="text-[rgba(0,0,0,0.5)] hover:text-black">
          <Icon icon="mdi:close" width={16} />
        </button>
      </div>

      <div className="px-4 mt-2 flex gap-4 border-b border-[rgba(0,0,0,0.08)]" role="tablist">
        {TABS.map(t => (
          <button key={t.id} role="tab" aria-selected={tab === t.id} onClick={() => setTab(t.id)}
            className={`pb-2 text-xs ${tab === t.id ? 'font-semibold text-[rgba(0,0,0,0.88)] border-b-2 border-[rgba(0,0,0,0.88)]' : 'text-[rgba(0,0,0,0.55)] hover:text-black'}`}>
            {t.label}{t.id === 'keys' ? ` (${activeKeys.length})` : ''}
          </button>
        ))}
      </div>

      <div className="p-4 space-y-3">
        {kytteErrorText(detail.kytteError) && (
          <p className="text-[11px] text-amber-800 bg-amber-50 border border-amber-200 rounded-md px-3 py-2">{kytteErrorText(detail.kytteError)}</p>
        )}
        {actionError && <p role="alert" className="text-[11px] text-red-700 bg-red-50 border border-red-200 rounded-md px-3 py-2">{actionError}</p>}

        {tab === 'onboarding' && (
          <div className="space-y-3">
            <ol className="space-y-2">
              {STEPS.map((s, i) => {
                const done = detail.onboarding[s.key];
                return (
                  <li key={s.key} className="flex items-start gap-3">
                    <span className={`mt-0.5 w-5 h-5 shrink-0 rounded-full flex items-center justify-center text-[10px] font-semibold ${done ? 'bg-emerald-500 text-white' : 'bg-[rgba(0,0,0,0.08)] text-[rgba(0,0,0,0.6)]'}`}>
                      {done ? <Icon icon="mdi:check" width={12} /> : i + 1}
                    </span>
                    <div>
                      <p className={`text-xs ${done ? 'text-[rgba(0,0,0,0.88)]' : 'font-medium text-[rgba(0,0,0,0.88)]'}`}>{s.label}</p>
                      <p className="text-[11px] text-[rgba(0,0,0,0.5)]">{s.hint}</p>
                    </div>
                  </li>
                );
              })}
            </ol>
            {nextStep ? (
              <div className="flex items-center gap-3">
                <p className="text-xs text-[rgba(0,0,0,0.7)]">Next: {nextStep.label.toLowerCase()}.</p>
                {nextStep.key === 'group' && <button className={btnSecondary} onClick={() => setTab('group')}>Link Kytte group</button>}
                {nextStep.key === 'key' && <button className={btnSecondary} onClick={() => setTab('keys')}>Issue agent key</button>}
                {nextStep.key === 'sending' && <button className={btnSecondary} onClick={() => setTab('sdk')}>Open SDK setup</button>}
              </div>
            ) : (
              <p className="text-xs text-emerald-700">Onboarded. This customer's agent is sending data to Kytte.</p>
            )}
          </div>
        )}

        {tab === 'keys' && (
          <div className="space-y-4">
            {created && (
              <div className="rounded-lg border border-emerald-200 bg-emerald-50/60 p-3 space-y-3" aria-label="New agent key">
                <div className="flex items-start justify-between gap-3">
                  <div>
                    <p className="text-xs font-semibold text-[rgba(0,0,0,0.88)]">Key {created.key.name} is ready</p>
                    <p className="text-[11px] text-[rgba(0,0,0,0.65)]">
                      Copy it now and send it to the customer's developer securely. Kytte keeps only a hash, so this is the only time it can be shown.
                    </p>
                  </div>
                  <button className={btnSecondary} onClick={() => setCreated(null)}>I've copied it</button>
                </div>
                <CopyBlock label="Agent key" text={created.secret} />
                <CopyBlock label="Environment for the agent" text={created.setup.env} />
                {!created.groupAssigned && (
                  <WaitingOnKytte endpoint={caps.waitingOn.assignKeyToGroup}>
                    The key is not in a Kytte group yet. Put it in this customer's group in Kytte (Settings, Integrations, Agent keys) so only this customer sees its runs.
                  </WaitingOnKytte>
                )}
              </div>
            )}

            <div className="flex flex-wrap items-end gap-3">
              <label className={fieldLabel}>Key name
                <input value={keyName} onChange={e => setKeyName(e.target.value)} placeholder="support-agent" maxLength={48} className={`${input} w-48`} />
              </label>
              <label className={fieldLabel}>Agent name (optional)
                <input value={agentName} onChange={e => setAgentName(e.target.value)} placeholder="same as key name" maxLength={80} className={`${input} w-48`} />
              </label>
              <button className={btnPrimary} disabled={!keyNameOk || !agentNameOk || atLimit || busy || detail.status === 'SUSPENDED' || !overview.kytteConfigured}
                onClick={() => setConfirmCreate(true)}>
                <Icon icon="mdi:key-plus" width={14} /> Issue key
              </button>
              <span className="text-[11px] text-[rgba(0,0,0,0.5)]">{activeKeys.length} of {detail.agentLimit} keys used</span>
            </div>
            {keyName && !keyNameOk && <p className="text-[11px] text-red-600">Use letters, digits, dots, dashes or underscores (up to 48).</p>}
            {atLimit && <p className="text-[11px] text-amber-700">This customer is at its key limit. Raise it in Settings, or revoke a key.</p>}
            {detail.status === 'SUSPENDED' && <p className="text-[11px] text-amber-700">Suspended customers cannot get new keys.</p>}

            <table className="w-full text-xs">
              <thead>
                <tr className="text-left text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.5)] border-b border-[rgba(0,0,0,0.08)]">
                  <th className="py-2 font-medium">Key</th>
                  <th className="py-2 font-medium">Agent name</th>
                  <th className="py-2 font-medium">Created</th>
                  <th className="py-2 font-medium">Last used</th>
                  <th className="py-2 font-medium text-right">Action</th>
                </tr>
              </thead>
              <tbody>
                {detail.keys.length === 0 && (
                  <tr><td colSpan={5} className="py-6 text-center text-[rgba(0,0,0,0.5)]">No keys yet. Issue one per agent.</td></tr>
                )}
                {detail.keys.map(k => (
                  <tr key={k.id} className={`border-b border-[rgba(0,0,0,0.05)] ${k.revokedAt ? 'text-[rgba(0,0,0,0.4)]' : ''}`}>
                    <td className="py-2">
                      <p className="font-medium">{k.name}</p>
                      <p className="font-mono text-[10px] text-[rgba(0,0,0,0.5)]">{k.prefix ? `${k.prefix}…` : '—'}</p>
                    </td>
                    <td className="py-2 font-mono">{k.agentName}</td>
                    <td className="py-2">{when(k.createdAt)}</td>
                    <td className="py-2">
                      {k.revokedAt ? `Revoked ${when(k.revokedAt)}` : k.inKytte === false
                        ? <span className="text-amber-700" title="This key is no longer in Kytte's list. It may have been revoked in Kytte.">Not found in Kytte</span>
                        : when(k.lastUsedAt)}
                    </td>
                    <td className="py-2 text-right">
                      {!k.revokedAt && <button className={btnDanger} onClick={() => setRevokeId(k.id)} disabled={busy}>Revoke</button>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>

            {overview.unlinkedKeys.length > 0 && (
              <div className="pt-2 border-t border-[rgba(0,0,0,0.06)]">
                <p className="text-xs font-medium text-[rgba(0,0,0,0.8)]">Add a key made in Kytte</p>
                <p className="text-[11px] text-[rgba(0,0,0,0.5)] mb-2">Kytte has keys no customer here holds. Record one as this customer's; nothing changes in Kytte.</p>
                <div className="flex items-end gap-3">
                  <label className={fieldLabel}>Kytte key
                    <select value={linkKeyId} onChange={e => setLinkKeyId(e.target.value)} className={`${input} w-64`}>
                      <option value="">Choose a key</option>
                      {overview.unlinkedKeys.map(k => (
                        <option key={k.kytteKeyId} value={k.kytteKeyId}>{k.name ?? 'unnamed'} ({k.prefix ?? '—'}…), used {when(k.lastUsedAt)}</option>
                      ))}
                    </select>
                  </label>
                  <button className={btnSecondary} disabled={!linkKeyId || busy}
                    onClick={() => void run(() => kytteAdmin.linkKey(detail.id, linkKeyId, ''), 'Key added to this customer').then(ok => ok && setLinkKeyId(''))}>
                    Add to customer
                  </button>
                </div>
              </div>
            )}
          </div>
        )}

        {tab === 'group' && (
          <div className="space-y-3">
            <p className="text-xs text-[rgba(0,0,0,0.7)]">
              In Kytte, each customer is a group. The group's agent keys send the customer's runs, and its members see only that data.
            </p>
            <dl className="grid grid-cols-[140px_1fr] gap-y-2 text-xs">
              <dt className="text-[rgba(0,0,0,0.5)]">Group</dt>
              <dd>{detail.kytteGroupId
                ? <span className="inline-flex items-center gap-1 text-emerald-700"><Icon icon="mdi:check-circle" width={13} /> Linked <span className="font-mono text-[rgba(0,0,0,0.6)]">{detail.kytteGroupId}</span></span>
                : <span className="text-[rgba(0,0,0,0.6)]">Not linked</span>}</dd>
            </dl>

            {!detail.kytteGroupId && (
              caps.createGroup
                ? <button className={btnPrimary} disabled={busy} onClick={() => void run(() => kytteAdmin.createGroup(detail.id), 'Kytte group created')}>Create group in Kytte</button>
                : (
                  <WaitingOnKytte endpoint={caps.waitingOn.createGroup}>
                    XamOps cannot create the group yet. Create it in Kytte (Settings, Auth, Groups, Add group) with data access set to "Only its agent keys' data", then paste its id below.
                  </WaitingOnKytte>
                )
            )}

            <div className="flex items-end gap-3">
              <label className={fieldLabel}>Kytte group id
                <input value={groupIdInput} onChange={e => setGroupIdInput(e.target.value)} placeholder="ed6cbb98-..." className={`${input} w-80 font-mono`} />
              </label>
              <button className={btnSecondary} disabled={busy || groupIdInput.trim() === (detail.kytteGroupId ?? '') || (!!groupIdInput.trim() && !/^[A-Za-z0-9-]{1,80}$/.test(groupIdInput.trim()))}
                onClick={() => void run(() => kytteAdmin.setGroupId(detail.id, groupIdInput.trim()), groupIdInput.trim() ? 'Kytte group linked' : 'Kytte group unlinked')}>
                {groupIdInput.trim() ? 'Save group id' : 'Unlink group'}
              </button>
            </div>
            <p className="text-[11px] text-[rgba(0,0,0,0.45)]">Saving the id only records it in XamOps. Nothing is changed in Kytte.</p>

            <div className="pt-2 border-t border-[rgba(0,0,0,0.06)] space-y-2">
              <p className="text-xs font-medium text-[rgba(0,0,0,0.8)]">Customer sign-in to Kytte</p>
              {caps.inviteMember
                ? <p className="text-[11px] text-[rgba(0,0,0,0.6)]">Invite the customer's users from here.</p>
                : (
                  <WaitingOnKytte endpoint={caps.waitingOn.inviteMember}>
                    Adding the customer's users to their group is done in Kytte for now (Settings, Auth, Users, Add user, then add them to the group as Viewer).
                  </WaitingOnKytte>
                )}
            </div>
          </div>
        )}

        {tab === 'sdk' && (
          <div className="space-y-3">
            <p className="text-xs text-[rgba(0,0,0,0.7)]">
              Send these to the customer's developer. Each agent uses its own key from the Agent keys tab; the key itself is shown only when it is issued.
            </p>
            <dl className="grid grid-cols-[140px_1fr] gap-y-2 text-xs">
              <dt className="text-[rgba(0,0,0,0.5)]">Ingest URL</dt><dd className="font-mono">{detail.setup.ingestUrl}</dd>
              <dt className="text-[rgba(0,0,0,0.5)]">Agent name</dt><dd className="font-mono">{detail.setup.agentName}</dd>
            </dl>
            <CopyBlock label="1. Install the SDK" text={detail.setup.install} />
            <CopyBlock label="2. Set the environment" text={detail.setup.env} />
            <CopyBlock label="3. Connect the agent (Python)" text={detail.setup.python} />
            <WaitingOnKytte endpoint="a per-customer ingest URL or onboarding link">
              Every customer uses the same ingest URL; their key is what keeps their data apart. A per-customer setup link would need Kytte to offer one.
            </WaitingOnKytte>
          </div>
        )}

        {tab === 'settings' && (
          <div className="space-y-3">
            <div className="flex flex-wrap items-end gap-4">
              <label className={fieldLabel}>Name
                <input value={form.name} onChange={e => setForm({ ...form, name: e.target.value })} maxLength={120} className={`${input} w-56`} />
              </label>
              <label className={fieldLabel}>AWS account id
                <input value={form.awsAccountId} inputMode="numeric" onChange={e => setForm({ ...form, awsAccountId: e.target.value })} className={`${input} w-36 font-mono`} />
              </label>
              <label className={fieldLabel}>Contact email
                <input value={form.contactEmail} onChange={e => setForm({ ...form, contactEmail: e.target.value })} className={`${input} w-56`} />
              </label>
              <label className={fieldLabel}>Plan
                <select value={form.plan} onChange={e => {
                  const plan = e.target.value as CustomerPlan;
                  setForm({ ...form, plan, agentLimit: PLAN_LIMITS[plan] });
                }} className={input}>
                  {(Object.keys(PLAN_LIMITS) as CustomerPlan[]).map(p => <option key={p} value={p}>{PLAN_LABEL[p]}</option>)}
                </select>
              </label>
              <label className={fieldLabel}>Agent key limit
                <input type="number" min={1} max={500} value={form.agentLimit}
                  onChange={e => setForm({ ...form, agentLimit: Math.max(1, Math.min(500, Number(e.target.value) || 1)) })} className={`${input} w-24`} />
              </label>
              <label className={fieldLabel}>Status
                <select value={form.status} onChange={e => setForm({ ...form, status: e.target.value as CustomerStatus })} className={input}>
                  <option value="TRIAL">Trial</option>
                  <option value="ACTIVE">Active</option>
                  <option value="SUSPENDED">Suspended</option>
                </select>
              </label>
              <button className={btnPrimary} disabled={busy}
                onClick={() => void run(() => kytteAdmin.update(detail.id, {
                  name: form.name, awsAccountId: form.awsAccountId, contactEmail: form.contactEmail,
                  plan: form.plan, status: form.status, agentLimit: form.agentLimit,
                }), 'Customer saved')}>
                Save
              </button>
            </div>
            <p className="text-[11px] text-[rgba(0,0,0,0.45)]">
              These are XamOps records. Suspending stops new keys here but does not switch existing keys off; revoke them in Agent keys to stop data.
            </p>
            <div className="pt-3 border-t border-[rgba(0,0,0,0.06)] flex items-center gap-3">
              <button className={btnDanger} disabled={busy || activeKeys.length > 0} onClick={() => setConfirmDelete(true)}>Remove customer</button>
              {activeKeys.length > 0 && <span className="text-[11px] text-[rgba(0,0,0,0.5)]">Revoke its {activeKeys.length} active key{activeKeys.length === 1 ? '' : 's'} first.</span>}
            </div>
          </div>
        )}
      </div>

      {confirmCreate && (
        <ConfirmDialog
          title={`Issue an agent key for ${detail.name}?`}
          confirmLabel="Issue key"
          busy={busy}
          body={<>
            <p>This creates a live key in Kytte named <span className="font-mono">{keyName.trim()}</span>. Any agent holding it can send runs to Xammer's Kytte.</p>
            <p>The key is shown once, right after this. You can revoke it at any time.</p>
          </>}
          onCancel={() => setConfirmCreate(false)}
          onConfirm={() => {
            setBusy(true);
            setActionError(null);
            kytteAdmin.createKey(detail.id, keyName.trim(), agentName.trim())
              .then(async res => {
                setCreated(res);
                setKeyName('');
                setAgentName('');
                onNotice(`Key ${res.key.name} issued`);
                await load();
                onChanged();
              })
              .catch(e => setActionError(errMsg(e)))
              .finally(() => {
                setBusy(false);
                setConfirmCreate(false);
              });
          }}
        />
      )}

      {revoking && (
        <ConfirmDialog
          title={`Revoke key ${revoking.name}?`}
          confirmLabel="Revoke key"
          danger
          busy={busy}
          body={<>
            <p>Kytte stops accepting this key within 30 seconds. The agent <span className="font-mono">{revoking.agentName}</span> stops sending data until it gets a new key.</p>
            <p>This cannot be undone.</p>
          </>}
          onCancel={() => setRevokeId(null)}
          onConfirm={() => void run(() => kytteAdmin.revokeKey(detail.id, revoking.id), `Key ${revoking.name} revoked`).then(() => setRevokeId(null))}
        />
      )}

      {confirmDelete && (
        <ConfirmDialog
          title={`Remove ${detail.name}?`}
          confirmLabel="Remove customer"
          danger
          busy={busy}
          body={<p>This removes the customer and its key history from XamOps. Nothing is changed in Kytte.</p>}
          onCancel={() => setConfirmDelete(false)}
          onConfirm={() => {
            setBusy(true);
            kytteAdmin.remove(detail.id)
              .then(() => {
                onNotice(`${detail.name} removed`);
                onChanged();
                onClose();
              })
              .catch(e => setActionError(errMsg(e)))
              .finally(() => {
                setBusy(false);
                setConfirmDelete(false);
              });
          }}
        />
      )}
    </div>
  );
};

interface Props {
  /** Shows a short confirmation; the page owns the toast. */
  onNotice: (message: string) => void;
}

const EMPTY_FORM = { name: '', awsAccountId: '', contactEmail: '', plan: 'STARTER' as CustomerPlan };

const KytteCustomersAdmin: React.FC<Props> = ({ onNotice }) => {
  const [overview, setOverview] = useState<Overview | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [query, setQuery] = useState('');
  const [statusFilter, setStatusFilter] = useState<'all' | CustomerStatus>('all');
  const [selectedId, setSelectedId] = useState<number | null>(null);
  const [adding, setAdding] = useState(false);
  const [form, setForm] = useState(EMPTY_FORM);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);

  const load = useCallback(async () => {
    try {
      setOverview(await kytteAdmin.overview());
      setLoadError(null);
    } catch (e) {
      setLoadError(errMsg(e));
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const customers = useMemo(() => overview?.customers ?? [], [overview]);
  const rows = useMemo(() => {
    const q = query.trim().toLowerCase();
    return customers
      .filter(c => statusFilter === 'all' || c.status === statusFilter)
      .filter(c => !q || c.name.toLowerCase().includes(q) || (c.awsAccountId ?? '').includes(q) || (c.contactEmail ?? '').toLowerCase().includes(q));
  }, [customers, query, statusFilter]);

  const formError = (() => {
    if (!form.name.trim()) return 'Enter a customer name.';
    if (form.awsAccountId.trim() && !/^\d{12}$/.test(form.awsAccountId.trim())) return 'AWS account id must be 12 digits.';
    if (customers.some(c => c.name.toLowerCase() === form.name.trim().toLowerCase())) return 'A customer with that name already exists.';
    return null;
  })();

  const addCustomer = async () => {
    if (formError) return;
    setSaving(true);
    setSaveError(null);
    try {
      const c = await kytteAdmin.create({
        name: form.name.trim(), awsAccountId: form.awsAccountId.trim(), contactEmail: form.contactEmail.trim(), plan: form.plan,
      });
      onNotice(`${c.name} added as a trial customer`);
      setForm(EMPTY_FORM);
      setAdding(false);
      await load();
      setSelectedId(c.id);
    } catch (e) {
      setSaveError(errMsg(e));
    } finally {
      setSaving(false);
    }
  };

  const totals = {
    sending: customers.filter(c => c.onboarding.sending).length,
    keys: customers.reduce((a, c) => a + c.activeKeys, 0),
  };

  return (
    <section className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl" aria-labelledby="kytte-customers-title">
      <header className="px-4 py-3 border-b border-[rgba(0,0,0,0.08)] flex items-center justify-between gap-3">
        <div>
          <h3 id="kytte-customers-title" className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">Customers</h3>
          <p className="text-[11px] text-[rgba(0,0,0,0.5)]">Onboard Agent Observability customers: add them, link their Kytte group, issue agent keys and send the SDK setup.</p>
        </div>
        <button onClick={() => { setAdding(a => !a); setSaveError(null); }} className={btnPrimary}>
          <Icon icon={adding ? 'mdi:close' : 'mdi:plus'} width={14} /> {adding ? 'Cancel' : 'Add customer'}
        </button>
      </header>

      {loadError && (
        <div role="alert" className="px-4 py-3 text-xs text-red-700 border-b border-[rgba(0,0,0,0.08)] flex items-center gap-3">
          Could not load customers: {loadError}
          <button className={btnSecondary} onClick={() => void load()}>Try again</button>
        </div>
      )}
      {overview && kytteErrorText(overview.kytteError) && (
        <p className="px-4 py-2 text-[11px] text-amber-800 bg-amber-50 border-b border-amber-200">{kytteErrorText(overview.kytteError)}</p>
      )}

      <div className="grid grid-cols-2 lg:grid-cols-4 divide-x divide-[rgba(0,0,0,0.08)] border-b border-[rgba(0,0,0,0.08)]">
        <Kpi label="Customers" value={overview ? customers.length : '—'} />
        <Kpi label="Sending data" value={overview ? totals.sending : '—'} hint="Kytte has seen one of their keys in use" />
        <Kpi label="Active agent keys" value={overview ? totals.keys : '—'} />
        <Kpi label="Kytte keys with no customer" value={overview ? overview.unlinkedKeys.length : '—'} hint="Made in Kytte; add them to a customer" />
      </div>

      {adding && (
        <div className="p-4 border-b border-[rgba(0,0,0,0.08)] bg-[rgba(0,0,0,0.02)] space-y-2">
          <div className="flex flex-wrap items-end gap-3">
            <label className={fieldLabel}>Customer name
              <input value={form.name} onChange={e => setForm(f => ({ ...f, name: e.target.value }))} maxLength={120} className={`${input} w-56`} />
            </label>
            <label className={fieldLabel}>AWS account id (optional)
              <input value={form.awsAccountId} inputMode="numeric" onChange={e => setForm(f => ({ ...f, awsAccountId: e.target.value }))} className={`${input} w-40 font-mono`} />
            </label>
            <label className={fieldLabel}>Contact email (optional)
              <input value={form.contactEmail} onChange={e => setForm(f => ({ ...f, contactEmail: e.target.value }))} className={`${input} w-56`} />
            </label>
            <label className={fieldLabel}>Plan
              <select value={form.plan} onChange={e => setForm(f => ({ ...f, plan: e.target.value as CustomerPlan }))} className={input}>
                {(Object.keys(PLAN_LIMITS) as CustomerPlan[]).map(p => <option key={p} value={p}>{PLAN_LABEL[p]} ({PLAN_LIMITS[p]} agent keys)</option>)}
              </select>
            </label>
            <button onClick={() => void addCustomer()} disabled={!!formError || saving} className={btnPrimary}>{saving ? 'Saving...' : 'Save customer'}</button>
          </div>
          {formError && (form.name || form.awsAccountId) && <p role="alert" className="text-[11px] text-red-600">{formError}</p>}
          {saveError && <p role="alert" className="text-[11px] text-red-600">{saveError}</p>}
          <p className="text-[11px] text-[rgba(0,0,0,0.45)]">Saving adds the customer to XamOps only. Nothing is sent to Kytte until you issue a key.</p>
        </div>
      )}

      <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex flex-wrap items-center gap-3">
        <label className="relative flex-1 min-w-[220px]">
          <Icon icon="mdi:magnify" width={15} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-[rgba(0,0,0,0.4)]" />
          <input value={query} onChange={e => setQuery(e.target.value)} placeholder="Search customers, AWS account ids or emails..." aria-label="Search customers"
            className="w-full pl-8 pr-3 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md" />
        </label>
        <select aria-label="Customer status" value={statusFilter} onChange={e => setStatusFilter(e.target.value as 'all' | CustomerStatus)} className={input}>
          <option value="all">All statuses</option>
          <option value="ACTIVE">Active</option>
          <option value="TRIAL">Trial</option>
          <option value="SUSPENDED">Suspended</option>
        </select>
        <span className="text-xs text-[rgba(0,0,0,0.5)]">{rows.length} of {customers.length}</span>
      </div>

      <div className="overflow-x-auto">
        <table className="w-full text-xs">
          <thead>
            <tr className="text-left text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.5)] border-b border-[rgba(0,0,0,0.08)]">
              <th className="px-4 py-2 font-medium">Customer</th>
              <th className="px-4 py-2 font-medium">Plan</th>
              <th className="px-4 py-2 font-medium">Status</th>
              <th className="px-4 py-2 font-medium">Onboarding</th>
              <th className="px-4 py-2 font-medium">Kytte group</th>
              <th className="px-4 py-2 font-medium text-right">Agent keys</th>
              <th className="px-4 py-2 font-medium text-right">Last data</th>
            </tr>
          </thead>
          <tbody>
            {!overview && !loadError && (
              <tr><td colSpan={7} className="px-4 py-10 text-center text-[rgba(0,0,0,0.5)]">Loading customers...</td></tr>
            )}
            {overview && customers.length === 0 && (
              <tr><td colSpan={7} className="px-4 py-10 text-center text-[rgba(0,0,0,0.5)]">No customers yet. Add the first one to start onboarding.</td></tr>
            )}
            {overview && customers.length > 0 && rows.length === 0 && (
              <tr><td colSpan={7} className="px-4 py-10 text-center text-[rgba(0,0,0,0.5)]">No customers match.</td></tr>
            )}
            {rows.map(c => {
              const st = STATUS_STYLE[c.status];
              return (
                <tr key={c.id} onClick={() => setSelectedId(id => (id === c.id ? null : c.id))}
                  aria-selected={selectedId === c.id}
                  className={`border-b border-[rgba(0,0,0,0.05)] cursor-pointer ${selectedId === c.id ? 'bg-[rgba(0,0,0,0.04)]' : 'hover:bg-[rgba(0,0,0,0.02)]'}`}>
                  <td className="px-4 py-2.5">
                    <p className="font-medium text-[rgba(0,0,0,0.88)]">{c.name}</p>
                    <p className="text-[rgba(0,0,0,0.5)]">{c.awsAccountId ? <span className="font-mono">{c.awsAccountId}</span> : (c.contactEmail ?? '—')}</p>
                  </td>
                  <td className="px-4 py-2.5">{PLAN_LABEL[c.plan]}</td>
                  <td className="px-4 py-2.5">
                    <span className={`inline-flex items-center px-2 py-0.5 rounded-md border text-[11px] font-medium ${st.cls}`}>{st.label}</span>
                  </td>
                  <td className="px-4 py-2.5"><OnboardingDots steps={c.onboarding} /></td>
                  <td className="px-4 py-2.5">{c.groupState === 'LINKED' ? 'Linked' : <span className="text-[rgba(0,0,0,0.5)]">Not linked</span>}</td>
                  <td className={`px-4 py-2.5 text-right tabular-nums ${c.activeKeys >= c.agentLimit ? 'text-amber-700 font-medium' : ''}`}>{c.activeKeys} / {c.agentLimit}</td>
                  <td className="px-4 py-2.5 text-right text-[rgba(0,0,0,0.6)]">{when(c.lastUsedAt)}</td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {selectedId !== null && overview && (
        <CustomerPanel customerId={selectedId} overview={overview} onClose={() => setSelectedId(null)} onChanged={() => void load()} onNotice={onNotice} />
      )}
    </section>
  );
};

export default KytteCustomersAdmin;
