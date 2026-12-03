import React from 'react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { XpScope } from '../../types/xampulse';

const insights = vi.fn();
vi.mock('../../api/xampulseApi', () => ({
  xampulseApi: { insights: (...args: unknown[]) => insights(...args) },
  XpApiError: class XpApiError extends Error { status = 0; },
  isXpDemo: () => false,
}));

const { useInsights } = await import('./useXamPulseQueries');

const at = (min: number): string => new Date(Date.UTC(2025, 0, 1, 10, min)).toISOString();
const scope = (accountId: number, startMin: number, lengthMin = 60): XpScope => ({ accountIds: [accountId], from: at(startMin), to: at(startMin + lengthMin) });

function setup() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const wrapper = ({ children }: { children: React.ReactNode }) => <QueryClientProvider client={client}>{children}</QueryClientProvider>;
  return renderHook(({ s }: { s: XpScope }) => useInsights(s), { wrapper, initialProps: { s: scope(69, 0) } });
}

afterEach(() => insights.mockReset());

describe('XamPulse queries while the time window slides', () => {
  it('keep the previous answer on screen, not the skeleton, until the next minute arrives', async () => {
    let release: (v: unknown) => void = () => {};
    insights.mockResolvedValueOnce(['first']).mockImplementationOnce(() => new Promise((res) => { release = res; }));
    const { result, rerender } = setup();
    await waitFor(() => expect(result.current.data).toEqual(['first']));

    rerender({ s: scope(69, 1) });
    expect(result.current.isLoading).toBe(false);
    expect(result.current.isPlaceholderData).toBe(true);
    expect(result.current.data).toEqual(['first']);

    release(['second']);
    await waitFor(() => expect(result.current.data).toEqual(['second']));
    expect(result.current.isPlaceholderData).toBe(false);
  });

  it('start empty for another account or another range length', async () => {
    insights.mockResolvedValue(['first']);
    const { result, rerender } = setup();
    await waitFor(() => expect(result.current.data).toEqual(['first']));

    insights.mockImplementation(() => new Promise(() => {}));
    rerender({ s: scope(70, 1) });
    expect(result.current.isLoading).toBe(true);
    expect(result.current.data).toBeUndefined();

    rerender({ s: scope(69, 1, 15) });
    expect(result.current.isLoading).toBe(true);
    expect(result.current.data).toBeUndefined();
  });
});
