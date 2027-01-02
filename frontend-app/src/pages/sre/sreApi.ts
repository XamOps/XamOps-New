import { apiFetchJson } from '../../utils/apiClient';
import type { AgentTrace } from '../../components/XamAI/agentTrace';
import type { SrePlaybook } from './sreModel';

/** A XamPulse incident, as returned by /api/xamai/sre. */
export interface SreIncident {
  id: number;
  accountId: number;
  title: string;
  severity: string;
  state: string;
  openedAt: string;
  resolvedAt?: string | null;
  ackBy?: string | null;
  instanceIds?: string[];
  timeline?: { ts: string; kind: string; text: string }[];
  /** How the incident opened: RULE, PREDEFINED or SECURITY (added; absent on an older server). */
  origin?: string | null;
}

/** One security finding linked to a SECURITY incident, from the detail response's `security.findings`. */
export interface SreSecurityFinding {
  source?: string;
  severity?: string;
  title?: string;
  resource?: string;
  region?: string;
  eventTime?: string;
  principal?: string;
  sourceIp?: string;
  status?: string;
}

export type InvestigationStatus = 'PENDING' | 'RUNNING' | 'DONE' | 'FAILED' | 'SKIPPED';

/** XamAI's view-only investigation of one incident. */
export interface SreInvestigation {
  status: InvestigationStatus;
  probableCause?: string | null;
  confidence?: 'HIGH' | 'MEDIUM' | 'LOW' | null;
  error?: string | null;
  startedAt?: string | null;
  finishedAt?: string | null;
  report?: string | null;
  steps?: { tool: string; arguments: string; withheld?: boolean }[];
  sources?: { title: string; section: string; source: string }[];
  protection?: string | null;
  /** Where the model ran and what the investigation cost. */
  trace?: AgentTrace | null;
  trigger?: string | null;
}

export interface SreIncidentRow {
  incident: SreIncident;
  investigation: SreInvestigation | null;
  /** Instance id to host name, for hosts that have one (added; may be absent on an older server). */
  hostNames?: Record<string, string>;
}

export interface SreIncidentList {
  items: SreIncidentRow[];
  page: number;
  size: number;
  total: number;
}

export const isInProgress = (inv: SreInvestigation | null | undefined): boolean =>
  !inv || inv.status === 'PENDING' || inv.status === 'RUNNING';

export const fetchSreIncidents = (accountId: string, state: string | null, page = 0, origin?: string | null) => {
  const q = new URLSearchParams({ accountId, page: String(page) });
  if (state) q.set('state', state);
  if (origin) q.set('origin', origin);
  return apiFetchJson<SreIncidentList>(`/api/xamai/sre/incidents?${q}`);
};

export const fetchSreIncident = (id: string) =>
  apiFetchJson<{
    incident: SreIncident;
    investigation: SreInvestigation | null;
    hostNames?: Record<string, string>;
    /** Only on SECURITY incidents: the findings linked to it. */
    security?: { findings: SreSecurityFinding[] } | null;
    /** XamOps' standard guidance for the incident's kinds (added; absent on an older server). */
    playbook?: SrePlaybook[] | null;
  }>(
    `/api/xamai/sre/incidents/${encodeURIComponent(id)}`);

export const investigateAgain = (id: string) =>
  apiFetchJson<{ investigation: SreInvestigation }>(`/api/xamai/sre/incidents/${encodeURIComponent(id)}/investigate`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: '{}',
  });

/** One stored deploy or change ranked against an incident (XamPulse GET /alerts/incidents/{id}/changes). */
export interface SreRankedChange {
  changeId: string;
  ts: string;
  source: string;
  category: string;
  status: string;
  title: string;
  service?: string | null;
  environment?: string | null;
  version?: string | null;
  commitSha?: string | null;
  repo?: string | null;
  actor?: string | null;
  region?: string | null;
  url?: string | null;
  /** Negative for a change after the first alert. */
  minutesBefore: number;
  afterIncidentStarted: boolean;
  /** Another change landed within 10 minutes, so the two cannot be told apart. */
  overlapping: boolean;
  scope: string;
  score: number;
  reason: string;
}

export interface SreIncidentChanges {
  incidentId: number;
  accountId: number;
  firstAlertAt: string;
  from: string;
  to: string;
  considered: number;
  changes: SreRankedChange[];
  /** What could not be read, e.g. "AWS changes could not be read: ..." (absent or empty when nothing is missing). */
  notes?: string[];
}

/** The top changes before an incident, ranked by time, scope and kind (the incident's own account only). */
export const fetchIncidentChanges = (id: number | string) =>
  apiFetchJson<SreIncidentChanges>(`/api/xamops/xampulse/alerts/incidents/${encodeURIComponent(String(id))}/changes`);

/** What a person can do to an incident: XamPulse's incident actions (IncidentService.act), not XamAI's. */
export type SreIncidentVerb = 'ack' | 'unack' | 'snooze' | 'resolve' | 'comment';

/** Runs one XamPulse incident action and returns the updated incident. */
export const incidentAction = (id: number | string, verb: SreIncidentVerb, body: { comment?: string; snoozeUntil?: string } = {}) =>
  apiFetchJson<SreIncident>(`/api/xamops/xampulse/alerts/incidents/${encodeURIComponent(String(id))}/${verb}`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });

/** The server's own message from an "HTTP 409: {...}" error, else the error text. */
export const actionError = (e: unknown, fallback: string): string => {
  const text = e instanceof Error ? e.message : '';
  const json = text.indexOf('{');
  if (json >= 0) {
    try {
      const parsed = JSON.parse(text.slice(json)) as { error?: { message?: string } | string; message?: string };
      const message = typeof parsed.error === 'string' ? parsed.error : parsed.error?.message ?? parsed.message;
      if (message) return message;
    } catch {
      /* not JSON */
    }
  }
  if (/^HTTP 403/.test(text)) return 'You do not have permission to change this incident.';
  return text || fallback;
};

/** A host shown name first: the name, with the instance id secondary; the id alone without a name. */
export const hostLabel = (instanceId: string, names?: Record<string, string>): { name: string; id: string | null } => {
  const name = names?.[instanceId];
  return name && name !== instanceId ? { name, id: instanceId } : { name: instanceId, id: null };
};
