import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import AnalyticsInsightsPanel, { Heatmap } from '../AnalyticsInsightsPanel';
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
  it('shows KPI cards and the heatmap with counts; received events are on the Events sub-tab, not here', () => {
    render(<AnalyticsInsightsPanel data={data()} />);
    expect(screen.getByText('62.5%')).toBeInTheDocument();
    expect(screen.getByText('1 times, 2.5 h')).toBeInTheDocument();
    const heat = screen.getByRole('table', { name: 'Interruptions by instance type and zone' });
    expect(within(heat).getByTitle(/^c5a\.large in ap-south-1a: 2 interruptions, 0 rebalance recommendations .*18:43 IST Interruption warning \(i-1\)$/)).toHaveTextContent('2');
    expect(screen.queryByRole('table', { name: 'Received events' })).not.toBeInTheDocument();
    expect(screen.getByRole('img', { name: /^Running instances, Spot and On-Demand\. 2 points/ })).toBeInTheDocument();
  });
  it('shows the range savings, launch KPIs, the daily cost chart and a running chart per group', () => {
    render(<AnalyticsInsightsPanel data={data()} />);
    expect(screen.getByText('USD 3.60 (60.0%)')).toBeInTheDocument();
    expect(screen.getByText('Spot launches').nextSibling).toHaveTextContent('3');
    expect(screen.getAllByText('75%').length).toBeGreaterThan(0);
    const chart = screen.getByRole('img', { name: /^Daily cost: actual against On-Demand\. 2 points/ });
    expect([...chart.querySelectorAll('title')].map(t => t.textContent)).toContain('21 Dec (IST day): On-Demand USD 3.00, You paid USD 1.20');
    expect(screen.getByRole('img', { name: /Running instances, Spot and On-Demand, ap-south-1\/web/ })).toBeInTheDocument();
  });
  it('draws the running chart from time buckets, with axes and points, for one day and for 92 days', () => {
    const quarter = Array.from({ length: 96 }, (_, i) => ({ at: new Date(Date.UTC(2026, 11, 22) + i * 900_000).toISOString(), spot: 1 + (i % 3), onDemand: i > 50 ? 1 : 0 }));
    const { unmount } = render(<AnalyticsInsightsPanel data={data({ buckets: quarter, bucketMinutes: 15, groupSeries: [] })} />);
    const svg = screen.getByRole('img', { name: /^Running instances, Spot and On-Demand\. 96 points/ });
    expect(within(svg).getByText('IST')).toBeInTheDocument();
    expect(screen.getAllByTestId('chart-point').length).toBeGreaterThanOrEqual(192);
    unmount();
    const daily = Array.from({ length: 92 }, (_, i) => ({ at: new Date(Date.UTC(2026, 8, 22 + i)).toISOString(), spot: 2, onDemand: 1 }));
    const many = Array.from({ length: 92 }, (_, i) => ({ day: new Date(Date.UTC(2026, 8, 22 + i)).toISOString().slice(0, 10), spot: 2, onDemand: 1, interruptions: i % 5, rebalance: 0 }));
    render(<AnalyticsInsightsPanel data={data({ buckets: daily, bucketMinutes: 1440, days: many, groupSeries: [] })} />);
    expect(screen.getByRole('img', { name: /^Running instances, Spot and On-Demand\. 92 points/ })).toBeInTheDocument();
    expect(screen.getByRole('img', { name: /^Interruptions and rebalance recommendations per day\. 92 points/ })).toBeInTheDocument();
  });
  it('shows one labelled bar group for a single cost day, and the reason when the cost chart is empty', () => {
    const one = data().cost!;
    const { unmount } = render(<AnalyticsInsightsPanel data={data({ cost: { ...one, days: [one.days[0]] } })} />);
    const chart = screen.getByRole('img', { name: /^Daily cost: actual against On-Demand\. 1 point/ });
    expect(within(chart).getByText('USD 3.00', { selector: 'text[font-size="9"]' })).toBeInTheDocument();
    unmount();
    render(<AnalyticsInsightsPanel data={data({ cost: { ...one, status: 'NOT_PRICED', reason: '2 instances with no recorded type', days: [] } })} />);
    expect(screen.getAllByText('2 instances with no recorded type').length).toBeGreaterThan(0);
  });
  it('shows Not tracked with a reason by state, and the as-of time for a live group', () => {
    render(<AnalyticsInsightsPanel data={data({ groups: [
      { groupId: 'g1', groupKey: 'ap-south-1/web', state: 'ACTIVE', instanceTypes: ['c5a.large'], spotNow: 1, onDemandNow: 0, lastInterruptionAt: null, inFallback: false, capacityAsOf: '2026-12-22T13:13:00Z' },
      { groupId: 'g2', groupKey: 'ap-south-1/old', state: 'GONE', instanceTypes: [], spotNow: null, onDemandNow: null, lastInterruptionAt: null, inFallback: false },
      { groupId: 'g3', groupKey: 'ap-south-1/rev', state: 'REVERTED', instanceTypes: [], spotNow: null, onDemandNow: null, lastInterruptionAt: null, inFallback: false },
    ] })} />);
    const table = screen.getByRole('table', { name: 'Groups' });
    expect(within(table).getAllByText(/as of .*18:43 IST/, { selector: 'span' })).toHaveLength(2);
    expect(within(table).getAllByTitle('Group deleted, no live count')).toHaveLength(2);
    expect(within(table).getAllByTitle('Reverted, no longer managed')).toHaveLength(2);
  });
  it('mutes Type not recorded in the mix and notes unclassified hours on the hours card', () => {
    render(<AnalyticsInsightsPanel data={data({ unclassifiedHours: 4.2, mix: [
      { instanceType: 'c5a.large', lifecycle: 'spot', instanceHours: 10 },
      { instanceType: 'Type not recorded', lifecycle: 'spot', instanceHours: 1 },
    ] })} />);
    expect(screen.getByText('Type not recorded')).toHaveClass('italic');
    expect(screen.getByTitle(/4\.2 h more ran with no recorded lifecycle/)).toBeInTheDocument();
    expect(screen.queryByText('unknown')).not.toBeInTheDocument();
  });
  it('shows Not priced with the reason, never 0, when the range cannot be priced', () => {
    render(<AnalyticsInsightsPanel data={data({ cost: { status: 'NOT_PRICED', basis: 'ESTIMATE', reason: 'Platform unknown',
      onDemandCost: null, youPay: null, saved: null, savedPercent: null, days: [] }, successRate: null })} />);
    expect(screen.getByText('Not priced')).toBeInTheDocument();
    expect(screen.getAllByText('Platform unknown').length).toBeGreaterThan(0);
    expect(screen.getAllByText('Not tracked').length).toBeGreaterThan(0);
  });
  it('renders the heatmap with three cells, a legend and a drill-down that opens the cell events', async () => {
    render(<Heatmap cells={[
      { instanceType: 'c5a.large', zone: 'ap-south-1a', interruptions: 3, rebalance: 1,
        events: [{ occurredAt: '2026-12-22T13:13:00Z', eventType: 'INTERRUPTION_WARNING', outcome: 'Interruption warning', instanceId: 'i-1' }] },
      { instanceType: 'c5a.large', zone: 'ap-south-1b', interruptions: 0, rebalance: 2 },
      { instanceType: 'Type not recorded', zone: 'ap-south-1a', interruptions: 1, rebalance: 0 },
    ]} />);
    expect(screen.getAllByRole('button')).toHaveLength(3);
    expect(screen.getByLabelText('Heatmap legend')).toHaveTextContent('high');
    expect(screen.getByText('Type not recorded')).toHaveClass('italic');
    await userEvent.click(screen.getByTitle(/^c5a\.large in ap-south-1a: 3 interruptions/));
    const open = screen.getByRole('region', { name: 'Cell events' });
    expect(open).toHaveTextContent(/18:43 IST Interruption warning \(i-1\)/);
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
  it('F9: the Estimated savings card names groups in fallback as saving USD 0 now', () => {
    render(<AnalyticsInsightsPanel data={data({ groups: [{ groupId: 'g1', groupKey: 'ap-south-1/sl', state: 'FALLBACK', instanceTypes: ['c6i.large'],
      spotNow: 0, onDemandNow: 2, lastInterruptionAt: null, inFallback: true }] })} />);
    expect(screen.getByText(/Paused: in fallback or reverted: ap-south-1\/sl, saving USD 0 now\./)).toBeInTheDocument();
  });
  it('F12: clicking a heatmap cell opens its events, clicking again closes; a rebalance-only cell opens its counts', async () => {
    render(<Heatmap cells={[
      { instanceType: 'c5a.large', zone: 'ap-south-1a', interruptions: 3, rebalance: 1,
        events: [{ occurredAt: '2026-12-22T13:13:00Z', eventType: 'INTERRUPTION_WARNING', outcome: 'Interruption warning', instanceId: 'i-1' }] },
      { instanceType: 'c5a.large', zone: 'ap-south-1b', interruptions: 0, rebalance: 2 },
    ]} />);
    expect(screen.queryByText(/hover for rebalance/i)).not.toBeInTheDocument();
    const cell = screen.getByTitle(/^c5a\.large in ap-south-1a: 3 interruptions, 1 rebalance/);
    expect(cell).toHaveTextContent('+1 rebalance');
    expect(screen.queryByRole('region', { name: 'Cell events' })).not.toBeInTheDocument();
    await userEvent.click(cell);
    expect(cell).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByRole('region', { name: 'Cell events' })).toHaveTextContent('Interruption warning (i-1)');
    await userEvent.click(cell);
    expect(screen.queryByRole('region', { name: 'Cell events' })).not.toBeInTheDocument();
    await userEvent.click(screen.getByTitle(/^c5a\.large in ap-south-1b/));
    expect(screen.getByRole('region', { name: 'Cell events' })).toHaveTextContent('0 interruptions and 2 rebalance recommendations');
  });
  it('splits the success rate: AWS had no capacity, setup errors, and the rate without capacity', () => {
    render(<AnalyticsInsightsPanel data={data({ spotLaunches: 10, launchFailures: 6, successRate: 62.5, launchFailuresCapacity: 3, launchFailuresSetup: 2, launchFailuresUnknown: 1, setupSuccessRate: 76.9 })} />);
    expect(screen.getByText('AWS had no capacity').nextSibling).toHaveTextContent('3');
    expect(screen.getByText('Setup errors').nextSibling).toHaveTextContent('3');
    expect(screen.getByText('Launch success rate').nextSibling).toHaveTextContent('62.5%');
    expect(screen.getByText('Success rate without AWS capacity').nextSibling).toHaveTextContent('76.9%');
  });
  it('lists "In fallback now" and "Fallbacks in range" apart, and one state wording for a paused group', () => {
    const v = { state: 'PAUSED', configMode: 'MANAGED', inFallback: true, pausedFromState: 'FALLBACK', pauseReason: 'DRIFT', lastOperationId: null };
    render(<AnalyticsInsightsPanel data={data({ groups: [
      { groupId: 'g1', groupKey: 'ap-south-1/sf', state: 'PAUSED', instanceTypes: [], spotNow: null, onDemandNow: null, lastInterruptionAt: null, inFallback: true, stateView: v, fallbacksInRange: 3 },
    ] })} />);
    const table = screen.getByRole('table', { name: 'Groups' });
    expect(within(table).getByRole('columnheader', { name: 'In fallback now' })).toBeInTheDocument();
    expect(within(table).getByRole('columnheader', { name: 'Fallbacks in range' })).toBeInTheDocument();
    expect(within(table).getByTitle('Paused. It was on On-Demand fallback. The settings were changed outside XamOps.')).toBeInTheDocument();
    expect(within(table).getByText('3')).toBeInTheDocument();
  });
  it('says Removed from AWS for a group that is gone', () => {
    render(<AnalyticsInsightsPanel data={data({ groups: [
      { groupId: 'g2', groupKey: 'ap-south-1/old', state: 'GONE', instanceTypes: [], spotNow: null, onDemandNow: null, lastInterruptionAt: null, inFallback: false },
    ] })} />);
    expect(within(screen.getByRole('table', { name: 'Groups' })).getByText('Removed from AWS')).toBeInTheDocument();
  });
  it('shows the coverage of the range estimate, and no usage text for a priced zero with no hours', () => {
    const base = data().cost!;
    const { unmount } = render(<AnalyticsInsightsPanel data={data({ cost: { ...base, coveragePercent: 75, totalHours: 100, pricedHours: 75 } })} />);
    expect(screen.getByText(/Based on 75% of recorded hours/)).toBeInTheDocument();
    unmount();
    render(<AnalyticsInsightsPanel data={data({ cost: { ...base, saved: { amount: '0', currency: 'USD' }, savedPercent: null, reason: 'No instance-hours recorded yet', totalHours: 0 } })} />);
    expect(screen.getByText(/No instance-hours recorded yet/)).toBeInTheDocument();
  });
});
