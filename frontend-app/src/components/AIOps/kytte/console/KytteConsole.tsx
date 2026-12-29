import React from 'react';
import { Icon } from '@iconify/react';
import { NavLink, Navigate, Route, Routes } from 'react-router-dom';
import { KYTTE_TRACE_LIMIT, useKytte } from '../../../../hooks/useKytte';
import { KytteDataContext } from './data';
import { fmtAgo } from '../shared';
import { BASE, C } from './ui';
import HomePage from './HomePage';
import { WorkflowDetail, WorkflowsPage } from './WorkflowsPage';
import { ExecutionDetail, ExecutionsPage } from './ExecutionsPage';
import AnalyticsPage from './AnalyticsPage';
import { IssueDetail, IssuesPage } from './IssuesPage';
import { DetectorDetail, DetectorsPage } from './DetectorsPage';
import ClusteringPage from './ClusteringPage';
import { RemediationDetail, RemediationPage } from './RemediationPage';

const NAV: { section?: string; items: { to: string; label: string; icon: string; end?: boolean }[] }[] = [
  { items: [
    { to: BASE, label: 'Home', icon: 'lucide:house', end: true },
    { to: `${BASE}/workflows`, label: 'Workflows', icon: 'lucide:workflow' },
    { to: `${BASE}/executions`, label: 'Executions', icon: 'lucide:circle-play' },
    { to: `${BASE}/analytics`, label: 'Analytics', icon: 'lucide:chart-column' },
  ] },
  { section: 'Intelligence', items: [
    { to: `${BASE}/issues`, label: 'Issues', icon: 'lucide:triangle-alert' },
    { to: `${BASE}/detectors`, label: 'Detectors', icon: 'lucide:scale' },
    { to: `${BASE}/clustering`, label: 'Clustering', icon: 'lucide:layers' },
  ] },
  { section: 'Act', items: [
    { to: `${BASE}/remediation`, label: 'Remediation', icon: 'lucide:wand-2' },
  ] },
];

const Notice: React.FC<{ icon: string; title: string; body: string; onRetry?: () => void }> = ({ icon, title, body, onRetry }) => (
  <div className={`m-6 rounded-lg border ${C.border} ${C.paper} text-center py-16 px-8`}>
    <Icon icon={icon} width={26} className={`mx-auto mb-3 ${C.quiet}`} />
    <h2 className={`text-[15px] font-semibold ${C.strong}`}>{title}</h2>
    <p className={`mt-1 text-[13px] ${C.muted} max-w-xl mx-auto`}>{body}</p>
    {onRetry && <button onClick={onRetry} className={`mt-4 px-3 py-1.5 text-[12px] font-medium rounded-md border ${C.border} bg-white`}>Retry</button>}
  </div>
);

