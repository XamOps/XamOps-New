import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { XpIncident } from '../../types/xampulse';

const mocks = vi.hoisted(() => ({
  context: {
    effectiveAccountIds: [1],
    sidebarAccountIds: [] as number[],
    accountsSettled: true,
    scope: { accountIds: [1], from: '2026-12-07T09:00:00.000Z', to: '2026-12-07T10:00:00.000Z' },
    range: '1h',
    absFrom: null,
    absTo: null,
    link: (path: string) => path,
  },
  useIncident: vi.fn(),
  useIncidents: vi.fn(),
  useHostNames: vi.fn(),
}));

vi.mock('../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => mocks.context }));
vi.mock('../../hooks/xampulse/useXamPulseQueries', () => ({
  useIncident: mocks.useIncident,
  useIncidents: mocks.useIncidents,
  useHostNames: mocks.useHostNames,
  useChannels: vi.fn(),
  useRules: vi.fn(),
  useSilences: vi.fn(),
}));

import { INCIDENT_PAGE_SIZE, IncidentsView } from './AlertsTab';

const incidents: XpIncident[] = Array.from({ length: 45 }, (_, index) => {
  const id = index + 1;
  return {
    id,
    accountId: 1,
    title: `Incident ${id}`,
    severity: 'HIGH',
    state: 'OPEN',
    openedAt: new Date(Date.UTC(2026, 11, 7, 10, 0, 0) - id * 1_000).toISOString(),
    ruleIds: id % 2 === 0 ? [id] : [],
    instanceIds: [`i-${id}`],
    summary: `Summary ${id}`,
    timeline: [],
  };
});

function view(entry = '/xampulse/alerts?view=incidents') {
  return (
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={[entry]}>
        <IncidentsView />
      </MemoryRouter>
    </QueryClientProvider>
  );
}

beforeEach(() => {
  mocks.context.effectiveAccountIds = [1];
  mocks.context.scope = { accountIds: [1], from: '2026-12-07T09:00:00.000Z', to: '2026-12-07T10:00:00.000Z' };
  mocks.context.range = '1h';
  mocks.useIncident.mockReset().mockReturnValue({ data: undefined, isLoading: false, error: null });
  mocks.useHostNames.mockReset().mockReturnValue({ data: { 'i-2': 'web-prod-2' } });
  mocks.useIncidents.mockReset().mockImplementation((_scope: unknown, params: { page?: number; size?: number } = {}) => {
    const page = params.page ?? 0;
    const size = params.size ?? INCIDENT_PAGE_SIZE;
    return {
      data: { items: incidents.slice(page * size, (page + 1) * size), page, size, total: incidents.length },
      isLoading: false,
      isFetching: false,
      error: null,
      refetch: vi.fn(),
    };
  });
});

afterEach(cleanup);

describe('Incidents pagination', () => {
  it('shows ten incidents and navigates with correct positions and boundaries', () => {
    render(view());

    expect(document.querySelectorAll('.xp-grid > .xp-card')).toHaveLength(10);
    expect(screen.getByText('Incident 1')).toBeInTheDocument();
    expect(screen.queryByText('Incident 11')).not.toBeInTheDocument();
    expect(screen.getByText('Showing 1–10 of 45 incidents')).toBeInTheDocument();
    expect(screen.getByText('Page 1 of 5')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Next' })).toBeEnabled();

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getByText('Incident 11')).toBeInTheDocument();
    expect(screen.getByText('Showing 11–20 of 45 incidents')).toBeInTheDocument();
    expect(screen.getByText('Page 2 of 5')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeEnabled();
    expect(mocks.useIncidents).toHaveBeenLastCalledWith({ accountIds: [1] }, { page: 1, size: 10 });

    fireEvent.click(screen.getByRole('button', { name: 'Previous' }));
    expect(screen.getByText('Page 1 of 5')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled();

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(document.querySelectorAll('.xp-grid > .xp-card')).toHaveLength(5);
    expect(screen.getByText('Incident 41')).toBeInTheDocument();
    expect(screen.getByText('Showing 41–45 of 45 incidents')).toBeInTheDocument();
    expect(screen.getByText('Page 5 of 5')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeEnabled();
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
  });

  it('loads a linked incident outside the first page and selected time range', () => {
    const linked: XpIncident = {
      id: 99,
      accountId: 1,
      title: 'Linked incident 99',
      severity: 'HIGH',
      state: 'OPEN',
      openedAt: '2026-12-01T10:00:00.000Z',
      ruleIds: [],
      instanceIds: ['i-99'],
      summary: 'Outside the selected time range',
      timeline: [{ ts: '2026-12-01T10:01:00.000Z', kind: 'FIRING', text: 'Linked incident fired again' }],
    };
    mocks.useIncident.mockImplementation((id: number | null) => ({
      data: id === linked.id ? linked : undefined,
      isLoading: false,
      error: null,
    }));

    render(view('/xampulse/alerts?view=incidents&incident=99'));

    expect(mocks.useIncident).toHaveBeenLastCalledWith(99);
    expect(mocks.useIncidents).toHaveBeenLastCalledWith({ accountIds: [1] }, { page: 0, size: 10 });
    expect(screen.getByText('Linked incident 99')).toBeInTheDocument();
    expect(screen.getByText('Linked incident 99 is outside the current page.')).toBeInTheDocument();
    expect(screen.getByText('Linked incident fired again')).toBeInTheDocument();
    const card = screen.getByText('Linked incident 99').closest('.xp-card');
    expect(card).not.toBeNull();
    expect(within(card as HTMLElement).getByRole('button', { name: 'Timeline' })).toHaveAttribute('aria-expanded', 'true');
    expect(within(card as HTMLElement).getByRole('button', { name: 'Acknowledge' })).toBeEnabled();
    expect(document.querySelectorAll('.xp-grid > .xp-card')).toHaveLength(10);
    expect(screen.getByText('Showing 1–10 of 45 incidents')).toBeInTheDocument();
  });

  it('returns to page one when the account filter changes', async () => {
    const rendered = render(view());
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getByText('Page 2 of 5')).toBeInTheDocument();
    mocks.context.effectiveAccountIds = [2];
    mocks.context.scope = { ...mocks.context.scope, accountIds: [2] };
    rendered.rerender(view());
    await waitFor(() => expect(screen.getByText('Page 1 of 5')).toBeInTheDocument());
    expect(mocks.useIncidents).toHaveBeenLastCalledWith({ accountIds: [2] }, { page: 0, size: 10 });
  });
});

describe('One incident list', () => {
  it('lists incidents whatever the selected time range, so an older open incident is not hidden', () => {
    mocks.context.range = '6h';
    mocks.context.scope = { accountIds: [1], from: '2026-12-07T04:00:00.000Z', to: '2026-12-07T10:00:00.000Z' };
    render(view());
    const [scope] = mocks.useIncidents.mock.calls[mocks.useIncidents.mock.calls.length - 1];
    expect(scope).toEqual({ accountIds: [1] });
    expect(screen.getByRole('link', { name: 'Respond › Incidents' })).toHaveAttribute('href', '/sre');
  });

  it('shows host names first with the instance id beside them', () => {
    render(view());
    const link = screen.getByRole('link', { name: /web-prod-2/ });
    expect(link).toHaveTextContent('web-prod-2 i-2');
  });

});
