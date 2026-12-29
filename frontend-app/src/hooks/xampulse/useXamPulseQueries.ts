import { useInfiniteQuery, useQuery as useTanstackQuery, type QueryKey, type UseQueryOptions, type UseQueryResult } from '@tanstack/react-query';
import { keepWhileSliding } from '../../utils/xampulse/slidingWindow';
import { xampulseApi, XpApiError, isXpDemo } from '../../api/xampulseApi';
import { xampulseSetupApi } from '../../api/xampulseSetupApi';
import { xampulseAlertsApi, type IncidentListParams } from '../../api/xampulseAlertsApi';
import type {
  XpAccountRef, XpAlertRule, XpChange, XpDiskFleet, XpPredefinedAlert, XpRecipientCandidate, XpChannel, XpConnections, XpContainerCosts, XpContainerDisk, XpContainerMemory, XpContainerProcesses, XpContainerRequests, XpContainerRow, XpContainerSummary, XpForecast, XpHostDisk, XpHostDiskPerf, XpHostJvms, XpHostLimits, XpHostMemory, XpHostNetHealth, XpHostRow, XpHostSummary, XpIncident, XpInsight,
  XpLogFacetsResponse, XpLogHistogramResponse, XpLogNoise, XpExplain, XpLogPatternsResponse, XpLogSearchResponse, XpMetricCatalogEntry,
  XpMetricQueryRequest, XpMetricQueryResponse, XpOverview, XpPage, XpProcessRow, XpScope, XpSilence, XpStatus,
  XpTrustPanel, XpUsage, XpSetupOverview, XpAzureSetup, XpInstanceCandidate, XpBucketCandidate, XpLogSource, XpAuditEntry, XpEvent, XpChangeFeedItem, XpInvestigation, XpExposure, XpCostPerf, XpInfrastructure,
  XpApmOverview, XpApmServiceDetail, XpApmOperationDetail, XpApmOperationKey, XpApmTrace, XpApmTraceQuery, XpApmTraceRow, XpApmPeerCalls, XpApmServiceCalls, XpApmTracedHost,
} from '../../types/xampulse';

/** Do not retry client errors (4xx); retry transient failures once. */
const retry = (count: number, err: unknown): boolean => !(err instanceof XpApiError && err.status > 0 && err.status < 500) && count < 1;

const base = { retry, refetchOnWindowFocus: false } as const;
const demoKey = (): string => (isXpDemo() ? 'demo' : 'live');

/**
 * Every XamPulse query: when only the time window slid (each minute, or on refresh) the previous answer stays on
 * screen until the new one arrives, so panels update in place instead of flashing their skeleton. Another host,
 * account, filter or range length still starts empty (utils/xampulse/slidingWindow). A query's own placeholderData wins.
 */
function useQuery<T, E>(options: UseQueryOptions<T, E, T, QueryKey>): UseQueryResult<T, E> {
  // The cast only bridges TanStack's NonFunctionGuard<T> for a generic T: the function returns the previous data as is.
  const placeholderData = keepWhileSliding<T>(options.queryKey) as UseQueryOptions<T, E, T, QueryKey>['placeholderData'];
  return useTanstackQuery<T, E, T, QueryKey>({ placeholderData, ...options });
}

export function useXpStatus(): UseQueryResult<XpStatus, XpApiError> {
  return useQuery<XpStatus, XpApiError>({ ...base, queryKey: ['xp', demoKey(), 'status'], queryFn: () => xampulseApi.status(), staleTime: 60_000 });
}

export function useXpAccounts(): UseQueryResult<XpAccountRef[], XpApiError> {
  return useQuery<XpAccountRef[], XpApiError>({ ...base, queryKey: ['xp', demoKey(), 'accounts'], queryFn: () => xampulseApi.accounts(), staleTime: 30_000 });
}

export function useOverview(scope: XpScope): UseQueryResult<XpOverview, XpApiError> {
  return useQuery<XpOverview, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'overview', scope.accountIds, scope.from, scope.to], enabled: scope.accountIds.length > 0,
    queryFn: () => xampulseApi.overview(scope.accountIds, scope.from, scope.to), refetchInterval: 30_000,
  });
}

