import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { CategoryCoverage, categoryParts, coverageFinding, coverageWords } from './CategoryCoverage';
import type { XpInfraCategory } from '../../../types/xampulse';

afterEach(cleanup);

const cat = (category: string, label: string, s: Partial<XpInfraCategory>): XpInfraCategory => {
  const c = { category, label, monitored: 0, observed: 0, discovered: 0, stale: 0, offline: 0, unknown: 0, ...s } as XpInfraCategory;
  return { ...c, total: s.total ?? c.monitored + c.observed + c.discovered + c.stale + c.offline + c.unknown };
};

const NONE = 'From AWS; XamPulse collects no telemetry for these yet.';
// XAMMER-UAT's table on 2026-12-24, as the page showed it.
const UAT: XpInfraCategory[] = [
  cat('EC2', 'EC2 instances', { monitored: 2, stale: 145, offline: 4, discovered: 18, coveragePct: 1.2, running: 22, runningCoveragePct: 9.1 }),
  cat('CONTAINERS', 'Containers', { monitored: 12, note: 'Counted only on hosts with the agent; containers on other hosts are not seen.' }),
  cat('DATABASES', 'Managed databases and caches', { discovered: 1, unknown: 2, note: 'From AWS. Seen in traffic once an agent reports a connection to one.' }),
  cat('LOAD_BALANCING', 'Load balancers and target groups', { observed: 2, discovered: 23, note: 'From AWS. Seen in traffic once one calls a monitored host.' }),
  cat('NETWORK', 'Networks (VPCs, subnets, gateways)', { discovered: 179, note: NONE }),
  cat('SERVERLESS', 'Serverless and orchestration', { discovered: 42, unknown: 11, note: NONE }),
  cat('STORAGE', 'EBS volumes', { total: 0 }),
];

describe('categoryParts', () => {
  it('splits a category by state in bar order, in the table words, drops empty states, and adds up to the total', () => {
    const lb = categoryParts(UAT[3]);
    expect(lb.map((p) => p.words)).toEqual(['2 seen in traffic', '23 inventory only']);
    expect(lb.reduce((s, p) => s + p.count, 0)).toBe(25);
    expect(categoryParts(UAT[0]).map((p) => p.words)).toEqual(['2 monitored', '145 stale', '4 offline', '18 inventory only']);
    expect(categoryParts(UAT[0]).reduce((s, p) => s + p.count, 0)).toBe(169);
    expect(categoryParts(UAT[5]).map((p) => p.words)).toEqual(['42 inventory only', '11 state not known']);
    expect(categoryParts(cat('X', 'X', { discovered: 1, offline: 1, monitored: 1, unknown: 1, observed: 1, stale: 1 })).map((p) => p.v))
      .toEqual(['MONITORED', 'OBSERVED', 'STALE', 'OFFLINE', 'DISCOVERED', 'UNKNOWN']);
    expect(categoryParts(cat('X', 'X', { discovered: 1179 }))[0].words).toBe('1,179 inventory only'); // exact, so a row adds up
  });
});

describe('coverageWords', () => {
  it('says how much XamPulse sees in words, and inventory only where it sees none', () => {
    expect(coverageWords(UAT[1])).toEqual({ text: 'All 12 seen', quiet: false });
    expect(coverageWords(UAT[2])).toEqual({ text: 'Inventory only', quiet: true });
    expect(coverageWords(UAT[3])).toEqual({ text: '2 of 25 seen in traffic', quiet: false });
    expect(coverageWords(cat('DATABASES', 'Databases', { observed: 2, discovered: 1 }))?.text).toBe('2 of 3 seen in traffic');
    expect(coverageWords(cat('X', 'X', { monitored: 2, observed: 1, discovered: 1 }))?.text).toBe('3 of 4 seen');
    expect(coverageWords(cat('CONTAINERS', 'Containers', { monitored: 3, stale: 1 }))?.text).toBe('3 of 4 seen');
    expect(coverageWords(cat('CONTAINERS', 'Containers', { stale: 4 }))?.text).toBe('None reporting now'); // went quiet, not inventory
    expect(coverageWords(cat('SERVICES', 'Detected services', { monitored: 1 }))?.text).toBe('Seen'); // never "All 1"
    expect(coverageWords(cat('DATABASES', 'Databases', { observed: 2 }))?.text).toBe('Both seen in traffic');
    expect(coverageWords(UAT[6])).toBeNull();
  });
});

