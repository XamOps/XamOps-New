/**
 * Pure aggregations over Kytte traces and issues for the Agent Observability tab.
 * Kytte's own dashboard computes the same figures server-side; its API only exposes the raw
 * traces, spans and issues, so they are derived here from the most recent traces.
 */
import type { KytteIssue, KytteJudge, KytteRule, KytteSpan, KytteTrace, KytteDetector } from '../../../hooks/useKytte';

export type TimeWindow = '24h' | '7d' | '30d' | '60d' | 'all';

export const WINDOW_OPTIONS: { key: TimeWindow; label: string }[] = [
  { key: '24h', label: 'Last 24 hours' },
  { key: '7d', label: 'Last 7 days' },
  { key: '30d', label: 'Last 30 days' },
  { key: '60d', label: 'Last 60 days' },
  { key: 'all', label: 'All time' },
];

const WINDOW_MS: Record<Exclude<TimeWindow, 'all'>, number> = {
  '24h': 864e5,
  '7d': 7 * 864e5,
  '30d': 30 * 864e5,
  '60d': 60 * 864e5,
};

/** Kytte returns naive UTC timestamps (no zone) on traces and spans, and Z-suffixed ones on issues. */
export const parseTs = (iso: string | null | undefined): number | null => {
  if (!iso) return null;
  const hasZone = /[zZ]|[+-]\d\d:?\d\d$/.test(iso);
  const t = Date.parse(hasZone ? iso : `${iso}Z`);
  return Number.isNaN(t) ? null : t;
};

export const inWindow = (traces: KytteTrace[], window: TimeWindow, now = Date.now()): KytteTrace[] => {
  if (window === 'all') return traces;
  const from = now - WINDOW_MS[window];
  return traces.filter(t => (parseTs(t.start_time) ?? 0) >= from);
};

export const agentOf = (t: KytteTrace) => t.metadata?.agent_name || t.name || 'unknown';
export const frameworkOf = (t: KytteTrace) => t.agg_framework || t.metadata?.framework || '-';
export const traceCost = (t: KytteTrace) => t.agg_total_cost ?? t.total_cost ?? null;
export const traceTokens = (t: KytteTrace) => t.agg_total_tokens ?? t.total_tokens ?? null;
/** "Completion": did the run finish. */
export const isCompleted = (t: KytteTrace) => (t.agg_computed_status ?? t.status) === 'success';
/** "Runtime errors": did anything break while it ran, even if the run finished. */
export const runtimeErrors = (t: KytteTrace) => t.agg_error_count ?? (t.status === 'error' ? 1 : 0);
/**
 * "Quality": a judge or rule flagged a step. agg_failed_spans is deliberately not used: Kytte sets it
 * on finished, error-free runs whose spans all succeeded, and its own console does not count those.
 */
export const isFlagged = (t: KytteTrace) => !!t.agg_has_judge_finding || (t.agg_judge_finding_count ?? 0) > 0;
export const facedIssue = (t: KytteTrace) => !isCompleted(t) || runtimeErrors(t) > 0 || isFlagged(t);

const sum = (xs: number[]) => xs.reduce((a, b) => a + b, 0);
export const pct = (n: number, d: number) => (d === 0 ? 0 : (n / d) * 100);

export const percentile = (values: number[], p: number): number | null => {
  if (values.length === 0) return null;
  const s = [...values].sort((a, b) => a - b);
  const idx = Math.min(s.length - 1, Math.max(0, Math.ceil((p / 100) * s.length) - 1));
  return s[idx];
};

export interface ExecutionSummary {
  executions: number;
  facedIssue: number;
  completionRate: number;
  errorFreeRate: number;
  flagged: number;
  totalCost: number;
  totalTokens: number;
  avgDurationNs: number | null;
  p95DurationNs: number | null;
}

