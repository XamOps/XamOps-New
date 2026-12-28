import React, { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import '../../styles/xampulse.css';
import { useTheme } from '../../contexts/ThemeContext';
import { useOptionalTopbarDispatch } from '../../contexts/TopbarContext';
import { RESPOND_INCIDENTS_TITLE } from '../../constants/xampulseNav';
import { fetchKnowledgeEntries, KnowledgeEntry, KnowledgeEntryList } from '../../components/Knowledge/knowledgeApi';
import { KnowledgeEntryEditor } from '../../components/Knowledge/KnowledgeEntryEditor';
import { sourceHref } from '../../components/Knowledge/knowledgeModel';
import { Card, EmptyState, ErrorState, PageHead, SkeletonBlock } from '../../components/XamPulse/ui/ui';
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
  const pages = list ? Math.max(1, Math.ceil(list.total / (list.size || 25))) : 1;
  return (
    <div className="xp-root xp-sre" data-theme={dark ? 'dark' : 'light'}>
      <main className="xp-main">
        <Link to="/sre" className="xp-link xp-muted xp-t-sm xp-sre__back">&larr; Back to incidents</Link>
        <PageHead
          sub={<>XamAI drafts a cause and fix for each resolved incident and closed ticket. Approve the ones that are right: approved fixes show as &ldquo;Seen before&rdquo; when the same problem happens again.</>}
          actions={(
            <>
              <label className="xp-row xp-t-sm xp-muted">
                Type
                <select aria-label="Type" value={type} onChange={(ev) => { setType(ev.target.value); setPage(0); }} className="xp-select">
                  {TYPES.map((t) => <option key={t.label} value={t.value}>{t.label}</option>)}
                </select>
              </label>
              <button type="button" onClick={() => void load()} disabled={loading} className="xp-btn">
                Refresh
              </button>
            </>
          )}
        />
        <div className="xp-seg" role="tablist" aria-label="Review state">
          {TABS.map((t) => (
            <button key={t.label} type="button" role="tab" aria-selected={t === tab}
              onClick={() => { setTab(t); setPage(0); }}>
              {t.label}
            </button>
          ))}
        </div>
        {error && <ErrorState error={new Error(error)} title="" onRetry={() => void load()} compact />}
        {!list && !error && <SkeletonBlock height={160} label="Loading the knowledge base" />}
        {!error && list && list.items.length === 0 && (
          <Card><EmptyState title="Nothing here." /></Card>
        )}
        {list && list.items.length > 0 && (
          <ul className="flex flex-col gap-3" aria-label="Knowledge entries">
            {list.items.map((e) => (
              <li key={e.id} aria-label={sourceName(e)} className="xp-card">
                <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 pb-3 mb-3 border-b border-[var(--xp-line)]">
                  <Link to={sourceHref(e)} className="xp-link xp-t-lg font-medium min-w-0 break-words">{sourceName(e)}</Link>
                  <span className="xp-t-sm xp-muted break-words">
                    {e.sourceType === 'TICKET' ? 'Ticket' : 'Incident'}
                    {e.where ? ` · ${e.where}` : ''}
                    {e.resolvedAt ? ` · ${e.sourceType === 'TICKET' ? 'closed' : 'resolved'} ${formatTime(e.resolvedAt)}` : ''}
                  </span>
                </div>
                <KnowledgeEntryEditor entry={e} onChange={replace} />
              </li>
            ))}
          </ul>
        )}
        {list && list.total > list.size && (
          <nav aria-label="Pages" className="xp-pagination">
            <span className="xp-pagination__range">Page {page + 1} of {pages}</span>
            <button type="button" className="xp-btn xp-btn--sm" disabled={page === 0 || loading} onClick={() => setPage((p) => p - 1)}>Previous</button>
            <button type="button" className="xp-btn xp-btn--sm" disabled={page + 1 >= pages || loading} onClick={() => setPage((p) => p + 1)}>Next</button>
          </nav>
        )}
      </main>
    </div>
  );
};
export default SreKnowledgeReviewPage;
