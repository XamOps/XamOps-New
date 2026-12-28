import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import { UsagePanel } from './InsightsTab';
import type { XpUsage } from '../../types/xampulse';
afterEach(cleanup);
const GB = 1024 ** 3;
const usage = {
  byDay: [{ day: '2026-12-22', source: 'nginx', bytesIn: 1 * GB }, { day: '2026-12-22', source: 'app', bytesIn: 1 * GB }, { day: '2026-12-23', source: 'nginx', bytesIn: 1 * GB }],
  bySource: [{ source: 'nginx', bytes: 2 * GB, pct: 66.7 }, { source: 'app', bytes: 1 * GB, pct: 33.3 }],
  hotBytes: GB, archiveBytes: 0, projectedMonthlyCustomerAwsUsd: null, quotaGbPerDay: null,
} as unknown as XpUsage;
describe('UsagePanel ingested-per-day chart', () => {
  it('labels the y axis with byte values on the bars\u2019 scale and names the unit', () => {
    render(<UsagePanel u={usage} />);
    expect(screen.getByTestId('xp-ingest-y-unit')).toHaveTextContent('Data ingested per day (bytes)');
    const ticks = Array.from(screen.getByTestId('xp-ingest-y-axis').children).map((el) => el.textContent);
    expect(ticks).toHaveLength(3);
    expect(ticks[2]).toBe('0 B');
    expect(ticks[0]).toMatch(/2(\.0+)?\s?GB/);
    expect(ticks[1]).toMatch(/1(\.0+)?\s?GB/);
  });
  it('keeps the bars, their day range and the peak', () => {
    render(<UsagePanel u={usage} />);
    expect(screen.getByRole('img', { name: /Daily ingest for 2 days, peak/ }).children).toHaveLength(2);
    expect(screen.getByText('2026-12-22')).toBeInTheDocument();
    expect(screen.getByText('2026-12-23')).toBeInTheDocument();
  });
});
