import { render, screen, waitFor, fireEvent, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';

const apiFetchJson = vi.fn();
vi.mock('../../../utils/apiClient', () => ({ apiFetchJson: (...a: unknown[]) => apiFetchJson(...a) }));
vi.mock('../../../contexts/AccountContext', () => ({ useAccounts: () => ({ selectedAccountIds: ['904f8213-cabb-4591-b6e4-2cb80ac93158'] }) }));
vi.mock('../../../contexts/ThemeContext', () => ({ useTheme: () => ({ theme: 'light' }) }));
const useIncident = vi.fn();
const useHostSummary = vi.fn();
vi.mock('../../../hooks/xampulse/useXamPulseQueries', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../../hooks/xampulse/useXamPulseQueries')>()),
  useXpAccounts: () => ({ data: [{ cloudAccountId: 42, name: 'Prod', state: 'CONNECTED', demo: false }] }),
  useIncident: (...a: unknown[]) => useIncident(...a),
  useHostSummary: (...a: unknown[]) => useHostSummary(...a),
}));

import SreIncidentsPage from '../SreIncidentsPage';
import SreIncidentDetailPage from '../SreIncidentDetailPage';
import { incidentWindow } from '../sreModel';

const incident = {
  id: 7, accountId: 42, title: 'CPU usage above 90%', severity: 'CRITICAL', state: 'OPEN',
  openedAt: '2026-12-24T10:00:00Z', instanceIds: ['i-web-1'],
  timeline: [{ ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'CPU 96% on i-web-1' }],
};

