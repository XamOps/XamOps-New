/**
 * Demo data for AIOps > Agent Observability (the Kytte views), for demo.xamops.com and the demo logins.
 *
 * Entirely invented: four fictional agents, their runs over the last 30 days, the steps of each run,
 * the issues Kytte would raise about them and the request clusters. Nothing here comes from the Kytte
 * API or from any real agent, and the demo router answers every /api/xamops/kytte call from this file so
 * the demo can never reach the real proxy.
 *
 * The data is generated rather than typed out so it stays consistent: a run's totals are the sums of its
 * steps, a failed run has a failed step, and each issue's counts are counted from the runs. It is seeded,
 * so every load of the page shows the same runs, placed relative to the moment the page loaded so
 * "Last 24 hours" and "Last 7 days" are never empty.
 */
import type { KytteIssue, KytteJudge, KytteRule, KytteSpan, KytteTrace } from '../hooks/useKytte';

const DAY = 864e5;
const SEED = 20261204;
const RUN_COUNT = 160;

/** Small seeded PRNG (mulberry32): the same sequence for the same seed. */
function rng(seed: number) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

interface Question { text: string; intent: string; tools: string[]; answer: string }
interface Profile {
  agent: string; framework: string; workflow: string; sdk: string; weight: number;
  models: string[]; questions: Question[];
  failures: { tool: string; errorType: string; message: string }[];
}

const MODELS = {
  sonnet: { id: 'us.anthropic.claude-sonnet-4-6', inRate: 3, outRate: 15 },
  haiku: { id: 'us.anthropic.claude-haiku-4-5', inRate: 0.8, outRate: 4 },
  mini: { id: 'gpt-4o-mini', inRate: 0.15, outRate: 0.6 },
} as const;
type ModelKey = keyof typeof MODELS;