describe('coverageFinding', () => {
  it('says how much of EC2 is monitored, what stopped reporting and what can be enabled, leaving out what is zero', () => {
    expect(coverageFinding(UAT[0], 14)).toEqual({ lead: '2 of 169 EC2 instances', rest: ', 9.1% of the 22 that are running. 145\u00a0have stopped reporting. 14\u00a0more can be enabled now.' });
    expect(coverageFinding(cat('EC2', 'EC2 instances', { monitored: 7, discovered: 2, coveragePct: 77.8, running: 9, runningCoveragePct: 77.8 }), 0))
      .toEqual({ lead: '7 of 9 EC2 instances', rest: ', 77.8% of the 9 that are running.' });
    expect(coverageFinding(cat('EC2', 'Servers (EC2 instances and Azure VMs)', { monitored: 1, stale: 1, coveragePct: 50 }), 0))
      .toEqual({ lead: '1 of 2 servers', rest: '. 1\u00a0has stopped reporting.' });
    expect(coverageFinding(cat('EC2', 'EC2 instances', { total: 0 }), 0)).toBeNull();
    expect(coverageFinding(undefined, 0)).toBeNull();
  });
});

describe('CategoryCoverage', () => {
  it('shows each row adding up, a percentage only for EC2, no n/a, and the key for the states on the table', () => {
    render(<CategoryCoverage coverage={UAT} azureOnly={false} ready={0} />);
    const card = screen.getByRole('region', { name: 'What XamPulse sees, by category' });
    expect(card.querySelector('.xp-vis-find')?.textContent).toBe('XamPulse monitors 2 of 169 EC2 instances, 9.1% of the 22 that are running. 145\u00a0have stopped reporting.');
    expect(within(card).queryByText('n/a')).toBeNull();
    const ec2 = within(card).getByRole('row', { name: /EC2 instances/ });
    expect(within(ec2).getByText('22 running; stopped instances cannot report.')).toBeInTheDocument();
    expect(within(ec2).getByText('145 stale')).toBeInTheDocument();
    expect(within(ec2).getByText('18 inventory only')).toBeInTheDocument();
    expect(within(ec2).getByText('169')).toBeInTheDocument();
    expect(within(ec2).getByText('1.2%')).toBeInTheDocument();
    expect(within(ec2).getByText('2 of 169 · 9.1% of the 22 running')).toBeInTheDocument();
    expect(within(ec2).queryByRole('button')).toBeNull(); // nothing can take the agent now
    const lb = within(card).getByRole('row', { name: /Load balancers/ });
    expect(within(lb).getByText('From AWS. Seen in traffic once one calls a monitored host.')).toBeInTheDocument();
    expect(within(lb).getByText('2 seen in traffic')).toBeInTheDocument();
    expect(within(lb).getByText('25')).toBeInTheDocument();
    expect(within(lb).getByText('2 of 25 seen in traffic')).toBeInTheDocument();
    expect(within(within(card).getByRole('row', { name: /Networks/ })).getByText('Inventory only')).toBeInTheDocument();
    expect(within(card).queryByRole('row', { name: /EBS volumes/ })).toBeNull(); // an empty category other than EC2 is left out
    const key = within(card).getByRole('list', { name: 'What the colours mean' });
    expect(within(key).getAllByRole('listitem').map((li) => li.textContent)).toEqual([
      'Monitored an agent reports now', 'Seen in traffic agents saw connections to it', 'Stale its agent stopped reporting',
      'Offline stopped or removed', 'Inventory only known from AWS, no telemetry', 'State not known',
    ]);
  });

  it('offers the next step on the EC2 row only, says so in the line under the title, and handles an empty EC2 row', () => {
    const onClick = vi.fn();
    const { rerender } = render(<CategoryCoverage coverage={UAT} azureOnly={false} ready={14} readyAction={{ label: 'Enable 14 now', title: 't', onClick }} />);
    expect(document.querySelector('.xp-vis-find')?.textContent).toMatch(/ 14\u00a0more can be enabled now\.$/);
    const buttons = screen.getAllByRole('button', { name: 'Enable 14 now' });
    expect(buttons).toHaveLength(1);
    expect(buttons[0].closest('tr')).toBe(screen.getByRole('row', { name: /EC2 instances/ }));
    fireEvent.click(buttons[0]);
    expect(onClick).toHaveBeenCalledTimes(1);

    rerender(<CategoryCoverage coverage={[cat('EC2', 'Azure VMs', { total: 0 })]} azureOnly ready={0} />);
    const empty = screen.getByRole('row', { name: /Azure VMs/ });
    expect(within(empty).getByText('None discovered')).toBeInTheDocument();
    expect(within(empty).getByText('0')).toBeInTheDocument();
    expect(document.querySelector('.xp-vis-find')).toBeNull();
    expect(screen.queryByRole('list', { name: 'What the colours mean' })).toBeNull();
  });

  it('names Azure in the notes and the key when every host is an Azure VM', () => {
    render(<CategoryCoverage coverage={[cat('EC2', 'Azure VMs', { monitored: 2, offline: 1, discovered: 1, coveragePct: 50, running: 3, runningCoveragePct: 66.7 })]} azureOnly ready={0} />);
    expect(screen.getByText('3 running; stopped and deallocated VMs cannot report.')).toBeInTheDocument();
    expect(screen.getByText('2 of 4 Azure VMs')).toBeInTheDocument();
    const key = screen.getByRole('list', { name: 'What the colours mean' });
    expect(within(key).getByText(/known from Azure, no telemetry/)).toBeInTheDocument();
  });
});
