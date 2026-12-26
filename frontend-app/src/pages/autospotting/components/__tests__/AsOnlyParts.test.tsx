import { describe, it, expect, afterEach, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import AsConnectionStatus from '../AsConnectionStatus';
import DisconnectAsDialog from '../DisconnectAsDialog';
import UpdateStackBanner from '../UpdateStackBanner';
import GroupTable from '../GroupTable';
import { awsAdapter } from '../../adapters/awsAdapter';
import { installFetch, renderWithProviders, row } from '../../__tests__/helpers';
import { asConn } from './asConnectionFixture';

afterEach(() => vi.unstubAllGlobals());
const only = asConn({ access: 'AUTOSPOTTING_ONLY', state: 'CONNECTED', templateVersion: 'as-2026.12.1' });

describe('AsConnectionStatus', () => {
  it('shows the chip with the version and offers Disconnect to owners', async () => {
    const onDisconnect = vi.fn();
    render(<AsConnectionStatus connection={only} onDisconnect={onDisconnect} />);
    expect(screen.getByText('AutoSpotting only')).toBeInTheDocument();
    expect(screen.getByText('as-2026.12.1')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'AutoSpotting menu' }));
    await userEvent.click(screen.getByRole('menuitem', { name: 'Disconnect AutoSpotting' }));
    expect(onDisconnect).toHaveBeenCalled();
  });
  it('shows an Update link from the guide and hides Disconnect when the user cannot manage', () => {
    const guide = { consoleUrl: 'https://console.aws.amazon.com/x', templateUrl: 't', currentVersion: 'a', latestVersion: 'b', parametersToKeep: [] };
    render(<AsConnectionStatus connection={{ ...only, updateRequired: true, canManage: false }} updateGuide={guide} onDisconnect={() => {}} />);
    expect(screen.getByRole('link', { name: 'Update' })).toHaveAttribute('href', guide.consoleUrl);
    expect(screen.queryByRole('button', { name: 'AutoSpotting menu' })).not.toBeInTheDocument();
  });
  it('renders nothing when there is no connection', () => {
    const { container } = render(<AsConnectionStatus connection={asConn()} onDisconnect={() => {}} />);
    expect(container).toBeEmptyDOMElement();
  });
});

describe('DisconnectAsDialog', () => {
  it('lists blocking and still converted groups from the 409', async () => {
    installFetch([{ method: 'POST', match: /disconnect$/, responses: [{ status: 409, body: {
      code: 'AS_ONLY_GROUPS_MANAGED', detail: 'x',
      blocking: [{ groupId: 'g1', groupKey: 'us-east-1/web', state: 'ACTIVE' }],
      stillConverted: [{ groupId: 'g2', groupKey: 'us-east-1/api', state: 'PAUSED' }], revertAllPath: '/x' } }] }]);
    const onRevertAll = vi.fn();
    renderWithProviders(<DisconnectAsDialog accountId={7} connection={only} onClose={() => {}} onRevertAll={onRevertAll} />);
    await userEvent.click(screen.getByRole('button', { name: 'Disconnect' }));
    expect(await screen.findByText('Revert these groups first')).toBeInTheDocument();
    expect(screen.getByText('us-east-1/web')).toBeInTheDocument();
    expect(screen.getByText('Still converted')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Revert all' }));
    expect(onRevertAll).toHaveBeenCalled();
  });
  it('needs the owner confirmation in ROLE_MISSING and sends it', async () => {
    const { calls } = installFetch([{ method: 'POST', match: /disconnect$/, responses: [{ body: asConn({ state: 'DISCONNECTED' }) }] }]);
    const onClose = vi.fn();
    renderWithProviders(<DisconnectAsDialog accountId={7} connection={asConn({ state: 'ROLE_MISSING' })} onClose={onClose} />);
    const btn = screen.getByRole('button', { name: 'Disconnect' });
    expect(btn).toBeDisabled();
    await userEvent.click(screen.getByRole('checkbox'));
    await userEvent.click(btn);
    await vi.waitFor(() => expect(onClose).toHaveBeenCalled());
    expect(calls[0].body).toEqual({ confirmRoleMissing: true });
  });
});

describe('UpdateStackBanner AutoSpotting variant', () => {
  const caps = { applicable: true, templateVersion: 'as-1', latestVersion: 'as-2', updateRequired: true, missing: [{ code: 'X', label: 'a new action' }] };
  it('names the AutoSpotting stack and links to the console update only', () => {
    render(<UpdateStackBanner capabilities={caps} onUpdate={() => {}} consoleHref="https://console.aws.amazon.com/u" asOnly />);
    expect(screen.getByRole('status', { name: 'Update stack' })).toHaveTextContent('The XamOps AutoSpotting stack');
    expect(screen.queryByRole('button', { name: 'Update stack' })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Update in the AWS console' })).toHaveAttribute('href', 'https://console.aws.amazon.com/u');
  });
});

describe('GroupTable preview mode', () => {
  const readOnly = { id: 'b', code: 'READ_ONLY_CONNECTION', text: 'This account is connected read-only' };
  const eligible = row({ id: 'g-9', name: 'search-asg', state: 'UNMANAGED', enableAllowed: false, monthlySavings: 820, blockers: [readOnly] });
  const ineligible = row({
    id: 'g-10', name: 'batch-asg', state: 'UNMANAGED', enableAllowed: false, monthlySavings: 450,
    blockers: [readOnly, { id: 'c', code: 'KUBERNETES_NODES', text: 'Kubernetes node group' }],
  });
  const renderPreview = () => render(<GroupTable rows={[eligible, ineligible]} adapter={awsAdapter} selectedKey={null} onSelect={() => {}} preview />);
  it('shows the caption, no read-only wording and no savings figure', () => {
    renderPreview();
    expect(screen.getByText('Preview. Enable AutoSpotting only to change these.')).toBeInTheDocument();
    expect(screen.queryByText(/connected read-only/)).not.toBeInTheDocument();
    expect(screen.queryByText(/Could save/)).not.toBeInTheDocument();
    expect(screen.queryByText(/820|450/)).not.toBeInTheDocument();
  });
  it('says a group nothing else holds back is not on Spot yet, with no action button', () => {
    renderPreview();
    const r = screen.getByRole('row', { name: /search-asg/ });
    expect(within(r).getByText('Not on Spot yet. Enable AutoSpotting only to turn it on.')).toBeInTheDocument();
    expect(within(r).getByText('Not managed', { selector: 'span' })).toBeInTheDocument();
    expect(within(r).getAllByRole('button').map(b => b.getAttribute('title') ?? b.textContent)).not.toContain('Review plan');
  });
  it('keeps the own reason of a group that cannot be managed', () => {
    renderPreview();
    const r = screen.getByRole('row', { name: /batch-asg/ });
    expect(within(r).getByText('Not supported')).toBeInTheDocument();
    expect(within(r).getByTestId('ineligible-reason')).toHaveTextContent('Kubernetes node groups are managed by nk8.');
  });
  it('shows the read-only reason outside preview mode', () => {
    render(<GroupTable rows={[eligible]} adapter={awsAdapter} selectedKey={null} onSelect={() => {}} />);
    expect(screen.getByRole('row', { name: /search-asg/ })).toHaveTextContent('Not supported');
  });
});
