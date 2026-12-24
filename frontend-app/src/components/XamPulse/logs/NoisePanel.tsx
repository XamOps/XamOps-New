import React, { useMemo, useState } from 'react';
import { ChevronDown, ChevronRight } from 'lucide-react';
import { EmptyState, ErrorState, SkeletonBlock } from '../ui/ui';
import { VirtualLogList, logListHeight } from '../tables/VirtualLogList';
import { useLogSearch } from '../../../hooks/xampulse/useXamPulseQueries';
import { formatAgo, formatBytes, formatCount } from '../../../utils/xampulse/format';
import { templateToQuery } from './PatternList';
import type { XpLogNoise, XpLogNoiseFinding, XpLogRow, XpScope } from '../../../types/xampulse';

const every = (s?: number) => (s === undefined ? '' : s <= 1 ? 'every second or faster' : s < 120 ? `about every ${s} s` : `about every ${Math.round(s / 60)} min`);

const Kinds: React.FC<{ f: XpLogNoiseFinding }> = ({ f }) => (
  <span className="xp-row" style={{ gap: 6, flexWrap: 'wrap' }}>
    {f.kinds.includes('LOOP') && (
      <span className="xp-pill xp-pill--warn" title="It kept coming back in every 10-minute window that had logs, for at least 30 minutes">
        Repeats {every(f.everySec)}{f.stillGoing ? ', still going' : `, stopped ${formatAgo(f.lastSeen)}`}
      </span>
    )}
    {f.kinds.includes('HIDDEN_FAILURE') && (
      <span className="xp-pill xp-pill--crit" title="The text says something failed, but the line is stored as INFO or lower, so error counts and severity filters miss it">
        Failure logged as {f.severity.toLowerCase()}
      </span>
    )}
    {f.kinds.includes('HEAVY') && <span className="xp-pill xp-pill--info" title="5% or more of all lines in the range">{f.sharePct}% of all lines</span>}
  </span>
);

/** A finding's own lines, newest first, under it in the list: the same search the Explorer would run. */
const FindingLines: React.FC<{ scope: XpScope; query: string; label: string; selectedId?: string; onSelect: (r: XpLogRow) => void; hostNames?: Readonly<Record<string, string>> }> = ({ scope, query, label, selectedId, onSelect, hostNames }) => {
  const search = useLogSearch(scope, query, true);
  const rows = useMemo(() => (search.data?.pages ?? []).flatMap((p) => p.rows), [search.data]);
  if (search.isLoading) return <SkeletonBlock height={160} label="Loading its lines" />;
  if (search.error) return <ErrorState error={search.error} compact onRetry={() => { void search.refetch(); }} />;
  return (
    <VirtualLogList rows={rows} selectedId={selectedId} onSelect={onSelect} hostNames={hostNames} height={logListHeight(rows.length, false, 320)} label={label}
      emptyText="No lines of this pattern in the range." onNearEnd={() => { if (search.hasNextPage && !search.isFetchingNextPage) void search.fetchNextPage(); }} />
  );
};

/**
 * Loops and noise: patterns that repeat without pause, failures logged at INFO or lower, and patterns that are a big
 * share of the logs, each with its volume and where it comes from. Rules, not guesses: hover a label for its rule.
 */
export const NoisePanel: React.FC<{ data: XpLogNoise; scope: XpScope; baseQuery: string; selectedId?: string; onSelect: (r: XpLogRow) => void;
  onOpenInExplorer: (query: string) => void; onSample: (f: XpLogNoiseFinding) => void; hostNames?: Readonly<Record<string, string>> }> = ({ data, scope, baseQuery, selectedId, onSelect, onOpenInExplorer, onSample, hostNames }) => {
  const [open, setOpen] = useState<string | null>(null);
  const hidden = data.findings.filter((f) => f.kinds.includes('HIDDEN_FAILURE')).length;
  const queryOf = (f: XpLogNoiseFinding) => `${baseQuery} ${templateToQuery(f.template)}`.trim();
  if (!data.findings.length) {
    return <EmptyState title="No loops, hidden failures or heavy patterns" body={`Checked ${formatCount(data.totalLines)} lines in this range.`} />;
  }
  return (
    <div className="xp-noise">
      <p className="xp-status-line" role="status" style={{ margin: 0 }}>
        {data.noisyPct}% of the {formatCount(data.totalLines)} lines in this range are loops or heavy patterns
        {data.noisyBytesPerDay > 0 ? ` (about ${formatBytes(data.noisyBytesPerDay)} a day)` : ''}
        {hidden ? ` · ${hidden} failure pattern${hidden === 1 ? '' : 's'} logged at INFO or lower` : ''}
      </p>
      <ul className="xp-noise__list" aria-label="Loops and noise">
        {data.findings.map((f) => {
          const id = `${f.sampleAccountId}:${f.tpl}`;
          const isOpen = open === id;
          return (
          <li key={id} className="xp-noise__item">
            <Kinds f={f} />
            <code className="xp-noise__tpl" title={f.template}>{f.template.length > 220 ? `${f.template.slice(0, 219)}…` : f.template}</code>
            <span className="xp-noise__meta">
              {[`${formatCount(f.lines)} lines (${f.sharePct}%)`, `about ${formatCount(f.linesPerDay)} a day`, `${formatBytes(f.bytesPerDay)} a day`,
                [f.container ?? f.service, f.instance ? `on ${f.instance}${f.hosts > 1 ? ` and ${f.hosts - 1} more host${f.hosts === 2 ? '' : 's'}` : ''}` : null].filter(Boolean).join(' '),
                `first ${formatAgo(f.firstSeen)}`].filter(Boolean).join(' · ')}
            </span>
            <span className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
              <button type="button" className="xp-btn xp-btn--sm" aria-expanded={isOpen} onClick={() => setOpen(isOpen ? null : id)}>
                {isOpen ? <ChevronDown size={13} aria-hidden="true" /> : <ChevronRight size={13} aria-hidden="true" />} {isOpen ? 'Hide lines' : 'Show lines'}
              </button>
              <button type="button" className="xp-btn xp-btn--sm" onClick={() => onSample(f)}>Example in context</button>
              <button type="button" className="xp-btn xp-btn--sm" onClick={() => onOpenInExplorer(queryOf(f))}>Open in Explorer</button>
            </span>
            {isOpen && <FindingLines scope={scope} query={queryOf(f)} label={`Lines of this pattern`} selectedId={selectedId} onSelect={onSelect} hostNames={hostNames} />}
          </li>
          );
        })}
      </ul>
    </div>
  );
};

export default NoisePanel;
