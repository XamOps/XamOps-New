import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { QueriesView } from '../QueriesView';
import type { AgentQueryStat } from '../../../../hooks/useDbOpsData';

const at = '2026-12-28T10:00:00Z';
const stat = (queryDigest: string, totalTimeSeconds: number, callCount: number, over: Partial<AgentQueryStat> = {}): AgentQueryStat => ({
  dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: 'h', queryDigest, callCount, totalTimeSeconds,
  avgTimeSeconds: totalTimeSeconds / callCount, maxTimeSeconds: totalTimeSeconds / callCount * 3,
  rowsExamined: 0, rowsSent: callCount, sharedBlksHit: 90, sharedBlksRead: 10, noIndexUsed: false, lockTimeSeconds: 0, collectedAt: at, ...over,
});

const stats = [
  stat('SELECT small', 1.02, 10),
  stat('SELECT big', 60, 1000),
  stat('UPDATE middle', 20, 500),
  stat('<insufficient privilege>', 5, 50),
];

const statements = () => screen.getAllByRole('row').slice(1).map(r => within(r).getAllByRole('cell')[1].textContent ?? '');

describe('Statements (one table for Slow Queries and Query Stats)', () => {
  it('ranks by share of DB time, largest first, and flips on a second click', () => {
    render(<QueriesView stats={stats} engine="postgres" findings={[]} onOpenFinding={() => {}} />);
    expect(statements().map(t => t.split(/\d/)[0])).toEqual(['SELECT big', 'UPDATE middle', '<insufficient privilege>', 'SELECT small']);
    fireEvent.click(screen.getByRole('button', { name: /^Calls/ }));
    expect(statements()[0]).toContain('SELECT big');
    fireEvent.click(screen.getByRole('button', { name: /^Calls/ }));
    expect(statements()[0]).toContain('SELECT small');
  });

  it('counts severities the same in the chips as in the list', () => {
    render(<QueriesView stats={stats} engine="postgres" findings={[]} onOpenFinding={() => {}} />);
    // big = 60/86 = 70% high, middle = 23% high, hidden = 6% medium, small = 1% low
    fireEvent.click(screen.getByRole('button', { name: 'High 2' }));
    expect(statements()).toHaveLength(2);
    expect(screen.getByRole('button', { name: 'All 4' })).toBeTruthy();
  });

  it('explains statements hidden by missing privileges', () => {
    render(<QueriesView stats={stats} engine="postgres" findings={[]} onOpenFinding={() => {}} />);
    expect(screen.getByText(/1 statement read/)).toBeTruthy();
    expect(screen.getAllByText(/pg_read_all_stats/).length).toBeGreaterThan(0);
  });

  it('shows coverage against the server total and hides PostgreSQL-only gaps', () => {
    render(<QueriesView stats={stats} engine="postgres" findings={[]} onOpenFinding={() => {}} totalQueries={2000} />);
    expect(screen.getByText(/cover 1,560 of the server's 2,000 calls \(78%\)/)).toBeTruthy();
    expect(screen.queryByText('Lock')).toBeNull();
    expect(screen.getByText('Cache hit')).toBeTruthy();
  });

  it('opens a drawer with the statement, a plan command to copy and its findings', () => {
    const onOpenFinding = vi.fn();
    const finding = { id: 'f1', impact: 'high', title: 'Add an index on big', queryDigests: ['SELECT big'] } as never;
    render(<QueriesView stats={stats} engine="postgres" findings={[finding]} onOpenFinding={onOpenFinding} />);
    fireEvent.click(screen.getAllByRole('row')[1]);
    const dialog = screen.getByRole('dialog', { name: 'Statement details' });
    expect(within(dialog).getByText(/EXPLAIN \(ANALYZE, BUFFERS\)/)).toBeTruthy();
    fireEvent.click(within(dialog).getByText('Add an index on big'));
    expect(onOpenFinding).toHaveBeenCalledWith('f1');
  });

  it('shows MySQL index use instead of cache hit', () => {
    render(<QueriesView stats={[stat('SELECT x', 1, 1, { dbEngine: 'mysql', noIndexUsed: true })]} engine="mysql" findings={[]} onOpenFinding={() => {}} />);
    expect(screen.getByText('None used')).toBeTruthy();
    expect(screen.queryByText('Cache hit')).toBeNull();
  });
});
