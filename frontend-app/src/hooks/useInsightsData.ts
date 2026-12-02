import { useState, useCallback } from 'react';
import { apiFetchJson } from '../utils/apiClient';
import type { InsightsSummary } from '../types/aiops';

export function useInsightsData(period: string) {
  const [data, setData] = useState<InsightsSummary | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadInsights = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const result = await apiFetchJson<InsightsSummary>(
        `/api/xamops/aiops/insights?period=${period}`
      );
      setData(result);
    } catch (e) {
      // Surfaced, not swallowed: a failed load showed as "no data".
      setData(null);
      setError(e instanceof Error && e.message ? e.message : 'The request failed');
    } finally {
      setLoading(false);
    }
  }, [period]);

  return { data, loading, error, loadInsights };
}
