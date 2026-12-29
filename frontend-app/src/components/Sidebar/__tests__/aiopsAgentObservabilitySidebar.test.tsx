/**
 * AIOps > Agent Observability in the sidebar: a sub-item under AIOps, listed only when the Kytte
 * proxy lets this user in with the current account selection, and folded away off the AIOps routes
 * like other nested entries.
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

let kytteStatus = 200;
let allowedTabs: string[] = [];
const kytteCalls = () => vi.mocked(window.fetch).mock.calls.map(c => String(c[0])).filter(u => u.includes('/api/xamops/kytte/'));

const renderAt = (url: string) => render(
  <ThemeProvider>
    <MemoryRouter initialEntries={[url]}>
      <XamTabAccessProvider><Sidebar /></XamTabAccessProvider>
    </MemoryRouter>
  </ThemeProvider>,
);

const entry = (hidden = false) => screen.queryAllByRole('link', { name: 'Agent Observability', hidden })
  .filter(a => a.getAttribute('href') === '/aiops/agent-observability');

beforeEach(() => {
  kytteStatus = 200;
  allowedTabs = [];
  sessionStorage.setItem('selectedAccountIds', JSON.stringify(['605134457560']));
  vi.spyOn(window, 'fetch').mockImplementation(async (input: RequestInfo | URL) => {
    const url = String(input);
    if (url.includes('/api/xamops/kytte/status')) return new Response(JSON.stringify({ configured: true }), { status: kytteStatus });
    return new Response(JSON.stringify({ allowedTabs, mattersDspmEnabled: true }), { status: 200 });
  });
});
afterEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });

describe('Sidebar AIOps > Agent Observability', () => {
  it('lists Agent Observability under AIOps on the AIOps page for a user the Kytte proxy admits', async () => {
    renderAt('/aiops');
    await waitFor(() => expect(entry()).toHaveLength(1));
    const aiops = screen.getByRole('link', { name: 'AIOps' });
    expect(aiops.compareDocumentPosition(entry()[0]) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(kytteCalls().some(u => u.includes('accountIds=605134457560'))).toBe(true);
  });

  it('marks the entry active on its own page', async () => {
    renderAt('/aiops/agent-observability');
    await waitFor(() => expect(entry()).toHaveLength(1));
    expect(entry()[0].className).toContain('font-semibold');
  });

  it('lists the console pages under Agent Observability in Kytte order, and marks the current one', async () => {
    renderAt('/aiops/agent-observability/issues/rule_runtime_failure');
    const pages = await screen.findByRole('navigation', { name: 'Agent Observability pages' });
    const links = within(pages).getAllByRole('link');
    expect(links.map(a => a.textContent)).toEqual(['Home', 'Workflows', 'Executions', 'Analytics', 'Issues', 'Detectors', 'Clustering', 'Remediation']);
    expect(links[0].getAttribute('href')).toBe('/aiops/agent-observability');
    expect(links[4].getAttribute('href')).toBe('/aiops/agent-observability/issues');
    expect(links[4].className).toContain('font-semibold');
    expect(links[0].className).not.toContain('font-semibold');
  });

  it('folds the console pages away on the AIOps page itself', async () => {
    renderAt('/aiops');
    await waitFor(() => expect(entry()).toHaveLength(1));
    expect(screen.queryByRole('navigation', { name: 'Agent Observability pages' })).not.toBeInTheDocument();
  });

  it('folds the entry away off the AIOps routes', async () => {
    renderAt('/sonarqube');
    await waitFor(() => expect(entry(true)).toHaveLength(1));
    expect(entry()).toHaveLength(0);
  });

  it('does not list it when the Kytte proxy refuses the user or the selected account', async () => {
    kytteStatus = 403;
    renderAt('/aiops');
    await screen.findByRole('link', { name: 'AIOps' });
    await waitFor(() => expect(kytteCalls().length).toBeGreaterThan(0));
    expect(entry(true)).toHaveLength(0);
  });

  it('does not ask the Kytte proxy at all when the user cannot see AIOps', async () => {
    allowedTabs = ['cloudops-code-quality'];
    renderAt('/sonarqube');
    await screen.findByRole('link', { name: 'Code Quality' });
    expect(screen.queryByRole('link', { name: 'AIOps' })).not.toBeInTheDocument();
    expect(kytteCalls()).toHaveLength(0);
  });
});
