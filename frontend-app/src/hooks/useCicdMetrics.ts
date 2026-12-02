import { useState, useEffect, useCallback } from 'react';
import { CicdMetrics, TimeRange } from '../types/cicdPipelines';
import apiClient from '../utils/apiClient';
import { classifyApiError } from '../utils/k8sApiError';

interface UseCicdMetricsReturn {
  metrics: CicdMetrics | null;
  isLoading: boolean;
  error: string | null;
  days: TimeRange;
  setDays: (d: TimeRange) => void;
  refetch: () => Promise<void>;
}

const EMPTY_METRICS: CicdMetrics = {
  successRate: 0,
  totalRuns: 0,
  failureCount: 0,
  avgDurationSeconds: 0,
  prevSuccessRate: 0,
  prevTotalRuns: 0,
  prevFailureCount: 0,
  prevAvgDurationSeconds: 0,
  dora: null,
  dailyStats: [],
  topFailingStages: [],
  topFailingWorkflows: [],
};

export function useCicdMetrics(provider: 'github' | 'jenkins'): UseCicdMetricsReturn {
  const [metrics, setMetrics] = useState<CicdMetrics | null>(null);
  const [isLoading, setIsLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [days, setDays] = useState<TimeRange>(7);

  const fetchMetrics = useCallback(async () => {
    setIsLoading(true);
    setError(null);
    try {
      const data = await apiClient.get<CicdMetrics>(
        `/api/cicd/${provider}/metrics?days=${days}`
      );
      const isValid = data && typeof data === 'object' && !Array.isArray(data) && typeof (data as any).successRate === 'number';
      setMetrics(isValid ? data : EMPTY_METRICS);
    } catch (e: unknown) {
      // No zero-filled metrics on failure: the cards rendered 0 runs / 0% success under the error,
      // which reads as real data. The page hides them while `error` is set.
      const { kind, status } = classifyApiError(e);
      setError(kind === 'network'
        ? 'the XamOps server could not be reached'
        : `the metrics request failed${status ? ` (HTTP ${status})` : ''}`);
      setMetrics(null);
    } finally {
      setIsLoading(false);
    }
  }, [provider, days]);

  useEffect(() => {
    fetchMetrics();
  }, [fetchMetrics]);

  return { metrics, isLoading, error, days, setDays, refetch: fetchMetrics };
}
