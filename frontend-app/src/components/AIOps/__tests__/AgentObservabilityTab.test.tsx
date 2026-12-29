import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import userEvent from '@testing-library/user-event';

const responses = new Map<string, { status: number; body: unknown }>();
vi.mock('../../../utils/apiClient', () => ({
  apiFetch: vi.fn(async (url: string) => {
    const path = url.replace('/api/xamops/kytte', '');
    const hit = [...responses.entries()].find(([k]) => path.startsWith(k));
    const r = hit ? hit[1] : { status: 404, body: { error: 'not found' } };
    return { status: r.status, ok: r.status === 200, json: async () => r.body } as Response;
  }),
}));

import AgentObservabilityTab from '../AgentObservabilityTab';
import { apiFetch } from '../../../utils/apiClient';

const iso = (msAgo: number) => new Date(Date.now() - msAgo).toISOString().replace('Z', '');

const TRACES = {
  total: 3, page: 1, page_size: 1000, has_more: false,
  items: [
    { id: 'aaaaaaaa-1', name: 'Strands Agents', status: 'success', start_time: iso(36e5), end_time: null, duration_ns: 2e9, total_cost: null, total_tokens: null,
      agg_total_cost: 0.03, agg_total_tokens: 3000, agg_span_count: 2, agg_error_count: 0, agg_models: ['claude'], user_question: 'Why is checkout slow?',
      error_type: null, error_message: null, metadata: { agent_name: 'sre_agent_useast', framework: 'strands' } },
    { id: 'bbbbbbbb-2', name: 'Strands Agents', status: 'error', agg_computed_status: 'error', start_time: iso(72e5), end_time: null, duration_ns: 6e9, total_cost: null, total_tokens: null,
      agg_total_cost: 0.01, agg_total_tokens: 1000, agg_span_count: 4, agg_error_count: 2, agg_models: ['claude'], user_question: 'Check EC2 health',
      error_type: 'unknown', error_message: null, metadata: { agent_name: 'sre_agent_useast', framework: 'strands' } },
    { id: 'cccccccc-3', name: 'Strands Agents', status: 'success', start_time: iso(90 * 864e5), end_time: null, duration_ns: 1e9, total_cost: null, total_tokens: null,
      agg_total_cost: 0.5, agg_total_tokens: 1, agg_span_count: 1, agg_error_count: 0, agg_models: ['claude'], user_question: 'Old run outside the window',
      error_type: null, error_message: null, metadata: { agent_name: 'old_agent', framework: 'strands' } },
  ],
};

const ISSUES = {
  issues: [
    { id: 'rule_runtime_failure', source: 'detector-only', title: 'Step failed at runtime', subtitle: 'Reliability rule', category: 'agent_node_failure', detector: 'Rule',
      detection: 'watching', fix: 'learning', remediation: 'autonomous', flagged: 2, judged: null, first_seen: iso(864e5), last_seen: iso(36e5), solved: false,
      detectors: [{ id: 'runtime_failure', name: 'Step failed at runtime', active: true, flagged: 2, judged: null, catches: 'Step failed at runtime', executor: 'Rule', kind: 'rule' }],
      code_fix: { owner: 'agent_logic', change: 'Handle the failure in that step.', look_for: 'the step named in the error' } },
    { id: 'rule_pii_exposure', source: 'detector-only', title: 'Sensitive data revealed in a reply', subtitle: 'Safety rule', category: 'pii', detector: 'Rule',
      detection: 'watching', fix: 'needs-you', flagged: 0, judged: null, first_seen: null, last_seen: null, solved: false, detectors: [] },
  ],
};

