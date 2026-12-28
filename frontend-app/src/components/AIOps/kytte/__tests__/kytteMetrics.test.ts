import { describe, expect, it } from 'vitest';
import type { KytteIssue, KytteJudge, KytteRule, KytteSpan, KytteTrace } from '../../../../hooks/useKytte';
import {
  catalogueRows, dailySeries, detectorsFromIssues, facedIssue, failurePatterns, groupByAgent, inWindow, issueSummary,
  modelBreakdown, parseTs, percentile, summarizeExecutions,
} from '../kytteMetrics';

const NOW = Date.parse('2026-12-03T12:00:00Z');

const trace = (over: Partial<KytteTrace>): KytteTrace => ({
  id: 'id', name: 'Strands Agents', status: 'success', start_time: '2026-12-02T10:00:00', end_time: null,
  duration_ns: 1e9, total_cost: null, total_tokens: null, error_type: null, error_message: null,
  agg_total_cost: 0.01, agg_total_tokens: 100, agg_error_count: 0, agg_span_count: 2, agg_models: ['m1'],
  metadata: { agent_name: 'agent_a', framework: 'strands' }, ...over,
});

const span = (over: Partial<KytteSpan>): KytteSpan => ({
  id: 's', trace_id: 't', parent_id: 't', type: 'tool', name: 'step', status: 'success',
  start_time: '2026-12-02T10:00:00', end_time: null, duration_ns: 1e8, ...over,
});

describe('parseTs', () => {
  it('reads Kytte naive trace timestamps as UTC and keeps explicit zones', () => {
    expect(parseTs('2026-11-25T10:34:21.710682')).toBe(Date.parse('2026-11-25T10:34:21.710Z'));
    expect(parseTs('2026-11-25T10:30:44.810264Z')).toBe(Date.parse('2026-11-25T10:30:44.810Z'));
    expect(parseTs(null)).toBeNull();
    expect(parseTs('nope')).toBeNull();
  });
});

describe('inWindow', () => {
  it('keeps only runs that started inside the window', () => {
    const ts = [trace({ id: 'a', start_time: '2026-12-03T00:00:00' }), trace({ id: 'b', start_time: '2026-11-20T00:00:00' })];
    expect(inWindow(ts, '7d', NOW).map(t => t.id)).toEqual(['a']);
    expect(inWindow(ts, '30d', NOW).map(t => t.id)).toEqual(['a', 'b']);
    expect(inWindow(ts, 'all', NOW)).toHaveLength(2);
  });
});

describe('summarizeExecutions', () => {
  it('separates completion, runtime errors and flags, and prefers the agg_* rollups', () => {
    const s = summarizeExecutions([
      trace({ id: 'ok', duration_ns: 2e9 }),
      trace({ id: 'failed', status: 'error', agg_computed_status: 'error', agg_error_count: 2, duration_ns: 6e9 }),
      trace({ id: 'flagged', agg_has_judge_finding: true, total_cost: 5, agg_total_cost: 0.02 }),
      trace({ id: 'recovered', agg_error_count: 1, duration_ns: 4e9 }),
    ]);
    expect(s.executions).toBe(4);
    expect(s.completionRate).toBe(75);
    expect(s.errorFreeRate).toBe(50);
    expect(s.flagged).toBe(1);
    expect(s.facedIssue).toBe(3);
    expect(s.totalCost).toBeCloseTo(0.05);
    expect(s.totalTokens).toBe(400);
    expect(s.p95DurationNs).toBe(6e9);
  });

  it('handles no runs without dividing by zero', () => {
    const s = summarizeExecutions([]);
    expect(s.completionRate).toBe(0);
    expect(s.avgDurationNs).toBeNull();
  });

  it('does not flag a clean run that only carries agg_failed_spans', () => {
    expect(facedIssue(trace({ agg_failed_spans: 1 }))).toBe(false);
  });

  it('treats a finished run with a runtime error as having faced an issue', () => {
    expect(facedIssue(trace({ agg_error_count: 1 }))).toBe(true);
    expect(facedIssue(trace({}))).toBe(false);
  });
});

