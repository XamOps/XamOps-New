import { useQuery } from '@tanstack/react-query';
import { getAnalyticsEvents, type AnalyticsEventsPage, type InsightsEvent } from '../../api/autospottingApi';
import { autoSpottingKeys } from './useAutoSpottingConfig';
const PAGE = 100;
/** The backend lists at most the newest 2000 events of a range: 20 pages of 100. */
const MAX_PAGES = 20;
export interface AllEvents {
  items: InsightsEvent[];
  /** Events in the range, as the backend counts them. */
  total: number;
  /** True when more than the newest 2000 exist. */
  capped: boolean;
}
/**
 * The received events of a range, read page by page (100 a page) until they are all loaded or the backend's newest-2000
 * limit is reached. The Events tab filters and exports what is loaded, and says so when that is less than the total.
 */
export function useAllAnalyticsEvents(accountId: number | null, from: string, to: string) {
  return useQuery<AllEvents>({
    queryKey: [...autoSpottingKeys.analyticsEvents(accountId, from, to, -1, PAGE)],
    queryFn: async () => {
      const items: InsightsEvent[] = [];
      let total = 0;
      let capped = false;
      for (let page = 0; page < MAX_PAGES; page += 1) {
        const p: AnalyticsEventsPage = await getAnalyticsEvents(accountId as number, { from, to, page, size: PAGE });
        items.push(...p.items);
        total = p.total;
        capped = p.capped;
        if (p.items.length < PAGE || items.length >= p.total) break;
      }
      return { items, total, capped };
    },
    enabled: accountId !== null,
    retry: false,
    staleTime: 30_000,
  });
}
