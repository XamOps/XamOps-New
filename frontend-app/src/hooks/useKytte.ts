import { useCallback, useEffect, useState } from 'react';
import { apiFetch } from '../utils/apiClient';
import { useOptionalAccounts } from '../contexts/AccountContext';

/** xamops-service read-only proxy to the Kytte API (KytteController). The Kytte key stays server-side. */
const BASE = '/api/xamops/kytte';

export interface KytteTrace {
  id: string;
  name: string;
  status: string;
  start_time: string;
  end_time: string | null;
  duration_ns: number | null;
  /** Trace-level totals are often null; the agg_* fields carry the values rolled up from the spans. */
  total_cost: number | null;
  total_tokens: number | null;
  agg_total_cost?: number | null;
  agg_total_tokens?: number | null;
  agg_prompt_tokens?: number | null;
  agg_completion_tokens?: number | null;
  agg_models?: string[] | null;
  agg_framework?: string | null;
  agg_span_count?: number | null;
  agg_error_count?: number | null;
  agg_has_error?: boolean | null;
  agg_computed_status?: string | null;
  agg_has_judge_finding?: boolean | null;
  agg_judge_finding_count?: number | null;
  agg_evaluated_spans?: number | null;
  agg_failed_spans?: number | null;
  agg_recovered_by_fix?: boolean | null;
  user_question?: string | null;
  environment?: string | null;
  error_type: string | null;
  error_message: string | null;
  metadata?: { agent_name?: string; framework?: string; sdk_version?: string } | null;
}

export interface KytteSpan {
  id: string;
  trace_id: string;
  parent_id: string | null;
  type: string;
  name: string;
  status: string;
  start_time: string;
  end_time: string | null;
  duration_ns: number | null;
  input?: unknown;
  output?: unknown;
  error?: string | null;
  error_type?: string | null;
  model?: string | null;
  prompt_tokens?: number | null;
  completion_tokens?: number | null;
  total_tokens?: number | null;
  total_cost?: number | null;
  calculated_total_cost?: number | null;
}

export interface KytteDetector {
  id: string;
  name: string;
  active: boolean;
  flagged: number | null;
  judged: number | null;
  created_at?: string | null;
  catches?: string | null;
  executor?: string | null;
  kind?: string | null;
  flagged_agents?: number | null;
}

export interface KytteFlowAction {
  id: string;
  name: string;
  steps?: { verb: string; params?: Record<string, unknown>; reason?: string }[];
  confidence?: number | null;
  status?: string | null;
  executions?: number | null;
  sandbox_passed?: number | null;
  sandbox_total?: number | null;
}

export interface KytteIssue {
  id: string;
  source?: string | null;
  title: string;
  subtitle: string | null;
  category: string | null;
  detector: string | null;
  detection?: string | null;
  /** Fix lifecycle: "ready", "needs-you", "learning", "not-started". */
  fix?: string | null;
  remediation?: string | null;
  flagged?: number | null;
  judged?: number | null;
  detectors?: KytteDetector[];
  flows?: { id: string; name: string; autonomous?: boolean; min_confidence?: number; actions?: KytteFlowAction[] }[];
  code_fix?: { owner?: string; change?: string; look_for?: string } | null;
  first_seen: string | null;
  last_seen: string | null;
  solved?: boolean;
}

/** A judge detector from /v2/judges (only the fields the Detectors view reads). */
export interface KytteJudge {
  id: string;
  name: string;
  description?: string | null;
  family?: string | null;
  category?: string | null;
  tier?: number | null;
  model?: string | null;
  is_builtin?: boolean;
  active: boolean;
  created_at?: string | null;
  decision_questions?: string[] | null;
  /** errors = verdicts that flagged a step; total = verdicts written. */
  usage?: { total?: number; errors?: number; safe?: number; abstain?: number; last_flagged?: string | null } | null;
}

