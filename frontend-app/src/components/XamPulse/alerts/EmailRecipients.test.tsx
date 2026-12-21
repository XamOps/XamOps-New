import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type React from 'react';
import type { XpAlertRule, XpChannel, XpPredefinedAlert, XpRecipientCandidate } from '../../../types/xampulse';

const api = vi.hoisted(() => ({ recipients: vi.fn(), createChannel: vi.fn(), createRule: vi.fn(), updateRule: vi.fn(), preview: vi.fn(), predefined: vi.fn(), updatePredefined: vi.fn() }));
vi.mock('../../../api/xampulseAlertsApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../api/xampulseAlertsApi')>();
  return { ...actual, xampulseAlertsApi: { ...actual.xampulseAlertsApi, ...api } };
});
vi.mock('../../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ effectiveAccountIds: [1] }) }));

import { EmailRecipientsDialog } from './EmailRecipientsDialog';
import { PredefinedAlerts } from './PredefinedAlerts';
import { RuleEditor, blankRule } from './RuleEditor';
import { sendsEmail, withEmail } from './watches';

afterEach(() => { cleanup(); vi.clearAllMocks(); });

// As the server lists the team: the signed-in user first (Priya, a sub-user), then the primary user, then by name.
const TEAM: XpRecipientCandidate[] = [
  { userId: 2, name: 'priya', email: 'priya@company.com', you: true, primary: false },
  { userId: 1, name: 'akshay', email: 'akshay@gmail.com', you: false, primary: true },
  { userId: 3, name: 'rahul@company.com', email: 'rahul@company.com', you: false, primary: false },
];
const wrap = (ui: React.ReactElement) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>{ui}</QueryClientProvider>,
);

