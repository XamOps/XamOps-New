/**
 * XamPulse typed API client. Uses the shared apiFetch (CSRF, tenant headers) and maps the XpErrorEnvelope to
 * XpApiError. Demo mode (explicit opt-in, see isXpDemo) answers from src/demo/xampulseDemo.ts and is never a
 * fallback for failed requests.
 */
import { apiFetch } from '../utils/apiClient';
import { demoRequest } from '../demo/xampulseDemo';
import { isDemoMode } from '../demo/demoConfig';
import { XpApiError } from './xampulseErrors';

export { XpApiError };
import type { XpChangeFeedItem,
  XpAccountRef, XpChange, XpConnections, XpContainerCosts, XpContainerDisk, XpContainerMemory, XpContainerProcesses, XpContainerRequests, XpDiskFleet, XpCloudWatchView, XpContainerSummary, XpEc2Facts, XpErrorEnvelope, XpEvent, XpForecast, XpHealthScore, XpHostDisk, XpHostDiskPerf, XpHostJvms, XpHostLimits, XpHostMemory, XpHostNetHealth, XpHostRow, XpHostSummary,
  XpInsight, XpLogContextResponse, XpLogFacetsRequest, XpLogFacetsResponse, XpLogHistogramRequest,
  XpLogHistogramResponse, XpLogNoise, XpScope, XpExplain, XpApmOverview, XpApmServiceDetail, XpApmOperationDetail, XpApmOperationKey, XpApmTraceRow, XpApmTrace, XpApmTraceQuery, XpApmPeerCalls, XpApmServiceCalls, XpApmTracedHost, XpLogPatternsRequest, XpLogPatternsResponse, XpLogSearchRequest, XpLogSearchResponse,
  XpMetricCatalogEntry, XpMetricQueryRequest, XpMetricQueryResponse, XpOverview, XpPage, XpProcessRow,
  XpContainerRow, XpStatus, XpTailTicket, XpTailTicketRequest, XpTrustPanel, XpUsage, XpArchiveSearchRequest,
  XpArchiveEstimate, XpSavedView, XpInvestigation, XpPeers, XpExposure, XpCostPerf,
  XpRunbookCatalog, XpRunbookStarted, XpRunbookResult, XpInfrastructure,
} from '../types/xampulse';

export const XP_BASE = '/api/xamops/xampulse';
const QUERY_TIMEOUT_MS = 20_000;

/**
 * Rule (Aditya, 2026-11-23): XamPulse shows real data to every user. Sample data is shown only in the demo
 * account's session (demo.xamops@xammer.in, the app-wide demo mode set at login in demo/demoConfig), so the demo
 * user sees the same kind of estate in XamPulse as in the rest of XamOps.
 * A production build never shows sample data to anyone else. VITE_XAMPULSE_DEMO / localStorage xp:demo=1 only work
 * on the local dev server, for automated screenshot tests; they are ignored in any built bundle.
 */
export function isXpDemo(): boolean {
  if (isDemoMode()) return true;
  let flag = false;
  let dev = false;
  try {
    const env = (import.meta as unknown as { env?: Record<string, string | boolean | undefined> }).env;
    flag = env?.VITE_XAMPULSE_DEMO === 'true';
    dev = env?.DEV === true;
  } catch {
    /* non-Vite runtime */
  }
  if (!dev) return false;
  if (flag) return true;
  try {
    return window.localStorage.getItem('xp:demo') === '1';
  } catch {
    return false;
  }
}

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

/** Pulls an XpErrorEnvelope out of a response body, tolerating non-JSON bodies. */
export function parseErrorBody(text: string, status: number): XpApiError {
  try {
    const parsed: unknown = JSON.parse(text);
    if (isRecord(parsed) && isRecord(parsed.error) && typeof parsed.error.code === 'string') {
      const e = parsed.error as unknown as XpErrorEnvelope['error'];
      return new XpApiError(e.code, e.message ?? 'Request failed', status, e.requestId ?? '', e.details);
    }
  } catch {
    /* fall through */
  }
  if (status === 403) return new XpApiError('XP_FORBIDDEN', 'You do not have access to this.', status);
  if (status === 404) return new XpApiError('XP_NOT_FOUND', 'Not found.', status);
  return new XpApiError('XP_UNKNOWN', `Request failed (HTTP ${status}).`, status);
}