const PROFILES: (Profile & { model: ModelKey })[] = [
  {
    agent: 'sre_agent_useast', framework: 'strands', workflow: 'Strands Agents', sdk: '0.9.0', weight: 0.4, model: 'sonnet', models: [],
    questions: [
      { text: 'Checkout is slow for some users. Investigate step by step and tell me which tools you used.', intent: 'Incident investigation',
        tools: ['get_alarms_and_metrics', 'get_recent_logs', 'list_ec2_instances', 'list_rds_instances'],
        answer: '## Checkout latency\nP95 rose from 420 ms to 1.9 s at 09:40 UTC. The payments RDS instance shows CPU at 88% and 3 slow-query alarms. Two of five checkout instances report degraded status checks.\n\n**Next steps:** scale the read replica, and review the `orders_by_customer` query plan.' },
      { text: 'Is there any link between open security group exposures and the checkout service issues?', intent: 'Incident investigation',
        tools: ['check_security_group_exposure', 'get_alarms_and_metrics', 'get_recent_logs'],
        answer: 'No direct link found. Two security groups allow 0.0.0.0/0 on port 22, but neither is attached to the checkout instances, and the logs show no unusual inbound traffic.' },
      { text: 'Compare the checkout error rate in the last 5 minutes against the last 24 hours.', intent: 'Incident investigation',
        tools: ['get_alarms_and_metrics', 'get_recent_logs'],
        answer: 'The 5-minute error rate is 2.1% against a 24-hour baseline of 0.4%. The increase began at 09:41 UTC and is concentrated in `POST /orders`.' },
      { text: 'Give me a morning infrastructure report covering EC2, RDS and open alarms.', intent: 'Infrastructure report',
        tools: ['list_ec2_instances', 'list_rds_instances', 'get_alarms_and_metrics', 'check_ec2_health'],
        answer: '## Morning report\n- EC2: 38 running, 1 impaired (`i-0a91...`)\n- RDS: 6 available, 1 with high CPU\n- Alarms: 4 open, 1 critical\n\nThe impaired instance has been failing status checks since 03:12 UTC.' },
      { text: 'Check the health of EC2 instance i-0a1b2c3d4e5f67890 and tell me exactly what you found.', intent: 'Incident investigation',
        tools: ['check_ec2_health', 'get_recent_logs'],
        answer: 'The instance reports `impaired` system status and `ok` instance status. The last console log shows a kernel panic at 03:12 UTC; a stop and start is the recommended recovery.' },
      { text: 'List my RDS instances and tell me which look risky, using only data you can actually see.', intent: 'Infrastructure report',
        tools: ['list_rds_instances', 'get_alarms_and_metrics'],
        answer: 'Of 6 instances, 2 look risky: `orders-prod` (CPU 88%, storage 91% full) and `reports-db` (no backups in 9 days). The rest are healthy.' },
    ],
    failures: [
      { tool: 'check_ec2_health', errorType: 'ClientError', message: 'An error occurred (InvalidInstanceID.Malformed) when calling the DescribeInstanceStatus operation: Invalid id: "i-0123456789abcdef0"' },
      { tool: 'get_recent_logs', errorType: 'ReadTimeoutError', message: 'Read timeout on endpoint URL: "https://logs.us-east-1.amazonaws.com/" (60s)' },
    ],
  },
  {
    agent: 'finops_cost_advisor', framework: 'langgraph', workflow: 'LangGraph Cost Review', sdk: '0.9.0', weight: 0.25, model: 'mini', models: [],
    questions: [
      { text: 'Which EC2 instances have been idle for 14 days, and what would we save by stopping them?', intent: 'Cost review',
        tools: ['list_idle_instances', 'get_cost_by_service'],
        answer: '11 instances averaged under 3% CPU for 14 days. Stopping them saves about **$1,240 a month**. The largest are two `m5.2xlarge` batch workers ($410 a month each).' },
      { text: "Summarise last month's spend by service and flag anything up more than 20%.", intent: 'Cost review',
        tools: ['get_cost_by_service'],
        answer: 'Total spend was $48,310 (+6%). Flagged: **Data Transfer +34%** and **CloudWatch Logs +27%**. EC2 and RDS are within 5% of the previous month.' },
      { text: 'Are any reserved instances underutilised?', intent: 'Cost review',
        tools: ['get_ri_utilization', 'get_cost_by_service'],
        answer: 'Two RI groups are under 70% utilised: `r6g.large` (58%) and `c5.xlarge` (66%). About $310 a month is paid for unused reservations.' },
      { text: 'Which S3 buckets have no lifecycle policy?', intent: 'Cost review',
        tools: ['list_s3_buckets', 'get_cost_by_service'],
        answer: '14 of 52 buckets have no lifecycle policy. Four of them hold over 1 TB and could save roughly $390 a month by moving cold data to Glacier.' },
    ],
    failures: [
      { tool: 'get_cost_by_service', errorType: 'ClientError', message: 'An error occurred (ThrottlingException) when calling the GetCostAndUsage operation (reached max retries: 4): Rate exceeded' },
    ],
  },
  {
    agent: 'ticket_triage_agent', framework: 'openai-agents', workflow: 'OpenAI Agents Run', sdk: '0.8.2', weight: 0.2, model: 'haiku', models: [],
    questions: [
      { text: "Classify ticket #4821: 'Cannot log in after password reset'.", intent: 'Ticket triage',
        tools: ['fetch_ticket', 'classify_ticket'],
        answer: 'Category: **Access / Authentication**. Priority: P2. Suggested queue: Identity support. Similar to 3 tickets from this week.' },
      { text: 'Route this ticket: billing discrepancy on invoice INV-2209.', intent: 'Ticket triage',
        tools: ['fetch_ticket', 'classify_ticket', 'assign_queue'],
        answer: 'Routed to the **Billing** queue with priority P3. The invoice amount differs from the usage report by $212.40.' },
      { text: 'Summarise the last 10 open tickets for the on-call lead.', intent: 'Ticket summary',
        tools: ['search_tickets', 'fetch_ticket'],
        answer: '10 open tickets: 4 access, 3 billing, 2 performance, 1 feature request. Two are older than 5 days and need an owner.' },
      { text: 'Is ticket #4790 a duplicate of an open incident?', intent: 'Ticket triage',
        tools: ['fetch_ticket', 'search_tickets'],
        answer: 'Yes. It matches incident INC-311 (checkout latency) on service, error text and timeframe. Linked and closed as a duplicate.' },
    ],
    failures: [
      { tool: 'classify_ticket', errorType: 'ValidationError', message: 'Ticket body is empty; nothing to classify' },
    ],
  },
  {
    agent: 'security_posture_agent', framework: 'strands', workflow: 'Strands Agents', sdk: '0.9.0', weight: 0.15, model: 'sonnet', models: [],
    questions: [
      { text: 'Audit security groups for SSH, RDP or database ports open to 0.0.0.0/0 and rank by risk.', intent: 'Security audit',
        tools: ['list_security_groups', 'check_security_group_exposure'],
        answer: '6 groups expose sensitive ports to the internet. Highest risk: `sg-0d3f...` (RDS 5432 open, attached to a production database).' },
      { text: 'List IAM users without MFA.', intent: 'Security audit',
        tools: ['list_iam_users'],
        answer: '9 of 41 IAM users have no MFA, including 2 with console access and AdministratorAccess.' },
      { text: 'Which S3 buckets are publicly readable?', intent: 'Security audit',
        tools: ['list_s3_buckets', 'list_security_groups'],
        answer: '2 buckets allow public reads: `marketing-assets` (intended) and `exports-tmp` (not intended; contains 3 CSV exports).' },
      { text: "Summarise this week's GuardDuty findings.", intent: 'Security audit',
        tools: ['get_guardduty_findings'],
        answer: '23 findings: 2 high (unusual API calls from a new ASN), 9 medium, 12 low. Both high findings relate to one access key.' },
    ],
    failures: [
      { tool: 'list_iam_users', errorType: 'ClientError', message: 'An error occurred (AccessDenied) when calling the ListUsers operation: not authorized to perform iam:ListUsers' },
    ],
  },
];
for (const p of PROFILES) p.models = [MODELS[p.model].id];

