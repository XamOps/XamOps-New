import { render, screen, waitFor, fireEvent, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { describe, it, expect, vi, beforeEach } from 'vitest';
const apiFetchJson = vi.fn();
vi.mock('../../../utils/apiClient', () => ({ apiFetchJson: (...a: unknown[]) => apiFetchJson(...a) }));
vi.mock('../../../contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }));
vi.mock('../../../hooks/xampulse/useXamPulseQueries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../../hooks/xampulse/useXamPulseQueries')>()),
  useXpAccounts: () => ({ data: [{ cloudAccountId: 42, name: 'Prod', state: 'CONNECTED', demo: false }] }),
  useHostSummary: () => ({ data: undefined, isLoading: true, error: null }),
}));
import SreIncidentDetailPage from '../SreIncidentDetailPage';
import SreKnowledgeReviewPage from '../SreKnowledgeReviewPage';
import { knowledgeDate } from '../../../components/Knowledge/knowledgeModel';
const incident = {
  id: 7, accountId: 42, title: 'CPU usage above 90%', severity: 'CRITICAL', state: 'RESOLVED',
  openedAt: '2026-12-24T10:00:00Z', resolvedAt: '2026-12-24T10:40:00Z', instanceIds: ['i-web-1'],
  timeline: [{ ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'CPU 96% on i-web-1' }],
};
const entry = (extra: Record<string, unknown> = {}) => ({
  id: 11, sourceType: 'INCIDENT', sourceId: 7, accountId: 42, sourceTitle: 'CPU usage above 90%', title: 'Cron job saturates CPU',
  cause: 'A nightly cron job', fix: 'Moved it to 03:00', status: 'APPROVED', canReview: true, ...extra,
});
const match = {
  entryId: 3, sourceType: 'INCIDENT', sourceId: 2, occurredAt: '2026-11-02T09:30:00Z', where: 'web-1', title: 'CPU usage above 90%',
  cause: 'A cron job saturated CPU', fix: 'Moved the job to off-peak hours', minutesToResolve: 42,
  why: 'Same alert (pre:cpu_high) on the same host (web-1)', matchedOn: ['alert:pre:cpu_high', 'host:i-web-1'],
};
/** Answers the incident read, the knowledge read, and anything else with `other`. */
const serve = (knowledge: unknown) => {
  apiFetchJson.mockImplementation((url: string) => {
    if (String(url).startsWith('/api/xamai/knowledge/incidents/')) return Promise.resolve(knowledge);
    return Promise.resolve({ incident, investigation: { status: 'DONE', probableCause: 'x' } });
  });
};
const detail = () => render(
  <MemoryRouter initialEntries={['/sre/incidents/7']}>
    <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
  </MemoryRouter>,
);
beforeEach(() => { apiFetchJson.mockReset(); });
describe('incident knowledge', () => {
  it('shows Seen before with the sentence when the knowledge URL returns a match', async () => {
    serve({ entry: null, seenBefore: [match] });
    detail();
    const region = within(await screen.findByRole('region', { name: 'Seen before' }));
    expect(region.getByText(
      `This also happened on ${knowledgeDate(match.occurredAt)} on web-1; cause: A cron job saturated CPU; fixed by: Moved the job to off-peak hours; took 42m`,
    )).toBeTruthy();
    expect(region.getByText('Why it matched: Same alert (pre:cpu_high) on the same host (web-1)')).toBeTruthy();
    expect(apiFetchJson.mock.calls.some((c) => c[0] === '/api/xamai/knowledge/incidents/7')).toBe(true);
  });
  it('marks Fix done for an approved entry and shows the cause and fix', async () => {
    serve({ entry: entry(), seenBefore: [] });
    detail();
    const region = within(await screen.findByRole('region', { name: 'Cause and fix' }));
    expect(region.getByText('XamAI drafts the cause and fix a few minutes after an incident resolves.')).toBeTruthy();
    expect(region.getByText('Moved it to 03:00')).toBeTruthy();
    expect(within(screen.getByRole('list', { name: 'Progress' })).getByLabelText('Fix: done')).toBeTruthy();
  });
  it('marks Fix current for a draft', async () => {
    serve({ entry: entry({ status: 'DRAFT' }), seenBefore: [] });
    detail();
    await screen.findByRole('region', { name: 'Cause and fix' });
    expect(within(screen.getByRole('list', { name: 'Progress' })).getByLabelText('Fix: current')).toBeTruthy();
  });
  it('renders nothing for a malformed knowledge response', async () => {
    serve({ incident, investigation: null });
    detail();
    await screen.findByRole('list', { name: 'Progress' });
    await waitFor(() => expect(apiFetchJson.mock.calls.some((c) => String(c[0]).startsWith('/api/xamai/knowledge/'))).toBe(true));
    expect(screen.queryByRole('region', { name: 'Seen before' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'Cause and fix' })).toBeNull();
    expect(within(screen.getByRole('list', { name: 'Progress' })).getByLabelText('Fix: not available yet')).toBeTruthy();
  });
});
describe('knowledge review page', () => {
  const page = () => render(<MemoryRouter><SreKnowledgeReviewPage /></MemoryRouter>);
  it('sends status=DRAFT by default and lists drafts', async () => {
    apiFetchJson.mockResolvedValue({ items: [entry({ status: 'DRAFT' })], page: 0, size: 25, total: 1 });
    page();
    expect(await screen.findByText('A nightly cron job')).toBeTruthy();
    expect(apiFetchJson.mock.calls[0][0]).toBe('/api/xamai/knowledge/entries?status=DRAFT&page=0');
    expect(screen.getByRole('tab', { name: 'To review' }).getAttribute('aria-selected')).toBe('true');
    expect(screen.getByRole('link', { name: 'CPU usage above 90%' }).getAttribute('href')).toBe('/sre/incidents/7');
    expect(screen.getByRole('link', { name: /Back to incidents/ }).getAttribute('href')).toBe('/sre');
  });
  it('approves a draft with a POST to its approve URL', async () => {
    apiFetchJson.mockImplementation((url: string) => Promise.resolve(String(url).endsWith('/approve')
      ? entry({ status: 'APPROVED', reviewedBy: 'alice' })
      : { items: [entry({ status: 'DRAFT' })], page: 0, size: 25, total: 1 }));
    page();
    const row = within(await screen.findByRole('listitem', { name: 'CPU usage above 90%' }));
    fireEvent.click(row.getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(row.getByText(/Approved by alice/)).toBeTruthy());
    const call = apiFetchJson.mock.calls.find((c) => c[0] === '/api/xamai/knowledge/entries/11/approve');
    expect(call?.[1].method).toBe('POST');
  });
  it('filters by tab and type', async () => {
    apiFetchJson.mockResolvedValue({ items: [], page: 0, size: 25, total: 0 });
    page();
    await screen.findByText('Nothing here.');
    fireEvent.click(screen.getByRole('tab', { name: 'Not drafted' }));
    await waitFor(() => expect(apiFetchJson.mock.calls[apiFetchJson.mock.calls.length - 1][0])
      .toBe('/api/xamai/knowledge/entries?status=PENDING%2CSKIPPED%2CFAILED&page=0'));
    fireEvent.change(screen.getByLabelText('Type'), { target: { value: 'TICKET' } });
    await waitFor(() => expect(apiFetchJson.mock.calls[apiFetchJson.mock.calls.length - 1][0])
      .toBe('/api/xamai/knowledge/entries?status=PENDING%2CSKIPPED%2CFAILED&type=TICKET&page=0'));
  });
  it('pages through entries', async () => {
    apiFetchJson.mockResolvedValue({ items: [entry({ status: 'DRAFT' })], page: 0, size: 25, total: 30 });
    page();
    fireEvent.click(await screen.findByRole('button', { name: 'Next' }));
    await waitFor(() => expect(apiFetchJson.mock.calls[apiFetchJson.mock.calls.length - 1][0]).toBe('/api/xamai/knowledge/entries?status=DRAFT&page=1'));
  });
});
