import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { RECENT_ERRORS_PREVIEW, RecentErrors } from './RecentErrors';
import type { XpLogRow } from '../../../types/xampulse';
afterEach(cleanup);

const TRACE = 'Error fetching metric map: I/O error\nat org.springframework.web.client.RestTemplate.createResourceAccessException(RestTemplate.java:760)';
// Distinct messages: lines that differ only in their numbers fold into one (see the repeats test).
const row = (i: number, body = `line ${String.fromCharCode(97 + i)}`): XpLogRow => ({
  id: `r${i}`, ts: '2026-12-02T18:10:57Z', accountId: 1, region: 'ap-south-1', instanceId: 'i-1', service: 'app', source: 'file', severity: 'ERROR', body, attrs: {},
});
const renderCard = (rows: XpLogRow[]) => render(<MemoryRouter><RecentErrors rows={rows} logsLink="/xampulse/logs?q=x" /></MemoryRouter>);

describe('RecentErrors', () => {
  it('shows only the newest few in the card and every line in the side panel', () => {
    const rows = Array.from({ length: 12 }, (_, i) => row(i));
    renderCard(rows);
    const card = screen.getByRole('heading', { name: 'Recent errors' }).closest('section')!;
    expect(within(card).getAllByRole('listitem')).toHaveLength(RECENT_ERRORS_PREVIEW);
    expect(screen.getByText(`Showing the newest ${RECENT_ERRORS_PREVIEW} of 12`)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'View all 12' }));
    const panel = screen.getByRole('dialog', { name: 'Recent errors' });
    expect(within(panel).getAllByRole('listitem')).toHaveLength(12);
    expect(within(panel).getByRole('link', { name: 'Open in Logs' })).toHaveAttribute('href', '/xampulse/logs?q=x');
  });

  it('lets a long line be expanded to its full text in the panel', () => {
    renderCard([row(1, TRACE)]);
    fireEvent.click(screen.getByRole('button', { name: 'View full lines' }));
    const panel = screen.getByRole('dialog', { name: 'Recent errors' });
    const toggle = within(panel).getByRole('button', { name: 'Show full line' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    fireEvent.click(toggle);
    expect(within(panel).getByRole('button', { name: 'Show less' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('folds repeats of one kind of line into one with a count, and leaves out the prefix the app wrote', () => {
    const body = (i: number) => `2026-12-02 18:10:5${i}.304 [NO-TENANT] [main] ERROR c.x.cloud.MetricService - Error fetching metric map for account ${i}`;
    renderCard([row(0, body(7)), row(1, body(6)), row(2, body(5)), row(3, 'disk full')]);
    const card = screen.getByRole('heading', { name: 'Recent errors' }).closest('section')!;
    const items = within(card).getAllByRole('listitem');
    expect(items).toHaveLength(2);
    expect(items[0]).toHaveTextContent('×3 lines like this');
    expect(within(items[0]).getByText('MetricService')).toHaveAttribute('title', 'c.x.cloud.MetricService');
    expect(items[0]).toHaveTextContent(/MetricService Error fetching metric map for account 7$/);
    expect(items[0]).not.toHaveTextContent('NO-TENANT');
    // All four lines are in the card, so there is nothing more to say about how many are shown.
    expect(screen.queryByText(/Showing the newest/)).toBeNull();
    expect(screen.getByRole('button', { name: 'View full lines' })).toBeInTheDocument();
  });

  it('says so when there are no errors', () => {
    renderCard([]);
    expect(screen.getByText('No warnings or errors in this range.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /View/ })).toBeNull();
  });
});
