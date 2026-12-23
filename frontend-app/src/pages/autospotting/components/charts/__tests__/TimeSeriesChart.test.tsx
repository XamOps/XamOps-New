import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import TimeSeriesChart, { niceScale, tickLabel, tipLabel } from '../TimeSeriesChart';
import { RUNNING_SERIES } from '../series';

const chart = (points: Array<{ at: string; values: number[] }>, variant: 'lines' | 'bars' = 'lines') => (
  <TimeSeriesChart variant={variant} series={RUNNING_SERIES} points={points} ariaLabel="Running" emptyText="Nothing yet" />
);
const quarter = (n: number) =>
  Array.from({ length: n }, (_, i) => ({ at: new Date(Date.UTC(2026, 11, 22, 0, 0) + i * 900_000).toISOString(), values: [i % 4, 1] }));

describe('TimeSeriesChart', () => {
  it('draws a single point with a marker, axes and an accessible summary', () => {
    render(chart([{ at: '2026-12-22T06:00:00Z', values: [2, 1] }]));
    const svg = screen.getByRole('img');
    expect(svg).toHaveAccessibleName(/Running\. 1 point, 22 Dec 11:30 IST\. Spot peak 2, On-Demand peak 1/);
    expect(screen.getAllByTestId('chart-point')).toHaveLength(2);
    expect(within(svg).getByText('0')).toBeInTheDocument();
  });
  it('draws two points with a line per series', () => {
    const { container } = render(chart([{ at: '2026-12-22T00:00:00Z', values: [1, 0] }, { at: '2026-12-22T01:00:00Z', values: [2, 1] }]));
    expect(container.querySelectorAll('path')).toHaveLength(2);
    expect(screen.getAllByTestId('chart-point')).toHaveLength(4);
  });
  it('handles 96 points: markers, a hover tooltip per point, hour-of-day ticks in IST', () => {
    const { container } = render(chart(quarter(96)));
    expect(screen.getAllByTestId('chart-point')).toHaveLength(192);
    expect(container.querySelectorAll('rect[tabindex="0"]')).toHaveLength(96);
    expect(within(screen.getByRole('img')).getByText('05:30')).toBeInTheDocument();
    expect(within(screen.getByRole('img')).getByText('IST')).toBeInTheDocument();
  });
  it('drops the markers above 120 points but keeps the lines', () => {
    render(chart(quarter(200)));
    expect(screen.queryAllByTestId('chart-point')).toHaveLength(0);
  });
  it('shows the empty state when every value is zero or there are no points', () => {
    const { rerender } = render(chart([{ at: '2026-12-22T00:00:00Z', values: [0, 0] }, { at: '2026-12-22T01:00:00Z', values: [0, 0] }]));
    expect(screen.getByRole('status')).toHaveTextContent('Nothing yet');
    expect(screen.queryByRole('img')).not.toBeInTheDocument();
    rerender(chart([]));
    expect(screen.getByRole('status')).toHaveTextContent('Nothing yet');
  });
  it('shows value labels on grouped bars for a single day', () => {
    render(chart([{ at: '2026-12-22', values: [3, 5] }], 'bars'));
    const svg = screen.getByRole('img');
    expect(within(svg).getByText('3', { selector: 'text[font-size="9"]' })).toBeInTheDocument();
    expect(within(svg).getByText('5', { selector: 'text[font-size="9"]' })).toBeInTheDocument();
    expect(within(svg).getByText('22 Dec')).toBeInTheDocument();
  });
  it('labels ticks as IST hour for up to 2 days and as day and month beyond', () => {
    expect(tickLabel('2026-12-22T18:30:00Z', 86_400_000)).toBe('00:00');
    expect(tickLabel('2026-12-22T18:30:00Z', 10 * 86_400_000)).toBe('23 Dec');
    expect(tickLabel('2026-12-22', 10 * 86_400_000)).toBe('22 Dec');
    expect(tipLabel('2026-12-22T18:30:00Z')).toBe('23 Dec 00:00 IST');
  });
  it('picks whole-number ticks for counts and tidy steps for money', () => {
    expect(niceScale(1, true)).toEqual({ top: 1, step: 1 });
    expect(niceScale(7, true)).toEqual({ top: 8, step: 2 });
    expect(niceScale(3.6, false).step).toBe(1);
    expect(niceScale(0.4, false).step).toBeCloseTo(0.1);
  });
});
