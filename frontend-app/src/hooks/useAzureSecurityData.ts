import { useState, useEffect, useCallback, useRef } from 'react';
import type { AzureSecurityData, AzureSecurityStatus } from '../types/azureSecurity';

interface UseAzureSecurityDataParams {
  selectedAccountId: string | null;
}

interface UseAzureSecurityDataReturn {
  securityData: AzureSecurityData | null;
  isLoading: boolean;
  isRefreshing: boolean;
  /** Why the last request failed, when it did; null otherwise. */
  error: string | null;
  loadSecurityData: (forceRefresh?: boolean) => Promise<void>;
}

/**
 * Browser-side cache lifetime.
 *
 * <p>Was 24 hours, which on a security surface meant a customer who had remediated their findings
 * kept seeing them for a day — and because this is `localStorage` rather than `sessionStorage`, not
 * even closing the browser cleared it. The server already caches this response in Redis with its own
 * expiry; the only job left for a copy in the browser is to avoid refetching while someone navigates
 * between tabs, which wants seconds, not hours.
 */
const CACHE_DURATION = 2 * 60 * 1000; // 2 minutes

const cacheKey = (accountId: string) => `azure_security_${accountId}`;

const readCache = (accountId: string): AzureSecurityData | null => {
  try {
    const cached = localStorage.getItem(cacheKey(accountId));
    const expiry = localStorage.getItem(`${cacheKey(accountId)}_expiry`);
    if (cached && expiry && Date.now() <= parseInt(expiry, 10)) {
      const data = JSON.parse(cached) as AzureSecurityData;
      // Pre-wrapper entries, and failures cached by an older build, are not served.
      if (!data.status || data.status === 'API_ERROR' || data.status === 'PERMISSION_ERROR') return null;
      return data;
    }
  } catch (err) {
    console.error('[Azure Security] Cache read failed:', err);
  }
  return null;
};

const writeCache = (accountId: string, data: AzureSecurityData) => {
  try {
    localStorage.setItem(cacheKey(accountId), JSON.stringify(data));
    localStorage.setItem(`${cacheKey(accountId)}_expiry`, (Date.now() + CACHE_DURATION).toString());
  } catch (err) {
    console.error('[Azure Security] Cache write failed:', err);
  }
};

export const useAzureSecurityData = ({
  selectedAccountId,
}: UseAzureSecurityDataParams): UseAzureSecurityDataReturn => {
  const [securityData, setSecurityData] = useState<AzureSecurityData | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // One request at a time, and only the latest may write state. The old "is fetching" flag
  // dropped the load for a newly selected subscription while the previous one was in flight,
  // and a late response for the old subscription then rendered under the new one.
  const abortRef = useRef<AbortController | null>(null);
  const accountRef = useRef<string | null>(selectedAccountId);
  accountRef.current = selectedAccountId;

  const loadSecurityData = useCallback(
    async (forceRefresh = false) => {
      const accountId = selectedAccountId;
      if (!accountId) {
        abortRef.current?.abort();
        setSecurityData(null);
        setIsLoading(false);
        return;
      }

      if (!forceRefresh) {
        const cached = readCache(accountId);
        if (cached) {
          abortRef.current?.abort();
          setSecurityData(cached);
          setError(null);
          setIsLoading(false);
          return;
        }
      }

      abortRef.current?.abort();
      const controller = new AbortController();
      abortRef.current = controller;

      // A refresh keeps what is on screen until the new answer arrives; the cache is replaced
      // only by a good response, never cleared up front.
      if (forceRefresh) setIsRefreshing(true);
      else setIsLoading(true);

      try {
        const url = `/api/xamops/azure/security?accountId=${encodeURIComponent(accountId)}&forceRefresh=${forceRefresh}`;
        const res = await fetch(url, {
          credentials: 'include',
          headers: { Accept: 'application/json' },
          signal: controller.signal,
        });
        if (!res.ok) {
          throw new Error(res.status === 403
            ? 'You do not have access to this subscription.'
            : `Security data request failed (HTTP ${res.status}).`);
        }

        const raw = await res.json();
        if (controller.signal.aborted || accountRef.current !== accountId) return;
        const data: AzureSecurityData = {
          status: (raw.status as AzureSecurityStatus) ?? 'API_ERROR',
          secureScore: raw.secureScore ?? 0,
          maxScore: raw.maxScore ?? 100,
          alerts: Array.isArray(raw.alerts) ? raw.alerts : [],
          assessments: Array.isArray(raw.assessments) ? raw.assessments : [],
          scoreControls: Array.isArray(raw.scoreControls) ? raw.scoreControls : [],
          unavailable: Array.isArray(raw.unavailable) ? raw.unavailable : [],
          errorMessage: raw.errorMessage ?? null,
        };

        setSecurityData(data);
        setError(null);
        // Failures and partial answers are shown but not cached, as on the server: either would
        // otherwise keep reading as "nothing found" for the next two minutes.
        const answered = data.status === 'OK' || data.status === 'NO_DATA';
        if (answered && (data.unavailable?.length ?? 0) === 0) writeCache(accountId, data);
      } catch (err) {
        if (controller.signal.aborted || accountRef.current !== accountId) return;
        console.error('[Azure Security] Fetch failed:', err);
        // A failed refresh keeps the data already on screen and says the refresh failed; a
        // failed first load has nothing to keep.
        setError(err instanceof Error && err.message ? err.message : 'Security data request failed.');
        if (!forceRefresh) setSecurityData(null);
      } finally {
        if (abortRef.current === controller) {
          setIsLoading(false);
          setIsRefreshing(false);
        }
      }
    },
    [selectedAccountId]
  );

  // One load per selected subscription. The previous data is cleared first so another
  // subscription's findings are never shown under this one while it loads.
  useEffect(() => {
    setSecurityData(null);
    setError(null);
    loadSecurityData(false);
    return () => abortRef.current?.abort();
  }, [loadSecurityData]);

  return { securityData, isLoading, isRefreshing, error, loadSecurityData };
};
