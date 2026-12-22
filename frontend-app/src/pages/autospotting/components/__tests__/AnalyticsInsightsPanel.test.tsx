import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import AnalyticsInsightsPanel from '../AnalyticsInsightsPanel';
import type { AnalyticsInsights } from '../../../../api/autospottingApi';
const data = (over: Partial<AnalyticsInsights> = {}): AnalyticsInsights => ({
  from: '2026-12-20T00:00:00Z', to: '2026-12-23T00:00:00Z', hasEvents: true, eventsDelivered: true, truncated: false,
  spotShare: 62.5, spotHours: 10, onDemandHours: 6, fallback: { count: 1, hours: 2.5 },
  days: [
    { day: '2026-12-21', spot: 1, onDemand: 0.5, interruptions: 0, rebalance: 1 },
    { day: '2026-12-22', spot: 2, onDemand: 0, interruptions: 1, rebalance: 0 },
  ],
  heatmap: [
    { instanceType: 'c5a.large', zone: 'ap-south-1a', interruptions: 2, rebalance: 0 },
    { instanceType: 'c5a.large', zone: 'ap-south-1b', interruptions: 0, rebalance: 3 },
  ],
  mix: [{ instanceType: 'c5a.large', lifecycle: 'spot', instanceHours: 10 }],
  groups: [{ groupId: 'g1', groupKey: 'ap-south-1/web', state: 'ACTIVE', instanceTypes: ['c5a.large'], spotNow: 1, onDemandNow: 0,
    lastInterruptionAt: '2026-12-22T13:13:00Z', inFallback: false }],
  events: [{ id: 1, occurredAt: '2026-12-22T13:13:00Z', groupId: 'g1', groupKey: 'ap-south-1/web', eventType: 'INTERRUPTION_WARNING',
    outcome: 'Interruption warning (2 minutes notice)', instanceId: 'i-1', instanceType: 'c5a.large', zone: 'ap-south-1a', lifecycle: 'spot', source: 'EVENT' }],
  ...over,
});
describe('AnalyticsInsightsPanel', () => {
  it('shows KPI cards, the heatmap with counts and the received events in IST', () => {
    render(<AnalyticsInsightsPanel data={data()} />);
    expect(screen.getByText('62.5%')).toBeInTheDocument();
    expect(screen.getByText('1 times, 2.5 h')).toBeInTheDocument();
    const heat = screen.getByRole('table', { name: 'Interruptions by instance type and zone' });
    expect(within(heat).getByTitle('c5a.large in ap-south-1a: 2 interruptions, 0 rebalance recommendations')).toHaveTextContent('2');
    const events = screen.getByRole('table', { name: 'Received events' });
    expect(within(events).getByText('Interruption warning (2 minutes notice)')).toBeInTheDocument();
    expect(within(events).getByText(/18:43 IST/)).toBeInTheDocument();
    expect(screen.getByRole('img', { name: /Running instances per day/ })).toBeInTheDocument();
  });
  it('reads Not tracked, never 0, for a share with no instance-hours', () => {
    render(<AnalyticsInsightsPanel data={data({ spotShare: null, spotHours: 0, onDemandHours: 0, days: [], heatmap: [], mix: [], events: [] })} />);
    expect(screen.getByText('Not tracked')).toBeInTheDocument();
    expect(screen.getByText('No interruptions or rebalance recommendations in this range.')).toBeInTheDocument();
  });
  it('explains empty states: no groups, and no events with an Event coverage link', () => {
    const { unmount } = render(<AnalyticsInsightsPanel data={data({ groups: [], hasEvents: false })} />);
    expect(screen.getByText('No managed groups yet.')).toBeInTheDocument();
    unmount();
    render(<AnalyticsInsightsPanel data={data({ hasEvents: false })} />);
    expect(screen.getByRole('link', { name: 'Event coverage' })).toBeInTheDocument();
  });
  it('warns when no event was ever delivered in the range', () => {
    render(<AnalyticsInsightsPanel data={data({ eventsDelivered: false })} />);
    expect(screen.getByText(/No events have been delivered by AWS/)).toBeInTheDocument();
  });
});