describe('choosing who an alert emails', () => {
  it('starts with the primary user ticked and the signed-in sub-user not, adds other addresses and refuses bad ones', async () => {
    api.recipients.mockResolvedValue(TEAM);
    const onSave = vi.fn();
    wrap(<EmailRecipientsDialog accountId={1} title="Who gets the email" onSave={onSave} onClose={() => undefined} />);

    const dialog = await screen.findByRole('dialog', { name: 'Who gets the email' });
    await waitFor(() => expect(within(dialog).getByLabelText(/akshay \(primary\)/)).toBeChecked());
    expect(within(dialog).getByLabelText(/priya \(you\)/)).not.toBeChecked();
    expect(within(dialog).getByText(/Nobody has been chosen yet, so it goes to the primary user \(ticked below\)\./)).toBeInTheDocument();
    expect(api.recipients).toHaveBeenCalledWith(1);

    fireEvent.click(within(dialog).getByLabelText(/priya/));
    const add = within(dialog).getByLabelText('Other email addresses');
    fireEvent.change(add, { target: { value: 'not-an-address' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add' }));
    expect(within(dialog).getByRole('alert')).toHaveTextContent('Enter a valid email address');

    fireEvent.change(add, { target: { value: 'ops@company.com' } });
    fireEvent.keyDown(add, { key: 'Enter' });
    expect(within(dialog).getByText('ops@company.com')).toBeInTheDocument();
    // An address typed but not yet added is saved too.
    fireEvent.change(add, { target: { value: 'client@other.com' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save recipients' }));
    expect(onSave).toHaveBeenCalledWith({ userIds: [1, 2], emails: ['ops@company.com', 'client@other.com'] });
  });

  it('opens an existing list as saved, removes an address, and can go back to the default', async () => {
    api.recipients.mockResolvedValue(TEAM);
    const onSave = vi.fn();
    wrap(<EmailRecipientsDialog accountId={1} title="Recipients" initial={{ userIds: [2], emails: ['ops@company.com'] }} onSave={onSave} onClose={() => undefined} />);
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText(/priya/)).toBeChecked());
    expect(within(dialog).getByLabelText(/akshay/)).not.toBeChecked();
    expect(within(dialog).queryByText(/Nobody has been chosen yet/)).toBeNull();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Remove ops@company.com' }));
    fireEvent.click(within(dialog).getByLabelText(/priya/));
    expect(within(dialog).getByRole('button', { name: 'Save recipients' })).toBeDisabled();
    expect(within(dialog).getByText('Pick at least one person or add an address.')).toBeInTheDocument();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Go back to the default (primary user)' }));
    expect(onSave).toHaveBeenCalledWith(null);
  });

  it('marks a signed-in primary user as both, and ticks nobody when no primary user can receive the email', async () => {
    api.recipients.mockResolvedValue([{ ...TEAM[1], you: true }, TEAM[2]]);
    wrap(<EmailRecipientsDialog accountId={1} title="Recipients" onSave={() => undefined} onClose={() => undefined} />);
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText(/akshay \(you, primary\)/)).toBeChecked());

    cleanup();
    api.recipients.mockResolvedValue([TEAM[0], TEAM[2]]);
    wrap(<EmailRecipientsDialog accountId={1} title="Recipients" onSave={() => undefined} onClose={() => undefined} />);
    const other = await screen.findByRole('dialog');
    expect(await within(other).findByText(/so it goes to the account alert email, if one is set\./)).toBeInTheDocument();
    expect(within(other).getByLabelText(/priya \(you\)/)).not.toBeChecked();
    expect(within(other).getByRole('button', { name: 'Save recipients' })).toBeDisabled();
  });

  it('saves a rule with its own recipients instead of the account alert email channel', async () => {
    api.recipients.mockResolvedValue(TEAM);
    api.createRule.mockResolvedValue({});
    const email: XpChannel = { id: 2, accountId: 1, kind: 'EMAIL', name: 'Alert emails', configured: true, summary: 'a***@gmail.com' };
    wrap(<RuleEditor initial={blankRule(1)} channels={[email]} onSaved={() => undefined} onCancel={() => undefined} onReload={() => undefined} />);

    expect(screen.getByRole('button', { name: 'Choose recipients' })).toBeDisabled();
    fireEvent.click(screen.getByLabelText('Send an email when this alert fires'));
    fireEvent.click(screen.getByRole('button', { name: 'Choose recipients' }));
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText(/akshay \(primary\)/)).toBeChecked());
    fireEvent.click(within(dialog).getByLabelText(/priya/));
    fireEvent.change(within(dialog).getByLabelText('Other email addresses'), { target: { value: 'ops@company.com' } });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save recipients' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByText('Sent to 2 people and 1 other address chosen for this rule.')).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Save rule' }));
    await waitFor(() => expect(api.createRule).toHaveBeenCalledTimes(1));
    const saved = api.createRule.mock.calls[0][0] as XpAlertRule;
    expect(saved.routing.emailRecipients).toEqual({ userIds: [1, 2], emails: ['ops@company.com'] });
    expect(saved.routing.channelIds).toEqual([]);
    expect(api.createChannel).not.toHaveBeenCalled();
  });

  it('needs no account alert email when the rule has its own recipients, and drops them when email is turned off', async () => {
    api.recipients.mockResolvedValue(TEAM);
    api.updateRule.mockResolvedValue({});
    const rule: XpAlertRule = { ...blankRule(1), id: 9, version: 1, routing: { channelIds: [], createTicket: false, emailRecipients: { userIds: [2], emails: [] } } };
    wrap(<RuleEditor initial={rule} channels={[]} onSaved={() => undefined} onCancel={() => undefined} onReload={() => undefined} />);
    expect(screen.getByLabelText('Send an email when this alert fires')).toBeChecked();
    expect(screen.queryByLabelText('Send to')).toBeNull();

    fireEvent.click(screen.getByLabelText('Send an email when this alert fires'));
    fireEvent.click(screen.getByRole('button', { name: 'Save rule' }));
    await waitFor(() => expect(api.updateRule).toHaveBeenCalledTimes(1));
    expect((api.updateRule.mock.calls[0][0] as XpAlertRule).routing.emailRecipients).toBeUndefined();
  });

  it('chooses recipients for a built-in alert from the button next to its email switch', async () => {
    const cpu: XpPredefinedAlert = { accountId: 1, key: 'cpu_usage', title: 'High CPU usage', description: 'CPU busy above 90%', severity: 'HIGH', enabled: true, email: true,
      threshold: 90, defaultThreshold: 90, unit: '%', min: 50, max: 99, customized: false, emailRecipients: null };
    api.predefined.mockResolvedValue([cpu]);
    api.recipients.mockResolvedValue(TEAM);
    api.updatePredefined.mockResolvedValue({ ...cpu, customized: true, emailRecipients: { userIds: [1, 3], emails: [] } });
    wrap(<PredefinedAlerts emailTo="the primary user, akshay (akshay@gmail.com)" />);

    const button = await screen.findByRole('button', { name: 'Email recipients for High CPU usage' });
    expect(button).toHaveAttribute('title', 'Emails go to the primary user, akshay (akshay@gmail.com). Choose who gets them.');
    expect(screen.getByText('the primary user, akshay (akshay@gmail.com)').tagName).toBe('STRONG');
    fireEvent.click(button);
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(within(dialog).getByLabelText(/akshay \(primary\)/)).toBeChecked());
    fireEvent.click(within(dialog).getByLabelText(/rahul@company\.com/));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Save recipients' }));

    await waitFor(() => expect(api.updatePredefined).toHaveBeenCalledWith(1, 'cpu_usage', { emailRecipients: { userIds: [1, 3], emails: [] } }));
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
  });

  it('counts a rule with its own recipients as sending email, and keeps them only while email is on', () => {
    const email: XpChannel = { id: 2, accountId: 1, kind: 'EMAIL', name: 'Alert emails', configured: true, summary: '' };
    const own: XpAlertRule = { ...blankRule(1), routing: { channelIds: [2, 5], createTicket: false, emailRecipients: { userIds: [], emails: ['ops@company.com'] } } };
    expect(sendsEmail(own, [email])).toBe(true);
    expect(withEmail(own, [email], true)).toEqual({ channelIds: [5], createTicket: false, emailRecipients: { userIds: [], emails: ['ops@company.com'] } });
    expect(withEmail(own, [email], false)).toEqual({ channelIds: [5], createTicket: false });
    expect(sendsEmail({ ...blankRule(1), routing: { channelIds: [], createTicket: false } }, [email])).toBe(false);
  });
});