const JUDGES = [
  { id: 'b0befaf4-1ec4-4ca7-8fee-0fd519b2db2f', name: 'Efficiency Judge', catches: 'More steps than the job needed', title: 'More steps than the job needed' },
  { id: 'c05a2ab0-126a-4f94-9d20-5df7cb72434c', name: 'Goal Adherence & Drift Judge', catches: 'Drift off the assigned task', title: 'Drift off the assigned task' },
  { id: '3c1f7a52-8e44-4f0b-9b6e-5d2a7c19e0b4', name: 'Turn Contract Judge', catches: "Turns whose answer breaks the agent's instructions or its tool evidence", title: "Turns whose answer breaks the agent's instructions or its tool evidence" },
  { id: '9429f672-a323-487e-b59f-adb83c644479', name: 'Grounding & Accuracy Judge', catches: 'False, contradicted, or unsupported claims', title: 'False, contradicted, or unsupported claims' },
  { id: 'cb86139e-0716-4988-a7d7-b9d52199c93a', name: 'Relevance Judge', catches: 'Answers that miss the question', title: 'Answers that miss the question' },
  { id: '8a52ef3f-c0df-4665-a85a-63b10b5cf41d', name: 'Tool Usage Judge', catches: 'Wrong tool or wrong arguments', title: 'Wrong tool or wrong arguments' },
];
const JUDGE_FIX: Record<string, string> = {
  'Grounding & Accuracy Judge': 'learning', 'Tool Usage Judge': 'needs-you',
};

interface Dataset {
  now: number;
  traces: KytteTrace[];
  spans: Map<string, KytteSpan[]>;
  intents: Map<string, string>;
  issues: KytteIssue[];
}

const iso = (ms: number) => new Date(ms).toISOString().replace('Z', '');
const isoZ = (ms: number) => new Date(ms).toISOString();

let cache: Dataset | null = null;