/** A rule detector from /v2/rules (only the fields the Detectors view reads). */
export interface KytteRule {
  detector_type: string;
  name: string;
  family?: string | null;
  category?: string | null;
  severity?: string | null;
  catches?: string | null;
  limits?: string | null;
  description?: string | null;
  thresholds?: { key: string; value: number; label?: string }[] | null;
  scan_window_days?: number | null;
  findings?: number | null;
  examined?: number | null;
  unit?: string | null;
  outcome?: string | null;
  method?: string | null;
  active: boolean;
  suspended_until?: string | null;
  suspended_reason?: string | null;
  runs_on?: string | null;
  decides_label?: string | null;
  raises_label?: string | null;
  finding_why?: string | null;
  finding_fix?: string | null;
}

/** Kytte's clusters shape is not documented and has only been seen empty; rendered defensively. */
export type KytteCluster = Record<string, unknown>;

export type KytteLoadState = 'loading' | 'ready' | 'restricted' | 'not_configured' | 'error';

interface TracesPage {
  items: KytteTrace[];
  total: number;
  page: number;
  page_size: number;
  has_more: boolean;
}

/**
 * The accounts applied in the account dropdown, as AccountContext persists them. A Xammer user may
 * read Kytte data only while one of Xammer's own AWS accounts is selected; the backend checks the
 * user really holds it (KytteAccess). Admins are let in whatever is selected.
 */
export const selectedAccountIds = (): string => {
  try {
    const ids = JSON.parse(sessionStorage.getItem('selectedAccountIds') || '[]');
    return Array.isArray(ids) ? ids.map(String).filter(Boolean).join(',') : '';
  } catch {
    return '';
  }
};

/** Re-renders when the dropdown selection changes, so the hooks below re-check and reload. */
const useSelectionKey = () => (useOptionalAccounts()?.selectedAccountIds ?? []).join(',');

async function getJson<T>(path: string): Promise<{ status: number; body: T | null }> {
  const accounts = selectedAccountIds();
  const query = accounts ? `${path.includes('?') ? '&' : '?'}accountIds=${encodeURIComponent(accounts)}` : '';
  const res = await apiFetch(`${BASE}${path}${query}`, { credentials: 'include' });
  let body: T | null = null;
  try {
    body = (await res.json()) as T;
  } catch {
    body = null;
  }
  return { status: res.status, body };
}

/** Most recent traces the dashboard aggregates over; Kytte's page_size limit. */
export const KYTTE_TRACE_LIMIT = 1000;

/** Traces and issues from the Kytte proxy. A 403 means the caller is not Xammer staff. */
export function useKytte() {
  const selection = useSelectionKey();
  const [state, setState] = useState<KytteLoadState>('loading');
  const [traces, setTraces] = useState<KytteTrace[]>([]);
  const [totalTraces, setTotalTraces] = useState(0);
  const [issues, setIssues] = useState<KytteIssue[]>([]);
  const [loadedAt, setLoadedAt] = useState<Date | null>(null);

  const load = useCallback(async () => {
    setState('loading');
    try {
      const [t, i] = await Promise.all([
        getJson<TracesPage>(`/traces?page=1&page_size=${KYTTE_TRACE_LIMIT}`),
        getJson<{ issues: KytteIssue[] }>('/issues'),
      ]);
      if (t.status === 403 || i.status === 403) return setState('restricted');
      if (t.status === 503) return setState('not_configured');
      if (t.status !== 200 || !t.body) return setState('error');
      setTraces(t.body.items ?? []);
      setTotalTraces(t.body.total ?? 0);
      setIssues(i.status === 200 && i.body ? i.body.issues ?? [] : []);
      setLoadedAt(new Date());
      setState('ready');
    } catch {
      setState('error');
    }
    // The selection is read inside getJson; listing it here reloads when the dropdown changes.
  }, [selection]);

  useEffect(() => {
    void load();
  }, [load]);

  return { state, traces, totalTraces, issues, loadedAt, reload: load };
}

/**
 * Whether the signed-in user may read Kytte data with the current account selection. The status
 * endpoint carries the same check as the data endpoints, so a 200 here means the tab will load.
 * null until the first check returns; re-checked whenever the dropdown selection changes.
 */
export function useKytteAccess(): boolean | null {
  return useKytteAccessFor(useSelectionKey(), true);
}

/**
 * The same check for callers that already hold the dropdown selection (the sidebar reads it from
 * useAccounts). `selection` only triggers the re-check; the request reads the persisted selection.
 * With `enabled` false no request is made and the answer is false.
 */
