import React, { useMemo, useState } from 'react';
import { Icon } from '@iconify/react';

/**
 * BillOps admin > AIOps Admin > Tenants. MOCK: the rows below are static and every change only
 * updates local state, so the layout and flows can be reviewed before a backend exists. Nothing is
 * read from or written to the server, and no tenant gains or loses access through this screen.
 */

export type TenantPlan = 'Starter' | 'Growth' | 'Enterprise';
export type TenantStatus = 'active' | 'trial' | 'suspended';

export interface AIOpsTenant {
  id: string;
  name: string;
  awsAccountId: string;
  plan: TenantPlan;
  status: TenantStatus;
  observabilityEnabled: boolean;
  agents: number;
  agentLimit: number;
  traces30d: number;
  cost30d: number;
  retentionDays: number;
  lastActivity: string;
}

export const INITIAL_TENANTS: AIOpsTenant[] = [
  { id: 't1', name: 'Xammer (internal)', awsAccountId: '605134457560', plan: 'Enterprise', status: 'active', observabilityEnabled: true, agents: 1, agentLimit: 50, traces30d: 22, cost30d: 0.79, retentionDays: 90, lastActivity: '1w ago' },
  { id: 't2', name: 'Acme Retail', awsAccountId: '318204771930', plan: 'Growth', status: 'active', observabilityEnabled: true, agents: 6, agentLimit: 10, traces30d: 18420, cost30d: 412.55, retentionDays: 30, lastActivity: '2h ago' },
  { id: 't3', name: 'Northwind Logistics', awsAccountId: '742115630882', plan: 'Enterprise', status: 'active', observabilityEnabled: true, agents: 14, agentLimit: 50, traces30d: 96310, cost30d: 2189.4, retentionDays: 90, lastActivity: '12m ago' },
  { id: 't4', name: 'Globex Health', awsAccountId: '209981345067', plan: 'Starter', status: 'trial', observabilityEnabled: true, agents: 2, agentLimit: 3, traces30d: 1204, cost30d: 18.9, retentionDays: 7, lastActivity: '1d ago' },
  { id: 't5', name: 'Initech Finance', awsAccountId: '881236540012', plan: 'Growth', status: 'suspended', observabilityEnabled: false, agents: 4, agentLimit: 10, traces30d: 0, cost30d: 0, retentionDays: 30, lastActivity: '3w ago' },
];

const PLAN_LIMITS: Record<TenantPlan, number> = { Starter: 3, Growth: 10, Enterprise: 50 };

const STATUS_STYLE: Record<TenantStatus, { label: string; cls: string; icon: string }> = {
  active: { label: 'Active', cls: 'bg-emerald-50 text-emerald-700 border-emerald-200', icon: 'mdi:check-circle-outline' },
  trial: { label: 'Trial', cls: 'bg-blue-50 text-blue-700 border-blue-200', icon: 'mdi:timer-sand' },
  suspended: { label: 'Suspended', cls: 'bg-red-50 text-red-700 border-red-200', icon: 'mdi:pause-circle-outline' },
};

