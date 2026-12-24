import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { LogActivity, logActivityTotals } from './Visuals';
import type { XpLogHistogramResponse } from '../../../types/xampulse';

const T0 = Date.parse('2026-12-24T06:00:00Z');
const at = (i: number) => new Date(T0 + i * 60_000).toISOString();
// 0: errors (with a fatal) and warnings · 1: info only · 2: the busiest, warnings only · 3: nothing at all
const data: XpLogHistogramResponse = {
  bucketSec: 60,
  buckets: [
    { t: at(0), counts: { INFO: 100, WARN: 10, ERROR: 5, FATAL: 1 } },
    { t: at(1), counts: { INFO: 50 } },
    { t: at(2), counts: { INFO: 200, WARN: 20 } },
    { t: at(3), counts: {} },
  ],
};

const rects = (c: HTMLElement, i: number) => Array.from(c.querySelectorAll(`g[data-bucket="${i}"] rect`));
const fills = (c: HTMLElement, i: number) => rects(c, i).map((r) => r.getAttribute('fill'));
const num = (r: Element, a: string) => Number(r.getAttribute(a));
const rect = (c: HTMLElement, i: number, fill: string) => rects(c, i).find((r) => r.getAttribute('fill') === fill)!;

describe('LogActivity', () => {
  beforeEach(() => {
    vi.spyOn(SVGElement.prototype, 'getBoundingClientRect').mockReturnValue({ left: 0, top: 0, width: 800, height: 120, right: 800, bottom: 120, x: 0, y: 0, toJSON: () => ({}) } as DOMRect);
  });
  afterEach(() => { cleanup(); vi.restoreAllMocks(); });

  it('totals the range: every line, errors counting fatal lines, and warnings', () => {
    expect(logActivityTotals(data)).toEqual({ lines: 386, errors: 6, warnings: 30 });
  });

  it('names each colour with its total in the legend and says it all in words', () => {
    render(<LogActivity data={data} />);
    expect(screen.getByText('log lines').closest('.xp-legend__item')).toHaveTextContent('log lines 386');
    expect(screen.getByText('error').closest('.xp-legend__item')).toHaveTextContent('error 6');
    expect(screen.getByText('warn').closest('.xp-legend__item')).toHaveTextContent('warn 30');
    expect(screen.getByRole('img')).toHaveAccessibleName('Log activity: 386 lines, 6 errors and 30 warnings; at most 220 lines in one interval');
  });

  it('says one line, error or warning in the singular, and a range of nothing as nothing', () => {
    render(<LogActivity data={{ bucketSec: 60, buckets: [{ t: at(0), counts: { WARN: 1 } }, { t: at(1), counts: {} }] }} />);
    expect(screen.getByRole('img')).toHaveAccessibleName('Log activity: 1 line, 0 errors and 1 warning; at most 1 line in one interval');
    cleanup();
    render(<LogActivity data={{ bucketSec: 60, buckets: [{ t: at(0), counts: {} }, { t: at(1), counts: {} }] }} />);
    expect(screen.getByRole('img')).toHaveAccessibleName('Log activity: no log lines in this range');
  });

  it('stands volume on the line and hangs errors from it, warnings beyond them with a 2 px gap, each on its own scale', () => {
    const { container } = render(<LogActivity data={data} />);
    // height 120: a 57 px track above the line, a 6 px gap, a 57 px track below it.
    expect(fills(container, 0)).toEqual(['var(--xp-fill-volume)', 'var(--xp-fill-crit)', 'var(--xp-fill-warn)']);
    const up = rect(container, 0, 'var(--xp-fill-volume)');
    expect(num(up, 'y') + num(up, 'height')).toBeCloseTo(57, 5);
    expect(num(up, 'height')).toBeCloseTo((116 / 220) * 57, 5);
    const err = rect(container, 0, 'var(--xp-fill-crit)');
    const warn = rect(container, 0, 'var(--xp-fill-warn)');
    expect(num(err, 'y')).toBe(63);
    expect(num(warn, 'y')).toBeCloseTo(num(err, 'y') + num(err, 'height') + 2, 5);
    // 16 of the busiest 20 problems: the pair fills 16/20 of the track, split 6 to 10 less the gap.
    const pair = (16 / 20) * 57;
    expect(num(err, 'height')).toBeCloseTo((6 / 16) * pair, 5);
    expect(num(err, 'height') + 2 + num(warn, 'height')).toBeCloseTo(pair, 5);
    // The busiest bucket fills the whole track above; its warnings alone start at the line.
    expect(num(rect(container, 2, 'var(--xp-fill-volume)'), 'height')).toBeCloseTo(57, 5);
    expect(num(rect(container, 2, 'var(--xp-fill-warn)'), 'y')).toBe(63);
    expect(num(rect(container, 2, 'var(--xp-fill-warn)'), 'height')).toBeCloseTo(57, 5);
    // The ends are rounded: rx is half the bar's width, or half its height if that is less.
    const bw = num(err, 'width');
    expect(num(err, 'rx')).toBeCloseTo(Math.min(bw / 2, num(err, 'height') / 2), 5);
  });

  it('leaves a quiet 2 px mark below the line where there were no errors or warnings, and no bar where there were no lines', () => {
    const { container } = render(<LogActivity data={data} />);
    expect(fills(container, 1)).toEqual(['var(--xp-fill-volume)', 'var(--xp-track)']);
    expect(fills(container, 3)).toEqual(['var(--xp-track)']);
    const quiet = rect(container, 3, 'var(--xp-track)');
    expect([num(quiet, 'y'), num(quiet, 'height')]).toEqual([63, 2]);
  });

  it('reads one interval out on hover and dims the others', () => {
    const { container } = render(<LogActivity data={data} />);
    const svg = screen.getByRole('img');
    fireEvent.pointerMove(svg, { clientX: 10 });
    const tip = container.querySelector('.xp-tip') as HTMLElement;
    expect(Array.from(tip.querySelectorAll('.xp-tip__r'), (r) => r.textContent)).toEqual(['log lines116', 'error6', 'warn10']);
    expect(tip.querySelectorAll<HTMLElement>('.xp-tip__v')[1].style.color).toBe('var(--xp-crit)');
    expect(tip.querySelectorAll<HTMLElement>('.xp-tip__v')[2].style.color).toBe('var(--xp-warn)');
    expect(Array.from(container.querySelectorAll('g[data-bucket]'), (g) => g.getAttribute('opacity'))).toEqual(['1', '0.45', '0.45', '0.45']);
    // An interval with nothing wrong reads zero, in the plain text colour.
    fireEvent.pointerMove(svg, { clientX: 210 });
    expect(Array.from(container.querySelectorAll('.xp-tip .xp-tip__r'), (r) => r.textContent)).toEqual(['log lines50', 'error0', 'warn0']);
    expect(container.querySelectorAll<HTMLElement>('.xp-tip .xp-tip__v')[1].style.color).toBe('');
    fireEvent.pointerLeave(svg);
    expect(container.querySelector('.xp-tip')).toBeNull();
  });

  it('zooms to the intervals dragged across, from the start of the first to the end of the last', () => {
    const onBrush = vi.fn();
    render(<LogActivity data={data} onBrush={onBrush} />);
    const svg = screen.getByRole('img');
    fireEvent.pointerDown(svg, { clientX: 210 });
    fireEvent.pointerMove(svg, { clientX: 610 });
    fireEvent.pointerUp(svg);
    expect(onBrush).toHaveBeenCalledWith(T0 + 60_000, T0 + 4 * 60_000);
    // A click on one interval is not a selection.
    fireEvent.pointerDown(svg, { clientX: 210 });
    fireEvent.pointerUp(svg);
    expect(onBrush).toHaveBeenCalledTimes(1);
  });

  it('draws nothing for a range without buckets', () => {
    const { container } = render(<LogActivity data={{ bucketSec: 60, buckets: [] }} />);
    expect(container).toBeEmptyDOMElement();
  });
});