export interface HostListParams { q?: string; state?: string; page?: number; size?: number; sort?: string }
export function useHosts(accountIds: number[], params: HostListParams = {}): UseQueryResult<XpPage<XpHostRow>, XpApiError> {
  return useQuery<XpPage<XpHostRow>, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'hosts', accountIds, params], enabled: accountIds.length > 0,
    queryFn: () => xampulseApi.hosts({ accountIds, ...params }), refetchInterval: 30_000,
  });
}

/**
 * Each host's name (its EC2 Name tag) by instance id, for lists that only carry the id (the Logs page's Host filter).
 * Hosts without a name are left out. One page of the host list (the server caps it at 200), kept for 5 minutes.
 */
export function useHostNames(accountIds: number[]): UseQueryResult<Readonly<Record<string, string>>, XpApiError> {
  return useQuery<Readonly<Record<string, string>>, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'host-names', accountIds], enabled: accountIds.length > 0, staleTime: 300_000,
    queryFn: async () => {
      const page = await xampulseApi.hosts({ accountIds, size: 200 });
      return Object.fromEntries(page.items.filter((h) => h.name && h.name !== h.instanceId).map((h) => [h.instanceId, h.name]));
    },
  });
}
export function useInfrastructure(accountIds: number[]): UseQueryResult<XpInfrastructure, XpApiError> {
  return useQuery<XpInfrastructure, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'infrastructure', accountIds], enabled: accountIds.length > 0,
    queryFn: () => xampulseApi.infrastructure(accountIds),
  });
}

/** compareOffsetSec: also read the main series that many seconds earlier, for the dashed "compare" line. */
export function useHostSummary(accountId: number | undefined, instanceId: string | undefined, from: string, to: string, compareOffsetSec?: number): UseQueryResult<XpHostSummary, XpApiError> {
  return useQuery<XpHostSummary, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'host', accountId, instanceId, from, to, compareOffsetSec ?? null], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostSummary(accountId as number, instanceId as string, from, to, compareOffsetSec),
    // Turning the comparison on or off, or the window sliding on, keeps the charts on screen while it loads; another
    // host or range length never shows the previous one's numbers.
    placeholderData: (previous, previousQuery) => {
      const k = previousQuery?.queryKey;
      if (k && k[3] === accountId && k[4] === instanceId && k[5] === from && k[6] === to) return previous;
      return keepWhileSliding<XpHostSummary>(['xp', demoKey(), 'host', accountId, instanceId, from, to, compareOffsetSec ?? null])(previous, previousQuery);
    },
  });
}

export function useHostLimits(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpHostLimits, XpApiError> {
  return useQuery<XpHostLimits, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'limits', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostLimits(accountId as number, instanceId as string, from, to),
  });
}

export function useHostJvms(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpHostJvms, XpApiError> {
  return useQuery<XpHostJvms, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'jvm', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostJvms(accountId as number, instanceId as string, from, to),
  });
}

export function useHostMemory(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpHostMemory, XpApiError> {
  return useQuery<XpHostMemory, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'host-memory', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostMemory(accountId as number, instanceId as string, from, to),
  });
}

export function useHostDisk(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpHostDisk, XpApiError> {
  return useQuery<XpHostDisk, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'host-disk', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostDisk(accountId as number, instanceId as string, from, to),
  });
}

export function useHostDiskPerf(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpHostDiskPerf, XpApiError> {
  return useQuery<XpHostDiskPerf, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'disk-perf', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostDiskPerf(accountId as number, instanceId as string, from, to),
  });
}

export function useHostNetHealth(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpHostNetHealth, XpApiError> {
  return useQuery<XpHostNetHealth, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'net-health', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostNetHealth(accountId as number, instanceId as string, from, to),
  });
}

/** A host's (name undefined) or a container's connections in the last 72 hours; not tied to the page's range. */
export function useConnections(accountId: number | undefined, instanceId: string | undefined, name?: string): UseQueryResult<XpConnections, XpApiError> {
  return useQuery<XpConnections, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'connections', accountId, instanceId, name ?? null], enabled: accountId !== undefined && !!instanceId,
    staleTime: 60_000,
    queryFn: () => (name ? xampulseApi.containerConnections(accountId as number, instanceId as string, name)
      : xampulseApi.hostConnections(accountId as number, instanceId as string)),
  });
}