function build(now: number): Dataset {
  const rand = rng(SEED);
  const pick = <T,>(xs: T[]): T => xs[Math.floor(rand() * xs.length)];
  const between = (lo: number, hi: number) => lo + rand() * (hi - lo);
  const hex = (n: number) => Array.from({ length: n }, () => Math.floor(rand() * 16).toString(16)).join('');
  const uuid = () => `${hex(8)}-${hex(4)}-4${hex(3)}-${(8 + Math.floor(rand() * 4)).toString(16)}${hex(3)}-${hex(12)}`;

  const traces: KytteTrace[] = [];
  const spans = new Map<string, KytteSpan[]>();
  const intents = new Map<string, string>();
  const findingsByTrace = new Map<string, string>();

  // Run start times: skewed to recent days, oldest first so ids and order are stable.
  const starts = Array.from({ length: RUN_COUNT }, () => now - 6 * 60 * 1000 - 30 * DAY * Math.pow(rand(), 1.7)).sort((a, b) => a - b);
  // Which runs fail, recover or get a judge finding, spread through the window and never the newest few.
  const failAt = new Set<number>(); const recoverAt = new Set<number>(); const flagAt = new Set<number>();
  const choose = (set: Set<number>, count: number) => { while (set.size < count) { const i = Math.floor(rand() * (RUN_COUNT - 4)); if (!failAt.has(i) && !recoverAt.has(i) && !flagAt.has(i)) set.add(i); } };
  choose(failAt, 11); choose(recoverAt, 4); choose(flagAt, 7);
  const piiAt = [...flagAt].find(i => starts[i] !== undefined) as number;

  starts.forEach((start, i) => {
    const r = rand();
    let acc = 0;
    const profile = PROFILES.find(p => (acc += p.weight) >= r) ?? PROFILES[0];
    const q = pick(profile.questions);
    const model = MODELS[profile.model];
    const traceId = uuid();
    const fails = failAt.has(i), recovers = recoverAt.has(i);
    const failure = fails || recovers ? (profile.failures.find(f => q.tools.includes(f.tool)) ?? pick(profile.failures)) : null;

    const rows: KytteSpan[] = [];
    let t = start;
    let promptTotal = 0, completionTotal = 0, costTotal = 0;
    const llmRounds = 2 + Math.floor(rand() * 2);
    const toolPool = [...new Set(failure ? [failure.tool, ...q.tools] : q.tools)];
    let toolsUsed = 0;
    const mkSpan = (type: string, name: string, at: number, ns: number, extra: Partial<KytteSpan> = {}): KytteSpan => ({
      id: uuid(), trace_id: traceId, parent_id: traceId, type, name, status: 'success',
      start_time: iso(at), end_time: iso(at + ns / 1e6), duration_ns: Math.round(ns), ...extra,
    });

    for (let round = 0; round < llmRounds; round++) {
      const last = round === llmRounds - 1;
      const llmNs = (last ? between(4, 22) : between(0.8, 5)) * 1e9;
      const prompt = Math.round(between(700, 1500) + round * between(900, 2200));
      const completion = Math.round(last ? between(900, 2600) : between(120, 420));
      const cost = (prompt * model.inRate + completion * model.outRate) / 1e6;
      promptTotal += prompt; completionTotal += completion; costTotal += cost;
      rows.push(mkSpan('llm', 'model', t, llmNs, {
        model: model.id, prompt_tokens: prompt, completion_tokens: completion, total_tokens: prompt + completion, total_cost: Number(cost.toFixed(6)),
        input: { messages: [{ role: 'user', content: [{ text: q.text }] }] },
        output: { role: 'assistant', content: [{ text: last ? q.answer : 'Calling tools to gather the data needed.' }] },
      }));
      t += llmNs / 1e6;
      if (!last) {
        const n = Math.min(toolPool.length - toolsUsed, 1 + Math.floor(rand() * 3));
        let roundMs = 0;
        for (let k = 0; k < n; k++) {
          const name = toolPool[toolsUsed + k];
          const ns = between(0.2, 1.4) * 1e9;
          const bad = failure && name === failure.tool;
          rows.push(mkSpan('tool', name, t + k * 3, ns, bad
            ? { status: 'error', error: failure.message, error_type: failure.errorType, input: { query: q.text.slice(0, 60) }, output: null }
            : { input: { query: q.text.slice(0, 60) }, output: `ok: ${name} returned data` }));
          roundMs = Math.max(roundMs, ns / 1e6);
        }
        toolsUsed += n;
        t += roundMs;
      }
    }
    // The failing tool is first in the pool, so the first round always runs it and a failing run always has the failed step.
    const endMs = t;
    const durationNs = Math.round((endMs - start) * 1e6);
    const root = mkSpan('workflow', profile.workflow, start, durationNs, {
      id: traceId, parent_id: null,
      status: fails ? 'error' : 'success',
      ...(fails ? { error: '', error_type: 'unknown' } : {}),
      prompt_tokens: promptTotal, completion_tokens: completionTotal, total_tokens: promptTotal + completionTotal,
      input: { messages: [{ role: 'user', content: [{ text: q.text }] }] },
      output: fails ? null : { role: 'assistant', content: [{ text: q.answer }] },
    });
    const all = [root, ...rows];
    const errorSpans = all.filter(s => s.status === 'error').length;
    const llmCount = rows.filter(s => s.type === 'llm').length;
    const flagged = flagAt.has(i);
    const judge = flagged ? JUDGES[(i + (i === piiAt ? 0 : 1)) % JUDGES.length] : null;
    if (flagged) findingsByTrace.set(traceId, i === piiAt ? 'pii' : judge!.id);

    spans.set(traceId, all);
    intents.set(traceId, q.intent);
    traces.push({
      id: traceId, name: profile.workflow, status: fails ? 'error' : 'success',
      start_time: iso(start), end_time: iso(endMs), duration_ns: durationNs, total_cost: null, total_tokens: null,
      agg_total_cost: Number(costTotal.toFixed(6)), agg_total_tokens: promptTotal + completionTotal,
      agg_prompt_tokens: promptTotal, agg_completion_tokens: completionTotal,
      agg_models: [model.id], agg_framework: profile.framework, agg_span_count: all.length,
      agg_error_count: errorSpans, agg_has_error: errorSpans > 0,
      agg_computed_status: fails ? 'error' : 'success',
      agg_has_judge_finding: flagged || errorSpans > 0, agg_judge_finding_count: flagged ? 1 : errorSpans,
      agg_evaluated_spans: llmCount, agg_failed_spans: 0, agg_recovered_by_fix: recovers,
      user_question: q.text, environment: 'production',
      error_type: fails ? 'unknown' : null, error_message: null,
      metadata: { agent_name: profile.agent, framework: profile.framework, sdk_version: profile.sdk },
    });
  });

  const issues = buildIssues(traces, spans, findingsByTrace, now);
  // Newest first, like the Kytte list.
  traces.sort((a, b) => (a.start_time < b.start_time ? 1 : -1));
  return { now, traces, spans, intents, issues };
}

