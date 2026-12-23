import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import { awsAdapter } from '../awsAdapter';
import type { GroupDetail } from '../../../../api/autospottingApi';

const detail = { currentOperation: null } as unknown as GroupDetail;
const TWELVE = ['c7g', 'c6g', 'c6gd', 'c8gd', 'c8g', 'c9g', 'c6gn', 'c7gd', 'c9gd', 'c8gn', 'm6g', 'm8gd'].map(f => `${f}.medium`);

describe('awsAdapter', () => {
  it('shows the Instances tab', () => {
    expect(awsAdapter.supportsInstances).toBe(true);
  });
  it('lists all 12 overrides as wrapping chips, with a row that never truncates', () => {
    const { ConfigFields } = awsAdapter;
    render(<ConfigFields group={detail} current={{ overrides: TWELVE }} />);
    for (const t of TWELVE) expect(screen.getByText(t)).toBeInTheDocument();
    const dd = screen.getByText('c7g.medium').closest('dd')!;
    expect(dd).toHaveClass('break-words', 'min-w-0');
    expect(dd.className).not.toMatch(/truncate|whitespace-nowrap/);
    expect(dd.querySelectorAll('li')).toHaveLength(12);
    expect(screen.getByText('Instance type overrides')).toHaveClass('shrink-0');
  });
  it('shows the live configuration of an ACTIVE group from currentConfig', () => {
    const { ConfigFields } = awsAdapter;
    const group = { group: { state: 'ACTIVE' }, currentOperation: null } as unknown as GroupDetail;
    render(
      <ConfigFields
        group={group}
        current={{
          launchTemplate: { name: 'web-lt', version: '7' },
          instancesDistribution: { onDemandBaseCapacity: 1, onDemandPercentageAboveBaseCapacity: 20, spotAllocationStrategy: 'price-capacity-optimized' },
          overrides: ['c5a.large', 'c6i.large'],
          capacityRebalance: true,
        }}
      />,
    );
    expect(screen.getByText('web-lt (version 7)')).toBeInTheDocument();
    expect(screen.getByText(/On-Demand base 1, 20% On-Demand above base, Spot strategy price-capacity-optimized/)).toBeInTheDocument();
    expect(screen.getByText('c6i.large')).toBeInTheDocument();
    expect(screen.getByText('On')).toBeInTheDocument();
  });
  it('says Not available right now for a live group with no configuration, and keeps the plan hint for an unmanaged one', () => {
    const { ConfigFields } = awsAdapter;
    const live = { group: { state: 'ACTIVE' }, currentOperation: null } as unknown as GroupDetail;
    const { unmount } = render(<ConfigFields group={live} current={null} />);
    expect(screen.getAllByText('Not available right now').length).toBe(4);
    unmount();
    const unmanaged = { group: { state: 'UNMANAGED' }, currentOperation: null } as unknown as GroupDetail;
    render(<ConfigFields group={unmanaged} current={null} />);
    expect(screen.getAllByText('Shown when you review a plan').length).toBeGreaterThan(0);
    expect(screen.queryByText('Not available right now')).not.toBeInTheDocument();
  });
});
