import React, { useCallback, useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import '../../styles/xampulse.css';
import XamAiMark from '../../components/XamAI/XamAiMark';
import { useTheme } from '../../contexts/ThemeContext';
import { fetchSreIncident, investigateAgain, isInProgress, SreIncident, SreInvestigation, SreSecurityFinding } from './sreApi';
import { ErrorState, SkeletonBlock, TonePill } from '../../components/XamPulse/ui/ui';
import { formatTime, severityTone, StateChip } from './SreBits';
import { serviceName } from '../../components/XamAI/agentTrace';
import { useOptionalTopbarDispatch } from '../../contexts/TopbarContext';
import { useXpAccounts } from '../../hooks/xampulse/useXamPulseQueries';
import { HostList, IncidentActions } from './SreActions';
import { SreIncidentSignals } from './SreIncidentSignals';
import { ageText, ec2StatusLines, investigationStatus, isSecurityIncident, nextStep, parseEvidence, progressSteps, SrePlaybook, StepStatus } from './sreModel';
import { FoldedTimeline } from './SreTimeline';
import { SreIncidentBrief } from './SreIncidentBrief';
import { SreIncidentKnowledge, useIncidentKnowledge } from './SreIncidentKnowledge';
import { SreIncidentChanges } from './SreIncidentChanges';
import { RESPOND_INCIDENTS_TITLE } from '../../constants/xampulseNav';
import { SreIncidentSecurity } from './SreIncidentSecurity';

const POLL_MS = 5_000;

const STEP_TEXT: Record<StepStatus, string> = { done: 'done', current: 'current', todo: 'not started', unavailable: 'not available yet' };

/** Friendly names for the investigation's tools, shown as the sources it checked. */
const TOOL_LABELS: Record<string, string> = {
  get_incident: 'Incident and timeline',
  get_host_metrics: 'Host metrics',
  search_logs: 'Warning and error logs',
  get_log_patterns: 'Log patterns',
  get_similar_incidents: 'Similar incidents',
  search_runbooks: 'Runbooks',
  get_ec2_status: 'EC2 status',
  get_recent_changes: 'Recent changes',
  get_security_findings: 'Security findings',
  get_cloudtrail_activity: 'CloudTrail activity',
  get_identity: 'Identity and permissions',
  get_exposure: 'Internet exposure',
  search_security_logs: 'Login, sudo and account logs',
};

/**
 * One incident and XamAI's investigation of it. The investigation only reads and explains; the incident actions
 * (acknowledge, snooze, resolve, comment) are XamPulse's own and go through its access checks.
 */
const SreIncidentDetailPage: React.FC = () => {
  const { id = '' } = useParams<{ id: string }>();
  const { theme } = useTheme();
  const dark = theme === 'dark';
  const [incident, setIncident] = useState<SreIncident | null>(null);
  const [inv, setInv] = useState<SreInvestigation | null>(null);
  const [hostNames, setHostNames] = useState<Record<string, string> | undefined>(undefined);
  const [securityFindings, setSecurityFindings] = useState<SreSecurityFinding[]>([]);
  const [playbook, setPlaybook] = useState<SrePlaybook[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [requesting, setRequesting] = useState(false);
  const topbar = useOptionalTopbarDispatch();
  const { data: xpAccounts } = useXpAccounts();
  const knowledge = useIncidentKnowledge(id, incident?.state);

  const load = useCallback(async () => {
    try {
      const data = await fetchSreIncident(id);
      setIncident(data.incident);
      setInv(data.investigation);
      setHostNames(data.hostNames);
      setSecurityFindings(data.security?.findings ?? []);
      setPlaybook(data.playbook ?? []);
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load the incident');
    }
  }, [id]);

  useEffect(() => {
    void load();
  }, [load]);

  const title = incident?.title;
  // Titled by the incident; the group it sits in (Respond › Incidents) is the breadcrumb under it.
  useEffect(() => {
    topbar?.setTitle(title ?? RESPOND_INCIDENTS_TITLE);
    topbar?.setSubtitle(RESPOND_INCIDENTS_TITLE);
    return () => {
      topbar?.setTitle(null);
      topbar?.setSubtitle(null);
    };
  }, [title, topbar]);

  const busy = incident != null && incident.state !== 'RESOLVED' ? isInProgress(inv) : inv?.status === 'PENDING' || inv?.status === 'RUNNING';
  useEffect(() => {
    if (!busy) return;
    const t = setInterval(() => void load(), POLL_MS);
    return () => clearInterval(t);
  }, [busy, load]);

  const again = async () => {
    setRequesting(true);
    try {
      await investigateAgain(id);
      await load();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not start the investigation');
    } finally {
      setRequesting(false);
    }
  };

  if (error && !incident) {
    return (
      <div className="xp-root xp-sre" data-theme={dark ? 'dark' : 'light'}>
        <main className="xp-main">
          <Link to="/sre" className="xp-link xp-muted xp-t-sm xp-sre__back">&larr; {RESPOND_INCIDENTS_TITLE}</Link>
          <ErrorState error={new Error(error)} title="" onRetry={() => void load()} />
        </main>
      </div>
    );
  }
  if (!incident) {
    return (
      <div className="xp-root xp-sre" data-theme={dark ? 'dark' : 'light'}>
        <main className="xp-main">
          <SkeletonBlock height={160} label="Loading incident" />
        </main>
      </div>
    );
  }

  const resolved = incident.state === 'RESOLVED';
  const status = investigationStatus(inv, resolved);
  const evidence = parseEvidence(inv?.report);
  const ec2Lines = ec2StatusLines(incident.timeline);
  const accountName = xpAccounts?.find((a) => a.cloudAccountId === incident.accountId)?.name ?? `Account ${incident.accountId}`;

  return (
    <div className="xp-root xp-sre" data-theme={dark ? 'dark' : 'light'}>
      <main className="xp-main">
        <Link to="/sre" className="xp-link xp-muted xp-t-sm xp-sre__back">&larr; {RESPOND_INCIDENTS_TITLE}</Link>

        <header className="xp-card" data-testid="sre-incident-header">
          <div className="xp-row">
            <TonePill tone={severityTone(incident.severity)}>{incident.severity}</TonePill>
            <StateChip state={incident.state} />
          </div>
          <h1 className="xp-h1 xp-sre__title">{incident.title}</h1>
          <HostList ids={incident.instanceIds} names={hostNames} muted="xp-muted" className="xp-sub" />
          <p className="xp-sub">
            Owner: {incident.ackBy || 'Unassigned'} · {ageText(incident, Date.now())} · opened {formatTime(incident.openedAt)} · Account: {accountName}
          </p>
          <div className="xp-sre__divider">
            <IncidentActions incident={incident} onChanged={load} />
          </div>
        </header>

        <section aria-label="Next step" className="xp-card">
          <div className="xp-eyebrow">Next step</div>
          <p className="xp-sre__answer">{nextStep(incident, inv)}</p>
          {ec2Lines.length > 0 && (
            <div className="xp-sre__block" data-testid="sre-ec2-status">
              <div className="xp-eyebrow">EC2 status</div>
              {ec2Lines.map((line) => <p key={line} className="xp-t-md">{line}</p>)}
            </div>
          )}
        </section>

        {!isSecurityIncident(incident) && <SreIncidentBrief incident={incident} inv={inv} playbook={playbook} />}

        <ol aria-label="Progress" className="xp-progress">
          {progressSteps(incident, inv, knowledge.entry).map((step) => (
            <li key={step.id} data-status={step.status} aria-label={`${step.label}: ${STEP_TEXT[step.status]}`}>
              <div className="font-medium">{step.label}</div>
              <div className="xp-t-xs">{STEP_TEXT[step.status]}</div>
            </li>
          ))}
        </ol>
        <SreIncidentKnowledge knowledge={knowledge} resolved={resolved} />
        <SreIncidentChanges incidentId={incident.id} />
        {isSecurityIncident(incident) && <SreIncidentSecurity findings={securityFindings} report={inv?.report} />}

        {/* Signals span the full width above; the investigation and the timeline sit side by side below it. */}
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-4 items-start">
          <section className="xp-card min-w-0 order-2 lg:order-3" aria-label="Timeline">
            <h2>Timeline</h2>
            <div className="mt-2">
              <div className="max-h-[640px] overflow-y-auto pr-1">
                <FoldedTimeline entries={incident.timeline} />
              </div>
            </div>
          </section>

          <section className="xp-card min-w-0 order-1 lg:order-2" aria-label="Investigation">
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div>
                <h2 className="xp-sre-ai"><XamAiMark size={15} /> XamAI investigation</h2>
                <div className="xp-muted xp-t-sm">
                  {status.label}{status.at ? ` · ${formatTime(status.at)}` : ''}
                </div>
              </div>
              <button
                type="button"
                onClick={() => void again()}
                disabled={requesting}
                className="xp-btn"
              >
                {inv ? 'Investigate again' : 'Investigate'}
              </button>
            </div>

            {!inv && resolved && (
              <p className="mt-3 xp-t-md xp-muted">
                This incident was resolved before XamAI looked at it. Use Investigate to run one now.
              </p>
            )}
            {((!inv && !resolved) || inv?.status === 'PENDING' || inv?.status === 'RUNNING') && (
              <p className="mt-3 xp-t-md xp-muted">
                XamAI is reading this incident's metrics, logs and history. This usually takes under a minute.
              </p>
            )}
            {inv && (inv.status === 'FAILED' || inv.status === 'SKIPPED') && inv.error && (
              <p className="mt-3 xp-t-md xp-muted">{inv.error}</p>
            )}

            {inv?.probableCause && isSecurityIncident(incident) && (
              <div className="mt-3">
                <div className="xp-muted xp-t-sm">Probable cause</div>
                <div className="xp-sre__cause">{inv.probableCause}</div>
                {inv.confidence && <div className="xp-muted xp-t-sm">Confidence: {inv.confidence.toLowerCase()}</div>}
              </div>
            )}

            {inv?.probableCause && !isSecurityIncident(incident) && (
              <p className="mt-3 xp-t-sm xp-muted">The cause and fix steps are at the top of this page.</p>
            )}
            {evidence.length > 0 && (
              <div className="mt-3 xp-t-md">
                <div className="xp-muted xp-t-sm">Evidence</div>
                <ul className="mt-1 list-disc pl-5 space-y-1" aria-label="Top evidence">
                  {evidence.slice(0, 3).map((e, i) => <li key={i}>{e}</li>)}
                </ul>
                {evidence.length > 3 && (
                  <details className="mt-1">
                    <summary className="cursor-pointer xp-link xp-t-sm">{evidence.length - 3} more</summary>
                    <ul className="mt-1 list-disc pl-5 space-y-1">
                      {evidence.slice(3).map((e, i) => <li key={i}>{e}</li>)}
                    </ul>
                  </details>
                )}
              </div>
            )}

            {inv?.report && (
              <details className="mt-3">
                <summary className="cursor-pointer xp-link xp-t-sm">Full report</summary>
                <div className="mt-2 xp-t-md leading-relaxed whitespace-pre-wrap">{inv.report}</div>
              </details>
            )}

            {inv?.sources && inv.sources.length > 0 && (
              <div className="xp-sre__divider xp-t-sm">
                <div className="xp-muted">Runbooks</div>
                <ul className="mt-1 list-disc pl-5">
                  {inv.sources.map((s) => (
                    <li key={s.source || `${s.title}#${s.section}`} title={s.source}>
                      {s.title} <span className="xp-muted">&rsaquo; {s.section}</span>
                    </li>
                  ))}
                </ul>
              </div>
            )}

            {inv?.steps && inv.steps.length > 0 && (
              <details className="mt-3 xp-t-sm xp-muted">
                <summary className="cursor-pointer xp-link">Checked {inv.steps.length} {inv.steps.length === 1 ? 'source' : 'sources'}</summary>
                <ol className="mt-1 list-decimal pl-5">
                  {inv.steps.map((s, i) => (
                    <li key={i}>
                      {TOOL_LABELS[s.tool] ?? s.tool}
                      {s.withheld && <span className="xp-warn-text"> (withheld for safety)</span>}
                    </li>
                  ))}
                </ol>
              </details>
            )}

            {inv?.protection && <div className="mt-3 xp-t-xs xp-muted">Screened by {inv.protection}</div>}
            {serviceName(inv?.trace) && (
              <div className="mt-1 xp-t-xs tabular-nums xp-muted" data-testid="sre-trace">
                {serviceName(inv?.trace)}
              </div>
            )}
          </section>

          <section className="xp-card min-w-0 order-3 lg:order-1 lg:col-span-2" aria-label="Signals">
            <h2>Signals</h2>
            <p className="xp-muted xp-t-sm">From 30 minutes before the incident opened to 15 minutes after it closed, or to now while it is open (7 days at most).</p>
            <div className="mt-2">
              <SreIncidentSignals incident={incident} hostNames={hostNames} dark={dark} />
            </div>
          </section>
        </div>
      </main>
    </div>
  );
};

export default SreIncidentDetailPage;
