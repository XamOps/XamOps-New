import { describe, expect, it } from 'vitest';
import { seriesFor, stackRows, type ActiveSessionPoint } from '../workloadApi';

const point = (minute: string, byQuery: Record<string, number>): ActiveSessionPoint => ({
  dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: 'h:5432', minute, samples: 6, total: 1,
  byWait: { CPU: 1 }, byEvent: {}, byQuery, byUser: {},
});

describe('load chart rows', () => {
  it('orders series by size over the range, puts (other) last and fills gaps with 0', () => {
    const { rows, series } = stackRows([
      point('2026-12-29T10:00:00Z', { a: 0.5, '(other)': 2 }),
      point('2026-12-29T10:01:00Z', { b: 3 }),
    ], 'query');
    expect(series).toEqual(['b', 'a', '(other)']);
    expect(rows[0]).toEqual({ ts: Date.parse('2026-12-29T10:00:00Z'), b: 0, a: 0.5, '(other)': 2 });
  });

  it('picks the database by host, then by hostname, then by alias', () => {
    const all = [{ dbHost: 'one:5432', dsnAlias: 'db-0' }, { dbHost: 'two:5432', dsnAlias: 'db-1' }];
    expect(seriesFor(all, 'two:5432')?.dsnAlias).toBe('db-1');
    expect(seriesFor(all, 'two')?.dsnAlias).toBe('db-1');
    expect(seriesFor(all, undefined, 'db-0')?.dbHost).toBe('one:5432');
    expect(seriesFor(all, 'three')).toBeUndefined();
  });
});
