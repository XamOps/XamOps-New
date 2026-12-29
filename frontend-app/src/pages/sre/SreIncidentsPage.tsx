import React, { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import '../../styles/xampulse.css';
import { xamPulsePath } from '../../constants/xampulseTabs';
import { useAccounts } from '../../contexts/AccountContext';
import { useOptionalTopbarDispatch } from '../../contexts/TopbarContext';
import { useTheme } from '../../contexts/ThemeContext';
import { useIncident, useXpAccounts } from '../../hooks/xampulse/useXamPulseQueries';
import { actionError, fetchSreIncidents, incidentAction, isInProgress, SreIncident, SreIncidentList, SreIncidentVerb } from './sreApi';
import { confirmResolve, HostList } from './SreActions';
import XamAiMark from '../../components/XamAI/XamAiMark';
import { Card, EmptyState, ErrorState, PageHead, SkeletonBlock, TonePill } from '../../components/XamPulse/ui/ui';
import { InvestigationBadge, severityTone, StateChip } from './SreBits';
import { ACTIVE_STATES, ageText, isSecurityIncident } from './sreModel';
import { FoldedTimeline } from './SreTimeline';
import { RESPOND_INCIDENTS_TITLE } from '../../constants/xampulseNav';

const STATES: { id: string | null; label: string }[] = [
  { id: ACTIVE_STATES, label: 'Unresolved' },
  { id: null, label: 'All' },
  { id: 'OPEN', label: 'Open' },
  { id: 'ACKED', label: 'Acknowledged' },
  { id: 'RESOLVED', label: 'Resolved' },
];

/** The incident type filter: every incident, or only those a security finding opened (sent as origin). */
const TYPES: { id: string | null; label: string }[] = [
  { id: null, label: 'All types' },
  { id: 'SECURITY', label: 'Security' },
];

/** Refresh while any investigation on the page is queued or running. */
const POLL_MS = 10_000;

/** An expanded row: the incident's latest events, from the XamPulse incident endpoint (which queues no investigation). */
const RecentEvents: React.FC<{ id: number }> = ({ id }) => {
  const { data, isLoading, error } = useIncident(id);
  if (error) return <ErrorState error={error} title="Could not load events:" compact />;
  if (isLoading || !data) return <SkeletonBlock height={60} label="Loading events" />;
  return <FoldedTimeline entries={data.timeline} limit={5} />;
};

/**
 * SRE: XamPulse incidents for the selected account, each with XamAI's automatic, read-only investigation.
 * Rows can be acknowledged or resolved here, or expanded to show their latest events; the incident page also
 * snoozes and takes comments.
 */
const SreIncidentsPage: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  const accountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : null;
  const { theme } = useTheme();
  const dark = theme === 'dark';
  const navigate = useNavigate();
  const topbar = useOptionalTopbarDispatch();
  const { data: xpAccounts } = useXpAccounts();
  const [state, setState] = useState<string | null>(ACTIVE_STATES);
  const [origin, setOrigin] = useState<string | null>(null);
  const [data, setData] = useState<SreIncidentList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [acting, setActing] = useState<number | null>(null);
  const [expanded, setExpanded] = useState<Set<number>>(() => new Set());
  const now = Date.now();

  useEffect(() => {
    topbar?.setTitle(RESPOND_INCIDENTS_TITLE);
    return () => topbar?.setTitle(null);
  }, [topbar]);

  const load = useCallback(async (quiet = false) => {
    if (!accountId) return;
    if (!quiet) setLoading(true);
    try {
      setData(await fetchSreIncidents(accountId, state, 0, origin));
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load incidents');
    } finally {
      if (!quiet) setLoading(false);
    }
  }, [accountId, state, origin]);

  useEffect(() => {
    void load();
  }, [load]);

  const busy = data?.items.some((r) => r.incident.state !== 'RESOLVED' && isInProgress(r.investigation)) ?? false;
  useEffect(() => {
    if (!busy) return;
    const t = setInterval(() => void load(true), POLL_MS);
    return () => clearInterval(t);
  }, [busy, load]);

  const accountName = (id: number): string => xpAccounts?.find((a) => a.cloudAccountId === id)?.name ?? `Account ${id}`;

  const toggle = (e: React.MouseEvent, id: number) => {
    e.stopPropagation();
    setExpanded((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  };

  const act = async (e: React.MouseEvent, incident: SreIncident, verb: SreIncidentVerb) => {
    e.stopPropagation();
    if (verb === 'resolve' && !confirmResolve(incident)) return;
    setActing(incident.id);
    try {
      await incidentAction(incident.id, verb);
      await load(true);
    } catch (err) {
      setError(actionError(err, 'The action did not go through'));
    } finally {
      setActing(null);
    }
  };

  return (
    <div className="xp-root xp-sre" data-theme={dark ? 'dark' : 'light'}>
      <main className="xp-main">
        <PageHead
          sub={<>XamAI investigates each XamPulse incident when it opens: probable cause, evidence and runbooks. Acknowledge or resolve an incident here, or open it to snooze and comment.</>}
          actions={(
            <>
              <button
                type="button"
                onClick={() => void load()}
                className="xp-btn"
                disabled={!accountId || loading}
              >
                Refresh
              </button>
              <Link to="/sre/incidents/knowledge" className="xp-btn">Knowledge</Link>
            </>
          )}
        />

        <div className="xp-seg" role="tablist" aria-label="Incident state">
          {STATES.map((s) => (
            <button
              key={s.label}
              type="button"
              role="tab"
              aria-selected={state === s.id}
              onClick={() => setState(s.id)}
            >
              {s.label}
            </button>
          ))}
        </div>
        <div className="xp-seg" role="tablist" aria-label="Incident type">
          {TYPES.map((t) => (
            <button
              key={t.label}
              type="button"
              role="tab"
              aria-selected={origin === t.id}
              onClick={() => setOrigin(t.id)}
            >
              {t.label}
            </button>
          ))}
        </div>

        {!accountId && <p className="xp-muted">Select an account to see its incidents.</p>}
        {error && <ErrorState error={new Error(error)} title="" onRetry={() => void load()} compact />}
        {accountId && loading && !data && <SkeletonBlock height={160} label="Loading incidents" />}

        {accountId && data && (
          <Card>
            {data.items.length === 0 ? (
              <EmptyState
                title="No incidents"
                body={origin === 'SECURITY'
                  ? <>No security incidents for this account{state ? ' in this state' : ''}. Security incidents open when a security finding is reported.</>
                  : <>No incidents for this account{state ? ' in this state' : ''}. Incidents open when a XamPulse alert rule fires.</>}
                action={(
                  <Link to={xamPulsePath('alerts', '?view=rules')} className="xp-btn xp-btn--sm">
                    Set up alert rules
                  </Link>
                )}
              />
            ) : (
              <div className="xp-table-wrap">
                <table className="xp-table xp-sre-table">
                  <thead>
                    <tr>
                      <th>Incident</th>
                      <th>Severity</th>
                      <th>State</th>
                      <th>Owner</th>
                      <th>Account</th>
                      <th><span className="xp-sre-ai"><XamAiMark size={13} /> XamAI</span></th>
                      <th className="xp-num"><span className="xp-sr">Actions</span></th>
                    </tr>
                  </thead>
                  <tbody>
                    {data.items.map(({ incident, investigation, hostNames }) => (
                      <React.Fragment key={incident.id}>
                        <tr data-clickable="true" onClick={() => navigate(`/sre/incidents/${incident.id}`)}>
                          <td>
                            <span className="xp-cell-name xp-cell-clip" title={incident.title}>{incident.title}</span>
                            <HostList ids={incident.instanceIds} names={hostNames} muted="xp-muted" className="xp-cell-sub xp-cell-clip" />
                          </td>
                          <td>
                            <TonePill tone={severityTone(incident.severity)}>{incident.severity}</TonePill>
                            {isSecurityIncident(incident) && <> <TonePill tone="nodata">Security</TonePill></>}
                          </td>
                          <td>
                            <StateChip state={incident.state} />
                            <span className="xp-cell-sub">{ageText(incident, now)}</span>
                          </td>
                          <td className={incident.ackBy ? undefined : 'xp-muted'}>{incident.ackBy || 'Unassigned'}</td>
                          <td className="xp-muted">{accountName(incident.accountId)}</td>
                          <td>
                            <InvestigationBadge inv={investigation} resolved={incident.state === 'RESOLVED'} />
                            {investigation?.probableCause && (
                              <span className="xp-cell-sub xp-cell-clip" title={investigation.probableCause}>{investigation.probableCause}</span>
                            )}
                          </td>
                          <td className="xp-num xp-sre-table__actions">
                            {(incident.state === 'OPEN' || incident.state === 'SNOOZED') && (
                              <button type="button" className="xp-btn xp-btn--sm"
                                disabled={acting === incident.id} aria-label={`Acknowledge ${incident.title}`}
                                onClick={(e) => void act(e, incident, 'ack')}>
                                Acknowledge
                              </button>
                            )}
                            {incident.state !== 'RESOLVED' && (
                              <button type="button" className="xp-btn xp-btn--sm"
                                disabled={acting === incident.id} aria-label={`Resolve ${incident.title}`}
                                onClick={(e) => void act(e, incident, 'resolve')}>
                                Resolve
                              </button>
                            )}
                            <button type="button" className="xp-btn xp-btn--sm"
                              aria-expanded={expanded.has(incident.id)} aria-label={`Show events for ${incident.title}`}
                              onClick={(e) => toggle(e, incident.id)}>
                              Events
                            </button>
                          </td>
                        </tr>
                        {expanded.has(incident.id) && (
                          <tr className="xp-table__detail">
                            <td colSpan={7}>
                              <RecentEvents id={incident.id} />
                            </td>
                          </tr>
                        )}
                      </React.Fragment>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </Card>
        )}
      </main>
    </div>
  );
};

export default SreIncidentsPage;
