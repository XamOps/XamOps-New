import { useState, useCallback } from 'react';
import apiClient from '../utils/apiClient';
import { getCommitmentCoverage, legacyRispCoveragePath, type RispCoverageBody } from '../api/autospottingApi';

export interface RiCoverage {
  instanceType: string;
  region: string;
  availabilityZone: string;
  coveragePercent: number;
}

export interface SpCoverage {
  planType: string;
  coveragePercent: number;
}

export interface RispCoverageData {
  collectedAt: string | null;
  /** null when the backend sent no value; never shown as 0. */
  totalRiUtilizationPercent: number | null;
  totalSpUtilizationPercent: number | null;
  /** true / false when the account has / has no RIs or Savings Plans; null when unknown. */
  hasCommitments: boolean | null;
  hasRi: boolean | null;
  hasSp: boolean | null;
  /** Utilization (how much of what was bought was used), distinct from coverage. */
  riUtilizationPercent: number | null;
  spUtilizationPercent: number | null;
  /** A plain sentence when the figures could not be read. */
  coverageError: string | null;
  riCoverages: RiCoverage[];
  spCoverages: SpCoverage[];
}

/**
 * `accountId` is the AWS account id the legacy page uses. With `v2AccountId` (the XamOps account id) the
 * shell's Commitments view reads the v2 endpoint instead; the legacy page keeps its old path until Phase 36.
 */
export const useRispCoverage = (accountId: string | null, v2AccountId?: number | null) => {
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [data, setData] = useState<RispCoverageData>({
    collectedAt: null,
    totalRiUtilizationPercent: null,
    totalSpUtilizationPercent: null,
    hasCommitments: null,
    hasRi: null,
    hasSp: null,
    riUtilizationPercent: null,
    spUtilizationPercent: null,
    coverageError: null,
    riCoverages: [],
    spCoverages: []
  });

  const fetchRispCoverage = useCallback(async () => {
    if (!accountId && v2AccountId == null) {
      setError('No account ID provided');
      return;
    }

    setLoading(true);
    setError(null);

    try {
      const response: RispCoverageBody & Record<string, any> =
        v2AccountId != null
          ? await getCommitmentCoverage(v2AccountId)
          : await apiClient.get(legacyRispCoveragePath(accountId as string));

      // Transform backend snake_case to camelCase
      const transformedData: RispCoverageData = {
        collectedAt: response.collected_at || null,
        totalRiUtilizationPercent: response.total_ri_utilization_percent ?? null,
        totalSpUtilizationPercent: response.total_sp_utilization_percent ?? null,
        hasCommitments: response.has_commitments ?? null,
        hasRi: response.has_ri ?? null,
        hasSp: response.has_sp ?? null,
        riUtilizationPercent: response.ri_utilization_percent ?? null,
        spUtilizationPercent: response.sp_utilization_percent ?? null,
        coverageError: response.coverage_error ?? null,
        riCoverages: (response.ri_coverages || []).map((item: any) => ({
          instanceType: item.instance_type || '',
          region: item.region || '',
          availabilityZone: item.availability_zone || '',
          coveragePercent: item.coverage_percent || 0
        })).filter((item: RiCoverage) => item.coveragePercent > 0), // Only show items with coverage
        spCoverages: (response.sp_coverages || []).map((item: any) => ({
          planType: item.plan_type || '',
          coveragePercent: item.coverage_percent || 0
        })).filter((item: SpCoverage) => item.coveragePercent > 0) // Only show items with coverage
      };

      setData(transformedData);
    } catch (err: any) {
      console.error('Error loading RI/SP coverage data:', err);
      setError(err.message || 'Failed to load RI/SP coverage data');
    } finally {
      setLoading(false);
    }
  }, [accountId, v2AccountId]);

  return {
    loading,
    error,
    data,
    fetchRispCoverage
  };
};
