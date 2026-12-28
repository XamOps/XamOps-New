import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import { QueryStatsTab, SlowQueriesTab } from '../DbInstanceDetailDrawer';
import type { AgentQueryStat, SlowQuery } from '../../../hooks/useDbOpsData';

const stat = (queryDigest: string, totalTimeSeconds: number, avgTimeSeconds: number): AgentQueryStat => ({
  dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com',
  queryDigest, callCount: 100, totalTimeSeconds, avgTimeSeconds, maxTimeSeconds: avgTimeSeconds * 4,
  rowsExamined: 10, rowsSent: 10, sharedBlksHit: 10, sharedBlksRead: 0, noIndexUsed: false, lockTimeSeconds: 0,
});

/** The order the digests appear in the rendered tab (SQL is syntax-highlighted, so match on text). */
const orderIn = (root: HTMLElement, digests: string[]) => {
  const text = root.textContent ?? '';
  return [...digests].sort((a, b) => text.indexOf(a) - text.indexOf(b));
};

/** Labels of the per-query stat cells (the small uppercase captions), in document order. */
const statLabels = () => screen.getAllByText(/^(Avg|Max|Calls|Run time|Lock|Examined|Rows Sent)$/)
  .filter(el => el.className.includes('uppercase'))
  .map(el => el.textContent);

describe('DbOps table sorting (review conflict #15)', () => {
  it('Query Stats opens sorted by total time, largest first', () => {
    // The old comparator turned "desc" into ascending, so 48 s sat above 1,840 s.
    const { container } = render(<QueryStatsTab engine="postgres" instanceId="rds-prod-001"
      stats={[stat('QSMALL', 48.2, 0.57), stat('QBIG', 1840.2, 0.038), stat('QMID', 720.6, 0.056)]} />);
    expect(orderIn(container, ['QSMALL', 'QBIG', 'QMID'])).toEqual(['QBIG', 'QMID', 'QSMALL']);
  });

  it('Slow Queries (agent patterns) opens sorted by average time, slowest first', () => {
    const { container } = render(<SlowQueriesTab cloudwatchQueries={[]} isPostgres
      agentQueries={[stat('QFAST', 10, 0.02), stat('QSLOW', 10, 0.5), stat('QMEDIUM', 10, 0.1)]} />);
    expect(orderIn(container, ['QFAST', 'QSLOW', 'QMEDIUM'])).toEqual(['QSLOW', 'QMEDIUM', 'QFAST']);
  });
});

describe('Slow Queries from the slow query log (review conflict #5)', () => {
  const logged: SlowQuery = {
    instanceId: 'rds-prod-001', region: 'us-east-1', queryTimeSeconds: 5.96, lockTimeSeconds: 0.08,
    rowsExamined: 98400, rowsSent: 280, query: 'QLOGGED', queryTimestamp: new Date().toISOString(),
  };

  it('shows a logged run as one run time, in human units, not as an average and a max of itself', () => {
    render(<SlowQueriesTab cloudwatchQueries={[logged]} agentQueries={[]} isPostgres={false} />);
    expect(statLabels()).toEqual(['Run time', 'Lock', 'Examined', 'Rows Sent']);
    expect(screen.getByText('6.0 s')).toBeTruthy();
  });

  it('hides Lock and Examined on PostgreSQL, which does not report them (review P0 #9)', () => {
    render(<SlowQueriesTab cloudwatchQueries={[logged]} agentQueries={[]} isPostgres />);
    expect(statLabels()).toEqual(['Run time', 'Rows Sent']);
  });

  it('keeps Avg, Max and Calls for agent patterns', () => {
    render(<SlowQueriesTab cloudwatchQueries={[]} isPostgres={false} agentQueries={[stat('QAGENT', 10, 0.2)]} />);
    expect(statLabels()).toEqual(['Avg', 'Max', 'Calls', 'Lock', 'Examined', 'Rows Sent']);
  });
});
