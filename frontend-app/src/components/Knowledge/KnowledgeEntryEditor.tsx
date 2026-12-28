import React, { useState } from 'react';
import { actionError } from '../../pages/sre/sreApi';
import { formatTime } from '../../pages/sre/SreBits';
import { TonePill } from '../XamPulse/ui/ui';
import {
  approveKnowledgeEntry, KNOWLEDGE_LIMITS, KnowledgeEdit, KnowledgeEntry, rejectKnowledgeEntry, saveKnowledgeEntry,
} from './knowledgeApi';
import { statusLabel } from './knowledgeModel';
import { knowledgeTone } from './knowledgeStyles';
const CAN_APPROVE = new Set(['DRAFT', 'FAILED', 'SKIPPED', 'REJECTED']);
const CAN_REJECT = new Set(['DRAFT', 'FAILED', 'SKIPPED', 'APPROVED']);
type Mode = 'view' | 'edit' | 'reject';
/**
 * One entry's cause and fix. A reviewer (canReview) may edit, approve or reject it; everyone else reads it.
 * While XamAI drafts it nothing can change; when drafting failed or was skipped a reviewer writes it by hand.
 * Styled with the XamPulse tokens, so it sits inside an .xp-root.
 */
export const KnowledgeEntryEditor: React.FC<{
  entry: KnowledgeEntry;
  onChange?: (entry: KnowledgeEntry) => void;
}> = ({ entry, onChange }) => {
  const [mode, setMode] = useState<Mode>('view');
  const [draft, setDraft] = useState<Required<KnowledgeEdit>>({ title: '', cause: '', fix: '' });
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const status = entry.status;
  const pending = status === 'PENDING';
  const notDrafted = status === 'FAILED' || status === 'SKIPPED';
  const startEdit = () => {
    setDraft({ title: entry.title ?? entry.sourceTitle ?? '', cause: entry.cause ?? '', fix: entry.fix ?? '' });
    setError(null);
    setMode('edit');
  };
  const run = async (call: () => Promise<KnowledgeEntry>, fallback: string) => {
    setBusy(true);
    setError(null);
    try {
      const updated = await call();
      setMode('view');
      setNote('');
      if (updated && typeof updated === 'object') onChange?.(updated);
    } catch (e) {
      setError(actionError(e, fallback));
    } finally {
      setBusy(false);
    }
  };
  const button = 'xp-btn xp-btn--sm';
  const counter = (value: string, max: number) => (
    <span className={`xp-t-xs tabular-nums ${value.length > max ? 'xp-crit-text' : 'xp-muted'}`}>{value.length}/{max}</span>
  );
  const area = (key: keyof KnowledgeEdit, label: string, rows: number) => (
    <label className="xp-field">
      <span className="flex items-center justify-between gap-2">
        <span className="xp-t-sm font-medium">{label}</span>
        {counter(draft[key], KNOWLEDGE_LIMITS[key])}
      </span>
      <textarea
        aria-label={label}
        rows={rows}
        value={draft[key]}
        onChange={(ev) => setDraft((d) => ({ ...d, [key]: ev.target.value }))}
        className="xp-textarea w-full"
      />
    </label>
  );
  const reviewed = status === 'APPROVED' || status === 'REJECTED';
  const meta = reviewed && entry.reviewedBy
    ? `${status === 'APPROVED' ? 'Approved' : 'Rejected'} by ${entry.reviewedBy}${entry.reviewedAt ? ` · ${formatTime(entry.reviewedAt)}` : ''}`
    : entry.draftedAt ? `Drafted by ${entry.draftedBy || 'XamAI'} · ${formatTime(entry.draftedAt)}` : '';
  return (
    <div data-testid="knowledge-entry" className="flex flex-col gap-3 min-w-0">
      <div className="xp-row">
        <TonePill tone={knowledgeTone(status)}>{statusLabel(status)}</TonePill>
        {entry.edited && <span className="xp-t-sm xp-muted">Edited by a person</span>}
        {meta && <span className="xp-t-sm xp-muted">{meta}</span>}
      </div>
      {pending && <p className="xp-muted">XamAI is drafting…</p>}
      {notDrafted && entry.error && <p className="xp-muted break-words">{entry.error}</p>}
      {status === 'REJECTED' && entry.reviewNote && <p className="xp-muted break-words">Note: {entry.reviewNote}</p>}
      {mode !== 'edit' && !pending && (entry.cause || entry.fix) && (
        <div className="flex flex-col gap-2 min-w-0">
          {entry.title && <div className="xp-t-lg font-medium break-words">{entry.title}</div>}
          {entry.cause && (
            <div>
              <div className="xp-t-sm xp-muted">Cause</div>
              <p className="whitespace-pre-wrap break-words">{entry.cause}</p>
            </div>
          )}
          {entry.fix && (
            <div>
              <div className="xp-t-sm xp-muted">Fix</div>
              <p className="whitespace-pre-wrap break-words">{entry.fix}</p>
            </div>
          )}
        </div>
      )}
      {mode === 'edit' && (
        <div className="flex flex-col gap-3">
          {area('title', 'Title', 1)}
          {area('cause', 'Cause', 3)}
          {area('fix', 'Fix', 5)}
        </div>
      )}
      {mode === 'reject' && (
        <label className="xp-field">
          <span className="flex items-center justify-between gap-2">
            <span className="xp-t-sm font-medium">Why reject it (optional)</span>
            {counter(note, KNOWLEDGE_LIMITS.note)}
          </span>
          <textarea
            aria-label="Rejection note"
            rows={2}
            value={note}
            onChange={(ev) => setNote(ev.target.value)}
            className="xp-textarea w-full"
          />
        </label>
      )}
      {error && <p role="alert" className="xp-crit-text">{error}</p>}
      {entry.canReview && !pending && (
        <div className="xp-row">
          {mode === 'view' && (
            <>
              <button type="button" className={button} disabled={busy} onClick={startEdit}>
                {notDrafted ? 'Write cause and fix' : 'Edit'}
              </button>
              {CAN_APPROVE.has(status) && !notDrafted && (
                <button type="button" className={button} disabled={busy}
                  onClick={() => void run(() => approveKnowledgeEntry(entry.id), 'Could not approve the entry')}>
                  Approve
                </button>
              )}
              {CAN_REJECT.has(status) && (
                <button type="button" className={button} disabled={busy} onClick={() => { setError(null); setMode('reject'); }}>
                  Reject
                </button>
              )}
            </>
          )}
          {mode === 'edit' && (
            <>
              <button type="button" className={button} disabled={busy}
                onClick={() => void run(() => saveKnowledgeEntry(entry.id, draft), 'Could not save the entry')}>
                Save
              </button>
              {CAN_APPROVE.has(status) && (
                <button type="button" className={button} disabled={busy}
                  onClick={() => void run(() => approveKnowledgeEntry(entry.id, draft), 'Could not approve the entry')}>
                  Save and approve
                </button>
              )}
              <button type="button" className={button} disabled={busy} onClick={() => setMode('view')}>Cancel</button>
            </>
          )}
          {mode === 'reject' && (
            <>
              <button type="button" className={button} disabled={busy}
                onClick={() => void run(() => rejectKnowledgeEntry(entry.id, note.trim() || undefined), 'Could not reject the entry')}>
                Confirm reject
              </button>
              <button type="button" className={button} disabled={busy} onClick={() => setMode('view')}>Cancel</button>
            </>
          )}
        </div>
      )}
    </div>
  );
};
export default KnowledgeEntryEditor;
