import { render, screen, waitFor, fireEvent } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { describe, it, expect, vi, beforeEach } from 'vitest';
const apiFetchJson = vi.fn();
vi.mock('../../../utils/apiClient', () => ({ apiFetchJson: (...a: unknown[]) => apiFetchJson(...a) }));
vi.mock('../../../contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }));
import type { KnowledgeEntry, SeenBeforeMatch } from '../knowledgeApi';
import { KnowledgeEntryEditor } from '../KnowledgeEntryEditor';
import { SeenBeforePanel } from '../SeenBeforePanel';
import { TicketKnowledgePanel } from '../TicketKnowledgePanel';
const entry = (extra: Partial<KnowledgeEntry> = {}): KnowledgeEntry => ({
  id: 5, sourceType: 'TICKET', sourceId: 12, category: 'Technical', sourceTitle: 'Login fails', title: 'Login fails after SSO change',
  cause: 'The SSO certificate expired', fix: 'Rotated the certificate', status: 'DRAFT', canReview: true, ...extra,
});
const match: SeenBeforeMatch = {
  entryId: 2, sourceType: 'TICKET', sourceId: 8, occurredAt: '2026-10-01T10:00:00Z', where: 'sso', title: 'SSO broken',
  cause: 'Expired certificate', fix: 'Rotated it', minutesToResolve: 30, why: 'Same category (Technical) and service (sso); 60% of subject words in common',
};
const renderEditor = (e: KnowledgeEntry, onChange = vi.fn()) =>
  render(<MemoryRouter><KnowledgeEntryEditor entry={e} dark={false} onChange={onChange} /></MemoryRouter>);
const lastCall = () => apiFetchJson.mock.calls[apiFetchJson.mock.calls.length - 1];
beforeEach(() => { apiFetchJson.mockReset(); });
describe('KnowledgeEntryEditor', () => {
  it('approves with a POST to the approve URL', async () => {
    const onChange = vi.fn();
    apiFetchJson.mockResolvedValue(entry({ status: 'APPROVED' }));
    renderEditor(entry(), onChange);
    fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
    await waitFor(() => expect(onChange).toHaveBeenCalled());
    expect(lastCall()[0]).toBe('/api/xamai/knowledge/entries/5/approve');
    expect(lastCall()[1].method).toBe('POST');
  });
  it('saves edits with a PUT', async () => {
    apiFetchJson.mockResolvedValue(entry({ edited: true }));
    renderEditor(entry());
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }));
    expect(screen.getByText('28/200')).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Fix'), { target: { value: 'Rotated the certificate and added an expiry alert' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(apiFetchJson).toHaveBeenCalledTimes(1));
    expect(lastCall()[0]).toBe('/api/xamai/knowledge/entries/5');
    expect(lastCall()[1].method).toBe('PUT');
    expect(JSON.parse(lastCall()[1].body)).toEqual({
      title: 'Login fails after SSO change', cause: 'The SSO certificate expired', fix: 'Rotated the certificate and added an expiry alert',
    });
  });
  it('rejects with an optional note', async () => {
    apiFetchJson.mockResolvedValue(entry({ status: 'REJECTED' }));
    renderEditor(entry());
    fireEvent.click(screen.getByRole('button', { name: 'Reject' }));
    fireEvent.change(screen.getByLabelText('Rejection note'), { target: { value: 'Wrong cause' } });
    fireEvent.click(screen.getByRole('button', { name: 'Confirm reject' }));
    await waitFor(() => expect(apiFetchJson).toHaveBeenCalledTimes(1));
    expect(lastCall()[0]).toBe('/api/xamai/knowledge/entries/5/reject');
    expect(lastCall()[1].method).toBe('POST');
    expect(JSON.parse(lastCall()[1].body)).toEqual({ note: 'Wrong cause' });
  });
  it("shows the server's reason when an action is refused", async () => {
    apiFetchJson.mockImplementation(() => Promise.reject(new Error('HTTP 409: {"error":"This entry was changed by someone else. Reload it and try again."}')));
    renderEditor(entry());
    fireEvent.click(screen.getByRole('button', { name: 'Approve' }));
    expect((await screen.findByRole('alert')).textContent).toBe('This entry was changed by someone else. Reload it and try again.');
  });
  it('is read-only without review rights', () => {
    renderEditor(entry({ canReview: false }));
    expect(screen.getByText('The SSO certificate expired')).toBeTruthy();
    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });
  it('says XamAI is drafting and offers nothing while pending', () => {
    renderEditor(entry({ status: 'PENDING', cause: null, fix: null }));
    expect(screen.getByText('XamAI is drafting…')).toBeTruthy();
    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });
  it('lets a reviewer write a failed draft by hand', () => {
    renderEditor(entry({ status: 'FAILED', cause: null, fix: null, error: 'XamAI could not draft this entry.' }));
    expect(screen.getByText('XamAI could not draft this entry.')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Write cause and fix' }));
    expect(screen.getByLabelText('Cause')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Save and approve' })).toBeTruthy();
  });
});
describe('SeenBeforePanel', () => {
  it('renders nothing without matches', () => {
    const { container } = render(<MemoryRouter><SeenBeforePanel matches={[]} dark={false} /></MemoryRouter>);
    expect(container.innerHTML).toBe('');
  });
});
describe('TicketKnowledgePanel', () => {
  const panel = () => render(<MemoryRouter><TicketKnowledgePanel ticketId="12" /></MemoryRouter>);
  it('renders the entry and the matches', async () => {
    apiFetchJson.mockResolvedValue({ entry: entry(), seenBefore: [match] });
    panel();
    expect(await screen.findByText(/Why it matched: Same category \(Technical\)/)).toBeTruthy();
    expect(screen.getByText(/This also happened on .* on sso; cause: Expired certificate; fixed by: Rotated it; took 30m/)).toBeTruthy();
    expect(screen.getByRole('link', { name: 'Open the earlier ticket: SSO broken' }).getAttribute('href')).toBe('/ticket-detail?id=8');
    expect(screen.getByRole('button', { name: 'Approve' })).toBeTruthy();
    expect(apiFetchJson.mock.calls[0][0]).toBe('/api/xamai/knowledge/tickets/12');
  });
  it('hides review buttons when canReview is false', async () => {
    apiFetchJson.mockResolvedValue({ entry: entry({ canReview: false }), seenBefore: [match] });
    panel();
    expect(await screen.findByText('The SSO certificate expired')).toBeTruthy();
    expect(screen.queryAllByRole('button')).toHaveLength(0);
  });
  it('hides itself on error', async () => {
    apiFetchJson.mockImplementation(() => Promise.reject(new Error('HTTP 404: {"error":"Not found"}')));
    const { container } = panel();
    await waitFor(() => expect(apiFetchJson).toHaveBeenCalled());
    expect(container.innerHTML).toBe('');
  });
  it('hides itself on an empty response', async () => {
    apiFetchJson.mockResolvedValue({ entry: null, seenBefore: [] });
    const { container } = panel();
    await waitFor(() => expect(apiFetchJson).toHaveBeenCalled());
    expect(container.innerHTML).toBe('');
  });
});
