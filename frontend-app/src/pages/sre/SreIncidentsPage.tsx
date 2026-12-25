import React, { useCallback, useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { useAccounts } from '../../contexts/AccountContext';
import { useTheme } from '../../contexts/ThemeContext';
import { actionError, fetchSreIncidents, incidentAction, isInProgress, SreIncident, SreIncidentList, SreIncidentVerb } from './sreApi';
import { confirmResolve, HostList } from './SreActions';
import { formatTime, InvestigationBadge, Pill, severityClass } from './SreBits';

const STATES: { id: string | null; label: string }[] = [
  { id: null, label: 'All' },
  { id: 'OPEN', label: 'Open' },
  { id: 'ACKED', label: 'Acknowledged' },
  { id: 'RESOLVED', label: 'Resolved' },
];

/** Refresh while any investigation on the page is queued or running. */
const POLL_MS = 10_000;

/**
 * SRE: XamPulse incidents for the selected account, each with XamAI's automatic, read-only investigation.
 * Rows can be acknowledged or resolved here; the incident page also snoozes and takes comments.
 */
const SreIncidentsPage: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  const accountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : null;
  const { theme } = useTheme();
  const dark = theme === 'dark';
  const navigate = useNavigate();
  const [state, setState] = useState<string | null>(null);
  const [data, setData] = useState<SreIncidentList | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [loading, setLoading] = useState(false);
  const [acting, setActing] = useState<number | null>(null);

  const load = useCallback(async (quiet = false) => {
    if (!accountId) return;
    if (!quiet) setLoading(true);
    try {
      setData(await fetchSreIncidents(accountId, state));
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load incidents');
    } finally {
      if (!quiet) setLoading(false);
    }
  }, [accountId, state]);

  useEffect(() => {
    void load();
  }, [load]);

  const busy = data?.items.some((r) => r.incident.state !== 'RESOLVED' && isInProgress(r.investigation)) ?? false;
  useEffect(() => {
    if (!busy) return;
    const t = setInterval(() => void load(true), POLL_MS);
    return () => clearInterval(t);
  }, [busy, load]);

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

  const card = dark ? 'bg-[#0b1220] border-[rgba(255,255,255,0.1)]' : 'bg-white border-[rgba(0,0,0,0.12)]';
  const ink = dark ? 'text-[rgba(255,255,255,0.9)]' : 'text-[rgba(0,0,0,0.88)]';
  const muted = dark ? 'text-[rgba(255,255,255,0.55)]' : 'text-[rgba(0,0,0,0.5)]';
  const line = dark ? 'border-[rgba(255,255,255,0.08)]' : 'border-[rgba(0,0,0,0.08)]';

  return (
    <main className="flex-1 px-6 pt-4 pb-6 space-y-4">
      <header className="flex items-end justify-between">
        <div>
          <h1 className={`text-[18px] font-semibold ${ink}`}>Incidents</h1>
          <p className={`text-[13px] ${muted}`}>
            XamAI investigates each XamPulse incident when it opens: probable cause, evidence and runbooks. Acknowledge or resolve an incident here, or open it to snooze and comment.
          </p>
        </div>
        <button
          type="button"
          onClick={() => void load()}
          className={`px-3 py-1.5 rounded-lg border text-[13px] ${card} ${ink}`}
          disabled={!accountId || loading}
        >
          Refresh
        </button>
      </header>

      <div className="flex gap-1" role="tablist" aria-label="Incident state">
        {STATES.map((s) => (
          <button
            key={s.label}
            type="button"
            role="tab"
            aria-selected={state === s.id}
            onClick={() => setState(s.id)}
            className={`px-3 py-1 rounded-md text-[13px] ${state === s.id
              ? (dark ? 'bg-[rgba(255,255,255,0.12)] text-white' : 'bg-[rgba(0,0,0,0.08)] text-black')
              : muted}`}
          >
            {s.label}
          </button>
        ))}
      </div>

      {!accountId && <p className={`text-[13px] ${muted}`}>Select an account to see its incidents.</p>}
      {error && <p className={`text-[13px] ${dark ? 'text-red-300' : 'text-red-700'}`}>{error}</p>}

      {accountId && data && (
        <section className={`rounded-xl border ${card} overflow-hidden`}>
          {data.items.length === 0 ? (
            <p className={`p-8 text-center text-[13px] ${muted}`}>
              No incidents for this account{state ? ' in this state' : ''}. Incidents come from XamPulse alerts.
            </p>
          ) : (
            <table className="w-full text-[13px]">
              <thead>
                <tr className={`text-left ${muted} border-b ${line}`}>
                  <th className="px-4 py-2 font-medium">Severity</th>
                  <th className="px-4 py-2 font-medium">Incident</th>
                  <th className="px-4 py-2 font-medium">Opened</th>
                  <th className="px-4 py-2 font-medium">State</th>
                  <th className="px-4 py-2 font-medium">Probable cause</th>
                  <th className="px-4 py-2 font-medium"><span className="sr-only">Actions</span></th>
                </tr>
              </thead>
              <tbody>
                {data.items.map(({ incident, investigation, hostNames }) => (
                  <tr
                    key={incident.id}
                    onClick={() => navigate(`/sre/incidents/${incident.id}`)}
                    className={`cursor-pointer border-b last:border-b-0 ${line} ${dark ? 'hover:bg-[rgba(255,255,255,0.04)]' : 'hover:bg-[rgba(0,0,0,0.02)]'}`}
                  >
                    <td className="px-4 py-3 align-top">
                      <Pill className={severityClass(incident.severity, dark)}>{incident.severity}</Pill>
                    </td>
                    <td className={`px-4 py-3 align-top ${ink}`}>
                      <div className="font-medium">{incident.title}</div>
                      <HostList ids={incident.instanceIds} names={hostNames} muted={muted} className="text-[12px]" />
                    </td>
                    <td className={`px-4 py-3 align-top whitespace-nowrap ${muted}`}>{formatTime(incident.openedAt)}</td>
                    <td className={`px-4 py-3 align-top ${muted}`}>{incident.state.toLowerCase()}</td>
                    <td className={`px-4 py-3 align-top ${ink}`}>
                      <InvestigationBadge inv={investigation} dark={dark} resolved={incident.state === 'RESOLVED'} />
                      {investigation?.probableCause && <div className="mt-0.5">{investigation.probableCause}</div>}
                    </td>
                    <td className="px-4 py-3 align-top whitespace-nowrap text-right">
                      {(incident.state === 'OPEN' || incident.state === 'SNOOZED') && (
                        <button type="button" className={`px-2 py-1 rounded-md border text-[12px] ${card} ${ink} disabled:opacity-50`}
                          disabled={acting === incident.id} aria-label={`Acknowledge ${incident.title}`}
                          onClick={(e) => void act(e, incident, 'ack')}>
                          Acknowledge
                        </button>
                      )}
                      {incident.state !== 'RESOLVED' && (
                        <button type="button" className={`ml-2 px-2 py-1 rounded-md border text-[12px] ${card} ${ink} disabled:opacity-50`}
                          disabled={acting === incident.id} aria-label={`Resolve ${incident.title}`}
                          onClick={(e) => void act(e, incident, 'resolve')}>
                          Resolve
                        </button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </section>
      )}
    </main>
  );
};

export default SreIncidentsPage;
