import { useCallback, useState } from 'react';
import { gooeyToast } from 'goey-toast';
import { apiFetch } from '../../utils/apiClient';
import { fetchStackStatus, type StackDiagnosis } from '../../api/stackApi';
import type { CloudAccount } from '../../types/accountManager';
import type { StackUpdateGuide } from './StackUpdateGuideDialog';

export interface StackCheck {
  dbId: number;
  /** Whether the check was asked for as the first step of an update. */
  forUpdate: boolean;
  result: StackDiagnosis;
}

/**
 * Checking and updating an AWS account's connection stack.
 *
 * An update looks for the stack first. An account whose stack was deleted but whose role was kept
 * keeps serving dashboards, so nothing else tells it apart from a healthy one, and walking its owner
 * through update steps ends in an error AWS words unhelpfully. The check is read-only and costs one
 * API call. A healthy stack is updated in place (StackUpdateModal); anything else shows what was
 * found and its remedy, with the manual steps still reachable.
 */
export function useStackActions() {
  /** The check in flight, if any. */
  const [checking, setChecking] = useState<{ dbId: number; forUpdate: boolean } | null>(null);
  const [check, setCheck] = useState<StackCheck | null>(null);
  const [guide, setGuide] = useState<StackUpdateGuide | null>(null);
  /** The account whose stack is being updated from XamOps rather than in the AWS console. */
  const [updating, setUpdating] = useState<{ id: string; name: string } | null>(null);

  const openGuide = useCallback(async (account: CloudAccount, found: StackDiagnosis | null) => {
    try {
      // apiFetch, not fetch: this is a POST, and it needs the CSRF token apiFetch attaches.
      const res = await apiFetch(`/api/xamops/account-manager/accounts/${account.dbId}/upgrade-stack-url`, { method: 'POST' });
      const data = await res.json().catch(() => ({}));
      if (!res.ok) {
        gooeyToast.error(data.error || 'Could not prepare the update steps.');
        return;
      }
      // The real name beats the derived one: a renamed stack makes the guess wrong, and a wrong
      // stack name is the step people get stuck on.
      setGuide({ ...data, accountName: account.name, likelyStackName: found?.stackName ?? data.likelyStackName });
    } catch {
      gooeyToast.error('Could not reach XamOps to prepare the update steps.');
    }
  }, []);

  const runCheck = useCallback(async (account: CloudAccount, forUpdate: boolean) => {
    if (!account.id) return;
    setChecking({ dbId: account.dbId, forUpdate });
    try {
      const result = await fetchStackStatus(account.id);
      if (forUpdate && result.verdict === 'HEALTHY') {
        setCheck(null);
        setUpdating({ id: account.id, name: account.name });
      } else {
        setCheck({ dbId: account.dbId, forUpdate, result });
      }
    } catch (e) {
      if (forUpdate) {
        // A failed check is no reason to block the manual route, which has always worked.
        gooeyToast.error(`Could not check the stack (${(e as Error).message}). Showing the manual steps.`);
        await openGuide(account, null);
      } else {
        gooeyToast.error(`Could not check the stack: ${(e as Error).message}`);
      }
    } finally {
      setChecking(null);
    }
  }, [openGuide]);

  return {
    checking,
    check,
    guide,
    updating,
    checkStack: (account: CloudAccount) => runCheck(account, false),
    updateStack: (account: CloudAccount) => runCheck(account, true),
    openGuide,
    clearCheck: () => setCheck(null),
    closeGuide: () => setGuide(null),
    closeUpdate: () => setUpdating(null),
  };
}
