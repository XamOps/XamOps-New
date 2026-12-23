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
    { instanceType: 'c5a.large', zone: 'ap-south-1a', interruptions: 2, rebalance: 0,
      events: [{ occurredAt: '2026-12-22T13:13:00Z', eventType: 'INTERRUPTION_WARNING', outcome: 'Interruption warning', instanceId: 'i-1' }] },
    { instanceType: 'c5a.large', zone: 'ap-south-1b', interruptions: 0, rebalance: 3 },
  ],
  mix: [{ instanceType: 'c5a.large', lifecycle: 'spot', instanceHours: 10 }],
  groups: [{ groupId: 'g1', groupKey: 'ap-south-1/web', state: 'ACTIVE', instanceTypes: ['c5a.large'], spotNow: 1, onDemandNow: 0,
    lastInterruptionAt: '2026-12-22T13:13:00Z', inFallback: false }],
  events: [{ id: 1, occurredAt: '2026-12-22T13:13:00Z', groupId: 'g1', groupKey: 'ap-south-1/web', eventType: 'INTERRUPTION_WARNING',
    outcome: 'Interruption warning (2 minutes notice)', instanceId: 'i-1', instanceType: 'c5a.large', zone: 'ap-south-1a', lifecycle: 'spot', source: 'EVENT' }],
  spotLaunches: 3, launchFailures: 1, successRate: 75,
  groupSeries: [{ groupId: 'g1', groupKey: 'ap-south-1/web', days: [{ day: '2026-12-21', spot: 1, onDemand: 0.5 }, { day: '2026-12-22', spot: 2, onDemand: 0 }] }],
  cost: {
    status: 'PRICED', basis: 'ESTIMATE', reason: null,
    onDemandCost: { amount: '6.0000', currency: 'USD' }, youPay: { amount: '2.4000', currency: 'USD' },
    saved: { amount: '3.6000', currency: 'USD' }, savedPercent: 60,
    days: [
      { day: '2026-12-21', onDemandCost: { amount: '3', currency: 'USD' }, youPay: { amount: '1.2', currency: 'USD' }, saved: { amount: '1.8', currency: 'USD' } },
      { day: '2026-12-22', onDemandCost: { amount: '3', currency: 'USD' }, youPay: { amount: '1.2', currency: 'USD' }, saved: { amount: '1.8', currency: 'USD' } },
    ],
  },
  ...over,
});
describe('AnalyticsInsightsPanel', () => {
  it('shows KPI cards, the heatmap with counts and the received events in IST', () => {
    render(<AnalyticsInsightsPanel data={data()} />);
    expect(screen.getByText('62.5%')).toBeInTheDocument();
    expect(screen.getByText('1 times, 2.5 h')).toBeInTheDocument();
    const heat = screen.getByRole('table', { name: 'Interruptions by instance type and zone' });
    expect(within(heat).getByTitle(/^c5a\.large in ap-south-1a: 2 interruptions, 0 rebalance recommendations .*18:43 IST Interruption warning \(i-1\)$/)).toHaveTextContent('2');
    const events = screen.getByRole('table', { name: 'Received events' });
    expect(within(events).getByText('Interruption warning (2 minutes notice)')).toBeInTheDocument();
    expect(within(events).getByText(/18:43 IST/)).toBeInTheDocument();
    expect(screen.getByRole('img', { name: 'Running instances per day, Spot and On-Demand' })).toBeInTheDocument();
  });
  it('shows the range savings, launch KPIs, the daily cost chart and a running series per group', () => {
    render(<AnalyticsInsightsPanel data={data()} />);
    expect(screen.getByText('USD 3.60 (60.0%)')).toBeInTheDocument();
    expect(screen.getByText('Spot launches').nextSibling).toHaveTextContent('3');
    expect(screen.getByText('75%')).toBeInTheDocument();
    const chart = screen.getByRole('img', { name: 'Daily cost: actual against On-Demand' });
    expect(within(chart).getByTitle(/2026-12-21: On-Demand USD 3.00, you paid USD 1.20, saved USD 1.80 \(estimate\)/)).toBeInTheDocument();
    expect(screen.getByRole('img', { name: /Running instances per day, Spot and On-Demand, ap-south-1\/web/ })).toBeInTheDocument();
  });
  it('shows Not priced with the reason, never 0, when the range cannot be priced', () => {
    render(<AnalyticsInsightsPanel data={data({ cost: { status: 'NOT_PRICED', basis: 'ESTIMATE', reason: 'Platform unknown',
      onDemandCost: null, youPay: null, saved: null, savedPercent: null, days: [] }, successRate: null })} />);
    expect(screen.getByText('Not priced')).toBeInTheDocument();
    expect(screen.getAllByText('Platform unknown').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Not tracked').length).toBeGreaterThan(0);
  });
  it('lists fallback enter and exit events', () => {
    render(<AnalyticsInsightsPanel data={data({ events: [
      { id: -1, occurredAt: '2026-12-21T00:00:00Z', groupId: 'g1', groupKey: 'ap-south-1/web', eventType: 'FALLBACK_ENTER',
        outcome: 'Fell back to On-Demand', instanceId: null, instanceType: null, zone: null, lifecycle: null, source: 'TRANSITION' },
      { id: -2, occurredAt: '2026-12-21T06:00:00Z', groupId: 'g1', groupKey: 'ap-south-1/web', eventType: 'FALLBACK_EXIT',
        outcome: 'Back on Spot', instanceId: null, instanceType: null, zone: null, lifecycle: null, source: 'TRANSITION' },
    ] })} />);
    const events = screen.getByRole('table', { name: 'Received events' });
    expect(within(events).getByText('Fell back to On-Demand')).toBeInTheDocument();
    expect(within(events).getByText('Back on Spot')).toBeInTheDocument();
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
