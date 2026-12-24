import { apiFetchJson } from '../../utils/apiClient';
import type { AgentTrace } from '../../components/AgentChat/agentTrace';

/** A XamPulse incident, as returned by /api/xamai/sre. */
export interface SreIncident {
  id: number;
  accountId: number;
  title: string;
  severity: string;
  state: string;
  openedAt: string;
  resolvedAt?: string | null;
  instanceIds?: string[];
  timeline?: { ts: string; kind: string; text: string }[];
}

export type InvestigationStatus = 'PENDING' | 'RUNNING' | 'DONE' | 'FAILED' | 'SKIPPED';

/** XamAI's view-only investigation of one incident. */
export interface SreInvestigation {
  status: InvestigationStatus;
  probableCause?: string | null;
  confidence?: 'HIGH' | 'MEDIUM' | 'LOW' | null;
  error?: string | null;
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
}

export interface SreIncidentList {
  items: SreIncidentRow[];
  page: number;
  size: number;
  total: number;
}

export const isInProgress = (inv: SreInvestigation | null | undefined): boolean =>
  !inv || inv.status === 'PENDING' || inv.status === 'RUNNING';

export const fetchSreIncidents = (accountId: string, state: string | null, page = 0) => {
  const q = new URLSearchParams({ accountId, page: String(page) });
  if (state) q.set('state', state);
  return apiFetchJson<SreIncidentList>(`/api/xamai/sre/incidents?${q}`);
};

export const fetchSreIncident = (id: string) =>
  apiFetchJson<{ incident: SreIncident; investigation: SreInvestigation | null }>(`/api/xamai/sre/incidents/${encodeURIComponent(id)}`);

export const investigateAgain = (id: string) =>
  apiFetchJson<{ investigation: SreInvestigation }>(`/api/xamai/sre/incidents/${encodeURIComponent(id)}/investigate`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: '{}',
  });
