import React from 'react';
import AgentObservabilityTab from '../components/AIOps/AgentObservabilityTab';

/**
 * AIOps > Agent Observability (sidebar sub-item under AIOps): Xammer's own agent traces from Kytte.
 * The tab component carries the access states (restricted, not configured) itself.
 */
const AgentObservabilityPage: React.FC = () => (
  <main className="flex-1 flex flex-col min-h-screen bg-white">
    <div className="flex-1 p-6">
      <AgentObservabilityTab />
    </div>
  </main>
);

export default AgentObservabilityPage;
