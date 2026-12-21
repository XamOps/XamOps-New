import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { XpAlertRule, XpChannel, XpRecipientCandidate } from '../../../types/xampulse';

const api = vi.hoisted(() => ({ recipients: vi.fn(), createChannel: vi.fn(), createRule: vi.fn(), updateRule: vi.fn(), preview: vi.fn() }));
vi.mock('../../../api/xampulseAlertsApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../api/xampulseAlertsApi')>();
  return { ...actual, xampulseAlertsApi: { ...actual.xampulseAlertsApi, ...api } };
});

const apmServices = vi.hoisted(() => vi.fn());
vi.mock('../../../api/xampulseApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../api/xampulseApi')>();
  return { ...actual, xampulseApi: { ...actual.xampulseApi, apmServices } };
});

import { RuleEditor, blankRule } from './RuleEditor';

// The account's team: the signed-in user is a sub-user; boss is the primary user.
const TEAM: XpRecipientCandidate[] = [
  { userId: 2, name: 'me', email: 'me@x.com', you: true, primary: false },
  { userId: 1, name: 'boss', email: 'boss@x.com', you: false, primary: true },
];

beforeEach(() => { api.recipients.mockResolvedValue(TEAM); });
afterEach(() => { cleanup(); vi.clearAllMocks(); });

const renderEditor = (initial: XpAlertRule, channels: XpChannel[], userEmail?: string) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <RuleEditor initial={initial} channels={channels} userEmail={userEmail} onSaved={() => undefined} onCancel={() => undefined} onReload={() => undefined} />
  </QueryClientProvider>,
);

