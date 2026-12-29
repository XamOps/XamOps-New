import { render, screen, waitFor } from '@testing-library/react';
import { describe, it, expect, vi, beforeEach } from 'vitest';

const apiFetchJson = vi.fn();
vi.mock('../../../utils/apiClient', () => ({ apiFetchJson: (...a: unknown[]) => apiFetchJson(...a) }));

import { SreIncidentChanges, lookbackText } from '../SreIncidentChanges';

const change = (i: number, extra: Record<string, unknown> = {}) => ({
  changeId: `c${i}`, ts: '2026-12-24T09:48:00Z', source: 'DEPLOY_API', category: 'DEPLOY', status: 'SUCCEEDED',
  title: `Deploy checkout-api v1.4${i}`, service: 'checkout-api', environment: 'prod', version: `v1.4${i}`,
  commitSha: '3f9c2ab', repo: 'acme/shop', actor: `dev${i}@example.com`, region: 'us-east-1',
  url: `https://github.com/acme/shop/actions/runs/${i}`, minutesBefore: 12, afterIncidentStarted: false, overlapping: false,
  scope: 'SERVICE', score: 0.82, reason: `Deployed ${10 + i} min before the first alert, on the same service`, ...extra,
});

const reply = (changes: unknown) => ({
  incidentId: 7, accountId: 42, firstAlertAt: '2026-12-24T10:00:00Z', from: '2026-12-24T08:00:00Z', to: '2026-12-24T10:05:00Z',
  considered: 6, changes,
});

const EMPTY = 'No deploys or changes were recorded in the 2 hours before this incident.';
const ERROR = 'Changes could not be loaded. Try again in a moment.';

