import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { ThrottleRadar, checkedRange, evidenceLabel, formatEvidence } from './ThrottleRadar';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpHostLimits } from '../../../types/xampulse';

const q = (data: XpHostLimits): UseQueryResult<XpHostLimits, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpHostLimits, XpApiError>;

const signals: XpHostLimits['signals'] = [
  { code: 'ena', label: 'AWS network allowances', state: 'LIMITED' },
  { code: 'psi', label: 'CPU, memory and I/O pressure', state: 'OK' },
  { code: 'ebs', label: 'EBS volume and instance limits', state: 'NOT_MEASURED', note: 'Press Refresh in the AWS section.' },
];

describe('ThrottleRadar', () => {
  it('shows each limit with who imposed it, the fix and the measured evidence', () => {
    render(<ThrottleRadar q={q({ instanceId: 'i-1', from: '', to: '', signals, findings: [
      { severity: 'WARNING', code: 'ena_pps', source: 'AWS', title: 'AWS is capping the network', detail: 'd', fix: 'Use a larger size.', evidence: { packets: 4210, per_second: 1.17 } },
    ] })} />);
    const region = screen.getByRole('region', { name: /What can throttle this host/ });
    expect(within(region).getByText('AWS limit')).toBeInTheDocument();
    expect(within(region).getByText('Use a larger size.')).toBeInTheDocument();
    expect(within(region).getByText('packets: 4,210')).toBeInTheDocument();
    expect(within(region).getByText('per second: 1.17/s')).toBeInTheDocument();
    expect(within(region).queryByRole('alert'), 'a warning is not an alert').toBeNull();
  });

  it('says plainly when nothing was hit, and how many checks were measurable', () => {
    render(<ThrottleRadar q={q({ instanceId: 'i-1', from: '', to: '', signals, findings: [] })} />);
    expect(screen.getByText('No limits hit in this range.')).toBeInTheDocument();
    expect(screen.getByText(/2 of 3 limit checks could be measured/)).toBeInTheDocument();
    expect(screen.getByText(/1 check not measurable here/)).toBeInTheDocument();
    expect(screen.getByText('Press Refresh in the AWS section.')).toBeInTheDocument();
  });

  it('names the checked range in the heading line: clock times on one day, dates when it spans days', () => {
    const at = (d: number, h: number, m: number) => new Date(2026, 11, d, h, m).toISOString();
    expect(checkedRange(at(24, 16, 41), at(24, 17, 41))).toBe('16:41 to 17:41');
    expect(checkedRange(at(23, 16, 41), at(24, 16, 41))).toMatch(/23 16:41 to .*24 16:41$/);
    expect(checkedRange('', '')).toBe('');
    render(<ThrottleRadar q={q({ instanceId: 'i-1', from: at(24, 16, 41), to: at(24, 17, 41), signals, findings: [] })} />);
    expect(screen.getByText('Checked 16:41 to 17:41: AWS, kernel and container limits')).toBeInTheDocument();
  });

  it('formats evidence by meaning: shares as percent, percents as is, counts whole', () => {
    expect(formatEvidence('stalled_share', 0.123)).toBe('12%');
    expect(formatEvidence('steal_avg', 0.05)).toBe('5.0%');
    expect(formatEvidence('instance_iops_exceeded_pct', 25)).toBe('25%');
    expect(formatEvidence('window_seconds', 3600)).toBe('3,600 s');
    expect(formatEvidence('packets', 1800.4)).toBe('1,800');
    expect(formatEvidence('heap_max_bytes', 2 * 1024 ** 3)).toBe('2.00 GB');
    expect(formatEvidence('of_limit_pct', 110.00000000000001)).toBe('110%');
  });

  it('names evidence without its unit suffix', () => {
    expect(evidenceLabel('heap_max_bytes')).toBe('heap max');
    expect(evidenceLabel('of_limit_pct')).toBe('of limit');
    expect(evidenceLabel('stalled_share')).toBe('stalled share');
  });
});
