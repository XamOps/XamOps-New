import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { getAnalyticsEvents, type AnalyticsEventsPage } from '../../api/autospottingApi';
import { autoSpottingKeys } from './useAutoSpottingConfig';
/** One page of the received events for `from` to `to` (`YYYY-MM-DD`, UTC). The previous page stays visible while the next loads. */
export function useAnalyticsEvents(accountId: number | null, from: string, to: string, page: number, size: number, enabled = true) {
  return useQuery<AnalyticsEventsPage>({
    queryKey: autoSpottingKeys.analyticsEvents(accountId, from, to, page, size),
    queryFn: () => getAnalyticsEvents(accountId as number, { from, to, page, size }),
    enabled: enabled && accountId !== null,
    placeholderData: keepPreviousData,
    retry: false,
    staleTime: 30_000,
  });
}
