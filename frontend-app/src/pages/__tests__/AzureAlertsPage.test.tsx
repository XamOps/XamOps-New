import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';

const SUB = '4d5d91d7-1399-4ba0-aab0-e727a408c1ee';
vi.mock('../../contexts/AccountContext', async importOriginal => ({
  ...(await importOriginal<typeof import('../../contexts/AccountContext')>()),
  useAccounts: () => ({ selectedAccountIds: [SUB] }),
}));
vi.mock('../../contexts/TopbarContext', () => ({
  useTopbar: () => ({ setActions: vi.fn(), clearActions: vi.fn() }),
}));
vi.mock('../../components/SreInvestigateButton', () => ({ default: () => null }));

import AzureAlertsPage from '../AzureAlertsPage';

type Route = (url: string) => { status: number; body: unknown } | null;
let route: Route;
let calls: string[];

beforeEach(() => {
  localStorage.clear();
  calls = [];
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
    const url = String(input);
    calls.push(url);
    const answer = route(url) ?? { status: 404, body: {} };
    return new Response(JSON.stringify(answer.body), {
      status: answer.status, headers: { 'Content-Type': 'application/json' },
    });
  }));
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const anomaly = (id: string, usage: number) => ({
  id, type: 'ANOMALY', service: 'Log Analytics', name: 'Log Analytics', usage,
  description: 'Unexpected spend detected for Log Analytics', severity: 'MEDIUM', region: '',
  currency: 'INR', currencySymbol: '\u20B9',
});

const renderPage = () => render(<MemoryRouter><AzureAlertsPage /></MemoryRouter>);

describe('AzureAlertsPage', () => {
  it('shows the cost spikes the dashboard card counts, from the same list', async () => {
    route = url => {
      if (url.startsWith('/api/xamops/azure/cloudguard/alerts?')) {
        return { status: 200, body: { alerts: [anomaly('a1', 55.07), anomaly('a2', 37.02)], errors: [] } };
      }
      if (url.startsWith('/api/xamops/azure/alerts?')) return { status: 200, body: { status: 'NO_DATA', alerts: [] } };
      return null;
    };
    renderPage();

    expect(await screen.findByText('Cost spikes')).toBeInTheDocument();
    expect(screen.getAllByText('Log Analytics')).toHaveLength(2);
    expect(screen.getByText(/\u20B955\.07/)).toBeInTheDocument();
    // Total counts the same items the card does.
    const total = screen.getByText('Total Alerts').parentElement!;
    expect(within(total).getByText('2')).toBeInTheDocument();
    // Azure Monitor keeps its own section, scoped so it no longer reads as an all-clear.
    expect(screen.getByRole('heading', { name: 'Azure Monitor alerts' })).toBeInTheDocument();
    expect(await screen.findByText('No Azure Monitor alerts')).toBeInTheDocument();
    expect(calls.some(u => u.startsWith('/api/xamops/azure/cloudguard/alerts?'))).toBe(true);
  });

  it('says a section is incomplete when its source could not be read', async () => {
    route = url => {
      if (url.startsWith('/api/xamops/azure/cloudguard/alerts?')) {
        return { status: 200, body: {
          alerts: [],
          errors: [{ service: 'Live security findings', errorType: 'PERMISSION_DENIED',
            message: 'The service principal needs the Security Reader role to read Defender alerts.',
            partial: true, timestamp: '2026-11-27T00:00:00Z' }],
        } };
      }
      if (url.startsWith('/api/xamops/azure/alerts?')) return { status: 200, body: { status: 'NO_DATA', alerts: [] } };
      return null;
    };
    renderPage();

    expect(await screen.findByText(/Security Reader role/)).toBeInTheDocument();
    expect(screen.queryByText('No active Defender alerts.')).toBeNull();
  });
});
