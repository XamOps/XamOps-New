import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';

/**
 * The AIOps page with no LLM provider connected. Every AIOps endpoint answers with an empty list or
 * a 404; only the Kytte proxy answers, with the status the backend gives the signed-in user.
 */
let kytteStatus = 200;
const json = (status: number, body: unknown) => ({ status, ok: status === 200, json: async () => body }) as Response;
const route = (url: string) => {
  if (url.includes('/api/xamops/kytte/status')) return json(kytteStatus, kytteStatus === 200 ? { configured: true } : null);
  if (url.includes('/api/xamops/kytte/traces')) return json(200, { items: [], total: 0, page: 1, page_size: 1000, has_more: false });
  if (url.includes('/api/xamops/kytte/issues')) return json(200, { issues: [] });
  return json(404, { error: 'not found' });
};
// The page's other tabs draw with chart.js, which cannot run under jsdom.
vi.mock('chart.js', () => ({ Chart: class { static register() {} destroy() {} update() {} }, registerables: [] }));
vi.mock('chart.js/auto', () => ({ default: class { destroy() {} update() {} } }));
vi.mock('../../utils/apiClient', () => ({
  apiFetch: vi.fn(async (url: string) => route(String(url))),
  // A client with no provider: the AIOps reads succeed and are empty.
  apiFetchJson: vi.fn(async (url: string) => (/kpis|all-time|cost-trend/.test(String(url)) ? {} : [])),
  default: { fetch: vi.fn(async (url: string) => route(String(url))) },
}));

import AIOpsPage from '../AIOpsPage';
import { TopbarProvider } from '../../contexts/TopbarContext';

const renderPage = (path = '/aiops') => render(
  <MemoryRouter initialEntries={[path]}><TopbarProvider><AIOpsPage /></TopbarProvider></MemoryRouter>,
);

beforeEach(() => { kytteStatus = 200; });

describe('AIOps page without an LLM provider', () => {
  it('offers Agent Observability to a Kytte admin and opens it', async () => {
    renderPage();
    const tab = await screen.findByRole('tab', { name: /Agent Observability/ });
    expect(screen.getByRole('tab', { name: /LLM Dashboard/ })).toBeInTheDocument();
    expect(screen.queryByRole('tab', { name: /Usage Analytics/ })).not.toBeInTheDocument();
    expect(await screen.findByText('Connect Your First LLM Provider')).toBeInTheDocument();

    await userEvent.click(tab);
    expect(await screen.findByRole('tab', { name: /Executions/ })).toBeInTheDocument();
    expect(screen.queryByText('Connect Your First LLM Provider')).not.toBeInTheDocument();
    const agents = (await screen.findByText('Agents', { selector: 'p' })).closest('div')!;
    expect(within(agents).getByText('0')).toBeInTheDocument();
  });

  it('keeps the old provider prompt and no tab bar for a user the Kytte proxy refuses', async () => {
    kytteStatus = 403;
    renderPage();
    expect(await screen.findByText('Connect Your First LLM Provider')).toBeInTheDocument();
    expect(screen.queryByRole('tab')).not.toBeInTheDocument();
  });
});
