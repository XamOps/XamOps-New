import { useState, useEffect, useCallback, useRef } from 'react';
import type { AzurePerformanceData, AzurePerformanceStatus } from '../types/azurePerformance';

interface UseAzurePerformanceDataParams {
  selectedAccountId: string | null;
}

interface UseAzurePerformanceDataReturn {
  performanceData: AzurePerformanceData | null;
  isLoading: boolean;
  isRefreshing: boolean;
  /** Why the last request failed, when it did; null otherwise. */
  error: string | null;
  loadPerformanceData: (forceRefresh?: boolean) => Promise<void>;
}

/**
 * Browser copy of the response, only to avoid refetching while someone moves between pages.
 * It was 24 hours, so a recommendation fixed in Azure kept showing for a day; the server
 * already caches in Redis for an hour.
 */
const CACHE_DURATION = 2 * 60 * 1000; // 2 minutes

const cacheKey = (accountId: string) => `azure_performance_${accountId}`;

const readCache = (accountId: string): AzurePerformanceData | null => {
  try {
    const cached = localStorage.getItem(cacheKey(accountId));
    const expiry = localStorage.getItem(`${cacheKey(accountId)}_expiry`);
    if (cached && expiry && Date.now() <= parseInt(expiry, 10)) {
      const data = JSON.parse(cached) as AzurePerformanceData;
      // Failures cached by an older build carried a perfect score; never serve them.
      if (!data.status || data.status === 'API_ERROR' || data.status === 'PERMISSION_ERROR') return null;
      return data;
    }
  } catch (err) {
    console.error('[Azure Performance] Cache read failed:', err);
  }
  return null;
};

const writeCache = (accountId: string, data: AzurePerformanceData) => {
  try {
    localStorage.setItem(cacheKey(accountId), JSON.stringify(data));
    localStorage.setItem(`${cacheKey(accountId)}_expiry`, (Date.now() + CACHE_DURATION).toString());
  } catch (err) {
    console.error('[Azure Performance] Cache write failed:', err);
  }
};

export const useAzurePerformanceData = ({
  selectedAccountId,
}: UseAzurePerformanceDataParams): UseAzurePerformanceDataReturn => {
  const [performanceData, setPerformanceData] = useState<AzurePerformanceData | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Latest request wins. The old "is fetching" flag dropped a newly selected subscription's
  // load, and a late answer for the previous subscription rendered under the new one.
  const abortRef = useRef<AbortController | null>(null);
  const accountRef = useRef<string | null>(selectedAccountId);
  accountRef.current = selectedAccountId;

  const loadPerformanceData = useCallback(
    async (forceRefresh = false) => {
      const accountId = selectedAccountId;
      if (!accountId) {
        abortRef.current?.abort();
        setPerformanceData(null);
        setIsLoading(false);
        return;
      }

      if (!forceRefresh) {
        const cached = readCache(accountId);
        if (cached) {
          abortRef.current?.abort();
          setPerformanceData(cached);
          setError(null);
          setIsLoading(false);
          return;
        }
      }

      abortRef.current?.abort();
      const controller = new AbortController();
      abortRef.current = controller;

      // A refresh keeps the current data on screen; the cache is replaced only by a good answer.
      if (forceRefresh) setIsRefreshing(true);
      else setIsLoading(true);

      try {
        const url = `/api/xamops/azure/performance?accountId=${encodeURIComponent(accountId)}&forceRefresh=${forceRefresh}`;
        const res = await fetch(url, {
          credentials: 'include',
          headers: { Accept: 'application/json' },
          signal: controller.signal,
        });
        if (!res.ok) {
          throw new Error(res.status === 403
            ? 'You do not have access to this subscription.'
            : `Performance data request failed (HTTP ${res.status}).`);
        }

        const raw = await res.json();
        if (controller.signal.aborted || accountRef.current !== accountId) return;
        const data: AzurePerformanceData = {
          status: (raw.status as AzurePerformanceStatus) ?? 'API_ERROR',
          // Missing is unknown, not a perfect score.
          performanceScore: typeof raw.performanceScore === 'number' ? raw.performanceScore : 0,
          insights: Array.isArray(raw.insights) ? raw.insights : [],
        };

        setPerformanceData(data);
        setError(null);
        if (data.status === 'OK' || data.status === 'NO_DATA') writeCache(accountId, data);
      } catch (err) {
        if (controller.signal.aborted || accountRef.current !== accountId) return;
        console.error('[Azure Performance] Fetch failed:', err);
        // A failed refresh used to be ignored entirely; it now keeps the data and says so.
        setError(err instanceof Error && err.message ? err.message : 'Performance data request failed.');
        if (!forceRefresh) setPerformanceData(null);
      } finally {
        if (abortRef.current === controller) {
          setIsLoading(false);
          setIsRefreshing(false);
        }
      }
    },
    [selectedAccountId]
  );

  useEffect(() => {
    setPerformanceData(null);
    setError(null);
    loadPerformanceData(false);
    return () => abortRef.current?.abort();
  }, [loadPerformanceData]);

  return { performanceData, isLoading, isRefreshing, error, loadPerformanceData };
};
