import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AddEc2Flow } from './AddEc2Flow';
import type { XpAddInstancesResponse, XpInstanceCandidate, XpSetupOverview } from '../../../types/xampulse';

const mocks = vi.hoisted(() => ({
  addInstances: vi.fn(),
  regionPlan: vi.fn(),
  applyStack: vi.fn(),
  stackStatus: vi.fn(),
  useCandidates: vi.fn(),
  useSetup: vi.fn(),
}));

vi.mock('../../../api/xampulseSetupApi', () => ({
  xampulseSetupApi: { addInstances: mocks.addInstances, regionPlan: mocks.regionPlan, applyStack: mocks.applyStack, stackStatus: mocks.stackStatus },
}));
vi.mock('../../../hooks/xampulse/useXamPulseQueries', () => ({
  useInstanceCandidates: mocks.useCandidates,
  useSetupOverview: mocks.useSetup,
}));
vi.mock('../../../contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }));
vi.mock('../../../contexts/PermissionGapContext', () => ({
  usePermissionGapContext: () => ({
    impacted: [{
      accountId: '111122223333', accountName: 'Production', provider: 'AWS', accessType: null, health: 'DEGRADED', summary: null,
      gaps: [
        { service: 'ssm', action: 'ssm:DescribeInstanceInformation' },
        { service: 'ssm', action: 'ssm:SendCommand' },
        { service: 'ec2', action: 'ec2:DescribeInstances' },
      ],
    }],
  }),
}));

const instanceId = (number: number): string => `i-${number.toString(16).padStart(17, '0')}`;

function candidate(number: number, patch: Partial<XpInstanceCandidate> = {}): XpInstanceCandidate {
  const id = instanceId(number);
  return {
    instanceId: id, name: `server-${number}`, region: 'us-east-1', platform: 'LINUX', state: 'running', tags: { Owner: 'platform', Existing: 'keep-me' },
    ssmManaged: true, inScope: false, collectionLevel: 'T1', agent: { status: 'NONE' }, ...patch,
  };
}

function tagOverview(): XpSetupOverview {
  return {
    state: 'CONNECTED', demo: false, homeRegion: 'us-east-1',
    regions: [{ region: 'us-east-1', candidateInstances: 10, stackState: 'OK', targetMode: 'TAG', covered: 6, reporting: 6, configured: true, targetInstanceIds: [], tagKey: 'XamPulse', tagValue: 'enabled' }],
    instances: { total: 10, ssmManaged: 8, inScope: 6, enrolled: 6, reporting: 6, notCovered: 4 }, coveragePct: 100, lastDataAt: '2026-03-01T00:00:00Z',
  };
}

let items: XpInstanceCandidate[];
let overview: XpSetupOverview;
let candidateRefetch: ReturnType<typeof vi.fn>;
let setupRefetch: ReturnType<typeof vi.fn>;

function installQueries(refreshedItems = items, refreshedOverview = overview) {
  candidateRefetch = vi.fn().mockResolvedValue({ data: { items: refreshedItems, page: 0, size: 500, total: refreshedItems.length }, error: null });
  setupRefetch = vi.fn().mockResolvedValue({ data: refreshedOverview, error: null });
  mocks.useCandidates.mockImplementation(() => ({
    data: { items, page: 0, size: 500, total: items.length }, isLoading: false, error: null, refetch: candidateRefetch,
  }));
  mocks.useSetup.mockImplementation(() => ({ data: overview, isLoading: false, error: null, refetch: setupRefetch }));
}

function draw(preselect: string[] = []) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(<QueryClientProvider client={client}><AddEc2Flow accountId={42} overview={overview} preselect={preselect} onClose={() => undefined} /></QueryClientProvider>);
}

beforeEach(() => {
  mocks.addInstances.mockReset();
  mocks.regionPlan.mockReset();
  mocks.useCandidates.mockReset();
  mocks.useSetup.mockReset();
  Object.defineProperty(navigator, 'clipboard', { configurable: true, value: { writeText: vi.fn().mockResolvedValue(undefined) } });
  overview = tagOverview();
  items = [1, 2, 3, 4, 5, 6].map((number) => candidate(number, { inScope: true, agent: { status: 'ACTIVE', lastSeenAt: '2026-03-01T00:00:00Z' } }));
});
afterEach(() => cleanup());

