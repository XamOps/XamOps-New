import React, { useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { xampulseAlertsApi } from '../../../api/xampulseAlertsApi';
import { isXpDemo } from '../../../api/xampulseApi';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { useChannels } from '../../../hooks/xampulse/useXamPulseQueries';
import { QueryBoundary } from '../ui/QueryBoundary';
import { Card, EmptyState, SkeletonBlock, friendlyError, TonePill } from '../ui/ui';
import type { XpChannelInput } from '../../../types/xampulse';
type Kind = XpChannelInput['kind'];
export const CHANNEL_KIND_LABEL: Record<Kind, string> = { SLACK: 'Slack', TEAMS: 'Microsoft Teams', GOOGLE_CHAT: 'Google Chat', WEBHOOK: 'Webhook', EMAIL: 'Email' };
const MAIN_KINDS: Kind[] = ['SLACK', 'TEAMS', 'GOOGLE_CHAT'];
const OTHER_KINDS: Kind[] = ['WEBHOOK', 'EMAIL'];
const STEPS: Partial<Record<Kind, string[]>> = {
  SLACK: [
    'Create or open a Slack app at api.slack.com/apps and turn on Incoming Webhooks.',
    'Click "Add New Webhook to Workspace" and pick the channel.',
    'Copy the URL that starts with https://hooks.slack.com/.',
  ],
  TEAMS: [
    'In Teams, open the channel\'s "…" menu and choose Workflows.',
    'Pick the template "Send webhook alerts to a channel", sign in and save.',
    'Copy the webhook URL the workflow shows.',
  ],
  GOOGLE_CHAT: [
    'Open the space, then the space name menu > Apps & integrations.',
    'Choose "Add webhooks", name it XamOps and save.',
    'Copy the URL (it starts with https://chat.googleapis.com/v1/spaces/).',
  ],
};
const PLACEHOLDER: Record<Kind, string> = {
  SLACK: 'https://hooks.slack.com/services/...', TEAMS: 'https://....environment.api.powerplatform.com/...',
  GOOGLE_CHAT: 'https://chat.googleapis.com/v1/spaces/.../messages?key=...&token=...', WEBHOOK: 'https://hooks.example.com/...', EMAIL: 'oncall@example.com',
};
// Same rules and messages as the server's ChannelUrlRules; the server checks again on save.
const SLACK_MESSAGE = 'A Slack channel needs an incoming webhook URL from hooks.slack.com.';
const TEAMS_RETIRED = 'Office 365 connectors were retired in May 2026; create a Workflows webhook';
const TEAMS_MESSAGE = 'A Teams channel needs a Workflows webhook URL (channel > Workflows > Send webhook alerts to a channel).';
const GOOGLE_MESSAGE = 'A Google Chat channel needs the space\'s webhook URL: https://chat.googleapis.com/v1/spaces/…/messages?key=…&token=…';
const TEAMS_HOSTS = ['.environment.api.powerplatform.com', '.api.gov.powerplatform.microsoft.us', '.api.high.powerplatform.microsoft.us', '.api.appsplatform.us',
  '.api.powerplatform.partner.microsoftonline.cn', '.api.powerplatform.com', '.logic.azure.com', '.logic.azure.us', '.logic.azure.cn'];
/** The message for a URL the platform will not accept, or null. Blank URLs and WEBHOOK/EMAIL have no platform rule. */
export function channelUrlError(kind: Kind, url: string): string | null {
  const value = url.trim();
  if (!value || kind === 'WEBHOOK' || kind === 'EMAIL') return null;
  let parsed: URL | null = null;
  try { parsed = new URL(value); } catch { parsed = null; }
  const host = parsed?.hostname.toLowerCase() ?? '';
  switch (kind) {
    case 'SLACK': return host === 'hooks.slack.com' || host === 'hooks.slack-gov.com' ? null : SLACK_MESSAGE;
    case 'TEAMS':
      if (host === 'outlook.office.com' || host === 'webhook.office.com' || host.endsWith('.webhook.office.com')) return TEAMS_RETIRED;
      return TEAMS_HOSTS.some((s) => host.endsWith(s)) ? null : TEAMS_MESSAGE;
    case 'GOOGLE_CHAT': {
      const ok = host === 'chat.googleapis.com' && !!parsed && /^\/v1\/spaces\/[^/]+\/messages$/.test(parsed.pathname)
        && !!parsed.searchParams.get('key')?.trim() && !!parsed.searchParams.get('token')?.trim();
      return ok ? null : GOOGLE_MESSAGE;
    }
    default: return null;
  }
}
const useRefresh = () => {
  const client = useQueryClient();
  return () => client.invalidateQueries({ queryKey: ['xp', isXpDemo() ? 'demo' : 'live'] });
};
export const ChannelsView: React.FC<{ admin: boolean }> = ({ admin }) => {
  const ctx = useViewContext();
  const q = useChannels(ctx.effectiveAccountIds[0], admin);
  const refresh = useRefresh();
  const [form, setForm] = useState<{ kind: Kind; name: string; value: string }>({ kind: 'SLACK', name: '', value: '' });
  const [touched, setTouched] = useState(false);
  const [secret, setSecret] = useState<string | null>(null);
  const urlError = form.kind === 'EMAIL' ? null : channelUrlError(form.kind, form.value);
  const create = useMutation({
    mutationFn: () => xampulseAlertsApi.createChannel({ accountId: ctx.effectiveAccountIds[0] ?? 0, kind: form.kind, name: form.name.trim(), config: form.kind === 'EMAIL' ? { to: form.value.split(',').map((s) => s.trim()).filter(Boolean) } : { url: form.value.trim() } }),
    onSuccess: (created) => { setSecret(created.signingSecret ?? null); setForm({ ...form, name: '', value: '' }); setTouched(false); void refresh(); },
  });
  const test = useMutation({ mutationFn: (id: number) => xampulseAlertsApi.testChannel(id) });
  const del = useMutation({ mutationFn: (id: number) => xampulseAlertsApi.deleteChannel(id), onSuccess: () => { void refresh(); } });
  if (!admin) return <Card><EmptyState title="Notification channels are administrator-only" body="Destinations are write-only and masked. Ask an administrator to review or change them." /></Card>;
  const pick = (kind: Kind) => { setForm({ ...form, kind, value: '' }); setTouched(false); create.reset(); };
  const shownError = (touched ? urlError : null) ?? (create.error ? friendlyError(create.error) : null);
  const submit = () => { setTouched(true); if (urlError) return; create.mutate(); };
  const steps = STEPS[form.kind];
  const typeButton = (k: Kind, small: boolean) => (
    <button key={k} type="button" className={`xp-chan-type${small ? ' xp-chan-type--small' : ''}`} aria-pressed={form.kind === k} onClick={() => pick(k)}>{CHANNEL_KIND_LABEL[k]}</button>
  );
  return (
    <>
      {isXpDemo() && <div className="xp-banner" role="note">DEMO: channels in demo mode never send real notifications.</div>}
      {secret && (
        <div className="xp-banner xp-banner--warn" role="note">
          <p>Copy this signing secret now; it is not shown again.</p>
          <p className="xp-mono">{secret}</p>
          <p className="xp-muted xp-t-sm">Each request carries X-XamOps-Signature: sha256=&lt;HMAC-SHA256 of the raw body with this secret&gt;.</p>
          <button type="button" className="xp-btn" onClick={() => setSecret(null)}>I have copied it</button>
        </div>
      )}
      <QueryBoundary query={q} skeleton={<SkeletonBlock height={120} />}>
        {(list) => list.length === 0 ? <p className="xp-muted">No channels yet.</p> : (
          <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">Notification channels</caption>
            <thead><tr><th scope="col">Name</th><th scope="col">Type</th><th scope="col">Destination (masked)</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
            <tbody>{list.map((c) => {
              const mine = test.variables === c.id;
              return (
                <tr key={c.id}><td className="xp-cell-name">{c.name}
                  {c.warning && <span className="xp-cell-sub"><TonePill tone="warn">{c.warning.toLowerCase().includes('no longer delivers') ? 'No longer delivers' : 'Check URL'}</TonePill> {c.warning}</span>}</td>
                  <td><span className="xp-pill xp-pill--nodata">{CHANNEL_KIND_LABEL[c.kind] ?? c.kind}</span></td><td className="xp-mono">{c.summary}</td>
                  <td><div className="xp-row">
                    <button type="button" className="xp-btn" onClick={() => test.mutate(c.id)} disabled={test.isPending}>{mine && test.isPending ? 'Sending…' : 'Send test'}</button>
                    <button type="button" className="xp-btn xp-btn--danger" onClick={() => del.mutate(c.id)}>Delete</button>
                    {mine && test.isSuccess && <span className="xp-pill xp-pill--ok" role="status">Test sent</span>}
                    {mine && test.isError && <span className="xp-err" role="alert">{friendlyError(test.error)}</span>}
                  </div></td></tr>
              );
            })}</tbody>
          </table></div>
        )}
      </QueryBoundary>
      <p className="xp-muted xp-t-sm">Send test: Sends a sample High CPU incident card.</p>
      <Card title="Add a channel" id="xp-chan">
        <div className="xp-chan-types" role="group" aria-label="Channel type">
          {MAIN_KINDS.map((k) => typeButton(k, false))}
          {OTHER_KINDS.map((k) => typeButton(k, true))}
        </div>
        {steps && (
          <div className="xp-chan-steps"><p className="xp-t-sm">How to get the URL</p>
            <ol>{steps.map((s) => <li key={s}>{s}</li>)}</ol>
          </div>
        )}
        {form.kind === 'WEBHOOK' && <p className="xp-muted xp-t-sm">Webhook channels created before request signing are unsigned until you delete and recreate them.</p>}
        <div className="xp-row">
          <div className="xp-field"><label htmlFor="c-name">Name</label><input id="c-name" className="xp-input" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} /></div>
          <div className="xp-field" style={{ flex: 1 }}><label htmlFor="c-val">{form.kind === 'EMAIL' ? 'Email addresses' : 'Webhook URL (https)'}</label>
            <input id="c-val" className="xp-input xp-input--mono" type={form.kind === 'EMAIL' ? 'text' : 'password'} autoComplete="off" value={form.value}
              aria-invalid={!!shownError} aria-describedby={shownError ? 'c-val-err' : undefined}
              onChange={(e) => { setForm({ ...form, value: e.target.value }); if (create.error) create.reset(); }} onBlur={() => setTouched(true)} placeholder={PLACEHOLDER[form.kind]} />
            {shownError && <p id="c-val-err" className="xp-err" role="alert">{shownError}</p>}
            <span className="xp-muted xp-t-sm">Saved addresses are write-only. After saving you will only see a masked version.</span></div>
          <button type="button" className="xp-btn xp-btn--primary" style={{ alignSelf: 'flex-end' }} disabled={!form.name.trim() || !form.value.trim() || !!urlError || create.isPending} onClick={submit}>Add</button>
        </div>
      </Card>
    </>
  );
};