beforeEach(() => {
  useIncident.mockReset();
  useIncident.mockReturnValue({ data: undefined, isLoading: true, error: null });
  useHostSummary.mockReset();
  useHostSummary.mockReturnValue({ data: undefined, isLoading: true, error: null });
});
describe('SRE pages', () => {
  beforeEach(() => apiFetchJson.mockReset());

  it('lists incidents for the selected account with the probable cause', async () => {
    apiFetchJson.mockResolvedValue({
      items: [{ incident, investigation: { status: 'DONE', probableCause: 'A cron job saturated CPU.', confidence: 'MEDIUM' } }],
      page: 0, size: 25, total: 1,
    });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);

    await waitFor(() => expect(screen.getByText('A cron job saturated CPU.')).toBeTruthy());
    expect(screen.getByText('Done, medium confidence')).toBeTruthy();
    expect(apiFetchJson.mock.calls[0][0]).toBe('/api/xamai/sre/incidents?accountId=904f8213-cabb-4591-b6e4-2cb80ac93158&page=0&state=OPEN%2CACKED%2CSNOOZED');
  });

  it('defaults to unresolved incidents and the All tab sends no state', async () => {
    apiFetchJson.mockResolvedValue({ items: [], page: 0, size: 25, total: 0 });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);
    await waitFor(() => expect(screen.getByText(/No incidents for this account/)).toBeTruthy());
    expect(screen.getByRole('tab', { name: 'Unresolved' }).getAttribute('aria-selected')).toBe('true');
    fireEvent.click(screen.getByRole('tab', { name: 'All' }));
    await waitFor(() => expect(apiFetchJson.mock.calls).toHaveLength(2));
    expect(apiFetchJson.mock.calls[1][0]).not.toContain('state=');
  });
  it('shows the owner, the account name and the state with its age', async () => {
    apiFetchJson.mockResolvedValue({
      items: [
        { incident: { ...incident, id: 1, title: 'Disk full' }, investigation: null },
        { incident: { ...incident, id: 2, title: 'Host down', state: 'ACKED', ackBy: 'alice' }, investigation: null },
      ],
      page: 0, size: 25, total: 2,
    });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);
    expect(await screen.findByText('Unassigned')).toBeTruthy();
    expect(screen.getByText('alice')).toBeTruthy();
    expect(screen.getAllByText('Prod')).toHaveLength(2);
    const table = within(screen.getByRole('table'));
    expect(table.getByText('Open')).toBeTruthy();
    expect(table.getByText('Acknowledged')).toBeTruthy();
    expect(screen.getAllByText(/^open /)).toHaveLength(2);
  });
  it('expands a row to show its folded events without leaving the list', async () => {
    apiFetchJson.mockResolvedValue({ items: [{ incident, investigation: null }], page: 0, size: 25, total: 1 });
    useIncident.mockReturnValue({
      data: {
        ...incident,
        timeline: [
          { ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'Opened' },
          { ts: '2026-12-24T10:01:00Z', kind: 'FIRING', text: 'Host down is firing on i-web-1: 0. x' },
          { ts: '2026-12-24T10:02:00Z', kind: 'FIRING', text: 'Host down is firing on i-web-1: 0. y' },
          { ts: '2026-12-24T10:03:00Z', kind: 'FIRING', text: 'Host down is firing on i-web-1: 0. z' },
        ],
      },
      isLoading: false, error: null,
    });
    render(
      <MemoryRouter initialEntries={['/sre']}>
        <Routes>
          <Route path="/sre" element={<SreIncidentsPage />} />
          <Route path="/sre/incidents/:id" element={<p>Incident page</p>} />
        </Routes>
      </MemoryRouter>,
    );
    const toggle = await screen.findByRole('button', { name: `Show events for ${incident.title}` });
    expect(toggle.getAttribute('aria-expanded')).toBe('false');
    fireEvent.click(toggle);
    expect(await screen.findByText(/Host down is firing on i-web-1, 3 times between/)).toBeTruthy();
    expect(useIncident).toHaveBeenCalledWith(7);
    expect(toggle.getAttribute('aria-expanded')).toBe('true');
    expect(screen.queryByText('Incident page')).toBeNull();
  });
  it('points an empty list to the XamPulse alert rules', async () => {
    apiFetchJson.mockResolvedValue({ items: [], page: 0, size: 25, total: 0 });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);
    const link = await screen.findByRole('link', { name: 'Set up alert rules' });
    expect(link.getAttribute('href')).toBe('/xampulse/alerts?view=rules');
  });
  it('filters by state', async () => {
    apiFetchJson.mockResolvedValue({ items: [], page: 0, size: 25, total: 0 });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);
    await waitFor(() => expect(screen.getByText(/No incidents for this account/)).toBeTruthy());

    fireEvent.click(screen.getByRole('tab', { name: 'Open' }));

    await waitFor(() => expect(apiFetchJson.mock.calls[apiFetchJson.mock.calls.length - 1][0]).toContain('state=OPEN'));
  });

  it('shows what EC2 said about the silent host in the Next step box', async () => {
    const ec2 = 'EC2 status for web-prod-1 (i-0123456789abcdef0): running, instance status check failed since 10:41 UTC. Try a reboot and check the system log.';
    apiFetchJson.mockResolvedValue({
      incident: {
        ...incident, title: 'Host down or unreachable', instanceIds: ['i-0123456789abcdef0'],
        timeline: [
          { ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'Host down or unreachable on i-0123456789abcdef0: No data for 5 min' },
          { ts: '2026-12-24T10:00:02Z', kind: 'CONTEXT', text: ec2 },
        ],
      },
      investigation: null,
    });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );
    const box = await screen.findByTestId('sre-ec2-status');
    expect(within(box).getByText('EC2 status')).toBeTruthy();
    expect(within(box).getByText(ec2)).toBeTruthy();
  });
  it('shows no EC2 status line without a CONTEXT event', async () => {
    apiFetchJson.mockResolvedValue({ incident, investigation: null });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );
    await screen.findByText('Next step');
    expect(screen.queryByTestId('sre-ec2-status')).toBeNull();
  });
  it('shows the investigation report, runbooks and the sources checked', async () => {
    apiFetchJson.mockResolvedValue({
      incident,
      investigation: {
        status: 'DONE', probableCause: 'A cron job saturated CPU.', confidence: 'HIGH',
        report: 'Probable cause: A cron job saturated CPU.\nConfidence: HIGH',
        steps: [{ tool: 'get_host_metrics', arguments: '{}' }, { tool: 'search_logs', arguments: '{}', withheld: true }],
        sources: [{ title: 'SRE runbook - High CPU on a host', section: 'How to check', source: 'x' }],
        protection: 'Azure AI Prompt Shields',
      },
    });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );

    await waitFor(() => expect(screen.getByText('Probable cause')).toBeTruthy());
    expect(screen.getByText(/SRE runbook - High CPU on a host/)).toBeTruthy();
    expect(screen.getByText('Checked 2 sources')).toBeTruthy();
    expect(screen.getByText('(withheld for safety)')).toBeTruthy();
    expect(screen.getByText('Screened by Azure AI Prompt Shields')).toBeTruthy();
    expect(within(screen.getByRole('region', { name: 'Timeline' })).getByText('CPU 96% on i-web-1')).toBeTruthy();
    expect(screen.getByTestId('sre-brief-signal').textContent).toContain('CPU 96% on i-web-1');
  });

  it('asks for a fresh investigation', async () => {
    apiFetchJson.mockResolvedValue({ incident: { ...incident, state: 'RESOLVED' }, investigation: { status: 'DONE', probableCause: 'x' } });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );
    await waitFor(() => expect(screen.getByText('Investigate again')).toBeTruthy());
    expect(screen.getByText('Investigate again').closest('button')?.hasAttribute('disabled')).toBe(false);

    fireEvent.click(screen.getByText('Investigate again'));

    await waitFor(() => expect(apiFetchJson.mock.calls.some((c) => c[0] === '/api/xamai/sre/incidents/7/investigate' && c[1]?.method === 'POST')).toBe(true));
  });

  it('labels a resolved incident without an investigation as not investigated, not queued', async () => {
    apiFetchJson.mockResolvedValue({
      items: [
        { incident: { ...incident, id: 1, state: 'RESOLVED' }, investigation: null },
        { incident: { ...incident, id: 2, state: 'OPEN' }, investigation: null },
      ],
      page: 0, size: 25, total: 2,
    });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);

    await waitFor(() => expect(screen.getByText('Not investigated')).toBeTruthy());
    expect(screen.getAllByText('Queued')).toHaveLength(1);
  });

  it('offers Investigate on a resolved incident that has none', async () => {
    apiFetchJson.mockResolvedValue({ incident: { ...incident, state: 'RESOLVED' }, investigation: null });
    render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );
    await waitFor(() => expect(screen.getByText(/resolved before XamAI looked at it/)).toBeTruthy());
    expect(screen.getByRole('button', { name: 'Investigate' }).hasAttribute('disabled')).toBe(false);
  });
});

