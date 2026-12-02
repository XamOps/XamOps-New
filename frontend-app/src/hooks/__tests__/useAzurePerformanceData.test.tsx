import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, act, waitFor, render, screen } from '@testing-library/react';
import { useAzurePerformanceData } from '../useAzurePerformanceData';
import AzurePerformanceKPICards from '../../components/AzurePerformance/AzurePerformanceKPICards';

const ok = (score: number) => ({ status: 'OK', performanceScore: score, insights: [] });
const json = (body: unknown) => Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));

describe('useAzurePerformanceData (PERF-1, PERF-4, PERF-7)', () => {
  beforeEach(() => localStorage.clear());
  afterEach(() => vi.restoreAllMocks());

  it('loads the newly selected subscription and ignores the late answer for the previous one', async () => {
    let releaseA: (r: Response) => void = () => {};
    vi.spyOn(globalThis, 'fetch').mockImplementation((input) =>
      String(input).includes('accountId=sub-a')
        ? new Promise<Response>((resolve) => { releaseA = resolve; })
        : json(ok(80)));

    const { result, rerender } = renderHook(({ id }) => useAzurePerformanceData({ selectedAccountId: id }),
      { initialProps: { id: 'sub-a' as string | null } });
    rerender({ id: 'sub-b' });
    await waitFor(() => expect(result.current.performanceData?.performanceScore).toBe(80));
    await act(async () => { releaseA(new Response(JSON.stringify(ok(10)), { status: 200 })); });
    expect(result.current.performanceData?.performanceScore).toBe(80);
  });

  it('does not cache an error response', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(() =>
      json({ status: 'API_ERROR', performanceScore: 0, insights: [] }));
    const { result } = renderHook(() => useAzurePerformanceData({ selectedAccountId: 'sub-a' }));
    await waitFor(() => expect(result.current.performanceData?.status).toBe('API_ERROR'));
    expect(localStorage.getItem('azure_performance_sub-a')).toBeNull();
  });

  it('a failed refresh keeps the data and reports the failure', async () => {
    vi.spyOn(globalThis, 'fetch')
      .mockImplementationOnce(() => json(ok(70)))
      .mockImplementationOnce(() => Promise.resolve(new Response('x', { status: 500 })));
    const { result } = renderHook(() => useAzurePerformanceData({ selectedAccountId: 'sub-a' }));
    await waitFor(() => expect(result.current.performanceData?.performanceScore).toBe(70));
    await act(async () => { await result.current.loadPerformanceData(true); });
    expect(result.current.performanceData?.performanceScore).toBe(70);
    expect(result.current.error).toContain('500');
  });
});

describe('AzurePerformanceKPICards (PERF-3)', () => {
  it('a failed load shows dashes, not a perfect score', () => {
    render(<AzurePerformanceKPICards isLoading={false}
      performanceData={{ status: 'API_ERROR', performanceScore: 100, insights: [] }} />);
    expect(screen.getAllByText('—')).toHaveLength(4);
    expect(screen.queryByText('100')).toBeNull();
  });
});
