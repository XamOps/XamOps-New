import React, { useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import { AriaTabGroup } from '../ui/Tabs';
import { KYTTE_TRACE_LIMIT, useKytte } from '../../hooks/useKytte';
import { inWindow, WINDOW_OPTIONS, type TimeWindow } from './kytte/kytteMetrics';
import { fmtAgo } from './kytte/shared';
import KytteWorkflows from './kytte/KytteWorkflows';
import { KytteExecutionDetail, KytteExecutionsList } from './kytte/KytteExecutions';
import KytteAnalytics from './kytte/KytteAnalytics';
import { KytteIssueDetail, KytteIssuesList } from './kytte/KytteIssues';
import { KytteClustering, KytteDetectors } from './kytte/KytteDetectorsClusters';

type View = 'workflows' | 'executions' | 'analytics' | 'issues' | 'detectors' | 'clustering';

const VIEWS: { id: View; label: string; icon: string }[] = [
  { id: 'workflows', label: 'Workflows', icon: 'mdi:source-branch' },
  { id: 'executions', label: 'Executions', icon: 'mdi:play-circle-outline' },
  { id: 'analytics', label: 'Analytics', icon: 'mdi:chart-bar' },
  { id: 'issues', label: 'Issues', icon: 'mdi:alert-outline' },
  { id: 'detectors', label: 'Detectors', icon: 'mdi:radar' },
  { id: 'clustering', label: 'Clustering', icon: 'mdi:dots-hexagon' },
];

const Notice: React.FC<{ icon: string; title: string; body: string; onRetry?: () => void }> = ({ icon, title, body, onRetry }) => (
  <div className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl text-center py-16 px-8">
    <Icon icon={icon} width={28} className="mx-auto mb-3 text-[rgba(0,0,0,0.4)]" />
    <h2 className="text-[15px] font-semibold text-[rgba(0,0,0,0.88)]">{title}</h2>
    <p className="mt-1 text-sm text-[rgba(0,0,0,0.5)] max-w-xl mx-auto">{body}</p>
    {onRetry && (
      <button onClick={onRetry} className="mt-4 px-3 py-1.5 text-xs font-medium border border-[rgba(0,0,0,0.12)] rounded-md hover:bg-[rgba(0,0,0,0.03)]">Retry</button>
    )}
  </div>
);

/**
 * AIOps > Agent Observability: Kytte's agent traces, issues and detectors, in the same views as the
 * Kytte console (Workflows, Executions, Analytics, Issues, Detectors, Clustering). All data comes
 * through the xamops-service proxy; figures are computed here from the most recent traces.
 */
const AgentObservabilityTab: React.FC = () => {
  const { state, traces, totalTraces, issues, loadedAt, reload } = useKytte();
  const [view, setView] = useState<View>('workflows');
  const [timeWindow, setTimeWindow] = useState<TimeWindow>('30d');
  const [openExecution, setOpenExecution] = useState<string | null>(null);
  const [openIssue, setOpenIssue] = useState<string | null>(null);
  const windowed = useMemo(() => inWindow(traces, timeWindow), [traces, timeWindow]);

  const go = (v: View) => { setView(v); setOpenExecution(null); setOpenIssue(null); };
  const showExecution = (id: string) => { setView('executions'); setOpenExecution(id); };
  const showIssue = (id: string) => { setView('issues'); setOpenIssue(id); };

  if (state === 'loading' && traces.length === 0) return <div className="py-16 text-center text-sm text-[rgba(0,0,0,0.5)]">Loading agent traces...</div>;
  if (state === 'restricted')
    return <Notice icon="mdi:lock-outline" title="Restricted" body="Agent observability shows Xammer's own agent traffic. Select a Xammer AWS account in the account dropdown to open it." />;
  if (state === 'not_configured')
    return <Notice icon="mdi:key-alert-outline" title="Kytte is not configured" body="Set KYTTE_API_KEY on xamops-service to enable this tab." />;
  if (state === 'error')
    return <Notice icon="mdi:alert-circle-outline" title="Could not load Kytte data" body="The Kytte API did not respond as expected." onRetry={reload} />;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <AriaTabGroup tabs={VIEWS} selectedKey={view} onSelectionChange={k => go(k as View)} variant="pill" />
        <div className="flex items-center gap-3 text-xs text-[rgba(0,0,0,0.5)]">
          {view !== 'issues' && view !== 'detectors' && view !== 'clustering' && (
            <select aria-label="Time window" value={timeWindow} onChange={e => setTimeWindow(e.target.value as TimeWindow)}
              className="px-2 py-1.5 text-xs text-[rgba(0,0,0,0.88)] border border-[rgba(0,0,0,0.12)] rounded-md bg-white">
              {WINDOW_OPTIONS.map(o => <option key={o.key} value={o.key}>{o.label}</option>)}
            </select>
          )}
          <span title={loadedAt?.toLocaleString()}>Updated {loadedAt ? fmtAgo(loadedAt.getTime()) : '-'}</span>
          <button onClick={reload} disabled={state === 'loading'} className="inline-flex items-center gap-1 hover:text-black disabled:opacity-50">
            <Icon icon="mdi:refresh" width={14} className={state === 'loading' ? 'animate-spin' : ''} /> Refresh
          </button>
        </div>
      </div>
      {totalTraces > traces.length && (
        <p className="text-[11px] text-amber-700">Showing figures from the most recent {KYTTE_TRACE_LIMIT.toLocaleString()} of {totalTraces.toLocaleString()} traces.</p>
      )}

      {view === 'workflows' && <KytteWorkflows traces={windowed} onOpenExecution={showExecution} />}
      {view === 'executions' && (openExecution
        ? <KytteExecutionDetail traceId={openExecution} trace={traces.find(t => t.id === openExecution)} onBack={() => setOpenExecution(null)} />
        : <KytteExecutionsList traces={windowed} onOpen={setOpenExecution} />)}
      {view === 'analytics' && <KytteAnalytics traces={windowed} issues={issues} window={timeWindow} />}
      {view === 'issues' && (openIssue
        ? <KytteIssueDetail issueId={openIssue} fallback={issues.find(i => i.id === openIssue)} onBack={() => setOpenIssue(null)} />
        : <KytteIssuesList issues={issues} onOpen={setOpenIssue} />)}
      {view === 'detectors' && <KytteDetectors issues={issues} onOpenIssue={showIssue} />}
      {view === 'clustering' && <KytteClustering allTraces={traces} />}
    </div>
  );
};

export default AgentObservabilityTab;
