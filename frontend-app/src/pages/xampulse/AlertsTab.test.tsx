import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { XpIncident } from '../../types/xampulse';

const mocks = vi.hoisted(() => ({
  context: {
    effectiveAccountIds: [1],
    scope: { accountIds: [1], from: '2026-12-07T09:00:00.000Z', to: '2026-12-07T10:00:00.000Z' },
    range: '1h',
    absFrom: null,
    absTo: null,
    link: (path: string) => path,
  },
  useIncidents: vi.fn(),
}));

vi.mock('../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => mocks.context }));
vi.mock('../../hooks/xampulse/useXamPulseQueries', () => ({
  useIncidents: mocks.useIncidents,
  useChannels: vi.fn(),
  useRules: vi.fn(),
  useSilences: vi.fn(),
}));

import { INCIDENT_PAGE_SIZE, IncidentsView } from './AlertsTab';

const incidents: XpIncident[] = Array.from({ length: 25 }, (_, index) => {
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

function view() {
  return (
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={['/xampulse/alerts?view=incidents']}>
        <IncidentsView />
      </MemoryRouter>
    </QueryClientProvider>
  );
}

beforeEach(() => {
  mocks.context.effectiveAccountIds = [1];
  mocks.context.scope = { accountIds: [1], from: '2026-12-07T09:00:00.000Z', to: '2026-12-07T10:00:00.000Z' };
  mocks.context.range = '1h';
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
    expect(screen.getByText('Showing 1–10 of 25 incidents')).toBeInTheDocument();
    expect(screen.getByText('Page 1 of 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Next' })).toBeEnabled();

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getByText('Incident 11')).toBeInTheDocument();
    expect(screen.getByText('Showing 11–20 of 25 incidents')).toBeInTheDocument();
    expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeEnabled();
    expect(mocks.useIncidents).toHaveBeenLastCalledWith(
      { accountIds: [1], from: '2026-12-07T09:00:00.000Z', to: '2026-12-07T10:00:00.000Z' },
      { page: 1, size: 10 },
    );

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(document.querySelectorAll('.xp-grid > .xp-card')).toHaveLength(5);
    expect(screen.getByText('Showing 21–25 of 25 incidents')).toBeInTheDocument();
    expect(screen.getByText('Page 3 of 3')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();

    fireEvent.click(screen.getByRole('button', { name: 'Previous' }));
    expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
  });

  it('returns to page one when the account filter or selected range changes', async () => {
    const rendered = render(view());
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();

    mocks.context.effectiveAccountIds = [2];
    mocks.context.scope = { ...mocks.context.scope, accountIds: [2] };
    rendered.rerender(view());
    await waitFor(() => expect(screen.getByText('Page 1 of 3')).toBeInTheDocument());
    expect(mocks.useIncidents).toHaveBeenLastCalledWith(mocks.context.scope, { page: 0, size: 10 });

    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getByText('Page 2 of 3')).toBeInTheDocument();
    mocks.context.range = '6h';
    mocks.context.scope = { accountIds: [2], from: '2026-12-07T04:00:00.000Z', to: '2026-12-07T10:00:00.000Z' };
    rendered.rerender(view());
    await waitFor(() => expect(screen.getByText('Page 1 of 3')).toBeInTheDocument());
    expect(mocks.useIncidents).toHaveBeenLastCalledWith(mocks.context.scope, { page: 0, size: 10 });
  });
});
