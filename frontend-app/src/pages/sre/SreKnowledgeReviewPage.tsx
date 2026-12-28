import React, { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { useTheme } from '../../contexts/ThemeContext';
import { useOptionalTopbarDispatch } from '../../contexts/TopbarContext';
import { RESPOND_INCIDENTS_TITLE } from '../../constants/xampulseNav';
import { fetchKnowledgeEntries, KnowledgeEntry, KnowledgeEntryList } from '../../components/Knowledge/knowledgeApi';
import { KnowledgeEntryEditor } from '../../components/Knowledge/KnowledgeEntryEditor';
import { sourceHref } from '../../components/Knowledge/knowledgeModel';
import { knowledgeClasses } from '../../components/Knowledge/knowledgeStyles';
import { formatTime } from './SreBits';
const TABS: { label: string; status: string }[] = [
  { label: 'To review', status: 'DRAFT' },
  { label: 'Approved', status: 'APPROVED' },
  { label: 'Rejected', status: 'REJECTED' },
  { label: 'Not drafted', status: 'PENDING,SKIPPED,FAILED' },
];
const TYPES: { label: string; value: string }[] = [
  { label: 'All', value: '' },
  { label: 'Incidents', value: 'INCIDENT' },
  { label: 'Tickets', value: 'TICKET' },
];
const sourceName = (e: KnowledgeEntry): string =>
  e.sourceTitle || `${e.sourceType === 'TICKET' ? 'Ticket' : 'Incident'} #${e.sourceId}`;
/**
 * The review queue for the knowledge base: XamAI's cause-and-fix drafts for resolved incidents and closed tickets,
 * which a person approves, edits or rejects. Only approved entries are offered as "seen before".
 */
const SreKnowledgeReviewPage: React.FC = () => {
  const { theme } = useTheme();
  const dark = theme === 'dark';
  const topbar = useOptionalTopbarDispatch();
  const [tab, setTab] = useState(TABS[0]);
  const [type, setType] = useState('');
  const [page, setPage] = useState(0);
  const [list, setList] = useState<KnowledgeEntryList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  useEffect(() => {
    topbar?.setTitle('Knowledge');
    topbar?.setSubtitle(RESPOND_INCIDENTS_TITLE);
    return () => {
      topbar?.setTitle(null);
      topbar?.setSubtitle(null);
    };
  }, [topbar]);
  const load = useCallback(async () => {
    setLoading(true);
    try {
      setList(await fetchKnowledgeEntries({ status: tab.status, type: type || null, page }));
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load the knowledge base');
    } finally {
      setLoading(false);
    }
  }, [tab, type, page]);
  useEffect(() => {
    void load();
  }, [load]);
  const replace = (entry: KnowledgeEntry) =>
    setList((l) => (l ? { ...l, items: l.items.map((e) => (e.id === entry.id ? entry : e)) } : l));
  const { card, ink, muted, rule, error: errorText, field } = knowledgeClasses(dark);
  const pages = list ? Math.max(1, Math.ceil(list.total / (list.size || 25))) : 1;
  const tabClass = (active: boolean) =>
    `px-3 py-1.5 rounded-lg border text-[13px] ${active ? (dark ? 'border-blue-700 text-blue-300 bg-[#0d1a33]' : 'border-blue-300 text-blue-800 bg-blue-50') : `${card} ${muted}`}`;
  return (
    <main className="flex-1 px-6 pt-4 pb-6 space-y-4">
      <Link to="/sre" className={`text-[13px] ${muted}`}>&larr; Back to incidents</Link>
      <header className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className={`text-[18px] font-semibold ${ink}`}>Knowledge</h1>
          <p className={`text-[13px] ${muted}`}>
            XamAI drafts a cause and fix for each resolved incident and closed ticket. Approve the ones that are right: approved fixes show as &ldquo;Seen before&rdquo; when the same problem happens again.
          </p>
        </div>
        <button type="button" onClick={() => void load()} disabled={loading} className={`px-3 py-1.5 rounded-lg border text-[13px] ${card} ${ink} disabled:opacity-50`}>
          Refresh
        </button>
      </header>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap gap-1" role="tablist" aria-label="Review state">
          {TABS.map((t) => (
            <button key={t.label} type="button" role="tab" aria-selected={t === tab} className={tabClass(t === tab)}
              onClick={() => { setTab(t); setPage(0); }}>
              {t.label}
            </button>
          ))}
        </div>
        <label className={`flex items-center gap-2 text-[13px] ${muted}`}>
          Type
          <select aria-label="Type" value={type} onChange={(ev) => { setType(ev.target.value); setPage(0); }}
            className={`rounded-lg border px-2 py-1 text-[13px] ${field}`}>
            {TYPES.map((t) => <option key={t.label} value={t.value}>{t.label}</option>)}
          </select>
        </label>
      </div>
      {error && <p role="alert" className={`text-[13px] ${errorText}`}>{error}</p>}
      {!error && list && list.items.length === 0 && (
        <p className={`text-[13px] ${muted}`}>Nothing here.</p>
      )}
      {!list && !error && <p className={`text-[13px] ${muted}`}>Loading…</p>}
      {list && list.items.length > 0 && (
        <ul className="space-y-3" aria-label="Knowledge entries">
          {list.items.map((e) => (
            <li key={e.id} aria-label={sourceName(e)} className={`rounded-xl border p-5 ${card}`}>
              <div className={`flex flex-wrap items-baseline justify-between gap-2 pb-3 mb-3 border-b ${rule}`}>
                <Link to={sourceHref(e)} className={`text-[14px] font-medium underline ${ink}`}>{sourceName(e)}</Link>
                <span className={`text-[12px] ${muted}`}>
                  {e.sourceType === 'TICKET' ? 'Ticket' : 'Incident'}
                  {e.where ? ` · ${e.where}` : ''}
                  {e.resolvedAt ? ` · ${e.sourceType === 'TICKET' ? 'closed' : 'resolved'} ${formatTime(e.resolvedAt)}` : ''}
                </span>
              </div>
              <KnowledgeEntryEditor entry={e} dark={dark} onChange={replace} />
            </li>
          ))}
        </ul>
      )}
      {list && list.total > list.size && (
        <nav aria-label="Pages" className={`flex items-center gap-2 text-[13px] ${muted}`}>
          <button type="button" disabled={page === 0 || loading} onClick={() => setPage((p) => p - 1)}
            className={`px-3 py-1.5 rounded-lg border ${card} ${ink} disabled:opacity-50`}>Previous</button>
          <span>Page {page + 1} of {pages}</span>
          <button type="button" disabled={page + 1 >= pages || loading} onClick={() => setPage((p) => p + 1)}
            className={`px-3 py-1.5 rounded-lg border ${card} ${ink} disabled:opacity-50`}>Next</button>
        </nav>
      )}
    </main>
  );
};
export default SreKnowledgeReviewPage;