const SPANS = {
  items: [
    { id: 'bbbbbbbb-2', trace_id: 'bbbbbbbb-2', parent_id: null, type: 'workflow', name: 'Strands Agents', status: 'error', start_time: iso(72e5), end_time: null, duration_ns: 6e9, error_type: 'unknown', error: 'error status with no message' },
    { id: 's2', trace_id: 'bbbbbbbb-2', parent_id: 'bbbbbbbb-2', type: 'tool', name: 'check_ec2_health', status: 'error', start_time: iso(72e5 - 1000), end_time: null, duration_ns: 8e8,
      error_type: 'ClientError', error: 'InvalidInstanceID.Malformed', input: { instance_id: 'bad' } },
    { id: 's3', trace_id: 'bbbbbbbb-2', parent_id: 'bbbbbbbb-2', type: 'llm', name: 'model', status: 'success', start_time: iso(72e5 - 2000), end_time: null, duration_ns: 1e9,
      model: 'claude', prompt_tokens: 10, completion_tokens: 5, total_tokens: 15, output: { role: 'assistant', content: [{ text: 'The instance id is malformed.' }] } },
  ],
};

const JUDGES = {
  judges: [
    { id: 'j1', name: 'Efficiency Judge', description: 'More steps than the job needed', category: 'behavioral', active: true, usage: { total: 22, errors: 0 } },
    { id: 'j2', name: 'Customer Outcome Judge', description: 'Turns that leave the request unmet', category: 'behavioral', active: false, usage: { total: 0, errors: 0 } },
  ],
};
const RULES = {
  rules: [
    { detector_type: 'runtime_failure', name: 'Step failed at runtime', category: 'reliability', severity: 'high', catches: 'Step failed at runtime', findings: 2, examined: 22, method: 'rule', active: true,
      finding_why: "'{step}' raised an error.", finding_fix: 'Handle the failure in that step.', thresholds: [{ key: 'min_samples', value: 20, label: 'Calls needed' }] },
    { detector_type: 'bloated_prompt', name: 'Prompt repeats a block verbatim', category: 'cost', severity: 'medium', catches: 'A large prompt repeats a block word for word', findings: 0, examined: 22, method: 'rule', active: true },
    { detector_type: 'retry_storm', name: 'Retry storm on a failing tool', category: 'reliability', severity: 'high', catches: 'A failing tool is retried many times', findings: 0, examined: 22, method: 'rule', active: true,
      suspended_until: new Date(Date.now() + 864e5).toISOString(), suspended_reason: 'too noisy' },
  ],
};

beforeEach(() => {
  sessionStorage.clear();
  vi.mocked(apiFetch).mockClear();
  responses.clear();
  responses.set('/traces?', { status: 200, body: TRACES });
  responses.set('/traces/bbbbbbbb-2/spans', { status: 200, body: SPANS });
  responses.set('/issues/rule_runtime_failure', { status: 200, body: ISSUES.issues[0] });
  responses.set('/issues', { status: 200, body: ISSUES });
  responses.set('/clusters', { status: 200, body: [] });
  responses.set('/judges', { status: 200, body: JUDGES });
  responses.set('/rules', { status: 200, body: RULES });
});

const BASE = '/aiops/agent-observability';
const renderAt = (path = `${BASE}/workflows`) => render(
  <MemoryRouter initialEntries={[path]}>
    <Routes><Route path={`${BASE}/*`} element={<AgentObservabilityTab />} /></Routes>
  </MemoryRouter>,
);
// The row of a table cell by its text.
const row = (name: string) => screen.getByText(name, { selector: 'p' }).closest('tr')!;
const openPage = async (name: string) => userEvent.click(await screen.findByRole('link', { name }));

