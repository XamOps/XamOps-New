import React from 'react';
import { describe, it, expect, afterEach, vi } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { installFetch } from '../../pages/autospotting/__tests__/helpers';
import { asConn } from '../../pages/autospotting/components/__tests__/asConnectionFixture';
import { AS_POLL_MAX_MS, AS_POLL_MS, useAsConnection, useAsVerifyPolling } from './useAsConnection';

afterEach(() => vi.unstubAllGlobals());
const wrapper = () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const W: React.FC<{ children: React.ReactNode }> = ({ children }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>;
  return W;
};

describe('useAsConnection', () => {
  it('reads the connection', async () => {
    installFetch([{ match: /as-connection$/, responses: [{ body: asConn({ state: 'PENDING' }) }] }]);
    const { result } = renderHook(() => useAsConnection(7), { wrapper: wrapper() });
    await waitFor(() => expect(result.current.data?.state).toBe('PENDING'));
  });
  it('does not call with no account', () => {
    const { fn } = installFetch([]);
    renderHook(() => useAsConnection(null), { wrapper: wrapper() });
    expect(fn).not.toHaveBeenCalled();
  });
});

describe('useAsVerifyPolling', () => {
  it('uses 10 s and stops after 15 minutes', () => {
    expect(AS_POLL_MS).toBe(10_000);
    expect(AS_POLL_MAX_MS).toBe(15 * 60_000);
  });
  it('does not poll while inactive and stops once the maximum is reached', async () => {
    const { calls } = installFetch([{ method: 'POST', match: /verify$/, responses: [{ body: asConn({ state: 'PENDING' }) }] }]);
    renderHook(() => useAsVerifyPolling(7, false, 10, 1000), { wrapper: wrapper() });
    await new Promise(r => setTimeout(r, 60));
    expect(calls).toHaveLength(0);
    const { unmount } = renderHook(() => useAsVerifyPolling(7, true, 10, 60), { wrapper: wrapper() });
    await waitFor(() => expect(calls.length).toBeGreaterThan(0));
    await new Promise(r => setTimeout(r, 150));
    const n = calls.length;
    await new Promise(r => setTimeout(r, 100));
    expect(calls.length).toBe(n);
    unmount();
  });
});
