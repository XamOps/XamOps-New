import { describe, expect, it } from 'vitest';
import { TOP_TABS, visibleAIOpsTabs } from '../aiopsTabs';

const ids = (hasProviders: boolean, access: boolean | null) => visibleAIOpsTabs(hasProviders, access).map(t => t.id);

describe('visibleAIOpsTabs', () => {
  it('offers Agent Observability to a Kytte admin before any LLM provider is connected', () => {
    expect(ids(false, true)).toEqual(['dashboard', 'agent-observability']);
  });

  it('shows no tab bar to a user with no provider and no Kytte access, as before', () => {
    expect(ids(false, false)).toEqual([]);
    expect(ids(false, null)).toEqual([]);
  });

  it('shows every tab to a Kytte admin with providers', () => {
    expect(ids(true, true)).toEqual(TOP_TABS.map(t => t.id));
  });

  it('hides Agent Observability from users the backend would refuse, and while the check runs', () => {
    expect(ids(true, false)).not.toContain('agent-observability');
    expect(ids(true, null)).not.toContain('agent-observability');
    expect(ids(true, false)).toHaveLength(TOP_TABS.length - 1);
  });
});
