import React, { useMemo, useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { XpApiError } from '../../../api/xampulseErrors';
import { describeRule, xampulseAlertsApi } from '../../../api/xampulseAlertsApi';
import { useAlertRecipients, useApmServices, useHosts } from '../../../hooks/xampulse/useXamPulseQueries';
import { outsideKey } from '../../../utils/xampulse/apm';
import type { XpAlertRule, XpChannel, XpConditionType, XpEmailRecipients } from '../../../types/xampulse';
import { Card, ErrorState, friendlyError } from '../ui/ui';
import { BacktestPanel } from './BacktestPanel';
import { EmailRecipientsDialog } from './EmailRecipientsDialog';
import {
  EMAIL_PATTERN, HOLDS, WATCHES, WINDOWS, defaultRecipients, defaults, emailChannelIds, fromCondition, recipientCount, recipientSummary, sendsEmail, simpleName, toCondition, watchById, withEmail,
  type Direction, type Simple, type WatchId,
} from './watches';

/** A new rule starts as the form's first choice: CPU busy above 90% for 10 minutes on every server. */
export function blankRule(accountId: number): XpAlertRule {
  const s = defaults('cpu');
  return {
    name: simpleName(s), enabled: true, severity: watchById('cpu').severity, scope: { accountIds: [accountId] },
    condition: toCondition(s), grouping: { by: ['instance_id'], dedupeWindow: '30m' }, routing: { channelIds: [], createTicket: false },
  };
}

const DURATION = /^\d{1,3}[mhd]$/;
const TYPES: [XpConditionType, string][] = [['METRIC_THRESHOLD', 'Metric crosses a threshold'], ['LOG_COUNT', 'Matching log lines'], ['HEARTBEAT_MISSING', 'Host stops reporting'], ['METRIC_ANOMALY', 'Metric leaves its normal band'], ['FORECAST', 'Disk forecast to fill']];
const SEVERITIES: [XpAlertRule['severity'], string][] = [['CRITICAL', 'Critical'], ['HIGH', 'High'], ['MEDIUM', 'Medium'], ['LOW', 'Low']];

/** Validation messages for a rule. Empty means it can be saved. */
export function validateRule(r: XpAlertRule): string[] {
  const errs: string[] = [];
  const c = r.condition;
  if (!r.name.trim()) errs.push('Give the rule a name.');
  if (!DURATION.test(c.window)) errs.push('Window must look like 5m, 1h or 1d.');
  if (!DURATION.test(c.for) && c.for !== '0m') errs.push('"For" must look like 10m or 0m.');
  if ((c.type === 'METRIC_THRESHOLD' || c.type === 'METRIC_ANOMALY' || c.type === 'FORECAST') && !c.metric) errs.push('Choose a metric.');
  if ((c.type === 'METRIC_THRESHOLD' || c.type === 'LOG_COUNT') && (c.value === undefined || Number.isNaN(c.value))) errs.push('Enter a threshold value.');
  if (c.type === 'LOG_COUNT' && !c.query) errs.push('Enter a log query to count.');
  return errs;
}

/** What the simple form checks on top: a value that makes sense for what is watched. */
export function validateSimple(s: Simple): string[] {
  const w = watchById(s.watch);
  if (w.input === 'none') return [];
  if (!Number.isFinite(s.value) || s.value <= 0) return [w.input === 'days' ? 'Enter a number of days above 0.' : 'Enter a value above 0.'];
  if (w.input === 'percent' && s.value >= 100) return ['Enter a percentage below 100.'];
  if (w.input === 'days' && s.value > 90) return ['Choose 90 days or fewer.'];
  return [];
}

interface Props {
  initial: XpAlertRule; channels: XpChannel[]; onSaved: () => void; onCancel: () => void; onReload: () => void;
  /** The address offered when the account has no email channel and no primary user with an address (the signed-in user's). */
  userEmail?: string;
}

export const RuleEditor: React.FC<Props> = ({ initial, channels, onSaved, onCancel, onReload, userEmail }) => {
  const [rule, setRule] = useState<XpAlertRule>(initial);
  const [simple, setSimple] = useState<Simple | null>(() => fromCondition(initial.condition));
  const [custom, setCustom] = useState(simple === null);
  // A new rule's name follows the choices until someone types one.
  const [nameTouched, setNameTouched] = useState(initial.id !== undefined);
  const [emailOn, setEmailOn] = useState(() => sendsEmail(initial, channels));
  const [emailTo, setEmailTo] = useState(userEmail ?? '');
  // The rule's own recipients (chosen in the pop-up); null: the default, the account's primary user.
  const [recipients, setRecipients] = useState<XpEmailRecipients | null>(() => (recipientCount(initial.routing.emailRecipients) > 0 ? initial.routing.emailRecipients! : null));
  // The account's team, loaded once email is on: who the email goes to without recipients of the rule's own.
  const team = useAlertRecipients(emailOn ? rule.scope.accountIds[0] : undefined);
  const primaryEmail = team.data?.find((p) => p.primary)?.email;
  const [picking, setPicking] = useState(false);
  const [pickServers, setPickServers] = useState((initial.scope.instanceIds?.length ?? 0) > 0);
  const [serverFilter, setServerFilter] = useState('');
  const hosts = useHosts(pickServers ? rule.scope.accountIds : [], { size: 200 });
  // Names for the APM pickers: the services and outside services APM saw in the last day.
  const [day] = useState(() => ({ to: new Date().toISOString(), from: new Date(Date.now() - 86_400_000).toISOString() }));
  const apmTarget = simple ? watchById(simple.watch).target : undefined;
  const apm = useApmServices(apmTarget ? rule.scope.accountIds : [], day.from, day.to);
  const serviceNames = useMemo(() => [...new Set((apm.data?.services ?? []).filter((x) => !x.system).map((x) => x.service))].sort(), [apm.data]);
  const outsideNames = useMemo(() => {
    const names = new Set<string>();
    for (const n of apm.data?.nodes ?? []) {
      if (n.kind !== 'EXTERNAL') continue;
      // The name an outside rule groups by: an AWS service, each host of the folded long tail, else the node's own
      // key (a DNS name, a server of the account, or an address), never its addresses or its label's decorations.
      if (n.id.startsWith('aws:')) (n.members ?? []).forEach((m) => names.add(`AWS ${m.label.split(' \u00b7 ')[0]}`));
      else if (n.id.startsWith('ext-more:')) (n.members ?? []).forEach((m) => names.add(m.label));
      else names.add(outsideKey(n));
    }
    return [...names].sort();
  }, [apm.data]);

  const emailChannels = channels.filter((ch) => ch.kind === 'EMAIL');
  const otherChannels = channels.filter((ch) => ch.kind !== 'EMAIL');
  // Email on, with no recipients of the rule's own and no email channel in the account to send by: one is made on
  // save, with the primary user's address, or with an address typed in when there is no primary user to send to.
  const needChannel = emailOn && emailChannels.length === 0 && !recipients;
  const needAddress = needChannel && !team.isLoading && !primaryEmail;

  const applySimple = (s: Simple) => {
    setSimple(s);
    const w = watchById(s.watch);
    setRule((r) => ({ ...r, condition: toCondition(s), name: nameTouched ? r.name : simpleName(s), severity: nameTouched ? r.severity : w.severity }));
  };
  const chooseWatch = (id: WatchId) => applySimple(defaults(id));

  const errs = [
    ...validateRule(rule),
    ...(!custom && simple ? validateSimple(simple) : []),
    ...(needAddress && !EMAIL_PATTERN.test(emailTo.trim()) ? ['Enter the email address alerts should go to.'] : []),
    ...(pickServers && !(rule.scope.instanceIds?.length) ? ['Pick at least one server, or choose all servers.'] : []),
  ];
  const c = rule.condition;
  const setC = (patch: Partial<XpAlertRule['condition']>) => setRule({ ...rule, condition: { ...c, ...patch } });

  const save = useMutation({
    mutationFn: async () => {
      let createdEmail: number | undefined;
      const to = needAddress ? emailTo.trim() : primaryEmail;
      if (needChannel && to) {
        const ch = await xampulseAlertsApi.createChannel({ accountId: rule.scope.accountIds[0], kind: 'EMAIL', name: 'Alert emails', config: { to: [to] } });
        createdEmail = ch.id;
      }
      const withRecipients = { ...rule, routing: { ...rule.routing, emailRecipients: emailOn && recipients ? recipients : undefined } };
      const toSave = { ...rule, routing: withEmail(withRecipients, channels, emailOn, createdEmail) };
      return toSave.id ? xampulseAlertsApi.updateRule(toSave) : xampulseAlertsApi.createRule(toSave);
    },
    onSuccess: onSaved,
  });
  const [ranFor, setRanFor] = useState<string | null>(null);
  const dry = useMutation({ mutationFn: (r: XpAlertRule) => xampulseAlertsApi.preview(r), onMutate: (r) => setRanFor(JSON.stringify(r)) });
  const stale = dry.data !== undefined && ranFor !== JSON.stringify(rule);
  const conflict = save.error instanceof XpApiError && save.error.code === 'XP_STATE_CONFLICT';

  const servers = useMemo(() => {
    const rows = hosts.data?.items ?? [];
    const f = serverFilter.trim().toLowerCase();
    return f ? rows.filter((h) => `${h.name} ${h.instanceId}`.toLowerCase().includes(f)) : rows;
  }, [hosts.data, serverFilter]);
  const chosen = new Set(rule.scope.instanceIds ?? []);
  const toggleServer = (id: string) => {
    const next = new Set(chosen);
    if (next.has(id)) next.delete(id); else next.add(id);
    setRule({ ...rule, scope: { ...rule.scope, instanceIds: [...next] } });
  };

  const w = simple ? watchById(simple.watch) : null;
  return (
    <Card title={rule.id ? `Edit rule: ${initial.name}` : 'New alert rule'} id="xp-rule">
      <div className="xp-banner xp-banner--ok" style={{ marginBottom: 12 }} role="status" aria-live="polite"><strong>In plain words:</strong> {describeRule(rule)}</div>

      {!custom && simple && w ? (
        <div className="xp-grid xp-grid--2">
          <div className="xp-field"><label htmlFor="r-watch">Alert me when</label>
            <select id="r-watch" className="xp-select" value={simple.watch} onChange={(e) => chooseWatch(e.target.value as WatchId)}>
              {(['Servers', 'Logs', 'Applications (APM)'] as const).map((g) => (
                <optgroup key={g} label={g}>{WATCHES.filter((x) => x.group === g).map((x) => <option key={x.id} value={x.id}>{x.label}</option>)}</optgroup>
              ))}
            </select>
            <span className="xp-muted xp-rule-help">{w.help}</span>
          </div>
          {w.target === 'service' && (
            <div className="xp-field"><label htmlFor="r-target">Service</label>
              <select id="r-target" className="xp-select" value={simple.target ?? ''} onChange={(e) => applySimple({ ...simple, target: e.target.value || undefined })}>
                <option value="">Every service</option>
                {[...new Set([...(simple.target ? [simple.target] : []), ...serviceNames])].map((n) => <option key={n} value={n}>{n}</option>)}
              </select>
            </div>
          )}
          {w.target === 'outside' && (
            <div className="xp-field"><label htmlFor="r-target">Outside service</label>
              <select id="r-target" className="xp-select" value={simple.target ?? ''} onChange={(e) => applySimple({ ...simple, target: e.target.value || undefined })}>
                <option value="">Every outside service</option>
                {[...new Set([...(simple.target ? [simple.target] : []), ...outsideNames])].map((n) => <option key={n} value={n}>{n}</option>)}
              </select>
            </div>
          )}
          {(w.input === 'percent' || w.input === 'number' || w.input === 'ms') && (
            <div className="xp-field"><label htmlFor="r-amount">Is</label>
              <div className="xp-row xp-rule-amount">
                {w.directions.length > 1 ? (
                  <select id="r-dir" aria-label="Above or below" className="xp-select" value={simple.direction} onChange={(e) => applySimple({ ...simple, direction: e.target.value as Direction })}>
                    <option value="above">above</option><option value="below">below</option>
                  </select>
                ) : <span>above</span>}
                <input id="r-amount" type="number" min={0} step="any" className="xp-input" value={Number.isFinite(simple.value) ? simple.value : ''} onChange={(e) => applySimple({ ...simple, value: e.target.value === '' ? Number.NaN : Number(e.target.value) })} />
                {w.input === 'percent' && <span>%</span>}
                {w.input === 'ms' && <span>ms</span>}
              </div>
            </div>
          )}
          {w.input === 'count' && (
            <div className="xp-field"><label htmlFor="r-amount">More than</label>
              <div className="xp-row xp-rule-amount"><input id="r-amount" type="number" min={1} step={1} className="xp-input" value={Number.isFinite(simple.value) ? simple.value : ''} onChange={(e) => applySimple({ ...simple, value: e.target.value === '' ? Number.NaN : Number(e.target.value) })} /><span>lines</span></div>
            </div>
          )}
          {w.input === 'days' && (
            <div className="xp-field"><label htmlFor="r-amount">Within</label>
              <div className="xp-row xp-rule-amount"><input id="r-amount" type="number" min={1} max={90} step={1} className="xp-input" value={Number.isFinite(simple.value) ? simple.value : ''} onChange={(e) => applySimple({ ...simple, value: e.target.value === '' ? Number.NaN : Number(e.target.value) })} /><span>days</span></div>
            </div>
          )}
          {w.hasWindow && (
            <div className="xp-field"><label htmlFor="r-win">{w.id === 'heartbeat' ? 'Silent for' : w.id === 'errors' ? 'Counted over' : 'Averaged over'}</label>
              <select id="r-win" className="xp-select" value={simple.window} onChange={(e) => applySimple({ ...simple, window: e.target.value })}>
                {WINDOWS.filter(([v]) => w.id !== 'heartbeat' || v !== '1m').map(([v, l]) => <option key={v} value={v}>{l}</option>)}
              </select>
            </div>
          )}
          {w.hasFor && (
            <div className="xp-field"><label htmlFor="r-for">For at least</label>
              <select id="r-for" className="xp-select" value={simple.hold} onChange={(e) => applySimple({ ...simple, hold: e.target.value })}>
                {HOLDS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
              </select>
            </div>
          )}
          <div className="xp-field"><label htmlFor="r-servers">On</label>
            <select id="r-servers" className="xp-select" value={pickServers ? 'some' : 'all'} onChange={(e) => { const some = e.target.value === 'some'; setPickServers(some); if (!some) setRule({ ...rule, scope: { ...rule.scope, instanceIds: undefined } }); }}>
              <option value="all">Every server in this account</option><option value="some">Only the servers I pick</option>
            </select>
          </div>
          <div className="xp-field"><label htmlFor="r-sev">Severity</label>
            <select id="r-sev" className="xp-select" value={rule.severity} onChange={(e) => setRule({ ...rule, severity: e.target.value as XpAlertRule['severity'] })}>{SEVERITIES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select></div>
          <div className="xp-field"><label htmlFor="r-name">Name</label><input id="r-name" className="xp-input" value={rule.name} onChange={(e) => { setNameTouched(true); setRule({ ...rule, name: e.target.value }); }} /></div>
        </div>
      ) : (
        <div className="xp-grid xp-grid--2">
          <div className="xp-field"><label htmlFor="r-name">Name</label><input id="r-name" className="xp-input" value={rule.name} onChange={(e) => setRule({ ...rule, name: e.target.value })} /></div>
          <div className="xp-field"><label htmlFor="r-sev">Severity</label>
            <select id="r-sev" className="xp-select" value={rule.severity} onChange={(e) => setRule({ ...rule, severity: e.target.value as XpAlertRule['severity'] })}>{SEVERITIES.map(([v, l]) => <option key={v} value={v}>{l}</option>)}</select></div>
          <div className="xp-field"><label htmlFor="r-type">When</label>
            <select id="r-type" className="xp-select" value={c.type} onChange={(e) => setC({ type: e.target.value as XpConditionType })}>{TYPES.map(([t, l]) => <option key={t} value={t}>{l}</option>)}</select></div>
          {c.type !== 'LOG_COUNT' && c.type !== 'HEARTBEAT_MISSING' && (
            <div className="xp-field"><label htmlFor="r-metric">Metric</label><input id="r-metric" className="xp-input xp-input--mono" value={c.metric ?? ''} onChange={(e) => setC({ metric: e.target.value })} /></div>
          )}
          {c.type === 'LOG_COUNT' && <div className="xp-field"><label htmlFor="r-query">Log query</label><input id="r-query" className="xp-input xp-input--mono" value={c.query ?? ''} onChange={(e) => setC({ query: e.target.value })} placeholder="severity:error service:api" /></div>}
          {(c.type === 'METRIC_THRESHOLD' || c.type === 'LOG_COUNT') && (
            <>
              {c.type === 'METRIC_THRESHOLD' && <div className="xp-field"><label htmlFor="r-agg">Average or</label>
                <select id="r-agg" className="xp-select" value={c.agg ?? 'avg'} onChange={(e) => setC({ agg: e.target.value as NonNullable<XpAlertRule['condition']['agg']> })}>{(['avg', 'min', 'max', 'sum', 'p95'] as const).map((a) => <option key={a}>{a}</option>)}</select></div>}
              <div className="xp-field"><label htmlFor="r-op">Is</label>
                <select id="r-op" className="xp-select" value={c.op} onChange={(e) => setC({ op: e.target.value as XpAlertRule['condition']['op'] })}>{(['>', '>=', '<', '<='] as const).map((o) => <option key={o}>{o}</option>)}</select></div>
              <div className="xp-field"><label htmlFor="r-val">Value</label><input id="r-val" type="number" className="xp-input" value={c.value ?? ''} onChange={(e) => setC({ value: e.target.value === '' ? undefined : Number(e.target.value) })} /></div>
            </>
          )}
          {c.type === 'FORECAST' && <div className="xp-field"><label htmlFor="r-fd">Days until full</label><input id="r-fd" type="number" className="xp-input" value={c.forecastDays ?? 7} onChange={(e) => setC({ forecastDays: Number(e.target.value) })} /></div>}
          <div className="xp-field"><label htmlFor="r-win">Over a window of</label><input id="r-win" className="xp-input" value={c.window} onChange={(e) => setC({ window: e.target.value })} /></div>
          <div className="xp-field"><label htmlFor="r-for">For at least</label><input id="r-for" className="xp-input" value={c.for} onChange={(e) => setC({ for: e.target.value })} /></div>
          <div className="xp-field"><label htmlFor="r-nd">If data is missing</label>
            <select id="r-nd" className="xp-select" value={c.noData} onChange={(e) => setC({ noData: e.target.value as XpAlertRule['condition']['noData'] })}><option value="KEEP">Keep the current state</option><option value="ALERT">Alert</option><option value="OK">Treat as fine</option></select></div>
          <div className="xp-field"><label htmlFor="r-instances">Instance IDs (optional)</label><input id="r-instances" className="xp-input xp-input--mono" value={(rule.scope.instanceIds ?? []).join(', ')} onChange={(e) => setRule({ ...rule, scope: { ...rule.scope, instanceIds: e.target.value.split(',').map((value) => value.trim()).filter(Boolean) } })} placeholder="i-0123, i-0456" /></div>
        </div>
      )}

      {!custom && pickServers && (
        <fieldset className="xp-rule-servers">
          <legend>Servers</legend>
          {(hosts.data?.items.length ?? 0) > 8 && <input className="xp-input" aria-label="Find a server" placeholder="Find a server" value={serverFilter} onChange={(e) => setServerFilter(e.target.value)} />}
          {hosts.isLoading && <p className="xp-muted">Loading servers…</p>}
          {hosts.error && <p className="xp-err" role="alert">{friendlyError(hosts.error)}</p>}
          <ul>{servers.map((h) => (
            <li key={h.instanceId}><label><input type="checkbox" checked={chosen.has(h.instanceId)} onChange={() => toggleServer(h.instanceId)} /> {h.name} <span className="xp-mono xp-muted">{h.instanceId}</span></label></li>
          ))}</ul>
          {hosts.data && hosts.data.items.length === 0 && <p className="xp-muted">No servers report to XamPulse in this account yet.</p>}
        </fieldset>
      )}

      <div className="xp-rule-email">
        <div className="xp-row" style={{ gap: 10 }}>
          <label style={{ display: 'flex', gap: 8, alignItems: 'center' }}><input type="checkbox" checked={emailOn} onChange={(e) => setEmailOn(e.target.checked)} /> Send an email when this alert fires</label>
          <button type="button" className="xp-btn xp-btn--sm" disabled={!emailOn} onClick={() => setPicking(true)}
            title={emailOn ? 'Choose the team members and other addresses this alert emails' : 'Turn email on to choose who gets it'}>Choose recipients</button>
        </div>
        {emailOn && recipients && (
          <span className="xp-muted">Sent to {recipientSummary(recipients)} chosen for this rule.</span>
        )}
        {emailOn && !recipients && primaryEmail && (
          <span className="xp-muted">Sent to {defaultRecipients(team.data)}, unless you choose recipients for this rule.</span>
        )}
        {emailOn && !recipients && !primaryEmail && !team.isLoading && emailChannels.length > 0 && (
          <span className="xp-muted">Sent to {emailChannels[0].summary || emailChannels[0].name}. Change the address in Channels, or choose recipients for this rule.</span>
        )}
        {picking && (
          <EmailRecipientsDialog accountId={rule.scope.accountIds[0]} title={`Who gets the email for "${rule.name || 'this rule'}"`} initial={recipients}
            onSave={(r) => { setRecipients(r && recipientCount(r) > 0 ? r : null); setPicking(false); }} onClose={() => setPicking(false)} />
        )}
        {needAddress && (
          <div className="xp-field"><label htmlFor="r-email">Send to</label>
            <input id="r-email" type="email" className="xp-input" value={emailTo} onChange={(e) => setEmailTo(e.target.value)} placeholder="you@company.com" />
            <span className="xp-muted">Saved as the account's alert email; every rule with email on uses it.</span>
          </div>
        )}
      </div>

      <details className="xp-rule-advanced">
        <summary>More options</summary>
        <div className="xp-grid xp-grid--2" style={{ marginTop: 12 }}>
          {otherChannels.length > 0 && (
            <div className="xp-field"><label htmlFor="r-ch">Also notify</label>
              <select id="r-ch" multiple className="xp-select" value={rule.routing.channelIds.filter((id) => !emailChannelIds(channels).includes(id)).map(String)}
                onChange={(e) => { const keep = rule.routing.channelIds.filter((id) => emailChannelIds(channels).includes(id)); setRule({ ...rule, routing: { ...rule.routing, channelIds: [...keep, ...Array.from(e.target.selectedOptions).map((o) => Number(o.value))] } }); }}>
                {otherChannels.map((ch) => <option key={ch.id} value={ch.id}>{ch.name}</option>)}
              </select>
            </div>
          )}
          {!custom && (
            <div className="xp-field"><label htmlFor="r-nd">If data is missing</label>
              <select id="r-nd" className="xp-select" value={c.noData} onChange={(e) => setC({ noData: e.target.value as XpAlertRule['condition']['noData'] })}><option value="KEEP">Keep the current state</option><option value="ALERT">Alert</option><option value="OK">Treat as fine</option></select></div>
          )}
          <div className="xp-field"><label htmlFor="r-tag">Tag matcher (optional)</label><input id="r-tag" className="xp-input xp-input--mono" value={rule.scope.tag ?? ''} onChange={(e) => setRule({ ...rule, scope: { ...rule.scope, tag: e.target.value || undefined } })} placeholder="environment=production" /></div>
          <div className="xp-field"><label htmlFor="r-group">Group by labels</label><input id="r-group" className="xp-input xp-input--mono" value={rule.grouping.by.join(', ')} onChange={(e) => setRule({ ...rule, grouping: { ...rule.grouping, by: e.target.value.split(',').map((value) => value.trim()).filter(Boolean) } })} /></div>
          <div className="xp-field"><label htmlFor="r-dedupe">Repeat window</label><input id="r-dedupe" className="xp-input" value={rule.grouping.dedupeWindow} onChange={(e) => setRule({ ...rule, grouping: { ...rule.grouping, dedupeWindow: e.target.value } })} /></div>
          {/* No "create a ticket" option: the server refuses it until ticketing is built (RuleCompiler), and XamPulse
              never offers what it cannot do. routing.createTicket stays false. */}
          <div className="xp-field"><label htmlFor="r-runbook">Runbook URL (optional)</label><input id="r-runbook" type="url" className="xp-input" value={rule.routing.runbookUrl ?? ''} onChange={(e) => setRule({ ...rule, routing: { ...rule.routing, runbookUrl: e.target.value || undefined } })} placeholder="https://…" /></div>
        </div>
        <p style={{ marginTop: 8 }}>
          {custom ? (
            fromCondition(c) && <button type="button" className="xp-btn xp-btn--sm xp-btn--ghost" onClick={() => { setSimple(fromCondition(c)); setCustom(false); }}>Back to the simple form</button>
          ) : (
            <button type="button" className="xp-btn xp-btn--sm xp-btn--ghost" onClick={() => setCustom(true)}>Write a custom rule (any metric, filter or log query)</button>
          )}
        </p>
      </details>

      <label style={{ display: 'flex', gap: 8, marginTop: 12 }}><input type="checkbox" checked={rule.enabled} onChange={(e) => setRule({ ...rule, enabled: e.target.checked })} />Rule is enabled</label>
      {errs.length > 0 && <ul className="xp-err" aria-live="polite">{errs.map((e) => <li key={e}>{e}</li>)}</ul>}
      {conflict && (
        <div className="xp-banner xp-banner--warn" role="alert" style={{ marginTop: 12 }}>Someone else changed this rule while you were editing. <button type="button" className="xp-btn" onClick={onReload}>Reload the latest version</button></div>
      )}
      {save.error && !conflict && <div style={{ marginTop: 12 }}><ErrorState error={save.error} compact /></div>}
      <div className="xp-row" style={{ marginTop: 16 }}>
        <button type="button" className="xp-btn xp-btn--primary" disabled={errs.length > 0 || save.isPending || (needChannel && team.isLoading)} onClick={() => save.mutate()}>{save.isPending ? 'Saving' : 'Save rule'}</button>
        <button type="button" className="xp-btn" disabled={errs.length > 0 || dry.isPending || c.type === 'METRIC_ANOMALY' || c.type === 'FORECAST'} onClick={() => dry.mutate(rule)}
          title={c.type === 'METRIC_ANOMALY' || c.type === 'FORECAST' ? 'Anomaly and forecast rules depend on baselines rebuilt over time and cannot be replayed exactly' : undefined}>
          {dry.isPending ? 'Replaying' : 'Backtest on the last 24 hours'}</button>
        <button type="button" className="xp-btn xp-btn--ghost" onClick={onCancel}>Cancel</button>
      </div>
      {dry.error && <p className="xp-err" role="alert">{friendlyError(dry.error)}</p>}
      {dry.data && (
        <div className={stale ? 'xp-backtest--stale' : undefined}>
          {stale && <p className="xp-banner xp-banner--warn" role="status" style={{ marginTop: 12 }}>The rule changed since this backtest. Run it again to see the new result.</p>}
          <BacktestPanel p={dry.data} />
        </div>
      )}
    </Card>
  );
};
