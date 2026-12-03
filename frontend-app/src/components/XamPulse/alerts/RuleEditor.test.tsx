import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { XpAlertRule, XpChannel } from '../../../types/xampulse';

const api = vi.hoisted(() => ({ createChannel: vi.fn(), createRule: vi.fn(), updateRule: vi.fn(), preview: vi.fn() }));
vi.mock('../../../api/xampulseAlertsApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../api/xampulseAlertsApi')>();
  return { ...actual, xampulseAlertsApi: { ...actual.xampulseAlertsApi, ...api } };
});

import { RuleEditor, blankRule } from './RuleEditor';

afterEach(() => { cleanup(); vi.clearAllMocks(); });

const renderEditor = (initial: XpAlertRule, channels: XpChannel[], userEmail?: string) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <RuleEditor initial={initial} channels={channels} userEmail={userEmail} onSaved={() => undefined} onCancel={() => undefined} onReload={() => undefined} />
  </QueryClientProvider>,
);

describe('creating an alert rule with dropdowns', () => {
  it('builds memory above 85% from choices, names it, and emails the user', async () => {
    api.createChannel.mockResolvedValue({ id: 42, accountId: 1, kind: 'EMAIL', name: 'Alert emails', configured: true, summary: 'me@x.com' });
    api.createRule.mockResolvedValue({});
    renderEditor(blankRule(1), [], 'me@x.com');

    expect(screen.getByLabelText('Alert me when')).toHaveValue('cpu');
    fireEvent.change(screen.getByLabelText('Alert me when'), { target: { value: 'memory' } });
    fireEvent.change(screen.getByLabelText('Is'), { target: { value: '85' } });
    expect(screen.getByLabelText('Name')).toHaveValue('Memory used above 85%');
    expect(screen.getByRole('status')).toHaveTextContent('memory used is above 85% (averaged over 5 minutes) for 10 minutes on all hosts');

    fireEvent.click(screen.getByLabelText('Email me when this alert fires'));
    expect(screen.getByLabelText('Send to')).toHaveValue('me@x.com');
    fireEvent.click(screen.getByRole('button', { name: 'Save rule' }));

    await waitFor(() => expect(api.createRule).toHaveBeenCalledTimes(1));
    expect(api.createChannel).toHaveBeenCalledWith({ accountId: 1, kind: 'EMAIL', name: 'Alert emails', config: { to: ['me@x.com'] } });
    const saved = api.createRule.mock.calls[0][0] as XpAlertRule;
    expect(saved.name).toBe('Memory used above 85%');
    expect(saved.condition).toMatchObject({ metric: 'system.memory.utilization', op: '>', value: 0.85, filters: [{ k: 'state', op: '=', v: 'used' }] });
    expect(saved.routing.channelIds).toEqual([42]);
  });

  it('uses the account\'s alert email when there is one, and asks for an address when there is none', async () => {
    api.createRule.mockResolvedValue({});
    const email: XpChannel = { id: 2, accountId: 1, kind: 'EMAIL', name: 'Alert emails', configured: true, summary: 'o***@x.com' };
    renderEditor(blankRule(1), [email]);
    fireEvent.click(screen.getByLabelText('Email me when this alert fires'));
    expect(screen.getByText(/Sent to o\*\*\*@x\.com/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Save rule' }));
    await waitFor(() => expect(api.createRule).toHaveBeenCalledTimes(1));
    expect(api.createChannel).not.toHaveBeenCalled();
    expect((api.createRule.mock.calls[0][0] as XpAlertRule).routing.channelIds).toEqual([2]);

    cleanup();
    renderEditor(blankRule(1), []);
    fireEvent.click(screen.getByLabelText('Email me when this alert fires'));
    expect(screen.getByText('Enter the email address alerts should go to.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save rule' })).toBeDisabled();
  });

  it('opens a rule the form cannot show as a custom rule, with every field still editable', () => {
    const old = { ...blankRule(1), id: 7, name: 'Old CPU', condition: { type: 'METRIC_THRESHOLD' as const, metric: 'system.cpu.utilization', agg: 'avg' as const, window: '5m', op: '>' as const, value: 90, for: '10m', noData: 'KEEP' as const } };
    renderEditor(old, []);
    expect(screen.queryByLabelText('Alert me when')).toBeNull();
    expect(screen.getByLabelText('Metric')).toHaveValue('system.cpu.utilization');
    expect(screen.getByLabelText('Name')).toHaveValue('Old CPU');
  });
});
