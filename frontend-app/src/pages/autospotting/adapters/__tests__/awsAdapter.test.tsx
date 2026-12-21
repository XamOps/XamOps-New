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
});
