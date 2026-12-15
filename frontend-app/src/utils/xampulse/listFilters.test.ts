import { describe, expect, it } from 'vitest';
import { clearDimension, countOptions, hasActiveFilters, matchesFilters, setMode, setValues, toggleValue, type FilterState } from './listFilters';
import { containerFilterDimensions, containerFilterValue, type ContainerFilterRow } from './containerFilters';

describe('list filters', () => {
  it('toggles values in and out, keeping the mode', () => {
    let s: FilterState = setMode({}, 'host', 'exclude');
    s = toggleValue(s, 'host', 'i-1');
    s = toggleValue(s, 'host', 'i-2');
    expect(s.host).toEqual({ mode: 'exclude', values: ['i-1', 'i-2'] });
    s = toggleValue(s, 'host', 'i-1');
    expect(s.host).toEqual({ mode: 'exclude', values: ['i-2'] });
    expect(setValues(s, 'host', ['a', 'a', 'b']).host).toEqual({ mode: 'exclude', values: ['a', 'b'] });
  });

  it('returns the same state when nothing changes', () => {
    const s: FilterState = { host: { mode: 'include', values: ['i-1'] } };
    expect(setMode(s, 'host', 'include')).toBe(s);
    expect(clearDimension(s, 'image')).toBe(s);
    expect(clearDimension(s, 'host')).toEqual({});
  });

  it('includes, excludes and ANDs dimensions; a dimension with no values filters nothing', () => {
    const row: Record<string, string> = { host: 'i-1', image: 'nginx' };
    const value = (key: string) => row[key] ?? '';
    expect(matchesFilters({}, value)).toBe(true);
    expect(matchesFilters({ host: { mode: 'include', values: [] } }, value)).toBe(true);
    expect(hasActiveFilters({ host: { mode: 'include', values: [] } })).toBe(false);
    expect(matchesFilters({ host: { mode: 'include', values: ['i-1', 'i-2'] } }, value)).toBe(true);
    expect(matchesFilters({ host: { mode: 'exclude', values: ['i-1'] } }, value)).toBe(false);
    expect(matchesFilters({ host: { mode: 'include', values: ['i-1'] }, image: { mode: 'include', values: ['api'] } }, value)).toBe(false);
  });

  it('counts options most-first and keeps selected values the rows no longer have', () => {
    expect(countOptions(['b', 'a', 'b'], ['gone'], (v) => v.toUpperCase())).toEqual([
      { value: 'b', label: 'B', count: 2 }, { value: 'a', label: 'A', count: 1 }, { value: 'gone', label: 'GONE', count: 0 },
    ]);
  });
});

describe('container filter dimensions', () => {
  const row = (instanceId: string, name: string, state: ContainerFilterRow['h']['state'], image?: string, accountId = 1): ContainerFilterRow =>
    ({ c: { accountId, instanceId, containerId: `${instanceId}-${name}`, name, image }, h: { state } });
  const rows = [row('i-1', 'api', 'OK', 'demo/api:1'), row('i-2', 'api', 'CRIT', 'demo/api:1'), row('i-1', 'nginx', 'STALE')];

  it('lists status worst first with the pill labels, and a missing image as "Not reported"', () => {
    const dims = containerFilterDimensions(rows, {});
    expect(dims.map((d) => d.key)).toEqual(['status', 'host', 'image', 'name']);
    expect(dims[0].options.map((o) => o.label)).toEqual(['Critical', 'Not reporting', 'Healthy']);
    expect(dims[2].options).toEqual([{ value: 'demo/api:1', label: 'demo/api:1', count: 2 }, { value: '', label: 'Not reported', count: 1 }]);
    expect(containerFilterValue(rows[2], 'image')).toBe('');
  });

  it('adds Account across accounts, or while it still holds a selection', () => {
    const last = <T,>(list: T[]): T => list[list.length - 1];
    expect(last(containerFilterDimensions(rows, {}, (id) => `Acct ${id}`))).toMatchObject({ key: 'account', options: [{ value: '1', label: 'Acct 1', count: 3 }] });
    expect(last(containerFilterDimensions(rows, { account: { mode: 'include', values: ['7'] } })).key).toBe('account');
  });

  it('shows a named host by its name with the instance id under it, and an unnamed one by its id', () => {
    const host = containerFilterDimensions(rows, {}, undefined, { 'i-2': 'web-1' })[1];
    expect(host.options).toEqual([
      { value: 'i-1', label: 'i-1', count: 2 },
      { value: 'i-2', label: 'web-1', detail: 'i-2', count: 1 },
    ]);
  });
});