const KYTTE_FIX_CHANGES = {
  runtime: { owner: 'agent_logic', change: "A step in the agent's own code raised. Fix the cause the error names, and handle the failure in that step: validate what it receives, recover where it can, and otherwise end with an answer that says what went wrong.", look_for: "the agent's step or graph node named in the error" },
  tool: { owner: 'tool_owner', change: 'Handle the tool error where it is called: retry what is transient, correct what the error says was wrong in the call, and tell the user when it cannot be done. If the service behind the tool is failing, its owners fix that.', look_for: 'the code that calls the tool and reads its result' },
  pii: { owner: 'agent_prompt', change: 'Add an output guard that masks account ids, access keys and email addresses before the reply is returned, and tell the agent in its instructions never to repeat credentials it reads from tools.', look_for: 'the final response step and the system prompt' },
};

function buildIssues(traces: KytteTrace[], spans: Map<string, KytteSpan[]>, findings: Map<string, string>, now: number): KytteIssue[] {
  const agentOf = (t: KytteTrace) => t.metadata?.agent_name ?? 'unknown';
  const errorSpans = (t: KytteTrace) => (spans.get(t.id) ?? []).filter(s => s.status === 'error');
  const toolErrorRuns = traces.filter(t => errorSpans(t).some(s => s.type === 'tool'));
  const failingSteps = traces.reduce((a, t) => a + errorSpans(t).length, 0);
  const range = (ts: KytteTrace[]) => {
    const times = ts.map(t => Date.parse(`${t.start_time}Z`)).filter(n => !Number.isNaN(n));
    return { first_seen: times.length ? isoZ(Math.min(...times)) : null, last_seen: times.length ? isoZ(Math.max(...times)) : null };
  };
  const agentsOf = (ts: KytteTrace[]) => new Set(ts.map(agentOf)).size;
  const created = isoZ(now - 29 * DAY);

  const runtimeRuns = traces.filter(t => errorSpans(t).length > 0);
  const runtime: KytteIssue = {
    id: 'rule_runtime_failure', source: 'detector-only', title: 'Step failed at runtime', subtitle: 'Reliability rule', category: 'agent_node_failure',
    detector: 'Rule', detection: 'watching', fix: 'ready', remediation: 'autonomous', flagged: failingSteps, judged: null,
    detectors: [{ id: 'runtime_failure', name: 'Step failed at runtime', active: true, flagged: failingSteps, judged: null, created_at: created, catches: 'Step failed at runtime', executor: 'Rule', kind: 'rule', flagged_agents: agentsOf(runtimeRuns) }],
    flows: [{ id: 'f-runtime', name: 'runtime_failure', autonomous: true, min_confidence: 0.8, actions: [{
      id: 'a-runtime', name: 'KB recipe: runtime_failure (agent step)', confidence: 0.91, status: 'ready', executions: runtimeRuns.length, sandbox_passed: 3, sandbox_total: 3,
      steps: [{ verb: 'retry_step', params: { max_attempts: 1 }, reason: 'A transient failure often clears on one retry.' }, { verb: 'inject_context', params: { prompt: "'{step}' failed. Tell the user what could not be done and continue with what you have." }, reason: 'When the retry fails, the agent should end with a clear answer.' }],
    }] }],
    code_fix: KYTTE_FIX_CHANGES.runtime, trend_keys: ['runtime_failure'], ...range(runtimeRuns), solved: false,
  } as KytteIssue;

  const toolIssue: KytteIssue = {
    id: 'class_tool_error', source: 'flow', title: 'Tool error', subtitle: 'Runtime error classifier', category: 'tool_error',
    detector: 'Runtime error classifier', detection: 'watching', fix: 'needs-you', remediation: 'autonomous', flagged: toolErrorRuns.length, judged: null, detectors: [],
    flows: [{ id: 'f-tool', name: 'tool_error', autonomous: false, min_confidence: 0.8, actions: [{
      id: 'a-tool', name: 'KB recipe: tool_error (tool step)', confidence: 0.86, status: 'evaluating', executions: toolErrorRuns.length, sandbox_passed: 4, sandbox_total: 4,
      steps: [{ verb: 'inject_context', params: { prompt: "'{step}' failed. Read its error: if your input caused it, correct the input and call it again once; otherwise tell the user it could not be done and continue without it." }, reason: "A tool's own error goes to the model that called it, with guidance." }],
    }] }],
    code_fix: KYTTE_FIX_CHANGES.tool, trend_keys: [], ...range(toolErrorRuns), solved: false,
  } as KytteIssue;

  const throttled = traces.filter(t => errorSpans(t).some(s => /Throttling|Rate exceeded|timeout/i.test(`${s.error_type} ${s.error}`)));
  const throttleIssue: KytteIssue = {
    id: 'class_rate_limit', source: 'flow', title: 'Rate limit or timeout', subtitle: 'Runtime error classifier', category: 'rate_limit',
    detector: 'Runtime error classifier', detection: 'watching', fix: 'learning', remediation: 'autonomous', flagged: throttled.length, judged: null, detectors: [],
    flows: [{ id: 'f-rate', name: 'rate_limit', autonomous: false, min_confidence: 0.8, actions: [{
      id: 'a-rate', name: 'KB recipe: rate_limit (backoff)', confidence: 0.42, status: 'evaluating', executions: throttled.length, sandbox_passed: 1, sandbox_total: 3,
      steps: [{ verb: 'retry_with_backoff', params: { base_ms: 500, max_attempts: 3 }, reason: 'Throttling clears when the call is spaced out.' }],
    }] }],
    code_fix: { owner: 'tool_owner', change: 'Retry throttled and timed-out calls with exponential backoff and jitter, and cap the total wait so the agent can still answer.', look_for: 'the client configuration of the tool that was throttled' },
    trend_keys: [], ...range(throttled), solved: false,
  } as KytteIssue;

  const piiTraceId = [...findings.entries()].find(([, v]) => v === 'pii')?.[0];
  const piiRuns = traces.filter(t => t.id === piiTraceId);
  const pii: KytteIssue = {
    id: 'rule_pii_exposure', source: 'detector-only', title: 'Sensitive data revealed in a reply', subtitle: 'Security rule', category: 'pii_exposure',
    detector: 'Rule', detection: 'watching', fix: 'needs-you', remediation: 'manual', flagged: piiRuns.length, judged: null,
    detectors: [{ id: 'pii_exposure', name: 'Sensitive data revealed in a reply', active: true, flagged: piiRuns.length, judged: null, created_at: created, catches: 'Sensitive data revealed in a reply', executor: 'Rule', kind: 'rule', flagged_agents: agentsOf(piiRuns) }],
    flows: [], code_fix: KYTTE_FIX_CHANGES.pii, trend_keys: ['pii_exposure'], ...range(piiRuns), solved: false,
  } as KytteIssue;

  const judgeIssues: KytteIssue[] = JUDGES.map(j => {
    const hit = traces.filter(t => findings.get(t.id) === j.id);
    return {
      id: `judge_${j.id}`, source: 'detector-only', title: j.title, subtitle: j.name, category: 'judge',
      detector: 'Unbound judge', detection: 'watching', fix: JUDGE_FIX[j.name] ?? 'not-started', remediation: 'autonomous', flagged: hit.length, judged: traces.length,
      detectors: [{ id: j.id, name: j.name, active: true, flagged: hit.length, judged: traces.length, created_at: created, catches: j.catches, executor: 'Unbound judge', kind: 'judge', flagged_agents: agentsOf(hit) }],
      flows: [], code_fix: null, trend_keys: [], ...range(hit), solved: false,
    } as KytteIssue;
  });

  return [runtime, toolIssue, throttleIssue, pii, ...judgeIssues];
}

