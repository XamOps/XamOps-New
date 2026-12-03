import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import { XpApiError } from '../../api/xampulseErrors';

const tailTicket = vi.fn();
vi.mock('../../api/xampulseApi', () => ({ xampulseApi: { tailTicket: (...a: unknown[]) => tailTicket(...a) } }));

import { useLogTail } from './useLogTail';

const scope = { accountIds: [69], range: '15m' } as unknown as Parameters<typeof useLogTail>[0];

describe('live tail failures', () => {
  afterEach(() => { tailTicket.mockReset(); });

  it('keeps the server\'s own reason when the ticket is refused, and retries on request', async () => {
    tailTicket.mockRejectedValueOnce(new XpApiError('XP_FORBIDDEN', 'You do not have access to this account.', 403, 'req-7'));
    const { result } = renderHook(() => useLogTail(scope, '', true));
    await waitFor(() => expect(result.current.status).toBe('error'));
    // Not "the data store is not reachable": the error the server sent, with its request id.
    expect(result.current.failure).toBeInstanceOf(XpApiError);
    expect((result.current.failure as XpApiError).code).toBe('XP_FORBIDDEN');
    expect((result.current.failure as XpApiError).requestId).toBe('req-7');

    tailTicket.mockResolvedValueOnce({ ticket: 'demo', url: 'demo:tail', expiresInSec: 30 });
    act(() => { result.current.retry(); });
    await waitFor(() => expect(result.current.status).toBe('live'));
    expect(tailTicket).toHaveBeenCalledTimes(2);
  });
});
