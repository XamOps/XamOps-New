import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, act, waitFor, render, screen } from '@testing-library/react';
import { useAzureSecurityData } from '../useAzureSecurityData';
import AzureSecurityKPICards from '../../components/AzureSecurity/AzureSecurityKPICards';

const ok = (score: number) => ({
  status: 'OK', secureScore: score, maxScore: 10, alerts: [], assessments: [], scoreControls: [], unavailable: [],
});

const json = (body: unknown) => Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));

describe('useAzureSecurityData (SEC-1, SEC-7)', () => {
  beforeEach(() => localStorage.clear());
  afterEach(() => vi.restoreAllMocks());

  it('loads a newly selected subscription even while the previous one is in flight, and ignores the late answer', async () => {
    let releaseA: (r: Response) => void = () => {};
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation((input) => {
      const url = String(input);
      if (url.includes('accountId=sub-a')) {
        return new Promise<Response>((resolve) => { releaseA = resolve; });
      }
      return json(ok(7));
    });

    const { result, rerender } = renderHook(({ id }) => useAzureSecurityData({ selectedAccountId: id }),
      { initialProps: { id: 'sub-a' as string | null } });
    rerender({ id: 'sub-b' });

    await waitFor(() => expect(result.current.securityData?.secureScore).toBe(7));
    await act(async () => { releaseA(new Response(JSON.stringify(ok(1)), { status: 200 })); });

    expect(result.current.securityData?.secureScore).toBe(7);
    expect(fetchMock.mock.calls.some(([u]) => String(u).includes('accountId=sub-b'))).toBe(true);
  });

  it('a failed refresh keeps the data on screen and reports the failure', async () => {
    vi.spyOn(globalThis, 'fetch')
      .mockImplementationOnce(() => json(ok(5)))
      .mockImplementationOnce(() => Promise.resolve(new Response('x', { status: 502 })));

    const { result } = renderHook(() => useAzureSecurityData({ selectedAccountId: 'sub-a' }));
    await waitFor(() => expect(result.current.securityData?.secureScore).toBe(5));

    await act(async () => { await result.current.loadSecurityData(true); });

    expect(result.current.securityData?.secureScore).toBe(5);
    expect(result.current.error).toContain('502');
  });

  it('does not cache a partial answer', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(() => json({ ...ok(5), unavailable: ['alerts'] }));
    const { result } = renderHook(() => useAzureSecurityData({ selectedAccountId: 'sub-a' }));
    await waitFor(() => expect(result.current.securityData).not.toBeNull());
    expect(localStorage.getItem('azure_security_sub-a')).toBeNull();
  });
});

describe('AzureSecurityKPICards (SEC-2, SEC-12, SEC-13)', () => {
  it('shows a score of 0 as 0.0, not as missing', () => {
    render(<AzureSecurityKPICards isLoading={false} securityData={{ ...ok(0), status: 'NO_DATA' } as never} />);
    expect(screen.getByText('0.0')).toBeTruthy();
  });

  it('shows unknown values as a dash when the load failed', () => {
    render(<AzureSecurityKPICards isLoading={false}
      securityData={{ ...ok(0), status: 'API_ERROR' } as never} />);
    expect(screen.getAllByText('—')).toHaveLength(4);
  });

  it('counts only active alerts toward high severity', () => {
    const data = {
      ...ok(5),
      alerts: [
        { alertId: '1', severity: 'High', status: 'Resolved' },
        { alertId: '2', severity: 'High', status: 'Active' },
      ],
    };
    render(<AzureSecurityKPICards isLoading={false} securityData={data as never} />);
    const high = screen.getByText('High Severity').parentElement!;
    expect(high.textContent).toContain('1');
    expect(high.textContent).not.toContain('2');
  });
});
