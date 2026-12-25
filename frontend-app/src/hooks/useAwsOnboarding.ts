/**
 * Connecting an AWS account: generate the CloudFormation stack for it, listen for the stack to
 * report in, and verify the role.
 *
 * Generating the stack link saves the account as PENDING with a new External ID, so it happens
 * once, when the flow reaches the role step, and again only if the name, access level or cost
 * source changes (each of those changes the stack).
 *
 * Auto-connect never blocks: the manual check stays available the whole time, and whichever route
 * finishes first wins. The timings below only decide how eagerly to listen and what to say.
 */
import { useCallback, useEffect, useRef, useState } from 'react';
import { apiFetch } from '../utils/apiClient';
import type { AccessType, AutoConnectStatus, StackUrlResponse } from '../types/addAccount';
import type { CurSourceSelection } from '../components/AddAccount/CurSourceSelector';

/** Cadence while the stack is within its expected build time (1 to 3 minutes in practice). */
const POLL_INTERVAL_MS = 5_000;
/** Slower once it runs long: still listening, less eagerly. */
const SLOW_POLL_INTERVAL_MS = 15_000;
/**
 * When to stop saying "nearly done". A stack can legitimately pass this (many EKS clusters, or the
 * aws-auth Lambda burning its 300s timeout), and it can also mean the stack rolled back. We cannot
 * tell the two apart from here, so we keep listening and say so.
 */
const SLOW_AFTER_MS = 5 * 60 * 1000;
/** Hard stop, so a tab left open overnight is not polling forever. */
const POLL_GIVE_UP_MS = 30 * 60 * 1000;

/**
 * Fallback name of the role the stack creates. The authoritative value is `roleName` on the
 * generate-stack-url response, because local and UAT suffix it (-local, -uat) so a test connection
 * can sit beside a real one in the same AWS account.
 */
export const roleNameFor = (accessType: AccessType): string =>
  accessType === 'read-write' ? 'XamOpsReadWriteRole' : 'XamOpsReadOnlyRole';

export interface StackSetup {
  /** The CloudFormation console link, with template, stack name and parameters filled in. */
  url: string;
  externalId: string;
  roleName: string;
  eventBridgeEnabled: boolean;
  /** What it was generated for. A different key needs a new stack. */
  key: string;
}

export interface StackInput {
  accountName: string;
  accessType: AccessType;
  curSource: CurSourceSelection;
}

export const stackKeyOf = ({ accountName, accessType, curSource }: StackInput): string =>
  [accountName.trim(), accessType, curSource.billingSource, curSource.bucket ?? ''].join('|');

/** The stack's CurS3Bucket parameter. Blank attaches no CUR permissions. */
function curBucketParam(curSource: CurSourceSelection): string {
  // 'AUTO' for the create-a-report case: the template runs in the customer's account and derives
  // xamops-cur-<account> itself.
  if (curSource.billingSource === 'OWN_CUR') return 'AUTO';
  if (curSource.billingSource === 'EXISTING_CUR') return (curSource.bucket ?? '').trim();
  return '';
}

async function messageOf(res: Response, fallback: string): Promise<string> {
  const text = await res.text().catch(() => '');
  if (!text) return fallback;
  try {
    const body = JSON.parse(text) as { message?: string; error?: string };
    return body.message || body.error || fallback;
  } catch {
    // Keep a short plain-text message, never an HTML error page.
    return text.trim().startsWith('<') ? fallback : text.trim();
  }
}