export function useKytteAccessFor(selection: string, enabled: boolean): boolean | null {
  const [access, setAccess] = useState<boolean | null>(null);
  useEffect(() => {
    if (!enabled) {
      setAccess(false);
      return;
    }
    let live = true;
    getJson<unknown>('/status')
      .then(res => { if (live) setAccess(res.status === 200); })
      .catch(() => { if (live) setAccess(false); });
    return () => { live = false; };
  }, [selection, enabled]);
  return access;
}

export async function fetchTraceSpans(id: string): Promise<KytteSpan[]> {
  const { status, body } = await getJson<any>(`/traces/${encodeURIComponent(id)}/spans`);
  if (status !== 200 || !body) throw new Error(`spans ${status}`);
  return Array.isArray(body) ? body : body.items ?? body.spans ?? [];
}

export async function fetchIssue(id: string): Promise<KytteIssue> {
  const { status, body } = await getJson<KytteIssue>(`/issues/${encodeURIComponent(id)}`);
  if (status !== 200 || !body) throw new Error(`issue ${status}`);
  return body;
}

/** The full detector catalogue: every judge and rule, not only the ones attached to an issue. */
export async function fetchDetectorCatalogue(): Promise<{ judges: KytteJudge[]; rules: KytteRule[] }> {
  const [j, r] = await Promise.all([
    getJson<{ judges: KytteJudge[] }>('/judges'),
    getJson<{ rules: KytteRule[] }>('/rules'),
  ]);
  if (j.status !== 200 || r.status !== 200 || !j.body || !r.body) throw new Error(`detectors ${j.status}/${r.status}`);
  return { judges: j.body.judges ?? [], rules: r.body.rules ?? [] };
}

export type KytteClusterView = 'approach' | 'results' | 'answer';
export type KytteClusterWindow = '1h' | '24h' | '7d' | '30d' | '60d';

export async function fetchClusters(view: KytteClusterView, window: KytteClusterWindow): Promise<KytteCluster[]> {
  const { status, body } = await getJson<any>(`/clusters?view=${view}&window=${window}`);
  if (status !== 200 || body == null) throw new Error(`clusters ${status}`);
  if (Array.isArray(body)) return body;
  return body.clusters ?? body.items ?? [];
}

/** A query value sent to Kytte; undefined, null and '' are left out. */
export type KytteParam = string | number | boolean | null | undefined;

/**
 * Any other Kytte read the console needs, through the proxy's fixed list of read paths
 * (KytteUpstream on xamops-service). `path` is Kytte's own, such as /v2/workflows/agents. Resolves
 * to null when the proxy or Kytte does not answer 200, so every caller has a fallback.
 */
export async function kytteUpstream<T>(path: string, params: Record<string, KytteParam> = {}): Promise<T | null> {
  const q = Object.entries(params)
    .filter(([, v]) => v !== undefined && v !== null && v !== '')
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(String(v))}`)
    .join('&');
  try {
    const { status, body } = await getJson<T>(`/upstream${path}${q ? `?${q}` : ''}`);
    return status === 200 ? body : null;
  } catch {
    return null;
  }
}

/**
 * kytteUpstream as a hook. `path` null skips the call. Reloads when the path, the params or the
 * account selection change. `data` is null while loading and when the read fails.
 */
export function useKytteUpstream<T>(path: string | null, params: Record<string, KytteParam> = {}) {
  const selection = useSelectionKey();
  const key = path ? `${path}?${JSON.stringify(params)}` : '';
  const [state, setState] = useState<{ key: string; data: T | null; loading: boolean }>({ key: '', data: null, loading: !!path });
  useEffect(() => {
    if (!path) {
      setState({ key, data: null, loading: false });
      return;
    }
    let live = true;
    setState(s => ({ key, data: s.key === key ? s.data : null, loading: true }));
    kytteUpstream<T>(path, params).then(data => { if (live) setState({ key, data, loading: false }); });
    return () => { live = false; };
    // params are folded into key, so the object itself need not be stable.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key, selection]);
  return { data: state.key === key ? state.data : null, loading: state.loading };
}
