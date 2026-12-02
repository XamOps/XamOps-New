import { apiFetch } from '../utils/apiClient';

/**
 * Realized AWS rightsizing savings for the current calendar month (UTC).
 *
 * A row exists when an AWS recommendation disappeared on Refresh Analysis and the instance now
 * runs exactly the recommended type. The total starts at 0 on the 1st of each month.
 */

export interface RealizedRightsizingItem {
  instanceId: string;
  instanceName: string | null;
  region: string;
  oldType: string;
  newType: string;
  oldMonthlyCost: number;
  newMonthlyCost: number;
  monthlySavings: number;
  /** ISO-8601 UTC: when XamOps noticed the change. */
  detectedAt: string;
}

export interface RealizedRightsizingSummary {
  /** e.g. "2026-06". */
  month: string;
  totalMonthlySavings: number;
  items: RealizedRightsizingItem[];
}

const isSummary = (body: unknown): body is RealizedRightsizingSummary =>
  typeof body === 'object' &&
  body !== null &&
  typeof (body as RealizedRightsizingSummary).month === 'string' &&
  typeof (body as RealizedRightsizingSummary).totalMonthlySavings === 'number' &&
  Array.isArray((body as RealizedRightsizingSummary).items);

/** Returns null when the request fails or the body is not the expected shape. */
export const fetchRealizedRightsizing = async (
  accountId: string,
): Promise<RealizedRightsizingSummary | null> => {
  const params = new URLSearchParams({ accountId });
  try {
    const res = await apiFetch(`/api/xamops/rightsizing/realized?${params}`);
    if (!res.ok) return null;
    const body: unknown = await res.json();
    return isSummary(body) ? body : null;
  } catch (err) {
    console.error('[Rightsizing] Failed to load realized savings:', err);
    return null;
  }
};