describe('AddEc2Flow', () => {
  it('keeps six tag-targeted instances selected, adds only the eligible seventh, and gives exact manual tag guidance', async () => {
    const seventh = candidate(7);
    const stopped = candidate(8, { state: 'stopped' });
    const offline = candidate(9, { ssmManaged: false });
    const unknownSsm = candidate(10, { ssmManaged: null });
    items = [...items, seventh, stopped, offline, unknownSsm];
    installQueries();
    const response: XpAddInstancesResponse = {
      retainedInScope: 6, selectedNew: 1, alreadyInScope: 0, inScopeAfterSave: 7,
      actions: [{ region: 'us-east-1', kind: 'APPLY_TAG', instanceIds: [seventh.instanceId], tagKey: 'XamPulse', tagValue: 'enabled' }],
    };
    mocks.addInstances.mockResolvedValue(response);

    draw([seventh.instanceId, items[0].instanceId, stopped.instanceId, offline.instanceId, unknownSsm.instanceId, instanceId(11)]);

    await waitFor(() => expect(screen.getByRole('checkbox', { name: `Add ${seventh.instanceId}` })).toBeChecked());
    expect(screen.getAllByText('Already monitored')).toHaveLength(6);
    const instanceTable = screen.getByRole('table', { name: 'Discovered EC2 instances and add eligibility' });
    for (const existing of items.slice(0, 6)) {
      const row = within(instanceTable).getByText(existing.instanceId).closest('tr') as HTMLElement;
      expect(within(row).queryByRole('checkbox')).toBeNull();
    }
    expect(screen.getAllByRole('checkbox')).toHaveLength(1);
    expect(screen.getAllByText(/Stopped\. Start this instance/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Not online in AWS Systems Manager/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Systems Manager eligibility is unknown because the inventory lookup was incomplete/).length).toBeGreaterThan(0);
    expect(screen.getByText(/Not found in this account’s discovered EC2 inventory/)).toBeInTheDocument();
    expect(screen.getByText(/Already monitored; no reselection is needed/)).toBeInTheDocument();
    expect(screen.getByText('ssm:DescribeInstanceInformation')).toBeInTheDocument();
    expect(screen.getByText('ssm:SendCommand')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Review 1 addition' }));
    expect(screen.getByRole('status')).toHaveTextContent('6 existing monitored instances remain monitored. 1 new instance will be added.');
    expect(screen.getByText(/Nothing already monitored will be removed, retagged, unenrolled, or stopped/)).toBeInTheDocument();
    expect(screen.getByText('XamPulse=enabled')).toBeInTheDocument();
    expect(screen.getByText(/It stays exactly as it is/)).toBeInTheDocument();
    expect(screen.getByText(/every other tag remains unchanged/)).toBeInTheDocument();
    expect(mocks.addInstances).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Confirm add 1 instance' }));
    expect(await screen.findByText('EC2 add request saved')).toBeInTheDocument();
    expect(mocks.addInstances).toHaveBeenCalledWith(42, { instanceIds: [seventh.instanceId] });
    expect(mocks.regionPlan).not.toHaveBeenCalled();
    expect(screen.getByText('XamPulse=enabled')).toBeInTheDocument();
    expect(screen.getByText(/Keep every other instance tag unchanged/)).toBeInTheDocument();
    expect(screen.getByText(/does not write the tag and does not need additional EC2 tag-write permission/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: `Open ${seventh.instanceId} in the EC2 console` })).toHaveAttribute('href', expect.stringContaining(`instanceId=${seventh.instanceId}`));
    expect(screen.getByText(/Pending the target tag in AWS\./)).toBeInTheDocument();
    expect(screen.queryByText(/Enrolled and reporting \(confirmed by the backend\)/)).toBeNull();
    expect(screen.getByText(/6 desired in scope/)).toBeInTheDocument();
    expect(screen.getByText('7')).toBeInTheDocument();
  });

  it('explains existing explicit updates and stackless regions, then renders the returned full AWS actions', async () => {
    const existing = candidate(1, { inScope: true, agent: { status: 'ACTIVE' } });
    const explicitNew = candidate(2);
    const stacklessNew = candidate(3, { region: 'eu-west-1' });
    items = [existing, explicitNew, stacklessNew];
    overview = {
      ...tagOverview(),
      regions: [
        { region: 'us-east-1', candidateInstances: 2, stackState: 'OK', targetMode: 'INSTANCES', covered: 1, reporting: 1, configured: true, targetInstanceIds: [existing.instanceId] },
        { region: 'eu-west-1', candidateInstances: 1, stackState: 'NONE', targetMode: 'INSTANCES', covered: 0, reporting: 0, configured: false, targetInstanceIds: [] },
      ],
      instances: { total: 3, ssmManaged: 3, inScope: 1, enrolled: 1, reporting: 1, notCovered: 2 }, coveragePct: 100,
    };
    installQueries();
    mocks.addInstances.mockResolvedValue({
      retainedInScope: 1, selectedNew: 2, alreadyInScope: 0, inScopeAfterSave: 3,
      actions: [
        { region: 'us-east-1', kind: 'APPROVE_STACK', instanceIds: [explicitNew.instanceId], stackLink: { region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE', updateUrl: 'https://console.aws.amazon.com/cloudformation/update', parameters: { TargetMode: 'INSTANCES', InstanceIds1: `${existing.instanceId},${explicitNew.instanceId}` } } },
        { region: 'eu-west-1', kind: 'APPROVE_STACK', instanceIds: [stacklessNew.instanceId], stackLink: { region: 'eu-west-1', kind: 'REGIONAL', stackName: 'xp-eu', action: 'CREATE', quickCreateUrl: 'https://console.aws.amazon.com/cloudformation/create' } },
      ],
    } satisfies XpAddInstancesResponse);

    draw();
    fireEvent.click(screen.getByRole('checkbox', { name: `Add ${explicitNew.instanceId}` }));
    fireEvent.click(screen.getByRole('checkbox', { name: `Add ${stacklessNew.instanceId}` }));
    fireEvent.click(screen.getByRole('button', { name: 'Review 2 additions' }));
    expect(screen.getByText(/selected IDs are merged with every existing explicit ID/)).toBeInTheDocument();
    expect(screen.getByText(/No target rule is configured for this region/)).toBeInTheDocument();
    expect(screen.getByText(/1 existing monitored instance remains monitored\. 2 new instances will be added/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Confirm add 2 instances' }));
    // The existing stack is updated from here; the new one is created in AWS with every value filled in.
    expect(await screen.findByRole('button', { name: 'Update stack in us-east-1' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open AWS Create stack for eu-west-1' })).toHaveAttribute('href', expect.stringContaining('cloudformation/create'));
    fireEvent.click(screen.getByRole('button', { name: 'Do it in the AWS console instead' }));
    expect(screen.getByRole('link', { name: 'Open AWS Update stack for us-east-1' })).toHaveAttribute('href', expect.stringContaining('cloudformation/update'));
    expect(screen.getByText(`${existing.instanceId},${explicitNew.instanceId}`)).toBeInTheDocument();
    expect(mocks.regionPlan).not.toHaveBeenCalled();
  });

  it('blocks pending, deploying, and failed regions with state-specific guidance', () => {
    items = [
      candidate(7, { region: 'us-east-1' }),
      candidate(8, { region: 'eu-west-1' }),
      candidate(9, { region: 'ap-south-1' }),
    ];
    overview = {
      ...tagOverview(),
      regions: [
        { region: 'us-east-1', candidateInstances: 1, stackState: 'OK', targetMode: 'TAG', covered: 0, reporting: 0, configured: true, tagKey: 'XamPulse', tagValue: 'enabled', pendingTargetChange: true },
        { region: 'eu-west-1', candidateInstances: 1, stackState: 'DEPLOYING', targetMode: 'INSTANCES', covered: 0, reporting: 0, configured: true, targetInstanceIds: [] },
        { region: 'ap-south-1', candidateInstances: 1, stackState: 'FAILED', targetMode: 'INSTANCES', covered: 0, reporting: 0, configured: true, targetInstanceIds: [] },
      ],
      instances: { total: 3, ssmManaged: 3, inScope: 0, enrolled: 0, reporting: 0, notCovered: 3 },
    };
    installQueries();

    draw();

    expect(screen.queryByRole('checkbox')).toBeNull();
    expect(screen.getAllByText(/Apply it in AWS or restore the deployed target/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/is deploying\. Wait for it to finish/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/failed\. Repair or delete that stack/).length).toBeGreaterThan(0);
    expect(screen.getByRole('link', { name: 'Open existing stack list for ap-south-1' })).toHaveAttribute('href', expect.stringContaining('cloudformation'));
    expect(screen.getByRole('button', { name: 'Review 0 additions' })).toBeDisabled();
    expect(mocks.addInstances).not.toHaveBeenCalled();
  });

  it('reports an idempotent concurrent result honestly and claims reporting only after refreshed ACTIVE state', async () => {
    const selected = candidate(7);
    items = [...items, selected];
    const refreshed = items.map((item) => item.instanceId === selected.instanceId
      ? { ...item, inScope: true, agent: { status: 'ACTIVE' as const, lastSeenAt: '2026-03-01T00:01:00Z' } }
      : item);
    const refreshedOverview = { ...overview, instances: { ...overview.instances, inScope: 7, enrolled: 7, reporting: 7, notCovered: 3 } };
    installQueries(refreshed, refreshedOverview);
    mocks.addInstances.mockResolvedValue({
      retainedInScope: 7, selectedNew: 0, alreadyInScope: 1, inScopeAfterSave: 7,
      actions: [{ region: 'us-east-1', kind: 'APPROVE_STACK', instanceIds: [selected.instanceId], stackLink: { region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE', updateUrl: 'https://console.aws.amazon.com/cloudformation/update', parameters: { TargetMode: 'INSTANCES', InstanceIds1: selected.instanceId } } }],
    } satisfies XpAddInstancesResponse);

    draw();
    expect(screen.queryByText(/Enrolled and reporting \(confirmed by the backend\)/)).toBeNull();
    fireEvent.click(screen.getByRole('checkbox', { name: `Add ${selected.instanceId}` }));
    fireEvent.click(screen.getByRole('button', { name: 'Review 1 addition' }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm add 1 instance' }));

    expect(await screen.findByText(/1 selected instance was already in scope/)).toBeInTheDocument();
    expect(screen.getByText(/created no duplicate enrollment/)).toBeInTheDocument();
    expect(screen.getByText(/Enrolled and reporting \(confirmed by the backend\)\./)).toBeInTheDocument();
    expect(screen.getByText(/7 desired in scope/)).toBeInTheDocument();
    expect(candidateRefetch).toHaveBeenCalledTimes(1);
    expect(setupRefetch).toHaveBeenCalledTimes(1);
  });

  it('does not confirm when the server sent no tag rule (an older backend), and says so instead of a blank key', () => {
    const seventh = candidate(7);
    items = [...items, seventh];
    const { configured: _c, tagKey: _k, tagValue: _v, targetInstanceIds: _t, ...older } = overview.regions[0];
    overview = { ...overview, regions: [older] };
    installQueries();

    draw();
    fireEvent.click(screen.getByRole('checkbox', { name: `Add ${seventh.instanceId}` }));
    fireEvent.click(screen.getByRole('button', { name: 'Review 1 addition' }));

    expect(screen.queryByText(/key unavailable/)).toBeNull();
    expect(screen.getByRole('alert')).toHaveTextContent(/could not read the target rule for us-east-1 from the server/);
    expect(screen.getByRole('button', { name: 'Confirm add 1 instance' })).toBeDisabled();
  });

  it('names a failed add as a failed add and shows the server message and request id', async () => {
    const seventh = candidate(7);
    items = [...items, seventh];
    installQueries();
    const { XpApiError } = await import('../../../api/xampulseErrors');
    mocks.addInstances.mockRejectedValue(new XpApiError('XP_STORE_UNAVAILABLE', 'Unexpected error.', 500, 'req-77'));

    draw();
    fireEvent.click(screen.getByRole('checkbox', { name: `Add ${seventh.instanceId}` }));
    fireEvent.click(screen.getByRole('button', { name: 'Review 1 addition' }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm add 1 instance' }));

    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Could not add the instances.');
    expect(alert).toHaveTextContent('Something went wrong on the server.');
    expect(alert).not.toHaveTextContent(/not reachable/);
    expect(alert).toHaveTextContent('req-77');
  });

  it('lets an explicit-ID instance that never enrolled get its AWS approval link again, without calling it monitored', async () => {
    const waiting = candidate(7, { inScope: true, agent: { status: 'NONE' } });
    items = [...items, waiting];
    overview = {
      ...overview,
      regions: [{ region: 'us-east-1', candidateInstances: 7, stackState: 'OK', targetMode: 'INSTANCES', covered: 7, reporting: 6, configured: true, targetInstanceIds: items.map((item) => item.instanceId) }],
      instances: { ...overview.instances, inScope: 7 },
    };
    installQueries();
    mocks.addInstances.mockResolvedValue({
      retainedInScope: 7, selectedNew: 0, alreadyInScope: 1, inScopeAfterSave: 7,
      actions: [{ region: 'us-east-1', kind: 'APPROVE_STACK', instanceIds: [waiting.instanceId], stackLink: { region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE', updateUrl: 'https://console.aws.amazon.com/cloudformation/update', parameters: { TargetMode: 'InstanceIds', InstanceIds: items.map((item) => item.instanceId).join(',') } } }],
    } satisfies XpAddInstancesResponse);

    draw();
    expect(screen.getAllByText('Already monitored')).toHaveLength(6);
    fireEvent.click(screen.getByRole('checkbox', { name: `Get the AWS approval link again for ${waiting.instanceId}` }));
    fireEvent.click(screen.getByRole('button', { name: 'Review 1 addition' }));
    expect(screen.getByRole('status')).toHaveTextContent('0 new instances will be added.');
    expect(screen.getByText(/already in the target but never enrolled/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Get the AWS approval link again' }));

    expect(await screen.findByRole('button', { name: 'Update stack in us-east-1' })).toBeInTheDocument();
    expect(mocks.addInstances).toHaveBeenCalledWith(42, { instanceIds: [waiting.instanceId] });
    expect(mocks.regionPlan).not.toHaveBeenCalled();
  });

  it('adds an untagged instance by instance ID next to the tag rule, leaving the rule and connected instances alone', async () => {
    const redis = candidate(7, { name: 'redis' });
    const cache = candidate(8, { name: 'cache' });
    items = [...items, redis, cache];
    installQueries();
    const templateUrl = 'https://templates.example.com/xamops-xampulse.yml';
    mocks.addInstances.mockResolvedValue({
      retainedInScope: 6, selectedNew: 2, alreadyInScope: 0, inScopeAfterSave: 8,
      actions: [
        { region: 'us-east-1', kind: 'APPLY_TAG', instanceIds: [cache.instanceId], tagKey: 'XamPulse', tagValue: 'enabled' },
        { region: 'us-east-1', kind: 'APPROVE_STACK', instanceIds: [redis.instanceId], stackLink: { region: 'us-east-1', kind: 'GLOBAL', stackName: 'xp-main', action: 'UPDATE', updateUrl: 'https://console.aws.amazon.com/cloudformation/update', templateUrl, parameters: { TargetMode: 'Tag', ObserveTagKey: 'XamPulse', ObserveTagValue: 'enabled', InstanceIds: redis.instanceId } } },
      ],
    } satisfies XpAddInstancesResponse);

    draw();
    fireEvent.click(screen.getByRole('checkbox', { name: `Add ${redis.instanceId}` }));
    fireEvent.click(screen.getByRole('checkbox', { name: `Add ${cache.instanceId}` }));
    const how = screen.getByRole('group', { name: `How to add ${redis.instanceId}` });
    expect(within(how).getByRole('radio', { name: /Add the tag/ })).toBeChecked();
    fireEvent.click(within(how).getByRole('radio', { name: 'By instance ID (no tag)' }));
    fireEvent.click(screen.getByRole('button', { name: 'Review 2 additions' }));

    expect(screen.getByText(/It stays exactly as it is/)).toBeInTheDocument();
    expect(screen.getByText('By instance ID (no tag):').parentElement).toHaveTextContent(redis.instanceId);
    expect(screen.getByText('By instance ID (no tag):').parentElement).toHaveTextContent('Connected instances are not touched');
    expect(screen.getByText('By tag:').parentElement).toHaveTextContent(cache.instanceId);
    fireEvent.click(screen.getByRole('button', { name: 'Confirm add 2 instances' }));

    expect(await screen.findByText('EC2 add request saved')).toBeInTheDocument();
    expect(mocks.addInstances).toHaveBeenCalledWith(42, { instanceIds: [redis.instanceId, cache.instanceId], byInstanceId: [redis.instanceId] });
    expect(screen.getByRole('button', { name: 'Update stack in us-east-1' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Do it in the AWS console instead' }));
    expect(screen.getByRole('link', { name: 'Open AWS Update stack for us-east-1' })).toBeInTheDocument();
    expect(screen.getByText(/Replace existing template/)).toBeInTheDocument();
    expect(screen.getByText(templateUrl)).toBeInTheDocument();
    expect(screen.getByText('XamPulse=enabled')).toBeInTheDocument();
  });
});