describe('SRE incident actions', () => {
  const ACTION = '/api/xamops/xampulse/alerts/incidents/7/';
  const detail = () => render(
    <MemoryRouter initialEntries={['/sre/incidents/7']}>
      <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
    </MemoryRouter>,
  );
  // Actions are POSTs; the page also GETs ACTION + 'changes' for the "Changes before this incident" card.
  const actionCalls = () => apiFetchJson.mock.calls.filter((c) => String(c[0]).startsWith(ACTION) && c[1]?.method === 'POST');
  /** Answers reads with the incident in `state` and actions with the incident. */
  const serve = (state: string, extra: Record<string, unknown> = {}) => {
    apiFetchJson.mockImplementation((url: string) => Promise.resolve(String(url).startsWith(ACTION)
      ? { ...incident, state }
      : { incident: { ...incident, state }, investigation: { status: 'DONE', probableCause: 'x' }, ...extra }));
  };

  beforeEach(() => apiFetchJson.mockReset());
  afterEach(() => vi.restoreAllMocks());

  it('acknowledges an open incident through the XamPulse incident action', async () => {
    serve('OPEN');
    detail();
    fireEvent.click(await screen.findByRole('button', { name: 'Acknowledge' }));
    await waitFor(() => expect(actionCalls()).toHaveLength(1));
    const [url, init] = actionCalls()[0];
    expect(url).toBe(`${ACTION}ack`);
    expect(init.method).toBe('POST');
    expect(screen.queryByText(/View only/)).toBeNull();
  });

  it('unacknowledges an acknowledged incident', async () => {
    serve('ACKED');
    detail();
    fireEvent.click(await screen.findByRole('button', { name: 'Unacknowledge' }));
    await waitFor(() => expect(actionCalls().map((c) => c[0])).toEqual([`${ACTION}unack`]));
    expect(screen.queryByRole('button', { name: 'Acknowledge' })).toBeNull();
  });

  it('snoozes for the chosen time', async () => {
    serve('OPEN');
    detail();
    const select = await screen.findByLabelText('Snooze for');
    fireEvent.change(select, { target: { value: '4' } });
    const before = Date.now();
    fireEvent.click(screen.getByRole('button', { name: 'Snooze' }));
    await waitFor(() => expect(actionCalls()).toHaveLength(1));
    const [url, init] = actionCalls()[0];
    expect(url).toBe(`${ACTION}snooze`);
    const until = Date.parse(JSON.parse(init.body).snoozeUntil);
    expect(until - before).toBeGreaterThanOrEqual(4 * 3_600_000 - 1000);
    expect(until - before).toBeLessThanOrEqual(4 * 3_600_000 + 5000);
  });

  it('resolves only after the person confirms', async () => {
    serve('OPEN');
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    detail();
    fireEvent.click(await screen.findByRole('button', { name: 'Resolve' }));
    expect(confirm).toHaveBeenCalledTimes(1);
    expect(actionCalls()).toHaveLength(0);
    confirm.mockReturnValue(true);
    fireEvent.click(screen.getByRole('button', { name: 'Resolve' }));
    await waitFor(() => expect(actionCalls().map((c) => c[0])).toEqual([`${ACTION}resolve`]));
  });

  it('posts a comment and clears the box', async () => {
    serve('OPEN');
    detail();
    const box = await screen.findByLabelText('Comment');
    expect(screen.getByRole('button', { name: 'Comment' }).hasAttribute('disabled')).toBe(true);
    fireEvent.change(box, { target: { value: '  Restarted the cron host  ' } });
    fireEvent.click(screen.getByRole('button', { name: 'Comment' }));
    await waitFor(() => expect(actionCalls()).toHaveLength(1));
    expect(actionCalls()[0][0]).toBe(`${ACTION}comment`);
    expect(JSON.parse(actionCalls()[0][1].body)).toEqual({ comment: 'Restarted the cron host' });
    await waitFor(() => expect((box as HTMLTextAreaElement).value).toBe(''));
  });

  it('a resolved incident offers only a comment', async () => {
    serve('RESOLVED');
    detail();
    await screen.findByLabelText('Comment');
    expect(screen.queryByRole('button', { name: 'Resolve' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Snooze' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Acknowledge' })).toBeNull();
  });

  it("shows the server's reason when an action is refused", async () => {
    apiFetchJson.mockImplementation((url: string) => String(url).startsWith(ACTION)
      ? Promise.reject(new Error('HTTP 409: {"error":{"code":"XP_CONFLICT","message":"The incident is already resolved."}}'))
      : Promise.resolve({ incident: { ...incident, state: 'OPEN' }, investigation: null }));
    detail();
    fireEvent.click(await screen.findByRole('button', { name: 'Acknowledge' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The incident is already resolved.');
  });

  it('shows the host name first with the instance id beside it', async () => {
    serve('OPEN', { hostNames: { 'i-web-1': 'web-prod-1' } });
    detail();
    expect(await screen.findByText('web-prod-1')).toBeTruthy();
    expect(screen.getByText('i-web-1')).toBeTruthy();
  });

  it('acknowledges and resolves (with confirmation) from the list without opening the incident', async () => {
    const list = { items: [{ incident, investigation: null, hostNames: { 'i-web-1': 'web-prod-1' } }], page: 0, size: 25, total: 1 };
    apiFetchJson.mockImplementation((url: string) => Promise.resolve(String(url).startsWith(ACTION) ? incident : list));
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    render(
      <MemoryRouter initialEntries={['/sre']}>
        <Routes>
          <Route path="/sre" element={<SreIncidentsPage />} />
          <Route path="/sre/incidents/:id" element={<p>Incident page</p>} />
        </Routes>
      </MemoryRouter>,
    );
    expect(await screen.findByText('web-prod-1')).toBeTruthy();
    expect(screen.queryByText(/View only/)).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: `Resolve ${incident.title}` }));
    expect(confirm).toHaveBeenCalledTimes(1);
    expect(actionCalls()).toHaveLength(0);
    confirm.mockReturnValue(true);
    fireEvent.click(screen.getByRole('button', { name: `Resolve ${incident.title}` }));
    await waitFor(() => expect(actionCalls().map((c) => c[0])).toEqual([`${ACTION}resolve`]));
    await waitFor(() => expect(screen.getByRole('button', { name: `Acknowledge ${incident.title}` }).hasAttribute('disabled')).toBe(false));
    fireEvent.click(screen.getByRole('button', { name: `Acknowledge ${incident.title}` }));
    await waitFor(() => expect(actionCalls().map((c) => c[0])).toEqual([`${ACTION}resolve`, `${ACTION}ack`]));
    expect(screen.queryByText('Incident page')).toBeNull();
  });
});