describe('SreIncidentChanges', () => {
  beforeEach(() => { apiFetchJson.mockReset(); });

  it('renders up to five ranked changes with reason, actor and run link', async () => {
    apiFetchJson.mockResolvedValue(reply([1, 2, 3, 4, 5, 6].map((i) => change(i))));
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getAllByTestId('sre-change-row')).toHaveLength(5));
    expect(apiFetchJson).toHaveBeenCalledWith('/api/xamops/xampulse/alerts/incidents/7/changes');
    expect(screen.getByRole('region', { name: 'Changes before this incident' })).toBeTruthy();
    expect(screen.getByText('Ranked by time, scope and kind. These are candidates, not conclusions.')).toBeTruthy();
    expect(screen.getByText('Deployed 11 min before the first alert, on the same service')).toBeTruthy();
    expect(screen.getByText(/dev1@example\.com/)).toBeTruthy();
    expect(screen.getByText('checkout-api v1.41')).toBeTruthy();
    const links = screen.getAllByRole('link', { name: 'View run' });
    expect(links).toHaveLength(5);
    expect(links[0].getAttribute('href')).toBe('https://github.com/acme/shop/actions/runs/1');
    expect(links[0].getAttribute('target')).toBe('_blank');
    expect(links[0].getAttribute('rel')).toBe('noopener noreferrer');
    expect(screen.queryByText('Deploy checkout-api v1.46')).toBeNull();
    expect(screen.queryByText(/caused/i)).toBeNull();
  });

  it('shows no link for a url that is not https', async () => {
    apiFetchJson.mockResolvedValue(reply([
      change(1, { url: 'http://ci.example.com/run/1' }),
      change(2, { url: 'javascript:alert(1)' }),
      change(3, { url: null, actor: null }),
    ]));
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getAllByTestId('sre-change-row')).toHaveLength(3));
    expect(screen.queryByRole('link')).toBeNull();
    const meta = screen.getAllByTestId('sre-change-row')[2].textContent ?? '';
    expect(meta).toContain('Deploy API · ');
    expect(meta).not.toContain('dev3@example.com');
  });

  it('labels a change after the incident started and one that cannot be told apart', async () => {
    apiFetchJson.mockResolvedValue(reply([
      change(1, { afterIncidentStarted: true, minutesBefore: -3, source: 'CLOUDTRAIL', reason: 'Configuration changed 3 min after the incident started' }),
      change(2, { overlapping: true, source: 'GITHUB' }),
    ]));
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getByText('after the incident started')).toBeTruthy());
    expect(screen.getByText('cannot be told apart')).toBeTruthy();
    expect(screen.getByText('Configuration changed 3 min after the incident started')).toBeTruthy();
  });

  it('shows why AWS changes could not be read, next to the stored changes', async () => {
    apiFetchJson.mockResolvedValue({
      ...reply([change(1, { source: 'CLOUDTRAIL', title: 'Security group sg-1 ingress changed', url: null })]),
      notes: ['AWS changes could not be read: CloudTrail is rate-limiting lookups for this account right now', 7, ''],
    });
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getAllByTestId('sre-change-row')).toHaveLength(1));
    const notes = screen.getAllByTestId('sre-changes-note');
    expect(notes).toHaveLength(1);
    expect(notes[0].textContent).toBe('AWS changes could not be read: CloudTrail is rate-limiting lookups for this account right now');
    expect(screen.getByText('Security group sg-1 ingress changed')).toBeTruthy();
    expect(screen.queryByTestId('sre-changes-error')).toBeNull();
  });
  it('shows the note with the empty state when nothing could be read', async () => {
    apiFetchJson.mockResolvedValue({ ...reply([]), notes: ['AWS changes could not be read: the lookup failed'] });
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getByText(EMPTY)).toBeTruthy());
    expect(screen.getByTestId('sre-changes-note').textContent).toBe('AWS changes could not be read: the lookup failed');
  });
  it('shows no note when the reply has none', async () => {
    apiFetchJson.mockResolvedValue(reply([change(1)]));
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getAllByTestId('sre-change-row')).toHaveLength(1));
    expect(screen.queryByTestId('sre-changes-note')).toBeNull();
  });
  it('shows the empty state with the CI hint when nothing was recorded', async () => {
    apiFetchJson.mockResolvedValue(reply([]));
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getByText(EMPTY)).toBeTruthy());
    expect(screen.getByText(/Setup > Sources/)).toBeTruthy();
  });

  it('names the window the reply covered in the empty state', async () => {
    apiFetchJson.mockResolvedValue({ ...reply([]), from: '2026-12-24T08:30:00Z' });
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getByText('No deploys or changes were recorded in the 90 minutes before this incident.')).toBeTruthy());
    expect(screen.queryByText(EMPTY)).toBeNull();
  });

  it('shows the error state, not the empty state, for a malformed reply', async () => {
    apiFetchJson.mockResolvedValue({ items: [], page: 0 });
    render(<SreIncidentChanges incidentId={7} />);
    await waitFor(() => expect(screen.getByText(ERROR)).toBeTruthy());
    expect(screen.queryByText(/No deploys or changes/)).toBeNull();
    expect(screen.queryByText(/Setup > Sources/)).toBeNull();
  });

  it('shows a skeleton while loading and the error state after a failed request', async () => {
    apiFetchJson.mockImplementation(() => Promise.reject(new Error('HTTP 503')));
    render(<SreIncidentChanges incidentId={8} />);
    expect(screen.getByRole('status', { name: 'Loading changes' })).toBeTruthy();
    await waitFor(() => expect(screen.getByTestId('sre-changes-error').textContent?.trim()).toBe(ERROR));
    expect(screen.queryByText(/No deploys or changes/)).toBeNull();
    expect(screen.queryByText(/Setup > Sources/)).toBeNull();
  });

  it('words the lookback in hours or minutes', () => {
    expect(lookbackText('2026-12-24T08:00:00Z', '2026-12-24T10:00:00Z')).toBe('2 hours');
    expect(lookbackText('2026-12-24T09:00:00Z', '2026-12-24T10:00:00Z')).toBe('1 hour');
    expect(lookbackText('2026-12-24T08:30:00Z', '2026-12-24T10:00:00Z')).toBe('90 minutes');
    expect(lookbackText(undefined, '2026-12-24T10:00:00Z')).toBeNull();
    expect(lookbackText('2026-12-24T10:00:00Z', '2026-12-24T10:00:00Z')).toBeNull();
  });
});
