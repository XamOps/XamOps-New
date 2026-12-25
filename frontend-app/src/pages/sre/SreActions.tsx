import React, { useState } from 'react';
import { actionError, hostLabel, incidentAction, SreIncident, SreIncidentVerb } from './sreApi';

/** Snooze lengths offered; the server allows up to 7 days. */
export const SNOOZE_OPTIONS: { hours: number; label: string }[] = [
  { hours: 1, label: '1 hour' },
  { hours: 4, label: '4 hours' },
  { hours: 24, label: '24 hours' },
];

/** Resolve closes the incident for everyone, so it is confirmed first. */
export const confirmResolve = (incident: Pick<SreIncident, 'title'>): boolean =>
  window.confirm(`Resolve "${incident.title}"? It closes the incident for everyone watching it.`);

/** The incident's hosts, name first with the instance id in grey. */
export const HostList: React.FC<{ ids?: string[]; names?: Record<string, string>; muted: string; className?: string }> = ({ ids, names, muted, className }) => {
  if (!ids || ids.length === 0) return null;
  return (
    <div className={className}>
      {ids.map((id, i) => {
        const h = hostLabel(id, names);
        return (
          <span key={id}>
            {i > 0 && ', '}
            <span>{h.name}</span>
            {h.id && <span className={`text-[12px] ${muted}`}> {h.id}</span>}
          </span>
        );
      })}
    </div>
  );
};

/**
 * Acknowledge, unacknowledge, snooze, resolve and comment on one incident, through XamPulse's incident actions.
 * The server checks access and which actions the incident's state allows; its message is shown when it refuses.
 */
export const IncidentActions: React.FC<{ incident: SreIncident; dark: boolean; onChanged: () => Promise<void> | void }> = ({ incident, dark, onChanged }) => {
  const [pending, setPending] = useState<SreIncidentVerb | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [hours, setHours] = useState(SNOOZE_OPTIONS[0].hours);
  const [comment, setComment] = useState('');
  const resolved = incident.state === 'RESOLVED';
  const btn = `px-3 py-1.5 rounded-lg border text-[13px] whitespace-nowrap disabled:opacity-50 ${dark
    ? 'bg-[#0b1220] border-[rgba(255,255,255,0.1)] text-[rgba(255,255,255,0.9)]'
    : 'bg-white border-[rgba(0,0,0,0.12)] text-[rgba(0,0,0,0.88)]'}`;
  const field = `rounded-lg border text-[13px] px-2 py-1.5 ${dark
    ? 'bg-[#0b1220] border-[rgba(255,255,255,0.1)] text-[rgba(255,255,255,0.9)]'
    : 'bg-white border-[rgba(0,0,0,0.12)] text-[rgba(0,0,0,0.88)]'}`;

  const run = async (verb: SreIncidentVerb, body: { comment?: string; snoozeUntil?: string } = {}) => {
    setPending(verb);
    setError(null);
    try {
      await incidentAction(incident.id, verb, body);
      if (verb === 'comment') setComment('');
      await onChanged();
    } catch (e) {
      setError(actionError(e, 'The action did not go through'));
    } finally {
      setPending(null);
    }
  };

  const busy = pending !== null;
  return (
    <section aria-label="Incident actions" className="space-y-2">
      <div className="flex flex-wrap items-center gap-2">
        {(incident.state === 'OPEN' || incident.state === 'SNOOZED') && (
          <button type="button" className={btn} disabled={busy} onClick={() => void run('ack')}>Acknowledge</button>
        )}
        {incident.state === 'ACKED' && (
          <button type="button" className={btn} disabled={busy} onClick={() => void run('unack')}>Unacknowledge</button>
        )}
        {!resolved && (
          <>
            <label className="sr-only" htmlFor={`sre-snooze-${incident.id}`}>Snooze for</label>
            <select id={`sre-snooze-${incident.id}`} className={field} value={hours} disabled={busy}
              onChange={(e) => setHours(Number(e.target.value))}>
              {SNOOZE_OPTIONS.map((o) => <option key={o.hours} value={o.hours}>{o.label}</option>)}
            </select>
            <button type="button" className={btn} disabled={busy}
              onClick={() => void run('snooze', { snoozeUntil: new Date(Date.now() + hours * 3_600_000).toISOString() })}>
              Snooze
            </button>
            <button type="button" className={btn} disabled={busy}
              onClick={() => { if (confirmResolve(incident)) void run('resolve'); }}>
              Resolve
            </button>
          </>
        )}
      </div>
      <div className="flex items-start gap-2">
        <label className="sr-only" htmlFor={`sre-comment-${incident.id}`}>Comment</label>
        <textarea id={`sre-comment-${incident.id}`} className={`${field} flex-1`} rows={2} maxLength={2000}
          placeholder="Add a comment to the timeline" value={comment} onChange={(e) => setComment(e.target.value)} />
        <button type="button" className={btn} disabled={busy || !comment.trim()} onClick={() => void run('comment', { comment: comment.trim() })}>
          Comment
        </button>
      </div>
      {error && <p role="alert" className={`text-[13px] ${dark ? 'text-red-300' : 'text-red-700'}`}>{error}</p>}
    </section>
  );
};