export function useAwsOnboarding() {
  const [stack, setStack] = useState<StackSetup | null>(null);
  const [preparing, setPreparing] = useState(false);
  const [prepareError, setPrepareError] = useState<string | null>(null);
  const [autoConnectStatus, setAutoConnectStatus] = useState<AutoConnectStatus>('idle');
  const [autoConnected, setAutoConnected] = useState(false);
  /** The AWS account the stack reported in from, which may not be the one typed in. */
  const [autoConnectedAccountId, setAutoConnectedAccountId] = useState<string | null>(null);
  const [verifying, setVerifying] = useState(false);

  const pollingRef = useRef<ReturnType<typeof setInterval> | null>(null);
  const slowTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const giveUpTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const pendingExternalIdRef = useRef('');

  const stopPolling = useCallback(() => {
    if (pollingRef.current) clearInterval(pollingRef.current);
    if (slowTimerRef.current) clearTimeout(slowTimerRef.current);
    if (giveUpTimerRef.current) clearTimeout(giveUpTimerRef.current);
    pollingRef.current = null;
    slowTimerRef.current = null;
    giveUpTimerRef.current = null;
  }, []);

  /** (Re)starts the poll at the given cadence; the slow and give-up timers are left alone. */
  const startPolling = useCallback((intervalMs: number) => {
    if (pollingRef.current) clearInterval(pollingRef.current);
    pollingRef.current = setInterval(async () => {
      try {
        const res = await apiFetch('/api/xamops/account-manager/accounts');
        if (!res.ok) return;
        const accounts: Array<{ id?: string; externalId?: string; status: string }> = await res.json();
        const connected = accounts.find((a) => a.externalId === pendingExternalIdRef.current && a.status === 'CONNECTED');
        if (connected) {
          stopPolling();
          setAutoConnectStatus('idle');
          setAutoConnectedAccountId(connected.id ?? null);
          setAutoConnected(true);
        }
      } catch {
        // a network blip; the next tick retries
      }
    }, intervalMs);
  }, [stopPolling]);

  useEffect(() => stopPolling, [stopPolling]);

  const listenFor = useCallback((externalId: string) => {
    pendingExternalIdRef.current = externalId;
    stopPolling();
    setAutoConnectStatus('listening');
    startPolling(POLL_INTERVAL_MS);
    slowTimerRef.current = setTimeout(() => {
      setAutoConnectStatus('slow');
      startPolling(SLOW_POLL_INTERVAL_MS);
    }, SLOW_AFTER_MS);
    giveUpTimerRef.current = setTimeout(() => {
      stopPolling();
      setAutoConnectStatus('stopped');
    }, POLL_GIVE_UP_MS);
  }, [startPolling, stopPolling]);

  /**
   * Generates the stack for this input, unless the current one already matches it. Resolves to the
   * stack, or null with prepareError set.
   */
  const prepareStack = useCallback(async (input: StackInput): Promise<StackSetup | null> => {
    const key = stackKeyOf(input);
    if (stack?.key === key) return stack;
    const curS3Bucket = curBucketParam(input.curSource);
    if (input.curSource.billingSource === 'EXISTING_CUR' && !curS3Bucket) {
      setPrepareError('Enter the S3 bucket that holds the existing Cost and Usage Report.');
      return null;
    }
    setPreparing(true);
    setPrepareError(null);
    try {
      const res = await apiFetch('/api/xamops/account-manager/generate-stack-url', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          accountName: input.accountName.trim(),
          // Left blank on purpose. The pending account's AWS account ID is unique in the database,
          // so sending it here would make a second attempt for the same account fail; the stack's
          // callback or the verification sets it.
          awsAccountId: '',
          accessType: input.accessType,
          curS3Bucket,
          // Decides whether the connection stack creates the report. Without it the template's
          // default applies and every account gets one, including those whose payer covers them.
          awsBillingSource: input.curSource.billingSource,
        }),
      });
      if (!res.ok) throw new Error(await messageOf(res, 'Could not generate the CloudFormation stack.'));
      const data: StackUrlResponse = await res.json();
      const next: StackSetup = {
        url: data.url,
        externalId: data.externalId,
        roleName: data.roleName || roleNameFor(input.accessType),
        eventBridgeEnabled: data.eventBridgeEnabled === 'true',
        key,
      };
      setStack(next);
      setAutoConnected(false);
      setAutoConnectedAccountId(null);
      // Only listen where EventBridge is set up on this environment; elsewhere nothing reports in.
      if (next.eventBridgeEnabled) listenFor(next.externalId);
      else {
        stopPolling();
        setAutoConnectStatus('idle');
      }
      return next;
    } catch (err) {
      setPrepareError(err instanceof Error ? err.message : 'Could not generate the CloudFormation stack.');
      return null;
    } finally {
      setPreparing(false);
    }
  }, [stack, listenFor, stopPolling]);

  /** Assumes the role and reads the account once. On success the account is saved as connected. */
  const verify = useCallback(async (awsAccountId: string, roleName: string): Promise<{ ok: boolean; error?: string }> => {
    if (!stack) return { ok: false, error: 'Create the stack first.' };
    setVerifying(true);
    try {
      const res = await apiFetch('/api/xamops/account-manager/verify-account', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ awsAccountId, roleName, externalId: stack.externalId }),
      });
      if (!res.ok) return { ok: false, error: await messageOf(res, 'Verification failed.') };
      stopPolling();
      setAutoConnectStatus('idle');
      return { ok: true };
    } catch (err) {
      return { ok: false, error: err instanceof Error ? err.message : 'Could not reach XamOps.' };
    } finally {
      setVerifying(false);
    }
  }, [stack, stopPolling]);

  const reset = useCallback(() => {
    stopPolling();
    pendingExternalIdRef.current = '';
    setStack(null);
    setPrepareError(null);
    setAutoConnectStatus('idle');
    setAutoConnected(false);
    setAutoConnectedAccountId(null);
  }, [stopPolling]);

  return {
    stack,
    preparing,
    prepareError,
    autoConnectStatus,
    autoConnected,
    autoConnectedAccountId,
    verifying,
    prepareStack,
    verify,
    reset,
  };
}
