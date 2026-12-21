import React, { useState } from 'react';
import { useAlertRecipients } from '../../../hooks/xampulse/useXamPulseQueries';
import type { XpEmailRecipients, XpRecipientCandidate } from '../../../types/xampulse';
import { Modal, friendlyError } from '../ui/ui';
import { EMAIL_PATTERN } from './watches';

/** Same limit as the server (AlertRecipientService) and an email channel. */
const MAX_EMAILS = 10;

/** " (you, primary)", " (you)", " (primary)" or nothing, after a team member's name. */
const tags = (p: XpRecipientCandidate): string => {
  const t = [p.you ? 'you' : '', p.primary ? 'primary' : ''].filter(Boolean);
  return t.length > 0 ? ` (${t.join(', ')})` : '';
};

interface Props {
  accountId: number;
  title: string;
  /** The alert's own list; null or absent: nobody is chosen yet, so it emails the account's primary user, who starts ticked. */
  initial?: XpEmailRecipients | null;
  saving?: boolean;
  error?: unknown;
  /** null: go back to the default, the account's primary user. */
  onSave: (r: XpEmailRecipients | null) => void;
  onClose: () => void;
}

/**
 * Who one alert emails: tick team members (the primary user and the sub-users who can see this account) and add other
 * addresses. Only the people and addresses here get the alert's email. Until a list is saved, the alert emails the
 * account's primary user, so a new list starts with them ticked.
 */
export const EmailRecipientsDialog: React.FC<Props> = ({ accountId, title, initial, saving, error, onSave, onClose }) => {
  const q = useAlertRecipients(accountId);
  const people = q.data ?? [];
  const hasPrimary = people.some((p) => p.primary);
  // Until someone ticks a box, a new list starts with who gets the alert's email now: the account's primary user.
  const [picked, setPicked] = useState<Set<number> | null>(() => (initial ? new Set(initial.userIds) : null));
  const chosen = picked ?? new Set(people.filter((p) => p.primary).map((p) => p.userId));
  const [emails, setEmails] = useState<string[]>(() => initial?.emails ?? []);
  const [draft, setDraft] = useState('');
  const [draftErr, setDraftErr] = useState<string | null>(null);

  const toggle = (id: number) => {
    const next = new Set(chosen);
    if (next.has(id)) next.delete(id); else next.add(id);
    setPicked(next);
  };
  /** Adds the typed address; returns the list with it, or null when it cannot be added. */
  const addDraft = (): string[] | null => {
    const a = draft.trim();
    if (!a) return emails;
    if (!EMAIL_PATTERN.test(a)) { setDraftErr('Enter a valid email address, like ops@company.com.'); return null; }
    if (emails.some((e) => e.toLowerCase() === a.toLowerCase())) { setDraft(''); setDraftErr(null); return emails; }
    if (emails.length >= MAX_EMAILS) { setDraftErr(`Add at most ${MAX_EMAILS} other addresses.`); return null; }
    const next = [...emails, a];
    setEmails(next);
    setDraft('');
    setDraftErr(null);
    return next;
  };

  // People who can no longer be picked (moved off this account, or deleted) are dropped from the list.
  const known = new Set(people.map((p) => p.userId));
  const userIds = [...chosen].filter((id) => known.has(id));
  const pending = draft.trim() !== '' ? 1 : 0;
  const empty = userIds.length + emails.length + pending === 0;
  const save = () => {
    const list = addDraft();
    if (list === null) return;
    onSave({ userIds, emails: list });
  };

  return (
    <Modal title={title} onClose={onClose}>
      <p className="xp-muted" style={{ margin: '0 0 10px', fontSize: 12.5 }}>
        Only the people and addresses chosen here get this alert's email.
        {!initial && q.isSuccess && (hasPrimary
          ? ' Nobody has been chosen yet, so it goes to the primary user (ticked below).'
          : ' Nobody has been chosen yet, so it goes to the account alert email, if one is set.')}
      </p>
      <fieldset className="xp-rule-servers" style={{ marginTop: 0 }}>
        <legend>Team members</legend>
        {q.isLoading && <p className="xp-muted">Loading team members…</p>}
        {q.error && <p className="xp-err" role="alert">{friendlyError(q.error)}</p>}
        {q.isSuccess && people.length === 0 && <p className="xp-muted">Nobody on your team can see this account yet.</p>}
        <ul>{people.map((p) => (
          <li key={p.userId}>
            <label>
              <input type="checkbox" checked={chosen.has(p.userId)} onChange={() => toggle(p.userId)} />
              <span>{p.name}{tags(p)}</span>
              {p.email !== p.name && <span className="xp-muted">{p.email}</span>}
            </label>
          </li>
        ))}</ul>
      </fieldset>

      <div className="xp-field" style={{ marginTop: 12 }}>
        <label htmlFor="xp-rcpt-add">Other email addresses</label>
        <div className="xp-row" style={{ flexWrap: 'nowrap' }}>
          <input id="xp-rcpt-add" type="email" className="xp-input" style={{ flex: 1 }} placeholder="ops@company.com" value={draft}
            aria-invalid={draftErr !== null}
            onChange={(e) => { setDraft(e.target.value); setDraftErr(null); }}
            onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); addDraft(); } }} />
          <button type="button" className="xp-btn" disabled={!draft.trim()} onClick={() => addDraft()}>Add</button>
        </div>
        {draftErr && <span className="xp-err" role="alert">{draftErr}</span>}
        {emails.length > 0 && (
          <div className="xp-row" style={{ gap: 6, flexWrap: 'wrap' }}>{emails.map((e) => (
            <span key={e} className="xp-chip">{e}
              <button type="button" aria-label={`Remove ${e}`} onClick={() => setEmails(emails.filter((x) => x !== e))}>×</button>
            </span>
          ))}</div>
        )}
      </div>

      {q.isSuccess && empty && <p className="xp-muted" style={{ marginTop: 10 }}>Pick at least one person or add an address.</p>}
      {error != null && <p className="xp-err" role="alert" style={{ marginTop: 10 }}>{friendlyError(error)}</p>}
      <div className="xp-row" style={{ marginTop: 16 }}>
        <button type="button" className="xp-btn xp-btn--primary" disabled={!q.isSuccess || empty || saving} onClick={save}>{saving ? 'Saving' : 'Save recipients'}</button>
        <button type="button" className="xp-btn" onClick={onClose}>Cancel</button>
        {initial && <button type="button" className="xp-btn xp-btn--ghost" disabled={saving} onClick={() => onSave(null)}>{hasPrimary ? 'Go back to the default (primary user)' : 'Go back to the account alert email'}</button>}
      </div>
    </Modal>
  );
};

export default EmailRecipientsDialog;
