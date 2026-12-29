import React, { useState } from 'react';
import { Icon } from '@iconify/react';
import KytteCustomersAdmin from '../components/BillOps/KytteCustomersAdmin';

/**
 * BillOps admin: Kytte agent-observability management.
 *
 * The Customers section is real: it onboards Kytte customers through /api/xamops/kytte-admin
 * (customers, agent keys, Kytte group, SDK setup). The sections under "Preview" are still MOCK:
 * every control there only changes local state, because Kytte has no API for detectors, settings
 * or members yet. Replace them with backend resources when those endpoints exist.
 */

interface Detector { id: string; name: string; category: string; enabled: boolean; severity: 'low' | 'medium' | 'high' }
interface AgentRow { id: string; name: string; framework: string; env: string; traces24h: number; monitored: boolean }
interface Member { email: string; role: 'Admin' | 'Viewer'; lastActive: string }

const INITIAL_DETECTORS: Detector[] = [
  { id: 'runtime_failure', name: 'Step failed at runtime', category: 'Reliability', enabled: true, severity: 'high' },
  { id: 'latency_spike', name: 'Latency spike vs. baseline', category: 'Performance', enabled: true, severity: 'medium' },
  { id: 'cost_anomaly', name: 'Cost per trace anomaly', category: 'Cost', enabled: true, severity: 'medium' },
  { id: 'tool_loop', name: 'Repeated tool call loop', category: 'Behaviour', enabled: false, severity: 'medium' },
  { id: 'pii_leak', name: 'Possible PII in output', category: 'Safety', enabled: false, severity: 'high' },
];

const INITIAL_AGENTS: AgentRow[] = [
  { id: 'a1', name: 'sre_agent_useast', framework: 'strands', env: 'default', traces24h: 14, monitored: true },
  { id: 'a2', name: 'finops_assistant', framework: 'langgraph', env: 'staging', traces24h: 3, monitored: true },
  { id: 'a3', name: 'ticket_triage', framework: 'openai-agents', env: 'default', traces24h: 0, monitored: false },
];

const MEMBERS: Member[] = [
  { email: 'jigar@xammer.com', role: 'Admin', lastActive: '2 hours ago' },
  { email: 'sre-oncall@xammer.com', role: 'Viewer', lastActive: 'yesterday' },
];

const SEVERITY_STYLE: Record<Detector['severity'], string> = {
  low: 'bg-blue-100 text-blue-700',
  medium: 'bg-amber-100 text-amber-700',
  high: 'bg-red-100 text-red-700',
};

const Card: React.FC<{ title: string; action?: React.ReactNode; children: React.ReactNode }> = ({ title, action, children }) => (
  <section className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl">
    <header className="px-4 py-3 border-b border-[rgba(0,0,0,0.08)] flex items-center justify-between">
      <h3 className="text-sm font-semibold text-[rgba(0,0,0,0.88)]">{title}</h3>
      {action}
    </header>
    <div className="p-4">{children}</div>
  </section>
);

const Toggle: React.FC<{ on: boolean; onChange: () => void; label: string }> = ({ on, onChange, label }) => (
  <button
    role="switch"
    aria-checked={on}
    aria-label={label}
    onClick={onChange}
    className={`relative w-9 h-5 rounded-full transition-colors ${on ? 'bg-emerald-500' : 'bg-[rgba(0,0,0,0.2)]'}`}
  >
    <span className={`absolute top-0.5 left-0.5 w-4 h-4 bg-white rounded-full transition-transform ${on ? 'translate-x-4' : ''}`} />
  </button>
);

