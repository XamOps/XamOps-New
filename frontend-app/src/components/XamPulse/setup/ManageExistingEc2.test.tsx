import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ManageExistingEc2 } from './ManageExistingEc2';
import type { XpInstanceCandidate, XpSetupOverview } from '../../../types/xampulse';

const mocks = vi.hoisted(() => ({
  regionPlan: vi.fn(),
  addInstances: vi.fn(),
  applyStack: vi.fn(),
  stackStatus: vi.fn(),
  restoreTarget: vi.fn(),
  useCandidates: vi.fn(),
}));

vi.mock('../../../api/xampulseSetupApi', () => ({
  xampulseSetupApi: {
    regionPlan: mocks.regionPlan, addInstances: mocks.addInstances, applyStack: mocks.applyStack, stackStatus: mocks.stackStatus,
    restoreTarget: mocks.restoreTarget,
  },
}));
vi.mock('../../../hooks/xampulse/useXamPulseQueries', () => ({ useInstanceCandidates: mocks.useCandidates }));

const instanceId = (number: number): string => `i-${number.toString(16).padStart(17, '0')}`;
const candidate = (number: number): XpInstanceCandidate => ({
  instanceId: instanceId(number), name: `server-${number}`, region: 'us-east-1', platform: 'LINUX', state: 'running', tags: {},
  ssmManaged: true, inScope: true, collectionLevel: 'T1', agent: { status: 'ACTIVE' },
});

function baseOverview(): XpSetupOverview {
  return {
    state: 'CONNECTED', demo: false, homeRegion: 'us-east-1', regions: [],
    instances: { total: 4, ssmManaged: 4, inScope: 3, enrolled: 3, reporting: 3, notCovered: 1 }, coveragePct: 100, lastDataAt: null,
  };
}

function draw(overview: XpSetupOverview, items: XpInstanceCandidate[]) {
  mocks.useCandidates.mockReturnValue({ data: { items, page: 0, size: 500, total: items.length }, isLoading: false, error: null, refetch: vi.fn() });
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(<QueryClientProvider client={client}><ManageExistingEc2 accountId={42} overview={overview} onClose={() => undefined} /></QueryClientProvider>);
}

beforeEach(() => {
  mocks.regionPlan.mockReset();
  mocks.addInstances.mockReset();
  mocks.restoreTarget.mockReset();
  mocks.useCandidates.mockReset();
});
afterEach(() => cleanup());

