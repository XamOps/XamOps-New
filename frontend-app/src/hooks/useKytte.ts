import { useCallback, useEffect, useState } from 'react';
import { apiFetch } from '../utils/apiClient';

const BASE = '/api/xamops/kytte';

export interface KytteTrace {
  id: string;
  name: string;
  status: string;
  start_time: string;
  end_time: string | null;
  duration_ns: number | null;
  /** Trace-level totals are often null; the agg_* fields carry the rolled-up span values. */
  total_cost: number | null;
  total_tokens: number | null;
  agg_total_cost?: number | null;
  agg_total_tokens?: number | null;
  agg_models?: string[] | null;
  agg_framework?: string | null;
  agg_span_count?: number | null;
  agg_error_count?: number | null;
  user_question?: string | null;
  error_type: string | null;
  error_message: string | null;
  metadata?: { agent_name?: string; framework?: string } | null;
}

export interface KytteIssue {
  id: string;
  title: string;
  subtitle: string | null;
  category: string | null;
  first_seen: string | null;
  last_seen: string | null;
  detector: string | null;
  solved?: boolean;
  /** Lifecycle labels such as "learning" / "autonomous". */
  fix?: string | null;
  remediation?: string | null;
  flagged?: number | null;
}

export type KytteLoadState = 'loading' | 'ready' | 'restricted' | 'not_configured' | 'error';

interface TracesPage {
  items: KytteTrace[];
  total: number;
  page: number;
  page_size: number;
  has_more: boolean;
}

async function getJson<T>(path: string): Promise<{ status: number; body: T | null }> {
  const res = await apiFetch(`${BASE}${path}`, { credentials: 'include' });
  let body: T | null = null;
  try {
    body = (await res.json()) as T;
  } catch {
    body = null;
  }
  return { status: res.status, body };
}

/** Traces and issues from the Kytte proxy. 403 means the caller is not Xammer staff. */
export function useKytte(pageSize = 50) {
  const [state, setState] = useState<KytteLoadState>('loading');
  const [traces, setTraces] = useState<KytteTrace[]>([]);
  const [totalTraces, setTotalTraces] = useState(0);
  const [issues, setIssues] = useState<KytteIssue[]>([]);

  const load = useCallback(async () => {
    setState('loading');
    try {
      const [t, i] = await Promise.all([
        getJson<TracesPage>(`/traces?page=1&page_size=${pageSize}`),
        getJson<{ issues: KytteIssue[] }>('/issues'),
      ]);
      if (t.status === 403 || i.status === 403) return setState('restricted');
      if (t.status === 503) return setState('not_configured');
      if (t.status !== 200 || !t.body) return setState('error');
      setTraces(t.body.items ?? []);
      setTotalTraces(t.body.total ?? 0);
      setIssues(i.status === 200 && i.body ? i.body.issues ?? [] : []);
      setState('ready');
    } catch {
      setState('error');
    }
  }, [pageSize]);

  useEffect(() => {
    void load();
  }, [load]);

  return { state, traces, totalTraces, issues, reload: load };
}

export async function fetchTraceSpans(id: string): Promise<any[]> {
  const { status, body } = await getJson<any>(`/traces/${encodeURIComponent(id)}/spans`);
  if (status !== 200 || !body) throw new Error(`spans ${status}`);
  return Array.isArray(body) ? body : body.items ?? body.spans ?? [];
}
