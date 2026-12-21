import React, { useState } from 'react';
import { useMutation } from '@tanstack/react-query';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { usePredefinedAlerts } from '../../../hooks/xampulse/useXamPulseQueries';
import { xampulseAlertsApi } from '../../../api/xampulseAlertsApi';
import { QueryBoundary } from '../ui/QueryBoundary';
import { Card, SkeletonBlock, TonePill, friendlyError } from '../ui/ui';
import type { XpPredefinedAlert, XpPredefinedAlertUpdate } from '../../../types/xampulse';
import { EmailRecipientsDialog } from './EmailRecipientsDialog';
import { recipientCount, recipientSummary } from './watches';

const tone = (severity: string) => (severity === 'CRITICAL' || severity === 'HIGH' ? 'crit' : severity === 'MEDIUM' ? 'warn' : 'info');
const keyOf = (a: XpPredefinedAlert) => `${a.accountId}:${a.key}`;

/** A threshold typed in: saved on Enter or with its button, only when it is a number within the alert's range. */
const ThresholdInput: React.FC<{ a: XpPredefinedAlert; saving: boolean; onSave: (v: number) => void }> = ({ a, saving, onSave }) => {
  const [draft, setDraft] = useState<string | null>(null);
  if (a.threshold == null) return <span className="xp-muted">—</span>;
  const shown = draft ?? String(a.threshold);
  const v = Number(shown);
  const valid = shown.trim() !== '' && Number.isFinite(v) && a.min != null && a.max != null && v >= a.min && v <= a.max;
  const changed = draft != null && valid && v !== a.threshold;
  const save = () => { if (changed) { onSave(v); setDraft(null); } };
  return (
    <span className="xp-row" style={{ gap: 6, flexWrap: 'nowrap' }}>
      <input type="number" className="xp-input" style={{ width: 72 }} min={a.min ?? undefined} max={a.max ?? undefined} step={a.defaultThreshold != null && !Number.isInteger(a.defaultThreshold) ? 0.1 : 1} value={shown}
        aria-label={`${a.title} threshold in ${a.unit}`} aria-invalid={!valid}
        onChange={(e) => setDraft(e.target.value)} onKeyDown={(e) => { if (e.key === 'Enter') save(); if (e.key === 'Escape') setDraft(null); }} />
      <span className="xp-muted">{a.unit}</span>
      {changed && <button type="button" className="xp-btn xp-btn--sm xp-btn--primary" disabled={saving} onClick={save}>Save</button>}
      {draft != null && !valid && <span className="xp-err" role="alert" style={{ fontSize: 12 }}>{a.min}–{a.max} {a.unit}</span>}
    </span>
  );
};

/**
 * The built-in alerts every connected account runs (high CPU, memory, disk, a host or container going down...), with
 * each account's own settings: on or off, the threshold where the alert has one, and email on or off. Reset puts an
 * alert back to its defaults. Emails go to the account's primary user unless recipients are chosen for an alert, as
 * for the rules below.
 *
 * emailTo: who that is, for a sentence (defaultRecipients): the primary user, else the account's alert email.
 */