const BillOpsAdminKyttePage: React.FC = () => {
  const [detectors, setDetectors] = useState(INITIAL_DETECTORS);
  const [agents, setAgents] = useState(INITIAL_AGENTS);
  const [syncOn, setSyncOn] = useState(true);
  const [retention, setRetention] = useState('30');
  const [alertEmail, setAlertEmail] = useState('sre-oncall@xammer.com');
  const [toast, setToast] = useState<string | null>(null);

  const flash = (msg: string) => {
    setToast(msg);
    window.setTimeout(() => setToast(null), 2500);
  };

  return (
    <main className="flex-1 p-6 space-y-6">
      <div className="flex items-start justify-between">
        <div>
          <h1 className="text-lg font-semibold text-[rgba(0,0,0,0.88)]">AIOps Admin</h1>
          <p className="text-sm text-[rgba(0,0,0,0.5)]">Onboard Agent Observability customers without leaving XamOps, and manage the Kytte connection.</p>
        </div>
      </div>

      {toast && (
        <div className="fixed top-20 right-6 z-50 px-4 py-2 bg-[rgba(0,0,0,0.88)] text-white rounded-lg shadow-xl text-sm">{toast}</div>
      )}

      <KytteCustomersAdmin onNotice={flash} />

      <div className="pt-2 flex items-center gap-3">
        <h2 className="text-sm font-semibold text-[rgba(0,0,0,0.7)]">Preview</h2>
        <span className="px-2 py-1 rounded-md bg-amber-100 text-amber-800 text-xs font-medium">Mock data. Changes are not saved.</span>
      </div>
      <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
        <Card title="Connection">
          <dl className="space-y-3 text-sm">
            <div className="flex justify-between"><dt className="text-[rgba(0,0,0,0.5)]">Status</dt>
              <dd className="inline-flex items-center gap-1 text-emerald-700"><Icon icon="mdi:check-circle" width={14} /> Connected</dd></div>
            <div className="flex justify-between"><dt className="text-[rgba(0,0,0,0.5)]">API base</dt><dd>api-xammer.kytte.ai</dd></div>
            <div className="flex justify-between"><dt className="text-[rgba(0,0,0,0.5)]">API key</dt><dd className="font-mono">••••••••••••</dd></div>
            <div className="flex justify-between"><dt className="text-[rgba(0,0,0,0.5)]">SDK token</dt><dd className="font-mono">kytte_lic_••••••••</dd></div>
            <div className="flex justify-between items-center"><dt className="text-[rgba(0,0,0,0.5)]">Ingest enabled</dt>
              <dd><Toggle on={syncOn} onChange={() => setSyncOn(v => !v)} label="Ingest enabled" /></dd></div>
          </dl>
          <div className="mt-4 flex gap-2">
            <button onClick={() => flash('Mock: key rotation requested')} className="px-3 py-1.5 text-xs font-medium border border-[rgba(0,0,0,0.12)] rounded-md hover:bg-[rgba(0,0,0,0.03)]">Rotate key</button>
            <button onClick={() => flash('Mock: connection test passed')} className="px-3 py-1.5 text-xs font-medium bg-[rgba(0,0,0,0.88)] text-white rounded-md hover:bg-black">Test connection</button>
          </div>
        </Card>

        <Card title="Settings">
          <label className="block text-xs text-[rgba(0,0,0,0.5)] mb-1" htmlFor="kytte-retention">Trace retention</label>
          <select id="kytte-retention" value={retention} onChange={e => setRetention(e.target.value)}
            className="w-full border border-[rgba(0,0,0,0.12)] rounded-md px-2 py-1.5 text-sm mb-4">
            <option value="7">7 days</option><option value="30">30 days</option><option value="90">90 days</option>
          </select>
          <label className="block text-xs text-[rgba(0,0,0,0.5)] mb-1" htmlFor="kytte-alert">Alert email for high-severity issues</label>
          <input id="kytte-alert" value={alertEmail} onChange={e => setAlertEmail(e.target.value)}
            className="w-full border border-[rgba(0,0,0,0.12)] rounded-md px-2 py-1.5 text-sm mb-4" />
          <button onClick={() => flash('Mock: settings saved')} className="px-3 py-1.5 text-xs font-medium bg-[rgba(0,0,0,0.88)] text-white rounded-md hover:bg-black">Save settings</button>
        </Card>

        <Card title="Access">
          <ul className="divide-y divide-[rgba(0,0,0,0.06)] text-sm">
            {MEMBERS.map(m => (
              <li key={m.email} className="py-2 flex items-center justify-between">
                <div><p>{m.email}</p><p className="text-[11px] text-[rgba(0,0,0,0.5)]">active {m.lastActive}</p></div>
                <span className="text-xs px-2 py-0.5 rounded-full bg-[rgba(0,0,0,0.06)]">{m.role}</span>
              </li>
            ))}
          </ul>
          <button onClick={() => flash('Mock: invite sent')} className="mt-3 px-3 py-1.5 text-xs font-medium border border-[rgba(0,0,0,0.12)] rounded-md hover:bg-[rgba(0,0,0,0.03)]">Invite member</button>
        </Card>
      </div>

      <Card title="Detectors">
        <table className="w-full text-xs">
          <thead><tr className="text-left text-[rgba(0,0,0,0.5)]"><th className="py-2 font-medium">Detector</th><th className="font-medium">Category</th><th className="font-medium">Severity</th><th className="font-medium text-right">Enabled</th></tr></thead>
          <tbody>
            {detectors.map(d => (
              <tr key={d.id} className="border-t border-[rgba(0,0,0,0.05)]">
                <td className="py-2 text-[rgba(0,0,0,0.88)]">{d.name}</td>
                <td>{d.category}</td>
                <td><span className={`px-2 py-0.5 rounded-full ${SEVERITY_STYLE[d.severity]}`}>{d.severity}</span></td>
                <td className="text-right"><Toggle on={d.enabled} label={`Enable ${d.name}`}
                  onChange={() => setDetectors(ds => ds.map(x => x.id === d.id ? { ...x, enabled: !x.enabled } : x))} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      <Card title="Monitored agents">
        <table className="w-full text-xs">
          <thead><tr className="text-left text-[rgba(0,0,0,0.5)]"><th className="py-2 font-medium">Agent</th><th className="font-medium">Framework</th><th className="font-medium">Environment</th><th className="font-medium text-right">Traces (24h)</th><th className="font-medium text-right">Monitored</th></tr></thead>
          <tbody>
            {agents.map(a => (
              <tr key={a.id} className="border-t border-[rgba(0,0,0,0.05)]">
                <td className="py-2 text-[rgba(0,0,0,0.88)]">{a.name}</td>
                <td>{a.framework}</td><td>{a.env}</td>
                <td className="text-right tabular-nums">{a.traces24h}</td>
                <td className="text-right"><Toggle on={a.monitored} label={`Monitor ${a.name}`}
                  onChange={() => setAgents(as => as.map(x => x.id === a.id ? { ...x, monitored: !x.monitored } : x))} /></td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
    </main>
  );
};

export default BillOpsAdminKyttePage;
