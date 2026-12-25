import { describe, expect, it } from 'vitest';
import { makeXamTabGate } from '../xamopsTabs';
import { VALID_XAMPULSE_TABS, XAMPULSE_TABS } from '../xampulseTabs';
import { RESPOND_INCIDENTS_TITLE, visibleXamPulseNav, xamPulseNavTitle, type XamPulseNavAccess } from '../xampulseNav';

const access = (allowedTabs: string[] | null, agentObservability = false): XamPulseNavAccess => {
  const gate = makeXamTabGate(allowedTabs);
  return { isModuleAllowed: gate.isModuleAllowed, isTabAllowed: gate.isTabAllowed, agentObservability };
};

const shape = (a: XamPulseNavAccess) => visibleXamPulseNav(a).map((g) => [g.label, g.items.map((i) => i.label)]);
const hrefs = (a: XamPulseNavAccess) => visibleXamPulseNav(a).flatMap((g) => g.items.map((i) => i.href));

describe('XamPulse area navigation', () => {
  it('shows the four groups and their items to a full-access user', () => {
    expect(shape(access(null, true))).toEqual([
      ['Observe', ['Overview', 'Services', 'Hosts', 'Containers', 'Logs', 'Metrics', 'Infrastructure']],
      ['Respond', ['Incidents']],
      ['Reliability', ['Insights', 'Agent Observability']],
      ['Configure', ['Alert rules', 'Silences', 'Channels', 'Setup']],
    ]);
  });

  it('links only to routes that exist today', () => {
    expect(hrefs(access(null, true))).toEqual([
      '/xampulse/overview', '/xampulse/apm', '/xampulse/hosts', '/xampulse/containers', '/xampulse/logs', '/xampulse/metrics',
      '/xampulse/infrastructure', '/sre', '/xampulse/insights', '/aiops/agent-observability',
      '/xampulse/alerts?view=rules', '/xampulse/alerts?view=silences', '/xampulse/alerts?view=channels', '/xampulse/setup',
    ]);
    hrefs(access(null, true)).filter((h) => h.startsWith('/xampulse/'))
      .forEach((h) => expect(VALID_XAMPULSE_TABS.has(h.slice('/xampulse/'.length).split('?')[0])).toBe(true));
  });

  it('keeps every tab id and access key', () => {
    expect(XAMPULSE_TABS.map((t) => [t.id, t.accessKey])).toEqual([
      ['overview', 'xp-overview'], ['infrastructure', 'xp-hosts'], ['hosts', 'xp-hosts'], ['containers', 'xp-containers'],
      ['apm', 'xp-logs'], ['logs', 'xp-logs'], ['metrics', 'xp-metrics'], ['alerts', 'xp-alerts'], ['insights', 'xp-insights'],
      ['setup', 'xp-setup'],
    ]);
  });

  // Each key alone shows exactly the items its old sidebar entry showed, and the groups without one disappear.
  it.each<[string, [string, string[]][]]>([
    ['xp-overview', [['Observe', ['Overview']]]],
    ['xp-hosts', [['Observe', ['Hosts', 'Infrastructure']]]],
    ['xp-containers', [['Observe', ['Containers']]]],
    ['xp-logs', [['Observe', ['Services', 'Logs']]]],
    ['xp-metrics', [['Observe', ['Metrics']]]],
    ['xp-insights', [['Reliability', ['Insights']]]],
    ['xp-setup', [['Configure', ['Setup']]]],
    ['xp-alerts', [['Respond', ['Incidents']], ['Configure', ['Alert rules', 'Silences', 'Channels']]]],
    ['sre-dashboard', [['Respond', ['Incidents']]]],
  ])('a user allowed only %s sees only its items', (key, expected) => {
    expect(shape(access([key]))).toEqual(expected);
  });

  it('sends Incidents to SRE when SRE is allowed, and to the Alerts incident list otherwise', () => {
    const incidents = (tabs: string[]) => visibleXamPulseNav(access(tabs)).flatMap((g) => g.items).find((i) => i.id === 'incidents')?.href;
    expect(incidents(['xp-alerts', 'sre-dashboard'])).toBe('/sre');
    expect(incidents(['sre-dashboard'])).toBe('/sre');
    expect(incidents(['xp-alerts'])).toBe('/xampulse/alerts?view=incidents');
    expect(incidents(['xp-overview'])).toBeUndefined();
  });

  it('hides the whole area from a user with no XamPulse or SRE access, even one who has Agent Observability', () => {
    expect(visibleXamPulseNav(access(['cloudops-aiops'], true))).toEqual([]);
    expect(visibleXamPulseNav(access(['sre-investigations']))).toEqual([]);
  });

  it('adds Agent Observability only with the access its CloudOps entry needs', () => {
    expect(shape(access(['xp-overview'], true))).toEqual([['Observe', ['Overview']], ['Reliability', ['Agent Observability']]]);
    expect(shape(access(['xp-overview'], false))).toEqual([['Observe', ['Overview']]]);
  });

  it('follows platform-wide HIDE rules as the old entries did', () => {
    const gate = makeXamTabGate(null, { hidden: ['sre'], granted: [] });
    const groups = visibleXamPulseNav({ isModuleAllowed: gate.isModuleAllowed, isTabAllowed: gate.isTabAllowed, agentObservability: false });
    expect(groups.find((g) => g.id === 'respond')?.items.map((i) => i.href)).toEqual(['/xampulse/alerts?view=incidents']);
  });

  it('marks the active item, deep links with query parameters included', () => {
    const items = visibleXamPulseNav(access(null, true)).flatMap((g) => g.items);
    const active = (path: string, search = '') => items.filter((i) => i.isActive(path, search)).map((i) => i.id);
    expect(active('/xampulse/apm', '?service=api&serviceAccount=3')).toEqual(['apm']);
    expect(active('/xampulse/hosts/i-1', '?xpAccount=3')).toEqual(['hosts']);
    expect(active('/sre/incidents/7')).toEqual(['incidents']);
    expect(active('/sre')).toEqual(['incidents']);
    expect(active('/xampulse/alerts', '?view=silences&xpAccount=3')).toEqual(['alerts-silences']);
    expect(active('/aiops/agent-observability')).toEqual(['agent-observability']);
  });
});

