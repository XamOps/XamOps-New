/**
 * One incident list: Alerts > Incidents hands over to Respond › Incidents (SRE) for users who can open SRE when its
 * scope is the one account SRE shows, and keeps its own list otherwise. The other Alerts views (Configure) stay put.
 */
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';

const mocks = vi.hoisted(() => ({
  demo: false,
  access: { loaded: true, sre: true },
  selected: ['111111111111'] as string[],
  context: {
    effectiveAccountIds: [1] as number[],
    sidebarAccountIds: [1] as number[],
    accountsSettled: true,
    scope: { accountIds: [1] as number[], from: '2026-12-07T09:00:00.000Z', to: '2026-12-07T10:00:00.000Z' },
    link: (path: string) => path,
  },
  incidentScopes: [] as number[][],
}));

vi.mock('../../contexts/AccountContext', () => ({ useOptionalAccounts: () => ({ selectedAccountIds: mocks.selected }) }));

vi.mock('../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => mocks.context }));
vi.mock('../../hooks/xampulse/useXamPulseQueries', () => {
  const ok = (data: unknown) => ({ data, isLoading: false, isFetching: false, error: null, refetch: vi.fn() });
  return {
    useIncident: () => ok(undefined),
    useIncidents: (scope: { accountIds: number[] }) => {
      mocks.incidentScopes.push(scope.accountIds);
      return ok({ items: [], page: 0, size: 10, total: 0 });
    },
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
  mocks.selected = ['111111111111'];
  mocks.context.effectiveAccountIds = [1];
  mocks.context.sidebarAccountIds = [1];
  mocks.context.accountsSettled = true;
  mocks.context.scope = { ...mocks.context.scope, accountIds: [1] };
  mocks.incidentScopes = [];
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

  it('keeps the list for every account when several sidebar accounts are selected', () => {
    mocks.selected = ['111111111111', '222222222222'];
    mocks.context.sidebarAccountIds = [1, 2];
    mocks.context.effectiveAccountIds = [1, 2];
    mocks.context.scope = { ...mocks.context.scope, accountIds: [1, 2] };
    renderAt('/xampulse/alerts?view=incidents');
    expect(screen.queryByText(/SRE list/)).not.toBeInTheDocument();
    expect(screen.getByText('No incidents')).toBeInTheDocument();
    expect(mocks.incidentScopes[mocks.incidentScopes.length - 1]).toEqual([1, 2]);
    expect(screen.getByRole('link', { name: 'Respond › Incidents' })).toHaveAttribute('href', '/sre');
  });

  it('keeps the list for an accounts= link when the sidebar selects nothing', () => {
    mocks.selected = [];
    mocks.context.sidebarAccountIds = [];
    mocks.context.effectiveAccountIds = [5, 6];
    mocks.context.scope = { ...mocks.context.scope, accountIds: [5, 6] };
    renderAt('/xampulse/alerts?accounts=5,6');
    expect(screen.queryByText(/SRE list/)).not.toBeInTheDocument();
    expect(mocks.incidentScopes[mocks.incidentScopes.length - 1]).toEqual([5, 6]);
  });

  it('keeps the list when the sidebar account matches no XamPulse account', () => {
    mocks.context.sidebarAccountIds = [];
    mocks.context.effectiveAccountIds = [7];
    mocks.context.scope = { ...mocks.context.scope, accountIds: [7] };
    renderAt('/xampulse/alerts?view=incidents');
    expect(screen.queryByText(/SRE list/)).not.toBeInTheDocument();
    expect(mocks.incidentScopes[mocks.incidentScopes.length - 1]).toEqual([7]);
  });

  it('still opens a linked incident on its SRE page with several accounts selected', () => {
    mocks.selected = ['111111111111', '222222222222'];
    mocks.context.sidebarAccountIds = [1, 2];
    renderAt('/xampulse/alerts?view=incidents&incident=42');
    expect(screen.getByText('SRE incident at /sre/incidents/42')).toBeInTheDocument();
  });

  it('waits for the XamPulse accounts before deciding', () => {
    mocks.context.accountsSettled = false;
    mocks.context.sidebarAccountIds = [];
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
