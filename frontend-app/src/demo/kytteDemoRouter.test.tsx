import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import userEvent from '@testing-library/user-event';
import { resolveDemoResponse } from './demoRouter';
import { DEMO_MODE_KEY, DEMO_ROLE_KEY } from './demoConfig';
import AgentObservabilityTab from '../components/AIOps/AgentObservabilityTab';

/**
 * AIOps > Agent Observability on the demo site. Both demo roles answer every /api/xamops/kytte call from
 * the invented data and none may fall through to the real proxy (resolveDemoResponse returning null
 * means "go to the network").
 */
const asRole = (role: 'ROLE_XAMOPS' | 'ROLE_BILLOPS_ADMIN') => {
  sessionStorage.setItem(DEMO_MODE_KEY, 'true');
  sessionStorage.setItem(DEMO_ROLE_KEY, role);
};
const get = async (url: string) => {
  const res = resolveDemoResponse(url);
  expect(res, `${url} must be answered by the demo router`).not.toBeNull();
  return { status: res!.status, body: await res!.json() };
};

beforeEach(() => sessionStorage.clear());
afterEach(() => sessionStorage.clear());

describe.each(['ROLE_XAMOPS', 'ROLE_BILLOPS_ADMIN'] as const)('demo router: Kytte reads as %s', role => {
  beforeEach(() => asRole(role));

  it('answers status, runs, steps, issues and clusters from demo data', async () => {
    expect((await get('/api/xamops/kytte/status?accountIds=demo-aws-001')).body).toEqual({ configured: true });
    const traces = await get('/api/xamops/kytte/traces?page=1&page_size=1000&accountIds=demo-aws-001');
    expect(traces.status).toBe(200);
    expect(traces.body.items.length).toBeGreaterThan(100);
    const id = traces.body.items[0].id;
    expect((await get(`/api/xamops/kytte/traces/${id}/spans?accountIds=demo-aws-001`)).body.items.length).toBeGreaterThan(1);
    expect((await get('/api/xamops/kytte/judges?accountIds=demo-aws-001')).body.judges).toHaveLength(7);
    expect((await get('/api/xamops/kytte/rules?accountIds=demo-aws-001')).body.rules.length).toBeGreaterThanOrEqual(10);
    const issues = await get('/api/xamops/kytte/issues?accountIds=demo-aws-001');
    expect(issues.body.issues.length).toBeGreaterThanOrEqual(8);
    expect((await get(`/api/xamops/kytte/issues/${issues.body.issues[0].id}`)).body.id).toBe(issues.body.issues[0].id);
    const clusters = await get('/api/xamops/kytte/clusters?view=approach&window=30d&accountIds=demo-aws-001');
    expect(clusters.body.length).toBeGreaterThan(1);
  });

  it('pages the runs', async () => {
    const page = (await get('/api/xamops/kytte/traces?page=1&page_size=10')).body;
    expect(page.items).toHaveLength(10);
    expect(page.has_more).toBe(true);
  });

  it('answers 404 for anything it does not know, never an empty 200 or a pass-through', async () => {
    expect((await get('/api/xamops/kytte/traces/00000000-0000-0000-0000-000000000000/spans')).status).toBe(404);
    expect((await get('/api/xamops/kytte/issues/nope')).status).toBe(404);
    expect((await get('/api/xamops/kytte/anything-else')).status).toBe(404);
    expect((await get('/api/xamops/kytte/clusters?view=bogus&window=30d')).status).toBe(400);
  });
});

describe('Agent Observability rendered on the demo data', () => {
  // Real apiFetch, in demo mode: it answers from resolveDemoResponse without touching the network.
  beforeEach(() => {
    asRole('ROLE_XAMOPS');
    vi.spyOn(window, 'fetch').mockRejectedValue(new Error('the demo must not use the network'));
  });
  afterEach(() => vi.restoreAllMocks());

  const BASE = '/aiops/agent-observability';
  const renderAt = (path: string) => render(
    <MemoryRouter initialEntries={[path]}>
      <Routes><Route path={`${BASE}/*`} element={<AgentObservabilityTab />} /></Routes>
    </MemoryRouter>,
  );

  it('shows four agents, then opens a failed run on its timeline', async () => {
    const user = userEvent.setup();
    renderAt(`${BASE}/workflows`);
    for (const agent of ['sre_agent_useast', 'finops_cost_advisor', 'ticket_triage_agent', 'security_posture_agent']) {
      expect(await screen.findByText(agent)).toBeInTheDocument();
    }
    await user.click(screen.getByRole('link', { name: 'Executions' }));
    await user.selectOptions(await screen.findByLabelText('Time range'), 'all');
    await user.selectOptions(screen.getByLabelText('Completion'), 'failed');
    const failed = (await screen.findAllByText('Failed'))
      .map(el => el.closest('tr'))
      .find((tr): tr is HTMLTableRowElement => !!tr && within(tr).queryByText(/errors$/) !== null);
    expect(failed).toBeTruthy();
    await user.click(failed!);
    expect(await screen.findByRole('tab', { name: 'Timeline' })).toBeInTheDocument();
  });

  it('shows the full detector catalogue, with a switched-off judge', async () => {
    renderAt(`${BASE}/detectors`);
    const judge = (await screen.findByText('Customer Outcome Judge', { selector: 'p' })).closest('tr')!;
    expect(within(judge).getByText('Retired')).toBeInTheDocument();
    expect(within(judge.closest('table')!).getByText('Prompt repeats a block verbatim', { selector: 'p' })).toBeInTheDocument();
    expect(screen.queryByText(/full catalogue did not load/)).not.toBeInTheDocument();
  });

  it('shows issues in several fix states and a populated clustering view', async () => {
    const user = userEvent.setup();
    renderAt(`${BASE}/issues`);
    const table = (await screen.findByText('Step failed at runtime')).closest('table')!;
    expect(within(table).getByText('Ready')).toBeInTheDocument();
    expect(within(table).getAllByText('Needs your call').length).toBeGreaterThanOrEqual(1);
    expect(within(table).getAllByText('Learning').length).toBeGreaterThanOrEqual(1);
    await user.click(screen.getByRole('link', { name: 'Clustering' }));
    expect(await screen.findByText('Incident investigation')).toBeInTheDocument();
    expect(screen.queryByText('Grouping your requests')).not.toBeInTheDocument();
  });
});
