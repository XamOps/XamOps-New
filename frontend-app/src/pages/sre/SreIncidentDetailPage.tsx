import React, { useCallback, useEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useTheme } from '../../contexts/ThemeContext';
import { fetchSreIncident, investigateAgain, isInProgress, SreIncident, SreInvestigation } from './sreApi';
import { formatTime, InvestigationBadge, Pill, severityClass } from './SreBits';
import { formatTrace } from '../../components/AgentChat/agentTrace';
import { HostList, IncidentActions } from './SreActions';

const POLL_MS = 5_000;

/** Friendly names for the investigation's tools, shown as the sources it checked. */
const TOOL_LABELS: Record<string, string> = {
  get_incident: 'Incident and timeline',
  get_host_metrics: 'Host metrics',
  search_logs: 'Warning and error logs',
  get_log_patterns: 'Log patterns',
  get_similar_incidents: 'Similar incidents',
  search_runbooks: 'Runbooks',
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

  if (error && !incident) {
    return (
      <main className="flex-1 px-6 pt-4 pb-6">
        <Link to="/sre" className={`text-[13px] ${muted}`}>&larr; Incidents</Link>
        <p className={`mt-4 text-[13px] ${dark ? 'text-red-300' : 'text-red-700'}`}>{error}</p>
      </main>
    );
  }
  if (!incident) {
    return <main className={`flex-1 px-6 pt-4 pb-6 text-[13px] ${muted}`}>Loading…</main>;
  }

  return (
    <main className="flex-1 px-6 pt-4 pb-6 space-y-4">
      <Link to="/sre" className={`text-[13px] ${muted}`}>&larr; Incidents</Link>

      <header className="flex items-start justify-between gap-4">
        <div>
          <div className="flex items-center gap-2">
            <Pill className={severityClass(incident.severity, dark)}>{incident.severity}</Pill>
            <span className={`text-[12px] ${muted}`}>{incident.state.toLowerCase()} · opened {formatTime(incident.openedAt)}</span>
          </div>
          <h1 className={`mt-1 text-[18px] font-semibold ${ink}`}>{incident.title}</h1>
          <HostList ids={incident.instanceIds} names={hostNames} muted={muted} className={`text-[13px] ${ink}`} />
          {incident.ackBy && <p className={`text-[12px] ${muted}`}>Acknowledged by {incident.ackBy}</p>}
        </div>
        <button
          type="button"
          onClick={() => void again()}
          disabled={requesting}
          className={`px-3 py-1.5 rounded-lg border text-[13px] whitespace-nowrap ${card} ${ink} disabled:opacity-50`}
        >
          {inv ? 'Investigate again' : 'Investigate'}
        </button>
      </header>

      <IncidentActions incident={incident} dark={dark} onChanged={load} />

      <section className={`rounded-xl border p-5 ${card}`} aria-label="Investigation">
        <div className="flex items-center justify-between">
          <h2 className={`text-[14px] font-semibold ${ink}`}>Investigation</h2>
          <InvestigationBadge inv={inv} dark={dark} resolved={incident.state === 'RESOLVED'} />
        </div>

        {!inv && incident.state === 'RESOLVED' && (
          <p className={`mt-3 text-[13px] ${muted}`}>
            This incident was resolved before XamAI looked at it. Use Investigate to run one now.
          </p>
        )}
        {((!inv && incident.state !== 'RESOLVED') || inv?.status === 'PENDING' || inv?.status === 'RUNNING') && (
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
          </div>
        )}

        {inv?.report && (
          <div className={`mt-4 text-[13px] leading-relaxed whitespace-pre-wrap ${ink}`}>{inv.report}</div>
        )}

        {inv?.sources && inv.sources.length > 0 && (
          <div className={`mt-4 pt-3 border-t text-[12px] ${dark ? 'border-[rgba(255,255,255,0.08)]' : 'border-[rgba(0,0,0,0.08)]'}`}>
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
        {formatTrace(inv?.trace) && (
          <div className={`mt-1 text-[11px] tabular-nums ${muted}`} data-testid="sre-trace">
            {formatTrace(inv?.trace)}
          </div>
        )}
      </section>

      {incident.timeline && incident.timeline.length > 0 && (
        <section className={`rounded-xl border p-5 ${card}`} aria-label="Timeline">
          <h2 className={`text-[14px] font-semibold ${ink}`}>Timeline</h2>
          <ol className="mt-2 space-y-1.5 text-[13px]">
            {incident.timeline.map((t, i) => (
              <li key={i} className="flex gap-3">
                <span className={`whitespace-nowrap ${muted}`}>{formatTime(t.ts)}</span>
                <span className={`uppercase text-[11px] pt-0.5 ${muted}`}>{t.kind}</span>
                <span className={ink}>{t.text}</span>
              </li>
            ))}
          </ol>
        </section>
      )}
    </main>
  );
};

export default SreIncidentDetailPage;
