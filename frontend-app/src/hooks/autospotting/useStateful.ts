import { useCallback, useEffect, useState } from 'react';
import {
  clearStateful,
  declareStateful,
  disableStateful,
  getStateful,
  type StatefulDeclaration,
  type StatefulStatus,
} from '../../api/autospottingApi';
/**
 * The stateful data preservation status of one AWS group. Plain state rather than a query so a screen that renders it
 * without a query client (the plan dialog) still works. A failed read, or a backend with the feature off, leaves
 * `status` null and the caller renders nothing: the feature is invisible while it is off (AC-SF-01).
 */
export function useStateful(accountId: number | null, groupId: string | null, enabled = true) {
  const [status, setStatus] = useState<StatefulStatus | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const load = useCallback(async () => {
    if (!enabled || accountId === null || !groupId) return;
    setLoading(true);
    try {
      setStatus(await getStateful(accountId, groupId));
      setError(null);
    } catch (e) {
      setStatus(null);
      setError(e);
    } finally {
      setLoading(false);
    }
  }, [accountId, groupId, enabled]);
  useEffect(() => {
    void load();
  }, [load]);
  const run = useCallback(
    async (call: () => Promise<StatefulStatus>) => {
      setLoading(true);
      try {
        setStatus(await call());
        setError(null);
        return true;
      } catch (e) {
        setError(e);
        return false;
      } finally {
        setLoading(false);
      }
    },
    [],
  );
  return {
    status,
    loading,
    error,
    reload: load,
    declare: (body: StatefulDeclaration) => run(() => declareStateful(accountId as number, groupId as string, body)),
    clear: () => run(() => clearStateful(accountId as number, groupId as string)),
    disable: () => run(() => disableStateful(accountId as number, groupId as string)),
  };
}
