import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';

/**
 * Agent Observability moved from a horizontal tab on the AIOps page to its own page under AIOps in
 * the sidebar. The AIOps page no longer offers it, and the old tab link lands on the new page.
 */
// The page's other tabs draw with chart.js, which cannot run under jsdom.
vi.mock('chart.js', () => ({ Chart: class { static register() {} destroy() {} update() {} }, registerables: [] }));
vi.mock('chart.js/auto', () => ({ default: class { destroy() {} update() {} } }));
vi.mock('../../utils/apiClient', () => ({
  apiFetch: vi.fn(async () => ({ status: 404, ok: false, json: async () => ({}) }) as Response),
  // A client with no provider: the AIOps reads succeed and are empty.
  apiFetchJson: vi.fn(async (url: string) => (/kpis|all-time|cost-trend/.test(String(url)) ? {} : [])),
  default: { fetch: vi.fn(async () => ({ status: 404, ok: false, json: async () => ({}) }) as Response) },
}));

import AIOpsPage from '../AIOpsPage';
import { TopbarProvider } from '../../contexts/TopbarContext';

const renderAt = (path: string) => render(
  <MemoryRouter initialEntries={[path]}>
    <TopbarProvider>
      <Routes>
        <Route path="/aiops" element={<AIOpsPage />} />
        <Route path="/aiops/agent-observability" element={<p>Agent Observability page</p>} />
      </Routes>
    </TopbarProvider>
  </MemoryRouter>,
);

describe('AIOps page after Agent Observability moved to the sidebar', () => {
  it('sends the old ?tab=agent-observability link to the new page', async () => {
    renderAt('/aiops?tab=agent-observability');
    expect(await screen.findByText('Agent Observability page')).toBeInTheDocument();
  });

  it('shows a client with no provider the provider prompt and no tab bar, as before the Kytte work', async () => {
    renderAt('/aiops');
    expect(await screen.findByText('Connect Your First LLM Provider')).toBeInTheDocument();
    expect(screen.queryByRole('tab')).not.toBeInTheDocument();
    expect(screen.queryByText(/Agent Observability/)).not.toBeInTheDocument();
  });
});
