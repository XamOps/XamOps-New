import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { CategoryCoverage, categoryParts, coverageWords } from './CategoryCoverage';
import type { XpInfraCategory } from '../../../types/xampulse';

afterEach(cleanup);

const cat = (category: string, label: string, s: Partial<XpInfraCategory>): XpInfraCategory => {
  const c = { category, label, monitored: 0, observed: 0, discovered: 0, stale: 0, offline: 0, unknown: 0, ...s } as XpInfraCategory;
  return { ...c, total: s.total ?? c.monitored + c.observed + c.discovered + c.stale + c.offline + c.unknown };
};

// The shape of XAMMER-UAT's table: most instances discovered only, load balancers partly observed (the 3 today's table dropped).
const UAT: XpInfraCategory[] = [
  cat('EC2', 'EC2 instances', { monitored: 7, stale: 1, discovered: 161, coveragePct: 4.1, running: 38, runningCoveragePct: 18.4 }),
  cat('CONTAINERS', 'Containers', { monitored: 12, note: 'Containers are seen only on hosts with the agent; those on other hosts cannot be counted.' }),
  cat('DATABASES', 'Managed databases and caches', { observed: 2, discovered: 1, note: 'Discovered from AWS. Shown as observed once agents report connections to them.' }),
  cat('LOAD_BALANCING', 'Load balancers and target groups', { observed: 3, discovered: 22, note: 'Discovered from AWS; XamPulse collects no telemetry for these yet.' }),
  cat('NETWORK', 'Networks (VPCs, subnets, gateways)', { discovered: 179, note: 'Discovered from AWS; XamPulse collects no telemetry for these yet.' }),
  cat('SERVERLESS', 'Serverless and orchestration', { discovered: 42, unknown: 11, note: 'Discovered from AWS; XamPulse collects no telemetry for these yet.' }),
  cat('STORAGE', 'EBS volumes', { total: 0 }),
];

describe('categoryParts', () => {
  it('splits a category by state in bar order, drops empty states, and adds up to the total', () => {
    const lb = categoryParts(UAT[3]);
    expect(lb.map((p) => p.words)).toEqual(['3 observed', '22 discovered']);
    expect(lb.reduce((s, p) => s + p.count, 0)).toBe(25);
    expect(categoryParts(UAT[0]).map((p) => p.v)).toEqual(['MONITORED', 'STALE', 'DISCOVERED']);
    expect(categoryParts(cat('X', 'X', { discovered: 1, offline: 1, monitored: 1, unknown: 1, observed: 1, stale: 1 })).map((p) => p.v))
      .toEqual(['MONITORED', 'OBSERVED', 'STALE', 'OFFLINE', 'DISCOVERED', 'UNKNOWN']);
    expect(categoryParts(cat('X', 'X', { discovered: 1179 }))[0].words).toBe('1,179 discovered'); // exact, so a row adds up
  });
});

describe('coverageWords', () => {
  it('says how much XamPulse sees in words, and inventory only where it sees none', () => {
    expect(coverageWords(UAT[1])).toEqual({ text: 'All 12 monitored', quiet: false });
    expect(coverageWords(UAT[2])).toEqual({ text: '2 of 3 observed', quiet: false });
    expect(coverageWords(UAT[3])).toEqual({ text: '3 of 25 observed', quiet: false });
    expect(coverageWords(UAT[4])).toEqual({ text: 'Inventory only', quiet: true });
    expect(coverageWords(cat('X', 'X', { monitored: 2, observed: 1, discovered: 1 }))?.text).toBe('3 of 4 monitored or observed');
    expect(coverageWords(cat('CONTAINERS', 'Containers', { stale: 4 }))?.text).toBe('None reporting now'); // went quiet, not inventory
    expect(coverageWords(cat('SERVICES', 'Detected services', { monitored: 1 }))?.text).toBe('Monitored'); // never "All 1"
    expect(coverageWords(cat('DATABASES', 'Databases', { observed: 2 }))?.text).toBe('Both observed');
    expect(coverageWords(UAT[6])).toBeNull();
  });
});