export const summarizeExecutions = (traces: KytteTrace[]): ExecutionSummary => {
  const n = traces.length;
  const durations = traces.map(t => t.duration_ns).filter((d): d is number => d != null);
  return {
    executions: n,
    facedIssue: traces.filter(facedIssue).length,
    completionRate: pct(traces.filter(isCompleted).length, n),
    errorFreeRate: pct(traces.filter(t => runtimeErrors(t) === 0).length, n),
    flagged: traces.filter(isFlagged).length,
    totalCost: sum(traces.map(t => traceCost(t) ?? 0)),
    totalTokens: sum(traces.map(t => traceTokens(t) ?? 0)),
    avgDurationNs: durations.length ? sum(durations) / durations.length : null,
    p95DurationNs: percentile(durations, 95),
  };
};

export interface AgentRow {
  agent: string;
  framework: string;
  executions: number;
  succeeded: number;
  failed: number;
  successRate: number;
  workflows: number;
  avgDurationNs: number | null;
  totalCost: number;
  lastRun: number | null;
  /** Oldest first, so the run strip reads left to right like Kytte's. */
  runs: KytteTrace[];
}

export const groupByAgent = (traces: KytteTrace[]): AgentRow[] => {
  const groups = new Map<string, KytteTrace[]>();
  for (const t of traces) {
    const k = agentOf(t);
    groups.set(k, [...(groups.get(k) ?? []), t]);
  }
  return [...groups.entries()]
    .map(([agent, ts]) => {
      const succeeded = ts.filter(isCompleted).length;
      const durations = ts.map(t => t.duration_ns).filter((d): d is number => d != null);
      const times = ts.map(t => parseTs(t.start_time) ?? 0);
      return {
        agent,
        framework: frameworkOf(ts[0]),
        executions: ts.length,
        succeeded,
        failed: ts.length - succeeded,
        successRate: pct(succeeded, ts.length),
        workflows: new Set(ts.map(t => t.name)).size,
        avgDurationNs: durations.length ? sum(durations) / durations.length : null,
        totalCost: sum(ts.map(t => traceCost(t) ?? 0)),
        lastRun: times.length ? Math.max(...times) : null,
        runs: [...ts].sort((a, b) => (parseTs(a.start_time) ?? 0) - (parseTs(b.start_time) ?? 0)),
      };
    })
    .sort((a, b) => b.executions - a.executions);
};

export interface FailurePattern {
  key: string;
  errorType: string;
  step: string;
  runs: number;
  failures: number;
  lastSeen: number | null;
  sampleMessage: string | null;
}

/** Repeating failures, keyed like Kytte's "ClientError · check_ec2_health": the error type and the failing step. */
export const failurePatterns = (spansByTrace: Record<string, KytteSpan[]>): FailurePattern[] => {
  const map = new Map<string, FailurePattern & { traceIds: Set<string> }>();
  for (const [traceId, spans] of Object.entries(spansByTrace)) {
    const failing = spans.filter(s => s.status === 'error' && s.type !== 'workflow');
    // A failed workflow with no failing child still counts, against the workflow itself.
    const targets = failing.length ? failing : spans.filter(s => s.status === 'error');
    for (const s of targets) {
      const errorType = s.error_type || 'Error';
      const key = `${errorType}·${s.name}`;
      const cur = map.get(key) ?? { key, errorType, step: s.name, runs: 0, failures: 0, lastSeen: null, sampleMessage: null, traceIds: new Set<string>() };
      cur.failures += 1;
      cur.traceIds.add(traceId);
      cur.runs = cur.traceIds.size;
      const ts = parseTs(s.start_time);
      if (ts != null && (cur.lastSeen == null || ts > cur.lastSeen)) cur.lastSeen = ts;
      cur.sampleMessage = cur.sampleMessage ?? s.error ?? null;
      map.set(key, cur);
    }
  }
  return [...map.values()].map(({ traceIds: _ids, ...p }) => p).sort((a, b) => b.failures - a.failures);
};

