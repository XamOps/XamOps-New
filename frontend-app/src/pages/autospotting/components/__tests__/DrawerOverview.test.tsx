import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import DetailPanel, { type TabId } from '../DetailPanel';
import { awsAdapter } from '../../adapters/awsAdapter';
import { installFetch, renderWithProviders, row } from '../../__tests__/helpers';
import { costView } from './costFixture';
import type { GroupDetail, GroupRow, GroupStateView } from '../../../../api/autospottingApi';
afterEach(() => vi.unstubAllGlobals());
const cfg = { shellEnabled: true, dryRun: false, engagedSwitches: [], providers: { AWS: { enabled: true, conversionsEnabled: true, allowlistOnly: false, v2MutationsEnabled: true, beta: false } } } as never;
const pausedView = (pauseReason: string): GroupStateView => ({ state: 'PAUSED', configMode: 'MANAGED', inFallback: false, pausedFromState: 'ACTIVE', pauseReason, lastOperationId: null });
const detailOf = (g: GroupRow, over: Partial<GroupDetail> = {}): GroupDetail => ({ group: g, configMode: null, driftStatus: null, lastErrorCode: null, transitions: [], currentOperation: null, ...over });
const instances = { groupKey: 'us-east-1/web-asg', asOf: '2026-12-25T00:00:00Z', summary: { total: 4, onDemand: 1, spot: 3, unknown: 0 }, items: [
  { instanceId: 'i-1', instanceType: 'c6i.large', lifecycle: 'ON_DEMAND', availabilityZone: 'us-east-1a', lifecycleState: 'InService', healthStatus: 'Healthy', launchTime: null, protectedFromScaleIn: false },
  { instanceId: 'i-2', instanceType: 'c5a.large', lifecycle: 'SPOT', availabilityZone: 'us-east-1b', lifecycleState: 'InService', healthStatus: 'Healthy', launchTime: null, protectedFromScaleIn: false },
] };
const mount = (g: GroupRow, over: Partial<GroupDetail> = {}, onAction = vi.fn(), tab: TabId = 'overview') => {
  installFetch([
    { match: /\/groups\/instances/, responses: [{ body: instances }] },
    { match: /\/audit/, responses: [{ body: [] }] },
    { match: /\/analytics/, responses: [{ body: { from: 'a', to: 'b', notTracked: [], totals: {}, groups: [{ groupId: g.id, groupKey: g.groupKey, name: g.name, location: g.location, figures: { interruptions: 3 }, byType: [] }] } }] },
  ]);
  renderWithProviders(
    <DetailPanel row={g} detail={detailOf(g, over)} adapter={awsAdapter} config={cfg} accountId={7} cost={costView()} activeOperationId={null} tab={tab} onTab={() => undefined} onAction={onAction} onClose={() => undefined} />,
  );
  return onAction;
};
describe('drawer Overview', () => {
  it('a saving group: headline, reason, Running now bar, the four facts from real data and the Switch back button', async () => {
    const g = row({ id: 'g-1', state: 'ACTIVE', managed: true, monthlySavings: 120, desired: 4, stateView: { state: 'ACTIVE', configMode: 'MANAGED', inFallback: false, pausedFromState: null, pauseReason: null, lastOperationId: null } });
    mount(g, { currentConfig: { overrides: ['c6i.large', 'c5a.large', 'm5.large'] } });
    expect(screen.getByTestId('overview-headline')).toHaveTextContent('Saving on Spot');
    expect(screen.getByRole('button', { name: 'Switch back to On-Demand' })).toBeEnabled();
    expect(await screen.findByRole('img', { name: '3 Spot, 1 On-Demand' })).toBeInTheDocument();
    const facts = screen.getByTestId('facts');
    expect(within(facts).getByText('USD 21.60')).toBeInTheDocument();
    expect(within(facts).getByText('USD 120')).toBeInTheDocument();
    expect(await within(facts).findByText('3 types · 2 zones')).toBeInTheDocument();
    expect(await within(facts).findByText('3')).toBeInTheDocument();
  });
  it('a paused group (outside edit): says what changed and when, and offers Re-apply, Keep and Switch back through the page', async () => {
    const g = row({ id: 'g-1', state: 'PAUSED', managed: true, stateView: pausedView('DRIFT') });
    const onAction = mount(g, { driftStatus: 'MATERIAL', transitions: [{ fromState: 'ACTIVE', toState: 'PAUSED', reasonCode: 'DR2_MANAGED_FIELD', actorType: 'SYSTEM', operationId: null, occurredAt: '2026-12-24T10:20:00Z' }] });
    expect(screen.getByTestId('overview-headline')).toHaveTextContent('Paused');
    expect(screen.getByTestId('overview-reason')).toHaveTextContent('Settings XamOps manages were changed outside XamOps on 24 Dec 2026, 3:50:00 pm IST.');
    await userEvent.click(screen.getByRole('button', { name: 'Re-apply XamOps settings' }));
    expect(onAction).toHaveBeenLastCalledWith(expect.objectContaining({ planKind: 'CONFIG_APPLY', kind: 'plan' }));
    await userEvent.click(screen.getByRole('button', { name: 'Keep AWS changes' }));
    expect(onAction).toHaveBeenLastCalledWith(expect.objectContaining({ planKind: 'ACCEPT_BASELINE' }));
    expect(screen.getByRole('button', { name: 'Switch back to On-Demand' })).toBeInTheDocument();
  });
  it('a group paused by support: no resume button and the contact-support line', () => {
    mount(row({ id: 'g-1', state: 'PAUSED', managed: true, stateView: pausedView('OPERATOR') }));
    expect(screen.getByTestId('overview-note')).toHaveTextContent('Paused by XamOps support. Contact support to resume.');
    expect(screen.queryByRole('button', { name: /Re-apply|Keep AWS|Resume|Add types/ })).toBeNull();
  });
  it('a group on fallback: no Add types, the wait text, and Switch back', () => {
    mount(row({ id: 'g-1', state: 'FALLBACK', managed: true }));
    expect(screen.getByTestId('overview-headline')).toHaveTextContent('On-Demand for now');
    expect(screen.getByTestId('overview-note')).toHaveTextContent('Waiting for Spot capacity.');
    expect(screen.queryByRole('button', { name: 'Add types' })).toBeNull();
  });
  it('an ineligible group has all five tabs, and the fix for each reason with no empty config rows', () => {
    const g = row({ id: 'g-1', enableAllowed: false, blockers: [
      { id: 'b1', code: 'DESIRED_TOO_SMALL', text: 'x' }, { id: 'b2', code: 'KUBERNETES_NODES', text: 'y' }, { id: 'b3', code: 'WARM_POOL', text: 'z' },
    ] });
    mount(g);
    expect(screen.getAllByRole('tab').map(t => t.textContent)).toEqual(['Overview', 'Instances', 'Settings', 'Timeline', 'Savings']);
    const items = screen.getAllByTestId('fix-item');
    expect(items).toHaveLength(3);
    expect(items[0]).toHaveTextContent('Needs 2 or more instances');
    expect(items[0]).toHaveTextContent('Set the desired size to 2 or more in AWS');
    expect(items[1]).toHaveTextContent('Kubernetes node groups are managed by nk8.');
    expect(screen.queryByText(/Shown when you review a plan/)).toBeNull();
    expect(screen.queryByRole('link', { name: /nk8/i })).toBeNull();
    expect(screen.queryByTestId('facts')).toBeNull();
  });
  it('an unmanaged group shows no savings figure (F9) and its next step goes through the plan', async () => {
    const onAction = mount(row({ id: 'g-1', monthlySavings: 820 }));
    expect(screen.queryByTestId('facts')).toBeNull();
    expect(screen.queryByText(/820/)).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Review plan' }));
    expect(onAction).toHaveBeenCalledWith(expect.objectContaining({ kind: 'plan', planKind: 'ENABLE' }));
  });
  it('shows the latest three timeline entries in sentences, with no codes', async () => {
    const g = row({ id: 'g-1', state: 'ACTIVE', managed: true });
    const t = (n: number) => ({ fromState: 'A', toState: 'ACTIVE', reasonCode: 'ENABLED', actorType: 'USER', operationId: null, occurredAt: `2026-12-2${n}T10:00:00Z` });
    mount(g, { transitions: [t(1), t(2), t(3), t(4)] });
    const entries = await screen.findAllByTestId('timeline-entry');
    expect(entries).toHaveLength(3);
    expect(entries[0]).toHaveTextContent('The group was turned on for Spot.');
    expect(entries[0]).toHaveTextContent('You');
    expect(screen.queryByTestId('timeline-codes')).toBeNull();
  });
});
describe('drawer tabs', () => {
  it('Settings: plain labels, help lines, no empty rows, and drift as what changed', () => {
    const g = row({ id: 'g-1', state: 'PAUSED', managed: true, min: 1, desired: 4, max: 8, stateView: pausedView('DRIFT') });
    mount(g, {
      driftStatus: 'MATERIAL',
      currentConfig: { instancesDistribution: { onDemandBaseCapacity: 1, spotAllocationStrategy: 'price-capacity-optimized' }, overrides: ['c6i.large'], capacityRebalance: true },
      transitions: [{ fromState: 'ACTIVE', toState: 'PAUSED', reasonCode: 'DR2_MANAGED_FIELD', actorType: 'SYSTEM', operationId: null, occurredAt: '2026-12-24T10:20:00Z' }],
    }, vi.fn(), 'settings');
    const s = screen.getByTestId('settings');
    expect(within(s).getByText('Always On-Demand')).toBeInTheDocument();
    expect(within(s).getByText('Size (min / desired / max)')).toBeInTheDocument();
    expect(within(s).getByText('Set in AWS. XamOps never changes these.')).toBeInTheDocument();
    expect(within(s).getByText('Cheapest pools with the most spare capacity (recommended)')).toBeInTheDocument();
    expect(within(s).getByText('Replace early on AWS warning')).toBeInTheDocument();
    expect(within(screen.getByTestId('setting-drift')).getByText(/changed outside XamOps on 24 Dec 2026, 3:50:00 pm IST/)).toBeInTheDocument();
    expect(screen.queryByText(/Shown when you review a plan|MATERIAL|DR2_/)).toBeNull();
  });
  it('Timeline: sentences with who and when; codes and ids only behind Show codes', async () => {
    const g = row({ id: 'g-1', state: 'PAUSED', managed: true, stateView: pausedView('DRIFT') });
    mount(g, { transitions: [{ fromState: 'ACTIVE', toState: 'PAUSED', reasonCode: 'DR2_MANAGED_FIELD', actorType: 'SYSTEM', operationId: 'op-uuid-9', occurredAt: '2026-12-24T10:20:00Z' }] }, vi.fn(), 'timeline');
    expect(await screen.findByText('The group was changed outside XamOps.')).toBeInTheDocument();
    expect(screen.queryByText(/DR2_MANAGED_FIELD|op-uuid-9/)).toBeNull();
    await userEvent.click(screen.getByRole('button', { name: 'Show codes' }));
    expect(screen.getByTestId('timeline-codes')).toHaveTextContent('DR2_MANAGED_FIELD');
    expect(screen.getByTestId('timeline-codes')).toHaveTextContent('op-uuid-9');
    await userEvent.click(screen.getByRole('button', { name: 'Hide codes' }));
    expect(screen.queryByTestId('timeline-codes')).toBeNull();
  });
});
