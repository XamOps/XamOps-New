import { useQuery, type UseQueryResult } from '@tanstack/react-query';
import { XpApiError, isXpDemo } from '../../api/xampulseApi';
import { xampulseAlertsApi } from '../../api/xampulseAlertsApi';
import type { XpPredefinedAlert } from '../../types/xampulse';
/**
 * The security alerts (possible crypto mining) of the accounts, with each one's settings and the default.
 * Its own module (re-exported by useXamPulseQueries) so pages whose tests mock useXamPulseQueries still render.
 * Same retry rule as useXamPulseQueries: no retry on a client error (4xx), one retry otherwise.
 */
export function useSecurityAlerts(accountIds: number[]): UseQueryResult<XpPredefinedAlert[], XpApiError> {
  return useQuery<XpPredefinedAlert[], XpApiError>({
    queryKey: ['xp', isXpDemo() ? 'demo' : 'live', 'security-alerts', accountIds], enabled: accountIds.length > 0,
    retry: (count, err) => !(err instanceof XpApiError && err.status > 0 && err.status < 500) && count < 1, refetchOnWindowFocus: false,
    queryFn: () => xampulseAlertsApi.securityAlerts(accountIds),
  });
}
