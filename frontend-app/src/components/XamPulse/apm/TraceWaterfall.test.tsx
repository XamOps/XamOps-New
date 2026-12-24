import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { TraceWaterfall, serviceColors } from './TraceView';
import type { XpApmSpan } from '../../../types/xampulse';

const span = (spanId: string, parentSpanId: string | undefined, service: string, name: string, startMs: number, durationMs: number, p: Partial<XpApmSpan> = {}): XpApmSpan => ({
  spanId, parentSpanId, service, name, kind: 'INTERNAL', ts: '2026-12-24T09:00:00Z', startMs, durationMs, status: 'UNSET', attributes: {}, resource: {}, ...p,
});
const spans = [
  span('a', undefined, 'checkout-api', 'POST /v1/checkout', 0, 962, { kind: 'SERVER' }),
  span('b', 'a', 'auth-service', 'verify token', 2, 18),
  span('c', 'a', 'payments-worker', 'charge', 74, 842),
  span('d', 'c', 'postgres', 'SELECT ledger_entries', 92, 610, { status: 'ERROR' }),
];
const trace = { spans, durationMs: 962 };
const readout = (c: HTMLElement) => c.querySelector('.xp-wf-readout')?.textContent;

describe('TraceWaterfall', () => {
  afterEach(cleanup);

  it('names its services in the order they first appear, with the colour each bar wears', () => {
    expect([...serviceColors(spans).keys()]).toEqual(['checkout-api', 'auth-service', 'payments-worker', 'postgres']);
    const colors = new Map([['checkout-api', '#16a34a'], ['auth-service', '#2563eb'], ['payments-worker', '#db2777'], ['postgres', '#0891b2']]);
    render(<TraceWaterfall trace={trace} colors={colors} selectedId="a" onSelect={() => {}} />);
    const legend = screen.getByRole('list', { name: 'Services in this trace, in the order they first appear' });
    const items = within(legend).getAllByRole('listitem');
    expect(items.map((li) => li.textContent)).toEqual(['checkout-api', 'auth-service', 'payments-worker', 'postgres']);
    const dot = (items[3].querySelector('i') as HTMLElement).style.background;
    expect(dot).not.toBe('');
    expect(dot).toBe((screen.getAllByRole('treeitem')[3].querySelector('.xp-wf__bar') as HTMLElement).style.background);
  });

  it('puts every span on one even time axis, with its duration on the right', () => {
    const { container } = render(<TraceWaterfall trace={trace} colors={serviceColors(spans)} selectedId="a" onSelect={() => {}} />);
    expect(Array.from(container.querySelectorAll('.xp-wf__row--axis em'), (e) => e.textContent)).toEqual(['0', '200 ms', '400 ms', '600 ms', '800 ms', '1 s']);
    expect((container.querySelector('.xp-wf') as HTMLElement).style.getPropertyValue('--xp-wf-step')).toBe('20%');
    const items = screen.getAllByRole('treeitem');
    expect(items.map((r) => r.querySelector('.xp-wf__dur')?.textContent)).toEqual(['962 ms', '18 ms', '842 ms', '610 ms']);
    // Bars are placed on the axis (0 to 1 s), so the 962 ms request ends just short of the right edge.
    const bar = (i: number) => items[i].querySelector('.xp-wf__bar') as HTMLElement;
    expect(parseFloat(bar(0).style.width)).toBeCloseTo(96.2, 5);
    expect(parseFloat(bar(3).style.left)).toBeCloseTo(9.2, 5);
    expect(items[3]).toHaveClass('xp-wf__row--err');
    expect(screen.getByRole('button', { name: 'SELECT ledger_entries in postgres, 610 ms, failed' })).toBeInTheDocument();
  });

  it('reads out the hovered span, else the selected one, in words', () => {
    const { container } = render(<TraceWaterfall trace={trace} colors={serviceColors(spans)} selectedId="d" onSelect={() => {}} />);
    expect(readout(container)).toBe('postgres · SELECT ledger_entries · starts at 92 ms · 610 ms, 63% of the trace');
    fireEvent.mouseEnter(screen.getAllByRole('treeitem')[2]);
    expect(readout(container)).toBe('payments-worker · charge · starts at 74 ms · 842 ms, 88% of the trace');
    expect(screen.getAllByRole('treeitem')[2]).toHaveClass('xp-wf__row--on');
    fireEvent.mouseLeave(container.querySelector('.xp-wf') as HTMLElement);
    expect(readout(container)).toBe('postgres · SELECT ledger_entries · starts at 92 ms · 610 ms, 63% of the trace');
    fireEvent.focus(screen.getByRole('button', { name: 'verify token in auth-service, 18 ms' }));
    expect(readout(container)).toBe('auth-service · verify token · starts at 2.0 ms · 18 ms, 2% of the trace');
  });

  it('selects a span from its name and folds the spans under one away', () => {
    const onSelect = vi.fn();
    render(<TraceWaterfall trace={trace} colors={serviceColors(spans)} selectedId="a" onSelect={onSelect} />);
    fireEvent.click(screen.getByRole('button', { name: 'charge in payments-worker, 842 ms' }));
    expect(onSelect).toHaveBeenCalledWith('c');
    fireEvent.click(screen.getByRole('button', { name: 'Hide the 1 span under charge' }));
    expect(screen.getAllByRole('treeitem')).toHaveLength(3);
    fireEvent.click(screen.getByRole('button', { name: 'Show the 1 span under charge' }));
    expect(screen.getAllByRole('treeitem')).toHaveLength(4);
  });

  it('shows no legend for a trace of one service: the header already names it', () => {
    const one = [span('a', undefined, 'billops-service', 'GET /v1/spaces/*/messages', 0, 336, { status: 'ERROR' })];
    const { container } = render(<TraceWaterfall trace={{ spans: one, durationMs: 336 }} colors={serviceColors(one)} selectedId="a" onSelect={() => {}} />);
    expect(screen.queryByRole('list')).toBeNull();
    expect(Array.from(container.querySelectorAll('.xp-wf__row--axis em'), (e) => e.textContent)).toEqual(['0', '100 ms', '200 ms', '300 ms', '400 ms']);
    expect(readout(container)).toBe('billops-service · GET /v1/spaces/*/messages · starts at 0 ms · 336 ms, all of the trace');
  });
});