describe('groupByAgent', () => {
  it('groups by agent name with success rate, last run and runs oldest first', () => {
    const rows = groupByAgent([
      trace({ id: '2', start_time: '2026-12-02T11:00:00' }),
      trace({ id: '1', start_time: '2026-12-02T09:00:00', status: 'error' }),
      trace({ id: '3', metadata: { agent_name: 'agent_b' } }),
    ]);
    expect(rows.map(r => r.agent)).toEqual(['agent_a', 'agent_b']);
    expect(rows[0].successRate).toBe(50);
    expect(rows[0].failed).toBe(1);
    expect(rows[0].runs.map(r => r.id)).toEqual(['1', '2']);
    expect(rows[0].lastRun).toBe(Date.parse('2026-12-02T11:00:00Z'));
  });
});

describe('failurePatterns', () => {
  it('keys failures by error type and failing step, counting runs once each', () => {
    const p = failurePatterns({
      t1: [span({ type: 'workflow', status: 'error', error_type: 'unknown', name: 'Strands Agents' }),
        span({ status: 'error', error_type: 'ClientError', name: 'check_ec2_health', error: 'InvalidInstanceID.Malformed' })],
      t2: [span({ status: 'error', error_type: 'ClientError', name: 'check_ec2_health', start_time: '2026-12-02T12:00:00' })],
      t3: [span({ type: 'workflow', status: 'error', error_type: 'Timeout', name: 'Strands Agents' })],
    });
    expect(p[0]).toMatchObject({ errorType: 'ClientError', step: 'check_ec2_health', runs: 2, failures: 2, sampleMessage: 'InvalidInstanceID.Malformed' });
    expect(p[0].lastSeen).toBe(Date.parse('2026-12-02T12:00:00Z'));
    // A workflow failure counts only when no child step failed.
    expect(p.map(x => x.key)).toEqual(['ClientError·check_ec2_health', 'Timeout·Strands Agents']);
  });
});

describe('dailySeries', () => {
  it('fills every day in the window and computes per-day success and latency', () => {
    const s = dailySeries([
      trace({ start_time: '2026-12-02T01:00:00', duration_ns: 2e9 }),
      trace({ start_time: '2026-12-02T02:00:00', status: 'error', duration_ns: 4e9 }),
    ], '7d', NOW);
    expect(s).toHaveLength(8);
    const day = s.find(p => p.day === '2026-12-02')!;
    expect(day).toMatchObject({ executions: 2, succeeded: 1, failed: 1, successRate: 50, p50s: 2, p95s: 4 });
    expect(s.find(p => p.day === '2026-11-30')).toMatchObject({ executions: 0, successRate: null, p50s: null });
  });
});

describe('percentile and modelBreakdown', () => {
  it('uses nearest-rank percentiles', () => {
    expect(percentile([1, 2, 3, 4], 50)).toBe(2);
    expect(percentile([], 50)).toBeNull();
  });
  it('splits a multi-model run across its models', () => {
    const m = modelBreakdown([trace({ agg_models: ['a', 'b'], agg_total_cost: 1, agg_total_tokens: 10 }), trace({ agg_models: ['a'], agg_total_cost: 1 })]);
    expect(m.find(r => r.model === 'a')).toMatchObject({ executions: 2, cost: 1.5 });
    expect(m.find(r => r.model === 'b')).toMatchObject({ executions: 1, cost: 0.5, tokens: 5 });
  });
});

describe('issues and detectors', () => {
  const issues: KytteIssue[] = [
    { id: 'rule_x', title: 'Step failed', subtitle: 'Reliability rule', category: 'c', detector: 'Rule', fix: 'learning', flagged: 2, first_seen: null, last_seen: null, solved: false,
      detectors: [{ id: 'runtime_failure', name: 'Step failed', active: true, flagged: 2, judged: null, kind: 'rule' }] },
    { id: 'judge_y', title: 'Drift', subtitle: 'Judge', category: 'c', detector: 'Unbound judge', fix: 'needs-you', flagged: 0, first_seen: null, last_seen: null, solved: true,
      detectors: [{ id: 'j1', name: 'Drift Judge', active: true, flagged: 0, judged: 4, kind: 'judge' }, { id: 'runtime_failure', name: 'dup', active: true, flagged: 0, judged: null }] },
  ];
  it('counts fix states, with not-started issues under learning as Kytte does', () => {
    expect(issueSummary(issues)).toMatchObject({ total: 2, learning: 1, needsYou: 1, ready: 0, solved: 1, flagged: 2 });
    expect(issueSummary([...issues, { ...issues[0], id: 'z', fix: 'not-started' }]).learning).toBe(2);
  });
  it('lists each detector once, linked to its first issue, most findings first', () => {
    const d = detectorsFromIssues(issues);
    expect(d.map(x => x.id)).toEqual(['runtime_failure', 'j1']);
    expect(d[0].issueId).toBe('rule_x');
  });
});

