/**
 * One incident list: Alerts > Incidents hands over to Respond › Incidents (SRE) for users who can open SRE, and keeps
 * its own list for everyone else. The other Alerts views (Configure) stay where they are.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';

const mocks = vi.hoisted(() => ({
  demo: false,
  access: { loaded: true, sre: true },
  context: {
    effectiveAccountIds: [1],
    scope: { accountIds: [1], from: '2026-12-07T09:00:00.000Z', to: '2026-12-07T10:00:00.000Z' },
    link: (path: string) => path,
  },
}));

vi.mock('../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => mocks.context }));
vi.mock('../../hooks/xampulse/useXamPulseQueries', () => {
  const ok = (data: unknown) => ({ data, isLoading: false, isFetching: false, error: null, refetch: vi.fn() });
  return {
    useIncident: () => ok(undefined),
    useIncidents: () => ok({ items: [], page: 0, size: 10, total: 0 }),
    useHostNames: () => ok({}),
    useChannels: () => ok([]),
    useRules: () => ok([]),
    useSilences: () => ok([]),
    useAlertRecipients: () => ok([]),
  };
});
vi.mock('../../components/XamPulse/alerts/PredefinedAlerts', () => ({ PredefinedAlerts: () => null }));
vi.mock('../../api/xampulseApi', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../api/xampulseApi')>()),
  isXpDemo: () => mocks.demo,
}));
vi.mock('../../contexts/AuthContext', () => ({ useAuth: () => ({ hasAnyRole: () => true, userProfile: { email: 'a@b.c' } }) }));
vi.mock('../../contexts/XamTabAccessContext', () => ({
  useXamTabAccess: () => ({
    loaded: mocks.access.loaded,
    gate: {
      isModuleAllowed: (m: string) => m !== 'sre' || mocks.access.sre,
      isTabAllowed: (k: string) => k !== 'sre-dashboard' || mocks.access.sre,
    },
  }),
}));

import AlertsTab from './AlertsTab';

const Where: React.FC<{ label: string }> = ({ label }) => {
  const location = useLocation();
  return <p>{label} at {location.pathname}{location.search}</p>;
};

const renderAt = (url: string) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <MemoryRouter initialEntries={[url]}>
      <Routes>
        <Route path="/xampulse/alerts" element={<AlertsTab />} />
        <Route path="/sre" element={<Where label="SRE list" />} />
        <Route path="/sre/incidents/:id" element={<Where label="SRE incident" />} />
      </Routes>
    </MemoryRouter>
  </QueryClientProvider>,
);

beforeEach(() => {
  mocks.demo = false;
  mocks.access = { loaded: true, sre: true };
});
afterEach(cleanup);

describe('Alerts > Incidents', () => {
  it('sends an old /xampulse/alerts bookmark to Respond › Incidents', () => {
    renderAt('/xampulse/alerts');
    expect(screen.getByText('SRE list at /sre')).toBeInTheDocument();
  });

  it('sends the Incidents view to Respond › Incidents', () => {
    renderAt('/xampulse/alerts?view=incidents&xpAccount=3&range=24h');
    expect(screen.getByText('SRE list at /sre')).toBeInTheDocument();
  });

  it('opens a linked incident on its own SRE page', () => {
    renderAt('/xampulse/alerts?view=incidents&incident=42&xpAccount=3');
    expect(screen.getByText('SRE incident at /sre/incidents/42')).toBeInTheDocument();
  });

  it('keeps the Incidents list for a user who cannot open SRE', () => {
    mocks.access.sre = false;
    renderAt('/xampulse/alerts?view=incidents');
    expect(screen.getByText('No incidents')).toBeInTheDocument();
    expect(screen.queryByText(/SRE list/)).not.toBeInTheDocument();
  });

  it('keeps the Incidents list in demo mode, which SRE has no data for', () => {
    mocks.demo = true;
    renderAt('/xampulse/alerts?view=incidents');
    expect(screen.getByText('No incidents')).toBeInTheDocument();
  });

  it('waits for the access profile before deciding', () => {
    mocks.access.loaded = false;
    renderAt('/xampulse/alerts?view=incidents');
    expect(screen.queryByText(/SRE list/)).not.toBeInTheDocument();
    expect(screen.queryByText('No incidents')).not.toBeInTheDocument();
  });

  it.each([
    ['silences', 'Silence alerts for a while'],
    ['channels', 'No channels yet.'],
  ])('leaves the %s view where it is', (view, text) => {
    renderAt(`/xampulse/alerts?view=${view}&xpAccount=3`);
    expect(screen.getByText(text)).toBeInTheDocument();
    expect(screen.queryByText(/SRE list/)).not.toBeInTheDocument();
  });

  it('leaves the rules view where it is', () => {
    renderAt('/xampulse/alerts?view=rules');
    expect(screen.getByText('Your rules')).toBeInTheDocument();
  });
});
