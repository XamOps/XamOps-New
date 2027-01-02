import { describe, expect, it, vi, beforeEach } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';

const put = vi.fn();
vi.mock('../../../../utils/apiClient', () => ({ default: { put: (...a: unknown[]) => put(...a) } }));
const fetchResult = vi.fn();
vi.mock('../../../../hooks/useDbOpsData', () => ({ fetchResult: (...a: unknown[]) => fetchResult(...a) }));

import { readFixStatuses, useFixStatuses, writeFixStatus } from '../fixStatus';

describe('shared finding marks', () => {
  beforeEach(() => {
    localStorage.clear();
    put.mockReset();
    fetchResult.mockReset();
  });

  it('shows the server copy and uploads older browser-only marks once', async () => {
    writeFixStatus('acct', 'local-only', 'done');
    fetchResult.mockResolvedValue({ ok: true, data: [{ fixId: 'srv', status: 'done', at: '2026-12-29T10:00:00Z', by: 'dev@x.com' }] });
    put.mockResolvedValue({ fixId: 'local-only', status: 'done', at: '2026-12-29T11:00:00Z', by: 'me@x.com' });

    const { result } = renderHook(() => useFixStatuses('acct'));
    await waitFor(() => expect(result.current[2].shared).toBe(true));

    expect(put).toHaveBeenCalledWith('/api/dbops/aws/acct/finding-status', { fixId: 'local-only', status: 'done' });
    expect(result.current[0].srv.by).toBe('dev@x.com');
    expect(result.current[0]['local-only'].by).toBe('me@x.com');
  });

  it('undoes a mark the server would not save and says so', async () => {
    localStorage.setItem('xamops.dbops.findingStatus.migrated:acct', '1');
    fetchResult.mockResolvedValue({ ok: true, data: [] });
    put.mockRejectedValue(new Error('500'));

    const { result } = renderHook(() => useFixStatuses('acct'));
    await waitFor(() => expect(result.current[2].shared).toBe(true));
    act(() => result.current[1]('f1', 'done'));
    await waitFor(() => expect(result.current[2].error).toMatch(/could not be saved/));
    expect(result.current[0].f1).toBeUndefined();
    expect(readFixStatuses('acct').f1).toBeUndefined();
  });

  it('keeps showing this browser\'s copy when the server cannot be reached', async () => {
    writeFixStatus('acct', 'f2', 'snoozed');
    fetchResult.mockResolvedValue({ ok: false, status: 0 });
    const { result } = renderHook(() => useFixStatuses('acct'));
    await new Promise(r => setTimeout(r, 0));
    expect(result.current[0].f2.status).toBe('snoozed');
    expect(result.current[2].shared).toBe(false);
  });
});
