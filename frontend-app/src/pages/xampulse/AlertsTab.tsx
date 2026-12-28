import React, { useEffect, useState } from 'react';
import { Link, Navigate, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { inPageState } from '../../utils/inPageNavigation';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { describeRule, xampulseAlertsApi, type IncidentVerb } from '../../api/xampulseAlertsApi';
import { isXpDemo } from '../../api/xampulseApi';
import { useViewContext } from '../../hooks/xampulse/useViewContext';
import { useAlertRecipients, useChannels, useHostNames, useIncident, useIncidents, useRules, useSilences } from '../../hooks/xampulse/useXamPulseQueries';
import { QueryBoundary } from '../../components/XamPulse/ui/QueryBoundary';
import { Card, EmptyState, ErrorState, SkeletonBlock, friendlyError, TonePill, PageHead, INCIDENT_STATE_TONE } from '../../components/XamPulse/ui/ui';
import { PredefinedAlerts } from '../../components/XamPulse/alerts/PredefinedAlerts';
import { ApplicationAlerts } from '../../components/XamPulse/alerts/ApplicationAlerts';
import { SecurityAlerts } from '../../components/XamPulse/alerts/SecurityAlerts';
import { RuleEditor, blankRule } from '../../components/XamPulse/alerts/RuleEditor';
import { defaultRecipients, emailChannelIds, recipientCount, recipientSummary, sendsEmail, withEmail } from '../../components/XamPulse/alerts/watches';
import { useAuth } from '../../contexts/AuthContext';
import { useOptionalAccounts } from '../../contexts/AccountContext';
import { useIsXpAdmin } from '../../components/XamPulse/shell/useXamTabAccess';
import { xamPulseHostPath, xamPulsePath, xamPulseServicePath } from '../../constants/xampulseTabs';
import { canOpenSreIncidents, RESPOND_INCIDENTS_TITLE, SRE_INCIDENTS_PATH } from '../../constants/xampulseNav';
import { useXamTabAccess as useSidebarTabAccess } from '../../contexts/XamTabAccessContext';

/** APM alert groups are services and outside services, not hosts (ApmAlertSignals on the server). */
const SERVICE_GROUP = 'service:';
const OUTSIDE_GROUP = 'outside:';
const plural = (n: number, one: string, many: string): string => `${n} ${n === 1 ? one : many}`;
function impacted(ids: string[]): string {
  const services = ids.filter((id) => id.startsWith(SERVICE_GROUP)).length;
  const outside = ids.filter((id) => id.startsWith(OUTSIDE_GROUP)).length;
  const hosts = ids.length - services - outside;
  const parts = [hosts || (!services && !outside) ? plural(hosts, 'impacted host', 'impacted hosts') : '', services ? plural(services, 'service', 'services') : '',
    outside ? plural(outside, 'outside service', 'outside services') : ''].filter(Boolean);
  return parts.join(' · ');
}
import { formatAgo, formatDateTime } from '../../utils/xampulse/format';
import type { XpAlertRule, XpChannelInput, XpIncident } from '../../types/xampulse';

type Sub = 'rules' | 'incidents' | 'silences' | 'channels';
const SUBS: [Sub, string][] = [['incidents', 'Incidents'], ['rules', 'Rules'], ['silences', 'Silences'], ['channels', 'Channels']];
const SEV_PILL: Record<XpIncident['severity'], string> = { CRITICAL: 'crit', HIGH: 'crit', MEDIUM: 'warn', LOW: 'info' };

const useRefresh = () => {
  const client = useQueryClient();
  return () => client.invalidateQueries({ queryKey: ['xp', isXpDemo() ? 'demo' : 'live'] });
};

export const INCIDENT_PAGE_SIZE = 10;

export const IncidentsView: React.FC = () => {
  const ctx = useViewContext();
  const [pageNumber, setPageNumber] = useState(0);
  const accountFilter = ctx.effectiveAccountIds.join(',');
  useEffect(() => setPageNumber(0), [accountFilter]);
  // Not limited to the selected time range: an incident opened before it and still open is still open. This is the
  // list Overview counts and SRE > Incidents shows (the same xp_incident rows, newest first).
  const q = useIncidents({ accountIds: ctx.scope.accountIds }, { page: pageNumber, size: INCIDENT_PAGE_SIZE });
  const hostNames = useHostNames(ctx.effectiveAccountIds);
  useEffect(() => {
    if (!q.data || q.data.total === 0) return;
    const lastPage = Math.max(0, Math.ceil(q.data.total / q.data.size) - 1);
    if (pageNumber > lastPage) setPageNumber(lastPage);
  }, [pageNumber, q.data]);
  const refresh = useRefresh();
  const [params] = useSearchParams();
  const requestedIncident = Number(params.get('incident'));
  const linkedIncidentId = Number.isInteger(requestedIncident) && requestedIncident > 0 ? requestedIncident : null;
  const linkedIncident = useIncident(linkedIncidentId);
  const [open, setOpen] = useState<number | null>(linkedIncidentId);
  useEffect(() => setOpen(linkedIncidentId), [linkedIncidentId]);
  const [comments, setComments] = useState<Record<number, string>>({});
  const comment = (id: number) => comments[id] ?? '';
  const act = useMutation({
    mutationFn: ({ id, verb }: { id: number; verb: IncidentVerb }) =>
      xampulseAlertsApi.incidentAction(id, verb, verb === 'snooze' ? { snoozeUntil: new Date(Date.now() + 3_600_000).toISOString() } : verb === 'comment' ? { comment: comment(id) } : {}),
    onSuccess: (_result, variables) => { setComments((current) => ({ ...current, [variables.id]: '' })); void refresh(); },
  });
  const renderIncident = (i: XpIncident) => (
    <Card key={i.id}>
      <div className="xp-row">
        <TonePill tone={SEV_PILL[i.severity] as 'crit' | 'warn' | 'info'} live={i.state === 'OPEN' && (i.severity === 'CRITICAL' || i.severity === 'HIGH')}>{i.severity}</TonePill>
        <span className="xp-item__title">{i.title}</span>
        <TonePill tone={INCIDENT_STATE_TONE[i.state] ?? 'nodata'}>{i.state}</TonePill>
        <span className="xp-spacer" />
        <span className="xp-item__meta">opened <span className="xp-mono">{formatAgo(i.openedAt)}</span></span>
      </div>
      <p className="xp-item__body">{i.summary}</p>
      <div className="xp-location">Account {i.accountId} · {impacted(i.instanceIds)} · {i.ruleIds.length === 0 ? 'XamPulse predefined' : `${i.ruleIds.length} rule${i.ruleIds.length === 1 ? '' : 's'}`}{i.ackBy ? ` · acknowledged by ${i.ackBy}` : ''}{i.resolvedAt ? ` · resolved ${formatAgo(i.resolvedAt)}` : ''}</div>
      {i.instanceIds.length > 0 && <div className="xp-item__actions">{i.instanceIds.map((id) => (
        id.startsWith(SERVICE_GROUP) ? <Link key={id} className="xp-btn xp-btn--sm" to={ctx.link(xamPulseServicePath(id.slice(SERVICE_GROUP.length), i.accountId))}>{id.slice(SERVICE_GROUP.length)}</Link>
          : id.startsWith(OUTSIDE_GROUP) ? <span key={id} className="xp-pill xp-pill--info" title="An outside service your apps call">{id.slice(OUTSIDE_GROUP.length)}</span>
            : <Link key={id} className="xp-btn xp-btn--sm" to={ctx.link(xamPulseHostPath(id, i.accountId))}>{hostNames.data?.[id] ? <>{hostNames.data[id]} <span className="xp-cell-sub" style={{ display: 'inline' }}>{id}</span></> : id}</Link>
      ))}</div>}
      <div className="xp-row">
        {i.state === 'OPEN' && <button type="button" className="xp-btn" disabled={act.isPending} onClick={() => act.mutate({ id: i.id, verb: 'ack' })}>Acknowledge</button>}
        {i.state === 'ACKED' && <button type="button" className="xp-btn" disabled={act.isPending} onClick={() => act.mutate({ id: i.id, verb: 'unack' })}>Unacknowledge</button>}
        <button type="button" className="xp-btn" disabled={act.isPending || i.state === 'RESOLVED'} onClick={() => act.mutate({ id: i.id, verb: 'snooze' })}>Snooze 1h</button>
        <button type="button" className="xp-btn" disabled={act.isPending || i.state === 'RESOLVED'} onClick={() => act.mutate({ id: i.id, verb: 'resolve' })}>Resolve</button>
        <button type="button" className="xp-btn xp-btn--ghost" aria-expanded={open === i.id} onClick={() => setOpen(open === i.id ? null : i.id)}>Timeline</button>
      </div>
      {open === i.id && (
        <div style={{ marginTop: 12 }}>
          <ul className="xp-timeline">{i.timeline.map((t) => <li key={`${t.ts}-${t.text}`}><span className="xp-timeline__ic" aria-hidden="true"><span className="xp-dot" /></span><span><span className="xp-eyebrow">{t.kind}</span><br />{t.text}</span><span className="xp-timeline__meta">{formatDateTime(t.ts)}</span></li>)}</ul>
          <div className="xp-row" style={{ marginTop: 8 }}>
            <label className="xp-sr" htmlFor={`xp-cm-${i.id}`}>Comment</label>
            <input id={`xp-cm-${i.id}`} className="xp-input" placeholder="Add a comment" value={comment(i.id)} onChange={(e) => setComments((current) => ({ ...current, [i.id]: e.target.value }))} style={{ flex: 1 }} />
            <button type="button" className="xp-btn" disabled={!comment(i.id).trim() || act.isPending} onClick={() => act.mutate({ id: i.id, verb: 'comment' })}>Post</button>
          </div>
        </div>
      )}
    </Card>
  );
  return (
    <QueryBoundary query={q} skeleton={<SkeletonBlock height={200} />}>
      {(page) => {
        const pageItems = page.items.map((incident) => linkedIncident.data?.id === incident.id ? linkedIncident.data : incident);
        const linkedOutsidePage = !!linkedIncident.data && !page.items.some((incident) => incident.id === linkedIncident.data?.id);
        const start = page.page * page.size + 1;
        const end = Math.min(page.total, (page.page + 1) * page.size);
        const pages = Math.max(1, Math.ceil(page.total / page.size));
        return (
          <>
            {linkedIncident.isLoading && linkedIncidentId !== null && <SkeletonBlock height={120} label="Loading linked incident" />}
            {linkedIncident.error && <ErrorState error={linkedIncident.error} compact />}
            {linkedOutsidePage && (
              <section aria-label="Linked incident">
                <div className="xp-banner" role="status">Linked incident {linkedIncident.data!.id} is outside the current page.</div>
                {renderIncident(linkedIncident.data!)}
              </section>
            )}
            <p className="xp-muted xp-t-sm" style={{ margin: '0 0 8px' }}>All incidents for the selected accounts, newest first, whatever the time range: the same list as <Link to={SRE_INCIDENTS_PATH}>{RESPOND_INCIDENTS_TITLE}</Link>, where XamAI's investigation of each one is shown.</p>
            {act.error && <ErrorState error={act.error} compact />}
            {pageItems.length > 0
              ? <div className="xp-grid">{pageItems.map(renderIncident)}</div>
              : !linkedOutsidePage && <Card><EmptyState title="No incidents" body="Related alerts are grouped into incidents. These accounts have none." action={<Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulsePath('alerts', '?view=rules'))}>Review alert rules</Link>} /></Card>}
            {page.total > 0 && <nav className="xp-pagination" aria-label="Incident pages">
              <span className="xp-pagination__range" role="status">Showing {start}–{end} of {page.total.toLocaleString()} incidents</span>
              <button type="button" className="xp-btn xp-btn--sm" disabled={page.page === 0} onClick={() => setPageNumber(page.page - 1)}>Previous</button>
              <span>Page {page.page + 1} of {pages}</span>
              <button type="button" className="xp-btn xp-btn--sm" disabled={end >= page.total} onClick={() => setPageNumber(page.page + 1)}>Next</button>
            </nav>}
          </>
        );
      }}
    </QueryBoundary>
  );
};