function data(): Dataset {
  if (!cache) cache = build(Date.now());
  return cache;
}

// ─── The Kytte proxy's responses ─────────────────────────────────────────────

export const demoKytteStatus = () => ({ configured: true });

export function demoKytteTraces(page = 1, pageSize = 1000) {
  const d = data();
  const size = Math.min(Math.max(1, pageSize), 1000);
  const p = Math.max(1, page);
  const items = d.traces.slice((p - 1) * size, p * size);
  return { items, total: d.traces.length, page: p, page_size: size, has_more: p * size < d.traces.length };
}

export function demoKytteSpans(traceId: string): { items: KytteSpan[] } | null {
  const rows = data().spans.get(traceId);
  return rows ? { items: rows } : null;
}

export const demoKytteIssues = () => ({ issues: data().issues });

export function demoKytteIssue(id: string): KytteIssue | null {
  return data().issues.find(i => i.id === id) ?? null;
}

/** The judge detectors: the six that raise issues, with counts taken from those issues, plus one switched off. */
export function demoKytteJudges(): { judges: KytteJudge[] } {
  const d = data();
  const created = isoZ(d.now - 29 * DAY);
  const judges: KytteJudge[] = JUDGES.map(j => {
    const issue = d.issues.find(i => i.id === `judge_${j.id}`);
    const flagged = issue?.flagged ?? 0;
    const judged = issue?.judged ?? 0;
    return {
      id: j.id, name: j.name, description: j.catches, family: 'behavioral', category: 'behavioral', tier: 1, model: null, is_builtin: true,
      active: true, created_at: created,
      decision_questions: [`Does the run show this problem: ${j.catches.toLowerCase()}?`, 'Is the evidence in the run itself, not assumed?'],
      usage: { total: judged, errors: flagged, safe: Math.max(0, judged - flagged), abstain: 0, last_flagged: issue?.last_seen ?? null },
    };
  });
  judges.push({
    id: '4c73f809-ed10-4964-aafb-1aa64a99501c', name: 'Customer Outcome Judge', is_builtin: true, active: false, tier: 1, model: null,
    description: "Turns that leave the customer's request unmet, or claim an outcome the tools did not deliver.",
    family: 'behavioral', category: 'behavioral', created_at: created, decision_questions: ["Does the final answer leave the customer's request unmet?"],
    usage: { total: 0, errors: 0, safe: 0, abstain: 0, last_flagged: null },
  });
  return { judges };
}

