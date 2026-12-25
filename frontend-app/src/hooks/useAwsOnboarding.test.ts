import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';

// Stub the api client so the hook's calls return controlled shapes.
const apiFetch = vi.fn();
vi.mock('../utils/apiClient', () => ({
  apiFetch: (...args: unknown[]) => apiFetch(...args),
}));

import { useAwsOnboarding } from './useAwsOnboarding';

const response = (body: unknown, ok = true, status = 200) =>
  ({
    ok,
    status,
    headers: new Headers(),
    text: async () => JSON.stringify(body),
    json: async () => body,
  }) as unknown as Response;

const STACK = {
  url: 'https://console.aws.amazon.com/cloudformation/home?region=ap-south-1#/stacks/create/review?templateURL=t&stackName=s',
  externalId: 'ext-123',
  eventBridgeEnabled: 'false',
  roleName: 'XamOpsReadOnlyRole-uat',
};

const input = (accessType: 'read-only' | 'read-write' = 'read-only') => ({
  accountName: ' Prod ',
  accessType,
  curSource: { billingSource: 'OWN_CUR' as const },
});

describe('useAwsOnboarding', () => {
  beforeEach(() => {
    apiFetch.mockReset();
    vi.stubGlobal('open', vi.fn());
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('generates the stack without opening a window, and keeps the role name the backend sends', async () => {
    apiFetch.mockResolvedValue(response(STACK));
    const { result } = renderHook(() => useAwsOnboarding());

    await act(async () => { await result.current.prepareStack(input()); });

    expect(apiFetch).toHaveBeenCalledTimes(1);
    const [url, init] = apiFetch.mock.calls[0];
    expect(url).toBe('/api/xamops/account-manager/generate-stack-url');
    expect(JSON.parse(init.body)).toEqual({
      accountName: 'Prod',
      awsAccountId: '',
      accessType: 'read-only',
      curS3Bucket: 'AUTO',
      awsBillingSource: 'OWN_CUR',
    });
    expect(window.open).not.toHaveBeenCalled();
    expect(result.current.stack).toMatchObject({ externalId: 'ext-123', roleName: 'XamOpsReadOnlyRole-uat', eventBridgeEnabled: false });
  });

  it('reuses the stack for the same input and generates a new one when the access level changes', async () => {
    apiFetch.mockResolvedValue(response(STACK));
    const { result } = renderHook(() => useAwsOnboarding());

    await act(async () => { await result.current.prepareStack(input()); });
    await act(async () => { await result.current.prepareStack(input()); });
    expect(apiFetch).toHaveBeenCalledTimes(1);

    await act(async () => { await result.current.prepareStack(input('read-write')); });
    expect(apiFetch).toHaveBeenCalledTimes(2);
  });

  it('says what went wrong when the stack cannot be generated', async () => {
    apiFetch.mockResolvedValue(response({ error: 'Could not generate CloudFormation URL', message: 'Client not found' }, false, 400));
    const { result } = renderHook(() => useAwsOnboarding());

    await act(async () => { await result.current.prepareStack(input()); });

    expect(result.current.stack).toBeNull();
    expect(result.current.prepareError).toBe('Client not found');
  });

  it('connects on its own when the stack reports in, and remembers which account it came from', async () => {
    vi.useFakeTimers();
    apiFetch
      .mockResolvedValueOnce(response({ ...STACK, eventBridgeEnabled: 'true' }))
      .mockResolvedValue(response([{ id: '999988887777', externalId: 'ext-123', status: 'CONNECTED' }]));
    const { result } = renderHook(() => useAwsOnboarding());

    await act(async () => { await result.current.prepareStack(input()); });
    expect(result.current.autoConnectStatus).toBe('listening');

    await act(async () => { await vi.advanceTimersByTimeAsync(5_000); });

    expect(result.current.autoConnected).toBe(true);
    expect(result.current.autoConnectedAccountId).toBe('999988887777');
    expect(result.current.autoConnectStatus).toBe('idle');
  });

  it('verifies with the stack’s External ID and passes the backend’s reason through', async () => {
    apiFetch
      .mockResolvedValueOnce(response(STACK))
      .mockResolvedValueOnce(response({ error: 'Account verification failed', message: 'Role assumption failed.' }, false, 400));
    const { result } = renderHook(() => useAwsOnboarding());

    await act(async () => { await result.current.prepareStack(input()); });
    let outcome: { ok: boolean; error?: string } | undefined;
    await act(async () => { outcome = await result.current.verify('111122223333', 'XamOpsReadOnlyRole-uat'); });

    expect(JSON.parse(apiFetch.mock.calls[1][1].body)).toEqual({
      awsAccountId: '111122223333',
      roleName: 'XamOpsReadOnlyRole-uat',
      externalId: 'ext-123',
    });
    expect(outcome).toEqual({ ok: false, error: 'Role assumption failed.' });
  });
});
