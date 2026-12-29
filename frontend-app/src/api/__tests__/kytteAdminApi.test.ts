import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { kytteAdmin } from '../kytteAdminApi';

/**
 * Kytte customer onboarding writes pass the backend's CSRF/origin filter only as JSON with the intent header,
 * including the writes that carry no body (revoke a key, remove a customer, create a group).
 */
describe('kytteAdmin writes', () => {
  let fetchMock: ReturnType<typeof vi.fn>;
  const header = (init: RequestInit | undefined, name: string): string | null => {
    const h = init?.headers;
    if (!h) return null;
    if (h instanceof Headers) return h.get(name);
    return (h as Record<string, string>)[name] ?? null;
  };
  beforeEach(() => {
    fetchMock = vi.fn(async () => ({ status: 200, ok: true, headers: new Headers(), text: async () => '{}' }) as unknown as Response);
    window.fetch = fetchMock as unknown as typeof fetch;
  });
  afterEach(() => vi.restoreAllMocks());

  it.each([
    ['revokeKey', () => kytteAdmin.revokeKey(1, 5), 'DELETE'],
    ['remove', () => kytteAdmin.remove(1), 'DELETE'],
    ['createGroup', () => kytteAdmin.createGroup(1), 'POST'],
    ['createKey', () => kytteAdmin.createKey(1, 'support', ''), 'POST'],
  ] as const)('%s sends JSON and the intent header', async (_name, call, method) => {
    await call();
    const [, init] = fetchMock.mock.calls[fetchMock.mock.calls.length - 1];
    expect(init.method).toBe(method);
    expect(header(init, 'Content-Type')).toBe('application/json');
    expect(header(init, 'X-XamOps-Intent')).toBe('autospotting');
  });

  it('sends no content type on a read', async () => {
    await kytteAdmin.overview();
    const [, init] = fetchMock.mock.calls[fetchMock.mock.calls.length - 1];
    expect(header(init, 'Content-Type')).toBeNull();
    expect(header(init, 'X-XamOps-Intent')).toBeNull();
  });
});