describe('Agent Observability console', () => {
  it('lists the console pages in Kytte order, and no Alerting or Settings', async () => {
    renderAt(BASE);
    const nav = await screen.findByRole('complementary', { name: 'Agent Observability' });
    const names = within(nav).getAllByRole('link').map(a => a.textContent);
    expect(names).toEqual(['Home', 'Workflows', 'Executions', 'Analytics', 'Issues', 'Detectors', 'Clustering', 'Remediation']);
    expect(screen.getByText(/improve your/)).toBeInTheDocument();
    expect(screen.getByText('Worth knowing')).toBeInTheDocument();
  });

  it('shows agents for the default 30-day window, excluding older runs', async () => {
    renderAt();
    expect(await screen.findByText('sre_agent_useast')).toBeInTheDocument();
    expect(screen.queryByText('old_agent')).not.toBeInTheDocument();
    expect(within(row('sre_agent_useast')).getByText('50%')).toBeInTheDocument();
  });

  it('prefers Kytte\'s own agent figures when the proxy reaches them', async () => {
    responses.set('/upstream/v2/workflows/agents', { status: 200, body: { agents: [
      { agent: 'strands|sre_agent_useast', label: 'sre_agent_useast', framework: 'strands', runs: 35, successful_count: 35, failed_count: 0, success_rate: 100, routes: 1, top_workflow: 'Strands Agents', last_seen_at: iso(36e5), avg_duration_seconds: 12.7 },
    ] } });
    renderAt();
    // The local figures show first; Kytte's own replace them once the proxy answers.
    const r = (await screen.findByText('100%')).closest('tr')!;
    expect(within(r).getByText('sre_agent_useast')).toBeInTheDocument();
    expect(within(r).getByText('35')).toBeInTheDocument();
    expect(vi.mocked(apiFetch).mock.calls.map(c => String(c[0]))).toContainEqual(expect.stringMatching(/\/upstream\/v2\/workflows\/agents\?hours=720&limit=200&offset=0/));
  });

  it('opens a workflow and reads its failure patterns from the failed runs\' steps', async () => {
    renderAt();
    fireEvent.click(await screen.findByText('sre_agent_useast'));
    expect(await screen.findByText('ClientError')).toBeInTheDocument();
    expect(screen.getByText('check_ec2_health')).toBeInTheDocument();
    expect(screen.getByText('InvalidInstanceID.Malformed')).toBeInTheDocument();
    expect(screen.getByText('still failed', { exact: false })).toBeInTheDocument();
  });

  it('lists executions with completion and runtime errors, and opens one on the timeline', async () => {
    renderAt();
    await screen.findByText('sre_agent_useast');
    await openPage('Executions');
    const r = (await screen.findByText('Check EC2 health')).closest('tr')!;
    expect(within(r).getByText('Failed')).toBeInTheDocument();
    expect(within(r).getByText('2 errors')).toBeInTheDocument();
    fireEvent.click(r);
    expect(await screen.findByRole('tab', { name: 'Timeline' })).toBeInTheDocument();
    fireEvent.click(await screen.findByText('check_ec2_health'));
    expect(await screen.findByText('ClientError')).toBeInTheDocument();
    fireEvent.click(screen.getByText('model'));
    expect(await screen.findByText(/The instance id is malformed/)).toBeInTheDocument();
  });

  it('searches executions from the Home ask box', async () => {
    renderAt(BASE);
    await userEvent.type(await screen.findByLabelText("Search your agents' runs"), 'EC2{enter}');
    expect(await screen.findByText('Check EC2 health')).toBeInTheDocument();
    expect(screen.queryByText('Why is checkout slow?')).not.toBeInTheDocument();
  });

  it('shows issues with fix states and opens the detail from the issue endpoint', async () => {
    renderAt(`${BASE}/issues`);
    const pii = (await screen.findByText('Sensitive data revealed in a reply')).closest('tr')!;
    expect(within(pii).getByText('Needs your call')).toBeInTheDocument();
    const runtime = screen.getByText('Step failed at runtime').closest('tr')!;
    expect(within(runtime).getByText('Learning')).toBeInTheDocument();
    fireEvent.click(runtime);
    expect(await screen.findByText(/Handle the failure in that step\./)).toBeInTheDocument();
    expect(screen.getByText('How XamOps detects it')).toBeInTheDocument();
  });

  it('narrows issues with a fix: token in the search box', async () => {
    renderAt(`${BASE}/issues`);
    await screen.findByText('Sensitive data revealed in a reply');
    await userEvent.type(screen.getByPlaceholderText('Search issues... try fix:ready'), 'fix:needs-you');
    expect(screen.getByText('Sensitive data revealed in a reply')).toBeInTheDocument();
    expect(screen.queryByText('Step failed at runtime')).not.toBeInTheDocument();
  });

  it('lists the whole detector catalogue with Kytte\'s status labels', async () => {
    renderAt(`${BASE}/detectors`);
    const table = (await screen.findByText('Prompt repeats a block verbatim', { selector: 'p' })).closest('table')!;
    for (const name of ['Efficiency Judge', 'Customer Outcome Judge', 'Step failed at runtime', 'Retry storm on a failing tool']) {
      expect(within(table).getByText(name, { selector: 'p' })).toBeInTheDocument();
    }
    expect(within(row('Customer Outcome Judge')).getByText('Retired')).toBeInTheDocument();
    expect(within(row('Retry storm on a failing tool')).getByText('Paused')).toBeInTheDocument();
    expect(within(row('Step failed at runtime')).getByText('Live')).toBeInTheDocument();
    expect(screen.getByText('5 detectors')).toBeInTheDocument();
  });

  it('filters detectors by type and category, and opens one for its definition', async () => {
    renderAt(`${BASE}/detectors`);
    await screen.findByText('Prompt repeats a block verbatim', { selector: 'p' });
    await userEvent.selectOptions(screen.getByLabelText('Type'), 'judge');
    expect(screen.queryByText('Step failed at runtime', { selector: 'p' })).not.toBeInTheDocument();
    expect(screen.getByText('Efficiency Judge', { selector: 'p' })).toBeInTheDocument();
    await userEvent.selectOptions(screen.getByLabelText('Type'), 'any');
    await userEvent.selectOptions(screen.getByLabelText('Category'), 'cost');
    expect(screen.getByText('Prompt repeats a block verbatim', { selector: 'p' })).toBeInTheDocument();
    expect(screen.queryByText('Efficiency Judge', { selector: 'p' })).not.toBeInTheDocument();
    await userEvent.selectOptions(screen.getByLabelText('Category'), 'any');
    await userEvent.click(row('Step failed at runtime'));
    expect(await screen.findByText('Handle the failure in that step.')).toBeInTheDocument();
    expect(screen.getByText('Calls needed')).toBeInTheDocument();
    expect(screen.getByText('How it runs')).toBeInTheDocument();
  });

  it('falls back to the detectors attached to issues, and says so, when the catalogue cannot load', async () => {
    responses.set('/judges', { status: 502, body: { error: 'kytte_unreachable' } });
    renderAt(`${BASE}/detectors`);
    expect(await screen.findByText(/full catalogue did not load/)).toBeInTheDocument();
    expect(screen.getAllByText('Step failed at runtime').length).toBeGreaterThan(0);
    expect(screen.queryByText('Prompt repeats a block verbatim')).not.toBeInTheDocument();
  });

  it('shows the unclassified fallback when Kytte has no clusters', async () => {
    renderAt(`${BASE}/clustering`);
    expect(await screen.findByText('Grouping your requests')).toBeInTheDocument();
    expect(screen.getByText('Unclassified')).toBeInTheDocument();
  });

  it('lists the code change an issue waits on under Remediation', async () => {
    renderAt(`${BASE}/remediation`);
    expect(await screen.findByText('Needs a code change from you')).toBeInTheDocument();
    expect(screen.getByText('Sensitive data revealed in a reply')).toBeInTheDocument();
  });

  it('sends the accounts selected in the dropdown with every Kytte call', async () => {
    sessionStorage.setItem('selectedAccountIds', JSON.stringify(['605134457560', '111111111111']));
    renderAt();
    await screen.findByText('sre_agent_useast');
    const urls = vi.mocked(apiFetch).mock.calls.map(c => String(c[0]));
    expect(urls.length).toBeGreaterThan(0);
    for (const u of urls) expect(u).toContain('accountIds=605134457560%2C111111111111');
    expect(urls.find(u => u.includes('/traces?'))).toMatch(/\/traces\?page=1&page_size=1000&accountIds=/);
  });

  it('sends no account parameter when nothing is selected', async () => {
    renderAt();
    await screen.findByText('sre_agent_useast');
    for (const c of vi.mocked(apiFetch).mock.calls) expect(String(c[0])).not.toContain('accountIds');
  });

  it('tells a non-admin the data is restricted', async () => {
    responses.set('/traces?', { status: 403, body: null });
    renderAt();
    expect(await screen.findByText('Restricted')).toBeInTheDocument();
  });

  it('says when the key is missing on the server', async () => {
    responses.set('/traces?', { status: 503, body: { error: 'kytte_not_configured' } });
    renderAt();
    await waitFor(() => expect(screen.getByText('Kytte is not configured')).toBeInTheDocument());
  });
});