export interface DailyPoint {
  day: string;
  succeeded: number;
  failed: number;
  executions: number;
  successRate: number | null;
  p50s: number | null;
  p95s: number | null;
  cost: number;
  tokens: number;
  avgSteps: number | null;
}

/** One point per UTC day from the first run to the last (or the window bounds), gaps filled with zeroes. */
export const dailySeries = (traces: KytteTrace[], window: TimeWindow, now = Date.now()): DailyPoint[] => {
  const dayKey = (ms: number) => new Date(ms).toISOString().slice(0, 10);
  const byDay = new Map<string, KytteTrace[]>();
  for (const t of traces) {
    const ms = parseTs(t.start_time);
    if (ms == null) continue;
    const k = dayKey(ms);
    byDay.set(k, [...(byDay.get(k) ?? []), t]);
  }
  const starts = traces.map(t => parseTs(t.start_time)).filter((x): x is number => x != null);
  if (starts.length === 0) return [];
  const from = window === 'all' ? Math.min(...starts) : now - WINDOW_MS[window];
  const to = window === 'all' ? Math.max(...starts) : now;
  const out: DailyPoint[] = [];
  for (let d = Date.parse(`${dayKey(from)}T00:00:00Z`); d <= to; d += 864e5) {
    const k = dayKey(d);
    const ts = byDay.get(k) ?? [];
    const succeeded = ts.filter(isCompleted).length;
    const durations = ts.map(t => t.duration_ns).filter((x): x is number => x != null).map(ns => ns / 1e9);
    const steps = ts.map(t => t.agg_span_count).filter((x): x is number => x != null);
    out.push({
      day: k,
      succeeded,
      failed: ts.length - succeeded,
      executions: ts.length,
      successRate: ts.length ? pct(succeeded, ts.length) : null,
      p50s: percentile(durations, 50),
      p95s: percentile(durations, 95),
      cost: sum(ts.map(t => traceCost(t) ?? 0)),
      tokens: sum(ts.map(t => traceTokens(t) ?? 0)),
      avgSteps: steps.length ? sum(steps) / steps.length : null,
    });
  }
  return out;
};

export interface ModelRow {
  model: string;
  executions: number;
  tokens: number;
  cost: number;
}

/** Cost and tokens per model. A trace that used several models is counted under each of them. */
export const modelBreakdown = (traces: KytteTrace[]): ModelRow[] => {
  const map = new Map<string, ModelRow>();
  for (const t of traces) {
    const models = t.agg_models?.length ? t.agg_models : ['unknown'];
    for (const m of models) {
      const cur = map.get(m) ?? { model: m, executions: 0, tokens: 0, cost: 0 };
      cur.executions += 1;
      cur.tokens += (traceTokens(t) ?? 0) / models.length;
      cur.cost += (traceCost(t) ?? 0) / models.length;
      map.set(m, cur);
    }
  }
  return [...map.values()].sort((a, b) => b.cost - a.cost);
};

export type FixState = 'ready' | 'needs-you' | 'learning' | 'not-started' | 'other';

export const fixState = (i: KytteIssue): FixState => {
  const f = (i.fix ?? '').toLowerCase();
  if (f === 'ready' || f === 'needs-you' || f === 'learning' || f === 'not-started') return f;
  return 'other';
};

export const issueSummary = (issues: KytteIssue[]) => ({
  total: issues.length,
  ready: issues.filter(i => fixState(i) === 'ready').length,
  needsYou: issues.filter(i => fixState(i) === 'needs-you').length,
  /** Kytte's console counts "not started" here too: both mean no fix has been proven yet. */
  learning: issues.filter(i => fixState(i) === 'learning' || fixState(i) === 'not-started').length,
  solved: issues.filter(i => i.solved).length,
  flagged: issues.reduce((a, i) => a + (i.flagged ?? 0), 0),
});

export interface DetectorRow extends KytteDetector {
  issueId: string;
  issueTitle: string;
  category: string | null;
}

