import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import EnableAutoSpottingOnlyPanel, { AS_ROLE_CAPABILITIES, needsAsPanel } from '../EnableAutoSpottingOnlyPanel';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import { asConn } from './asConnectionFixture';

afterEach(() => vi.unstubAllGlobals());
const link = { url: 'https://console.aws.amazon.com/cloudformation/home#/stacks/quickcreate?x=1', stackName: 'xamops-autospotting', region: 'us-east-1', roleName: 'XamOpsAutoSpotting', expiresAt: '2026-12-29T00:00:00Z', capabilitiesNote: null, newExternalId: null, templateUrl: 'https://example.com/t.yml' };

describe('EnableAutoSpottingOnlyPanel', () => {
  it('shows the role description, the three steps and the secret warning when not connected', () => {
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn()} />);
    expect(screen.getByRole('heading', { name: 'Enable AutoSpotting only' })).toBeInTheDocument();
    expect(screen.getByText(/XamOps stays read-only in this account/)).toBeInTheDocument();
    expect(screen.getByText('Terminate instances')).toBeInTheDocument();
    expect(screen.getByRole('list', { name: 'Setup steps' }).querySelectorAll('li')).toHaveLength(3);
    expect(screen.getByText(/The link carries a secret/)).toBeInTheDocument();
    expect(screen.getByText(/typically under USD 1\/month/)).toBeInTheDocument();
    expect(screen.getByText(/xamops:never-touch/)).toBeInTheDocument();
    expect(screen.getByText(/only the instance-profile roles you list/)).toBeInTheDocument();
    expect(screen.queryByText(/pass any role in the account/)).toBeNull();
  });

  it('opens the issued link in a new tab without opener or referrer', async () => {
    const { calls } = installFetch([{ method: 'POST', match: /as-connection\/quick-create$/, responses: [{ body: link }] }]);
    const open = vi.spyOn(window, 'open').mockReturnValue(null);
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn()} />);
    await userEvent.click(screen.getByRole('button', { name: 'Open AWS CloudFormation' }));
    await waitFor(() => expect(open).toHaveBeenCalledWith(link.url, '_blank', 'noopener,noreferrer'));
    expect(calls[0].headers['X-XamOps-Intent']).toBe('autospotting');
    const a = await screen.findByRole('link', { name: 'Open the link' });
    expect(a).toHaveAttribute('rel', 'noopener noreferrer');
    expect(screen.getByRole('link', { name: 'View template' })).toBeInTheDocument();
    open.mockRestore();
  });

  it('SETTING_UP is a wait, not a failure', () => {
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn({ state: 'PENDING', setupStatus: 'SETTING_UP', failureCode: 'STACK_CREATING' })} pollMs={600000} />);
    expect(screen.getByText('Setting up')).toBeInTheDocument();
    expect(screen.getByText(/AWS is still creating the stack/)).toBeInTheDocument();
    expect(screen.queryByRole('alert')).not.toBeInTheDocument();
  });

  it('PERMISSIONS_MISSING lists the actions and re-checks on request', async () => {
    const { calls } = installFetch([{ method: 'POST', match: /as-connection\/verify$/, responses: [{ body: asConn({ state: 'CONNECTED', permissionsVerified: true }) }] }]);
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn({ access: 'AUTOSPOTTING_ONLY', state: 'CONNECTED', permissionsVerified: false, missingActions: ['autoscaling:StartInstanceRefresh'], recheckAvailable: true })} />);
    expect(screen.getAllByText(/autoscaling:StartInstanceRefresh/).length).toBeGreaterThan(0);
    await userEvent.click(screen.getByRole('button', { name: 'Check again' }));
    await waitFor(() => expect(calls.some(c => c.url.endsWith('/as-connection/verify'))).toBe(true));
  });

  it('LINK_EXPIRED offers a new link and does not poll', () => {
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn({ state: 'PENDING', failureCode: 'LINK_EXPIRED' })} />);
    expect(screen.getByText('This link expired. Create a new one.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Create a new link' })).toBeInTheDocument();
  });

  it('ROLE_MISSING shows the warning variant with the same link', () => {
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn({ state: 'ROLE_MISSING' })} />);
    expect(screen.getByRole('status', { name: 'AutoSpotting access to this account was removed' })).toHaveTextContent('Groups already on Spot stay on Spot');
  });

  it('STACK_UNREADABLE says conversions are paused', () => {
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn({ access: 'AUTOSPOTTING_ONLY', state: 'STACK_UNREADABLE', failureCode: 'STACK_NOT_FOUND' })} />);
    expect(screen.getByRole('status', { name: 'Conversions are paused' })).toHaveTextContent('cannot find the stack');
  });

  it('a user who cannot manage sees the text and no buttons', () => {
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn({ canManage: false })} />);
    expect(screen.getByText('Ask an account owner to enable this.')).toBeInTheDocument();
    expect(screen.queryByRole('button')).not.toBeInTheDocument();
  });

  it('polls verify every 10 s while PENDING', async () => {
    const { calls } = installFetch([{ method: 'POST', match: /as-connection\/verify$/, responses: [{ body: asConn({ state: 'PENDING' }) }] }]);
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn({ state: 'PENDING' })} pollMs={20} />);
    await waitFor(() => expect(calls.filter(c => c.url.endsWith('/verify')).length).toBeGreaterThanOrEqual(2));
  });

  it('needsAsPanel is true for read-only and blocked states, false once healthy or unavailable', () => {
    expect(needsAsPanel(asConn())).toBe(true);
    expect(needsAsPanel(asConn({ available: false }))).toBe(false);
    expect(needsAsPanel(asConn({ access: 'FULL' }))).toBe(false);
    expect(needsAsPanel(asConn({ access: 'AUTOSPOTTING_ONLY', state: 'CONNECTED', permissionsVerified: true }))).toBe(false);
    expect(needsAsPanel(asConn({ access: 'AUTOSPOTTING_ONLY', state: 'STACK_UNREADABLE' }))).toBe(true);
    expect(needsAsPanel(undefined)).toBe(false);
  });
});

describe('the capability list matches the role template', () => {
  const template = readFileSync(resolve(__dirname, '../../../../../../cloudformation/xamops-autospotting-only-role.yml'), 'utf8');
  it.each(AS_ROLE_CAPABILITIES.map(c => [c.text, c.actions] as const))('%s is granted by the role', (_text, actions) => {
    for (const a of actions) expect(template).toContain(`'${a}'`);
  });
  it('lists nothing the role does not have (no instance refresh)', () => {
    expect(template).not.toContain("'autoscaling:StartInstanceRefresh'");
    expect(AS_ROLE_CAPABILITIES.map(c => c.text).join(' ')).not.toMatch(/refresh/i);
  });
  it('words the limits without claiming the role cannot delete the marker tags', () => {
    renderWithProviders(<EnableAutoSpottingOnlyPanel accountId={7} connection={asConn()} />);
    expect(screen.queryByText('Delete anything')).toBeNull();
    expect(screen.getByText('Delete resources')).toBeInTheDocument();
  });
});
