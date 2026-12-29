import { describe, it, expect, afterEach, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import RotateAsDialog, { ROTATE_AS_COPY } from '../RotateAsDialog';
import AsConnectionStatus from '../AsConnectionStatus';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import { asConn } from './asConnectionFixture';

afterEach(() => vi.unstubAllGlobals());

const issued = {
  url: 'https://console.aws.amazon.com/cloudformation/home?region=ap-south-1#/stacks/update?stackId=abc',
  stackName: 'XamOps-AutoSpotting-Acme',
  region: 'ap-south-1',
  roleName: 'XamOpsAutoSpottingRole',
  expiresAt: '2027-01-02T10:00:00Z',
  capabilitiesNote: null,
  newExternalId: '11111111-2222-3333-4444-555555555555',
  templateUrl: 'https://b.s3.ap-south-1.amazonaws.com/o.yml',
};

describe('RotateAsDialog', () => {
  it('asks first, calls rotate once, then shows the link, the new ExternalId and the expiry', async () => {
    const { calls } = installFetch([{ method: 'POST', match: /as-connection\/rotate$/, responses: [{ body: issued }] }]);
    renderWithProviders(<RotateAsDialog accountId={7} onClose={() => {}} />);
    expect(screen.queryByTestId('new-external-id')).not.toBeInTheDocument();
    expect(calls).toHaveLength(0);
    await userEvent.click(screen.getByRole('button', { name: ROTATE_AS_COPY.start }));
    expect(await screen.findByTestId('new-external-id')).toHaveTextContent(issued.newExternalId);
    expect(calls.filter(c => /rotate$/.test(c.url))).toHaveLength(1);
    expect(screen.getByRole('link', { name: ROTATE_AS_COPY.openStack })).toHaveAttribute('href', issued.url);
    expect(screen.getByRole('link', { name: ROTATE_AS_COPY.viewTemplate })).toHaveAttribute('href', issued.templateUrl);
    expect(screen.getByText(/stops working as soon as the stack is updated/)).toBeInTheDocument();
    expect(screen.getByText(ROTATE_AS_COPY.expiresLabel, { exact: false })).toBeInTheDocument();
  });

  it('does not keep the new ExternalId on the page or in the cache after it closes', async () => {
    installFetch([{ method: 'POST', match: /as-connection\/rotate$/, responses: [{ body: issued }] }]);
    const onClose = vi.fn();
    const { rerender, client } = renderWithProviders(<RotateAsDialog accountId={7} onClose={onClose} />);
    await userEvent.click(screen.getByRole('button', { name: ROTATE_AS_COPY.start }));
    await screen.findByTestId('new-external-id');
    await userEvent.click(screen.getByRole('button', { name: ROTATE_AS_COPY.close }));
    expect(onClose).toHaveBeenCalled();
    rerender(<div />);
    expect(document.body.textContent).not.toContain(issued.newExternalId);
    await vi.waitFor(() => expect(JSON.stringify(client.getMutationCache().getAll().map(m => m.state.data ?? null))).not.toContain(issued.newExternalId));
  });

  it('copies the ExternalId', async () => {
    installFetch([{ method: 'POST', match: /as-connection\/rotate$/, responses: [{ body: issued }] }]);
    renderWithProviders(<RotateAsDialog accountId={7} onClose={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: ROTATE_AS_COPY.start }));
    await screen.findByTestId('new-external-id');
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    await userEvent.click(screen.getByRole('button', { name: ROTATE_AS_COPY.copy }));
    expect(writeText).toHaveBeenCalledWith(issued.newExternalId);
    expect(await screen.findByText(ROTATE_AS_COPY.copied)).toBeInTheDocument();
  });

  it('says so in plain words when the connection is gone or the request is rate limited', async () => {
    installFetch([{ method: 'POST', match: /as-connection\/rotate$/, responses: [{ status: 409, body: { code: 'AS_ONLY_NOT_CONNECTED', detail: 'x' } }] }]);
    renderWithProviders(<RotateAsDialog accountId={7} onClose={() => {}} />);
    await userEvent.click(screen.getByRole('button', { name: ROTATE_AS_COPY.start }));
    expect(await screen.findByRole('alert')).toHaveTextContent(ROTATE_AS_COPY.notAvailable);
    vi.unstubAllGlobals();
    installFetch([{ method: 'POST', match: /as-connection\/rotate$/, responses: [{ status: 429, body: { code: 'AS_RATE_LIMITED', detail: 'raw provider text' } }] }]);
    await userEvent.click(screen.getByRole('button', { name: ROTATE_AS_COPY.start }));
    expect(await screen.findByRole('alert')).toHaveTextContent('XamOps checked a moment ago. Try again in a few seconds.');
  });
});

describe('Rotate in the AutoSpotting menu', () => {
  const only = asConn({ access: 'AUTOSPOTTING_ONLY', state: 'CONNECTED', templateVersion: 'as-2026.12.1' });
  it.each(['CONNECTED', 'STACK_UNREADABLE', 'ROLE_MISSING'] as const)('is offered to an owner in %s', async state => {
    const onRotate = vi.fn();
    render(<AsConnectionStatus connection={{ ...only, state }} onDisconnect={() => {}} onRotate={onRotate} />);
    await userEvent.click(screen.getByRole('button', { name: 'AutoSpotting menu' }));
    await userEvent.click(screen.getByRole('menuitem', { name: ROTATE_AS_COPY.menuItem }));
    expect(onRotate).toHaveBeenCalledTimes(1);
  });
  it('is hidden when the user cannot manage, and for a pending setup', () => {
    render(<AsConnectionStatus connection={{ ...only, canManage: false }} onDisconnect={() => {}} onRotate={() => {}} />);
    expect(screen.queryByRole('button', { name: 'AutoSpotting menu' })).not.toBeInTheDocument();
    const pending = render(<AsConnectionStatus connection={{ ...only, state: 'PENDING' }} onDisconnect={() => {}} onRotate={() => {}} />);
    expect(pending.container.querySelector('[aria-label="AutoSpotting menu"]')).toBeNull();
  });
  it('does not read as healthy when the permission check failed', () => {
    render(<AsConnectionStatus connection={{ ...only, permissionsVerified: false }} onDisconnect={() => {}} />);
    expect(screen.getByText('AutoSpotting only, permissions missing')).toBeInTheDocument();
  });
});
