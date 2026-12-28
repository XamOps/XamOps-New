import { xpGet, xpPost, xpRequest } from './xampulseApi';
import type {
  XpAuditEntry, XpBucketCandidate, XpChecklistCheck, XpDemoStatus, XpDisconnectRequest, XpDisconnectResponse,
  XpInstanceCandidate, XpLogSource, XpPage, XpSetupOverview, XpSetupPlanRequest, XpSetupPlanResponse,
  XpStackLink, XpStackStatus, XpVerifyResponse, XpCollectionUpdate, XpRegionPlanRequest,
  XpAddInstancesRequest, XpAddInstancesResponse, XpStackApplyResult, XpAzureSetup, XpTargetRestoreResult,
} from '../types/xampulse';

/** Setup, onboarding and storage endpoints (contract 2.9). Admin-only calls are enforced server-side. */
export const xampulseSetupApi = {
  overview: (accountId: number) => xpGet<XpSetupOverview>(`/accounts/${accountId}/setup`),
  /** Azure connections only: the subscription's VMs, the plan and the install commands. */
  azureSetup: (accountId: number) => xpGet<XpAzureSetup>(`/accounts/${accountId}/azure/setup`),
  /** Replaces the Azure plan with exactly these VMs (Azure vmIds). */
  azurePlan: (accountId: number, vmIds: string[]) =>
    xpRequest<XpAzureSetup>('PUT', `/accounts/${accountId}/azure/plan`, { body: { vmIds } }),
  instances: (accountId: number, q: { q?: string; state?: string; page?: number; size?: number } = {}) =>
    xpGet<XpPage<XpInstanceCandidate>>(`/accounts/${accountId}/instances`, q),
  buckets: (accountId: number) => xpGet<XpBucketCandidate[]>(`/accounts/${accountId}/buckets`),
  plan: (accountId: number, req: XpSetupPlanRequest) => xpPost<XpSetupPlanResponse>(`/accounts/${accountId}/setup-plan`, req),
  stackStatus: (accountId: number, region?: string) => xpGet<XpStackStatus[]>(`/accounts/${accountId}/stack-status`, { region }),
  verify: (accountId: number) => xpPost<XpVerifyResponse>(`/accounts/${accountId}/verify`, {}),
  addInstances: (accountId: number, req: XpAddInstancesRequest) =>
    xpPost<XpAddInstancesResponse>(`/accounts/${accountId}/instances/add`, req),
  /** Replaces one region's complete target rule. Add EC2 must use addInstances instead. */
  regionPlan: (accountId: number, region: string, req: XpRegionPlanRequest) =>
    xpPost<XpStackLink>(`/accounts/${accountId}/regions/${encodeURIComponent(region)}/plan`, req),
  /**
   * Discards a pending Manage replacement: the region's target becomes again what its AWS stack runs. Nothing changes
   * in AWS. `expectedTargetRevision` is the region's targetRevision, so a newer change is never overwritten.
   */
  restoreTarget: (accountId: number, region: string, expectedTargetRevision: string) =>
    xpPost<XpTargetRestoreResult>(`/accounts/${accountId}/regions/${encodeURIComponent(region)}/target/restore`, { expectedTargetRevision }),
  /**
   * XamOps applies the region's saved target to its AWS stack itself (one click), or says why it must be approved in
   * AWS. While AWS prepares the change the answer is PREPARING with a changeSet: call again with it.
   */
  applyStack: (accountId: number, region: string, changeSet?: string) =>
    xpRequest<XpStackApplyResult>('POST', `/accounts/${accountId}/regions/${encodeURIComponent(region)}/stack/apply`,
      { query: changeSet ? { changeSet } : undefined, body: {} }),
  setCollection: (accountId: number, instanceId: string, u: XpCollectionUpdate) =>
    xpRequest<XpInstanceCandidate>('PUT', `/accounts/${accountId}/instances/${encodeURIComponent(instanceId)}/collection`, { body: u }),
  disconnect: (accountId: number, req: XpDisconnectRequest) => xpPost<XpDisconnectResponse>(`/accounts/${accountId}/disconnect`, req),
  sources: (accountId: number) => xpGet<XpLogSource[]>(`/accounts/${accountId}/sources`),
  saveSources: (accountId: number, s: XpLogSource[]) => xpRequest<XpLogSource[]>('PUT', `/accounts/${accountId}/sources`, { body: s }),
  setAppTracing: (accountId: number, enabled: boolean) =>
    xpRequest<{ enabled: boolean }>('PUT', `/accounts/${accountId}/setup/app-tracing`, { body: { enabled } }),
  setTraceHeaders: (accountId: number, enabled: boolean) =>
    xpRequest<{ enabled: boolean }>('PUT', `/accounts/${accountId}/setup/trace-headers`, { body: { enabled } }),
  audit: (accountId: number, page = 0) => xpGet<XpPage<XpAuditEntry>>('/audit', { accountId, page }),
  seedDemo: (accountId: number) => xpPost<XpDemoStatus>(`/accounts/${accountId}/demo/seed`, {}),
  removeDemo: (accountId: number) => xpRequest<XpDemoStatus>('DELETE', `/accounts/${accountId}/demo`),
};

export const CHECKLIST_POLL_MS = 3000;

/** Checklist as SSE with a polling fallback (the plan: SSE first, 3 s polling when SSE fails). */
export function watchChecklist(
  accountId: number,
  onChecks: (checks: XpChecklistCheck[]) => void,
  onError: (message: string) => void,
  useSse: boolean,
): () => void {
  let closed = false;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let es: EventSource | undefined;
  const poll = async () => {
    if (closed) return;
    try {
      const r = await xampulseSetupApi.verify(accountId);
      if (!closed) onChecks(r.checks);
    } catch (e) {
      if (!closed) onError(e instanceof Error ? e.message : 'Verification failed.');
    }
    if (!closed) timer = setTimeout(poll, CHECKLIST_POLL_MS);
  };
  if (useSse && typeof EventSource !== 'undefined') {
    const byId = new Map<string, XpChecklistCheck>();
    es = new EventSource(`/api/xamops/xampulse/accounts/${accountId}/checklist/stream`, { withCredentials: true });
    let finished = false;
    const onCheck = (ev: MessageEvent<string>) => {
      try {
        const c = JSON.parse(ev.data) as XpChecklistCheck;
        byId.set(`${c.id}:${c.region ?? ''}`, c);
        onChecks(Array.from(byId.values()));
      } catch {
        /* ignore malformed frame */
      }
    };
    // The server sends NAMED events ("check" per changed check, "done" when connected); onmessage alone would never fire.
    es.addEventListener('check', onCheck as EventListener);
    es.onmessage = onCheck;
    es.addEventListener('done', () => {
      finished = true;
      es?.close();
      es = undefined;
    });
    es.onerror = () => {
      es?.close();
      es = undefined;
      if (!closed && !finished) void poll();
    };
  } else {
    void poll();
  }
  return () => {
    closed = true;
    if (timer) clearTimeout(timer);
    es?.close();
  };
}