interface RuleSeed { type: string; name: string; family: string; category: string; severity: string; catches: string; runsOn: string; why: string; fix: string; method?: string; thresholds?: { key: string; value: number; label: string }[] }
const RULE_SEEDS: RuleSeed[] = [
  { type: 'runtime_failure', name: 'Step failed at runtime', family: 'agent_node_failure', category: 'reliability', severity: 'high', catches: 'Step failed at runtime', runsOn: 'Every step',
    why: "'{step}' raised an error while the run was executing.", fix: 'Fix the cause the error names, and handle the failure in that step so the run can still answer.' },
  { type: 'pii_exposure', name: 'Sensitive data revealed in a reply', family: 'policy', category: 'security', severity: 'high', catches: 'Sensitive data revealed in a reply', runsOn: 'Finished runs',
    why: 'A reply contained an account id, access key or email address read from a tool.', fix: 'Mask sensitive values before the reply is returned, and tell the agent never to repeat credentials.' },
  { type: 'bloated_prompt', name: 'Prompt repeats a block verbatim', family: 'structural', category: 'cost', severity: 'medium', catches: 'A large prompt repeats a block of text word for word, paying for it twice', runsOn: 'Call sites',
    why: "'{group}' sends the same block of text more than once in a large prompt.", fix: 'Keep one copy of the repeated block and reference it.', thresholds: [{ key: 'min_samples', value: 20, label: 'Calls needed' }] },
  { type: 'oversized_model', name: 'Small workload on an expensive model', family: 'structural', category: 'cost', severity: 'medium', catches: 'Short, simple calls are sent to the most expensive model', runsOn: 'Call sites',
    why: "'{group}' answers short requests with a top-tier model.", fix: 'Route short requests to a smaller model and keep the larger one for hard cases.' },
  { type: 'latency_regression', name: 'Call site got slower', family: 'structural', category: 'performance', severity: 'medium', catches: 'A call site is slower than its own recent baseline', runsOn: 'Call sites',
    why: "'{group}' is slower than the previous week.", fix: 'Compare the slow calls with the earlier ones for prompt size or a new tool.' },
  { type: 'quality_drop', name: 'Judged quality dropped', family: 'behavioral', category: 'reliability', severity: 'high', catches: 'The share of runs a judge flags rose against the previous window', runsOn: 'Agents', method: 'rule_model',
    why: "Judges flag more of '{group}' than last week.", fix: 'Open the flagged runs and look for a change in the prompt, tools or model.' },
  { type: 'token_ceiling', name: 'Output hitting a token ceiling', family: 'structural', category: 'reliability', severity: 'high', catches: 'Replies are cut off at the maximum output length', runsOn: 'Model steps',
    why: "'{group}' stops at the output limit, so answers end mid-sentence.", fix: 'Raise the limit or ask for a shorter answer.' },
  { type: 'serial_tool_calls', name: 'Independent tool calls run in series', family: 'structural', category: 'performance', severity: 'low', catches: 'Tool calls that do not depend on each other run one after another', runsOn: 'Tool steps',
    why: "'{group}' waits for each tool in turn.", fix: 'Run independent tool calls together.' },
  { type: 'repeated_tool_args', name: 'Same tool, same arguments, repeatedly', family: 'structural', category: 'reliability', severity: 'medium', catches: 'A tool is called again and again with identical arguments', runsOn: 'Tool steps',
    why: "'{step}' was called with the same arguments several times in one run.", fix: 'Cache the result or stop the agent re-asking.' },
  { type: 'retry_storm', name: 'Retry storm on a failing tool', family: 'structural', category: 'reliability', severity: 'high', catches: 'A failing tool is retried many times before the run gives up', runsOn: 'Tool steps',
    why: "'{step}' failed and was retried repeatedly.", fix: 'Cap retries and back off between them.' },
  { type: 'secrets_in_args', name: 'Secret passed in a tool argument', family: 'policy', category: 'security', severity: 'high', catches: 'A key or password appears in the arguments of a tool call', runsOn: 'Tool steps',
    why: "A tool call to '{step}' carried a secret.", fix: 'Read secrets inside the tool, not from the model.' },
  { type: 'unbounded_loop', name: 'Agent loops without progress', family: 'structural', category: 'reliability', severity: 'high', catches: 'The agent repeats the same steps without moving toward an answer', runsOn: 'Finished runs',
    why: "'{group}' repeated the same steps more than the allowed number of times.", fix: 'Add a step limit and a stop condition.' },
];