describe('CategoryCoverage', () => {
  it('shows each row adding up, a percentage only for EC2, no n/a, and the key for the states on the table', () => {
    render(<CategoryCoverage coverage={UAT} azureOnly={false} ready={0} />);
    const card = screen.getByRole('region', { name: 'What XamPulse sees, by category' });
    expect(within(card).queryByText('n/a')).toBeNull();
    const ec2 = within(card).getByRole('row', { name: /EC2 instances/ });
    expect(within(ec2).getByText('38 running; stopped instances cannot report.')).toBeInTheDocument();
    expect(within(ec2).getByText('7 monitored')).toBeInTheDocument();
    expect(within(ec2).getByText('161 discovered')).toBeInTheDocument();
    expect(within(ec2).getByText('169')).toBeInTheDocument();
    expect(within(ec2).getByText('4.1%')).toBeInTheDocument();
    expect(within(ec2).getByText('7 of 169 · 18.4% of the 38 running')).toBeInTheDocument();
    expect(within(ec2).queryByRole('button')).toBeNull(); // nothing can take the agent now
    const lb = within(card).getByRole('row', { name: /Load balancers/ });
    expect(within(lb).getByText('3 observed')).toBeInTheDocument();
    expect(within(lb).getByText('25')).toBeInTheDocument();
    expect(within(lb).getByText('3 of 25 observed')).toBeInTheDocument();
    expect(within(within(card).getByRole('row', { name: /Networks/ })).getByText('Inventory only')).toBeInTheDocument();
    expect(within(card).queryByRole('row', { name: /EBS volumes/ })).toBeNull(); // an empty category other than EC2 is left out
    const key = within(card).getByRole('list', { name: 'What the colours mean' });
    expect(within(key).getAllByRole('listitem').map((li) => li.textContent)).toEqual([
      'Monitored an agent reports now', 'Observed agents saw connections to it', 'Stale its agent stopped reporting',
      'Discovered known from AWS, no telemetry', 'Unknown not enough information to tell',
    ]); // no Offline: nothing on the table is offline
  });

  it('offers the next step on the EC2 row only, and says an empty EC2 row has nothing discovered', () => {
    const onClick = vi.fn();
    const { rerender } = render(<CategoryCoverage coverage={UAT} azureOnly={false} ready={9} readyAction={{ label: 'Enable 9 now', title: 't', onClick }} />);
    const rows = screen.getAllByRole('button', { name: /Enable 9 now/ });
    expect(rows).toHaveLength(1);
    expect(rows[0].closest('tr')).toBe(screen.getByRole('row', { name: /EC2 instances/ }));
    fireEvent.click(rows[0]);
    expect(onClick).toHaveBeenCalledTimes(1);

    rerender(<CategoryCoverage coverage={[cat('EC2', 'Azure VMs', { total: 0 })]} azureOnly ready={0} />);
    const empty = screen.getByRole('row', { name: /Azure VMs/ });
    expect(within(empty).getByText('None discovered')).toBeInTheDocument();
    expect(within(empty).getByText('0')).toBeInTheDocument();
    expect(screen.queryByRole('list', { name: 'What the colours mean' })).toBeNull();
  });

  it('names Azure in the notes and the key when every host is an Azure VM', () => {
    render(<CategoryCoverage coverage={[cat('EC2', 'Azure VMs', { monitored: 2, offline: 1, discovered: 1, coveragePct: 50, running: 3, runningCoveragePct: 66.7 })]} azureOnly ready={0} />);
    expect(screen.getByText('3 running; stopped and deallocated VMs cannot report.')).toBeInTheDocument();
    const key = screen.getByRole('list', { name: 'What the colours mean' });
    expect(within(key).getByText(/Azure reports it stopped/)).toBeInTheDocument();
    expect(within(key).getByText(/known from Azure, no telemetry/)).toBeInTheDocument();
  });
});
