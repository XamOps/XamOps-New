import { useQuery } from '@tanstack/react-query';
import { getAnalyticsInsights, type AnalyticsInsights } from '../../api/autospottingApi';
import { autoSpottingKeys } from './useAutoSpottingConfig';
/** The Analytics tab's charts, heatmap and event list for `from` to `to` (`YYYY-MM-DD`, UTC). */
export function useAnalyticsInsights(accountId: number | null, from: string, to: string) {
  return useQuery<AnalyticsInsights>({
    queryKey: autoSpottingKeys.insights(accountId, from, to),
    queryFn: () => getAnalyticsInsights(accountId as number, { from, to }),
    enabled: accountId !== null,
    retry: false,
    staleTime: 60_000,
  });
}
