import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type React from 'react';
import type { XpPredefinedAlert } from '../../../types/xampulse';
const api = vi.hoisted(() => ({ securityAlerts: vi.fn(), updatePredefined: vi.fn(), resetPredefined: vi.fn() }));
vi.mock('../../../api/xampulseAlertsApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../api/xampulseAlertsApi')>();
  return { ...actual, xampulseAlertsApi: { ...actual.xampulseAlertsApi, ...api } };
});
vi.mock('../../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ effectiveAccountIds: [1] }) }));
import { SecurityAlerts } from './SecurityAlerts';
import { demoRequest } from '../../../demo/xampulseDemo';
afterEach(() => { cleanup(); vi.clearAllMocks(); });
const MINING: XpPredefinedAlert = {
  accountId: 1, key: 'crypto_mining', title: 'Possible crypto mining', description: 'Possible crypto mining description', severity: 'CRITICAL',
  enabled: true, email: true, threshold: null, defaultThreshold: null, unit: null, min: null, max: null, customized: false, emailRecipients: null, defaultEnabled: true,
};
const wrap = (ui: React.ReactElement) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{ui}</QueryClientProvider>,
);
const rowOf = (title: string) => screen.getByText(title).closest('tr') as HTMLElement;
describe('security alerts', () => {
  it('lists possible crypto mining as critical and on by default', async () => {
    api.securityAlerts.mockResolvedValue([MINING]);
    wrap(<SecurityAlerts emailTo="the primary user" />);
    expect(await screen.findByText('Possible crypto mining')).toBeInTheDocument();
    expect(screen.getByText('Security alerts')).toBeInTheDocument();
    expect(screen.getByText('Signs that a server was taken over')).toBeInTheDocument();
    expect(api.securityAlerts).toHaveBeenCalledWith([1]);
    const row = rowOf('Possible crypto mining');
    expect(within(row).getByText('CRITICAL')).toBeInTheDocument();
    expect(within(row).queryByText('Off by default')).toBeNull();
    expect(within(row).getByRole('switch', { name: 'Possible crypto mining on' })).toHaveAttribute('aria-checked', 'true');
  });
  it('switches it off with one click', async () => {
    api.securityAlerts.mockResolvedValue([MINING]);
    api.updatePredefined.mockResolvedValue({ ...MINING, enabled: false, customized: true });
    wrap(<SecurityAlerts />);
    await screen.findByText('Possible crypto mining');
    fireEvent.click(within(rowOf('Possible crypto mining')).getByRole('switch', { name: 'Possible crypto mining on' }));
    await waitFor(() => expect(api.updatePredefined).toHaveBeenCalledWith(1, 'crypto_mining', { enabled: false }));
    await waitFor(() => expect(api.securityAlerts).toHaveBeenCalledTimes(2));
  });
  it('answers the demo with crypto mining on, and keeps a switched-off alert until reset', async () => {
    const list = await demoRequest<XpPredefinedAlert[]>('GET', '/alerts/predefined/security');
    expect(list.map((a) => a.key)).toEqual(['crypto_mining']);
    expect(list[0]).toMatchObject({ severity: 'CRITICAL', enabled: true, defaultEnabled: true, threshold: null });
    const off = await demoRequest<XpPredefinedAlert>('PUT', '/alerts/predefined/crypto_mining', { accountId: 1 }, { enabled: false });
    expect(off).toMatchObject({ key: 'crypto_mining', enabled: false, customized: true, defaultEnabled: true });
    const back = await demoRequest<XpPredefinedAlert>('DELETE', '/alerts/predefined/crypto_mining', { accountId: 1 });
    expect(back).toMatchObject({ enabled: true, customized: false });
  });
});