export const PredefinedAlerts: React.FC<{ emailTo?: string }> = ({ emailTo }) => {
  const ctx = useViewContext();
  const q = usePredefinedAlerts(ctx.effectiveAccountIds);
  const multi = ctx.effectiveAccountIds.length > 1;
  const update = useMutation({
    mutationFn: ({ a, change }: { a: XpPredefinedAlert; change: XpPredefinedAlertUpdate }) => xampulseAlertsApi.updatePredefined(a.accountId, a.key, change),
    onSuccess: () => { void q.refetch(); },
  });
  const reset = useMutation({
    mutationFn: (a: XpPredefinedAlert) => xampulseAlertsApi.resetPredefined(a.accountId, a.key),
    onSuccess: () => { void q.refetch(); },
  });
  const busy = update.isPending || reset.isPending;
  // The alert whose recipients are being chosen in the pop-up.
  const [picking, setPicking] = useState<XpPredefinedAlert | null>(null);
  const saveRecipients = useMutation({
    mutationFn: ({ a, change }: { a: XpPredefinedAlert; change: XpPredefinedAlertUpdate }) => xampulseAlertsApi.updatePredefined(a.accountId, a.key, change),
    onSuccess: () => { setPicking(null); void q.refetch(); },
  });
  const sentTo = (a: XpPredefinedAlert) => (a.emailRecipients && recipientCount(a.emailRecipients) > 0
    ? `the ${recipientSummary(a.emailRecipients)} chosen for this alert` : emailTo ?? 'the alert email');
  return (
    <Card title="Built-in alerts" id="xp-predefined" actions={<span className="xp-hint">Run on every connected server automatically</span>}>
      <p className="xp-muted" style={{ margin: '0 0 10px', fontSize: 12.5 }}>
        Change a threshold, switch an alert off, or turn its email off for this account. <em>Reset</em> puts it back to the default.
        {' '}{emailTo ? <>Emails go to <strong>{emailTo}</strong>, unless you choose recipients for an alert.</> : 'No alert email is set yet: choose recipients for an alert, or turn on email for any rule below to set one.'}
      </p>
      {(update.error || reset.error) && <p className="xp-err" role="alert">{friendlyError((update.error ?? reset.error)!)}</p>}
      <QueryBoundary query={q} skeleton={<SkeletonBlock height={160} label="Loading built-in alerts" />}>
        {(list) => (
          <div className="xp-table-wrap"><table className="xp-table">
            <caption className="xp-sr">Built-in alerts, with this account's settings</caption>
            <thead><tr><th scope="col">Alert</th>{multi && <th scope="col">Account</th>}<th scope="col">Severity</th><th scope="col">Threshold</th>
              <th scope="col">Enabled</th><th scope="col">Email</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
            <tbody>{list.map((a) => (
              <tr key={keyOf(a)}>
                <td style={{ whiteSpace: 'normal', maxWidth: 460 }}>
                  <span className="xp-cell-name">{a.title}</span>{a.customized && <> <TonePill tone="info">changed</TonePill></>}
                  <span className="xp-cell-sub xp-cell-sub--wrap">{a.description}</span>
                </td>
                {multi && <td className="xp-muted">{a.accountId}</td>}
                <td><TonePill tone={tone(a.severity)}>{a.severity}</TonePill></td>
                <td><ThresholdInput key={`${keyOf(a)}:${a.threshold}`} a={a} saving={busy} onSave={(v) => update.mutate({ a, change: { threshold: v } })} /></td>
                <td><button type="button" role="switch" aria-checked={a.enabled} aria-label={`${a.title} on`} className="xp-switch" disabled={busy}
                  onClick={() => update.mutate({ a, change: { enabled: !a.enabled } })}><span className="xp-sr">{a.enabled ? 'On' : 'Off'}</span></button></td>
                <td><span className="xp-row" style={{ gap: 8, flexWrap: 'nowrap' }}>
                  <button type="button" role="switch" aria-checked={a.email} aria-label={`Email for ${a.title}`} className="xp-switch" disabled={busy || !a.enabled}
                    title={a.email ? `Emails go to ${sentTo(a)}` : 'Send an email when this alert opens an incident'}
                    onClick={() => update.mutate({ a, change: { email: !a.email } })}><span className="xp-sr">{a.email ? 'On' : 'Off'}</span></button>
                  <button type="button" className="xp-btn xp-btn--sm" aria-label={`Email recipients for ${a.title}`} disabled={busy || !a.enabled || !a.email}
                    title={a.email ? `Emails go to ${sentTo(a)}. Choose who gets them.` : 'Turn email on to choose who gets it'}
                    onClick={() => { saveRecipients.reset(); setPicking(a); }}>
                    {a.emailRecipients && recipientCount(a.emailRecipients) > 0 ? `Recipients (${recipientCount(a.emailRecipients)})` : 'Recipients'}
                  </button>
                </span></td>
                <td>{a.customized && <button type="button" className="xp-btn xp-btn--sm" disabled={busy} onClick={() => reset.mutate(a)}>Reset</button>}</td>
              </tr>
            ))}</tbody>
          </table></div>
        )}
      </QueryBoundary>
      {/* Saving nobody (the "Go back to the default" button) puts the alert back on the account's primary user. */}
      {picking && (
        <EmailRecipientsDialog accountId={picking.accountId} title={`Who gets the email for "${picking.title}"`} initial={picking.emailRecipients}
          saving={saveRecipients.isPending} error={saveRecipients.error}
          onSave={(r) => saveRecipients.mutate({ a: picking, change: { emailRecipients: r ?? { userIds: [], emails: [] } } })}
          onClose={() => setPicking(null)} />
      )}
    </Card>
  );
};

export default PredefinedAlerts;