const RulesView: React.FC<{ initialPrefill: Partial<XpAlertRule['condition']> | null; startNew: boolean }> = ({ initialPrefill, startNew }) => {
  const ctx = useViewContext();
  const rules = useRules(ctx.effectiveAccountIds);
  const refresh = useRefresh();
  const accountId = ctx.effectiveAccountIds[0] ?? 0;
  const [editing, setEditing] = useState<XpAlertRule | null>(() => (initialPrefill || startNew ? { ...blankRule(accountId), condition: { ...blankRule(accountId).condition, ...(initialPrefill ?? {}) } } : null));
  // Loaded with the list: the Email column reads which rules send to an email channel.
  const channels = useChannels(ctx.effectiveAccountIds[0], true);
  const userEmail = useAuth().userProfile?.email;
  const toggle = useMutation({ mutationFn: (r: XpAlertRule) => xampulseAlertsApi.updateRule({ ...r, enabled: !r.enabled }), onSuccess: () => { void refresh(); } });
  const channelList = channels.data ?? [];
  // A rule's email state needs the channel list as well as the rule. Until that list has arrived the state is unknown,
  // so the Email column shows no switch rather than an "off" that may be wrong and that a click would act on.
  const channelsReady = channels.data !== undefined;
  // The account's team: a rule or built-in alert without recipients of its own emails the primary user.
  const team = useAlertRecipients(ctx.effectiveAccountIds[0]);
  const primaryEmail = team.data?.find((p) => p.primary)?.email;
  // Email on or off for one rule. The first time, with no email channel in the account, one is made with the primary
  // user's address; without a primary user with an address the rule opens in the editor to ask for one.
  const email = useMutation({
    mutationFn: async (r: XpAlertRule) => {
      const on = !sendsEmail(r, channelList);
      let created: number | undefined;
      if (on && emailChannelIds(channelList).length === 0 && primaryEmail) {
        created = (await xampulseAlertsApi.createChannel({ accountId: r.scope.accountIds[0] ?? accountId, kind: 'EMAIL', name: 'Alert emails', config: { to: [primaryEmail] } })).id;
      }
      return xampulseAlertsApi.updateRule({ ...r, routing: withEmail(r, channelList, on, created) });
    },
    onSuccess: () => { void refresh(); void channels.refetch(); },
  });
  const emailTo = defaultRecipients(team.data, channelList.find((ch) => ch.kind === 'EMAIL')?.summary);
  const del = useMutation({ mutationFn: (id: number) => xampulseAlertsApi.deleteRule(id), onSuccess: () => { void refresh(); } });
  return (
    <>
      {editing && <RuleEditor key={editing.id ?? 'new'} initial={editing} channels={channelList} userEmail={userEmail} onCancel={() => setEditing(null)} onSaved={() => { setEditing(null); void refresh(); }} onReload={() => { void rules.refetch().then((r) => { const fresh = r.data?.find((x) => x.id === editing.id); setEditing(fresh ?? null); }); }} />}
      {email.error && <p className="xp-err" role="alert">{friendlyError(email.error)}</p>}
      {!editing && <PredefinedAlerts emailTo={emailTo} />}
      {!editing && <ApplicationAlerts emailTo={emailTo} />}
      {!editing && <SecurityAlerts emailTo={emailTo} />}
      <Card title="Your rules">
      <QueryBoundary query={rules} skeleton={<SkeletonBlock height={200} />}>
        {(list) => list.length === 0 ? <EmptyState title="No alert rules yet" body="Start with a rule for high CPU or a host that stops reporting." action={<button type="button" className="xp-btn" onClick={() => setEditing(blankRule(accountId))}>Create a rule</button>} /> : (
          <div className="xp-table-wrap"><table className="xp-table">
            <caption className="xp-sr">Alert rules</caption>
            <thead><tr><th scope="col">Rule</th><th scope="col">What it does</th><th scope="col">Severity</th><th scope="col">Enabled</th><th scope="col">Email</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
            <tbody>{list.map((r) => (
              <tr key={r.id}>
                <td><span className="xp-cell-name">{r.name}</span></td>
                <td style={{ whiteSpace: 'normal', maxWidth: 520, color: 'var(--xp-text2)', padding: '10px 12px' }}>{describeRule(r)}</td>
                <td><TonePill tone={r.severity === 'CRITICAL' || r.severity === 'HIGH' ? 'crit' : r.severity === 'MEDIUM' ? 'warn' : 'info'}>{r.severity}</TonePill></td>
                <td><button type="button" role="switch" aria-checked={r.enabled} className="xp-switch" disabled={toggle.isPending} onClick={() => toggle.mutate(r)}><span className="xp-sr">{r.enabled ? 'On' : 'Off'}</span></button></td>
                <td>
                  {!channelsReady ? (
                    <span className="xp-muted" title={channels.error ? 'The alert channels could not be loaded: reload the page to try again' : undefined}>
                      {channels.error ? '\u2014' : '\u2026'}
                      <span className="xp-sr">Email for {r.name}: {channels.error ? 'unknown, the alert channels could not be loaded' : 'loading'}</span>
                    </span>
                  ) : (
                  <button type="button" role="switch" aria-checked={sendsEmail(r, channelList)} aria-label={`Email for ${r.name}`} className="xp-switch"
                    disabled={email.isPending}
                    title={!sendsEmail(r, channelList) ? 'Send an email when this rule fires'
                      : r.routing.emailRecipients && recipientCount(r.routing.emailRecipients) > 0 ? `Emails go to the ${recipientSummary(r.routing.emailRecipients)} chosen for this rule`
                        : `Emails go to ${emailTo ?? 'the alert email'}`}
                    onClick={() => { if (!sendsEmail(r, channelList) && emailChannelIds(channelList).length === 0 && !primaryEmail) { setEditing(r); return; } email.mutate(r); }}>
                    <span className="xp-sr">{sendsEmail(r, channelList) ? 'On' : 'Off'}</span>
                  </button>
                  )}
                </td>
                <td><div className="xp-row"><button type="button" className="xp-btn xp-btn--sm" onClick={() => setEditing(r)}>Edit</button><button type="button" className="xp-btn xp-btn--sm xp-btn--danger" onClick={() => { if (r.id !== undefined && window.confirm(`Delete "${r.name}"?`)) del.mutate(r.id); }}>Delete</button></div></td>
              </tr>
            ))}</tbody>
          </table></div>
        )}
      </QueryBoundary>
      </Card>
      {!editing && <div><button type="button" className="xp-btn xp-btn--primary" onClick={() => setEditing(blankRule(accountId))}>New rule</button></div>}
    </>
  );
};

