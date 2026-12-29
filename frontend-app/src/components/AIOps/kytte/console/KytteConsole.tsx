import React from 'react';
import { Icon } from '@iconify/react';
import { Navigate, Route, Routes } from 'react-router-dom';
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

const Notice: React.FC<{ icon: string; title: string; body: string; onRetry?: () => void }> = ({ icon, title, body, onRetry }) => (
  <div className={`m-6 rounded-lg border ${C.border} ${C.paper} text-center py-16 px-8`}>
    <Icon icon={icon} width={26} className={`mx-auto mb-3 ${C.quiet}`} />
    <h2 className={`text-[15px] font-semibold ${C.strong}`}>{title}</h2>
    <p className={`mt-1 text-[13px] ${C.muted} max-w-xl mx-auto`}>{body}</p>
    {onRetry && <button onClick={onRetry} className={`mt-4 px-3 py-1.5 text-[12px] font-medium rounded-md border ${C.border} bg-white`}>Retry</button>}
  </div>
);

/** The figures' freshness and a refresh, above every page (the page list itself is in the XamOps sidebar). */
const StatusStrip: React.FC<{ loadedAt: Date | null; loading: boolean; reload: () => void; capped: string | null }> = ({ loadedAt, loading, reload, capped }) => (
  <div className={`flex items-center justify-end gap-3 px-6 h-8 border-b ${C.border} text-[11px] ${C.muted}`}>
    {capped && <span className="mr-auto text-[#B45309]">{capped}</span>}
    <span title={loadedAt?.toLocaleString()}>Updated {loadedAt ? fmtAgo(loadedAt.getTime()) : '-'}</span>
    <button onClick={reload} disabled={loading} className="inline-flex items-center gap-1 hover:text-[#23211F] disabled:opacity-50">
      <Icon icon="lucide:refresh-cw" width={12} className={loading ? 'animate-spin' : ''} /> Refresh
    </button>
  </div>
);

/**
 * AIOps > Agent Observability: Xammer's agent traffic from Kytte, laid out like the Kytte console
 * (Home, Workflows, Executions, Analytics, Issues, Detectors, Clustering, Remediation) so the two feel
 * the same. The page list is in the XamOps sidebar, under Agent Observability (AgentObservabilityNav). Read only: Kytte's write actions and its Alerting and Settings pages stay in Kytte. Every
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
      <div className={`min-h-[calc(100vh-64px)] ${C.paper} ${C.text} rounded-lg border ${C.border} overflow-hidden`}>
        <StatusStrip loadedAt={loadedAt} loading={state === 'loading'} reload={reload} capped={capped} />
        <div className="min-w-0">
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
