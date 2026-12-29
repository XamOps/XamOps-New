import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ChangeEventsCard } from './ChangeEventsCard';
import { xampulseChangesApi } from '../../../api/xampulseChangesApi';
import type { XpChangeToken } from '../../../types/xampulse';

vi.mock('../../../api/xampulseApi', () => ({ isXpDemo: () => false }));
vi.mock('../../../api/xampulseChangesApi', () => ({
  xampulseChangesApi: { tokens: vi.fn(), createToken: vi.fn(), revokeToken: vi.fn() },
}));

const api = vi.mocked(xampulseChangesApi);
const RAW = 'xpc_' + 'Q'.repeat(43);

const token = (over: Partial<XpChangeToken> = {}): XpChangeToken => ({
  id: 1, accountId: 42, name: 'GitHub Actions', prefix: 'abcd1234', createdAt: '2026-03-01T10:00:00Z', createdBy: 'admin@example.com', ...over,
});

function draw(admin = true) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  return render(<QueryClientProvider client={client}><ChangeEventsCard accountId={42} admin={admin} /></QueryClientProvider>);
}

beforeEach(() => {
  api.tokens.mockReset().mockResolvedValue([token()]);
  api.createToken.mockReset();
  api.revokeToken.mockReset().mockResolvedValue({});
});
afterEach(() => cleanup());

describe('ChangeEventsCard', () => {
  it('lists the account tokens by name and prefix', async () => {
    draw();
    const list = await screen.findByRole('list', { name: 'Change tokens' });
    expect(within(list).getByText('GitHub Actions')).toBeInTheDocument();
    expect(within(list).getByText('xpc_abcd1234…')).toBeInTheDocument();
    expect(within(list).getByText(/Last used never/)).toBeInTheDocument();
    expect(api.tokens).toHaveBeenCalledWith(42);
  });

  it('shows a new token once and hides it after Done', async () => {
    api.createToken.mockResolvedValue(token({ id: 2, name: 'Jenkins', prefix: 'QQQQQQQQ', token: RAW }));
    draw();
    await screen.findByRole('list', { name: 'Change tokens' });
    fireEvent.change(screen.getByLabelText('Token name'), { target: { value: '  Jenkins ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Create token' }));
    await waitFor(() => expect(api.createToken).toHaveBeenCalledWith({ accountId: 42, name: 'Jenkins' }));
    expect(await screen.findByText(RAW)).toBeInTheDocument();
    expect(screen.getByText('Copy it now. It is not shown again.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Copy token' })).toBeInTheDocument();
    await waitFor(() => expect(api.tokens).toHaveBeenCalledTimes(2));
    fireEvent.click(screen.getByRole('button', { name: 'Done' }));
    expect(screen.queryByText(RAW)).not.toBeInTheDocument();
    expect(document.body.textContent).not.toContain(RAW);
  });

  it('revokes a token after confirmation', async () => {
    draw();
    fireEvent.click(await screen.findByRole('button', { name: 'Revoke GitHub Actions' }));
    expect(api.revokeToken).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'Confirm revoke GitHub Actions' }));
    await waitFor(() => expect(api.revokeToken).toHaveBeenCalledWith(1));
  });

  it('switches the pipeline snippet', async () => {
    draw();
    await screen.findByRole('list', { name: 'Change tokens' });
    expect(screen.getByLabelText('GitHub Actions snippet').textContent).toContain('secrets.XAMOPS_CHANGE_TOKEN');
    fireEvent.click(screen.getByRole('button', { name: 'GitLab CI' }));
    expect(screen.getByLabelText('GitLab CI snippet').textContent).toContain('CI_PIPELINE_URL');
    fireEvent.click(screen.getByRole('button', { name: 'Jenkins' }));
    expect(screen.getByLabelText('Jenkins snippet').textContent).toContain('withCredentials');
    fireEvent.click(screen.getByRole('button', { name: 'ArgoCD' }));
    const argo = screen.getByLabelText('ArgoCD snippet').textContent ?? '';
    expect(argo).toContain('argocd-notifications-secret');
    expect(argo).toContain(`${window.location.origin}/api/v1/agent/xampulse/changes`);
    expect(screen.getByRole('button', { name: 'ArgoCD' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByLabelText('curl example').textContent).toContain('Authorization: Bearer $XAMOPS_CHANGE_TOKEN');
  });

  it('is administrator-only and reads nothing for others', () => {
    draw(false);
    expect(screen.getByText('Change tokens are administrator-only')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Create token' })).not.toBeInTheDocument();
    expect(api.tokens).not.toHaveBeenCalled();
  });
});