/**
 * The detectors the API exposes: the ones attached to an issue. Kytte's own Detectors page lists
 * every built-in detector, including ones not linked to an issue, so this list can be shorter.
 */
export const detectorsFromIssues = (issues: KytteIssue[]): DetectorRow[] => {
  const seen = new Map<string, DetectorRow>();
  for (const i of issues) {
    for (const d of i.detectors ?? []) {
      if (!seen.has(d.id)) seen.set(d.id, { ...d, issueId: i.id, issueTitle: i.title, category: i.subtitle });
    }
  }
  return [...seen.values()].sort((a, b) => (b.flagged ?? 0) - (a.flagged ?? 0) || a.name.localeCompare(b.name));
};

export interface CatalogueRow {
  key: string;
  name: string;
  kind: 'judge' | 'rule';
  category: string;
  severity: string | null;
  catches: string;
  description: string | null;
  /** What runs it: a judge's model (or "Unbound judge"), or "Kytte logic" / "Rule + model" for a rule. */
  executor: string;
  /** Findings so far: verdicts that flagged a step for a judge, findings for a rule. */
  findings: number;
  /** Verdicts written (judge) or items examined (rule); null when Kytte reports none. */
  checked: number | null;
  active: boolean;
  suspended: boolean;
  suspendedReason: string | null;
  runsOn: string | null;
  thresholds: { label: string; value: number }[];
  questions: string[];
  why: string | null;
  fix: string | null;
  /** The issue this detector raises, when it has one, so a row can open it. */
  issueId: string | null;
}

/**
 * The full detector catalogue as table rows: every judge and rule from /v2/judges and /v2/rules, each
 * linked to the issue it raises (matched on the detector id the issues list carries). Judges first,
 * then rules, most findings first within each.
 */
export const catalogueRows = (judges: KytteJudge[], rules: KytteRule[], issues: KytteIssue[], now = Date.now()): CatalogueRow[] => {
  const issueByDetector = new Map<string, string>();
  for (const i of issues) for (const d of i.detectors ?? []) if (!issueByDetector.has(d.id)) issueByDetector.set(d.id, i.id);

  const judgeRows: CatalogueRow[] = judges.map(j => ({
    key: `judge:${j.id}`, name: j.name, kind: 'judge', category: j.category || j.family || 'judge', severity: null,
    catches: j.description ?? '', description: j.description ?? null,
    executor: j.model || 'Unbound judge',
    findings: j.usage?.errors ?? 0, checked: j.usage?.total ?? null,
    active: j.active, suspended: false, suspendedReason: null, runsOn: null, thresholds: [],
    questions: j.decision_questions ?? [], why: null, fix: null,
    issueId: issueByDetector.get(j.id) ?? null,
  }));

  const ruleRows: CatalogueRow[] = rules.map(r => {
    const until = parseTs(r.suspended_until);
    return {
      key: `rule:${r.detector_type}`, name: r.name, kind: 'rule', category: r.category || r.family || 'rule', severity: r.severity ?? null,
      catches: r.catches ?? r.description ?? '', description: r.description ?? null,
      executor: r.method === 'rule_model' ? 'Rule + model' : 'Kytte logic',
      findings: r.findings ?? 0, checked: r.examined ?? null,
      active: r.active, suspended: until != null && until > now, suspendedReason: r.suspended_reason || null, runsOn: r.runs_on ?? null,
      thresholds: (r.thresholds ?? []).map(t => ({ label: t.label || t.key, value: t.value })),
      questions: [], why: r.finding_why ?? null, fix: r.finding_fix ?? null,
      issueId: issueByDetector.get(r.detector_type) ?? null,
    };
  });

  const byFindings = (a: CatalogueRow, b: CatalogueRow) => b.findings - a.findings || a.name.localeCompare(b.name);
  return [...judgeRows.sort(byFindings), ...ruleRows.sort(byFindings)];
};