describe('SRE incident detail layout', () => {
  const NOW = Date.parse('2026-12-24T11:00:00Z');
  const open = (inc: Record<string, unknown>, investigation: Record<string, unknown> | null, extra: Record<string, unknown> = {}) => {
    apiFetchJson.mockResolvedValue({ incident: { ...incident, ...inc }, investigation, ...extra });
    return render(
      <MemoryRouter initialEntries={['/sre/incidents/7']}>
        <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
      </MemoryRouter>,
    );
  };

  beforeEach(() => apiFetchJson.mockReset());
  afterEach(() => vi.restoreAllMocks());

  it.each([
    ['OPEN', null, 'Acknowledge this incident so others know someone is on it, then follow How to fix below.'],
    ['ACKED', { status: 'RUNNING' }, "Start with the standard steps in How to fix. XamAI is reading this incident's metrics, logs and history."],
    ['ACKED', { status: 'DONE', probableCause: 'A cron job saturated CPU.' }, 'Follow How to fix below, then check that it worked. XamPulse resolves the incident once it has stayed clear for 15 minutes.'],
    ['RESOLVED', { status: 'DONE', probableCause: 'x' }, 'Nothing to do. This incident is resolved.'],
  ])('tells the next step for a %s incident', async (state, inv, text) => {
    open({ state }, inv);
    const box = await screen.findByRole('region', { name: 'Next step' });
    expect(within(box).getByText(text)).toBeTruthy();
  });

  it('marks progress from real state only', async () => {
    open({ state: 'ACKED', ackBy: 'alice' }, { status: 'DONE', probableCause: 'A cron job saturated CPU.' });
    const progress = within(await screen.findByRole('list', { name: 'Progress' }));
    expect(progress.getByLabelText('Signal: done')).toBeTruthy();
    expect(progress.getByLabelText('Incident: done')).toBeTruthy();
    expect(progress.getByLabelText('Root cause: done')).toBeTruthy();
    expect(progress.getByLabelText('Fix: not available yet')).toBeTruthy();
    expect(progress.getByLabelText('Postmortem: not available yet')).toBeTruthy();
    expect(screen.getByText(/Owner: alice/)).toBeTruthy();
  });

  it('folds repeated firings into one timeline line', async () => {
    open({
      timeline: [
        { ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'Opened' },
        { ts: '2026-12-24T10:01:00Z', kind: 'FIRING', text: 'Host down is firing on i-web-1: 0. a' },
        { ts: '2026-12-24T10:02:00Z', kind: 'FIRING', text: 'Host down is firing on i-web-1: 0. b' },
        { ts: '2026-12-24T10:03:00Z', kind: 'FIRING', text: 'Host down is firing on i-web-1: 0. c' },
      ],
    }, null);
    const timeline = within(await screen.findByRole('region', { name: 'Timeline' }));
    expect(timeline.getAllByText(/3 times between/)).toHaveLength(1);
  });

  it('puts the action bar in the header', async () => {
    open({ state: 'OPEN' }, null);
    const header = within(await screen.findByTestId('sre-incident-header'));
    expect(header.getByRole('button', { name: 'Acknowledge' })).toBeTruthy();
    expect(header.getByRole('button', { name: 'Resolve' })).toBeTruthy();
    expect(header.getByText('Open')).toBeTruthy();
  });

  it('charts the incident hosts over the incident window and links to Logs and the host', async () => {
    vi.spyOn(Date, 'now').mockReturnValue(NOW);
    const t = Date.parse('2026-12-24T10:30:00Z');
    useHostSummary.mockReturnValue({
      data: { series: { 'system.cpu.utilization': [[t, 50], [t + 60_000, 55]], 'system.memory.utilization': [[t, 40], [t + 60_000, 42]] } },
      isLoading: false, error: null,
    });
    open({ state: 'OPEN' }, null, { hostNames: { 'i-web-1': 'web-prod-1' } });
    const signals = within(await screen.findByRole('region', { name: 'Signals' }));
    const win = incidentWindow({ state: 'OPEN', openedAt: incident.openedAt }, NOW);
    expect(useHostSummary).toHaveBeenCalledWith(42, 'i-web-1', win.from, win.to);
    expect(signals.getByRole('img', { name: /^CPU on web-prod-1\./ })).toBeTruthy();
    expect(signals.getByRole('img', { name: /^Memory on web-prod-1\./ })).toBeTruthy();
    expect(signals.getByText('CPU and memory on web-prod-1 (i-web-1)')).toBeTruthy();
    expect(signals.getByRole('link', { name: 'Logs' }).getAttribute('href')).toMatch(/^\/xampulse\/logs\?q=instance%3Ai-web-1&/);
    expect(signals.getByRole('link', { name: 'Host metrics' }).getAttribute('href')).toMatch(/^\/xampulse\/hosts\/i-web-1\?.*xpAccount=42/);
  });

  it('shows the top three pieces of evidence and folds the rest', async () => {
    open({ state: 'ACKED' }, {
      status: 'DONE', probableCause: 'A cron job saturated CPU.', confidence: 'HIGH',
      report: 'Probable cause: A cron job saturated CPU.\nEvidence:\n- one\n- two\n- three\n- four\n- five\nWhat to check next:\n- look',
    });
    const top = within(await screen.findByRole('list', { name: 'Top evidence' }));
    expect(top.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['one', 'two', 'three']);
    expect(screen.getByText('2 more')).toBeTruthy();
    expect(screen.getByText('Confidence: high')).toBeTruthy();
  });
});