const SilencesView: React.FC = () => {
  const ctx = useViewContext();
  const q = useSilences(ctx.effectiveAccountIds);
  const refresh = useRefresh();
  const [reason, setReason] = useState('');
  const [hours, setHours] = useState(2);
  const [hosts, setHosts] = useState('');
  const create = useMutation({
    mutationFn: () => xampulseAlertsApi.createSilence({
      accountId: ctx.effectiveAccountIds[0] ?? 0, reason: reason.trim(), startsAt: new Date().toISOString(), endsAt: new Date(Date.now() + hours * 3_600_000).toISOString(),
      matcher: hosts.trim() ? { instanceIds: hosts.split(',').map((s) => s.trim()).filter(Boolean) } : {},
    }),
    onSuccess: () => { setReason(''); setHosts(''); void refresh(); },
  });
  const del = useMutation({ mutationFn: (id: number) => xampulseAlertsApi.deleteSilence(id), onSuccess: () => { void refresh(); } });
  return (
    <>
      <Card title="Silence alerts for a while" id="xp-sil">
        <div className="xp-row">
          <div className="xp-field"><label htmlFor="s-reason">Reason</label><input id="s-reason" className="xp-input" value={reason} onChange={(e) => setReason(e.target.value)} placeholder="Planned maintenance" /></div>
          <div className="xp-field"><label htmlFor="s-hours">Hours</label><input id="s-hours" type="number" min={1} max={168} className="xp-input" value={hours} onChange={(e) => setHours(Math.max(1, Math.min(168, Number(e.target.value) || 1)))} style={{ width: 90 }} /></div>
          <div className="xp-field"><label htmlFor="s-hosts">Hosts (optional, comma separated ids)</label><input id="s-hosts" className="xp-input xp-input--mono" value={hosts} onChange={(e) => setHosts(e.target.value)} placeholder="all hosts" /></div>
          <button type="button" className="xp-btn xp-btn--primary" disabled={!reason.trim() || create.isPending} onClick={() => create.mutate()} style={{ alignSelf: 'flex-end' }}>Silence</button>
        </div>
        {create.error && <p className="xp-err" role="alert">{friendlyError(create.error)}</p>}
      </Card>
      <QueryBoundary query={q} skeleton={<SkeletonBlock height={120} />}>
        {(list) => list.length === 0 ? <p className="xp-muted">No active silences.</p> : (
          <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">Silences</caption>
            <thead><tr><th scope="col">Reason</th><th scope="col">Scope</th><th scope="col">Starts</th><th scope="col">Ends</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
            <tbody>{list.map((s) => <tr key={s.id}><td>{s.reason}</td><td>{s.matcher.instanceIds?.length ? `${s.matcher.instanceIds.length} host(s)` : s.matcher.ruleIds?.length ? `${s.matcher.ruleIds.length} rule(s)` : s.matcher.severity?.length ? s.matcher.severity.join(', ') : 'All alerts'}<span className="xp-cell-sub">Account {s.accountId}</span></td><td className="xp-mono">{formatDateTime(s.startsAt)}</td><td className="xp-mono">{formatDateTime(s.endsAt)}</td><td><button type="button" className="xp-btn xp-btn--danger" onClick={() => { if (s.id !== undefined) del.mutate(s.id); }}>End</button></td></tr>)}</tbody>
          </table></div>
        )}
      </QueryBoundary>
    </>
  );
};

