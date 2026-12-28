import { beforeAll, describe, expect, it } from 'vitest';
import {
  demoKytteClusters, demoKytteIssue, demoKytteIssues, demoKytteJudges, demoKytteRules, demoKytteSpans, demoKytteTraces, resetKytteDemo,
} from './kytteDemoData';
import {
  catalogueRows, facedIssue, failurePatterns, groupByAgent, inWindow, issueSummary, parseTs, summarizeExecutions,
} from '../components/AIOps/kytte/kytteMetrics';
import type { KytteSpan } from '../hooks/useKytte';

const NOW = Date.parse('2026-12-04T12:00:00Z');
const DAY = 864e5;

beforeAll(() => resetKytteDemo(NOW));
const all = () => demoKytteTraces(1, 1000).items;
const spansOf = (id: string): KytteSpan[] => demoKytteSpans(id)!.items;

describe('Kytte demo data: runs', () => {
  it('has a believable estate: many runs, four agents, unique ids, all inside the last 31 days', () => {
    const traces = all();
    expect(traces.length).toBeGreaterThanOrEqual(120);
    expect(new Set(traces.map(t => t.id)).size).toBe(traces.length);
    expect(groupByAgent(traces).map(a => a.agent).sort()).toEqual(
      ['finops_cost_advisor', 'security_posture_agent', 'sre_agent_useast', 'ticket_triage_agent']);
    for (const t of traces) {
      const ms = parseTs(t.start_time)!;
      expect(ms).toBeLessThanOrEqual(NOW);
      expect(ms).toBeGreaterThan(NOW - 31 * DAY);
    }
  });

  it('returns runs newest first and pages them', () => {
    const first = demoKytteTraces(1, 50);
    expect(first.items).toHaveLength(50);
    expect(first.total).toBe(all().length);
    expect(first.has_more).toBe(true);
    const times = all().map(t => parseTs(t.start_time)!);
    expect(times).toEqual([...times].sort((a, b) => b - a));
    expect(demoKytteTraces(2, 50).items[0].id).not.toBe(first.items[0].id);
    expect(demoKytteTraces(99, 50).items).toEqual([]);
  });

  it('is never empty for the short windows, so the demo opens on live-looking data', () => {
    expect(inWindow(all(), '24h', NOW).length).toBeGreaterThan(5);
    expect(inWindow(all(), '7d', NOW).length).toBeGreaterThan(30);
  });

  it('shows a mix of outcomes: mostly clean, some failed, some recovered, some flagged', () => {
    const s = summarizeExecutions(all());
    expect(s.completionRate).toBeGreaterThan(88);
    expect(s.completionRate).toBeLessThan(99);
    expect(all().filter(t => t.status === 'error').length).toBeGreaterThanOrEqual(5);
    expect(all().filter(t => t.agg_recovered_by_fix).length).toBeGreaterThanOrEqual(1);
    expect(s.flagged).toBeGreaterThanOrEqual(5);
    expect(s.facedIssue).toBeGreaterThan(s.executions - s.executions * 0.99);
    expect(all().some(facedIssue)).toBe(true);
  });
});

describe('Kytte demo data: steps agree with their run', () => {
  it('every run has a workflow root whose id is the run id, and children that point at it', () => {
    for (const t of all()) {
      const spans = spansOf(t.id);
      expect(spans).toHaveLength(t.agg_span_count!);
      const root = spans.find(s => s.parent_id === null)!;
      expect(root.id).toBe(t.id);
      expect(root.type).toBe('workflow');
      for (const s of spans.filter(x => x !== root)) expect(s.parent_id).toBe(t.id);
    }
  });

  it('error counts, status and failure steps line up', () => {
    for (const t of all()) {
      const spans = spansOf(t.id);
      const errors = spans.filter(s => s.status === 'error');
      expect(errors.length).toBe(t.agg_error_count);
      expect(t.agg_has_error).toBe(errors.length > 0);
      expect(spans.find(s => s.parent_id === null)!.status).toBe(t.status);
      if (t.status === 'error') {
        expect(errors.some(s => s.type === 'tool')).toBe(true);
        expect(t.agg_computed_status).toBe('error');
      }
      for (const e of errors.filter(s => s.type === 'tool')) {
        expect(e.error_type).toBeTruthy();
        expect(e.error).toBeTruthy();
      }
    }
  });

  it('tokens and cost are the sums of the model steps, and a step never starts before its run', () => {
    for (const t of all()) {
      const spans = spansOf(t.id);
      const llm = spans.filter(s => s.type === 'llm');
      expect(llm.length).toBeGreaterThanOrEqual(2);
      expect(t.agg_total_tokens).toBe(llm.reduce((a, s) => a + s.total_tokens!, 0));
      expect(t.agg_total_cost!).toBeCloseTo(llm.reduce((a, s) => a + s.total_cost!, 0), 4);
      for (const s of spans) expect(parseTs(s.start_time)!).toBeGreaterThanOrEqual(parseTs(t.start_time)!);
    }
  });

  it('produces repeating failure patterns from the failed runs', () => {
    const failed = all().filter(t => t.agg_error_count! > 0);
    const patterns = failurePatterns(Object.fromEntries(failed.map(t => [t.id, spansOf(t.id)])));
    expect(patterns.length).toBeGreaterThanOrEqual(2);
    expect(patterns[0].failures).toBeGreaterThanOrEqual(2);
  });

  it('has no steps for an unknown run', () => {
    expect(demoKytteSpans('00000000-0000-0000-0000-000000000000')).toBeNull();
  });
});