export type XpQuery = Record<string, string | number | boolean | null | undefined | (string | number)[]>;

/** A host list as the APM reads take it: left out of the URL when empty (every host). */
const hostList = (hosts?: readonly string[]): string[] | undefined => (hosts && hosts.length ? [...hosts] : undefined);
/** One host also as the older one-host parameter, which a server from before the host list still reads (it merges both). */
const oneHost = (hosts?: readonly string[]): string | undefined => (hosts && hosts.length === 1 ? hosts[0] : undefined);

export function toQueryString(q?: XpQuery): string {
  if (!q) return '';
  const p = new URLSearchParams();
  Object.keys(q).forEach((k) => {
    const v = q[k];
    if (v === undefined || v === null || v === '') return;
    p.set(k, Array.isArray(v) ? v.join(',') : String(v));
  });
  const s = p.toString();
  return s ? `?${s}` : '';
}

export async function xpRequest<T>(method: 'GET' | 'POST' | 'PUT' | 'DELETE', path: string, opts: { query?: XpQuery; body?: unknown; signal?: AbortSignal } = {}): Promise<T> {
  if (isXpDemo()) return demoRequest<T>(method, path, opts.query, opts.body);
  const url = `${XP_BASE}${path}${toQueryString(opts.query)}`;
  const init: RequestInit & { timeoutMs?: number } = { method, signal: opts.signal, timeoutMs: QUERY_TIMEOUT_MS };
  if (opts.body !== undefined) init.body = JSON.stringify(opts.body);
  let res: Response;
  try {
    res = await apiFetch(url, init);
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') throw e;
    throw new XpApiError('XP_STORE_UNAVAILABLE', 'Could not reach XamPulse. Check your connection and retry.', 0);
  }
  const text = await res.text();
  if (!res.ok) throw parseErrorBody(text, res.status);
  if (text.trim() === '') return {} as T;
  try {
    return JSON.parse(text) as T;
  } catch {
    throw new XpApiError('XP_UNKNOWN', 'XamPulse returned an unreadable response.', res.status);
  }
}

// ---- reads ----
export const xpGet = <T>(path: string, query?: XpQuery, signal?: AbortSignal): Promise<T> => xpRequest<T>('GET', path, { query, signal });
export const xpPost = <T>(path: string, body: unknown, signal?: AbortSignal): Promise<T> => xpRequest<T>('POST', path, { body, signal });

