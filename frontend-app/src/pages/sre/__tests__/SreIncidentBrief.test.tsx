import { render, screen, within } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import { SreIncidentBrief } from '../SreIncidentBrief';
import { fixSteps, reportLine, reportSteps, SrePlaybook } from '../sreModel';
import type { SreIncident, SreInvestigation } from '../sreApi';

const incident: SreIncident = {
  id: 7, accountId: 42, title: 'Disk almost full', severity: 'HIGH', state: 'ACKED', openedAt: '2026-12-24T10:00:00Z',
  instanceIds: ['i-web-1'], origin: 'PREDEFINED',
  timeline: [{ ts: '2026-12-24T10:00:00Z', kind: 'OPENED', text: 'Disk / 93% used on web-1' }],
};
const disk: SrePlaybook = {
  key: 'disk_pressure', title: 'Disk almost full',
  meaning: 'A disk on the server is nearly full.',
  causes: ['Log files that are never rotated'],
  steps: ['See which disk is full: `df -h`.', 'Find what uses the space.'],
  verify: ['`df -h` shows the disk under the threshold.'],
};
const report = [
  'Summary: The root disk on web-1 is 93% full since 10:00 UTC and still filling.',
  'Impact: Writes will fail within about two hours.',
  'Probable cause: /var/log/app grew by 12 GB since the last deploy.',
  'Confidence: HIGH',
  'Evidence:',
  '- Disk / at 93% on web-1 at 10:00',
  'Fix steps:',
  '1. Free space now: `sudo journalctl --vacuum-size=500M` on web-1.',
  '2. Add /var/log/app to logrotate.',
  'Check it worked:',
  '- Disk / under 80% on the Signals chart.',
].join('\n');
const done: SreInvestigation = { status: 'DONE', probableCause: '/var/log/app grew by 12 GB since the last deploy.', confidence: 'HIGH', report };

describe('incident brief', () => {
  it('shows the standard guidance at once, before XamAI has run', () => {
    render(<SreIncidentBrief incident={incident} inv={{ status: 'RUNNING' }} playbook={[disk]} />);
    expect(screen.getByText('A disk on the server is nearly full.')).toBeTruthy();
    expect(screen.getByTestId('sre-brief-signal').textContent).toContain('Disk / 93% used on web-1');
    expect(screen.getByText('Usual causes')).toBeTruthy();
    expect(screen.getByText('Standard steps for Disk almost full')).toBeTruthy();
    const steps = screen.getByRole('list', { name: 'Fix steps' });
    expect(within(steps).getAllByRole('listitem')).toHaveLength(2);
    expect(within(steps).getByText('df -h').tagName).toBe('CODE');
    expect(within(steps).getByRole('button', { name: 'Copy command df -h' })).toBeTruthy();
    expect(screen.getByText(/Nothing here is run by XamAI or XamOps/)).toBeTruthy();
  });

  it("puts XamAI's summary, impact, cause and own fix steps first, with the standard steps folded", () => {
    render(<SreIncidentBrief incident={incident} inv={done} playbook={[disk]} />);
    expect(screen.getByText('The root disk on web-1 is 93% full since 10:00 UTC and still filling.')).toBeTruthy();
    expect(screen.getByText('Writes will fail within about two hours.')).toBeTruthy();
    expect(screen.getByText('Probable cause')).toBeTruthy();
    expect(screen.getByText('Confidence: high')).toBeTruthy();
    expect(screen.getByText('From XamAI, for this incident')).toBeTruthy();
    const steps = screen.getByRole('list', { name: 'Fix steps' });
    expect(within(steps).getAllByRole('listitem')).toHaveLength(2);
    expect(within(steps).getByText('sudo journalctl --vacuum-size=500M')).toBeTruthy();
    expect(screen.getByText('Standard steps for Disk almost full').closest('details')).toBeTruthy();
    expect(within(screen.getByRole('list', { name: 'Check it worked' })).getByText('Disk / under 80% on the Signals chart.')).toBeTruthy();
  });

  it('still shows a fix from an older report that used "Suggested remediation"', () => {
    const old: SreInvestigation = { status: 'DONE', probableCause: 'x', report: 'Probable cause: x\nSuggested remediation:\n- Roll back api to v1.41' };
    render(<SreIncidentBrief incident={incident} inv={old} playbook={[]} />);
    expect(within(screen.getByRole('list', { name: 'Fix steps' })).getByText('Roll back api to v1.41')).toBeTruthy();
  });

  it('shows nothing when there is nothing to say', () => {
    const { container } = render(<SreIncidentBrief incident={{ ...incident, timeline: [] }} inv={null} playbook={[]} />);
    expect(container.innerHTML).toBe('');
  });
});

describe('report helpers', () => {
  it('reads one-line headings and numbered steps', () => {
    expect(reportLine(report, 'Summary')).toBe('The root disk on web-1 is 93% full since 10:00 UTC and still filling.');
    expect(reportLine('**Impact:** users see errors\ncontinuing here\n- bullet', 'Impact')).toBe('users see errors continuing here');
    expect(reportLine('Probable cause: x', 'Summary')).toBeNull();
    expect(reportSteps(report, 'Fix steps')).toEqual([
      'Free space now: `sudo journalctl --vacuum-size=500M` on web-1.', 'Add /var/log/app to logrotate.']);
    expect(fixSteps('Suggested remediation:\n- a')).toEqual(['a']);
    expect(fixSteps(null)).toEqual([]);
  });
});
