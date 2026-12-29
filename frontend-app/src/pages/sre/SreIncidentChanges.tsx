import React, { useEffect, useState } from 'react';
import { Cloud, GitCommit, Rocket, type LucideIcon } from 'lucide-react';
import { EmptyState, SkeletonBlock, TonePill } from '../../components/XamPulse/ui/ui';
import { fetchIncidentChanges, SreRankedChange, type SreIncidentChanges as SreIncidentChangesReply } from './sreApi';
import { formatTime } from './SreBits';

const MAX_ROWS = 5;

const SOURCE_ICON: Record<string, LucideIcon> = { DEPLOY_API: Rocket, CLOUDTRAIL: Cloud };

const SOURCE_LABEL: Record<string, string> = {
  DEPLOY_API: 'Deploy API', CLOUDTRAIL: 'CloudTrail', GITHUB: 'GitHub', CODEPIPELINE: 'CodePipeline', K8S: 'Kubernetes', AGENT: 'Agent',
};

/** Only an https link is shown; anything else (http, javascript:, a bare path) is dropped. */
const safeUrl = (url?: string | null): string | null => (typeof url === 'string' && url.startsWith('https://') ? url : null);

/** The window a reply covered, as people say it ("2 hours", "90 minutes"), or null when the reply has no usable window. */
export const lookbackText = (from?: string | null, firstAlertAt?: string | null): string | null => {
  const ms = Date.parse(firstAlertAt ?? '') - Date.parse(from ?? '');
  if (!Number.isFinite(ms) || ms <= 0) return null;
  const minutes = Math.max(1, Math.round(ms / 60_000));
  if (minutes % 60 === 0) {
    const hours = minutes / 60;
    return `${hours} ${hours === 1 ? 'hour' : 'hours'}`;
  }
  return `${minutes} ${minutes === 1 ? 'minute' : 'minutes'}`;
};

const MAX_NOTES = 3;
type Loaded = { rows: SreRankedChange[]; window: string | null; notes: string[] };

/** The rows and window of a reply, or null when the reply is not the expected shape (shown as a failed load). */
const loadedOf = (reply: unknown): Loaded | null => {
  const r = reply as Partial<SreIncidentChangesReply> | null;
  if (!r || !Array.isArray(r.changes)) return null;
  const notes = Array.isArray(r.notes)
    ? r.notes.filter((n): n is string => typeof n === 'string' && n.trim() !== '').slice(0, MAX_NOTES)
    : [];
  return { rows: (r.changes as SreRankedChange[]).slice(0, MAX_ROWS), window: lookbackText(r.from, r.firstAlertAt), notes };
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
 * They are candidates, not conclusions. A failed or unexpected reply shows an error, never "no changes": the empty
 * state (with the hint to send deploys from CI) is only for a reply that really has none, over the window it names.
 */
export const SreIncidentChanges: React.FC<{ incidentId: number | string }> = ({ incidentId }) => {
  // undefined while loading, null after a failed or unexpected reply.
  const [loaded, setLoaded] = useState<Loaded | null | undefined>(undefined);

  useEffect(() => {
    let live = true;
    setLoaded(undefined);
    fetchIncidentChanges(incidentId)
      .then((reply) => { if (live) setLoaded(loadedOf(reply)); })
      .catch(() => { if (live) setLoaded(null); });
    return () => { live = false; };
  }, [incidentId]);

  return (
    <section className="xp-card min-w-0" aria-label="Changes before this incident">
      <h2>Changes before this incident</h2>
      <p className="xp-muted xp-t-sm">Ranked by time, scope and kind. These are candidates, not conclusions.</p>
      <div className="mt-2">
        {loaded === undefined ? (
          <SkeletonBlock height={64} label="Loading changes" />
        ) : loaded === null ? (
          <div className="xp-banner xp-banner--crit" role="status" data-testid="sre-changes-error">
            Changes could not be loaded. Try again in a moment.
          </div>
        ) : (
          <>
            {loaded.notes.map((n) => (
              <div key={n} className="xp-banner xp-banner--warn mb-2" role="status" data-testid="sre-changes-note">{n}</div>
            ))}
            {loaded.rows.length > 0 ? (
              <ul className="divide-y divide-[var(--xp-line)]" aria-label="Ranked changes">
                {loaded.rows.map((c) => <ChangeRow key={c.changeId} change={c} />)}
              </ul>
            ) : (
              <EmptyState
                title={loaded.window
                  ? `No deploys or changes were recorded in the ${loaded.window} before this incident.`
                  : 'No deploys or changes were recorded before this incident.'}
                body="Send deploy events from your CI pipeline to see them here (Setup > Sources)."
              />
            )}
          </>
        )}
      </div>
    </section>
  );
};

export default SreIncidentChanges;