export const xampulseApi = {
  status: () => xpGet<XpStatus>('/status'),
  accounts: () => xpGet<XpAccountRef[]>('/accounts'),
  overview: (accountIds: number[], from: string, to: string) => xpGet<XpOverview>('/overview', { accountIds, from, to }),
  hosts: (q: { accountIds: number[]; q?: string; state?: string; page?: number; size?: number; sort?: string }) => xpGet<XpPage<XpHostRow>>('/hosts', q),
  /** Every resource in the accounts with its visibility, coverage per category and evidence-backed relationships. */
  infrastructure: (accountIds: number[]) => xpGet<XpInfrastructure>('/infrastructure', { accountIds }),
  hostSummary: (accountId: number, instanceId: string, from: string, to: string, compareOffsetSec?: number) =>
    xpGet<XpHostSummary>(`/hosts/${encodeURIComponent(instanceId)}/summary`, { accountId, from, to, ...(compareOffsetSec ? { compareOffsetSec } : {}) }),
  // Throttle Radar: limits hit in the range, from agent data and CloudWatch data already fetched. No billed call.
  hostLimits: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpHostLimits>(`/hosts/${encodeURIComponent(instanceId)}/limits`, { accountId, from, to }),
  /** The host's Java processes: heap, garbage collection and threads per JVM, read by the agent from each JVM's counters. */
  hostJvms: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpHostJvms>(`/hosts/${encodeURIComponent(instanceId)}/jvm`, { accountId, from, to }),
  /** Where the host's memory goes: the RAM split, and the containers and programs holding it in RAM and in swap. */
  hostMemory: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpHostMemory>(`/hosts/${encodeURIComponent(instanceId)}/memory-breakdown`, { accountId, from, to }),
  /** What fills the host's disks: the biggest folders and files per filesystem, and Docker's own disk use. */
  hostDisk: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpHostDisk>(`/hosts/${encodeURIComponent(instanceId)}/disk-usage`, { accountId, from, to }),
  /** How fast each whole disk answered (time per read and write), operations per second, how busy and how deep its queue. */
  hostDiskPerf: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpHostDiskPerf>(`/hosts/${encodeURIComponent(instanceId)}/disk-performance`, { accountId, from, to }),
  /** TCP retransmissions, listen-queue drops, interface errors and drops, and the connection-tracking table. */
  hostNetHealth: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpHostNetHealth>(`/hosts/${encodeURIComponent(instanceId)}/network-health`, { accountId, from, to }),
  /** What the host talks to and what calls it: connections agents saw in the last 72 hours. */
  hostConnections: (accountId: number, instanceId: string) =>
    xpGet<XpConnections>(`/hosts/${encodeURIComponent(instanceId)}/connections`, { accountId }),
  containerConnections: (accountId: number, instanceId: string, name: string) =>
    xpGet<XpConnections>(`/containers/${encodeURIComponent(instanceId)}/${encodeURIComponent(name)}/connections`, { accountId }),
  /** The processes running in the container at the end of the range. */
  containerProcesses: (accountId: number, instanceId: string, name: string, from: string, to: string) =>
    xpGet<XpContainerProcesses>(`/containers/${encodeURIComponent(instanceId)}/${encodeURIComponent(name)}/processes`, { accountId, from, to }),
  /** Where the container's memory goes: its processes' own memory, the rest of its usage, file cache, swap, Java heap. */
  containerMemory: (accountId: number, instanceId: string, name: string, from: string, to: string) =>
    xpGet<XpContainerMemory>(`/containers/${encodeURIComponent(instanceId)}/${encodeURIComponent(name)}/memory`, { accountId, from, to }),
  /** What the container keeps on the host's disk: its writable layer and its log folder, and how they grew. */
  containerDisk: (accountId: number, instanceId: string, name: string, from: string, to: string) =>
    xpGet<XpContainerDisk>(`/containers/${encodeURIComponent(instanceId)}/${encodeURIComponent(name)}/disk`, { accountId, from, to }),
  /** The requests and jobs that started in the container: rate, errors and latency, by service and operation. */
  containerRequests: (accountId: number, instanceId: string, name: string, from: string, to: string) =>
    xpGet<XpContainerRequests>(`/containers/${encodeURIComponent(instanceId)}/${encodeURIComponent(name)}/requests`, { accountId, from, to }),
  containerSummary: (accountId: number, instanceId: string, name: string, from: string, to: string) =>
    xpGet<XpContainerSummary>(`/containers/${encodeURIComponent(instanceId)}/${encodeURIComponent(name)}/summary`, { accountId, from, to }),
  /** Disk space across every host of the accounts: sizes, used and unused, hosts per status, fullest and least used. */
  hostsDiskSpace: (accountIds: number[]) => xpGet<XpDiskFleet>('/hosts/disk-space', { accountIds }),
  hostChanges: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpChange[]>(`/hosts/${encodeURIComponent(instanceId)}/changes`, { accountId, from, to }),
  // Investigate: every usual explanation checked against measurements (no billed call).
  investigate: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpInvestigation>(`/hosts/${encodeURIComponent(instanceId)}/investigate`, { accountId, from, to }),
  explain: (accountId: number, instanceId: string, from: string, to: string, signal: 'CPU' | 'MEMORY', at?: string) =>
    xpGet<XpExplain>(`/hosts/${encodeURIComponent(instanceId)}/explain`, { accountId, from, to, signal, at }),
  // APM: services and the map, one service's page, trace lists and whole traces.
  // Each APM read below takes the hosts the page is narrowed to (none: every host).
  apmServices: (accountIds: number[], from: string, to: string, instanceIds?: readonly string[]) =>
    xpGet<XpApmOverview>('/apm/services', { accountIds, from, to, instanceIds: hostList(instanceIds) }),
  /** The hosts that sent spans in the range, busiest first: what the APM page can be narrowed to. */
  apmHosts: (accountIds: number[], from: string, to: string) => xpGet<XpApmTracedHost[]>('/apm/hosts', { accountIds, from, to }),
  apmService: (accountId: number, service: string, from: string, to: string, instanceIds?: readonly string[]) =>
    xpGet<XpApmServiceDetail>(`/apm/services/${encodeURIComponent(service)}`, { accountId, from, to, instanceId: oneHost(instanceIds), instanceIds: hostList(instanceIds) }),
  /** What changed where a service runs (deploys, restarts, reboots, agent updates): the markers on its charts. */
  apmServiceChanges: (accountId: number, service: string, from: string, to: string, instanceIds?: readonly string[]) =>
    xpGet<XpChange[]>(`/apm/services/${encodeURIComponent(service)}/changes`, { accountId, from, to, instanceId: oneHost(instanceIds), instanceIds: hostList(instanceIds) }),
  apmOperation: (accountId: number, service: string, op: XpApmOperationKey, from: string, to: string, instanceIds?: readonly string[]) =>
    // A call out's empty destination is left out of the URL; the server reads a missing one as the empty one.
    xpGet<XpApmOperationDetail>(`/apm/services/${encodeURIComponent(service)}/operation`, { accountId, from, to, kind: op.kind, name: op.name, held: op.held,
      dbSystem: op.dbSystem, peer: op.peer, instanceId: oneHost(instanceIds), instanceIds: hostList(instanceIds) }),
  apmTraces: (accountId: number, from: string, to: string, q: XpApmTraceQuery) => {
    const { instanceIds, ...rest } = q;
    return xpGet<XpApmTraceRow[]>('/apm/traces', { accountId, from, to, ...rest, instanceId: oneHost(instanceIds), instanceIds: hostList(instanceIds) });
  },
  apmTrace: (accountId: number, traceId: string, at?: string) => xpGet<XpApmTrace>(`/apm/traces/${encodeURIComponent(traceId)}`, { accountId, at }),
  /** What was asked of one AWS service (as the map groups AWS APIs), endpoint by endpoint, by one caller or all. */
  apmAwsCalls: (accountId: number, from: string, to: string, service: string, caller?: string, instanceIds?: readonly string[]) =>
    xpGet<XpApmPeerCalls>('/apm/aws-calls', { accountId, from, to, service, caller, instanceIds: hostList(instanceIds) }),
  /** What callers asked of one or more remote addresses (an outside node on the service map). */
  apmPeerCalls: (accountId: number, from: string, to: string, peers: string[], caller?: string, instanceIds?: readonly string[]) =>
    xpGet<XpApmPeerCalls>('/apm/peer-calls', { accountId, from, to, peer: peers, caller, instanceIds: hostList(instanceIds) }),
  /** Endpoints and operations observed specifically between two traced service cards. */
  apmServiceCalls: (accountId: number, caller: string, callee: string, from: string, to: string, instanceIds?: readonly string[]) =>
    xpGet<XpApmServiceCalls>('/apm/service-calls', { accountId, caller, callee, from, to, instanceIds: hostList(instanceIds) }),
  // Exposure: listening sockets against security groups (EC2 API, not billed). Cost: list price against use.
  hostExposure: (accountId: number, instanceId: string) =>
    xpGet<XpExposure>(`/hosts/${encodeURIComponent(instanceId)}/exposure`, { accountId }),
  hostCost: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpCostPerf>(`/hosts/${encodeURIComponent(instanceId)}/cost`, { accountId, from, to }),
  /** The instance's price split over its containers by their average CPU and memory in the range. */
  hostContainerCosts: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpContainerCosts>(`/hosts/${encodeURIComponent(instanceId)}/container-costs`, { accountId, from, to }),
  runbooks: () => xpGet<XpRunbookCatalog>('/runbooks'),
  runRunbook: (accountId: number, instanceId: string, runbookId: string) =>
    xpRequest<XpRunbookStarted>('POST', `/hosts/${encodeURIComponent(instanceId)}/runbooks/${encodeURIComponent(runbookId)}`, { query: { accountId } }),
  runbookResult: (accountId: number, instanceId: string, commandId: string) =>
    xpGet<XpRunbookResult>(`/hosts/${encodeURIComponent(instanceId)}/runbooks/commands/${encodeURIComponent(commandId)}`, { accountId }),
  hostPeers: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpPeers>(`/hosts/${encodeURIComponent(instanceId)}/peers`, { accountId, from, to }),
  hostAws: (accountId: number, instanceId: string) =>
    xpGet<XpEc2Facts>(`/hosts/${encodeURIComponent(instanceId)}/aws`, { accountId }),
  // Free: earlier CloudWatch fetches kept by XamOps. Never calls CloudWatch.
  hostCloudWatch: (accountId: number, instanceId: string, from: string, to: string) =>
    xpGet<XpCloudWatchView>(`/hosts/${encodeURIComponent(instanceId)}/cloudwatch`, { accountId, from, to }),
  // Billed to the customer's AWS account (GetMetricData); only on an explicit Refresh.
  refreshHostCloudWatch: (accountId: number, instanceId: string, from: string, to: string) =>
    xpRequest<XpCloudWatchView>('POST', `/hosts/${encodeURIComponent(instanceId)}/cloudwatch/refresh`, { query: { accountId, from, to } }),
  // Process samples are available when the host uses collection level T2; a 404 means no process data for this server/range.
  hostProcesses: (accountId: number, instanceId: string, at?: string) =>
    xpGet<XpProcessRow[]>(`/hosts/${encodeURIComponent(instanceId)}/processes`, { accountId, at }).catch((e: unknown) => {
      if (e instanceof XpApiError && e.status === 404) return [] as XpProcessRow[];
      throw e;
    }),
  containers: (q: { accountIds: number[]; q?: string; page?: number; size?: number; sort?: string }) => xpGet<XpPage<XpContainerRow>>('/containers', q),
  logSearch: (req: XpLogSearchRequest, signal?: AbortSignal) => xpPost<XpLogSearchResponse>('/logs/search', req, signal),
  logHistogram: (req: XpLogHistogramRequest, signal?: AbortSignal) => xpPost<XpLogHistogramResponse>('/logs/histogram', req, signal),
  logFacets: (req: XpLogFacetsRequest, signal?: AbortSignal) => xpPost<XpLogFacetsResponse>('/logs/facets', req, signal),
  logPatterns: (req: XpLogPatternsRequest, signal?: AbortSignal) => xpPost<XpLogPatternsResponse>('/logs/patterns', req, signal),
  logNoise: (req: { scope: XpScope; query: string }, signal?: AbortSignal) => xpPost<XpLogNoise>('/logs/noise', req, signal),
  logContext: (accountId: number, id: string, before = 20, after = 20) =>
    xpGet<XpLogContextResponse>('/logs/context', { accountId, id, before, after, sameSource: true }),
  tailTicket: (req: XpTailTicketRequest) => xpPost<XpTailTicket>('/logs/tail/tickets', req),
  archiveEstimate: (req: XpArchiveSearchRequest) => xpPost<XpArchiveEstimate>('/archive-searches', req).catch((e: unknown) => {
    // The estimate endpoint is not routed on the server yet; say so plainly instead of a bare "Not found".
    if (e instanceof XpApiError && e.status === 404) throw new XpApiError('XP_NOT_FOUND', 'Archive cost estimates are not available on this server yet.', 404, e.requestId);
    throw e;
  }),
  metricQuery: (req: XpMetricQueryRequest, signal?: AbortSignal) => xpPost<XpMetricQueryResponse>('/metrics/query', req, signal),
  metricCatalog: (accountId: number, q?: string) => xpGet<XpMetricCatalogEntry[]>('/metrics/catalog', { accountId, q }),
  events: (accountIds: number[], from: string, to: string, types?: string[]) => xpGet<XpEvent[]>('/events', { accountIds, from, to, types }),
  changeFeed: (accountIds: number[], from: string, to: string) => xpGet<XpChangeFeedItem[]>('/changes/feed', { accountIds, from, to }),
  usage: (accountId: number, range = '7d') => xpGet<XpUsage>('/usage', { accountId, range }),
  insights: (accountIds: number[], from: string, to: string) => xpGet<XpInsight[]>('/insights/feed', { accountIds, from, to }),
  forecasts: (accountId: number) => xpGet<XpForecast[]>('/insights/forecasts', { accountId }),
  healthScore: (accountId: number) => xpGet<XpHealthScore>('/health-score', { accountId }),
  trust: (accountId: number) => xpGet<XpTrustPanel>('/trust', { accountId }),
  views: (accountId: number) => xpGet<XpSavedView[]>('/views', { accountId }),
  saveView: (accountId: number, v: XpSavedView) => xpRequest<XpSavedView>('POST', '/views', { query: { accountId }, body: v }),
};