export function useContainerProcesses(accountId: number | undefined, instanceId: string | undefined, name: string | undefined, from: string, to: string): UseQueryResult<XpContainerProcesses, XpApiError> {
  return useQuery<XpContainerProcesses, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'container-processes', accountId, instanceId, name, from, to], enabled: accountId !== undefined && !!instanceId && !!name,
    queryFn: () => xampulseApi.containerProcesses(accountId as number, instanceId as string, name as string, from, to),
  });
}

export function useContainerMemory(accountId: number | undefined, instanceId: string | undefined, name: string | undefined, from: string, to: string): UseQueryResult<XpContainerMemory, XpApiError> {
  return useQuery<XpContainerMemory, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'container-memory', accountId, instanceId, name, from, to], enabled: accountId !== undefined && !!instanceId && !!name,
    queryFn: () => xampulseApi.containerMemory(accountId as number, instanceId as string, name as string, from, to),
  });
}

export function useContainerDisk(accountId: number | undefined, instanceId: string | undefined, name: string | undefined, from: string, to: string): UseQueryResult<XpContainerDisk, XpApiError> {
  return useQuery<XpContainerDisk, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'container-disk', accountId, instanceId, name, from, to], enabled: accountId !== undefined && !!instanceId && !!name,
    queryFn: () => xampulseApi.containerDisk(accountId as number, instanceId as string, name as string, from, to),
  });
}

export function useContainerRequests(accountId: number | undefined, instanceId: string | undefined, name: string | undefined, from: string, to: string): UseQueryResult<XpContainerRequests, XpApiError> {
  return useQuery<XpContainerRequests, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'container-requests', accountId, instanceId, name, from, to], enabled: accountId !== undefined && !!instanceId && !!name,
    queryFn: () => xampulseApi.containerRequests(accountId as number, instanceId as string, name as string, from, to),
  });
}

export function useContainerSummary(accountId: number | undefined, instanceId: string | undefined, name: string | undefined, from: string, to: string): UseQueryResult<XpContainerSummary, XpApiError> {
  return useQuery<XpContainerSummary, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'container', accountId, instanceId, name, from, to], enabled: accountId !== undefined && !!instanceId && !!name,
    queryFn: () => xampulseApi.containerSummary(accountId as number, instanceId as string, name as string, from, to),
  });
}

export function useHostsDiskSpace(accountIds: number[]): UseQueryResult<XpDiskFleet, XpApiError> {
  return useQuery<XpDiskFleet, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'hosts-disk-space', accountIds], enabled: accountIds.length > 0,
    queryFn: () => xampulseApi.hostsDiskSpace(accountIds),
  });
}

export function useHostChanges(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpChange[], XpApiError> {
  return useQuery<XpChange[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'changes', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostChanges(accountId as number, instanceId as string, from, to),
  });
}

export function useHostExposure(accountId: number | undefined, instanceId: string | undefined): UseQueryResult<XpExposure, XpApiError> {
  return useQuery<XpExposure, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'exposure', accountId, instanceId], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostExposure(accountId as number, instanceId as string), staleTime: 60_000,
  });
}

export function useHostCost(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpCostPerf, XpApiError> {
  return useQuery<XpCostPerf, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'cost', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostCost(accountId as number, instanceId as string, from, to), staleTime: 60_000,
  });
}

export function useHostContainerCosts(accountId: number | undefined, instanceId: string | undefined, from: string, to: string): UseQueryResult<XpContainerCosts, XpApiError> {
  return useQuery<XpContainerCosts, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'container-costs', accountId, instanceId, from, to], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostContainerCosts(accountId as number, instanceId as string, from, to), staleTime: 60_000,
  });
}

/** Investigate runs only when asked for (the section is open): it reads several sources at once. */
/** Explain this spike: runs when asked (it reads several sources); kept a minute per range. */
export function useHostExplain(accountId: number | undefined, instanceId: string | undefined, from: string, to: string, signal: 'CPU' | 'MEMORY', enabled: boolean, at?: string): UseQueryResult<XpExplain, XpApiError> {
  return useQuery<XpExplain, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'explain', accountId, instanceId, from, to, signal, at], enabled: enabled && accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.explain(accountId as number, instanceId as string, from, to, signal, at), staleTime: 60_000,
  });
}

