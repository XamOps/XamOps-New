import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import AnalyticsEventsTable from '../AnalyticsEventsTable';

afterEach(() => vi.unstubAllGlobals());
const ev = (id: number, over: Record<string, unknown> = {}) => ({
  id, occurredAt: '2026-12-22T13:13:00Z', groupId: 'g1', groupKey: 'ap-south-1/web', eventType: 'INTERRUPTION_WARNING',
  outcome: `Event ${id}`, instanceId: `i-${id}`, instanceType: 'c5a.large', zone: 'ap-south-1a', lifecycle: 'spot', source: 'EVENT', ...over,
});
const pageBody = (page: number, total: number, over: Record<string, unknown> = {}) => ({
  page, size: 100, total, capped: false,
  items: Array.from({ length: Math.min(100, total - page * 100) }, (_, i) => ev(page * 100 + i + 1)), ...over,
});
describe('AnalyticsEventsTable', () => {
  it('loads the events 100 a request, shows 25 a page with Previous and Next, and says how many it loaded', async () => {
    const fx = installFetch([
      { match: /analytics\/events\?.*page=0/, responses: [{ body: pageBody(0, 137) }] },
      { match: /analytics\/events\?.*page=1/, responses: [{ body: pageBody(1, 137) }] },
    ]);
    renderWithProviders(<AnalyticsEventsTable accountId={7} from="2026-11-24" to="2026-12-23" />);
    expect(await screen.findByText('Showing 1 to 25 of 137')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeDisabled();
    expect(fx.calls[0].url).toMatch(/size=100/);
    expect(fx.calls.length).toBe(2);
    await userEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(await screen.findByText('Showing 26 to 50 of 137')).toBeInTheDocument();
    expect(screen.getByText('Event 26')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Previous' })).toBeEnabled();
  });
  it('disables Next on the last page, shows IST times, mutes unrecorded values and notes the cap', async () => {
    installFetch([{ match: /analytics\/events/, responses: [{ body: {
      page: 0, size: 100, total: 2, capped: true,
      items: [ev(1, { instanceType: 'Type not recorded' }), ev(2, { eventType: 'LAUNCH_FAILED', instanceId: null, instanceType: 'No instance (launch failed)' })],
    } }] }]);
    renderWithProviders(<AnalyticsEventsTable accountId={7} from="2026-12-01" to="2026-12-23" />);
    expect(await screen.findByText('Showing 1 to 2 of 2')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Next' })).toBeDisabled();
    expect(screen.getAllByText(/18:43 IST/).length).toBe(2);
    expect(screen.getByText('Type not recorded')).toHaveClass('italic');
    expect(screen.getByText('No instance (launch failed)')).toHaveClass('italic');
    expect(screen.getByText(/newest 2000/)).toBeInTheDocument();
  });
  it('filters by group and event type, searches, and exports exactly the rows shown (with formula cells defused)', async () => {
    const blobs: string[] = [];
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    URL.createObjectURL = ((b: Blob) => { void b.text().then(t => blobs.push(t)); return 'blob:e'; }) as typeof URL.createObjectURL;
    URL.revokeObjectURL = (() => undefined) as typeof URL.revokeObjectURL;
    installFetch([{ match: /analytics\/events/, responses: [{ body: { page: 0, size: 100, total: 3, capped: false, items: [
      ev(1, { groupKey: 'ap-south-1/web' }),
      ev(2, { groupKey: 'ap-south-1/api', eventType: 'LAUNCH_FAILED', outcome: '=cmd|calc' }),
      ev(3, { groupKey: 'ap-south-1/api' }),
    ] } }] }]);
    renderWithProviders(<AnalyticsEventsTable accountId={7} from="2026-12-01" to="2026-12-23" />);
    await screen.findByText('Showing 1 to 3 of 3');
    await userEvent.selectOptions(screen.getByLabelText('Group'), 'ap-south-1/api');
    expect(await screen.findByText('Showing 1 to 2 of 2')).toBeInTheDocument();
    await userEvent.selectOptions(screen.getByLabelText('Event'), 'LAUNCH_FAILED');
    expect(await screen.findByText('Showing 1 to 1 of 1')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Export CSV' }));
    await vi.waitFor(() => expect(blobs.length).toBe(1));
    expect(blobs[0]).toContain("'=cmd|calc");
    expect(blobs[0].split('\r\n')).toHaveLength(2);
    await userEvent.selectOptions(screen.getByLabelText('Event'), '');
    await userEvent.selectOptions(screen.getByLabelText('Group'), '');
    await userEvent.type(screen.getByRole('searchbox'), 'i-3');
    expect(await screen.findByText('Showing 1 to 1 of 1')).toBeInTheDocument();
    expect(screen.getByText('3 events loaded.')).toBeInTheDocument();
  });
  it('says there are no events, and offers Retry on an error', async () => {
    installFetch([{ match: /analytics\/events/, responses: [{ body: pageBody(0, 0) }] }]);
    const { unmount } = renderWithProviders(<AnalyticsEventsTable accountId={7} from="2026-12-01" to="2026-12-23" />);
    expect(await screen.findByText('No events in this range.')).toBeInTheDocument();
    unmount();
    installFetch([{ match: /analytics\/events/, responses: [{ status: 500, body: { code: 'INTERNAL' } }] }]);
    renderWithProviders(<AnalyticsEventsTable accountId={7} from="2026-12-01" to="2026-12-23" />);
    expect(await screen.findByText("Couldn't load the events.")).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });
  it('F12: clicking an event opens its full details and clicking again closes them', async () => {
    installFetch([{ match: /analytics\/events/, responses: [{ body: pageBody(0, 2) }] }]);
    renderWithProviders(<AnalyticsEventsTable accountId={7} from="2026-12-01" to="2026-12-23" />);
    await screen.findByText('Showing 1 to 2 of 2');
    expect(screen.queryByRole('region', { name: 'Event details' })).not.toBeInTheDocument();
    const btn = screen.getByRole('button', { name: /Details of Event 1 at/ });
    await userEvent.click(btn);
    expect(btn).toHaveAttribute('aria-expanded', 'true');
    const details = screen.getByRole('region', { name: 'Event details' });
    expect(details).toHaveTextContent('INTERRUPTION_WARNING');
    expect(details).toHaveTextContent('i-1');
    expect(details).toHaveTextContent('spot');
    expect(details).toHaveTextContent('EVENT');
    await userEvent.click(screen.getAllByText('Event 2')[0]);
    expect(screen.getAllByRole('region', { name: 'Event details' })).toHaveLength(1);
    expect(screen.getByRole('region', { name: 'Event details' })).toHaveTextContent('i-2');
    await userEvent.click(screen.getAllByText('Event 2')[0]);
    expect(screen.queryByRole('region', { name: 'Event details' })).not.toBeInTheDocument();
  });
});