describe('Kytte demo data: issues', () => {
  const issues = () => demoKytteIssues().issues;

  it('counts the runtime and tool issues from the runs', () => {
    const traces = all();
    const errorSteps = traces.reduce((a, t) => a + spansOf(t.id).filter(s => s.status === 'error').length, 0);
    const toolRuns = traces.filter(t => spansOf(t.id).some(s => s.status === 'error' && s.type === 'tool')).length;
    expect(demoKytteIssue('rule_runtime_failure')!.flagged).toBe(errorSteps);
    expect(demoKytteIssue('class_tool_error')!.flagged).toBe(toolRuns);
  });

  it('judge findings add up to the flagged runs that are not failures', () => {
    const judged = issues().filter(i => i.id.startsWith('judge_'));
    expect(judged).toHaveLength(6);
    const flaggedRuns = all().filter(t => t.agg_judge_finding_count === 1 && t.agg_error_count === 0).length;
    const fromIssues = judged.reduce((a, i) => a + i.flagged!, 0) + demoKytteIssue('rule_pii_exposure')!.flagged!;
    expect(fromIssues).toBe(flaggedRuns);
    for (const i of judged) expect(i.judged).toBe(all().length);
  });

  it('covers every fix state and carries what the issue page shows', () => {
    const s = issueSummary(issues());
    expect(s.ready).toBeGreaterThanOrEqual(1);
    expect(s.needsYou).toBeGreaterThanOrEqual(1);
    expect(s.learning).toBeGreaterThanOrEqual(1);
    for (const i of issues()) {
      expect(i.title).toBeTruthy();
      expect(i.detectors!.length + (i.flows?.length ?? 0)).toBeGreaterThan(0);
      if (i.flagged) {
        expect(parseTs(i.first_seen)!).toBeLessThanOrEqual(parseTs(i.last_seen)!);
      }
    }
    const ready = demoKytteIssue('rule_runtime_failure')!;
    const action = ready.flows![0].actions![0];
    expect(action.confidence!).toBeGreaterThanOrEqual(ready.flows![0].min_confidence!);
    expect(action.sandbox_passed).toBe(action.sandbox_total);
  });

  it('looks up one issue by id and returns null for an unknown one', () => {
    expect(demoKytteIssue('class_tool_error')!.title).toBe('Tool error');
    expect(demoKytteIssue('nope')).toBeNull();
  });
});

describe('Kytte demo data: clusters', () => {
  it('groups the runs in the window under each view, counts adding up', () => {
    for (const view of ['approach', 'results', 'answer']) {
      const clusters = demoKytteClusters(view, '30d')!;
      expect(clusters.length).toBeGreaterThanOrEqual(2);
      expect(clusters.reduce((a, c) => a + c.count, 0)).toBe(inWindow(all(), '30d', NOW).length);
      for (const c of clusters) {
        expect(c.failure_rate).toBeGreaterThanOrEqual(0);
        expect(c.failure_rate).toBeLessThanOrEqual(1);
      }
    }
    const narrow = demoKytteClusters('approach', '24h')!.reduce((a, c) => a + c.count, 0);
    const wide = demoKytteClusters('approach', '30d')!.reduce((a, c) => a + c.count, 0);
    expect(narrow).toBeLessThan(wide);
  });

  it('rejects an unknown view or window', () => {
    expect(demoKytteClusters('bogus', '30d')).toBeNull();
    expect(demoKytteClusters('approach', '90d')).toBeNull();
  });
});

describe('Kytte demo data: detector catalogue', () => {
  const issues = () => demoKytteIssues().issues;
  const rows = () => catalogueRows(demoKytteJudges().judges, demoKytteRules().rules, issues());

  it('has more detectors than the issues carry, with one judge switched off', () => {
    const { judges } = demoKytteJudges();
    const { rules } = demoKytteRules();
    expect(judges).toHaveLength(7);
    expect(judges.filter(j => !j.active)).toHaveLength(1);
    expect(rules.length).toBeGreaterThanOrEqual(10);
    const attached = new Set(issues().flatMap(i => (i.detectors ?? []).map(d => d.id)));
    expect(judges.length + rules.length).toBeGreaterThan(attached.size);
    expect(new Set(rules.map(r => r.detector_type)).size).toBe(rules.length);
  });

  it('agrees with the issues: judge counts and rule findings are the issue counts, and every issue detector exists', () => {
    const { judges } = demoKytteJudges();
    const { rules } = demoKytteRules();
    for (const i of issues()) {
      for (const d of i.detectors ?? []) {
        const judge = judges.find(j => j.id === d.id);
        const rule = rules.find(r => r.detector_type === d.id);
        expect(judge || rule, `${d.id} must be in the catalogue`).toBeTruthy();
        if (judge) {
          expect(judge.usage!.errors).toBe(d.flagged);
          expect(judge.usage!.total).toBe(d.judged);
        } else {
          expect(rule!.findings).toBe(d.flagged);
        }
      }
    }
  });

  it('links every detector that raises an issue to that issue, and none of the others', () => {
    const linked = rows().filter(r => r.issueId);
    expect(linked.length).toBeGreaterThanOrEqual(8);
    for (const r of linked) expect(demoKytteIssue(r.issueId!)).not.toBeNull();
    expect(rows().filter(r => !r.issueId).length).toBeGreaterThan(0);
  });
});
