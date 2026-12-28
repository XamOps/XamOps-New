import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type React from 'react';
import type { XpChannel } from '../../../types/xampulse';
const api = vi.hoisted(() => ({ channels: vi.fn(), createChannel: vi.fn(), testChannel: vi.fn(), deleteChannel: vi.fn() }));
vi.mock('../../../api/xampulseAlertsApi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../api/xampulseAlertsApi')>();
  return { ...actual, xampulseAlertsApi: { ...actual.xampulseAlertsApi, ...api } };
});
vi.mock('../../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ effectiveAccountIds: [1] }) }));
import { ChannelsView, channelUrlError } from './ChannelsView';
const RETIRED = 'This Teams channel uses a retired Office 365 connector URL and no longer delivers. Create a Workflows webhook and add it as a new Teams channel.';
const LIST: XpChannel[] = [
  { id: 7, accountId: 1, kind: 'SLACK', name: 'ops-slack', configured: true, summary: 'hooks.slack.com/…' },
  { id: 8, accountId: 1, kind: 'TEAMS', name: 'old-teams', configured: true, summary: 'acme.webhook.office.com/…', warning: RETIRED },
];
const wrap = (ui: React.ReactElement) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })}>{ui}</QueryClientProvider>,
);
const typeGroup = () => screen.getByRole('group', { name: 'Channel type' });
const url = () => screen.getByLabelText('Webhook URL (https)');
const add = () => screen.getByRole('button', { name: 'Add' });
beforeEach(() => { api.channels.mockResolvedValue(LIST); });
afterEach(() => { cleanup(); vi.clearAllMocks(); });
describe('ChannelsView', () => {
  it('shows the three chat type cards and each platform\'s setup steps', async () => {
    wrap(<ChannelsView admin />);
    const group = typeGroup();
    for (const name of ['Slack', 'Microsoft Teams', 'Google Chat', 'Webhook', 'Email']) expect(within(group).getByRole('button', { name })).toBeInTheDocument();
    expect(within(group).getByRole('button', { name: 'Slack' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText(/Create or open a Slack app at api\.slack\.com\/apps/)).toBeInTheDocument();
    expect(screen.getAllByRole('listitem')).toHaveLength(3);
    fireEvent.click(within(group).getByRole('button', { name: 'Microsoft Teams' }));
    expect(screen.getByText(/open the channel's "…" menu and choose Workflows/)).toBeInTheDocument();
    expect(screen.getByText('Copy the webhook URL the workflow shows.')).toBeInTheDocument();
    fireEvent.click(within(group).getByRole('button', { name: 'Google Chat' }));
    expect(screen.getByText(/Choose "Add webhooks", name it XamOps and save\./)).toBeInTheDocument();
    expect(screen.getByText(/it starts with https:\/\/chat\.googleapis\.com\/v1\/spaces\//)).toBeInTheDocument();
    await screen.findByText('ops-slack');
  });
  it('refuses a Slack URL that is not from hooks.slack.com', async () => {
    wrap(<ChannelsView admin />);
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'ops' } });
    fireEvent.change(url(), { target: { value: 'https://example.com/x' } });
    fireEvent.blur(url());
    expect(screen.getByRole('alert')).toHaveTextContent('A Slack channel needs an incoming webhook URL from hooks.slack.com.');
    expect(url()).toHaveAttribute('aria-describedby', 'c-val-err');
    expect(add()).toBeDisabled();
    await screen.findByText('ops-slack');
  });
  it('explains that a Teams Office 365 connector URL is retired', async () => {
    wrap(<ChannelsView admin />);
    fireEvent.click(within(typeGroup()).getByRole('button', { name: 'Microsoft Teams' }));
    fireEvent.change(url(), { target: { value: 'https://acme.webhook.office.com/webhookb2/abc' } });
    fireEvent.blur(url());
    expect(screen.getByRole('alert')).toHaveTextContent('Office 365 connectors were retired in May 2026; create a Workflows webhook');
    await screen.findByText('ops-slack');
  });
  it('creates a Google Chat channel from a valid space URL', async () => {
    api.createChannel.mockResolvedValue({ id: 9, accountId: 1, kind: 'GOOGLE_CHAT', name: 'space', configured: true, summary: 'chat.googleapis.com/…' });
    wrap(<ChannelsView admin />);
    fireEvent.click(within(typeGroup()).getByRole('button', { name: 'Google Chat' }));
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'space' } });
    fireEvent.change(url(), { target: { value: 'https://chat.googleapis.com/v1/spaces/AAA/messages?key=k&token=t' } });
    fireEvent.blur(url());
    expect(screen.queryByRole('alert')).toBeNull();
    expect(add()).toBeEnabled();
    fireEvent.click(add());
    await waitFor(() => expect(api.createChannel).toHaveBeenCalledWith({ accountId: 1, kind: 'GOOGLE_CHAT', name: 'space', config: { url: 'https://chat.googleapis.com/v1/spaces/AAA/messages?key=k&token=t' } }));
  });
  it('shows a webhook signing secret once after create', async () => {
    api.createChannel.mockResolvedValue({ id: 9, accountId: 1, kind: 'WEBHOOK', name: 'hook', configured: true, summary: 'hooks.example.com/…', signingSecret: 'a1b2c3' });
    wrap(<ChannelsView admin />);
    fireEvent.click(within(typeGroup()).getByRole('button', { name: 'Webhook' }));
    expect(screen.queryByRole('listitem')).toBeNull();
    fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'hook' } });
    fireEvent.change(url(), { target: { value: 'https://hooks.example.com/in' } });
    fireEvent.click(add());
    expect(await screen.findByText('a1b2c3')).toBeInTheDocument();
    expect(screen.getByText('Copy this signing secret now; it is not shown again.')).toBeInTheDocument();
    expect(screen.getByText(/X-XamOps-Signature: sha256=/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'I have copied it' }));
    expect(screen.queryByText('a1b2c3')).toBeNull();
  });
  it('flags a stored retired Teams channel', async () => {
    wrap(<ChannelsView admin />);
    const row = (await screen.findByText('old-teams')).closest('tr') as HTMLElement;
    expect(within(row).getByText('No longer delivers')).toBeInTheDocument();
    expect(within(row).getByText('Microsoft Teams')).toBeInTheDocument();
    const slackRow = screen.getByText('ops-slack').closest('tr') as HTMLElement;
    expect(within(slackRow).queryByText('No longer delivers')).toBeNull();
  });
  it('sends a test and shows the result in the row', async () => {
    api.testChannel.mockResolvedValueOnce({});
    wrap(<ChannelsView admin />);
    const row = (await screen.findByText('ops-slack')).closest('tr') as HTMLElement;
    fireEvent.click(within(row).getByRole('button', { name: 'Send test' }));
    expect(await within(row).findByText('Test sent')).toBeInTheDocument();
    expect(api.testChannel).toHaveBeenCalledWith(7);
    api.testChannel.mockRejectedValueOnce(new Error('The test message could not be delivered: the destination answered HTTP 404'));
    const other = screen.getByText('old-teams').closest('tr') as HTMLElement;
    fireEvent.click(within(other).getByRole('button', { name: 'Send test' }));
    expect(await within(other).findByRole('alert')).toHaveTextContent('the destination answered HTTP 404');
    expect(within(row).queryByText('Test sent')).toBeNull();
  });
});
describe('channelUrlError', () => {
  it('mirrors the server rules', () => {
    expect(channelUrlError('SLACK', 'https://hooks.slack-gov.com/services/x')).toBeNull();
    expect(channelUrlError('TEAMS', 'https://x.environment.api.powerplatform.com/p')).toBeNull();
    expect(channelUrlError('TEAMS', 'https://prod.westus.logic.azure.com/w')).toBeNull();
    expect(channelUrlError('TEAMS', 'https://outlook.office.com/webhook/x')).toMatch(/retired/);
    expect(channelUrlError('TEAMS', 'https://example.com/x')).toMatch(/Workflows webhook URL/);
    expect(channelUrlError('GOOGLE_CHAT', 'https://chat.googleapis.com/v1/spaces/A/messages?key=k')).toMatch(/Google Chat/);
    expect(channelUrlError('WEBHOOK', 'https://anything.example')).toBeNull();
  });
});
