import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen } from '@testing-library/react';
import { installFetch, renderWithProviders } from '../../__tests__/helpers';
import AuditTab from '../AuditTab';
afterEach(() => vi.unstubAllGlobals());
const entry = (over = {}) => ({
  id: 1,
  occurredAt: '2026-11-09T06:30:00Z',
  eventType: 'PLAN',
  actorType: 'USER',
  actorRole: 'ADMIN',
  operationId: 'op-1',
  planId: null,
  groupId: 'g-1',
  groupKey: 'us-east-1/web-asg',
  action: 'ENABLE',
  outcome: 'SUCCESS',
  errorCode: null,
  ...over,
});
describe('AuditTab', () => {
  it("lists the group's audit entries, filtered by group id, and highlights the operation", async () => {
    const fx = installFetch([{ match: /\/accounts\/7\/audit/, responses: [{ body: [entry(), entry({ id: 2, operationId: 'op-2', action: 'REVERT', errorCode: 'PERMISSION', outcome: 'FAILED' })] }] }]);
    renderWithProviders(<AuditTab accountId={7} groupId="g-1" operationId="op-2" />);
    expect(await screen.findByText('ENABLE')).toBeInTheDocument();
    expect(screen.getByText('REVERT')).toBeInTheDocument();
    expect(screen.getByText('PERMISSION')).toBeInTheDocument();
    expect(screen.getAllByText('USER (ADMIN)', { selector: 'td' })).toHaveLength(2);
    expect(fx.calls[0].url).toContain('groupId=g-1');
    expect(screen.getByText('op-2').closest('tr')).toHaveAttribute('data-highlight', 'true');
  });
  it('shows an empty state', async () => {
    installFetch([{ match: /\/accounts\/7\/audit/, responses: [{ body: [] }] }]);
    renderWithProviders(<AuditTab accountId={7} groupId="g-1" />);
    expect(await screen.findByText('No audit entries for this group yet')).toBeInTheDocument();
  });
  it('shows an error with a retry', async () => {
    installFetch([{ match: /\/accounts\/7\/audit/, responses: [{ status: 500, body: {} }] }]);
    renderWithProviders(<AuditTab accountId={7} groupId="g-1" />);
    expect(await screen.findByRole('alert')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  });
});