describe('ManageExistingEc2', () => {
  it('preserves an undiscovered explicit ID and waits for the second confirmation before replacing targets', async () => {
    const first = candidate(1);
    const removed = candidate(2);
    const undiscovered = instanceId(3);
    const added = candidate(4);
    const overview = baseOverview();
    overview.regions = [{
      region: 'us-east-1', candidateInstances: 3, stackState: 'OK', targetMode: 'INSTANCES', covered: 3, reporting: 2,
      configured: true, targetInstanceIds: [first.instanceId, removed.instanceId, undiscovered], targetRevision: 'revision-1',
    }];
    mocks.regionPlan.mockResolvedValue({
      region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE',
      updateUrl: 'https://console.aws.amazon.com/cloudformation/update',
      parameters: { TargetMode: 'INSTANCES', InstanceIds1: `${first.instanceId},${undiscovered},${added.instanceId}` },
    });
    draw(overview, [first, removed, added]);

    expect(screen.getByText('Configured, not currently discovered')).toBeInTheDocument();
    expect(screen.getByRole('checkbox', { name: `Keep configured ${undiscovered}` })).toBeChecked();
    fireEvent.click(screen.getByRole('checkbox', { name: `Target ${removed.instanceId}` }));
    fireEvent.click(screen.getByRole('checkbox', { name: `Target ${added.instanceId}` }));
    fireEvent.click(screen.getByRole('button', { name: 'Review replacement' }));

    expect(mocks.regionPlan).not.toHaveBeenCalled();
    expect(screen.getByText(/This replaces the complete target rule for us-east-1/)).toBeInTheDocument();
    expect(screen.getByText(/Removed IDs:/).parentElement).toHaveTextContent(removed.instanceId);
    expect(screen.getByText(/Added IDs:/).parentElement).toHaveTextContent(added.instanceId);
    expect(screen.getByText(/Retained IDs:/).parentElement).toHaveTextContent(undiscovered);

    fireEvent.click(screen.getByRole('button', { name: 'Confirm replacement for us-east-1' }));
    expect(await screen.findByRole('button', { name: 'Update stack in us-east-1' })).toBeInTheDocument();
    expect(mocks.regionPlan).toHaveBeenCalledWith(42, 'us-east-1', {
      targetMode: 'INSTANCES', instanceIds: [first.instanceId, undiscovered, added.instanceId], expectedTargetRevision: 'revision-1',
    });
    expect(mocks.addInstances).not.toHaveBeenCalled();
  });

  it('shows the old and new tag rules before sending an exact replacement payload', async () => {
    const overview = baseOverview();
    overview.regions = [{
      region: 'us-east-1', candidateInstances: 2, stackState: 'OK', targetMode: 'TAG', covered: 2, reporting: 2,
      configured: true, targetInstanceIds: [], tagKey: 'Monitor', tagValue: 'true', targetRevision: 'revision-2',
    }];
    mocks.regionPlan.mockResolvedValue({
      region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE', updateUrl: 'https://console.aws.amazon.com/cloudformation/update',
      parameters: { TargetMode: 'TAG', ObserveTagKey: 'XamPulse', ObserveTagValue: 'enabled' },
    });
    draw(overview, [candidate(1), candidate(2)]);

    expect(screen.getByText('Tag Monitor=true')).toBeInTheDocument();
    fireEvent.change(screen.getByLabelText('Tag key'), { target: { value: 'XamPulse' } });
    fireEvent.change(screen.getByLabelText('Tag value (optional)'), { target: { value: 'enabled' } });
    fireEvent.click(screen.getByRole('button', { name: 'Review replacement' }));

    expect(mocks.regionPlan).not.toHaveBeenCalled();
    expect(screen.getByText(/Old target rule:/).parentElement).toHaveTextContent('Tag Monitor=true');
    expect(screen.getByText(/New target rule:/).parentElement).toHaveTextContent('Tag XamPulse=enabled');
    fireEvent.click(screen.getByRole('button', { name: 'Confirm replacement for us-east-1' }));

    expect(await screen.findByRole('button', { name: 'Update stack in us-east-1' })).toBeInTheDocument();
    expect(mocks.regionPlan).toHaveBeenCalledWith(42, 'us-east-1', {
      targetMode: 'TAG', tagKey: 'XamPulse', tagValue: 'enabled', expectedTargetRevision: 'revision-2',
    });
    expect(mocks.addInstances).not.toHaveBeenCalled();
  });

  it('shows the instances a tag rule holds by ID, prefills a switch to picked instances with everything covered, and names a removal', async () => {
    const tagged = { ...candidate(1), inScope: true };
    const listed = { ...candidate(2), inScope: true, name: 'redis' };
    const outside = { ...candidate(3), inScope: false };
    const overview = baseOverview();
    overview.regions = [{
      region: 'us-east-1', candidateInstances: 3, stackState: 'OK', targetMode: 'TAG', covered: 2, reporting: 2,
      configured: true, targetInstanceIds: [listed.instanceId], tagKey: 'xamops:observe', tagValue: 'true', targetRevision: 'revision-3',
    }];
    mocks.regionPlan.mockResolvedValue({
      region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE', updateUrl: 'https://console.aws.amazon.com/cloudformation/update',
      templateUrl: 'https://templates.example.com/xamops-xampulse.yml', parameters: { InstanceIds: '' },
    });
    draw(overview, [tagged, listed, outside]);

    expect(screen.getByText(`Tag xamops:observe=true, plus 1 by instance ID: ${listed.instanceId}`)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Pick instances' }));
    expect(screen.getByRole('checkbox', { name: `Target ${tagged.instanceId}` })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: `Target ${listed.instanceId}` })).toBeChecked();
    expect(screen.getByRole('checkbox', { name: `Target ${outside.instanceId}` })).not.toBeChecked();

    fireEvent.click(screen.getByRole('button', { name: 'By tag' }));
    const keep = screen.getByRole('checkbox', { name: `Keep ${listed.instanceId} by instance ID` });
    expect(keep).toBeChecked();
    fireEvent.click(keep);
    fireEvent.click(screen.getByRole('button', { name: 'Review replacement' }));
    expect(screen.getByText(/Stop monitoring \(no longer listed by ID\):/).parentElement).toHaveTextContent(listed.instanceId);
    fireEvent.click(screen.getByRole('button', { name: 'Confirm replacement for us-east-1' }));

    // The AWS console stays one click away, with the template to use.
    fireEvent.click(await screen.findByRole('button', { name: 'Do it in the AWS console instead' }));
    expect(screen.getByText(/Replace existing template/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open AWS Update stack for us-east-1' })).toBeInTheDocument();
    expect(mocks.applyStack).not.toHaveBeenCalled();
    expect(mocks.regionPlan).toHaveBeenCalledWith(42, 'us-east-1', {
      targetMode: 'TAG', tagKey: 'xamops:observe', tagValue: 'true', expectedTargetRevision: 'revision-3',
    });
  });

  /** A pending "pick 3 instances" replacement over a deployed tag rule, as Setup lists it. */
  function pendingOverview(): XpSetupOverview {
    const overview = baseOverview();
    overview.regions = [{
      region: 'us-east-1', candidateInstances: 3, stackState: 'OK', targetMode: 'INSTANCES', covered: 3, reporting: 2, configured: true,
      targetInstanceIds: [instanceId(1), instanceId(2), instanceId(3)], pendingTargetChange: true, targetRevision: 'pending-revision',
    }];
    return overview;
  }

  it('says a pending replacement already decides coverage, and restores the deployed target only after asking once', async () => {
    mocks.restoreTarget.mockResolvedValue({
      region: 'us-east-1', targetMode: 'TAG', instanceIds: [instanceId(2), instanceId(3)], tagKey: 'xamops:observe', tagValue: 'true',
    });
    draw(pendingOverview(), [candidate(1), candidate(2), candidate(3)]);

    expect(screen.getByRole('alert')).toHaveTextContent(/a server outside it is told not to run one, even while the AWS stack still targets it/);
    fireEvent.click(screen.getByRole('button', { name: 'Restore deployed target' }));
    expect(screen.getByText(/Discard this replacement and use the target the AWS stack runs now\? Nothing changes in AWS\./)).toBeInTheDocument();
    expect(mocks.restoreTarget).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Keep the replacement' }));
    expect(screen.queryByText(/Discard this replacement/)).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Restore deployed target' }));
    fireEvent.click(screen.getByRole('button', { name: 'Restore deployed target in us-east-1' }));
    expect(await screen.findByRole('heading', { name: 'Deployed target restored · us-east-1' })).toBeInTheDocument();
    expect(mocks.restoreTarget).toHaveBeenCalledWith(42, 'us-east-1', 'pending-revision');
    expect(screen.getByText(`Tag xamops:observe=true, plus 2 by instance ID: ${instanceId(2)}, ${instanceId(3)}`)).toBeInTheDocument();
    expect(screen.getByText(/nothing changed in AWS\. Servers this rule covers get the agent at their next install run, within 30 minutes\./)).toBeInTheDocument();
    expect(mocks.regionPlan).not.toHaveBeenCalled();
  });

  it('shows why a restore was refused and keeps the replacement on screen', async () => {
    mocks.restoreTarget.mockRejectedValue(new Error('The AWS stack is still deploying. Wait for it to finish, refresh Setup, and then restore.'));
    draw(pendingOverview(), [candidate(1), candidate(2), candidate(3)]);

    fireEvent.click(screen.getByRole('button', { name: 'Restore deployed target' }));
    fireEvent.click(screen.getByRole('button', { name: 'Restore deployed target in us-east-1' }));
    expect(await screen.findByText('The AWS stack is still deploying. Wait for it to finish, refresh Setup, and then restore.')).toBeInTheDocument();
    expect(screen.getByRole('heading', { name: 'Current target · us-east-1' })).toBeInTheDocument();
  });

  it('offers no restore when nothing is pending', () => {
    const overview = baseOverview();
    overview.regions = [{
      region: 'us-east-1', candidateInstances: 1, stackState: 'OK', targetMode: 'INSTANCES', covered: 1, reporting: 1, configured: true,
      targetInstanceIds: [instanceId(1)], pendingTargetChange: false, targetRevision: 'r1',
    }];
    draw(overview, [candidate(1)]);
    expect(screen.queryByRole('button', { name: 'Restore deployed target' })).toBeNull();
  });

  it('reopens an unchanged pending replacement but blocks layering another draft on it', async () => {
    const first = candidate(1);
    const second = candidate(2);
    const overview = baseOverview();
    overview.regions = [{
      region: 'us-east-1', candidateInstances: 2, stackState: 'OK', targetMode: 'INSTANCES', covered: 1, reporting: 1,
      configured: true, targetInstanceIds: [first.instanceId], pendingTargetChange: true, targetRevision: 'pending-revision',
    }];
    mocks.regionPlan.mockResolvedValue({
      region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE',
      updateUrl: 'https://console.aws.amazon.com/cloudformation/update', parameters: { TargetMode: 'InstanceIds', InstanceIds: first.instanceId },
    });
    draw(overview, [first, second]);

    expect(screen.getByRole('alert')).toHaveTextContent(/A replacement is pending/);
    expect(screen.getByRole('button', { name: 'Review pending replacement' })).toBeEnabled();
    fireEvent.click(screen.getByRole('checkbox', { name: `Target ${second.instanceId}` }));
    expect(screen.getAllByRole('alert').some((alert) => /Apply the pending Manage change in AWS or restore the deployed target/.test(alert.textContent ?? ''))).toBe(true);
    expect(screen.getByRole('button', { name: 'Review pending replacement' })).toBeDisabled();
    fireEvent.click(screen.getByRole('checkbox', { name: `Target ${second.instanceId}` }));
    fireEvent.click(screen.getByRole('button', { name: 'Review pending replacement' }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm replacement for us-east-1' }));

    expect(await screen.findByRole('button', { name: 'Update stack in us-east-1' })).toBeInTheDocument();
    expect(mocks.regionPlan).toHaveBeenCalledWith(42, 'us-east-1', {
      targetMode: 'INSTANCES', instanceIds: [first.instanceId], expectedTargetRevision: 'pending-revision',
    });
    expect(mocks.addInstances).not.toHaveBeenCalled();
  });
});
