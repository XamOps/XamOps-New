import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { describe, it, expect, vi, beforeEach } from 'vitest';

const apiFetchJson = vi.fn();
vi.mock('../../../utils/apiClient', () => ({ apiFetchJson: (...a: unknown[]) => apiFetchJson(...a) }));
vi.mock('../../../contexts/AccountContext', () => ({ useAccounts: () => ({ selectedAccountIds: ['904f8213-cabb-4591-b6e4-2cb80ac93158'] }) }));
vi.mock('../../../contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }));

import SreIncidentsPage from '../SreIncidentsPage';
import SreIncidentDetailPage from '../SreIncidentDetailPage';

const incident = {
  id: 7, accountId: 42, title: 'CPU usage above 90%', severity: 'CRITICAL', state: 'OPEN',
  openedAt: '2026-12-24T10:00:00Z', instanceIds: ['i-web-1'],
  timeline: [{ ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'CPU 96% on i-web-1' }],
};

describe('SRE pages', () => {
  beforeEach(() => apiFetchJson.mockReset());

  it('lists incidents for the selected account with the probable cause', async () => {
    apiFetchJson.mockResolvedValue({
      items: [{ incident, investigation: { status: 'DONE', probableCause: 'A cron job saturated CPU.', confidence: 'MEDIUM' } }],
      page: 0, size: 25, total: 1,
    });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);

    await waitFor(() => expect(screen.getByText('A cron job saturated CPU.')).toBeTruthy());
    expect(screen.getByText('Done, medium confidence')).toBeTruthy();
    expect(apiFetchJson.mock.calls[0][0]).toBe('/api/xamai/sre/incidents?accountId=904f8213-cabb-4591-b6e4-2cb80ac93158&page=0');
  });

  it('filters by state', async () => {
    apiFetchJson.mockResolvedValue({ items: [], page: 0, size: 25, total: 0 });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);
    await waitFor(() => expect(screen.getByText(/No incidents for this account/)).toBeTruthy());

    fireEvent.click(screen.getByRole('tab', { name: 'Open' }));

    await waitFor(() => expect(apiFetchJson.mock.calls[apiFetchJson.mock.calls.length - 1][0]).toContain('state=OPEN'));
  });

  it('shows the investigation report, runbooks and the sources checked', async () => {
    apiFetchJson.mockResolvedValue({
      incident,
      investigation: {
        status: 'DONE', probableCause: 'A cron job saturated CPU.', confidence: 'HIGH',
        report: 'Probable cause: A cron job saturated CPU.\nConfidence: HIGH',
        steps: [{ tool: 'get_host_metrics', arguments: '{}' }, { tool: 'search_logs', arguments: '{}', withheld: true }],
        sources: [{ title: 'SRE runbook - High CPU on a host', section: 'How to check', source: 'x' }],
        protection: 'Azure AI Prompt Shields',
      },
    });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );

    await waitFor(() => expect(screen.getByText('Probable cause')).toBeTruthy());
    expect(screen.getByText(/SRE runbook - High CPU on a host/)).toBeTruthy();
    expect(screen.getByText('Checked 2 sources')).toBeTruthy();
    expect(screen.getByText('(withheld for safety)')).toBeTruthy();
    expect(screen.getByText('Screened by Azure AI Prompt Shields')).toBeTruthy();
    expect(screen.getByText('CPU 96% on i-web-1')).toBeTruthy();
  });

  it('asks for a fresh investigation', async () => {
    apiFetchJson.mockResolvedValue({ incident: { ...incident, state: 'RESOLVED' }, investigation: { status: 'DONE', probableCause: 'x' } });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );
    await waitFor(() => expect(screen.getByText('Investigate again')).toBeTruthy());
    expect(screen.getByText('Investigate again').closest('button')?.hasAttribute('disabled')).toBe(false);

    fireEvent.click(screen.getByText('Investigate again'));

    await waitFor(() => expect(apiFetchJson.mock.calls.some((c) => c[0] === '/api/xamai/sre/incidents/7/investigate' && c[1]?.method === 'POST')).toBe(true));
  });

  it('labels a resolved incident without an investigation as not investigated, not queued', async () => {
    apiFetchJson.mockResolvedValue({
      items: [
        { incident: { ...incident, id: 1, state: 'RESOLVED' }, investigation: null },
        { incident: { ...incident, id: 2, state: 'OPEN' }, investigation: null },
      ],
      page: 0, size: 25, total: 2,
    });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);

    await waitFor(() => expect(screen.getByText('Not investigated')).toBeTruthy());
    expect(screen.getAllByText('Queued')).toHaveLength(1);
  });

  it('offers Investigate on a resolved incident that has none', async () => {
    apiFetchJson.mockResolvedValue({ incident: { ...incident, state: 'RESOLVED' }, investigation: null });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );
    await waitFor(() => expect(screen.getByText(/resolved before XamAI looked at it/)).toBeTruthy());
    expect(screen.getByRole('button', { name: 'Investigate' }).hasAttribute('disabled')).toBe(false);
  });
});
