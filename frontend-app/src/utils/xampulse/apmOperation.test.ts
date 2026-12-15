import { describe, expect, it } from 'vitest';
import {
  callerLabel, destinationText, errorGroupLabel, failureState, logTraceIds, operationKeyOf, operationKindLabel, operationSummary, placesLogQuery, traceLogQuery,
  whereText,
} from './apmOperation';
import type { XpApmErrorGroup, XpApmOperation, XpApmOperationDetail, XpApmTraceRow } from '../../types/xampulse';

const TO = Date.parse('2026-12-14T10:00:00Z');
const ago = (min: number) => new Date(TO - min * 60_000).toISOString();
const op = (over: Partial<XpApmOperation> = {}): XpApmOperation => ({
  name: 'POST /charge', kind: 'SERVER', entry: true, calls: 2000, errors: 80, errorPct: 4, timeMs: 1, timeSharePct: 0, p50Ms: 200, p95Ms: 690, p99Ms: 3000, maxMs: 3100, ...over,
});
const group = (over: Partial<XpApmErrorGroup> = {}): XpApmErrorGroup => ({
  exceptionType: 'com.stripe.exception.ApiConnectionException', message: 'Read timed out after # ms', httpStatus: 502, count: 60, hosts: 1,
  instanceId: 'i-1', containerName: 'payments', firstSeen: ago(50), lastSeen: ago(3), exampleTraceId: 'a'.repeat(32), exampleAt: ago(3), ...over,
});
const tr = (id: string): XpApmTraceRow => ({ accountId: 1, traceId: id, spanId: '', ts: ago(1), service: 'payments', name: 'POST /charge', durationMs: 1, status: 'ERROR' });
const detail = (over: Partial<XpApmOperationDetail> = {}): XpApmOperationDetail => ({
  accountId: 1, service: 'payments', kind: 'SERVER', name: 'POST /charge', held: 0, from: ago(60), to: new Date(TO).toISOString(), stepSec: 60,
  summary: op(), series: [], errors: [group(), group({ exceptionType: undefined, message: undefined, httpStatus: 500, count: 20, lastSeen: ago(40) })],
  places: [], slowest: [], failed: [], ...over,
});

