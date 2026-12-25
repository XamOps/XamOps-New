import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders, row } from '../../__tests__/helpers';
import DetailPanel from '../DetailPanel';
import { awsAdapter } from '../../adapters/awsAdapter';
import type { GroupDetail } from '../../../../api/autospottingApi';
import { useState } from 'react';
import type { TabId } from '../DetailPanel';
afterEach(() => vi.unstubAllGlobals());
const g = row({ id: null, groupKey: 'ap-south-1/e2e-as-asg-sf', name: 'e2e-as-asg-sf', location: 'ap-south-1', min: 1, desired: 2, max: 4, instanceType: 'm5.large', enableAllowed: true, monthlySavings: 120 });
const Harness = ({ detail }: { detail?: GroupDetail }) => {
  const [tab, setTab] = useState<TabId>('overview');
  return (
    <DetailPanel row={g} detail={detail} adapter={awsAdapter} config={undefined} accountId={7} activeOperationId={null} tab={tab} onTab={setTab} onAction={() => {}} onClose={() => {}} />
  );
};
describe('an unmanaged group in the drawer', () => {
  it('reads its instances, shows its AWS settings read-only and an estimate labelled as such', async () => {
    const { calls } = installFetch([
      {
        match: /\/groups\/instances/,
        responses: [{ body: { groupKey: g.groupKey, asOf: '2026-12-25T00:00:00Z', summary: { total: 2, onDemand: 1, spot: 1, unknown: 0 }, items: [
          { instanceId: 'i-1', instanceType: 'm5.large', lifecycle: 'SPOT', availabilityZone: 'ap-south-1a', lifecycleState: 'InService', healthStatus: 'Healthy', launchTime: null, protectedFromScaleIn: false },
          { instanceId: 'i-2', instanceType: 'm5.large', lifecycle: 'ON_DEMAND', availabilityZone: 'ap-south-1b', lifecycleState: 'InService', healthStatus: 'Healthy', launchTime: null, protectedFromScaleIn: false },
        ] } }],
      },
      { match: /.*/, responses: [{ body: [] }] },
    ]);
    renderWithProviders(<Harness />);
    const user = userEvent.setup();
    await user.click(screen.getByRole('tab', { name: 'Instances' }));
    expect(await screen.findByText('i-1')).toBeInTheDocument();
    expect(screen.getByText('2 instances: 1 On-Demand, 1 Spot')).toBeInTheDocument();
    expect(calls.some(c => /groups\/instances\?groupKey=/.test(c.url))).toBe(true);
    await user.click(screen.getByRole('tab', { name: 'Settings' }));
    const settings = await screen.findByTestId('settings');
    expect(within(settings).getByText('ap-south-1')).toBeInTheDocument();
    expect(within(settings).getByText('1 / 2 / 4')).toBeInTheDocument();
    // No detail read: each value it would carry says Not available, never "shown when a plan reads it".
    expect(within(screen.getByTestId('setting-rebalance')).getByText('Not available')).toBeInTheDocument();
    expect(within(screen.getByTestId('setting-health')).getByText('Not available')).toBeInTheDocument();
    expect(screen.queryByText(/once a plan reads them/)).toBeNull();
    expect(screen.queryByText(/Shown when you review a plan/)).toBeNull();
    await user.click(screen.getByRole('tab', { name: 'Savings' }));
    const est = await screen.findByTestId('savings-estimate');
    expect(est).toHaveTextContent('Estimated savings if enabled');
    expect(est).toHaveTextContent('USD 120');
    expect(est).toHaveTextContent('Estimate');
    expect(screen.queryByTestId('ledger-months')).toBeNull();
  });
});