describe('XamPulse area page titles', () => {
  it.each([
    ['/xampulse/overview', '', 'Observe › Overview'],
    ['/xampulse/apm', '?service=api', 'Observe › Services'],
    ['/xampulse/infrastructure', '', 'Observe › Infrastructure'],
    ['/xampulse/insights', '', 'Reliability › Insights'],
    ['/xampulse/setup', '', 'Configure › Setup'],
    ['/xampulse/alerts', '?view=rules', 'Configure › Alert rules'],
    ['/xampulse/alerts', '?view=silences', 'Configure › Silences'],
    ['/xampulse/alerts', '?view=channels', 'Configure › Channels'],
    ['/xampulse/alerts', '', 'Respond › Incidents'],
    ['/sre', '', 'Respond › Incidents'],
  ])('%s%s is titled %s', (path, search, title) => {
    expect(xamPulseNavTitle(path, search)).toBe(title);
  });

  it('leaves resource pages and other pages to their own titles', () => {
    expect(xamPulseNavTitle('/xampulse/hosts/i-1', '?xpAccount=3')).toBeNull();
    expect(xamPulseNavTitle('/xampulse/containers/i-1/web', '')).toBeNull();
    expect(xamPulseNavTitle('/sre/incidents/7', '')).toBeNull();
    expect(xamPulseNavTitle('/aiops/agent-observability', '')).toBeNull();
    expect(RESPOND_INCIDENTS_TITLE).toBe('Respond › Incidents');
  });
});