describe('catalogueRows', () => {
  const judge = (over: Partial<KytteJudge>): KytteJudge => ({ id: 'j1', name: 'Efficiency Judge', description: 'More steps than the job needed', category: 'behavioral', active: true, usage: { total: 40, errors: 3 }, ...over });
  const rule = (over: Partial<KytteRule>): KytteRule => ({ detector_type: 'runtime_failure', name: 'Step failed at runtime', category: 'reliability', severity: 'high', catches: 'Step failed at runtime', findings: 2, examined: 10, method: 'rule', active: true, ...over });
  const issues: KytteIssue[] = [
    { id: 'rule_runtime_failure', title: 'Step failed', subtitle: null, category: null, detector: 'Rule', first_seen: null, last_seen: null,
      detectors: [{ id: 'runtime_failure', name: 'Step failed at runtime', active: true, flagged: 2, judged: null }] },
    { id: 'judge_j1', title: 'More steps', subtitle: null, category: null, detector: 'Unbound judge', first_seen: null, last_seen: null,
      detectors: [{ id: 'j1', name: 'Efficiency Judge', active: true, flagged: 3, judged: 40 }] },
  ];

  it('lists judges first, then rules, most findings first, each linked to the issue it raises', () => {
    const rows = catalogueRows(
      [judge({}), judge({ id: 'j2', name: 'Relevance Judge', usage: { total: 40, errors: 9 } })],
      [rule({ detector_type: 'bloated_prompt', name: 'Prompt repeats a block', findings: 0 }), rule({})],
      issues);
    expect(rows.map(r => r.name)).toEqual(['Relevance Judge', 'Efficiency Judge', 'Step failed at runtime', 'Prompt repeats a block']);
    expect(rows.find(r => r.name === 'Efficiency Judge')).toMatchObject({ kind: 'judge', findings: 3, checked: 40, issueId: 'judge_j1', executor: 'Unbound judge' });
    expect(rows.find(r => r.name === 'Step failed at runtime')).toMatchObject({ kind: 'rule', findings: 2, checked: 10, issueId: 'rule_runtime_failure', executor: 'Kytte logic', severity: 'high' });
    expect(rows.find(r => r.name === 'Prompt repeats a block')!.issueId).toBeNull();
    expect(rows.find(r => r.name === 'Relevance Judge')!.issueId).toBeNull();
  });

  it('names the executor: a pinned judge model, or a rule that also uses a model', () => {
    const rows = catalogueRows([judge({ model: 'us.anthropic.claude-sonnet-4-6' })], [rule({ method: 'rule_model' })], []);
    expect(rows[0].executor).toBe('us.anthropic.claude-sonnet-4-6');
    expect(rows[1].executor).toBe('Rule + model');
  });

  it('treats a rule as suspended only while the suspension is in the future', () => {
    const now = Date.parse('2026-12-04T12:00:00Z');
    const rows = catalogueRows([], [
      rule({ detector_type: 'a', name: 'A', suspended_until: '2026-12-05T00:00:00Z', suspended_reason: 'noisy' }),
      rule({ detector_type: 'b', name: 'B', suspended_until: '2026-12-01T00:00:00Z' }),
      rule({ detector_type: 'c', name: 'C', suspended_until: null }),
    ], [], now);
    const by = Object.fromEntries(rows.map(r => [r.name, r]));
    expect(by.A).toMatchObject({ suspended: true, suspendedReason: 'noisy' });
    expect(by.B.suspended).toBe(false);
    expect(by.C.suspended).toBe(false);
  });

  it('carries thresholds and tolerates missing optional fields', () => {
    const [row] = catalogueRows([], [rule({ thresholds: [{ key: 'min_samples', value: 20, label: 'Calls needed' }, { key: 'x', value: 1 }], findings: null, examined: null, catches: null, description: 'desc' })], []);
    expect(row.thresholds).toEqual([{ label: 'Calls needed', value: 20 }, { label: 'x', value: 1 }]);
    expect(row).toMatchObject({ findings: 0, checked: null, catches: 'desc' });
  });
});
