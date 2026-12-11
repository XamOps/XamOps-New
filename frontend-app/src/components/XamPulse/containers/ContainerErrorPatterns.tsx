import React from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { useLogPatterns } from '../../../hooks/xampulse/useXamPulseQueries';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { PatternList, templateToQuery } from '../logs/PatternList';
import { containerLogQuery } from '../../../utils/xampulse/containerLogs';
import type { XpScope } from '../../../types/xampulse';

/** Patterns shown on the container page; the Logs page's Patterns view has them all. */
export const PATTERNS_SHOWN = 5;

/**
 * "What keeps going wrong in it?" Its warning and error lines in the range grouped into patterns, most frequent first,
 * with the change against the range before. "Filter lines" opens those lines in Logs.
 */
export const ContainerErrorPatterns: React.FC<{ scope: XpScope; instanceId: string; containerIds: string[];
  /** Its log lines of any severity in the range, when known: none at all is said as such, not as "no errors". */
  lines?: number | null }> = ({ scope, instanceId, containerIds, lines }) => {
  const ctx = useViewContext();
  const navigate = useNavigate();
  const query = containerLogQuery(instanceId, containerIds, 'warn', '');
  const q = useLogPatterns(scope, query, containerIds.length > 0);
  const title = 'Top error and warning patterns';
  const all = <Link className="xp-btn xp-btn--sm" to={ctx.link('/xampulse/logs', { q: query })}>Open in Logs</Link>;
  if (q.isLoading) return <SkeletonBlock height={120} label="Grouping its warnings and errors" />;
  if (q.error) return <Card title={title} id="xp-cpatterns"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const patterns = q.data?.patterns ?? [];
  if (patterns.length === 0) {
    return (
      <Card title={title} id="xp-cpatterns">
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>
          {lines === 0 ? 'It wrote no log lines that XamPulse collected in this range.' : 'No warning or error patterns in its logs in this range.'}
        </p>
      </Card>
    );
  }
  return (
    <Card title={title} id="xp-cpatterns" actions={all}>
      <p className="xp-muted" style={{ margin: '0 0 8px', fontSize: 12.5 }}>
        Its warning and error lines grouped by shape, most frequent first; change is against the same length of time before.
      </p>
      <PatternList patterns={patterns.slice(0, PATTERNS_SHOWN)} onPick={(p) => navigate(ctx.link('/xampulse/logs', { q: `${query} ${templateToQuery(p.template)}` }))} />
    </Card>
  );
};

export default ContainerErrorPatterns;
