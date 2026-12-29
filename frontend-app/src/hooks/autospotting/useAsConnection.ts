import { useEffect, useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  createAsQuickCreate,
  disconnectAsConnection,
  getAsConnection,
  getAsUpdateGuide,
  verifyAsConnection,
  type AsConnection,
  type AsQuickCreate,
  type AsUpdateGuide,
} from '../../api/autospottingApi';
import { autoSpottingKeys } from './useAutoSpottingConfig';

/** The server throttles a probe to one per 10 s per account (OQ-23); the panel asks no faster. */
export const AS_POLL_MS = 10_000;
/** The panel stops asking 15 minutes after it started waiting; "Check now" still works. */
export const AS_POLL_MAX_MS = 15 * 60_000;

/** The AutoSpotting-only connection of an AWS account. `enabled` false skips the call (other clouds). */
export function useAsConnection(accountId: number | null) {
  return useQuery<AsConnection>({
    queryKey: autoSpottingKeys.asConnection(accountId),
    queryFn: () => getAsConnection(accountId as number),
    enabled: accountId !== null,
    retry: false,
    staleTime: 30_000,
  });
}

/** The console update steps of the AutoSpotting stack; fetched only while an update is needed. */
export function useAsUpdateGuide(accountId: number | null, enabled: boolean) {
  return useQuery<AsUpdateGuide>({
    queryKey: autoSpottingKeys.asUpdateGuide(accountId),
    queryFn: () => getAsUpdateGuide(accountId as number),
    enabled: enabled && accountId !== null,
    retry: false,
    staleTime: 60_000,
  });
}

/** Issues the stack link (or a rotation link). The link carries a secret, so it is never cached: the caller keeps it in state. */
export function useEnableAsOnly(accountId: number | null) {
  const client = useQueryClient();
  return useMutation<AsQuickCreate, Error, { rotate?: boolean } | void>({
    mutationFn: v => createAsQuickCreate(accountId as number, !!(v && v.rotate)),
    // The result carries a secret (the link, or a new ExternalId): drop it from the mutation cache as soon as it is unobserved.
    gcTime: 0,
    onSuccess: () => void client.invalidateQueries({ queryKey: autoSpottingKeys.asConnection(accountId) }),
  });
}

export function useVerifyAsConnection(accountId: number | null) {
  const client = useQueryClient();
  return useMutation<AsConnection, Error, void>({
    mutationFn: () => verifyAsConnection(accountId as number),
    onSuccess: data => {
      client.setQueryData(autoSpottingKeys.asConnection(accountId), data);
      // A connection that just became usable changes what the page may do.
      if (data.state === 'CONNECTED') void client.invalidateQueries({ queryKey: autoSpottingKeys.all });
    },
  });
}

/**
 * While `active`, calls verify every 10 s and stops 15 minutes after it became active (OQ-23). Only the panel
 * that is mounted polls, so leaving the page stops it.
 */
export function useAsVerifyPolling(accountId: number | null, active: boolean, pollMs = AS_POLL_MS, maxMs = AS_POLL_MAX_MS) {
  const verify = useVerifyAsConnection(accountId);
  const mutate = useRef(verify.mutate);
  mutate.current = verify.mutate;
  useEffect(() => {
    if (!active || accountId === null) return undefined;
    const startedAt = Date.now();
    const id = window.setInterval(() => {
      if (Date.now() - startedAt >= maxMs) {
        window.clearInterval(id);
        return;
      }
      mutate.current();
    }, pollMs);
    return () => window.clearInterval(id);
  }, [accountId, active, pollMs, maxMs]);
  return verify;
}

export function useDisconnectAsConnection(accountId: number | null) {
  const client = useQueryClient();
  return useMutation<AsConnection, Error, { reason?: string; confirmRoleMissing?: boolean }>({
    mutationFn: body => disconnectAsConnection(accountId as number, body),
    onSuccess: data => {
      client.setQueryData(autoSpottingKeys.asConnection(accountId), data);
      void client.invalidateQueries({ queryKey: autoSpottingKeys.all });
    },
  });
}
