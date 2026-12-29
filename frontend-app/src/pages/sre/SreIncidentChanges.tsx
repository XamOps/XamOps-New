import React, { useEffect, useState } from 'react';
import { Cloud, GitCommit, Rocket, type LucideIcon } from 'lucide-react';
import { EmptyState, SkeletonBlock, TonePill } from '../../components/XamPulse/ui/ui';
import { fetchIncidentChanges, SreRankedChange } from './sreApi';
import { formatTime } from './SreBits';

const MAX_ROWS = 5;

const SOURCE_ICON: Record<string, LucideIcon> = { DEPLOY_API: Rocket, CLOUDTRAIL: Cloud };

const SOURCE_LABEL: Record<string, string> = {
  DEPLOY_API: 'Deploy API', CLOUDTRAIL: 'CloudTrail', GITHUB: 'GitHub', CODEPIPELINE: 'CodePipeline', K8S: 'Kubernetes', AGENT: 'Agent',
};

/** Only an https link is shown; anything else (http, javascript:, a bare path) is dropped. */
const safeUrl = (url?: string | null): string | null => (typeof url === 'string' && url.startsWith('https://') ? url : null);

/** The rows of a reply, or null when the reply is not the expected shape. */
const rowsOf = (reply: unknown): SreRankedChange[] | null => {
  const changes = (reply as { changes?: unknown } | null)?.changes;
  return Array.isArray(changes) ? (changes as SreRankedChange[]).slice(0, MAX_ROWS) : null;
};

const ChangeRow: React.FC<{ change: SreRankedChange }> = ({ change }) => {
  const Icon = SOURCE_ICON[change.source] ?? GitCommit;
  const url = safeUrl(change.url);
  const meta = [SOURCE_LABEL[change.source] ?? change.source, change.actor, formatTime(change.ts)].filter(Boolean).join(' · ');
  const build = [change.service, change.version].filter(Boolean).join(' ');
  return (
    <li className="flex gap-3 py-2" data-testid="sre-change-row">
      <Icon size={16} strokeWidth={1.5} className="mt-0.5 shrink-0 xp-muted" aria-hidden="true" />
      <div className="min-w-0 flex-1">
        <div className="flex flex-wrap items-center gap-2">
          <span className="font-medium break-words">{change.title}</span>
          {build && <span className="xp-mono xp-muted">{build}</span>}
          {change.afterIncidentStarted && <TonePill tone="nodata">after the incident started</TonePill>}
          {change.overlapping && <TonePill tone="nodata">cannot be told apart</TonePill>}
        </div>
        <div className="xp-t-sm">{change.reason}</div>
        <div className="xp-muted xp-t-xs">
          {meta}
          {url && (
            <>
              {' · '}
              <a href={url} target="_blank" rel="noopener noreferrer">View run</a>
            </>
          )}
        </div>
      </div>
    </li>
  );
};

/**
 * "Changes before this incident": up to five deploys and changes of the incident's account, ranked by the server.
 * They are candidates, not conclusions. A failed or unexpected reply shows the empty state.
 */
export const SreIncidentChanges: React.FC<{ incidentId: number | string }> = ({ incidentId }) => {
  const [rows, setRows] = useState<SreRankedChange[] | null | undefined>(undefined);

  useEffect(() => {
    let live = true;
    setRows(undefined);
    fetchIncidentChanges(incidentId)
      .then((reply) => { if (live) setRows(rowsOf(reply)); })
      .catch(() => { if (live) setRows(null); });
    return () => { live = false; };
  }, [incidentId]);

  return (
    <section className="xp-card min-w-0" aria-label="Changes before this incident">
      <h2>Changes before this incident</h2>
      <p className="xp-muted xp-t-sm">Ranked by time, scope and kind. These are candidates, not conclusions.</p>
      <div className="mt-2">
        {rows === undefined ? (
          <SkeletonBlock height={64} label="Loading changes" />
        ) : rows && rows.length > 0 ? (
          <ul className="divide-y divide-[var(--xp-line)]" aria-label="Ranked changes">
            {rows.map((c) => <ChangeRow key={c.changeId} change={c} />)}
          </ul>
        ) : (
          <EmptyState
            title="No deploys or changes were recorded in the 2 hours before this incident."
            body="Send deploy events from your CI pipeline to see them here (Setup > Sources)."
          />
        )}
      </div>
    </section>
  );
};

export default SreIncidentChanges;
