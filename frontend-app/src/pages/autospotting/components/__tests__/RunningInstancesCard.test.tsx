import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import RunningInstancesCard from '../RunningInstancesCard';

afterEach(() => vi.unstubAllGlobals());
const NOW = new Date('2026-12-23T12:00:00Z');
const insights = (buckets: Array<{ at: string; spot: number; onDemand: number }>) => ({
  from: '2026-12-22', to: '2026-12-23', hasEvents: true, eventsDelivered: true, truncated: false, spotShare: null, spotHours: 0, onDemandHours: 0,
  fallback: { count: 0, hours: 0 }, days: [], buckets, bucketMinutes: 15, heatmap: [], mix: [], groups: [], events: [],
  spotLaunches: 0, launchFailures: 0, successRate: null, groupSeries: [], cost: null,
});

describe('RunningInstancesCard', () => {
  it('shows stacked Spot and On-Demand areas, trimmed to the last 24 hours, with the Spot share', async () => {
    installFetch([{ match: /\/accounts\/7\/analytics\/insights/, responses: [{ body: insights([
      { at: '2026-12-22T01:00:00Z', spot: 9, onDemand: 9 },
      { at: '2026-12-23T08:00:00Z', spot: 2, onDemand: 0 },
      { at: '2026-12-23T08:15:00Z', spot: 1, onDemand: 1 },
      { at: '2026-12-23T08:30:00Z', spot: 3, onDemand: 1 },
    ]) }] }]);
    renderWithProviders(<RunningInstancesCard accountId={7} now={NOW} />);
    const svg = await screen.findByRole('img', { name: /Running Spot and On-Demand instances, last 24 hours/ });
    expect(svg).toHaveAccessibleName(/3 points/);
    expect(svg).toHaveAccessibleName(/Spot peak 3, On-Demand peak 1/);
    expect(screen.getByTestId('spot-share')).toHaveTextContent('75%');
  });
  it('shows the latest numbers instead of a lone line when there is under three readings', async () => {
    installFetch([{ match: /\/accounts\/7\/analytics\/insights/, responses: [{ body: insights([{ at: '2026-12-23T08:00:00Z', spot: 2, onDemand: 1 }]) }] }]);
    renderWithProviders(<RunningInstancesCard accountId={7} now={NOW} />);
    expect(await screen.findByText('2 on Spot, 1 on On-Demand')).toBeInTheDocument();
  });
  it('shows the empty state when nothing ran, and switches the range', async () => {
    const fx = installFetch([{ match: /\/accounts\/7\/analytics\/insights/, responses: [{ body: insights([{ at: '2026-12-23T08:00:00Z', spot: 0, onDemand: 0 }]) }] }]);
    renderWithProviders(<RunningInstancesCard accountId={7} now={NOW} />);
    expect(await screen.findByText('No instances recorded in this range yet')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: '7 days' }));
    expect(screen.getByRole('button', { name: '7 days' })).toHaveAttribute('aria-pressed', 'true');
    await screen.findByText('No instances recorded in this range yet');
    expect(fx.calls.some(c => /from=2026-12-17&to=2026-12-23/.test(c.url))).toBe(true);
  });
  it('says it could not load, with a retry', async () => {
    installFetch([{ match: /\/analytics\/insights/, responses: [{ status: 500, body: { code: 'INTERNAL' } }] }]);
    renderWithProviders(<RunningInstancesCard accountId={7} now={NOW} />);
    expect(await screen.findByText("Couldn't load the running instances graph.")).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Retry graph' })).toBeInTheDocument();
  });
});
