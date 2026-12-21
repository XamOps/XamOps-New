import { useCallback, useRef } from 'react';
import { useQuery } from '@tanstack/react-query';
import { getGroupInstances, type GroupInstances } from '../../api/autospottingApi';
import { autoSpottingKeys } from './useAutoSpottingConfig';

/**
 * The instances of one group by key, read live (the backend caches 15 s). `refresh` reads again past both
 * caches (`Cache-Control: no-cache`).
 */
export function useGroupInstances(accountId: number | null, groupKey: string | null, enabled = true) {
  const bypass = useRef(false);
  const query = useQuery<GroupInstances>({
    queryKey: autoSpottingKeys.groupInstances(accountId, groupKey),
    queryFn: () => {
      const noCache = bypass.current;
      bypass.current = false;
      return getGroupInstances(accountId as number, groupKey as string, { noCache });
    },
    enabled: enabled && accountId !== null && !!groupKey,
    retry: false,
    staleTime: 15_000,
  });
  const { refetch } = query;
  const refresh = useCallback(() => {
    bypass.current = true;
    return refetch();
  }, [refetch]);
  return { ...query, refresh };
}
