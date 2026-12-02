import { useState, useCallback } from 'react';
import { apiFetchJson } from '../utils/apiClient';
import type { InferenceOverview } from '../types/aiops';

export function useManagedInferenceData(period: string) {
  const [data, setData] = useState<InferenceOverview | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const loadInference = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      const result = await apiFetchJson<InferenceOverview>(
        `/api/xamops/aiops/managed-inference?period=${period}`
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

  return { data, loading, error, loadInference };
}