const ChannelsView: React.FC<{ admin: boolean }> = ({ admin }) => {
  const ctx = useViewContext();
  const q = useChannels(ctx.effectiveAccountIds[0], admin);
  const refresh = useRefresh();
  const [form, setForm] = useState<{ kind: XpChannelInput['kind']; name: string; value: string }>({ kind: 'SLACK', name: '', value: '' });
  const [tested, setTested] = useState<number | null>(null);
  const create = useMutation({
    mutationFn: () => xampulseAlertsApi.createChannel({ accountId: ctx.effectiveAccountIds[0] ?? 0, kind: form.kind, name: form.name.trim(), config: form.kind === 'EMAIL' ? { to: form.value.split(',').map((s) => s.trim()).filter(Boolean) } : { url: form.value.trim() } }),
    onSuccess: () => { setForm({ ...form, name: '', value: '' }); void refresh(); },
  });
  const test = useMutation({ mutationFn: (id: number) => xampulseAlertsApi.testChannel(id), onSuccess: (_d, id) => setTested(id) });
  const del = useMutation({ mutationFn: (id: number) => xampulseAlertsApi.deleteChannel(id), onSuccess: () => { void refresh(); } });
  if (!admin) return <Card><EmptyState title="Notification channels are administrator-only" body="Destinations are write-only and masked. Ask an administrator to review or change them." /></Card>;
  return (
    <>
      {!admin && <div className="xp-banner xp-banner--warn" role="note">Only administrators can add or change notification channels. You can see which ones exist.</div>}
      {isXpDemo() && <div className="xp-banner" role="note">DEMO: channels in demo mode never send real notifications.</div>}
      <QueryBoundary query={q} skeleton={<SkeletonBlock height={120} />}>
        {(list) => list.length === 0 ? <p className="xp-muted">No channels yet.</p> : (
          <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">Notification channels</caption>
            <thead><tr><th scope="col">Name</th><th scope="col">Type</th><th scope="col">Destination (masked)</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
            <tbody>{list.map((c) => (
              <tr key={c.id}><td className="xp-cell-name">{c.name}</td><td><span className="xp-pill xp-pill--nodata">{c.kind}</span></td><td className="xp-mono">{c.summary}</td>
                <td>{admin && <div className="xp-row"><button type="button" className="xp-btn" onClick={() => test.mutate(c.id)} disabled={test.isPending}>Send test</button><button type="button" className="xp-btn xp-btn--danger" onClick={() => del.mutate(c.id)}>Delete</button>{tested === c.id && <span className="xp-pill xp-pill--ok" role="status">Test sent</span>}</div>}</td></tr>
            ))}</tbody>
          </table></div>
        )}
      </QueryBoundary>
      {admin && (
        <Card title="Add a channel" id="xp-chan">
          <div className="xp-row">
            <div className="xp-field"><label htmlFor="c-kind">Type</label><select id="c-kind" className="xp-select" value={form.kind} onChange={(e) => setForm({ ...form, kind: e.target.value as XpChannelInput['kind'], value: '' })}>{(['SLACK', 'TEAMS', 'WEBHOOK', 'EMAIL'] as const).map((k) => <option key={k}>{k}</option>)}</select></div>
            <div className="xp-field"><label htmlFor="c-name">Name</label><input id="c-name" className="xp-input" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} /></div>
            <div className="xp-field" style={{ flex: 1 }}><label htmlFor="c-val">{form.kind === 'EMAIL' ? 'Email addresses' : 'Webhook URL (https)'}</label>
              <input id="c-val" className="xp-input xp-input--mono" type={form.kind === 'EMAIL' ? 'text' : 'password'} autoComplete="off" value={form.value} onChange={(e) => setForm({ ...form, value: e.target.value })} placeholder={form.kind === 'EMAIL' ? 'oncall@example.com' : 'https://hooks.example.com/...'} />
              <span className="xp-muted xp-t-sm">Saved addresses are write-only. After saving you will only see a masked version.</span></div>
            <button type="button" className="xp-btn xp-btn--primary" style={{ alignSelf: 'flex-end' }} disabled={!form.name.trim() || !form.value.trim() || create.isPending} onClick={() => create.mutate()}>Add</button>
          </div>
          {create.error && <p className="xp-err" role="alert">{friendlyError(create.error)}</p>}
        </Card>
      )}
    </>
  );
};

