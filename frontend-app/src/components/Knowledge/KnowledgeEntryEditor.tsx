import React, { useState } from 'react';
import { actionError } from '../../pages/sre/sreApi';
import { formatTime, Pill } from '../../pages/sre/SreBits';
import {
  approveKnowledgeEntry, KNOWLEDGE_LIMITS, KnowledgeEdit, KnowledgeEntry, rejectKnowledgeEntry, saveKnowledgeEntry,
} from './knowledgeApi';
import { statusLabel } from './knowledgeModel';
import { knowledgeClasses } from './knowledgeStyles';
const CAN_APPROVE = new Set(['DRAFT', 'FAILED', 'SKIPPED', 'REJECTED']);
const CAN_REJECT = new Set(['DRAFT', 'FAILED', 'SKIPPED', 'APPROVED']);
const statusTone = (status: string, dark: boolean): string => {
  if (status === 'APPROVED') return dark ? 'text-green-300 border-green-800' : 'text-green-700 border-green-200';
  if (status === 'DRAFT' || status === 'PENDING') return dark ? 'text-blue-300 border-blue-800' : 'text-blue-700 border-blue-200';
  if (status === 'FAILED') return dark ? 'text-red-300 border-red-800' : 'text-red-700 border-red-200';
  return dark ? 'text-[rgba(255,255,255,0.7)] border-[rgba(255,255,255,0.2)]' : 'text-[rgba(0,0,0,0.6)] border-[rgba(0,0,0,0.15)]';
};
type Mode = 'view' | 'edit' | 'reject';
/**
 * One entry's cause and fix. A reviewer (canReview) may edit, approve or reject it; everyone else reads it.
 * While XamAI drafts it nothing can change; when drafting failed or was skipped a reviewer writes it by hand.
 */
export const KnowledgeEntryEditor: React.FC<{
  entry: KnowledgeEntry;
  dark: boolean;
  onChange?: (entry: KnowledgeEntry) => void;
}> = ({ entry, dark, onChange }) => {
  const { ink, muted, error: errorText, field, card } = knowledgeClasses(dark);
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
  const button = `px-3 py-1.5 rounded-lg border text-[13px] ${card} ${ink} disabled:opacity-50`;
  const counter = (value: string, max: number) => (
    <span className={`text-[11px] tabular-nums ${value.length > max ? errorText : muted}`}>{value.length}/{max}</span>
  );
  const area = (key: keyof KnowledgeEdit, label: string, rows: number) => (
    <label className="block">
      <span className="flex items-center justify-between">
        <span className={`text-[12px] ${muted}`}>{label}</span>
        {counter(draft[key], KNOWLEDGE_LIMITS[key])}
      </span>
      <textarea
        aria-label={label}
        rows={rows}
        value={draft[key]}
        onChange={(ev) => setDraft((d) => ({ ...d, [key]: ev.target.value }))}
        className={`mt-1 w-full rounded-lg border px-2 py-1.5 text-[13px] ${field}`}
      />
    </label>
  );
  const reviewed = status === 'APPROVED' || status === 'REJECTED';
  const meta = reviewed && entry.reviewedBy
    ? `${status === 'APPROVED' ? 'Approved' : 'Rejected'} by ${entry.reviewedBy}${entry.reviewedAt ? ` · ${formatTime(entry.reviewedAt)}` : ''}`
    : entry.draftedAt ? `Drafted by ${entry.draftedBy || 'XamAI'} · ${formatTime(entry.draftedAt)}` : '';
  return (
    <div data-testid="knowledge-entry" className="space-y-2">
      <div className="flex flex-wrap items-center gap-2">
        <Pill className={statusTone(status, dark)}>{statusLabel(status)}</Pill>
        {entry.edited && <span className={`text-[12px] ${muted}`}>Edited by a person</span>}
        {meta && <span className={`text-[12px] ${muted}`}>{meta}</span>}
      </div>
      {pending && <p className={`text-[13px] ${muted}`}>XamAI is drafting…</p>}
      {notDrafted && entry.error && <p className={`text-[13px] ${muted}`}>{entry.error}</p>}
      {status === 'REJECTED' && entry.reviewNote && <p className={`text-[13px] ${muted}`}>Note: {entry.reviewNote}</p>}
      {mode !== 'edit' && !pending && (entry.cause || entry.fix) && (
        <div className="space-y-2">
          {entry.title && <div className={`text-[14px] font-medium ${ink}`}>{entry.title}</div>}
          {entry.cause && (
            <div>
              <div className={`text-[12px] ${muted}`}>Cause</div>
              <p className={`text-[13px] whitespace-pre-wrap ${ink}`}>{entry.cause}</p>
            </div>
          )}
          {entry.fix && (
            <div>
              <div className={`text-[12px] ${muted}`}>Fix</div>
              <p className={`text-[13px] whitespace-pre-wrap ${ink}`}>{entry.fix}</p>
            </div>
          )}
        </div>
      )}
      {mode === 'edit' && (
        <div className="space-y-2">
          {area('title', 'Title', 1)}
          {area('cause', 'Cause', 3)}
          {area('fix', 'Fix', 5)}
        </div>
      )}
      {mode === 'reject' && (
        <label className="block">
          <span className="flex items-center justify-between">
            <span className={`text-[12px] ${muted}`}>Why reject it (optional)</span>
            {counter(note, KNOWLEDGE_LIMITS.note)}
          </span>
          <textarea
            aria-label="Rejection note"
            rows={2}
            value={note}
            onChange={(ev) => setNote(ev.target.value)}
            className={`mt-1 w-full rounded-lg border px-2 py-1.5 text-[13px] ${field}`}
          />
        </label>
      )}
      {error && <p role="alert" className={`text-[13px] ${errorText}`}>{error}</p>}
      {entry.canReview && !pending && (
        <div className="flex flex-wrap gap-2">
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
