import React from 'react';
import { useLocation } from 'react-router-dom';
import NavItem from './NavItem';
import SubNav from './SubNav';

/** The Agent Observability console's base path; its pages live under it. */
export const AGENT_OBSERVABILITY_PATH = '/aiops/agent-observability';

/**
 * The Agent Observability pages, in the order of Kytte's own menu, so the two consoles read the same.
 * Kytte's Alerting and Settings stay in Kytte. Home is the console's base path itself.
 */
export const AGENT_OBSERVABILITY_PAGES: { path: string; label: string; icon: string }[] = [
  { path: '', label: 'Home', icon: 'fas fa-home' },
  { path: '/workflows', label: 'Workflows', icon: 'fas fa-project-diagram' },
  { path: '/executions', label: 'Executions', icon: 'fas fa-play-circle' },
  { path: '/analytics', label: 'Analytics', icon: 'fas fa-chart-bar' },
  { path: '/issues', label: 'Issues', icon: 'fas fa-exclamation-triangle' },
  { path: '/detectors', label: 'Detectors', icon: 'fas fa-balance-scale' },
  { path: '/clustering', label: 'Clustering', icon: 'fas fa-layer-group' },
  { path: '/remediation', label: 'Remediation', icon: 'fas fa-magic' },
];

/**
 * The console's pages as sub-items under AIOps > Agent Observability in the XamOps sidebar, open
 * while one of them is the page. A page stays marked on its detail views (a workflow, a run, an issue).
 */
const AgentObservabilityNav: React.FC<{ dark: boolean }> = ({ dark }) => {
  const { pathname } = useLocation();
  const inConsole = pathname === AGENT_OBSERVABILITY_PATH || pathname.startsWith(`${AGENT_OBSERVABILITY_PATH}/`);
  const current = (path: string) => (path === ''
    ? pathname === AGENT_OBSERVABILITY_PATH || pathname === `${AGENT_OBSERVABILITY_PATH}/`
    : pathname === `${AGENT_OBSERVABILITY_PATH}${path}` || pathname.startsWith(`${AGENT_OBSERVABILITY_PATH}${path}/`));
  return (
    <SubNav isOpen={inConsole} dark={dark} level={2}>
      <nav aria-label="Agent Observability pages" className="space-y-0.5">
        {AGENT_OBSERVABILITY_PAGES.map(p => (
          <NavItem key={p.label} href={`${AGENT_OBSERVABILITY_PATH}${p.path}`} icon={p.icon} label={p.label} isActive={current(p.path)} />
        ))}
      </nav>
    </SubNav>
  );
};

export default AgentObservabilityNav;
