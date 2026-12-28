import React, { useState } from 'react';
import { useMutation, type UseQueryResult } from '@tanstack/react-query';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xampulseAlertsApi } from '../../../api/xampulseAlertsApi';
import type { XpApiError } from '../../../api/xampulseErrors';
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
      {draft != null && !valid && <span className="xp-err xp-t-sm" role="alert">{a.min}–{a.max} {a.unit}</span>}
    </span>
  );
};

/**
 * One card of built-in alerts from q: each account's settings (on or off, threshold, email and its recipients) with
 * Reset, refetching q after every change. intro: the paragraph above the table; tag: shown after an alert's title.
 */
export const BuiltInAlertsCard: React.FC<{
  q: UseQueryResult<XpPredefinedAlert[], XpApiError>; title: string; id: string; hint: string; intro?: React.ReactNode; emailTo?: string;
  tag?: (a: XpPredefinedAlert) => React.ReactNode;
}> = ({ q, title, id, hint, intro, emailTo, tag }) => {
  const ctx = useViewContext();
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
    <Card title={title} id={id} actions={<span className="xp-hint">{hint}</span>}>
      {intro != null && <p className="xp-muted xp-t-sm" style={{ margin: '0 0 10px' }}>{intro}</p>}
      {(update.error || reset.error) && <p className="xp-err" role="alert">{friendlyError((update.error ?? reset.error)!)}</p>}
      <QueryBoundary query={q} skeleton={<SkeletonBlock height={160} label={`Loading ${title.toLowerCase()}`} />}>
        {(list) => (
          <div className="xp-table-wrap"><table className="xp-table xp-table--rules">
            <caption className="xp-sr">{title}, with this account's settings</caption>
            {/* Same widths in every built-in alerts table, so the stacked Built-in and App-down columns line up. */}
            <colgroup><col />{multi && <col className="xp-col-account" />}<col className="xp-col-sev" /><col className="xp-col-threshold" />
              <col className="xp-col-switch" /><col className="xp-col-email" /><col className="xp-col-actions" /></colgroup>
            <thead><tr><th scope="col">Alert</th>{multi && <th scope="col">Account</th>}<th scope="col">Severity</th><th scope="col">Threshold</th>
              <th scope="col">Enabled</th><th scope="col">Email</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
            <tbody>{list.map((a) => (
              <tr key={keyOf(a)}>
                <td>
                  <span className="xp-cell-name">{a.title}</span>{tag?.(a)}{a.customized && <> <TonePill tone="info">changed</TonePill></>}
                  <span className="xp-cell-clamp xp-t-sm xp-muted" title={a.description}>{a.description}</span>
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
