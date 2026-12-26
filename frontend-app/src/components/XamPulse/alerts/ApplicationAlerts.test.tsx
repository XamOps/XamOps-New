import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type React from 'react';
import type { XpPredefinedAlert } from '../../../types/xampulse';
const api = vi.hoisted(() => ({ applicationAlerts: vi.fn(), updatePredefined: vi.fn(), resetPredefined: vi.fn() }));
vi.mock('../../../api/xampulseAlertsApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../api/xampulseAlertsApi')>();
  return { ...actual, xampulseAlertsApi: { ...actual.xampulseAlertsApi, ...api } };
});
vi.mock('../../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ effectiveAccountIds: [1] }) }));
import { ApplicationAlerts } from './ApplicationAlerts';
import { demoRequest } from '../../../demo/xampulseDemo';
afterEach(() => { cleanup(); vi.clearAllMocks(); });
const alert = (key: string, title: string, severity: string, defaultEnabled: boolean): XpPredefinedAlert => ({
  accountId: 1, key, title, description: `${title} description`, severity, enabled: defaultEnabled, email: true,
  threshold: null, defaultThreshold: null, unit: null, min: null, max: null, customized: false, emailRecipients: null, defaultEnabled,
});
const PORT = alert('port_stopped', 'Port stopped listening', 'CRITICAL', true);
const ERRORS = alert('apm_error_spike', 'Service error rate jump', 'HIGH', false);
const wrap = (ui: React.ReactElement) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{ui}</QueryClientProvider>,
);
const rowOf = (title: string) => screen.getByText(title).closest('tr') as HTMLElement;
describe('app-down alerts', () => {
  it('lists each alert with its severity and marks the ones that start off', async () => {
    api.applicationAlerts.mockResolvedValue([PORT, ERRORS]);
    wrap(<ApplicationAlerts emailTo="the primary user" />);
    expect(await screen.findByText('Port stopped listening')).toBeInTheDocument();
    expect(screen.getByText('App-down alerts')).toBeInTheDocument();
    expect(screen.getByText('Application down while its server is still running')).toBeInTheDocument();
    expect(api.applicationAlerts).toHaveBeenCalledWith([1]);
    const port = rowOf('Port stopped listening');
    expect(within(port).getByText('CRITICAL')).toBeInTheDocument();
    expect(within(port).queryByText('Off by default')).toBeNull();
    expect(within(port).getByRole('switch', { name: 'Port stopped listening on' })).toHaveAttribute('aria-checked', 'true');
    const errors = rowOf('Service error rate jump');
    expect(within(errors).getByText('HIGH')).toBeInTheDocument();
    expect(within(errors).getByText('Off by default')).toBeInTheDocument();
    expect(within(errors).getByRole('switch', { name: 'Service error rate jump on' })).toHaveAttribute('aria-checked', 'false');
  });
  it('switches an alert that starts off on with one click', async () => {
    api.applicationAlerts.mockResolvedValue([PORT, ERRORS]);
    api.updatePredefined.mockResolvedValue({ ...ERRORS, enabled: true, customized: true });
    wrap(<ApplicationAlerts />);
    await screen.findByText('Service error rate jump');
    fireEvent.click(within(rowOf('Service error rate jump')).getByRole('switch', { name: 'Service error rate jump on' }));
    await waitFor(() => expect(api.updatePredefined).toHaveBeenCalledWith(1, 'apm_error_spike', { enabled: true }));
    await waitFor(() => expect(api.applicationAlerts).toHaveBeenCalledTimes(2));
  });
  it('answers the demo with the 6 app-down alerts, port and service on, and keeps a switched-on alert', async () => {
    const list = await demoRequest<XpPredefinedAlert[]>('GET', '/alerts/predefined/application');
    expect(list.map((a) => a.key)).toEqual(['port_stopped', 'service_down', 'apm_error_spike', 'apm_latency_spike', 'apm_traffic_stopped', 'log_error_burst']);
    expect(list.filter((a) => a.enabled).map((a) => a.key)).toEqual(['port_stopped', 'service_down']);
    expect(list.filter((a) => a.defaultEnabled === false)).toHaveLength(4);
    const on = await demoRequest<XpPredefinedAlert>('PUT', '/alerts/predefined/log_error_burst', { accountId: 1 }, { enabled: true });
    expect(on).toMatchObject({ key: 'log_error_burst', enabled: true, customized: true, defaultEnabled: false });
    const back = await demoRequest<XpPredefinedAlert>('DELETE', '/alerts/predefined/log_error_burst', { accountId: 1 });
    expect(back).toMatchObject({ enabled: false, customized: false });
  });
});
