import React, { useEffect, useMemo, useState } from 'react';
import { MessageSquareText, Search, X } from 'lucide-react';
import { DSL_FIELDS, parseFilter } from '../../../utils/xampulse/filterDsl';
import { presetFor, translate } from '../../../utils/xampulse/plainEnglish';
import { apiFetchJson } from '../../../utils/apiClient';
import type { RangePreset } from '../../../utils/xampulse/format';

const RECENT_KEY = 'xp:recent-queries:v1';
const RECENT_MAX = 8;

export function readRecent(): string[] {
  try {
    const v: unknown = JSON.parse(window.localStorage.getItem(RECENT_KEY) ?? '[]');
    return Array.isArray(v) ? v.filter((x): x is string => typeof x === 'string').slice(0, RECENT_MAX) : [];
  } catch {
    return [];
  }
}
export function pushRecent(q: string): void {
  const t = q.trim();
  if (!t) return;
  try {
    window.localStorage.setItem(RECENT_KEY, JSON.stringify([t, ...readRecent().filter((x) => x !== t)].slice(0, RECENT_MAX)));
  } catch {
    /* storage unavailable */
  }
}

/** Splits a query into removable chips, keeping quoted phrases and field:(a OR b) lists whole. */
export function splitTokens(query: string): string[] {
  return query.match(/-?[\w.]+:(?:"[^"]*"|\([^)]*\)|\S+)|"[^"]*"|\S+/g) ?? [];
}

export const FilterChips: React.FC<{ query: string; onChange: (q: string) => void }> = ({ query, onChange }) => {
  const tokens = splitTokens(query);
  if (tokens.length === 0) return null;
  return (
    <div className="xp-row" aria-label="Active filters" role="group">
      {tokens.map((t, i) => (
        <span key={`${t}-${i}`} className="xp-chip">{t}<button type="button" aria-label={`Remove filter ${t}`} onClick={() => onChange(tokens.filter((_, j) => j !== i).join(' '))}><X size={11} strokeWidth={1.75} /></button></span>
      ))}
      <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={() => onChange('')}>Clear all</button>
    </div>
  );
};

/**
 * Query input with live DSL validation, field helpers and recent queries. `/` focuses it from anywhere. In plain-English
 * mode the words are turned into a query in the browser (nothing is sent anywhere until Search) and shown before it
 * runs; a time range in the words ("last 2 hours") sets the page's range through {@code onRange}.
 */
export const QueryBar: React.FC<{
  value: string; onSubmit: (q: string) => void; serverError?: string | null; onRange?: (r: RangePreset) => void;
  /** Shown at the start of the Fields row, before the field helpers (the Logs page's "Add filter"). */
  lead?: React.ReactNode;
  /**
   * XamPulse account ids in view. When set, Plain English mode also offers "Ask XamAI", which sends the words to
   * XamAI to write the query (the browser-only reading stays the default).
   */
  xamaiAccountIds?: number[];
}> = ({ value, onSubmit, serverError, onRange, lead, xamaiAccountIds }) => {
  const [draft, setDraft] = useState(value);
  const [english, setEnglish] = useState(false);
  const [words, setWords] = useState('');
  const [recent, setRecent] = useState<string[]>([]);
  const [asking, setAsking] = useState(false);
  const [xamai, setXamai] = useState<{ explanation?: string; error?: string } | null>(null);
  useEffect(() => { setDraft(value); }, [value]);
  useEffect(() => { setRecent(readRecent()); }, [value]);
  const t = useMemo(() => (english ? translate(words) : null), [english, words]);
  const query = english ? t?.query ?? '' : draft;
  const parsed = useMemo(() => parseFilter(query), [query]);
  const error = !parsed.ok ? parsed.error : serverError ?? null;
  const activeCount = value.trim() ? splitTokens(value).length : 0;
  // Always in query mode: with no filters yet, how to write more than one; with filters, how to add one without losing them.
  const showTip = !english;
  const describedBy = [error ? 'xp-query-err' : '', showTip ? 'xp-query-tip' : ''].filter(Boolean).join(' ') || undefined;
  const askXamAi = async () => {
    if (!xamaiAccountIds || xamaiAccountIds.length === 0 || !words.trim() || asking) return;
    setAsking(true);
    setXamai(null);
    try {
      const r = await apiFetchJson<{ query: string; minutes: number; explanation: string }>('/api/xamai/logs/translate', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ text: words.trim(), accountIds: xamaiAccountIds }),
      });
      // The query is shown and run like any typed query; the server validates it again.
      pushRecent(r.query);
      if (onRange) onRange(presetFor(r.minutes * 60_000));
      setDraft(r.query);
      setEnglish(false);
      onSubmit(r.query);
      setXamai({ explanation: r.explanation });
    } catch (e) {
      // apiClient errors read "HTTP 422: {json}"; show the server's own message.
      const raw = e instanceof Error ? e.message : '';
      const m = /"error"\s*:\s*"([^"]+)"/.exec(raw);
      setXamai({ error: m ? m[1] : 'XamAI could not write a query. Try again.' });
    } finally {
      setAsking(false);
    }
  };
  const submit = () => {
    if (!parsed.ok) return;
    pushRecent(query);
    if (english && t?.range && onRange) onRange(t.range);
    onSubmit(query.trim());
    if (english) { setDraft(query); }
  };
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
      <form className="xp-row" role="search" style={{ position: 'relative', flexWrap: 'nowrap' }} onSubmit={(e) => { e.preventDefault(); submit(); }}>
        <label className="xp-sr" htmlFor="xp-query">{english ? 'Describe the logs you want' : 'Log query'}</label>
        <Search size={15} strokeWidth={1.5} aria-hidden="true" style={{ position: 'absolute', left: 14, color: 'var(--xp-muted)', pointerEvents: 'none' }} />
        {english ? (
          <input id="xp-query" data-xp-query="" className="xp-input" style={{ flex: 1, minWidth: 260, height: 38, paddingLeft: 36, borderRadius: 999, background: 'var(--xp-surface)' }} value={words} onChange={(e) => setWords(e.target.value)}
            placeholder="e.g. errors from api in the last hour containing connection reset" aria-describedby="xp-query-reads" autoComplete="off" />
        ) : (
          <input id="xp-query" data-xp-query="" className="xp-input xp-input--mono" style={{ flex: 1, minWidth: 260, height: 38, paddingLeft: 36, borderRadius: 999, background: 'var(--xp-surface)' }} value={draft} onChange={(e) => setDraft(e.target.value)}
            placeholder={activeCount > 0
              ? 'Search will replace your current filters. To add one, type after them with a space.'
              : 'Search logs, e.g. service:nginx severity:>=warn "connection reset"'}
            aria-invalid={error ? true : undefined} aria-describedby={describedBy} spellCheck={false} autoComplete="off" />
        )}
        <button type="button" className={`xp-btn${english ? ' xp-btn--primary' : ''}`} style={{ height: 38, gap: 6 }} aria-pressed={english}
          onClick={() => { if (!english) setWords(''); setEnglish((x) => !x); }} title="Describe the logs in plain English; the query is built in your browser">
          <MessageSquareText size={14} aria-hidden="true" /> Plain English
        </button>
        {english && xamaiAccountIds && xamaiAccountIds.length > 0 && (
          <button type="button" className="xp-btn" style={{ height: 38, gap: 6 }} disabled={asking || !words.trim()} onClick={() => void askXamAi()}
            title="Send these words to XamAI to write the query. The query is shown before results and can be edited.">
            {asking ? 'Asking…' : 'Ask XamAI'}
          </button>
        )}
        <button type="submit" className="xp-btn xp-btn--primary" style={{ height: 38, padding: '0 20px' }} disabled={!parsed.ok || (english && !query)}>Search</button>
      </form>
      {english && (
        <div id="xp-query-reads" className="xp-muted" style={{ fontSize: 12, paddingLeft: 6 }} aria-live="polite">
          {query
            ? <>Will search: <code className="xp-mono" style={{ color: 'var(--xp-text)' }}>{query}</code>{t?.range ? ` \u00b7 last ${t.range}` : ''} <span>(read as: {t?.understood.join(', ')})</span>
              {' '}<button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={() => { setDraft(query); setEnglish(false); }}>Edit as query</button></>
            : 'Describe what you are looking for: a severity (errors, warnings), a service ("from api"), an instance id, words or a "quoted phrase", and a time ("last 2 hours").'}
        </div>
      )}
      {xamai?.explanation && !english && (
        <div className="xp-muted" style={{ fontSize: 12, paddingLeft: 6 }} aria-live="polite">
          Query written by XamAI: {xamai.explanation}
        </div>
      )}
      {xamai?.error && <div className="xp-err" role="alert">{xamai.error}</div>}
      {error && <div id="xp-query-err" className="xp-err" role="alert">{error}</div>}
      {showTip && (
        <div id="xp-query-tip" className="xp-muted" style={{ fontSize: 12, paddingLeft: 6 }} aria-live="polite">
          {activeCount === 0
            ? <>Separate filters with a space, e.g. <code className="xp-mono">service:nginx severity:&gt;=warn</code>. Each one narrows the results; put a phrase
              that has spaces in quotes, like <code className="xp-mono">&quot;connection reset&quot;</code>.</>
            : draft.trim()
              ? 'Tip: to add a filter, type a space at the end and then the new term. Your current filters stay.'
              : `Searching now will clear all ${activeCount} ${activeCount === 1 ? 'filter' : 'filters'}. To keep them, undo (Ctrl+Z) and type after the existing text.`}
        </div>
      )}
      <div className="xp-row" style={{ fontSize: 12, gap: 4, paddingLeft: 6 }}>
        {lead}
        <span className="xp-eyebrow" style={{ marginRight: 4, marginLeft: lead ? 14 : 0 }}>Fields</span>
        {DSL_FIELDS.map((f) => <button key={f} type="button" className="xp-btn xp-btn--ghost" style={{ height: 24, padding: '0 7px', fontFamily: 'var(--xp-mono)', fontSize: 11.5 }} onClick={() => setDraft((d) => `${d}${d && !d.endsWith(' ') ? ' ' : ''}${f}:`)}>{f}:</button>)}
        {recent.length > 0 && (
          <>
            <span className="xp-eyebrow" style={{ margin: '0 4px 0 10px' }}>Recent</span>
            <label className="xp-sr" htmlFor="xp-recent">Recent queries</label>
            <select id="xp-recent" className="xp-select" style={{ height: 26, maxWidth: 260, fontSize: 12, borderRadius: 999 }} value="" onChange={(e) => { if (e.target.value) { setDraft(e.target.value); onSubmit(e.target.value); } }}>
              <option value="">Choose</option>
              {recent.map((r) => <option key={r} value={r}>{r}</option>)}
            </select>
          </>
        )}
      </div>
    </div>
  );
};