const ConsoleNav: React.FC<{ loadedAt: Date | null; loading: boolean; reload: () => void; capped: string | null }> = ({ loadedAt, loading, reload, capped }) => (
  <aside className={`w-[188px] shrink-0 border-r ${C.border} ${C.paper} flex flex-col`} aria-label="Agent Observability">
    <div className="px-4 pt-4 pb-3">
      <p className={`text-[15px] font-semibold tracking-tight ${C.strong}`}>Agent Observability</p>
      <p className={`text-[11px] ${C.muted}`}>XamOps reliability for AI agents</p>
    </div>
    <nav className="px-2 flex-1 space-y-3">
      {NAV.map((g, gi) => (
        <div key={gi}>
          {g.section && <p className={`px-2 mb-1 text-[10px] font-semibold uppercase tracking-wider ${C.muted}`}>{g.section}</p>}
          <ul className="space-y-0.5">
            {g.items.map(it => (
              <li key={it.to}>
                <NavLink to={it.to} end={it.end}
                  className={({ isActive }) => `flex items-center gap-2 px-2 py-1.5 rounded-md text-[13px] ${isActive ? `${C.brandSoft} ${C.brand} font-semibold` : `text-[#485450] font-medium hover:bg-[#F3F2EE]`}`}>
                  <Icon icon={it.icon} width={14} />{it.label}
                </NavLink>
              </li>
            ))}
          </ul>
        </div>
      ))}
    </nav>
    <div className={`px-4 py-3 border-t ${C.border} text-[11px] ${C.muted} space-y-1`}>
      <div className="flex items-center justify-between">
        <span title={loadedAt?.toLocaleString()}>Updated {loadedAt ? fmtAgo(loadedAt.getTime()) : '-'}</span>
        <button onClick={reload} disabled={loading} className="inline-flex items-center gap-1 hover:text-[#23211F] disabled:opacity-50" aria-label="Refresh">
          <Icon icon="lucide:refresh-cw" width={12} className={loading ? 'animate-spin' : ''} /> Refresh
        </button>
      </div>
      {capped && <p className="text-[#B45309]">{capped}</p>}
    </div>
  </aside>
);

/**
 * AIOps > Agent Observability: Xammer's agent traffic from Kytte, laid out like the Kytte console
 * (Home, Workflows, Executions, Analytics, Issues, Detectors, Clustering, Remediation) so the two feel
 * the same. Read only: Kytte's write actions and its Alerting and Settings pages stay in Kytte. Every
 * call goes through the xamops-service proxy, which keeps the Kytte key on the server.
 */
const KytteConsole: React.FC = () => {
  const { state, traces, totalTraces, issues, loadedAt, reload } = useKytte();

  if (state === 'loading' && traces.length === 0) return <div className={`py-16 text-center text-[13px] ${C.muted}`}>Loading agent traces...</div>;
  if (state === 'restricted')
    return <Notice icon="lucide:lock" title="Restricted" body="Agent observability shows Xammer's own agent traffic. Select a Xammer AWS account in the account dropdown to open it." />;
  if (state === 'not_configured')
    return <Notice icon="lucide:key-round" title="Kytte is not configured" body="Set KYTTE_API_KEY on xamops-service to enable this page." />;
  if (state === 'error')
    return <Notice icon="lucide:circle-alert" title="Could not load Kytte data" body="The Kytte API did not respond as expected." onRetry={reload} />;

  const capped = totalTraces > traces.length ? `Figures use the latest ${KYTTE_TRACE_LIMIT.toLocaleString()} of ${totalTraces.toLocaleString()} runs.` : null;

  return (
    <KytteDataContext.Provider value={{ traces, totalTraces, issues, loadedAt, loading: state === 'loading', reload }}>
      <div className={`flex min-h-[calc(100vh-64px)] ${C.paper} ${C.text} rounded-lg border ${C.border} overflow-hidden`}>
        <ConsoleNav loadedAt={loadedAt} loading={state === 'loading'} reload={reload} capped={capped} />
        <div className="flex-1 min-w-0">
          <Routes>
            <Route index element={<HomePage />} />
            <Route path="workflows" element={<WorkflowsPage />} />
            <Route path="workflows/:id" element={<WorkflowDetail />} />
            <Route path="executions" element={<ExecutionsPage />} />
            <Route path="executions/:id" element={<ExecutionDetail />} />
            <Route path="analytics" element={<AnalyticsPage />} />
            <Route path="issues" element={<IssuesPage />} />
            <Route path="issues/:id" element={<IssueDetail />} />
            <Route path="detectors" element={<DetectorsPage />} />
            <Route path="detectors/:key" element={<DetectorDetail />} />
            <Route path="clustering" element={<ClusteringPage />} />
            <Route path="remediation" element={<RemediationPage />} />
            <Route path="remediation/:id" element={<RemediationDetail />} />
            <Route path="*" element={<Navigate to={BASE} replace />} />
          </Routes>
        </div>
      </div>
    </KytteDataContext.Provider>
  );
};

export default KytteConsole;
