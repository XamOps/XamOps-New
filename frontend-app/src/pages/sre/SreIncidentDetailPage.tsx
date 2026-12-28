import React, { useCallback, useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useTheme } from '../../contexts/ThemeContext';
import { fetchSreIncident, investigateAgain, isInProgress, SreIncident, SreInvestigation } from './sreApi';
import { TonePill } from '../../components/XamPulse/ui/ui';
import { formatTime, severityTone, StateChip } from './SreBits';
import { serviceName } from '../../components/XamAI/agentTrace';
import { useOptionalTopbarDispatch } from '../../contexts/TopbarContext';
import { useXpAccounts } from '../../hooks/xampulse/useXamPulseQueries';
import { HostList, IncidentActions } from './SreActions';
import { SreIncidentSignals } from './SreIncidentSignals';
import { ageText, ec2StatusLines, investigationStatus, nextStep, parseEvidence, progressSteps, StepStatus } from './sreModel';
import { FoldedTimeline } from './SreTimeline';
import { RESPOND_INCIDENTS_TITLE } from '../../constants/xampulseNav';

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
  const [error, setError] = useState<string | null>(null);
  const [requesting, setRequesting] = useState(false);
  const topbar = useOptionalTopbarDispatch();
  const { data: xpAccounts } = useXpAccounts();

  const load = useCallback(async () => {
    try {
      const data = await fetchSreIncident(id);
      setIncident(data.incident);
      setInv(data.investigation);
      setHostNames(data.hostNames);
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

  const card = dark ? 'bg-[#0b1220] border-[rgba(255,255,255,0.1)]' : 'bg-white border-[rgba(0,0,0,0.12)]';
  const ink = dark ? 'text-[rgba(255,255,255,0.9)]' : 'text-[rgba(0,0,0,0.88)]';
  const muted = dark ? 'text-[rgba(255,255,255,0.55)]' : 'text-[rgba(0,0,0,0.5)]';
  const rule = dark ? 'border-[rgba(255,255,255,0.08)]' : 'border-[rgba(0,0,0,0.08)]';

  if (error && !incident) {
    return (
      <main className="flex-1 px-6 pt-4 pb-6">
        <Link to="/sre" className={`text-[13px] ${muted}`}>&larr; {RESPOND_INCIDENTS_TITLE}</Link>
        <p className={`mt-4 text-[13px] ${dark ? 'text-red-300' : 'text-red-700'}`}>{error}</p>
      </main>
    );
  }
  if (!incident) {
    return <main className={`flex-1 px-6 pt-4 pb-6 text-[13px] ${muted}`}>Loading…</main>;
  }

  const resolved = incident.state === 'RESOLVED';
  const status = investigationStatus(inv, resolved);
  const evidence = parseEvidence(inv?.report);
  const ec2Lines = ec2StatusLines(incident.timeline);
  const accountName = xpAccounts?.find((a) => a.cloudAccountId === incident.accountId)?.name ?? `Account ${incident.accountId}`;
  const stepClass = (st: StepStatus): string => {
    if (st === 'done') return dark ? 'border-green-700 text-green-300 bg-[#0d2018]' : 'border-green-300 text-green-800 bg-green-50';
    if (st === 'current') return dark ? 'border-blue-700 text-blue-300 bg-[#0d1a33]' : 'border-blue-300 text-blue-800 bg-blue-50';
    if (st === 'unavailable') return `border-dashed ${dark ? 'border-[rgba(255,255,255,0.2)] bg-[#0b1220]' : 'border-[rgba(0,0,0,0.2)] bg-white'} ${muted}`;
    return `${dark ? 'border-[rgba(255,255,255,0.15)] bg-[#0b1220]' : 'border-[rgba(0,0,0,0.12)] bg-white'} ${muted}`;
  };

  return (
    <main className="flex-1 px-6 pt-4 pb-6 space-y-4">
      <Link to="/sre" className={`text-[13px] ${muted}`}>&larr; {RESPOND_INCIDENTS_TITLE}</Link>

      <header className={`rounded-xl border p-5 ${card}`} data-testid="sre-incident-header">
        <div className="flex flex-wrap items-center gap-2">
          <TonePill tone={severityTone(incident.severity)}>{incident.severity}</TonePill>
          <StateChip state={incident.state} dark={dark} />
        </div>
        <h1 className={`mt-2 text-[18px] font-semibold ${ink}`}>{incident.title}</h1>
        <HostList ids={incident.instanceIds} names={hostNames} muted={muted} className={`text-[13px] ${ink}`} />
        <p className={`mt-1 text-[12px] ${muted}`}>
          Owner: {incident.ackBy || 'Unassigned'} · {ageText(incident, Date.now())} · opened {formatTime(incident.openedAt)} · Account: {accountName}
        </p>
        <div className={`mt-3 pt-3 border-t ${rule}`}>
          <IncidentActions incident={incident} dark={dark} onChanged={load} />
        </div>
      </header>

      <section aria-label="Next step" className={`rounded-xl border px-5 py-3 ${card}`}>
        <div className={`text-[12px] ${muted}`}>Next step</div>
        <p className={`text-[14px] font-medium ${ink}`}>{nextStep(incident, inv)}</p>
        {ec2Lines.length > 0 && (
          <div className="mt-2" data-testid="sre-ec2-status">
            <div className={`text-[12px] ${muted}`}>EC2 status</div>
            {ec2Lines.map((line) => <p key={line} className={`text-[13px] ${ink}`}>{line}</p>)}
          </div>
        )}
      </section>

      <ol aria-label="Progress" className="flex flex-wrap gap-2">
        {progressSteps(incident, inv).map((step) => (
          <li
            key={step.id}
            aria-label={`${step.label}: ${STEP_TEXT[step.status]}`}
            className={`flex-1 min-w-[110px] rounded-lg border px-3 py-2 text-[12px] ${stepClass(step.status)}`}
          >
            <div className="font-medium">{step.label}</div>
            <div className="text-[11px] opacity-80">{STEP_TEXT[step.status]}</div>
          </li>
        ))}
      </ol>

      {/* Signals span the full width above; the investigation and the timeline sit side by side below it. */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4 items-start">
        <section className={`min-w-0 order-2 lg:order-3 rounded-xl border p-5 ${card}`} aria-label="Timeline">
          <h2 className={`text-[14px] font-semibold ${ink}`}>Timeline</h2>
          <div className="mt-2">
            <div className="max-h-[640px] overflow-y-auto pr-1">
              <FoldedTimeline entries={incident.timeline} dark={dark} />
            </div>
          </div>
        </section>

        <section className={`min-w-0 order-1 lg:order-2 rounded-xl border p-5 ${card}`} aria-label="Investigation">
          <div className="flex flex-wrap items-start justify-between gap-2">
            <div>
              <h2 className={`text-[14px] font-semibold ${ink}`}>XamAI investigation</h2>
              <div className={`text-[12px] ${muted}`}>
                {status.label}{status.at ? ` · ${formatTime(status.at)}` : ''}
              </div>
            </div>
            <button
              type="button"
              onClick={() => void again()}
              disabled={requesting}
              className={`px-3 py-1.5 rounded-lg border text-[13px] whitespace-nowrap ${card} ${ink} disabled:opacity-50`}
            >
              {inv ? 'Investigate again' : 'Investigate'}
            </button>
          </div>

          {!inv && resolved && (
            <p className={`mt-3 text-[13px] ${muted}`}>
              This incident was resolved before XamAI looked at it. Use Investigate to run one now.
            </p>
          )}
          {((!inv && !resolved) || inv?.status === 'PENDING' || inv?.status === 'RUNNING') && (
            <p className={`mt-3 text-[13px] ${muted}`}>
              XamAI is reading this incident's metrics, logs and history. This usually takes under a minute.
            </p>
          )}
          {inv && (inv.status === 'FAILED' || inv.status === 'SKIPPED') && inv.error && (
            <p className={`mt-3 text-[13px] ${muted}`}>{inv.error}</p>
          )}

          {inv?.probableCause && (
            <div className="mt-3">
              <div className={`text-[12px] ${muted}`}>Probable cause</div>
              <div className={`text-[15px] font-medium ${ink}`}>{inv.probableCause}</div>
              {inv.confidence && <div className={`text-[12px] ${muted}`}>Confidence: {inv.confidence.toLowerCase()}</div>}
            </div>
          )}

          {evidence.length > 0 && (
            <div className="mt-3 text-[13px]">
              <div className={`text-[12px] ${muted}`}>Evidence</div>
              <ul className={`mt-1 list-disc pl-5 space-y-1 ${ink}`} aria-label="Top evidence">
                {evidence.slice(0, 3).map((e, i) => <li key={i}>{e}</li>)}
              </ul>
              {evidence.length > 3 && (
                <details className="mt-1">
                  <summary className={`cursor-pointer text-[12px] ${muted}`}>{evidence.length - 3} more</summary>
                  <ul className={`mt-1 list-disc pl-5 space-y-1 ${ink}`}>
                    {evidence.slice(3).map((e, i) => <li key={i}>{e}</li>)}
                  </ul>
                </details>
              )}
            </div>
          )}

          {inv?.report && (
            <details className="mt-3">
              <summary className={`cursor-pointer text-[12px] ${muted}`}>Full report</summary>
              <div className={`mt-2 text-[13px] leading-relaxed whitespace-pre-wrap ${ink}`}>{inv.report}</div>
            </details>
          )}

          {inv?.sources && inv.sources.length > 0 && (
            <div className={`mt-4 pt-3 border-t text-[12px] ${rule}`}>
              <div className={muted}>Runbooks</div>
              <ul className={`mt-1 list-disc pl-5 ${ink}`}>
                {inv.sources.map((s) => (
                  <li key={s.source || `${s.title}#${s.section}`} title={s.source}>
                    {s.title} <span className={muted}>&rsaquo; {s.section}</span>
                  </li>
                ))}
              </ul>
            </div>
          )}

          {inv?.steps && inv.steps.length > 0 && (
            <details className={`mt-3 text-[12px] ${muted}`}>
              <summary className="cursor-pointer">Checked {inv.steps.length} {inv.steps.length === 1 ? 'source' : 'sources'}</summary>
              <ol className="mt-1 list-decimal pl-5">
                {inv.steps.map((s, i) => (
                  <li key={i}>
                    {TOOL_LABELS[s.tool] ?? s.tool}
                    {s.withheld && <span className={dark ? 'text-amber-300' : 'text-amber-700'}> (withheld for safety)</span>}
                  </li>
                ))}
              </ol>
            </details>
          )}

          {inv?.protection && <div className={`mt-3 text-[11px] ${muted}`}>Screened by {inv.protection}</div>}
          {serviceName(inv?.trace) && (
            <div className={`mt-1 text-[11px] tabular-nums ${muted}`} data-testid="sre-trace">
              {serviceName(inv?.trace)}
            </div>
          )}
        </section>

        <section className={`min-w-0 order-3 lg:order-1 lg:col-span-2 rounded-xl border p-5 ${card}`} aria-label="Signals">
          <h2 className={`text-[14px] font-semibold ${ink}`}>Signals</h2>
          <p className={`text-[12px] ${muted}`}>From 30 minutes before the incident opened to 15 minutes after it closed, or to now while it is open (7 days at most).</p>
          <div className="mt-2">
            <SreIncidentSignals incident={incident} hostNames={hostNames} dark={dark} />
          </div>
        </section>
      </div>
    </main>
  );
};

export default SreIncidentDetailPage;
