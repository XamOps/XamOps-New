import { describe, it, expect } from 'vitest';
import type { SreIncident, SreInvestigation } from '../sreApi';
import {
  citedCloudTrailEvents, containNowSteps, ec2StatusLines, isSecurityIncident, reportSection,
  ACTIVE_STATES, ageText, foldedLabel, foldTimeline, formatDuration, incidentWindow, investigationStatus, nextStep,
  parseEvidence, parseRemediation, progressSteps, signalLinks, stateChip, TimelineRow,
} from '../sreModel';

const base: SreIncident = {
  id: 7, accountId: 42, title: 'Host down', severity: 'CRITICAL', state: 'OPEN', openedAt: '2026-12-24T10:00:00Z',
};
const inv = (status: SreInvestigation['status'], extra: Partial<SreInvestigation> = {}): SreInvestigation => ({ status, ...extra });
const statuses = (incident: SreIncident, i: SreInvestigation | null) =>
  Object.fromEntries(progressSteps(incident, i).map((s) => [s.id, s.status]));
const fire = (ts: string, value: string) => ({ ts, kind: 'FIRING', text: `Host down is firing on web-1: ${value}. detail` });

describe('sreModel', () => {
  it('asks for the open states as one list', () => {
    expect(ACTIVE_STATES).toBe('OPEN,ACKED,SNOOZED');
  });

  it('gives each state one chip', () => {
    expect(stateChip('OPEN')).toEqual({ label: 'Open', tone: 'red' });
    // Amber, not blue: blue is not one of the four status meanings, and an acknowledged incident still needs attention.
    expect(stateChip('ACKED')).toEqual({ label: 'Acknowledged', tone: 'amber' });
    expect(stateChip('RESOLVED')).toEqual({ label: 'Resolved', tone: 'green' });
    expect(stateChip('SNOOZED')).toEqual({ label: 'Snoozed', tone: 'amber' });
    expect(stateChip('')).toEqual({ label: 'No data', tone: 'grey' });
    expect(stateChip(undefined)).toEqual({ label: 'No data', tone: 'grey' });
  });

  it('formats durations and ages', () => {
    expect(formatDuration(30_000)).toBe('under a minute');
    expect(formatDuration(12 * 60_000)).toBe('12m');
    expect(formatDuration((3 * 60 + 5) * 60_000)).toBe('3h 5m');
    expect(formatDuration((2 * 24 + 4) * 3_600_000)).toBe('2d 4h');
    const now = Date.parse('2026-12-24T13:05:00Z');
    expect(ageText(base, now)).toBe('open 3h 5m');
    expect(ageText({ ...base, state: 'RESOLVED', resolvedAt: '2026-12-24T10:42:00Z' }, now)).toBe('closed in 42m');
    expect(ageText({ ...base, state: 'RESOLVED' }, now)).toBe('resolved');
  });

  it('names the investigation status with its time', () => {
    expect(investigationStatus(null, true)).toEqual({ label: 'Not investigated', at: null });
    expect(investigationStatus(null, false)).toEqual({ label: 'Queued', at: null });
    expect(investigationStatus(inv('PENDING'), false)).toEqual({ label: 'Queued', at: null });
    expect(investigationStatus(inv('RUNNING', { startedAt: 's' }), false)).toEqual({ label: 'Running', at: 's' });
    expect(investigationStatus(inv('DONE', { probableCause: 'c', finishedAt: 'f' }), false)).toEqual({ label: 'Done', at: 'f' });
    expect(investigationStatus(inv('DONE', { finishedAt: 'f' }), false)).toEqual({ label: 'Inconclusive', at: 'f' });
    expect(investigationStatus(inv('FAILED', { finishedAt: 'f' }), false)).toEqual({ label: 'Failed', at: 'f' });
    expect(investigationStatus(inv('SKIPPED', { finishedAt: 'f' }), false)).toEqual({ label: 'Skipped', at: 'f' });
  });

  it('says what to do next for each state', () => {
    expect(nextStep(base, null)).toBe('Acknowledge this incident so others know someone is on it, then follow How to fix below.');
    expect(nextStep({ ...base, state: 'SNOOZED' }, inv('DONE', { probableCause: 'c' }))).toBe('Acknowledge this incident so others know someone is on it, then follow How to fix below.');
    expect(nextStep({ ...base, state: 'ACKED' }, inv('RUNNING'))).toBe("Start with the standard steps in How to fix. XamAI is reading this incident's metrics, logs and history.");
    expect(nextStep({ ...base, state: 'ACKED' }, inv('DONE', { probableCause: 'c' }))).toBe('Follow How to fix below, then check that it worked. XamPulse resolves the incident once it has stayed clear for 15 minutes.');
    expect(nextStep({ ...base, state: 'ACKED' }, inv('FAILED'))).toBe('XamAI did not find a cause. Follow the standard steps in How to fix, check the signals, or use Investigate again.');
    expect(nextStep({ ...base, state: 'RESOLVED' }, null)).toBe('Nothing to do. This incident is resolved.');
  });

  it('marks the step bar from real state only', () => {
    expect(progressSteps(base, null).map((s) => s.label)).toEqual(['Signal', 'Alert', 'Incident', 'Root cause', 'Fix', 'Postmortem']);
    expect(statuses(base, inv('PENDING'))).toEqual({ signal: 'done', alert: 'done', incident: 'current', rootCause: 'current', fix: 'unavailable', postmortem: 'unavailable' });
    expect(statuses({ ...base, state: 'ACKED' }, inv('RUNNING'))).toMatchObject({ incident: 'done', rootCause: 'current' });
    expect(statuses({ ...base, state: 'ACKED' }, inv('DONE', { probableCause: 'c' }))).toMatchObject({ incident: 'done', rootCause: 'done', fix: 'unavailable' });
    expect(statuses({ ...base, state: 'RESOLVED' }, null)).toMatchObject({ incident: 'done', rootCause: 'todo', fix: 'unavailable', postmortem: 'unavailable' });
  });

  it('marks Fix from the knowledge entry', () => {
    const fix = (knowledge: { status: string } | null | undefined) =>
      progressSteps({ ...base, state: 'RESOLVED' }, null, knowledge).find((s) => s.id === 'fix')?.status;
    expect(fix({ status: 'APPROVED' })).toBe('done');
    expect(fix({ status: 'DRAFT' })).toBe('current');
    for (const status of ['PENDING', 'REJECTED', 'SKIPPED', 'FAILED']) expect(fix({ status })).toBe('unavailable');
    expect(fix(null)).toBe('unavailable');
    expect(fix(undefined)).toBe('unavailable');
    expect(progressSteps(base, null, { status: 'APPROVED' }).find((s) => s.id === 'postmortem')?.status).toBe('unavailable');
  });

  it('folds repeated firings of one rule into one row', () => {
    const rows = foldTimeline([
      { ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'Opened' },
      ...[1, 2, 3, 4, 5].map((n) => fire(`2026-12-24T10:0${n}:00Z`, `${90 + n}%`)),
    ]);
    expect(rows).toHaveLength(2);
    expect(rows[0].type).toBe('event');
    const folded = rows[1] as Extract<TimelineRow, { type: 'folded' }>;
    expect(folded).toMatchObject({ type: 'folded', kind: 'FIRING', headline: 'Host down is firing on web-1', count: 5, firstTs: '2026-12-24T10:01:00Z', lastTs: '2026-12-24T10:05:00Z' });
    expect(foldedLabel(folded)).toMatch(/^Host down is firing on web-1, 5 times between .+ and .+$/);
  });

  it('splits folds at state changes and keeps recoveries apart', () => {
    const rows = foldTimeline([
      fire('2026-12-24T10:01:00Z', '1'),
      fire('2026-12-24T10:02:00Z', '2'),
      { ts: '2026-12-24T10:03:00Z', kind: 'ACK', text: 'alice acknowledged' },
      fire('2026-12-24T10:04:00Z', '3'),
      { ts: '2026-12-24T10:05:00Z', kind: 'RECOVERED', text: 'Host down recovered on web-1' },
      fire('2026-12-24T10:06:00Z', '4'),
      { ts: '2026-12-24T10:07:00Z', kind: 'RECOVERED', text: 'Host down recovered on web-1' },
      { ts: '2026-12-24T10:08:00Z', kind: 'COMMENT', text: 'note' },
      { ts: '2026-12-24T10:09:00Z', kind: 'COMMENT', text: 'note' },
    ]);
    expect(rows.map((r) => (r.type === 'folded' ? `${r.kind}x${r.count}` : r.entry.kind))).toEqual([
      'FIRINGx2', 'ACK', 'FIRINGx2', 'RECOVEREDx2', 'COMMENT', 'COMMENT',
    ]);
    expect(foldTimeline(null)).toEqual([]);
  });

  it('folds the same alert with changing values into one row and shows the range', () => {
    const load = (ts: string, v: string) => ({ ts, kind: 'FIRING', text: `Load averaged ${v} over 10 minutes on 2 CPU cores` });
    const cpu = (ts: string, v: string) => ({ ts, kind: 'FIRING', text: `High CPU usage on i-056a54676c53bbd0f (value ${v})` });
    const rows = foldTimeline([
      load('2026-12-09T16:20:00Z', '5.1'), cpu('2026-12-09T16:20:30Z', '0.04'),
      load('2026-12-09T16:21:00Z', '5.4'), cpu('2026-12-09T16:21:19Z', '0.10'),
      load('2026-12-09T16:26:00Z', '3.2'), load('2026-12-09T16:28:00Z', '5.7'),
    ]);
    expect(rows).toHaveLength(2);
    const [a, b] = rows as Extract<TimelineRow, { type: 'folded' }>[];
    expect(a).toMatchObject({ count: 4, headline: 'Load averaged 3.2–5.7 over 10 minutes on 2 CPU cores' });
    // The instance id keeps its digits; only the value varies.
    expect(b).toMatchObject({ count: 2, headline: 'High CPU usage on i-056a54676c53bbd0f (value 0.04–0.1)' });
  });

  it('keeps alerts on different hosts apart', () => {
    const rows = foldTimeline([
      { ts: '2026-12-24T10:01:00Z', kind: 'FIRING', text: 'Host down is firing on web-1' },
      { ts: '2026-12-24T10:02:00Z', kind: 'FIRING', text: 'Host down is firing on web-2' },
      { ts: '2026-12-24T10:03:00Z', kind: 'FIRING', text: 'Host down is firing on i-0abc12345' },
      { ts: '2026-12-24T10:04:00Z', kind: 'FIRING', text: 'Host down is firing on i-0abc12399' },
    ]);
    expect(rows.every((r) => r.type === 'event')).toBe(true);
  });

  it('adds the date to a fold that spans days', () => {
    const [row] = foldTimeline([fire('2026-12-24T10:00:00Z', '1'), fire('2026-12-27T10:00:00Z', '2')]);
    const label = foldedLabel(row as Extract<TimelineRow, { type: 'folded' }>);
    expect(label).toContain(new Date('2026-12-24T10:00:00Z').toLocaleDateString());
  });

  it('keeps the latest EC2 status per host, newest first', () => {
    const t = (ts: string, kind: string, text: string) => ({ ts, kind, text });
    expect(ec2StatusLines([
      t('1', 'OPENED', 'Host down'),
      t('2', 'CONTEXT', 'EC2 status could not be read for i-1: AWS throttled the request.'),
      t('3', 'CONTEXT', 'EC2 status for web-2 (i-2): stopped.'),
      t('4', 'CONTEXT', 'EC2 status for i-1: running, both status checks ok.'),
      t('5', 'COMMENT', 'EC2 status for i-9: typed by a person'),
    ])).toEqual(['EC2 status for i-1: running, both status checks ok.', 'EC2 status for web-2 (i-2): stopped.']);
    expect(ec2StatusLines(undefined)).toEqual([]);
  });
  it('reads the evidence lines of the report', () => {
    const report = [
      'Probable cause: A cron job saturated CPU.',
      'Confidence: HIGH',
      'Evidence:',
      '- CPU at 98% from 10:00',
      '* cron started at 09:59',
      '• load average 12',
      'What to check next:',
      '- the crontab',
    ].join('\n');
    expect(parseEvidence(report)).toEqual(['CPU at 98% from 10:00', 'cron started at 09:59', 'load average 12']);
    expect(parseEvidence('**Evidence:**\n- one')).toEqual(['one']);
    expect(parseEvidence('Probable cause: x')).toEqual([]);
    expect(parseEvidence(null)).toEqual([]);
  });

  it('reads the suggested remediation bullets and leaves the evidence as it was', () => {
    const report = [
      'Probable cause: the deploy chg-1 at 10:02 preceded the error spike',
      'Evidence:',
      '- 5xx at 12% at 10:05',
      'What to check next:',
      '- compare logs before and after 10:02',
      'Suggested remediation:',
      '- Consider rolling back checkout-api to v1.41: the deploy at 10:02 preceded the error spike',
      '* Watch the 5xx rate',
      '',
      'Notes: none',
      '- not a remediation',
    ].join('\n');
    expect(parseRemediation(report)).toEqual([
      'Consider rolling back checkout-api to v1.41: the deploy at 10:02 preceded the error spike',
      'Watch the 5xx rate',
    ]);
    expect(parseEvidence(report)).toEqual(['5xx at 12% at 10:05']);
    expect(parseRemediation('**Suggested remediation:**\n- roll back')).toEqual(['roll back']);
    expect(parseRemediation('**Suggested remediation**: \n- restart nothing')).toEqual(['restart nothing']);
    expect(parseRemediation('Probable cause: x\nEvidence:\n- y')).toEqual([]);
    expect(parseRemediation(null)).toEqual([]);
  });

  it('charts the incident window, capped at seven days', () => {
    const now = Date.parse('2026-12-24T12:00:30Z');
    expect(incidentWindow({ ...base, openedAt: '2026-12-24T10:00:40Z' }, now)).toEqual({
      from: '2026-12-24T09:30:00.000Z', to: '2026-12-24T12:01:00.000Z',
      fromMs: Date.parse('2026-12-24T09:30:00Z'), toMs: Date.parse('2026-12-24T12:01:00Z'),
    });
    const resolved = incidentWindow({ ...base, state: 'RESOLVED', resolvedAt: '2026-12-24T10:20:00Z' }, now);
    expect(resolved.to).toBe('2026-12-24T10:35:00.000Z');
    const long = incidentWindow({ ...base, openedAt: '2026-12-01T00:00:00Z' }, now);
    expect(long.toMs - long.fromMs).toBe(7 * 24 * 3_600_000);
  });

  it('links Logs and the host page for the window', () => {
    const links = signalLinks('i-web-1', 42, { from: '2026-12-24T09:30:00.000Z', to: '2026-12-24T12:01:00.000Z' });
    expect(links.logs).toBe('/xampulse/logs?q=instance%3Ai-web-1&from=2026-12-24T09%3A30%3A00.000Z&to=2026-12-24T12%3A01%3A00.000Z');
    expect(links.host).toBe('/xampulse/hosts/i-web-1?from=2026-12-24T09%3A30%3A00.000Z&to=2026-12-24T12%3A01%3A00.000Z&xpAccount=42');
  });

  it('reads one section of a report by its heading', () => {
    const report = 'What happened: x\nEvidence:\n- CloudTrail: CreateUser by bob at 10:00\n- one\nContain now:\n- Disable key A\n* Close port 22\n\nWhat to check next:\n- look';
    expect(reportSection(report, 'Contain now')).toEqual(['Disable key A', 'Close port 22']);
    expect(reportSection(report, 'What to check next')).toEqual(['look']);
    expect(reportSection('**Contain now:**\n- a', 'Contain now')).toEqual(['a']);
    expect(reportSection(report, 'Missing')).toEqual([]);
    expect(reportSection(null, 'Contain now')).toEqual([]);
    expect(containNowSteps(report)).toEqual(['Disable key A', 'Close port 22']);
    expect(citedCloudTrailEvents(report)).toEqual(['CloudTrail: CreateUser by bob at 10:00']);
    expect(citedCloudTrailEvents('Evidence:\n- CloudTrailish thing\n- cloudtrail DeleteTrail')).toEqual(['cloudtrail DeleteTrail']);
    expect(citedCloudTrailEvents(null)).toEqual([]);
    // parseEvidence is unchanged: every Evidence line, CloudTrail or not.
    expect(parseEvidence(report)).toEqual(['CloudTrail: CreateUser by bob at 10:00', 'one']);
  });

  it('knows a security incident by its origin', () => {
    expect(isSecurityIncident({ origin: 'SECURITY' })).toBe(true);
    expect(isSecurityIncident({ origin: 'security' })).toBe(true);
    expect(isSecurityIncident({ origin: 'RULE' })).toBe(false);
    expect(isSecurityIncident({})).toBe(false);
    expect(isSecurityIncident(null)).toBe(false);
  });
});