/** APM: services with requests in the range and the map between them. */
// The APM reads take the hosts the page is narrowed to: none (the default) is every host.
const NO_HOSTS: readonly string[] = [];

export function useApmServices(accountIds: number[], from: string, to: string, hosts: readonly string[] = NO_HOSTS): UseQueryResult<XpApmOverview, XpApiError> {
  return useQuery<XpApmOverview, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm', accountIds, from, to, hosts], enabled: accountIds.length > 0,
    queryFn: () => xampulseApi.apmServices(accountIds, from, to, hosts),
  });
}

/** The hosts that sent spans in the range, busiest first: the APM page's host filter. */
export function useApmHosts(accountIds: number[], from: string, to: string): UseQueryResult<XpApmTracedHost[], XpApiError> {
  return useQuery<XpApmTracedHost[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-hosts', accountIds, from, to], enabled: accountIds.length > 0,
    queryFn: () => xampulseApi.apmHosts(accountIds, from, to),
  });
}

export function useApmService(accountId: number | undefined, service: string | undefined, from: string, to: string,
  hosts: readonly string[] = NO_HOSTS): UseQueryResult<XpApmServiceDetail, XpApiError> {
  return useQuery<XpApmServiceDetail, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-service', accountId, service, from, to, hosts], enabled: accountId !== undefined && !!service,
    queryFn: () => xampulseApi.apmService(accountId as number, service as string, from, to, hosts),
  });
}

/** One endpoint or job of a service in the range (its drawer): numbers, series, failures grouped, where it ran, examples. */
export function useApmOperation(accountId: number | undefined, service: string | undefined, op: XpApmOperationKey | undefined, from: string, to: string,
  hosts: readonly string[] = NO_HOSTS): UseQueryResult<XpApmOperationDetail, XpApiError> {
  return useQuery<XpApmOperationDetail, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-operation', accountId, service, op?.kind, op?.name, op?.held, op?.dbSystem ?? null, op?.peer ?? null, from, to, hosts],
    enabled: accountId !== undefined && !!service && !!op,
    queryFn: () => xampulseApi.apmOperation(accountId as number, service as string, op as XpApmOperationKey, from, to, hosts),
  });
}

export function useApmServiceChanges(accountId: number | undefined, service: string | undefined, from: string, to: string,
  hosts: readonly string[] = NO_HOSTS): UseQueryResult<XpChange[], XpApiError> {
  return useQuery<XpChange[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-service-changes', accountId, service, from, to, hosts], enabled: accountId !== undefined && !!service,
    queryFn: () => xampulseApi.apmServiceChanges(accountId as number, service as string, from, to, hosts),
  });
}

export function useApmTraces(accountId: number | undefined, from: string, to: string, q: XpApmTraceQuery, enabled = true): UseQueryResult<XpApmTraceRow[], XpApiError> {
  return useQuery<XpApmTraceRow[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-traces', accountId, from, to, q], enabled: enabled && accountId !== undefined,
    queryFn: () => xampulseApi.apmTraces(accountId as number, from, to, q),
  });
}

export function useApmPeerCalls(accountId: number | undefined, from: string, to: string, peers: string[], caller?: string,
  hosts: readonly string[] = NO_HOSTS): UseQueryResult<XpApmPeerCalls, XpApiError> {
  return useQuery<XpApmPeerCalls, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-peer-calls', accountId, from, to, peers, caller ?? null, hosts], enabled: accountId !== undefined && peers.length > 0,
    queryFn: () => xampulseApi.apmPeerCalls(accountId as number, from, to, peers, caller, hosts),
  });
}

export function useApmAwsCalls(accountId: number | undefined, from: string, to: string, service: string | undefined, caller?: string,
  hosts: readonly string[] = NO_HOSTS): UseQueryResult<XpApmPeerCalls, XpApiError> {
  return useQuery<XpApmPeerCalls, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-aws-calls', accountId, from, to, service ?? null, caller ?? null, hosts], enabled: accountId !== undefined && !!service,
    queryFn: () => xampulseApi.apmAwsCalls(accountId as number, from, to, service as string, caller, hosts),
  });
}