const AlertsTab: React.FC = () => {
  const [params, setParams] = useSearchParams();
  const admin = useIsXpAdmin();
  const location = useLocation();
  const navigate = useNavigate();
  const state = (location.state ?? null) as { prefill?: { metric?: string; agg?: XpAlertRule['condition']['agg'] }; newRule?: boolean } | null;
  const requested = params.get('view');
  const hasRuleIntent = !!(state?.prefill || state?.newRule);
  const sub: Sub = hasRuleIntent ? 'rules' : requested === 'rules' || requested === 'silences' || requested === 'channels' ? requested : 'incidents';
  useEffect(() => {
    if (!hasRuleIntent) return;
    const next = new URLSearchParams(params);
    next.set('view', 'rules');
    // Clears the one-time prefill and keeps the page mounted (utils/inPageNavigation).
    navigate({ pathname: location.pathname, search: `?${next.toString()}`, hash: location.hash }, { replace: true, state: inPageState(location) });
  }, [hasRuleIntent, location.hash, location.pathname, navigate, params]);
  // One incident list: the Incidents view hands over to Respond › Incidents (SRE), a linked incident to its own page.
  // Only for users the sidebar lets open SRE; anyone else keeps this list, as does demo mode (SRE has no demo data).
  // SRE lists the first sidebar account only, so the list hands over only when this view's scope is that one account
  // (one sidebar account matching one XamPulse account). Several accounts, an accounts= link or an unmatched selection
  // keep this list, which links to Respond › Incidents. Undecided until the access profile and accounts load.
  const sidebarAccess = useSidebarTabAccess();
  const ctx = useViewContext();
  const sidebarSelection = useOptionalAccounts()?.selectedAccountIds ?? [];
  const linkedIncident = Number(params.get('incident'));
  const hasLinkedIncident = Number.isInteger(linkedIncident) && linkedIncident > 0;
  const toSre = sub === 'incidents' && !isXpDemo() && sidebarAccess.loaded && canOpenSreIncidents(sidebarAccess.gate);
  const sameScope = sidebarSelection.length === 1 && ctx.sidebarAccountIds.length === 1;
  if (toSre && hasLinkedIncident) return <Navigate replace to={`/sre/incidents/${linkedIncident}`} />;
  if (toSre && ctx.accountsSettled && sameScope) return <Navigate replace to={SRE_INCIDENTS_PATH} />;
  const incidentsReady = sidebarAccess.loaded && (!toSre || ctx.accountsSettled);
  const selectSub = (next: Sub) => setParams((current) => { const copy = new URLSearchParams(current); copy.set('view', next); if (next !== 'incidents') copy.delete('incident'); return copy; }, { replace: true, state: inPageState(location) });
  return (
    <>
      <PageHead sub="Incidents are the operational queue; rules, silences and channels control what happens next."
        extra={<div className="xp-seg" role="group" aria-label="Alerts view">{SUBS.map(([id, label]) => <button key={id} type="button" aria-pressed={sub === id} onClick={() => selectSub(id)}>{label}</button>)}</div>} />
      {isXpDemo() && sub !== 'channels' && <div className="xp-banner" role="note">DEMO: alerts created in demo mode never send external notifications.</div>}
      {sub === 'rules' && <RulesView initialPrefill={state?.prefill ?? null} startNew={!!state?.newRule} />}
      {sub === 'incidents' && (incidentsReady ? <IncidentsView /> : <SkeletonBlock height={200} />)}
      {sub === 'silences' && <SilencesView />}
      {sub === 'channels' && <ChannelsView admin={admin} />}
    </>
  );
};

export default AlertsTab;
