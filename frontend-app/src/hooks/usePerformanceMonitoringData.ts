import { useState, useCallback } from 'react';
import { apiFetchJson } from '../utils/apiClient';
import type { PerformanceMetrics } from '../types/aiops';

export function usePerformanceMonitoringData(period: string, provider?: string, model?: string) {
  const [data, setData] = useState<PerformanceMetrics | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadPerformanceMetrics = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      let url = `/api/xamops/aiops/performance?period=${period}`;
      if (provider) url += `&provider=${encodeURIComponent(provider)}`;
      if (model) url += `&model=${encodeURIComponent(model)}`;
      const result = await apiFetchJson<PerformanceMetrics>(url);
      setData(result);
    } catch (e) {
      // Surfaced, not swallowed: a failed load showed as "no data".
      setData(null);
      setError(e instanceof Error && e.message ? e.message : 'The request failed');
    } finally {
      setLoading(false);
    }
  }, [period, provider, model]);

  return { data, loading, error, loadPerformanceMetrics };
}
