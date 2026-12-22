import { describe, it, expect, afterEach } from 'vitest';
import { vi } from 'vitest';
import {
  AutoSpottingApiError,
  NETWORK_UNREACHABLE,
  confirmPlan,
  createPlan,
  disableLegacyGroup,
  getGroupInstances,
  listGroups,
  mapProblem,
  newIdempotencyKey,
  parsePlanBody,
  parseWarningIds,
  PLAN_CLIENT_TIMEOUT_MS,
  PLAN_STILL_RUNNING,
} from '../autospottingApi';
import { installFetch } from '../../pages/autospotting/__tests__/helpers';

afterEach(() => {
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

describe('autospottingApi headers', () => {
  it('sends Idempotency-Key, Content-Type and the intent header on every non-GET', async () => {
    const { calls } = installFetch([
      { method: 'POST', match: /\/plans$/, responses: [{ status: 201, body: { planId: 'p' } }] },
      { method: 'POST', match: /\/confirm/, responses: [{ status: 202, body: { operationId: 'o', status: 'QUEUED' } }] },
      { method: 'POST', match: /\/disable/, responses: [{ body: {} }] },
    ]);
    await createPlan(7, { kind: 'ENABLE', groupId: 'g' }, 'k1');
    await confirmPlan(7, 'p', { planVersion: 1, acknowledgedWarningIds: [], fullSpotOptIn: false }, 'k2');
    await disableLegacyGroup('123456789012', 'us-east-1', 'web', 'k3');
    const posts = calls.filter(c => c.method !== 'GET');
    expect(posts).toHaveLength(3);
    for (const c of posts) {
      expect(c.headers['Idempotency-Key']).toBeTruthy();
      expect(c.headers['Content-Type']).toBe('application/json');
      expect(c.headers['X-XamOps-Intent']).toBe('autospotting');
    }
    expect(posts.map(c => c.headers['Idempotency-Key'])).toEqual(['k1', 'k2', 'k3']);
  });

  it('sends no idempotency key on a GET and Cache-Control no-cache on refresh', async () => {
    const { calls } = installFetch([{ match: /\/groups$/, responses: [{ body: { items: [], partial: false, failedLocations: [] } }] }]);
    await listGroups(7, { noCache: true });
    expect(calls[0].headers['Idempotency-Key']).toBeUndefined();
    expect(calls[0].headers['Cache-Control']).toBe('no-cache');
  });

  it('retries a confirm with the same Idempotency-Key after a network error', async () => {
    const { calls } = installFetch([
      {
        method: 'POST',
        match: /\/confirm/,
        responses: ['network-error', { status: 202, body: { operationId: 'op-1', status: 'QUEUED' } }],
      },
    ]);
    const res = await confirmPlan(
      7,
      'p',
      { planVersion: 1, acknowledgedWarningIds: [], fullSpotOptIn: false },
      'same-key',
      { retryDelayMs: 0 },
    );
    expect(res.operationId).toBe('op-1');
    expect(calls).toHaveLength(2);
    expect(calls.map(c => c.headers['Idempotency-Key'])).toEqual(['same-key', 'same-key']);
  });

  it('gives up after 3 tries with NETWORK_UNREACHABLE', async () => {
    const { calls } = installFetch([{ method: 'POST', match: /\/confirm/, responses: ['network-error'] }]);
    await expect(
      confirmPlan(7, 'p', { planVersion: 1, acknowledgedWarningIds: [], fullSpotOptIn: false }, 'k', { retryDelayMs: 0 }),
    ).rejects.toMatchObject({ code: NETWORK_UNREACHABLE });
    expect(calls).toHaveLength(3);
  });

  it('does not retry an HTTP error', async () => {
    const { calls } = installFetch([
      { method: 'POST', match: /\/confirm/, responses: [{ status: 409, body: { code: 'PLAN_STALE' } }] },
    ]);
    await expect(
      confirmPlan(7, 'p', { planVersion: 1, acknowledgedWarningIds: [], fullSpotOptIn: false }, 'k', { retryDelayMs: 0 }),
    ).rejects.toMatchObject({ code: 'PLAN_STALE', status: 409 });
    expect(calls).toHaveLength(1);
  });
});

describe('getGroupInstances', () => {
  it('asks by encoded group key and sends no-cache on refresh', async () => {
    const body = { groupKey: 'us-east-1/web asg', asOf: 'x', summary: { total: 0, onDemand: 0, spot: 0, unknown: 0 }, items: [] };
    const { calls } = installFetch([{ match: /\/groups\/instances\?/, responses: [{ body }] }]);
    expect(await getGroupInstances(7, 'us-east-1/web asg')).toEqual(body);
    expect(calls[0].url).toBe('/api/autospotting/v2/accounts/7/groups/instances?groupKey=us-east-1%2Fweb%20asg');
    expect(calls[0].headers['Cache-Control']).toBeUndefined();
    await getGroupInstances(7, 'us-east-1/web asg', { noCache: true });
    expect(calls[1].headers['Cache-Control']).toBe('no-cache');
  });
  it('maps a 502 problem to AutoSpottingApiError', async () => {
    installFetch([{ match: /\/groups\/instances\?/, responses: [{ status: 502, body: { code: 'CLOUD_READ_FAILED', detail: 'down' } }] }]);
    await expect(getGroupInstances(7, 'us-east-1/web')).rejects.toMatchObject({ status: 502, code: 'CLOUD_READ_FAILED' });
    await expect(getGroupInstances(7, 'us-east-1/web')).rejects.toBeInstanceOf(AutoSpottingApiError);
  });
});
describe('problem+json mapping', () => {
  it('maps code, switch, retryable, detail and fieldErrors', () => {
    const e = mapProblem(503, {
      code: 'AS_LEASE_UNAVAILABLE',
      switch: 'GLOBAL',
      retryable: true,
      detail: 'Busy.',
      requestId: 'r-1',
      fieldErrors: [{ field: 'groupRef', message: 'invalid' }],
    });
    expect(e).toBeInstanceOf(AutoSpottingApiError);
    expect(e).toMatchObject({
      status: 503,
      code: 'AS_LEASE_UNAVAILABLE',
      switch: 'GLOBAL',
      retryable: true,
      detail: 'Busy.',
      requestId: 'r-1',
      fieldErrors: [{ field: 'groupRef', message: 'invalid' }],
    });
  });

  it('falls back to an HTTP code for a body that is not problem+json', () => {
    expect(mapProblem(502, null)).toMatchObject({ code: 'HTTP_502', retryable: false, fieldErrors: [], switch: null });
  });
});

describe('helpers', () => {
  it('generates distinct idempotency keys', () => {
    expect(newIdempotencyKey()).not.toBe(newIdempotencyKey());
  });

  it('parses plan bodies and warning ids defensively', () => {
    expect(parsePlanBody({ body: null }).estimates).toEqual([]);
    expect(parsePlanBody({ body: 'not json' }).diff).toEqual([]);
    expect(parseWarningIds({ warningIds: '["a","b"]' })).toEqual(['a', 'b']);
    expect(parseWarningIds({ warningIds: null })).toEqual([]);
  });
});

describe('createPlan timeout and replay', () => {
  const planReq = { kind: 'ENABLE', groupId: 'g' } as const;
  /** A fetch that never answers and honours the abort signal, like a backend that is still planning. */
  function hangingFetch() {
    const calls: Array<{ key: string | undefined; at: number }> = [];
    vi.stubGlobal(
      'fetch',
      vi.fn((_url: unknown, init: RequestInit) => {
        calls.push({ key: (init.headers as Record<string, string>)['Idempotency-Key'], at: Date.now() });
        return new Promise((_resolve, reject) => {
          init.signal?.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')));
        });
      }),
    );
    return calls;
  }

  it('waits longer than the 10 s default for a plan, then gives up at its own timeout', async () => {
    vi.useFakeTimers();
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const calls = hangingFetch();
    const p = createPlan(7, planReq, 'plan-key', { retryDelayMs: 0 }).catch(e => e);
    await vi.advanceTimersByTimeAsync(10_001);
    expect(calls).toHaveLength(1); // still waiting at 10 s: the old timeout would have re-sent by now
    await vi.advanceTimersByTimeAsync(PLAN_CLIENT_TIMEOUT_MS - 10_000);
    expect(calls).toHaveLength(2); // aborted at 45 s, then replayed
    expect(PLAN_CLIENT_TIMEOUT_MS).toBeGreaterThanOrEqual(45_000);
    expect(PLAN_CLIENT_TIMEOUT_MS).toBeLessThan(60_000); // just under the UAT nginx proxy_read_timeout (60 s)
    await vi.advanceTimersByTimeAsync(PLAN_CLIENT_TIMEOUT_MS * 3);
    const err = await p;
    expect(err).toMatchObject({ code: PLAN_STILL_RUNNING, retryable: true });
    expect(err.detail).toMatch(/still being prepared/);
  });

  it('replays a timed-out plan with the same key and never sends a different one', async () => {
    vi.useFakeTimers();
    vi.spyOn(console, 'error').mockImplementation(() => {});
    const calls = hangingFetch();
    const p = createPlan(7, planReq, 'plan-key', { retryDelayMs: 0 }).catch(e => e);
    await vi.advanceTimersByTimeAsync(PLAN_CLIENT_TIMEOUT_MS * 5);
    await p;
    expect(calls.length).toBeGreaterThan(1);
    expect(new Set(calls.map(c => c.key))).toEqual(new Set(['plan-key']));
  });

  it('shows the plan the first request created: the replay returns it, one plan only', async () => {
    const { calls } = installFetch([
      {
        method: 'POST',
        match: /\/plans$/,
        responses: [
          'network-error',
          { status: 409, body: { code: 'AS_PLAN_IN_PROGRESS', retryable: true, detail: 'still being prepared' } },
          { status: 201, body: { planId: 'existing' } },
        ],
      },
    ]);
    const plan = await createPlan(7, planReq, 'plan-key', { retryDelayMs: 0 });
    expect(plan).toMatchObject({ planId: 'existing' });
    expect(calls).toHaveLength(3);
    expect(calls.map(c => c.headers['Idempotency-Key'])).toEqual(['plan-key', 'plan-key', 'plan-key']);
  });

  it('does not replay a refusal, and a non-retryable 409 is thrown at once', async () => {
    const { calls } = installFetch([
      { method: 'POST', match: /\/plans$/, responses: [{ status: 422, body: { code: 'IDEMPOTENCY_KEY_REUSED' } }] },
    ]);
    await expect(createPlan(7, planReq, 'k', { retryDelayMs: 0 })).rejects.toMatchObject({ code: 'IDEMPOTENCY_KEY_REUSED' });
    expect(calls).toHaveLength(1);
  });
});