export function useApmServiceCalls(accountId: number | undefined, caller: string | undefined, callee: string | undefined, from: string, to: string,
  enabled = true, hosts: readonly string[] = NO_HOSTS): UseQueryResult<XpApmServiceCalls, XpApiError> {
  return useQuery<XpApmServiceCalls, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-service-calls', accountId, caller, callee, from, to, hosts],
    enabled: enabled && accountId !== undefined && !!caller && !!callee,
    queryFn: () => xampulseApi.apmServiceCalls(accountId as number, caller as string, callee as string, from, to, hosts),
  });
}

/** A whole trace; at narrows the search to the hour around a known time (a list row or a log line). */
export function useApmTrace(accountId: number | undefined, traceId: string | undefined, at?: string): UseQueryResult<XpApmTrace, XpApiError> {
  return useQuery<XpApmTrace, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'apm-trace', accountId, traceId, at ?? null], enabled: accountId !== undefined && !!traceId,
    queryFn: () => xampulseApi.apmTrace(accountId as number, traceId as string, at), staleTime: 5 * 60_000,
  });
}

export function useInvestigation(accountId: number | undefined, instanceId: string | undefined, from: string, to: string, enabled: boolean): UseQueryResult<XpInvestigation, XpApiError> {
  return useQuery<XpInvestigation, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'investigate', accountId, instanceId, from, to], enabled: enabled && accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.investigate(accountId as number, instanceId as string, from, to), staleTime: 60_000,
  });
}

export function useHostProcesses(accountId: number | undefined, instanceId: string | undefined, at?: string): UseQueryResult<XpProcessRow[], XpApiError> {
  return useQuery<XpProcessRow[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'procs', accountId, instanceId, at ?? 'latest'], enabled: accountId !== undefined && !!instanceId,
    queryFn: () => xampulseApi.hostProcesses(accountId as number, instanceId as string, at),
  });
}

export interface ContainerListParams { q?: string; page?: number; size?: number; sort?: string }
export function useContainers(accountIds: number[], params: ContainerListParams = {}): UseQueryResult<XpPage<XpContainerRow>, XpApiError> {
  return useQuery<XpPage<XpContainerRow>, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'containers', accountIds, params], enabled: accountIds.length > 0, queryFn: () => xampulseApi.containers({ accountIds, ...params }),
  });
}

export function useEvents(accountIds: number[], from: string, to: string): UseQueryResult<XpEvent[], XpApiError> {
  return useQuery<XpEvent[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'events', accountIds, from, to], enabled: accountIds.length > 0, queryFn: () => xampulseApi.events(accountIds, from, to),
  });
}
/** Deploys, configuration changes and host changes for the Overview "What changed" card, newest first. */
export function useChangeFeed(accountIds: number[], from: string, to: string): UseQueryResult<XpChangeFeedItem[], XpApiError> {
  return useQuery<XpChangeFeedItem[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'change-feed', accountIds, from, to], enabled: accountIds.length > 0, queryFn: () => xampulseApi.changeFeed(accountIds, from, to),
  });
}

// ---- logs ----
export function useLogSearch(scope: XpScope, query: string, enabled: boolean) {
  return useInfiniteQuery<XpLogSearchResponse, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'logs', scope, query], enabled: enabled && scope.accountIds.length > 0,
    initialPageParam: undefined as string | undefined,
    queryFn: ({ signal, pageParam }) => xampulseApi.logSearch({ scope, query, limit: 500, sort: 'TS_DESC', cursor: pageParam as string | undefined }, signal),
    getNextPageParam: (last) => last.nextCursor ?? undefined,
    placeholderData: keepWhileSliding(['xp', demoKey(), 'logs', scope, query]),
  });
}

export function useLogHistogram(scope: XpScope, query: string, enabled: boolean): UseQueryResult<XpLogHistogramResponse, XpApiError> {
  return useQuery<XpLogHistogramResponse, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'hist', scope, query], enabled: enabled && scope.accountIds.length > 0,
    queryFn: ({ signal }) => xampulseApi.logHistogram({ scope, query, buckets: 80 }, signal),
  });
}

export const FACET_FIELDS = ['severity', 'service', 'container', 'instance_id', 'region', 'source'];

