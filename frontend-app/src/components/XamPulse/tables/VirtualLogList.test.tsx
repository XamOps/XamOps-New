import { describe, expect, it, vi } from 'vitest';
import { render, screen, fireEvent, within } from '@testing-library/react';
import { computeWindow, VirtualLogList } from './VirtualLogList';
import type { XpLogRow } from '../../../types/xampulse';

const mk = (n: number): XpLogRow[] => Array.from({ length: n }, (_, i) => ({ id: `r${i}`, ts: new Date(1_700_000_000_000 + i * 1000).toISOString(), accountId: 1, region: 'us-east-1', instanceId: 'i-1', service: 'svc', source: 's', severity: 'INFO', body: `line ${i}`, attrs: {} }));

describe('computeWindow', () => {
  it('only covers the viewport plus overscan', () => {
    const w = computeWindow(30_000, 560, 30, 100_000);
    expect(w.end - w.start).toBeLessThan(60);
    expect(w.start).toBeGreaterThanOrEqual(0);
    expect(computeWindow(0, 560, 30, 5)).toEqual({ start: 0, end: 5 });
  });
});

describe('VirtualLogList', () => {
  it('keeps the DOM small with 100,000 rows and supports keyboard selection', () => {
    const rows = mk(100_000);
    let picked: string | null = null;
    render(<VirtualLogList rows={rows} onSelect={(r) => { picked = r.id; }} label="Log lines" />);
    expect(document.querySelectorAll('[role="row"]').length).toBeLessThan(200);
    const grid = screen.getByRole('grid', { name: 'Log lines' });
    fireEvent.keyDown(grid, { key: 'j' });
    fireEvent.keyDown(grid, { key: 'Enter' });
    expect(picked).toBe('r1');
  });
  it('shows a line without the prefix its app wrote, the host by name, and folds repeats into one row with a count', () => {
    const kafka = (i: number): XpLogRow => ({ ...mk(1)[0], id: `k${i}`, ts: new Date(1_700_000_000_000 - i * 2000).toISOString(), service: 'xamops-service', severity: 'WARN',
      body: `2023-11-14 22:13:2${i}.304 [NO-TENANT] [kafka-1] WARN  o.apache.kafka.clients.NetworkClient - Node -1 disconnected.` });
    const other: XpLogRow = { ...mk(1)[0], id: 'o1', ts: new Date(1_700_000_000_000 - 3000).toISOString(), body: 'No addresses found for ens5' };
    const rows = [kafka(0), other, kafka(1), kafka(2)];
    const onSelect = vi.fn();
    const { unmount } = render(<VirtualLogList rows={rows} fold hostNames={{ 'i-1': 'xamops-uat' }} onSelect={onSelect} label="Log lines" />);
    const shown = screen.getAllByRole('row');
    expect(shown).toHaveLength(2);
    const cells = within(shown[0]).getAllByRole('gridcell');
    expect(cells[2].querySelector('small')).toHaveTextContent('xamops-uat');
    expect(cells[2]).toHaveAttribute('title', 'xamops-service · xamops-uat (i-1)');
    expect(cells[3]).toHaveTextContent('NetworkClient Node -1 disconnected.×3 lines like this');
    expect(cells[3]).not.toHaveTextContent('NO-TENANT');
    fireEvent.click(shown[0]);
    expect(onSelect).toHaveBeenCalledWith(rows[0], { count: 3, oldestTs: rows[3].ts, newestTs: rows[0].ts });
    fireEvent.click(shown[1]);
    expect(onSelect).toHaveBeenLastCalledWith(other, undefined);
    unmount();
    // Unfolded, every line has its row; a host the list has no name for shows its id.
    render(<VirtualLogList rows={rows} onSelect={onSelect} label="Log lines" />);
    expect(screen.getAllByRole('row')).toHaveLength(4);
    expect(within(screen.getAllByRole('row')[0]).getAllByRole('gridcell')[2].querySelector('small')).toHaveTextContent('i-1');
  });

  it('shows the empty text when there are no rows', () => {
    render(<VirtualLogList rows={[]} onSelect={() => undefined} label="x" emptyText="Nothing here" />);
    expect(screen.getByText('Nothing here')).toBeInTheDocument();
  });
});
