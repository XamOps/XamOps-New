import { useQuery } from '@tanstack/react-query';
import { getCost, type CostView } from '../../api/autospottingApi';
import { autoSpottingKeys } from './useAutoSpottingConfig';

/** The account's cost estimate (On-Demand cost, what you pay, what you save) per group and in total. */
export function useCostView(accountId: number | null) {
  return useQuery<CostView>({
    queryKey: autoSpottingKeys.cost(accountId),
    queryFn: () => getCost(accountId as number),
    enabled: accountId !== null,
    retry: false,
    staleTime: 60_000,
  });
}
