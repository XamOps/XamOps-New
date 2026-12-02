import { useState, useCallback } from 'react';
import { apiFetchJson } from '../utils/apiClient';
import type { ComputeMetricsSummary } from '../types/aiops';

export function useComputeMetricsData(period: string, provider: string) {
  const [data, setData] = useState<ComputeMetricsSummary | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadComputeMetrics = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      let url = `/api/xamops/aiops/compute-metrics?period=${period}`;
      if (provider) url += `&provider=${encodeURIComponent(provider)}`;
      const result = await apiFetchJson<ComputeMetricsSummary>(url);
      setData(result);
    } catch (e) {
      // Surfaced, not swallowed: a failed load showed as "no data".
      setData(null);
      setError(e instanceof Error && e.message ? e.message : 'The request failed');
    } finally {
      setLoading(false);
    }
  }, [period, provider]);

  return { data, loading, error, loadComputeMetrics };
}