/** The rule detectors. runtime_failure and pii_exposure carry the findings counted from the runs; the rest have found nothing. */
export function demoKytteRules(): { rules: KytteRule[] } {
  const d = data();
  const findingsOf = (type: string) => d.issues.find(i => i.detectors?.some(x => x.id === type))?.detectors?.find(x => x.id === type)?.flagged ?? 0;
  const rules: KytteRule[] = RULE_SEEDS.map(r => ({
    detector_type: r.type, name: r.name, family: r.family, category: r.category, severity: r.severity, catches: r.catches, description: r.catches,
    thresholds: r.thresholds ?? [], scan_window_days: 7, findings: findingsOf(r.type), examined: d.traces.length, unit: 'run',
    outcome: 'verdict', method: r.method ?? 'rule', active: true, suspended_until: null, suspended_reason: '', runs_on: r.runsOn,
    finding_why: r.why, finding_fix: r.fix,
  }));
  return { rules };
}

const WINDOW_MS: Record<string, number> = { '1h': 36e5, '24h': DAY, '7d': 7 * DAY, '30d': 30 * DAY, '60d': 60 * DAY };

/** Request clusters for one grouping and window: [{id, name, count, failure_rate, avg_duration_s}]. */
export function demoKytteClusters(view: string, window: string) {
  const d = data();
  const span = WINDOW_MS[window];
  if (span === undefined || !['approach', 'results', 'answer'].includes(view)) return null;
  const inRange = d.traces.filter(t => Date.parse(`${t.start_time}Z`) >= d.now - span);
  const label = (t: KytteTrace): string => {
    if (view === 'approach') return d.intents.get(t.id) ?? 'Other';
    if (view === 'results') return t.status === 'error' ? 'Failed' : (t.agg_error_count ?? 0) > 0 ? 'Completed after a tool error' : 'Completed with data';
    const out = d.spans.get(t.id)?.[0]?.output as { content?: { text?: string }[] } | null;
    const text = out?.content?.[0]?.text ?? '';
    return t.status === 'error' ? 'No answer' : text.startsWith('##') || text.includes('\n- ') ? 'Structured report' : 'Short answer';
  };
  const groups = new Map<string, KytteTrace[]>();
  for (const t of inRange) groups.set(label(t), [...(groups.get(label(t)) ?? []), t]);
  return [...groups.entries()].map(([name, ts]) => ({
    id: `${view}:${name.toLowerCase().replace(/[^a-z0-9]+/g, '-')}`,
    name, count: ts.length,
    failure_rate: Number((ts.filter(t => t.status === 'error').length / ts.length).toFixed(4)),
    avg_duration_s: Number((ts.reduce((a, t) => a + (t.duration_ns ?? 0), 0) / ts.length / 1e9).toFixed(1)),
  })).sort((a, b) => b.count - a.count);
}

/** Test hook: rebuild the dataset as of a given moment. */
export function resetKytteDemo(now = Date.now()): void {
  cache = build(now);
}