describe('the endpoint drawer', () => {
  it('keys a call out by its destination as recorded, not the name its address was looked up as', () => {
    const call = op({ kind: 'CLIENT', entry: false, name: 'GET', peer: 'api.upwind.io (3.213.224.246)', address: '3.213.224.246' });
    expect(operationKeyOf(call)).toEqual({ kind: 'CLIENT', name: 'GET', held: 0, dbSystem: '', peer: '3.213.224.246' });
    expect(operationKeyOf(op({ kind: 'CLIENT', entry: false, name: 'SELECT x', dbSystem: 'postgresql', peer: 'db' })))
      .toEqual({ kind: 'CLIENT', name: 'SELECT x', held: 0, dbSystem: 'postgresql', peer: 'db' });
    expect(operationKeyOf(op({ kind: 'PRODUCER', entry: false, name: 'x publish' }))).toEqual({ kind: 'PRODUCER', name: 'x publish', held: 0, dbSystem: '', peer: '' });
    expect([operationKindLabel('CLIENT'), operationKindLabel('PRODUCER')]).toEqual(['Call', 'Message sent']);
    expect(destinationText('postgresql', 'demo-orders-db')).toBe('postgresql on demo-orders-db');
    expect(destinationText(null, '')).toBe('no destination recorded');
    expect(callerLabel({ name: undefined })).toBe('No request around it (background work)');
  });

  it('counts calls, not requests, for a call out, and says how many got no response', () => {
    const d = detail({ kind: 'CLIENT', summary: op({ kind: 'CLIENT', entry: false, errors: 0, errorPct: 0 }), errors: [],
      call: { noResponse: 12, path: '/v1/charges' } });
    expect(operationSummary(d, TO)).toBe('No failures in 2.0k calls; 12 with no response seen; p95 690 ms.');
  });

  it('keys a row by kind, name and whether it is held open or from itself', () => {
    expect(operationKeyOf(op())).toEqual({ kind: 'SERVER', name: 'POST /charge', held: 0 });
    expect(operationKeyOf(op({ held: true }))).toEqual({ kind: 'SERVER', name: 'POST /charge', held: 1 });
    expect(operationKeyOf(op({ held: true, fromItself: true }))).toEqual({ kind: 'SERVER', name: 'POST /charge', held: 2 });
    expect([operationKindLabel('SERVER'), operationKindLabel('CONSUMER'), operationKindLabel('INTERNAL')]).toEqual(['Endpoint', 'Message handler', 'Job']);
  });

  it('says how many failed and mostly why, the p95 against the comparison, and when it last failed', () => {
    expect(operationSummary(detail(), TO)).toBe('80 of 2.0k failed (4.0%), mostly 502 ApiConnectionException; p95 690 ms; last failure 3m ago.');
    expect(operationSummary(detail(), TO, { label: 'yesterday', before: op({ p95Ms: 500 }) }))
      .toContain('p95 690 ms, +38% vs yesterday;');
    expect(operationSummary(detail(), TO, { label: 'yesterday', before: undefined })).toContain('new since yesterday');
    // Under half of the failures: the biggest group is "most often", not "mostly".
    expect(operationSummary(detail({ errors: [group({ count: 30 })] }), TO)).toContain('most often 502 ApiConnectionException');
    expect(operationSummary(detail({ summary: op({ errors: 0, errorPct: 0 }), errors: [] }), TO)).toBe('No failures in 2.0k requests; p95 690 ms.');
  });

  it('names a failure group by status and type, else by its message, and says whether it is still failing', () => {
    expect(errorGroupLabel(group())).toBe('502 ApiConnectionException');
    expect(errorGroupLabel(group({ httpStatus: undefined, exceptionType: undefined }))).toBe('Read timed out after # ms');
    expect(errorGroupLabel(group({ httpStatus: undefined, exceptionType: undefined, message: undefined }))).toBe('failures with no message');
    expect(failureState(group(), TO)).toEqual({ still: true, text: 'still failing' });
    expect(failureState(group({ lastSeen: ago(40) }), TO).still).toBe(false);
    expect(whereText(group({ hosts: 3 }))).toBe('payments on i-1 and 2 more hosts');
    expect(whereText(group({ containerName: undefined }))).toBe('i-1');
  });

  it('looks up the logs of its example requests by trace id, failed ones first, without repeats or bad ids', () => {
    const a = 'a'.repeat(32);
    const b = 'b'.repeat(32);
    const ids = logTraceIds({ failed: [tr(a)], errors: [group({ exampleTraceId: a })], slowest: [tr(b), tr('not-a-trace-id')] });
    expect(ids).toEqual([a, b]);
    expect(traceLogQuery(ids)).toBe(`trace_id:(${a} OR ${b})`);
    expect(traceLogQuery([a])).toBe(`trace_id:${a}`);
    expect(traceLogQuery([])).toBe('');
    expect(logTraceIds({ failed: Array.from({ length: 30 }, (_, i) => tr(i.toString(16).padStart(32, '0'))), errors: [], slowest: [] })).toHaveLength(20);
  });

  it('looks up warnings and errors by the containers it ran in, else by its hosts', () => {
    expect(placesLogQuery([{ instanceId: 'i-1', containerName: 'api', calls: 1, errors: 0 }, { instanceId: 'i-2', containerId: 'abcdef0123456789', calls: 1, errors: 0 }]))
      .toEqual({ query: 'container:(api OR abcdef012345) severity:>=warn', by: 'container', values: ['api', 'abcdef012345'] });
    expect(placesLogQuery([{ instanceId: 'i-1', calls: 1, errors: 0 }, { instanceId: 'i-1', calls: 1, errors: 0 }]))
      .toEqual({ query: 'instance:i-1 severity:>=warn', by: 'host', values: ['i-1'] });
    expect(placesLogQuery([])).toBeNull();
  });
});