describe('creating an alert rule with dropdowns', () => {
  it('builds memory above 85% from choices, names it, and emails the primary user', async () => {
    api.createChannel.mockResolvedValue({ id: 42, accountId: 1, kind: 'EMAIL', name: 'Alert emails', configured: true, summary: 'b***@x.com' });
    api.createRule.mockResolvedValue({});
    renderEditor(blankRule(1), [], 'me@x.com');

    expect(screen.getByLabelText('Alert me when')).toHaveValue('cpu');
    fireEvent.change(screen.getByLabelText('Alert me when'), { target: { value: 'memory' } });
    fireEvent.change(screen.getByLabelText('Is'), { target: { value: '85' } });
    expect(screen.getByLabelText('Name')).toHaveValue('Memory used above 85%');
    expect(screen.getByRole('status')).toHaveTextContent('memory used is above 85% (averaged over 5 minutes) for 10 minutes on all hosts');

    fireEvent.click(screen.getByLabelText('Send an email when this alert fires'));
    expect(await screen.findByText('Sent to the primary user, boss (boss@x.com), unless you choose recipients for this rule.')).toBeInTheDocument();
    expect(api.recipients).toHaveBeenCalledWith(1);
    // Not the signed-in user's address, and no address to type: the primary user's goes into the new email channel.
    expect(screen.queryByLabelText('Send to')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Save rule' }));

    await waitFor(() => expect(api.createRule).toHaveBeenCalledTimes(1));
    expect(api.createChannel).toHaveBeenCalledWith({ accountId: 1, kind: 'EMAIL', name: 'Alert emails', config: { to: ['boss@x.com'] } });
    const saved = api.createRule.mock.calls[0][0] as XpAlertRule;
    expect(saved.name).toBe('Memory used above 85%');
    expect(saved.condition).toMatchObject({ metric: 'system.memory.utilization', op: '>', value: 0.85, filters: [{ k: 'state', op: '=', v: 'used' }] });
    expect(saved.routing.channelIds).toEqual([42]);
  });

  it('names the primary user over the account\'s alert email, the alert email only without one, and asks for an address without either', async () => {
    api.createRule.mockResolvedValue({});
    const email: XpChannel = { id: 2, accountId: 1, kind: 'EMAIL', name: 'Alert emails', configured: true, summary: 'o***@x.com' };
    renderEditor(blankRule(1), [email]);
    fireEvent.click(screen.getByLabelText('Send an email when this alert fires'));
    expect(await screen.findByText(/Sent to the primary user, boss \(boss@x\.com\)/)).toBeInTheDocument();
    expect(screen.queryByText(/o\*\*\*@x\.com/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'Save rule' }));
    await waitFor(() => expect(api.createRule).toHaveBeenCalledTimes(1));
    expect(api.createChannel).not.toHaveBeenCalled();
    expect((api.createRule.mock.calls[0][0] as XpAlertRule).routing.channelIds).toEqual([2]);

    // No primary user can receive it: the account's alert email does.
    cleanup();
    api.recipients.mockResolvedValue([TEAM[0]]);
    renderEditor(blankRule(1), [email]);
    fireEvent.click(screen.getByLabelText('Send an email when this alert fires'));
    expect(await screen.findByText(/Sent to o\*\*\*@x\.com/)).toBeInTheDocument();

    // Neither: an address has to be typed in.
    cleanup();
    renderEditor(blankRule(1), []);
    fireEvent.click(screen.getByLabelText('Send an email when this alert fires'));
    expect(await screen.findByText('Enter the email address alerts should go to.')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Save rule' })).toBeDisabled();
  });

  it('alerts on a service\'s error rate or an outside service, picked from what APM saw', async () => {
    apmServices.mockResolvedValue({
      services: [{ accountId: 1, service: 'xamops-service', calls: 100, errors: 1, errorPct: 1, perMinute: 2, hosts: 8 }, { accountId: 1, service: 'dockerd', calls: 5, errors: 0, errorPct: 0, perMinute: 1, hosts: 8, system: true }],
      // As the server draws them: a DNS-named API keyed by its name and listing the addresses it was reached at, a
      // stopped server of the account keyed by its name, an address nothing named, and the folded long tail.
      nodes: [
        { id: 'ext:1:chat.googleapis.com', label: 'chat.googleapis.com (or 2 other names)', kind: 'EXTERNAL',
          members: [{ label: '142.250.1.1', calls: 10, errors: 5 }, { label: '142.250.1.2', calls: 20, errors: 10 }] },
        { id: 'ext:1:XamOps-Prod-OpenObserve', label: 'XamOps-Prod-OpenObserve (stopped)', kind: 'EXTERNAL', members: [{ label: '10.1.11.163', calls: 26, errors: 26 }],
          note: 'EC2 server in this account (i-008a7bafc0d8cb464, stopped).' },
        { id: 'ext:1:4.150.240.10', label: 'Azure Resource Manager \u00b7 4.150.240.10', kind: 'EXTERNAL' },
        { id: 'ext-more:1', label: '2 other hosts', kind: 'EXTERNAL', members: [{ label: 'api.upwind.io', calls: 2, errors: 0 }, { label: '34.66.208.65', calls: 1, errors: 1 }] },
        { id: 'aws:1', label: 'AWS APIs (2 services)', kind: 'EXTERNAL', members: [{ label: 'sts \u00b7 ap-south-1', calls: 5, errors: 0 }, { label: 's3 \u00b7 2 regions', calls: 3, errors: 0 }] },
      ],
      edges: [], mapSampled: false, notes: [],
    });
    api.createRule.mockResolvedValue({});
    renderEditor(blankRule(1), []);
    fireEvent.change(screen.getByLabelText('Alert me when'), { target: { value: 'svc_errors' } });
    await waitFor(() => expect(screen.getByRole('option', { name: 'xamops-service' })).toBeInTheDocument());
    expect(screen.queryByRole('option', { name: 'dockerd' })).toBeNull();
    fireEvent.change(screen.getByLabelText('Service'), { target: { value: 'xamops-service' } });
    expect(screen.getByLabelText('Name')).toHaveValue('xamops-service: errors above 5%');

    fireEvent.change(screen.getByLabelText('Alert me when'), { target: { value: 'outside_errors' } });
    await waitFor(() => expect(screen.getByRole('option', { name: 'AWS sts' })).toBeInTheDocument());
    // Each by the name the rule groups by: never an API's addresses, never a label's "(stopped)" or "(or ...)".
    const outside = screen.getAllByRole('option').map((o) => o.textContent);
    expect(outside).toEqual(expect.arrayContaining(['chat.googleapis.com', 'XamOps-Prod-OpenObserve', '4.150.240.10', 'api.upwind.io', '34.66.208.65', 'AWS s3']));
    expect(outside).not.toContain('142.250.1.1');
    expect(outside).not.toContain('10.1.11.163');
    expect(outside).not.toContain('XamOps-Prod-OpenObserve (stopped)');
    fireEvent.change(screen.getByLabelText('Outside service'), { target: { value: 'chat.googleapis.com' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save rule' }));
    await waitFor(() => expect(api.createRule).toHaveBeenCalledTimes(1));
    expect((api.createRule.mock.calls[0][0] as XpAlertRule).condition)
      .toMatchObject({ type: 'APM_OUTSIDE_ERRORS', op: '>', value: 20, filters: [{ k: 'peer', op: '=', v: 'chat.googleapis.com' }] });
  });

  it('opens a rule the form cannot show as a custom rule, with every field still editable', () => {
    const old = { ...blankRule(1), id: 7, name: 'Old CPU', condition: { type: 'METRIC_THRESHOLD' as const, metric: 'system.cpu.utilization', agg: 'avg' as const, window: '5m', op: '>' as const, value: 90, for: '10m', noData: 'KEEP' as const } };
    renderEditor(old, []);
    expect(screen.queryByLabelText('Alert me when')).toBeNull();
    expect(screen.getByLabelText('Metric')).toHaveValue('system.cpu.utilization');
    expect(screen.getByLabelText('Name')).toHaveValue('Old CPU');
  });
});