export function useLogFacets(scope: XpScope, query: string, enabled: boolean): UseQueryResult<XpLogFacetsResponse, XpApiError> {
  return useQuery<XpLogFacetsResponse, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'facets', scope, query], enabled: enabled && scope.accountIds.length > 0,
    // Every value in use, not the top few: the "Add filter" panel lists them all.
    queryFn: ({ signal }) => xampulseApi.logFacets({ scope, query, fields: FACET_FIELDS, all: true }, signal),
  });
}

export function useLogPatterns(scope: XpScope, query: string, enabled: boolean): UseQueryResult<XpLogPatternsResponse, XpApiError> {
  return useQuery<XpLogPatternsResponse, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'patterns', scope, query], enabled: enabled && scope.accountIds.length > 0,
    queryFn: ({ signal }) => xampulseApi.logPatterns({ scope, query, compareToPrevious: true, limit: 30 }, signal),
  });
}

/** Loops, hidden failures and heavy patterns in the range (the Logs page's Noise view). */
export function useLogNoise(scope: XpScope, query: string, enabled: boolean): UseQueryResult<XpLogNoise, XpApiError> {
  return useQuery<XpLogNoise, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'noise', scope, query], enabled: enabled && scope.accountIds.length > 0,
    queryFn: ({ signal }) => xampulseApi.logNoise({ scope, query }, signal),
  });
}

// ---- metrics ----
export function useMetricQuery(req: XpMetricQueryRequest | null): UseQueryResult<XpMetricQueryResponse, XpApiError> {
  return useQuery<XpMetricQueryResponse, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'metrics', req], enabled: req !== null && req.scope.accountIds.length > 0 && req.series.length > 0,
    queryFn: ({ signal }) => xampulseApi.metricQuery(req as XpMetricQueryRequest, signal),
  });
}

export function useMetricCatalog(accountId: number | undefined, q: string): UseQueryResult<XpMetricCatalogEntry[], XpApiError> {
  return useQuery<XpMetricCatalogEntry[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'catalog', accountId, q], enabled: accountId !== undefined, staleTime: 5 * 60_000,
    queryFn: () => xampulseApi.metricCatalog(accountId as number, q),
  });
}

// ---- insights ----
export function useInsights(scope: XpScope): UseQueryResult<XpInsight[], XpApiError> {
  return useQuery<XpInsight[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'insights', scope.accountIds, scope.from, scope.to], enabled: scope.accountIds.length > 0,
    queryFn: () => xampulseApi.insights(scope.accountIds, scope.from, scope.to),
  });
}

export function useForecasts(accountId: number | undefined): UseQueryResult<XpForecast[], XpApiError> {
  return useQuery<XpForecast[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'forecasts', accountId], enabled: accountId !== undefined, queryFn: () => xampulseApi.forecasts(accountId as number),
  });
}

export function useUsage(accountId: number | undefined): UseQueryResult<XpUsage, XpApiError> {
  return useQuery<XpUsage, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'usage', accountId], enabled: accountId !== undefined, queryFn: () => xampulseApi.usage(accountId as number),
  });
}

export function useTrust(accountId: number | undefined): UseQueryResult<XpTrustPanel, XpApiError> {
  return useQuery<XpTrustPanel, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'trust', accountId], enabled: accountId !== undefined, queryFn: () => xampulseApi.trust(accountId as number),
  });
}

// ---- alerts ----
export function useRules(accountIds: number[]): UseQueryResult<XpAlertRule[], XpApiError> {
  return useQuery<XpAlertRule[], XpApiError>({ ...base, queryKey: ['xp', demoKey(), 'rules', accountIds], enabled: accountIds.length > 0, queryFn: () => xampulseAlertsApi.rules(accountIds) });
}
export function usePredefinedAlerts(accountIds: number[]): UseQueryResult<XpPredefinedAlert[], XpApiError> {
  return useQuery<XpPredefinedAlert[], XpApiError>({ ...base, queryKey: ['xp', demoKey(), 'predefined-alerts', accountIds], enabled: accountIds.length > 0,
    queryFn: () => xampulseAlertsApi.predefined(accountIds) });
}
export { useApplicationAlerts } from './useApplicationAlerts';
export { useSecurityAlerts } from './useSecurityAlerts';

