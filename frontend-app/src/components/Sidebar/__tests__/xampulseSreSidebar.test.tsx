/**
 * The XamPulse sidebar area: XamPulse and SRE in one section with Observe / Respond / Reliability / Configure groups.
 * Each item keeps its old access check; groups with nothing allowed and the old SRE section are gone.
 */
import { render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('../../../contexts/AuthContext', () => ({
  useAuth: () => ({ hasAnyRole: (roles: string | string[]) => (Array.isArray(roles) ? roles : [roles]).includes('ROLE_XAMOPS') }),
}));
vi.mock('../../../contexts/AccountContext', () => ({
  useAccounts: () => ({ selectedAccountDisplay: { provider: 'AWS' }, accounts: [], selectedAccountIds: ['605134457560'] }),
  useOptionalAccounts: () => undefined,
}));
vi.mock('../AccountSelector', () => ({ default: () => <div>Account selector</div> }));

import Sidebar from '../Sidebar';
import { ThemeProvider } from '../../../contexts/ThemeContext';
import { XamTabAccessProvider } from '../../../contexts/XamTabAccessContext';

let allowedTabs: string[] = [];
let kytteStatus = 200;

const renderAt = (url: string) => render(
  <ThemeProvider>
    <MemoryRouter initialEntries={[url]}>
      <XamTabAccessProvider><Sidebar /></XamTabAccessProvider>
    </MemoryRouter>
  </ThemeProvider>,
);

const area = () => screen.queryByRole('button', { name: 'XamPulse' });
const groupItems = (name: string) => within(screen.getByRole('group', { name })).getAllByRole('link')
  .map((a) => [a.textContent, a.getAttribute('href')]);
const groupNames = () => screen.queryAllByRole('group').map((g) => g.getAttribute('aria-label'))
  .filter((n) => ['Observe', 'Respond', 'Reliability', 'Configure'].includes(n ?? ''));

beforeEach(() => {
  allowedTabs = [];
  kytteStatus = 200;
  sessionStorage.setItem('selectedAccountIds', JSON.stringify(['605134457560']));
  vi.spyOn(window, 'fetch').mockImplementation(async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url.includes('/api/xamops/kytte/status')) return new Response(JSON.stringify({ configured: true }), { status: kytteStatus });
    return new Response(JSON.stringify({ allowedTabs, mattersDspmEnabled: true }), { status: 200 });
  });
});
afterEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });

describe('Sidebar XamPulse area', () => {
  it('lists the four groups for a full-access user, and no separate SRE section', async () => {
    renderAt('/xampulse/overview');
    await waitFor(() => expect(groupNames()).toEqual(['Observe', 'Respond', 'Reliability', 'Configure']));
    expect(groupNames()).toEqual(['Observe', 'Respond', 'Reliability', 'Configure']);
    expect(groupItems('Observe')).toEqual([
      ['Overview', '/xampulse/overview'], ['Services', '/xampulse/apm'], ['Hosts', '/xampulse/hosts'],
      ['Containers', '/xampulse/containers'], ['Logs', '/xampulse/logs'], ['Metrics', '/xampulse/metrics'],
      ['Infrastructure', '/xampulse/infrastructure'],
    ]);
    expect(groupItems('Respond')).toEqual([['Incidents', '/sre']]);
    expect(groupItems('Reliability')).toEqual([['Insights', '/xampulse/insights']]);
    expect(groupItems('Configure')).toEqual([
      ['Alert rules', '/xampulse/alerts?view=rules'], ['Silences', '/xampulse/alerts?view=silences'],
      ['Channels', '/xampulse/alerts?view=channels'], ['Setup', '/xampulse/setup'],
    ]);
    expect(screen.queryByRole('button', { name: 'SRE' })).not.toBeInTheDocument();
    expect(within(screen.getByRole('group', { name: 'Observe' })).getByRole('link', { name: 'Overview' }).className).toContain('font-semibold');
  });

  it('opens the area on the SRE pages with Respond › Incidents active', async () => {
    renderAt('/sre/incidents/7');
    const incidents = await screen.findByRole('link', { name: 'Incidents' });
    expect(area()).toHaveAttribute('aria-expanded', 'true');
    expect(incidents).toHaveAttribute('href', '/sre');
    expect(incidents.className).toContain('font-semibold');
  });

  it('marks the Configure item of the open Alerts view', async () => {
    renderAt('/xampulse/alerts?view=silences&xpAccount=3');
    const silences = await screen.findByRole('link', { name: 'Silences' });
    expect(silences.className).toContain('font-semibold');
    expect(screen.getByRole('link', { name: 'Alert rules' }).className).not.toContain('font-semibold');
  });

  it('keeps the folded area out of the accessibility tree', async () => {
    renderAt('/sonarqube');
    await screen.findByRole('link', { name: 'Code Quality' });
    expect(area()).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('link', { name: 'Services' })).not.toBeInTheDocument();
    expect(screen.getAllByRole('link', { name: 'Services', hidden: true })).toHaveLength(1);
  });

  it('shows a restricted user only the items of their keys and hides empty groups', async () => {
    allowedTabs = ['xp-logs', 'xp-setup'];
    renderAt('/xampulse/logs');
    await waitFor(() => expect(groupNames()).toEqual(['Observe', 'Configure']));
    expect(groupItems('Observe')).toEqual([['Services', '/xampulse/apm'], ['Logs', '/xampulse/logs']]);
    expect(groupItems('Configure')).toEqual([['Setup', '/xampulse/setup']]);
  });

  it('shows an SRE-only user the area with just Respond › Incidents', async () => {
    allowedTabs = ['sre-dashboard'];
    renderAt('/sre');
    await waitFor(() => expect(groupNames()).toEqual(['Respond']));
    expect(groupItems('Respond')).toEqual([['Incidents', '/sre']]);
  });

  it('gives an Alerts user without SRE the Alerts incident list under Respond', async () => {
    allowedTabs = ['xp-alerts'];
    renderAt('/xampulse/alerts');
    await waitFor(() => expect(groupNames()).toEqual(['Respond', 'Configure']));
    expect(groupItems('Respond')).toEqual([['Incidents', '/xampulse/alerts?view=incidents']]);
    expect(screen.getByRole('link', { name: 'Incidents' }).className).toContain('font-semibold');
  });

  it('hides the area from a user with neither XamPulse nor SRE', async () => {
    allowedTabs = ['cloudops-code-quality', 'cloudops-aiops'];
    renderAt('/sonarqube');
    await screen.findByRole('link', { name: 'Code Quality' });
    expect(area()).not.toBeInTheDocument();
  });

  it('never lists Agent Observability in the XamPulse area, even when Kytte admits the user', async () => {
    kytteStatus = 200;
    renderAt('/xampulse/insights');
    await waitFor(() => expect(vi.mocked(window.fetch).mock.calls.some((c) => String(c[0]).includes('/api/xamops/kytte/'))).toBe(true));
    await waitFor(() => expect(groupItems('Reliability')).toEqual([['Insights', '/xampulse/insights']]));
    for (const name of groupNames()) {
      expect(within(screen.getByRole('group', { name: name ?? '' })).queryByRole('link', { name: 'Agent Observability' })).not.toBeInTheDocument();
    }
  });
});
