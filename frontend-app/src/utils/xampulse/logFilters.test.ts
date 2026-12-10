import { describe, expect, it } from 'vitest';
import { applyLogFilters, logFilterDimensions, logFiltersFromQuery, queryWithoutLogFilters } from './logFilters';
import { parseFilter } from './filterDsl';

describe('logFiltersFromQuery', () => {
  it('reads top-level field terms, lists and exclusions', () => {
    expect(logFiltersFromQuery('timeout service:api -container:(web OR "my worker") severity:warn host:i-1')).toEqual({
      service: { mode: 'include', values: ['api'] },
      container: { mode: 'exclude', values: ['web', 'my worker'] },
      severity: { mode: 'include', values: ['WARN'] },
      instance_id: { mode: 'include', values: ['i-1'] },
    });
  });

  it('leaves alone what the panel cannot hold', () => {
    expect(logFiltersFromQuery('severity:>=warn')).toEqual({});
    expect(logFiltersFromQuery('(service:a OR service:b)')).toEqual({});
    expect(logFiltersFromQuery('foo OR bar service:a')).toEqual({});
    expect(logFiltersFromQuery('NOT service:a')).toEqual({});
    expect(logFiltersFromQuery('service:a -service:b')).toEqual({});
    expect(logFiltersFromQuery('trace_id:abc')).toEqual({});
  });
});

describe('applyLogFilters', () => {
  it('adds, widens, flips and removes one field without touching the rest', () => {
    const q1 = applyLogFilters('"connection reset" severity:>=warn', { service: { mode: 'include', values: ['api'] } });
    expect(q1).toBe('"connection reset" severity:>=warn service:api');
    const q2 = applyLogFilters(q1, { service: { mode: 'include', values: ['api', 'my svc'] } });
    expect(q2).toBe('"connection reset" severity:>=warn service:(api OR "my svc")');
    const q3 = applyLogFilters(q2, { service: { mode: 'exclude', values: ['api', 'my svc'] } });
    expect(q3).toBe('"connection reset" severity:>=warn -service:(api OR "my svc")');
    expect(applyLogFilters(q3, {})).toBe('"connection reset" severity:>=warn');
    [q1, q2, q3].forEach((q) => expect(parseFilter(q).ok).toBe(true));
  });

  it('keeps unchanged fields as typed and wraps a query with a top-level OR', () => {
    expect(applyLogFilters('service:a service:b', { service: { mode: 'include', values: ['a', 'b'] }, region: { mode: 'include', values: ['eu-west-1'] } }))
      .toBe('service:a service:b region:eu-west-1');
    expect(applyLogFilters('foo OR bar', { severity: { mode: 'include', values: ['ERROR'] } })).toBe('(foo OR bar) severity:ERROR');
  });
});

describe('queryWithoutLogFilters and logFilterDimensions', () => {
  it('strips only the panel terms and lists selected values the facets lack', () => {
    expect(queryWithoutLogFilters('timeout service:api severity:>=warn')).toBe('timeout severity:>=warn');
    const dims = logFilterDimensions({ approx: false, facets: [
      { field: 'severity', values: [{ value: 'INFO', count: 9 }, { value: 'ERROR', count: 2 }] },
      { field: 'service', values: [{ value: 'api', count: 5 }] },
    ] }, { service: { mode: 'include', values: ['gone'] } });
    expect(dims.map((d) => d.label)).toEqual(['Severity', 'Service', 'Container', 'Host', 'Region', 'Source']);
    expect(dims[0].options.map((o) => o.value)).toEqual(['ERROR', 'INFO']);
    expect(dims[1].options).toEqual([{ value: 'api', label: 'api', count: 5 }, { value: 'gone', label: 'gone', count: 0 }]);
  });

  it('shows a named host by its name with the instance id under it, and an unnamed one by its id', () => {
    const dims = logFilterDimensions({ approx: false, facets: [
      { field: 'instance_id', values: [{ value: 'i-1', count: 7 }, { value: 'i-2', count: 3 }] },
      { field: 'service', values: [{ value: 'i-1', count: 1 }] },
    ] }, { instance_id: { mode: 'include', values: ['i-3'] } }, { 'i-1': 'web-1', 'i-3': 'old-db' });
    const host = dims.find((d) => d.key === 'instance_id')!;
    expect(host.options).toEqual([
      { value: 'i-1', label: 'web-1', detail: 'i-1', count: 7 },
      { value: 'i-2', label: 'i-2', count: 3 },
      { value: 'i-3', label: 'old-db', detail: 'i-3', count: 0 },
    ]);
    // Only the Host dimension is named.
    expect(dims.find((d) => d.key === 'service')!.options).toEqual([{ value: 'i-1', label: 'i-1', count: 1 }]);
  });
});
