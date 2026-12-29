import React from 'react';
import KytteConsole from './kytte/console/KytteConsole';

/**
 * AIOps > Agent Observability: Kytte's agent traces, issues, detectors and fixes, laid out like the
 * Kytte console (see KytteConsole). Mounted on /aiops/agent-observability/*, so each page and detail
 * view has its own address.
 */
const AgentObservabilityTab: React.FC = () => <KytteConsole />;

export default AgentObservabilityTab;
