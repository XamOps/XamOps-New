import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { SlowestEndpoints, slowestEndpointsNote } from './SlowestEndpoints';
import type { XpApmOperation } from '../../../types/xampulse';

const ep = (name: string, p95Ms: number, calls = 600): XpApmOperation => ({
  name, kind: 'SERVER', entry: true, calls, errors: 0, errorPct: 0, timeMs: 1, timeSharePct: 1, p50Ms: p95Ms / 3, p95Ms, p99Ms: p95Ms * 1.4,
});
const ops = [ep('POST /v1/checkout', 946, 24_600), ep('POST /v1/payouts', 640, 7_200), ep('GET /v1/cart', 88, 114_000), ep('GET /healthz', 4, 3_600)];
const alert = { valueMs: 400, rule: 'checkout p95', window: '5m' };
const rows = () => within(screen.getByRole('table')).getAllByRole('row').slice(1);

describe('SlowestEndpoints', () => {
  afterEach(cleanup);

  it('lists each endpoint with its p95 bar, p95 and requests a minute, slowest first', () => {
    const { container } = render(<SlowestEndpoints ops={ops} minutes={60} alert={null} />);
    expect(rows().map((r) => within(r).getAllByRole('cell').map((c) => c.textContent))).toEqual([
      ['POST /v1/checkout', '', '946 ms', '410/min'],
      ['POST /v1/payouts', '', '640 ms', '120/min'],
      ['GET /v1/cart', '', '88 ms', '1,900/min'],
      ['GET /healthz', '', '4.0 ms', '60/min'],
    ]);
    const widths = Array.from(container.querySelectorAll<HTMLElement>('.xp-ep__bar'), (b) => parseFloat(b.style.width));
    expect(widths[0]).toBe(100);
    expect(widths[1]).toBeCloseTo((640 / 946) * 100, 5);
    // Without an alert there is no line and nothing is marked as too slow.
    expect(container.querySelector('.xp-ep__track em')).toBeNull();
    expect(container.querySelector('[data-status="critical"]')).toBeNull();
  });

  it("draws the service's p95 alert as a line and marks, in words too, each endpoint above it", () => {
    const { container } = render(<SlowestEndpoints ops={ops} minutes={60} alert={alert} />);
    const head = screen.getByText('p95 alert 400 ms');
    expect(head.closest('span')).toHaveAttribute('title', "The checkout p95 alert fires when the service's p95 is above 400 ms over 5 minutes: an endpoint past the line is slower than that.");
    // The scale reaches past the line: 946 ms is the widest bar, the line at 400 ms sits where 400 of 946 ms would.
    const line = parseFloat((container.querySelector('tbody .xp-ep__track em') as HTMLElement).style.left);
    expect(line).toBeCloseTo((400 / 946) * 100, 5);
    expect(container.querySelectorAll('tbody .xp-ep__track em')).toHaveLength(4);
    const over = rows().map((r) => r.querySelector('[data-status="critical"]')?.textContent ?? null);
    expect(over).toEqual(['946 ms', '640 ms', null, null]);
    expect(within(rows()[0]).getByText('(above the p95 alert)')).toHaveClass('xp-sr');
  });

  it('keeps the line and its label inside the bars when the alert is above every endpoint', () => {
    const { container } = render(<SlowestEndpoints ops={ops} minutes={60} alert={{ ...alert, valueMs: 5000 }} />);
    const line = parseFloat((container.querySelector('tbody .xp-ep__track em') as HTMLElement).style.left);
    expect(line).toBeCloseTo(100 / 1.15, 5);
    expect(screen.getByText('p95 alert 5 s')).toHaveAttribute('data-edge', 'end');
    expect(container.querySelector('[data-status="critical"]')).toBeNull();
  });

  it("opens an endpoint's drawer from its name or its row", () => {
    const onOpen = vi.fn();
    render(<SlowestEndpoints ops={ops} minutes={60} alert={alert} onOpen={onOpen} />);
    fireEvent.click(screen.getByRole('button', { name: 'POST /v1/payouts' }));
    expect(onOpen).toHaveBeenLastCalledWith(ops[1]);
    fireEvent.click(within(rows()[2]).getByText('88 ms'));
    expect(onOpen).toHaveBeenLastCalledWith(ops[2]);
    expect(onOpen).toHaveBeenCalledTimes(2);
  });

  it('says what is ranked and what the line is, or that there is none', () => {
    expect(slowestEndpointsNote(alert)).toBe("p95 of each endpoint with at least 5 requests in the range · the red dashes are the service's p95 alert, 400 ms");
    expect(slowestEndpointsNote(null)).toBe('p95 of each endpoint with at least 5 requests in the range · no p95 alert watches this service, so no line is drawn');
  });
});