const money = (v: number) => `$${v.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;

const Switch: React.FC<{ on: boolean; onChange: () => void; label: string; disabled?: boolean }> = ({ on, onChange, label, disabled }) => (
  <button role="switch" aria-checked={on} aria-label={label} onClick={onChange} disabled={disabled}
    className={`relative w-9 h-5 rounded-full transition-colors disabled:opacity-40 ${on ? 'bg-emerald-500' : 'bg-[rgba(0,0,0,0.2)]'}`}>
    <span className={`absolute top-0.5 left-0.5 w-4 h-4 bg-white rounded-full transition-transform ${on ? 'translate-x-4' : ''}`} />
  </button>
);

const Kpi: React.FC<{ label: string; value: React.ReactNode; hint?: string }> = ({ label, value, hint }) => (
  <div className="p-4 min-w-0">
    <p className="text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.5)] font-medium">{label}</p>
    <p className="mt-1 text-2xl font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">{value}</p>
    {hint && <p className="mt-0.5 text-[11px] text-[rgba(0,0,0,0.5)]">{hint}</p>}
  </div>
);

interface Props {
  /** Shows a short confirmation; the page owns the toast. */
  onNotice: (message: string) => void;
}

const EMPTY_FORM = { name: '', awsAccountId: '', plan: 'Starter' as TenantPlan };

const AIOpsTenantsAdmin: React.FC<Props> = ({ onNotice }) => {
  const [tenants, setTenants] = useState<AIOpsTenant[]>(INITIAL_TENANTS);
  const [query, setQuery] = useState('');
  const [statusFilter, setStatusFilter] = useState<'all' | TenantStatus>('all');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [adding, setAdding] = useState(false);
  const [form, setForm] = useState(EMPTY_FORM);

  const update = (id: string, patch: Partial<AIOpsTenant>) =>
    setTenants(ts => ts.map(t => (t.id === id ? { ...t, ...patch } : t)));

  const rows = useMemo(() => {
    const q = query.trim().toLowerCase();
    return tenants
      .filter(t => statusFilter === 'all' || t.status === statusFilter)
      .filter(t => !q || t.name.toLowerCase().includes(q) || t.awsAccountId.includes(q));
  }, [tenants, query, statusFilter]);

  const totals = useMemo(() => ({
    enabled: tenants.filter(t => t.observabilityEnabled).length,
    agents: tenants.reduce((a, t) => a + t.agents, 0),
    traces: tenants.reduce((a, t) => a + t.traces30d, 0),
    cost: tenants.reduce((a, t) => a + t.cost30d, 0),
  }), [tenants]);

  const formError = (() => {
    if (!form.name.trim()) return 'Enter a tenant name.';
    if (!/^\d{12}$/.test(form.awsAccountId.trim())) return 'AWS account id must be 12 digits.';
    if (tenants.some(t => t.awsAccountId === form.awsAccountId.trim())) return 'That AWS account is already a tenant.';
    return null;
  })();

  const addTenant = () => {
    if (formError) return;
    const t: AIOpsTenant = {
      id: `t${Date.now()}`, name: form.name.trim(), awsAccountId: form.awsAccountId.trim(), plan: form.plan,
      status: 'trial', observabilityEnabled: true, agents: 0, agentLimit: PLAN_LIMITS[form.plan],
      traces30d: 0, cost30d: 0, retentionDays: 7, lastActivity: 'never',
    };
    setTenants(ts => [t, ...ts]);
    setForm(EMPTY_FORM);
    setAdding(false);
    onNotice(`Mock: ${t.name} added as a trial tenant`);
  };

  const selected = tenants.find(t => t.id === selectedId) ?? null;

  return (
    <section className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl" aria-labelledby="aiops-tenants-title">
      <header className="px-4 py-3 border-b border-[rgba(0,0,0,0.08)] flex items-center justify-between gap-3">
        <div>
          <h3 id="aiops-tenants-title" className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">Tenants</h3>
          <p className="text-[11px] text-[rgba(0,0,0,0.5)]">Which client accounts can use AIOps Agent Observability, and their limits.</p>
        </div>
        <button onClick={() => setAdding(a => !a)}
          className="inline-flex items-center gap-1 px-3 py-1.5 text-xs font-medium bg-[rgba(0,0,0,0.88)] text-white rounded-md hover:bg-black">
          <Icon icon={adding ? 'mdi:close' : 'mdi:plus'} width={14} /> {adding ? 'Cancel' : 'Add tenant'}
        </button>
      </header>

      <div className="grid grid-cols-2 lg:grid-cols-4 divide-x divide-[rgba(0,0,0,0.08)] border-b border-[rgba(0,0,0,0.08)]">
        <Kpi label="Tenants enabled" value={`${totals.enabled} of ${tenants.length}`} />
        <Kpi label="Agents monitored" value={totals.agents} />
        <Kpi label="Traces (30d)" value={totals.traces.toLocaleString()} />
        <Kpi label="Cost (30d)" value={money(totals.cost)} hint="model spend Kytte saw" />
      </div>

      {adding && (
        <div className="p-4 border-b border-[rgba(0,0,0,0.08)] bg-[rgba(0,0,0,0.02)] flex flex-wrap items-end gap-3">
          <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">Tenant name
            <input value={form.name} onChange={e => setForm(f => ({ ...f, name: e.target.value }))}
              className="w-56 px-2 py-1.5 text-xs text-[rgba(0,0,0,0.88)] border border-[rgba(0,0,0,0.12)] rounded-md" />
          </label>
          <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">AWS account id
            <input value={form.awsAccountId} inputMode="numeric" onChange={e => setForm(f => ({ ...f, awsAccountId: e.target.value }))}
              className="w-40 px-2 py-1.5 text-xs font-mono text-[rgba(0,0,0,0.88)] border border-[rgba(0,0,0,0.12)] rounded-md" />
          </label>
          <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">Plan
            <select value={form.plan} onChange={e => setForm(f => ({ ...f, plan: e.target.value as TenantPlan }))}
              className="px-2 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md bg-white">
              {(Object.keys(PLAN_LIMITS) as TenantPlan[]).map(p => <option key={p} value={p}>{p} ({PLAN_LIMITS[p]} agents)</option>)}
            </select>
          </label>
          <button onClick={addTenant} disabled={!!formError}
            className="px-3 py-1.5 text-xs font-medium bg-[rgba(0,0,0,0.88)] text-white rounded-md hover:bg-black disabled:opacity-40">Save tenant</button>
          {formError && (form.name || form.awsAccountId) && <p role="alert" className="text-[11px] text-red-600">{formError}</p>}
        </div>
      )}

      <div className="p-4 border-b border-[rgba(0,0,0,0.08)] flex flex-wrap items-center gap-3">
        <label className="relative flex-1 min-w-[220px]">
          <Icon icon="mdi:magnify" width={15} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-[rgba(0,0,0,0.4)]" />
          <input value={query} onChange={e => setQuery(e.target.value)} placeholder="Search tenants or AWS account ids..." aria-label="Search tenants"
            className="w-full pl-8 pr-3 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md" />
        </label>
        <select aria-label="Tenant status" value={statusFilter} onChange={e => setStatusFilter(e.target.value as 'all' | TenantStatus)}
          className="px-2 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md bg-white">
          <option value="all">All statuses</option>
          <option value="active">Active</option>
          <option value="trial">Trial</option>
          <option value="suspended">Suspended</option>
        </select>
        <span className="text-xs text-[rgba(0,0,0,0.5)]">{rows.length} of {tenants.length}</span>
      </div>

      <div className="overflow-x-auto">
        <table className="w-full text-xs">
          <thead>
            <tr className="text-left text-[10px] uppercase tracking-wider text-[rgba(0,0,0,0.5)] border-b border-[rgba(0,0,0,0.08)]">
              <th className="px-4 py-2 font-medium">Tenant</th>
              <th className="px-4 py-2 font-medium">Plan</th>
              <th className="px-4 py-2 font-medium">Status</th>
              <th className="px-4 py-2 font-medium text-right">Agents</th>
              <th className="px-4 py-2 font-medium text-right">Traces (30d)</th>
              <th className="px-4 py-2 font-medium text-right">Cost (30d)</th>
              <th className="px-4 py-2 font-medium text-right">Last activity</th>
              <th className="px-4 py-2 font-medium text-right">Observability</th>
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 && (
              <tr><td colSpan={8} className="px-4 py-10 text-center text-[rgba(0,0,0,0.5)]">No tenants match.</td></tr>
            )}
            {rows.map(t => {
              const st = STATUS_STYLE[t.status];
              const nearLimit = t.agents >= t.agentLimit;
              return (
                <tr key={t.id} onClick={() => setSelectedId(id => (id === t.id ? null : t.id))}
                  className={`border-b border-[rgba(0,0,0,0.05)] cursor-pointer ${selectedId === t.id ? 'bg-blue-50/60' : 'hover:bg-[rgba(0,0,0,0.02)]'}`}>
                  <td className="px-4 py-2.5">
                    <p className="font-medium text-[rgba(0,0,0,0.88)]">{t.name}</p>
                    <p className="font-mono text-[rgba(0,0,0,0.5)]">{t.awsAccountId}</p>
                  </td>
                  <td className="px-4 py-2.5">{t.plan}</td>
                  <td className="px-4 py-2.5">
                    <span className={`inline-flex items-center gap-1 px-2 py-0.5 rounded-md border text-[11px] font-medium ${st.cls}`}>
                      <Icon icon={st.icon} width={12} />{st.label}
                    </span>
                  </td>
                  <td className={`px-4 py-2.5 text-right tabular-nums ${nearLimit ? 'text-amber-700 font-medium' : ''}`}
                    title={nearLimit ? 'At the plan limit' : undefined}>{t.agents} / {t.agentLimit}</td>
                  <td className="px-4 py-2.5 text-right tabular-nums">{t.traces30d.toLocaleString()}</td>
                  <td className="px-4 py-2.5 text-right tabular-nums">{money(t.cost30d)}</td>
                  <td className="px-4 py-2.5 text-right text-[rgba(0,0,0,0.6)]">{t.lastActivity}</td>
                  <td className="px-4 py-2.5 text-right" onClick={e => e.stopPropagation()}>
                    <Switch on={t.observabilityEnabled} label={`Agent observability for ${t.name}`} disabled={t.status === 'suspended'}
                      onChange={() => {
                        update(t.id, { observabilityEnabled: !t.observabilityEnabled });
                        onNotice(`Mock: observability ${t.observabilityEnabled ? 'disabled' : 'enabled'} for ${t.name}`);
                      }} />
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {selected && (
        <div className="p-4 border-t border-[rgba(0,0,0,0.08)] bg-[rgba(0,0,0,0.02)]" aria-label={`${selected.name} settings`}>
          <div className="flex items-center justify-between mb-3">
            <p className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">{selected.name} <span className="font-mono font-normal text-xs text-[rgba(0,0,0,0.5)]">{selected.awsAccountId}</span></p>
            <button onClick={() => setSelectedId(null)} aria-label="Close tenant settings" className="text-[rgba(0,0,0,0.5)] hover:text-black">
              <Icon icon="mdi:close" width={16} />
            </button>
          </div>
          <div className="flex flex-wrap items-end gap-4">
            <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">Plan
              <select value={selected.plan} onChange={e => {
                const plan = e.target.value as TenantPlan;
                update(selected.id, { plan, agentLimit: PLAN_LIMITS[plan] });
              }} className="px-2 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md bg-white">
                {(Object.keys(PLAN_LIMITS) as TenantPlan[]).map(p => <option key={p} value={p}>{p}</option>)}
              </select>
            </label>
            <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">Agent limit
              <input type="number" min={1} max={500} value={selected.agentLimit}
                onChange={e => update(selected.id, { agentLimit: Math.max(1, Math.min(500, Number(e.target.value) || 1)) })}
                className="w-24 px-2 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md" />
            </label>
            <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">Trace retention
              <select value={selected.retentionDays} onChange={e => update(selected.id, { retentionDays: Number(e.target.value) })}
                className="px-2 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md bg-white">
                {[7, 30, 90].map(d => <option key={d} value={d}>{d} days</option>)}
              </select>
            </label>
            <label className="flex flex-col gap-1 text-[11px] text-[rgba(0,0,0,0.5)]">Status
              <select value={selected.status} onChange={e => {
                const status = e.target.value as TenantStatus;
                update(selected.id, { status, ...(status === 'suspended' ? { observabilityEnabled: false } : {}) });
              }} className="px-2 py-1.5 text-xs border border-[rgba(0,0,0,0.12)] rounded-md bg-white">
                <option value="active">Active</option>
                <option value="trial">Trial</option>
                <option value="suspended">Suspended</option>
              </select>
            </label>
            <button onClick={() => onNotice(`Mock: settings saved for ${selected.name}`)}
              className="px-3 py-1.5 text-xs font-medium bg-[rgba(0,0,0,0.88)] text-white rounded-md hover:bg-black">Save</button>
          </div>
          <p className="mt-2 text-[11px] text-[rgba(0,0,0,0.45)]">Suspending a tenant switches its observability off.</p>
        </div>
      )}
    </section>
  );
};

export default AIOpsTenantsAdmin;
