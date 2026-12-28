import React, { useEffect, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { XpApiError } from '../../api/xampulseErrors';
import { xampulseApi, isXpDemo } from '../../api/xampulseApi';
import { useViewContext } from '../../hooks/xampulse/useViewContext';
import { xamPulsePath } from '../../constants/xampulseTabs';
import { useHostNames, useLogFacets, useLogHistogram, useLogNoise, useLogPatterns, useLogSearch } from '../../hooks/xampulse/useXamPulseQueries';
import { useLogTail } from '../../hooks/xampulse/useLogTail';
import { setPrefs, usePrefs } from '../../hooks/xampulse/prefs';
import { addFacetTerm } from '../../utils/xampulse/filterDsl';
import { applyLogFilters, logFilterDimensions, logFiltersFromQuery, queryWithoutLogFilters } from '../../utils/xampulse/logFilters';
import { formatCount } from '../../utils/xampulse/format';
import { foldLogRows, logListSummary, type LogRepeat } from '../../utils/xampulse/logLine';
import { Card, EmptyState, ErrorState, SkeletonBlock, PageHead } from '../../components/XamPulse/ui/ui';
import { LogActivity } from '../../components/XamPulse/charts/Visuals';
import { VirtualLogList } from '../../components/XamPulse/tables/VirtualLogList';
import { FilterChips, QueryBar } from '../../components/XamPulse/logs/QueryBar';
import { AddFilter } from '../../components/XamPulse/ui/AddFilter';
import { DateRangePane } from '../../components/XamPulse/logs/DateRangePane';
import { LogDetailDrawer } from '../../components/XamPulse/logs/LogDetailDrawer';
import { PatternList, lineToPatternQuery, templateToQuery } from '../../components/XamPulse/logs/PatternList';
import { ArchiveEstimatePanel } from '../../components/XamPulse/logs/ArchiveEstimatePanel';
import { NoisePanel } from '../../components/XamPulse/logs/NoisePanel';
import type { XpLogRow, XpSavedView, XpScope } from '../../types/xampulse';

type View = 'explorer' | 'tail' | 'patterns' | 'noise' | 'archive';
const VIEWS: [View, string][] = [['explorer', 'Explorer'], ['tail', 'Live tail'], ['patterns', 'Patterns'], ['noise', 'Noise'], ['archive', 'Archive']];

export { lineToPatternQuery };

const SavedViews: React.FC<{ accountId: number | undefined; q: string; onApply: (q: string) => void }> = ({ accountId, q, onApply }) => {
  const client = useQueryClient();
  const [name, setName] = useState('');
  const views = useQuery({ queryKey: ['xp', isXpDemo() ? 'demo' : 'live', 'views', accountId], enabled: accountId !== undefined, queryFn: () => xampulseApi.views(accountId as number), retry: false });
  const save = useMutation({
    mutationFn: (v: XpSavedView) => xampulseApi.saveView(accountId as number, v),
    onSuccess: () => { setName(''); void client.invalidateQueries({ queryKey: ['xp', isXpDemo() ? 'demo' : 'live', 'views'] }); },
  });
  const logViews = (views.data ?? []).filter((v) => v.kind === 'LOGS');
  return (
    <div className="xp-row" aria-label="Saved views" role="group">
      {logViews.length > 0 && (
        <>
          <label className="xp-sr" htmlFor="xp-saved">Saved views</label>
          <select id="xp-saved" className="xp-select" value="" onChange={(e) => { const v = logViews.find((x) => x.name === e.target.value); if (v) onApply(String(v.state.q ?? '')); }}>
            <option value="">Saved views</option>
            {logViews.map((v) => <option key={v.name} value={v.name}>{v.name}</option>)}
          </select>
        </>
      )}
      <label className="xp-sr" htmlFor="xp-save-name">Name for this view</label>
      <input id="xp-save-name" className="xp-input" placeholder="Name this search" value={name} onChange={(e) => setName(e.target.value)} style={{ width: 170 }} />
      <button type="button" className="xp-btn" disabled={!name.trim() || save.isPending || accountId === undefined} onClick={() => save.mutate({ name: name.trim(), kind: 'LOGS', shared: false, state: { q } })}>Save</button>
      {save.error && <span className="xp-err">Could not save.</span>}
    </div>
  );
};

/** Hides a view without unmounting it, so its lines, loaded pages and scroll position are there when it comes back. */
const KEPT_HIDDEN: React.CSSProperties = { visibility: 'hidden', position: 'absolute', left: 0, right: 0, height: 0, overflow: 'hidden', pointerEvents: 'none' };

const LogsTab: React.FC = () => {
  const ctx = useViewContext();
  const prefs = usePrefs();
  const [view, setView] = useState<View>(ctx.live ? 'tail' : 'explorer');
  const [selected, setSelectedRow] = useState<XpLogRow | null>(null);
  // How many lines the picked row stands for, when repeats were folded into it.
  const [repeat, setRepeat] = useState<LogRepeat | null>(null);
  const setSelected = (row: XpLogRow | null, rep?: LogRepeat) => { setSelectedRow(row); setRepeat(rep ?? null); };
  const [patternSampleError, setPatternSampleError] = useState<string | null>(null);
  const explorer = view === 'explorer';
  // The Explorer is kept once opened, and keeps the window it searched: the page's window moves on every minute,
  // which would otherwise start the Explorer over (first page only, scrolled to the top) each time it is shown.
  // It moves on when the search, range, account or region changes, on refresh, or when asked ("Show newer lines").
  const [explorerKept, setExplorerKept] = useState(explorer);
  useEffect(() => { if (explorer) setExplorerKept(true); }, [explorer]);
  const selection = JSON.stringify([ctx.effectiveAccountIds, ctx.range, ctx.absFrom, ctx.absTo, ctx.region, ctx.q, ctx.refreshes]);
  const [pinned, setPinned] = useState<{ selection: string; scope: XpScope }>(() => ({ selection, scope: ctx.scope }));
  const explorerScope = pinned.selection === selection ? pinned.scope : ctx.scope;
  useEffect(() => { if (pinned.selection !== selection) setPinned({ selection, scope: ctx.scope }); }, [selection, pinned.selection, ctx.scope]);
  const newerAvailable = !ctx.absTo && Date.parse(explorerScope.to) < Date.parse(ctx.scope.to);
  const search = useLogSearch(explorerScope, ctx.q, explorerKept);
  const hist = useLogHistogram(explorerScope, ctx.q, explorerKept);
  // "Add filter" values come from the search without the panel's own filters, so picking one value keeps its siblings
  // listed, and toggling values does not ask for the facets again. The filters apply to every view, so this always runs.
  const filters = useMemo(() => logFiltersFromQuery(ctx.q), [ctx.q]);
  const facets = useLogFacets(explorerScope, queryWithoutLogFilters(ctx.q), true);
  // Host values are instance ids; the host list names them (until it loads, or for a host it lacks, the id shows alone).
  const hostNames = useHostNames(ctx.effectiveAccountIds);
  const filterDimensions = logFilterDimensions(facets.data, filters, hostNames.data);
  const patterns = useLogPatterns(ctx.scope, ctx.q, view === 'patterns');
  const noise = useLogNoise(ctx.scope, ctx.q, view === 'noise');
  const tail = useLogTail(ctx.scope, ctx.q, view === 'tail');
  const searchRows = useMemo(() => {
    const seen = new Set<string>();
    return (search.data?.pages ?? []).flatMap((page) => page.rows).filter((row) => !seen.has(`${row.accountId}:${row.id}`) && !!seen.add(`${row.accountId}:${row.id}`));
  }, [search.data]);
  const searchMeta = useMemo(() => {
    const pages = search.data?.pages ?? [];
    if (!pages.length) return undefined;
    const last = pages[pages.length - 1];
    return {
      tookMs: pages.reduce((total, current) => total + current.tookMs, 0),
      parsed: last.parsed,
      pageCount: pages.length,
    };
  }, [search.data]);
  const shownRows = useMemo(() => (prefs.logFold ? foldLogRows(searchRows).length : searchRows.length), [prefs.logFold, searchRows]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const el = e.target as HTMLElement | null;
      if (el && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT')) return;
      if (e.key === 'p' && view === 'tail' && !e.metaKey && !e.ctrlKey) { e.preventDefault(); if (tail.status === 'paused') tail.resume(); else tail.pause(); }
    };
    document.addEventListener('keydown', onKey);
    return () => document.removeEventListener('keydown', onKey);
  }, [view, tail]);

  const setQ = (q: string) => ctx.update({ q });
  const filter = (field: string, value: string, exclude = false) => setQ(addFacetTerm(ctx.q, field, value, exclude));
  const choose = (v: View, q?: string) => { setView(v); ctx.update(q === undefined ? { live: v === 'tail' } : { live: v === 'tail', q }); };
  const brush = (a: number, b: number) => ctx.update({ range: null, absFrom: new Date(a).toISOString(), absTo: new Date(b).toISOString() });
  const badFilter = search.error instanceof XpApiError && search.error.code === 'XP_BAD_FILTER' ? search.error.message : null;
  const permalink = (): string => `${window.location.origin}${ctx.link('/xampulse/logs', { q: ctx.q })}`;

  return (
    <>
      <PageHead
        extra={<div className="xp-seg" role="group" aria-label="Logs view">
          {VIEWS.map(([id, label]) => <button key={id} type="button" aria-pressed={view === id} onClick={() => choose(id)}>{label}</button>)}
        </div>}
        actions={<>
          <button type="button" className="xp-btn" aria-pressed={prefs.logWrap} onClick={() => setPrefs({ logWrap: !prefs.logWrap })}>Wrap lines</button>
          <button type="button" className="xp-btn" aria-pressed={prefs.logFold} onClick={() => setPrefs({ logFold: !prefs.logFold })}
            title="Fold repeats of one kind of line from one source into one row with a count">Fold repeats</button>
          <SavedViews accountId={ctx.effectiveAccountIds[0]} q={ctx.q} onApply={setQ} />
        </>} />
      <QueryBar value={ctx.q} onSubmit={setQ} serverError={badFilter} onRange={(r) => ctx.update({ range: r, absFrom: null, absTo: null })}
        xamaiAccountIds={isXpDemo() ? undefined : ctx.effectiveAccountIds}
        lead={<AddFilter dimensions={filterDimensions} filters={filters} onChange={(next) => setQ(applyLogFilters(ctx.q, next))}
          disabled={!facets.data} chips={false} emptyText="No values in this range" tall
          panes={[{
            key: 'date', label: 'Date', count: ctx.absFrom ? 1 : 0,
            render: (close) => <DateRangePane from={ctx.from} to={ctx.to} custom={!!ctx.absFrom}
              onApply={(absFrom, absTo) => { ctx.update({ range: null, absFrom, absTo }); close(); }}
              onReset={() => { ctx.update({ range: '1h', absFrom: null, absTo: null }); close(); }} />,
          }]} />} />
      <FilterChips query={ctx.q} onChange={setQ} />

      {explorerKept && (
        <div style={explorer ? undefined : KEPT_HIDDEN} aria-hidden={!explorer}>
          {newerAvailable && (
            <div className="xp-banner" role="status" style={{ marginBottom: 8, display: 'flex', alignItems: 'center', gap: 10 }}>
              <span>Showing lines up to {new Date(explorerScope.to).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}; newer lines may have arrived.</span>
              <button type="button" className="xp-btn xp-btn--sm" onClick={() => setPinned({ selection, scope: ctx.scope })}>Show newer lines</button>
            </div>
          )}
          <Card title="Log activity" actions={<span className="xp-hint" style={{ margin: 0 }}>Drag across the bars to zoom into a time window</span>}>
            {hist.isLoading ? <SkeletonBlock height={150} label="Loading log activity" /> : hist.data ? <LogActivity data={hist.data} onBrush={brush} /> : hist.error ? <ErrorState error={hist.error} compact /> : null}
          </Card>
          <div className="xp-logs">
            <div>
              {search.isLoading && <SkeletonBlock height={560} label="Searching logs" />}
              {search.error && !badFilter && <ErrorState error={search.error} onRetry={() => { void search.refetch(); }} />}
              {search.data && searchMeta && (
                <>
                  <div className="xp-status-line" style={{ marginBottom: 8 }} role="status" aria-live="polite"
                    title={`${searchMeta.pageCount} ${searchMeta.pageCount === 1 ? 'page' : 'pages'} of results, answered in ${formatCount(searchMeta.tookMs)} ms in all`}>
                    {logListSummary({ rows: searchRows, shownRows, more: !!search.hasNextPage, loadingMore: search.isFetchingNextPage })}
                    {searchMeta.parsed?.normalised && searchMeta.parsed.normalised !== ctx.q.trim() ? ` · searched as ${searchMeta.parsed.normalised}` : ''}
                  </div>
                  {searchRows.length === 0
                    ? <Card><EmptyState title="No log lines match" body={ctx.q ? 'Loosen the filter or widen the time range.' : 'No logs arrived in this range. Check your log sources in Setup.'}
                      action={ctx.q ? undefined : <Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulsePath('setup', '?view=sources'))}>Check log sources</Link>} /></Card>
                    : <VirtualLogList rows={searchRows} selectedId={selected?.id} onSelect={setSelected} wrap={prefs.logWrap} fold={prefs.logFold} hostNames={hostNames.data} label="Log lines" onNearEnd={() => { if (search.hasNextPage && !search.isFetchingNextPage) void search.fetchNextPage(); }} />}
                </>
              )}
            </div>
          </div>
        </div>
      )}

      {view === 'tail' && (
        <Card title="Live tail" id="xp-tail" actions={
          <div className="xp-row">
            <span className={tail.status === 'live' ? 'xp-pill xp-pill--ok' : 'xp-pill xp-pill--nodata'}><span className={`xp-dot${tail.status === 'live' ? ' xp-live-dot' : ''}`} aria-hidden="true" />{tail.status === 'live' ? 'Live' : tail.status === 'paused' ? 'Paused' : tail.status === 'connecting' || tail.status === 'reconnecting' ? 'Connecting' : tail.status === 'ended' ? 'Ended' : tail.status === 'error' ? 'Disconnected' : 'Idle'}</span>
            <button type="button" className="xp-btn" onClick={() => { if (tail.status === 'paused') tail.resume(); else tail.pause(); }} disabled={tail.status !== 'live' && tail.status !== 'paused'}>{tail.status === 'paused' ? 'Resume' : 'Pause'} <span className="xp-kbd">p</span></button>
            <button type="button" className="xp-btn" onClick={tail.clear}>Clear</button>
          </div>}>
          <div className="xp-status-line" style={{ marginBottom: 8 }} role="status" aria-live="polite">
            {formatCount(tail.matched)} matched · {formatCount(tail.dropped)} dropped · {tail.rate}/s
            {tail.endReason ? ` · stream ended (${tail.endReason.toLowerCase().replace('_', ' ')})` : ''}
          </div>
          {tail.notice && <div className="xp-banner xp-banner--warn" style={{ marginBottom: 8 }}>{tail.notice}</div>}
          {tail.status === 'error' && <ErrorState error={tail.failure ?? new Error('The live connection dropped. Check your network and retry.')} onRetry={tail.retry} compact />}
          {tail.status === 'connecting' && tail.rows.length === 0 ? <SkeletonBlock height={200} label="Connecting to live tail" /> : (
            <VirtualLogList rows={tail.rows} selectedId={selected?.id} onSelect={setSelected} wrap={prefs.logWrap} fold={prefs.logFold} hostNames={hostNames.data} followTop label="Live log lines" emptyText="Waiting for new log lines that match your filter." />
          )}
        </Card>
      )}

      {view === 'patterns' && (
        <Card title="Patterns" id="xp-pat" actions={<span className="xp-eyebrow">Compared with the previous period</span>}>
          {patterns.isLoading && <SkeletonBlock height={240} label="Clustering log lines" />}
          {patterns.error && <ErrorState error={patterns.error} onRetry={() => { void patterns.refetch(); }} />}
          {patternSampleError && <div className="xp-banner xp-banner--warn" role="alert">{patternSampleError}</div>}
          {patterns.data && <PatternList patterns={patterns.data.patterns} onPick={(p) => choose('explorer', `${ctx.q} ${templateToQuery(p.template)}`.trim())} onSample={(p) => {
            setPatternSampleError(null);
            void xampulseApi.logContext(p.sampleAccountId, p.sampleId, 20, 20)
              .then((result) => setSelected(result.anchor))
              .catch(() => setPatternSampleError('The sample context could not be loaded. It may have expired or become unavailable.'));
          }} />}
        </Card>
      )}

      {view === 'noise' && (
        <Card title="Loops and noise" id="xp-noise" actions={<span className="xp-eyebrow">Repeating loops · failures logged as info · heavy patterns</span>}>
          {noise.isLoading && <SkeletonBlock height={240} label="Looking for loops and noise" />}
          {noise.error && <ErrorState error={noise.error} onRetry={() => { void noise.refetch(); }} />}
          {patternSampleError && <div className="xp-banner xp-banner--warn" role="alert">{patternSampleError}</div>}
          {noise.data && <NoisePanel data={noise.data} scope={ctx.scope} baseQuery={ctx.q} selectedId={selected?.id} onSelect={setSelected} hostNames={hostNames.data}
            onOpenInExplorer={(q) => choose('explorer', q)} onSample={(f) => {
            setPatternSampleError(null);
            void xampulseApi.logContext(f.sampleAccountId, f.sampleId, 20, 20)
              .then((result) => setSelected(result.anchor))
              .catch(() => setPatternSampleError('The example could not be loaded. It may have expired or become unavailable.'));
          }} />}
        </Card>
      )}

      {view === 'archive' && <ArchiveEstimatePanel scope={ctx.scope} query={ctx.q} />}

      {selected && (
        <LogDetailDrawer row={selected} onClose={() => setSelected(null)} permalink={permalink()} hostName={hostNames.data?.[selected.instanceId]} repeat={repeat ?? undefined}
          onFilter={(f, v) => { filter(f, v); setSelected(null); }}
          onShowPattern={(r) => { setSelected(null); choose('explorer', `${ctx.q} ${lineToPatternQuery(r.body)}`.trim()); }} />
      )}
    </>
  );
};

export default LogsTab;