/** The team members who can be picked to receive one account's alert emails. */
export function useAlertRecipients(accountId: number | undefined): UseQueryResult<XpRecipientCandidate[], XpApiError> {
  return useQuery<XpRecipientCandidate[], XpApiError>({ ...base, queryKey: ['xp', demoKey(), 'alert-recipients', accountId], enabled: !!accountId,
    queryFn: () => xampulseAlertsApi.recipients(accountId as number) });
}
/** Incidents of the accounts; a scope without from/to lists every incident (as Overview counts and SRE lists them). */
export function useIncidents(scope: Pick<XpScope, 'accountIds'> & Partial<Pick<XpScope, 'from' | 'to'>>, params: IncidentListParams = {}): UseQueryResult<XpPage<XpIncident>, XpApiError> {
  return useQuery<XpPage<XpIncident>, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'incidents', scope.accountIds, scope.from, scope.to, params], enabled: scope.accountIds.length > 0,
    queryFn: () => xampulseAlertsApi.incidents(scope.accountIds, { ...params, from: scope.from, to: scope.to }), refetchInterval: 30_000,
  });
}
export function useIncident(id: number | null): UseQueryResult<XpIncident, XpApiError> {
  return useQuery<XpIncident, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'incident', id], enabled: id !== null,
    queryFn: () => xampulseAlertsApi.incident(id as number),
  });
}
export function useSilences(accountIds: number[]): UseQueryResult<XpSilence[], XpApiError> {
  return useQuery<XpSilence[], XpApiError>({ ...base, queryKey: ['xp', demoKey(), 'silences', accountIds], enabled: accountIds.length > 0, queryFn: () => xampulseAlertsApi.silences(accountIds) });
}
export function useChannels(accountId: number | undefined, enabled: boolean): UseQueryResult<XpChannel[], XpApiError> {
  return useQuery<XpChannel[], XpApiError>({ ...base, queryKey: ['xp', demoKey(), 'channels', accountId], enabled: enabled && accountId !== undefined, queryFn: () => xampulseAlertsApi.channels(accountId as number) });
}

// ---- setup ----
export function useSetupOverview(accountId: number | undefined): UseQueryResult<XpSetupOverview, XpApiError> {
  return useQuery<XpSetupOverview, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'setup', accountId], enabled: accountId !== undefined, queryFn: () => xampulseSetupApi.overview(accountId as number),
  });
}
/**
 * An Azure connection's setup. Setup polls it every 30 s, so the VM list (read by the server in the background) and
 * each VM's install result appear without a reload; the host page reads it once for the portal link.
 */
export function useAzureSetup(accountId: number | undefined, poll = true): UseQueryResult<XpAzureSetup, XpApiError> {
  return useQuery<XpAzureSetup, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'azure-setup', accountId], enabled: accountId !== undefined,
    queryFn: () => xampulseSetupApi.azureSetup(accountId as number), refetchInterval: poll ? 30_000 : false,
  });
}
export function useInstanceCandidates(accountId: number | undefined): UseQueryResult<XpPage<XpInstanceCandidate>, XpApiError> {
  return useQuery<XpPage<XpInstanceCandidate>, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'candidates', accountId], enabled: accountId !== undefined, queryFn: () => xampulseSetupApi.instances(accountId as number, { size: 500 }),
  });
}
export function useBuckets(accountId: number | undefined, enabled: boolean): UseQueryResult<XpBucketCandidate[], XpApiError> {
  return useQuery<XpBucketCandidate[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'buckets', accountId], enabled: enabled && accountId !== undefined, queryFn: () => xampulseSetupApi.buckets(accountId as number),
  });
}
export function useSources(accountId: number | undefined, enabled: boolean): UseQueryResult<XpLogSource[], XpApiError> {
  return useQuery<XpLogSource[], XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'sources', accountId], enabled: enabled && accountId !== undefined, queryFn: () => xampulseSetupApi.sources(accountId as number),
  });
}
export function useAudit(accountId: number | undefined, enabled: boolean, page = 0): UseQueryResult<XpPage<XpAuditEntry>, XpApiError> {
  return useQuery<XpPage<XpAuditEntry>, XpApiError>({
    ...base, queryKey: ['xp', demoKey(), 'audit', accountId, page], enabled: enabled && accountId !== undefined, queryFn: () => xampulseSetupApi.audit(accountId as number, page),
  });
}
