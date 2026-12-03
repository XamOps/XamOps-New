/** AIOps page top-level tabs and which of them a user is offered. */

export const TOP_TABS = [
  { id: 'dashboard', label: 'LLM Dashboard', icon: 'mdi:chart-line' },
  { id: 'usage-analytics', label: 'Usage Analytics', icon: 'mdi:microscope' },
  { id: 'budget-controls', label: 'Budget & Controls', icon: 'mdi:wallet-outline' },
  { id: 'cost-optimizer', label: 'Cost Optimizer', icon: 'mdi:directions-fork' },
  { id: 'api-keys', label: 'API Keys', icon: 'mdi:key-outline' },
  { id: 'managed-inference', label: 'Inference', icon: 'mdi:server-outline' },
  { id: 'insights', label: 'Insights', icon: 'mdi:lightbulb-outline' },
  { id: 'litellm', label: 'AI Gateway', icon: 'mdi:access-point-network' },
  { id: 'agent-observability', label: 'Agent Observability', icon: 'mdi:radar' },
];

/**
 * The top tabs a user sees. Agent Observability needs no LLM provider (it reads Kytte, not the
 * user's own LLM traffic), so it is offered before a provider is connected, next to the LLM
 * Dashboard tab that holds the connect-a-provider prompt. It is offered only while the backend lets
 * the user read Kytte data: admins, and Xammer's users with a Xammer account selected in the
 * dropdown. Everyone else would only ever see its "Restricted" notice.
 */
export function visibleAIOpsTabs(hasProviders: boolean, kytteAccess: boolean | null) {
  const observability = kytteAccess === true;
  if (hasProviders) return TOP_TABS.filter(t => t.id !== 'agent-observability' || observability);
  return observability ? TOP_TABS.filter(t => t.id === 'dashboard' || t.id === 'agent-observability') : [];
}