describe('SRE security incidents', () => {
  const detail = () => render(
    <MemoryRouter initialEntries={['/sre/incidents/7']}>
      <Routes><Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} /></Routes>
    </MemoryRouter>,
  );
  const securityIncident = { ...incident, title: 'GuardDuty HIGH: credential exfiltration', severity: 'HIGH', origin: 'SECURITY' };
  const report = [
    'What happened: An access key was used from an unknown address.',
    'Confidence: MEDIUM',
    'Evidence:',
    '- CloudTrail: CreateAccessKey by arn:aws:iam::123456789012:user/alice from 203.0.113.9 at 10:02',
    '- GuardDuty HIGH finding at 10:01',
    '- cloudtrail: DeleteTrail by alice from 203.0.113.9 at 10:05',
    'Contain now:',
    '- Disable access key AKIAEXAMPLE',
    '- Remove the 0.0.0.0/0 rule on sg-0abc',
    'What to check next:',
    '- Other keys of alice',
  ].join('\n');
  const findings = [{
    source: 'GuardDuty', severity: 'HIGH', title: 'Credential exfiltration', resource: 'i-0123456789abcdef0',
    principal: 'alice', sourceIp: '203.0.113.9', region: 'us-east-1', status: 'ACTIVE', eventTime: '2026-12-24T10:01:00Z',
  }];

  beforeEach(() => apiFetchJson.mockReset());

  it('sends origin=SECURITY only with the Security filter', async () => {
    apiFetchJson.mockResolvedValue({ items: [], page: 0, size: 25, total: 0 });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);
    await waitFor(() => expect(screen.getByText(/No incidents for this account/)).toBeTruthy());
    expect(apiFetchJson.mock.calls[0][0]).not.toContain('origin=');
    const types = within(screen.getByRole('tablist', { name: 'Incident type' }));
    expect(types.getByRole('tab', { name: 'All types' }).getAttribute('aria-selected')).toBe('true');
    fireEvent.click(types.getByRole('tab', { name: 'Security' }));
    await waitFor(() => expect(apiFetchJson.mock.calls).toHaveLength(2));
    expect(apiFetchJson.mock.calls[1][0]).toContain('origin=SECURITY');
    expect(apiFetchJson.mock.calls[1][0]).toContain('state=OPEN%2CACKED%2CSNOOZED');
    await waitFor(() => expect(screen.getByText(/No security incidents for this account/)).toBeTruthy());
  });

  it('badges only SECURITY rows', async () => {
    apiFetchJson.mockResolvedValue({
      items: [
        { incident: { ...securityIncident, id: 1 }, investigation: null },
        { incident: { ...incident, id: 2, title: 'Disk full', origin: 'RULE' }, investigation: null },
        { incident: { ...incident, id: 3, title: 'Host down' }, investigation: null },
      ],
      page: 0, size: 25, total: 3,
    });
    render(<MemoryRouter><SreIncidentsPage /></MemoryRouter>);
    await screen.findByText('Disk full');
    const rows = within(screen.getByRole('table')).getAllByRole('row').slice(1);
    expect(within(rows[0]).getByText('Security')).toBeTruthy();
    expect(within(rows[1]).queryByText('Security')).toBeNull();
    expect(within(rows[2]).queryByText('Security')).toBeNull();
  });

  it('shows the findings, the cited CloudTrail events and the Contain now checklist with no buttons', async () => {
    apiFetchJson.mockResolvedValue({
      incident: securityIncident,
      investigation: { status: 'DONE', probableCause: 'An access key was used from an unknown address.', report,
        steps: [{ tool: 'get_cloudtrail_activity', arguments: '{}' }, { tool: 'search_security_logs', arguments: '{}' }] },
      security: { findings },
    });
    detail();
    const table = within(await screen.findByRole('region', { name: 'Findings' }));
    expect(table.getAllByRole('columnheader').map((th) => th.textContent))
      .toEqual(['Source', 'Severity', 'Title', 'Resource', 'Principal', 'Source IP', 'Region', 'Status']);
    const cells = table.getAllByRole('row')[1];
    for (const v of ['GuardDuty', 'HIGH', 'Credential exfiltration', 'i-0123456789abcdef0', 'alice', '203.0.113.9', 'us-east-1', 'ACTIVE']) {
      expect(within(cells).getByText(v)).toBeTruthy();
    }

    const cited = within(screen.getByRole('region', { name: 'CloudTrail events XamAI cited' }));
    expect(cited.getAllByRole('listitem').map((li) => li.textContent)).toEqual([
      'CloudTrail: CreateAccessKey by arn:aws:iam::123456789012:user/alice from 203.0.113.9 at 10:02',
      'cloudtrail: DeleteTrail by alice from 203.0.113.9 at 10:05',
    ]);

    const contain = screen.getByRole('region', { name: 'Contain now' });
    expect(within(contain).getByText('Steps for a person. XamAI never runs them.')).toBeTruthy();
    const boxes = within(contain).getAllByRole('checkbox');
    expect(boxes).toHaveLength(2);
    expect(within(contain).getByLabelText('Disable access key AKIAEXAMPLE')).toBeTruthy();
    // The page's own loads (incident, changes, knowledge) land first, so only a tick's call would be new.
    await waitFor(() => expect(apiFetchJson.mock.calls.map((c) => String(c[0]))).toEqual(expect.arrayContaining([
      '/api/xamops/xampulse/alerts/incidents/7/changes', '/api/xamai/knowledge/incidents/7'])));
    const calls = apiFetchJson.mock.calls.length;
    fireEvent.click(boxes[0]);
    expect((boxes[0] as HTMLInputElement).checked).toBe(true);
    // A tick is local: it calls nothing.
    expect(apiFetchJson.mock.calls).toHaveLength(calls);

    for (const name of ['Findings', 'CloudTrail events XamAI cited', 'Contain now']) {
      expect(within(screen.getByRole('region', { name })).queryAllByRole('button')).toHaveLength(0);
    }
    expect(screen.getByText('CloudTrail activity')).toBeTruthy();
    expect(screen.getByText('Login, sudo and account logs')).toBeTruthy();
  });

  it('says when XamAI cited no CloudTrail event', async () => {
    apiFetchJson.mockResolvedValue({ incident: securityIncident, investigation: { status: 'RUNNING' }, security: { findings } });
    detail();
    expect(await screen.findByText('XamAI has not cited any CloudTrail event for this incident.')).toBeTruthy();
    expect(within(screen.getByRole('region', { name: 'Contain now' })).queryAllByRole('checkbox')).toHaveLength(0);
  });

  it('shows none of the security sections on a RULE incident', async () => {
    apiFetchJson.mockResolvedValue({
      incident: { ...incident, origin: 'RULE' },
      investigation: { status: 'DONE', probableCause: 'x', report },
    });
    detail();
    await screen.findByText('Next step');
    expect(screen.queryByTestId('sre-security')).toBeNull();
    expect(screen.queryByRole('region', { name: 'Findings' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'CloudTrail events XamAI cited' })).toBeNull();
    expect(screen.queryByRole('region', { name: 'Contain now' })).toBeNull();
    expect(screen.queryAllByRole('checkbox')).toHaveLength(0);
  });
});
