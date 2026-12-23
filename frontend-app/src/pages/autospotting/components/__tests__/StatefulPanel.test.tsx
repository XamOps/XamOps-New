import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import StatefulPanel, { strandedSlots } from '../StatefulPanel';
import { slotOf } from '../InstancesTab';
import { CHECKLIST, STATEFUL_FIX, statefulFix } from '../statefulText';
import { reasonForError } from '../reasons';
import { AutoSpottingApiError } from '../../../../api/autospottingApi';
afterEach(() => vi.unstubAllGlobals());
const URL_RE = /\/accounts\/7\/groups\/g-1\/stateful$/;
const status = (over: Record<string, unknown> = {}) => ({
  featureEnabled: true,
  accountAllowed: true,
  state: 'NONE',
  acknowledgements: [],
  requiredAcknowledgements: [],
  missingAcknowledgements: [],
  blockers: [],
  warnings: [],
  slots: [],
  handoffs: [],
  maxSlots: 20,
  maxVolumesPerSlot: 1,
  documentName: null,
  ...over,
});
describe('StatefulPanel', () => {
  it('renders nothing while the feature is off for the backend (a non-stateful account sees no change)', async () => {
    installFetch([{ match: URL_RE, responses: [{ body: status({ featureEnabled: false }) }] }]);
    const { container } = renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    await waitFor(() => expect(container.querySelector('section')).toBeNull());
  });
  it('renders nothing when the account is not on the first-release allowlist', async () => {
    installFetch([{ match: URL_RE, responses: [{ body: status({ accountAllowed: false }) }] }]);
    const { container } = renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    await waitFor(() => expect(container.querySelector('section')).toBeNull());
  });
  it('renders nothing when the backend answers 404 (feature off)', async () => {
    installFetch([{ match: URL_RE, responses: [{ status: 404, body: { code: 'AS_STATEFUL_NOT_ENABLED' } }] }]);
    const { container } = renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    await waitFor(() => expect(container.querySelector('section')).toBeNull());
  });
  it('shows the blockers with their fix text and the checklist, and keeps Declare disabled until every acknowledgement is ticked', async () => {
    installFetch([
      {
        match: URL_RE,
        responses: [
          {
            body: status({
              state: 'DECLARED',
              requiredAcknowledgements: ['ACK_ROOT_NOT_PRESERVED', 'ACK_AZ_BOUND'],
              blockers: [{ id: 'b-STATEFUL_NO_SSM', code: 'STATEFUL_NO_SSM', text: 'These instances are not Online in Systems Manager: i-1.' }],
            }),
          },
        ],
      },
    ]);
    renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    expect(await screen.findByText('Blocked: These instances are not Online in Systems Manager: i-1.')).toBeInTheDocument();
    expect(screen.getByText(STATEFUL_FIX.STATEFUL_NO_SSM)).toBeInTheDocument();
    expect(screen.getByText(CHECKLIST[0])).toBeInTheDocument();
    const declare = screen.getByRole('button', { name: 'Update declaration' });
    expect(declare).toBeDisabled();
    await userEvent.click(screen.getByLabelText(/data on the root volume is not kept/));
    expect(declare).toBeDisabled();
    await userEvent.click(screen.getByLabelText(/only moves within its own Availability Zone/));
    expect(declare).toBeEnabled();
  });
  it('sends the declaration with the ticked acknowledgements', async () => {
    const { calls } = installFetch([
      { match: URL_RE, responses: [{ body: status({ requiredAcknowledgements: ['ACK_AZ_BOUND'] }) }] },
      { method: 'PUT', match: URL_RE, responses: [{ body: status({ state: 'DECLARED', requiredAcknowledgements: ['ACK_AZ_BOUND'], acknowledgements: ['ACK_AZ_BOUND'] }) }] },
    ]);
    renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    await userEvent.click(await screen.findByLabelText(/only moves within its own Availability Zone/));
    await userEvent.click(screen.getByRole('button', { name: 'Declare this group stateful' }));
    await waitFor(() => expect(calls.some(c => c.method === 'PUT')).toBe(true));
    const put = calls.find(c => c.method === 'PUT')!;
    expect(put.body).toMatchObject({ declared: true, statelessAcknowledged: false, acknowledgements: ['ACK_AZ_BOUND'] });
  });
  it('lets the customer confirm a suspected group is stateless', async () => {
    const { calls } = installFetch([
      { match: URL_RE, responses: [{ body: status({ blockers: [{ id: 'b', code: 'STATEFUL_SUSPECTED', text: 'This group looks like it keeps data on a disk.' }] }) }] },
      { method: 'PUT', match: URL_RE, responses: [{ body: status({ state: 'STATELESS' }) }] },
    ]);
    renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    await userEvent.click(await screen.findByRole('button', { name: 'This group is stateless' }));
    await waitFor(() => expect(calls.some(c => c.method === 'PUT')).toBe(true));
    expect(calls.find(c => c.method === 'PUT')!.body).toMatchObject({ declared: false, statelessAcknowledged: true });
    expect(await screen.findByText(/You confirmed this group is stateless/)).toBeInTheDocument();
  });
  it('lists the slots with plain state words and warns about an unclaimed volume without offering a delete', async () => {
    installFetch([
      {
        match: URL_RE,
        responses: [
          {
            body: status({
              state: 'ACTIVE',
              slots: [
                { name: 'data-0', az: 'ap-south-1a', state: 'ATTACHED', owner: 'i-1', volumeIds: ['vol-1'], mountPath: '/data', generation: 3, availableSince: null },
                { name: 'data-1', az: 'ap-south-1b', state: 'STRANDED', owner: null, volumeIds: ['vol-2'], mountPath: '/data', generation: 1, availableSince: '2026-12-24T10:00:00Z' },
              ],
              handoffs: [{ id: 'h1', trigger: 'LAUNCH_HOOK', status: 'FAILED', decision: 'MOVE', decisionRow: '2', donor: 'i-1', recipient: 'i-3', errorCode: 'HANDOFF_ABORTED', createdAt: '2026-12-24T10:00:00Z', finishedAt: null }],
            }),
          },
        ],
      },
    ]);
    renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    expect(await screen.findByText('In use')).toBeInTheDocument();
    expect(screen.getAllByText('Unclaimed').length).toBeGreaterThan(0);
    expect(screen.getByText('A data volume is waiting for an instance')).toBeInTheDocument();
    expect(screen.getByText(/Stopped: HANDOFF_ABORTED/)).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: /delete/i })).toBeNull();
    expect(screen.getByRole('button', { name: 'Turn off data protection' })).toBeInTheDocument();
  });
  it('shows a failure in plain words, never a raw provider message', async () => {
    installFetch([
      { match: URL_RE, responses: [{ body: status({ requiredAcknowledgements: ['ACK_AZ_BOUND'] }) }] },
      { method: 'PUT', match: URL_RE, responses: [{ status: 403, body: { code: 'AS_STATEFUL_NOT_AVAILABLE', detail: 'raw provider text' } }] },
    ]);
    renderWithProviders(<StatefulPanel accountId={7} groupId="g-1" />);
    await userEvent.click(await screen.findByLabelText(/only moves within its own Availability Zone/));
    await userEvent.click(screen.getByRole('button', { name: 'Declare this group stateless'.replace('stateless', 'stateful') }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Stateful data preservation is not available for this account yet.');
  });
});
describe('stateful helpers', () => {
  it('finds the stranded slots and the slot an instance owns', () => {
    const slots = [
      { name: 'a', owner: 'i-1', state: 'ATTACHED' },
      { name: 'b', owner: null, state: 'STRANDED' },
    ] as never[];
    expect(strandedSlots(slots).map((s: { name: string }) => s.name)).toEqual(['b']);
    expect(slotOf([{ name: 'a', owner: 'i-1' }], 'i-1')).toBe('a');
    expect(slotOf([{ name: 'a', owner: 'i-1' }], 'i-2')).toBeNull();
  });
  it('has fix text for every blocking code of the design and none for an unknown one', () => {
    for (const code of ['STATEFUL_SUSPECTED', 'STATEFUL_DECLARED_UNPREPARED', 'STATEFUL_NO_PRESERVABLE_VOLUME', 'STATEFUL_NO_SSM',
      'STATEFUL_VOLUME_MULTIATTACH', 'STATEFUL_SLOT_COUNT', 'STATEFUL_HOOK_SCRIPT_MISSING', 'STATEFUL_INSTANCE_STORE', 'STATEFUL_NOT_NITRO',
      'STATEFUL_STACK_TOO_OLD', 'STATEFUL_STACK_DISABLED', 'STATEFUL_REGION_NOT_READY', 'STATEFUL_EVENT_PATH_NOT_ACTIVE']) {
      expect(statefulFix(code), code).toBeTruthy();
    }
    expect(statefulFix('SOMETHING_ELSE')).toBeNull();
  });
  it('maps the stateful API codes to plain text', () => {
    const e = (code: string) => new AutoSpottingApiError({ status: 409, code, detail: 'raw', retryable: false });
    expect(reasonForError(e('AS_STATEFUL_ACTIVE'))).toContain('Revert the group');
    expect(reasonForError(e('AS_STATEFUL_DISABLING'))).toContain('being removed');
  });
});
describe('overlap hours in the cost view (PD-09)', () => {
  it('states the held hours and that they are deducted, and that storage is not part of savings', async () => {
    const { overlapLine } = await import('../SavingsTab');
    const text = overlapLine(1.5);
    expect(text).toContain('1.50 hours');
    expect(text).toContain('deducted from the savings');
    expect(text).toContain('storage is your normal cost');
  });
});
