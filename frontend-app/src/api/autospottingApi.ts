/**
 * The only module that calls AutoSpotting endpoints (design-ux-ops.md §2.3, plan-phase-13 task 13.1).
 *
 * Calls the v2 API, plus the Phase A disable for legacy groups while a cloud's `v2MutationsEnabled`
 * is false. Every non-GET sends `Idempotency-Key` (kept per user action and reused on retry),
 * `Content-Type: application/json` and `X-XamOps-Intent: autospotting` (AC-SEC-01). Errors arrive as
 * RFC 9457 problem+json and are mapped to {@link AutoSpottingApiError}.
 */
import { apiFetch } from '../utils/apiClient';

const V2 = '/api/autospotting/v2';

// ---------------------------------------------------------------------------
// Types (mirror the v2 DTOs in xamops-service dto.autospotting.v2)
// ---------------------------------------------------------------------------

export interface ProviderConfig {
  enabled: boolean;
  conversionsEnabled: boolean;
  allowlistOnly: boolean;
  v2MutationsEnabled: boolean;
  beta: boolean;
}

export interface AutoSpottingConfig {
  shellEnabled: boolean;
  dryRun: boolean;
  providers: Record<string, ProviderConfig>;
  engagedSwitches: string[];
}

export interface CheckDto {
  id: string;
  code: string;
  text: string;
  errorKind?: string | null;
}

export interface GroupRow {
  id: string | null;
  provider: string;
  groupKey: string;
  location: string;
  name: string;
  state: string;
  managed: boolean;
  externalSpot: boolean;
  desired: number | null;
  min: number | null;
  max: number | null;
  instanceType: string | null;
  enableAllowed: boolean;
  enableBlockedBy: string | null;
  blockers: CheckDto[];
  warnings: CheckDto[];
  deferred: CheckDto[];
  monthlySavings: number | null;
  savingsUnknown: boolean;
  savingsLabel: string | null;
  /** The group's state as the spine row says it, the same object the detail and Analytics carry. */
  stateView?: GroupStateView | null;
  /** True for a group XamOps managed whose cloud group no longer exists (listed under "Removed from AWS"). */
  removedFromAws?: boolean;
}
/** One description of a group's state, shared by the list, the detail and Analytics. */
export interface GroupStateView {
  state: string | null;
  configMode: string | null;
  /** On the fallback configuration (FALLBACK, DEGRADED) or paused from it. */
  inFallback: boolean;
  pausedFromState: string | null;
  pauseReason: string | null;
  lastOperationId: string | null;
}
export interface FailedLocation {
  location: string;
  code: string;
}

export interface GroupList {
  items: GroupRow[];
  partial: boolean;
  failedLocations: FailedLocation[];
  asOf: string | null;
  blockedCounts?: Record<string, number>;
  kpis?: {
    groups: number;
    eligible: number;
    blocked: number;
    potentialMonthlySavings: number | null;
    savingsUnknownGroups: number;
  };
}

export interface Operation {
  operationId: string;
  groupId: string | null;
  kind: string;
  status: string;
  phase: string;
  step: number;
  waitReason: string | null;
  /** The op's progress JSON, as text. */
  progress: string | null;
  errorCode: string | null;
  errorMessage: string | null;
  dryRun: boolean;
  deadlineAt: string | null;
  finishedAt: string | null;
}

export interface GroupDetail {
  group: GroupRow;
  configMode: string | null;
  driftStatus: string | null;
  lastErrorCode: string | null;
  transitions: Array<{
    fromState: string | null;
    toState: string;
    reasonCode: string | null;
    actorType: string | null;
    operationId: string | null;
    occurredAt: string;
  }>;
  currentOperation: Operation | null;
  /** GCP: preemptions recorded in the last 7 days; null when nothing is tracked for the group yet. */
  preemptions7d?: number | null;
  /** AWS: the group's live configuration (launchTemplate, instancesDistribution, overrides, capacityRebalance); null when unknown. */
  currentConfig?: Record<string, unknown> | null;
}

export interface Plan {
  planId: string;
  groupId: string | null;
  kind: string;
  status: string;
  version: number;
  liveFingerprint: string | null;
  /** The plan body document, as JSON text. Use {@link parsePlanBody}. */
  body: string | null;
  requiresFullSpotOptin: boolean;
  /** JSON array text of the warning ids that need acknowledgment. */
  warningIds: string | null;
  dryRun: boolean;
  expiresAt: string | null;
  createdAt: string | null;
  batchId: string | null;
}

export interface PlanRequest {
  kind: string;
  groupId?: string | null;
  groupRef?: string | null;
  profileId?: string | null;
  /** GCP only: the edited rolling-update fields of a MIG_POLICY_UPDATE or policy-only CONFIG_APPLY plan. */
  policyEdit?: Record<string, unknown> | null;
  /** AWS only: the customer's choices for this plan. Leaving a field out keeps the group's last confirmed choice. */
  options?: PlanOptions | null;
  /** AWS only: the settings of the `custom` profile. Sent exactly when `profileId` is `custom`. */
  custom?: CustomSettings | null;
}
/** The Custom profile's settings (AWS): On-Demand base, On-Demand percentage above it, and the instance types to use. */
export interface CustomSettings {
  onDemandBase: number;
  onDemandPercentageAboveBase: number;
  /** null keeps the type selector's own list. */
  instanceTypes: string[] | null;
}

/** AWS plan options (design-aws.md AD-09). */
export interface PlanOptions {
  /** Let a burstable group (t2, t3, t3a) gain other burstable instance types. Off unless the customer turns it on. */
  allowBurstable?: boolean;
  /**
   * The instance types to use, for any profile. Left out: the group's remembered choice or the type selector's list.
   * An empty list goes back to the selector's list and forgets the remembered choice.
   */
  instanceTypes?: string[];
}

/** One instance type the plan can use, with its facts and prices (null: not priced or not known). */
export interface TypeChoice {
  type: string;
  vcpu: number | null;
  memoryMib: number | null;
  architecture: string | null;
  burstable: boolean | null;
  spotPerHour: number | null;
  onDemandPerHour: number | null;
  /** In the plan's target list. */
  selected: boolean;
  /** In the group's live list. */
  current: boolean;
  /** The group's own type: it stays the On-Demand type and cannot be removed. */
  original: boolean;
}

/** What the plan says about the options: the value used, whether they apply, and what they would add. */
export interface PlanOptionsDoc {
  allowBurstable?: boolean;
  burstableApplicable?: boolean;
  burstableAlternatives?: string[];
  burstableAdded?: string[];
  /** The instance types a custom plan can choose from. */
  selectableTypes?: string[];
  /** The group's current type: it stays the On-Demand type and cannot be unchecked. */
  originalType?: string | null;
  /** Every type the plan can use, with facts and prices, for the type picker. */
  typeChoices?: TypeChoice[];
  /** AWS chooses this group's types from attribute requirements (InstanceRequirements): the list is read-only. */
  typesAttributeBased?: boolean;
}

export interface ConfirmRequest {
  planVersion: number;
  acknowledgedWarningIds: string[];
  fullSpotOptIn: boolean;
  reason?: string;
}

export interface PriceSource {
  source?: string;
  version?: string;
  asOf?: string;
  [key: string]: unknown;
}

export interface PlanEstimate {
  profile: string;
  monthlySavings: number | null;
  priceSources: PriceSource[] | null;
  label: string;
}

export interface PlanBodyDoc {
  current: Record<string, unknown> | null;
  target: Record<string, unknown> | null;
  diff: Array<{ field: string; from: string | null; to: string | null }>;
  onDemandFloor: Record<string, unknown> | null;
  feeBasis: { contractId?: string | null; reason?: string; sharePct?: number; monthlyCap?: number | null } | null;
  revertPath: { program?: string; method?: string; exact?: boolean } | null;
  rollout: {
    method?: string;
    instancesToReplace?: number | null;
    surge?: number;
    durationRange?: string;
    headroom?: string;
    quota?: unknown;
  } | null;
  estimates: PlanEstimate[];
  /** The blockers and warnings the plan itself found (the group list may not have carried them). */
  eligibility: {
    blockers: Array<{ code: string; text: string }>;
    warnings: Array<{ id: string; code: string; text: string }>;
  };
  options: PlanOptionsDoc | null;
}

// ---------------------------------------------------------------------------
// Errors
// ---------------------------------------------------------------------------

export interface FieldError {
  field: string;
  message: string;
}

export class AutoSpottingApiError extends Error {
  readonly status: number;
  readonly code: string;
  /** The engaged switch scope named by the error's `switch` field, if any. */
  readonly switch: string | null;
  readonly retryable: boolean;
  readonly detail: string;
  readonly fieldErrors: FieldError[];
  readonly requestId: string | null;
  /** The raw problem body, for the few errors that carry lists (AS_ONLY_GROUPS_MANAGED). */
  readonly body: Record<string, unknown> | null;

  constructor(init: {
    status: number;
    code: string;
    detail: string;
    switch?: string | null;
    retryable?: boolean;
    fieldErrors?: FieldError[];
    requestId?: string | null;
    body?: Record<string, unknown> | null;
  }) {
    super(init.detail || init.code);
    this.body = init.body ?? null;
    this.name = 'AutoSpottingApiError';
    this.status = init.status;
    this.code = init.code;
    this.detail = init.detail;
    this.switch = init.switch ?? null;
    this.retryable = init.retryable ?? false;
    this.fieldErrors = init.fieldErrors ?? [];
    this.requestId = init.requestId ?? null;
  }
}

/** The request never produced an HTTP response (network error or the client timeout). */
export const NETWORK_UNREACHABLE = 'NETWORK_UNREACHABLE';

/** Map a problem+json response body to the error the UI works with. */
export function mapProblem(status: number, body: unknown): AutoSpottingApiError {
  const p = (body && typeof body === 'object' ? body : {}) as Record<string, unknown>;
  const fieldErrors = Array.isArray(p.fieldErrors)
    ? (p.fieldErrors as Array<Record<string, unknown>>).map(f => ({
        field: String(f.field ?? ''),
        message: String(f.message ?? ''),
      }))
    : [];
  return new AutoSpottingApiError({
    status,
    code: typeof p.code === 'string' && p.code ? p.code : `HTTP_${status}`,
    detail: typeof p.detail === 'string' ? p.detail : '',
    switch: typeof p.switch === 'string' ? p.switch : null,
    retryable: p.retryable === true,
    fieldErrors,
    requestId: typeof p.requestId === 'string' ? p.requestId : null,
    body: p.code === 'AS_ONLY_GROUPS_MANAGED' ? p : null,
  });
}

// ---------------------------------------------------------------------------
// Transport
// ---------------------------------------------------------------------------

/** A fresh idempotency key. One per user action; reuse it for every retry of that action. */
export function newIdempotencyKey(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
    const r = Math.floor(Math.random() * 16);
    return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
  });
}

interface RequestOptions {
  body?: unknown;
  /** A pre-serialized JSON body, for payloads whose decimals must not pass through a JS number. */
  rawBody?: string;
  idempotencyKey?: string;
  noCache?: boolean;
  timeoutMs?: number;
}

async function request<T>(method: string, path: string, opts: RequestOptions = {}): Promise<T> {
  const headers: Record<string, string> = {};
  if (method !== 'GET') {
    headers['Idempotency-Key'] = opts.idempotencyKey ?? newIdempotencyKey();
    headers['Content-Type'] = 'application/json';
    headers['X-XamOps-Intent'] = 'autospotting';
  }
  if (opts.noCache) headers['Cache-Control'] = 'no-cache';
  const res = await apiFetch(path, {
    method,
    headers,
    body: opts.rawBody !== undefined ? opts.rawBody : opts.body === undefined ? undefined : JSON.stringify(opts.body),
    timeoutMs: opts.timeoutMs,
  });
  if (!res.ok) {
    let body: unknown = null;
    try {
      body = await res.json();
    } catch {
      body = null;
    }
    throw mapProblem(res.status, body);
  }
  if (res.status === 204) return undefined as T;
  return (await res.json()) as T;
}

const CLIENT_TIMEOUT_MS = 10_000;
const MAX_TRIES = 3;
/**
 * Creating a plan reads the customer's AWS account and prices candidate types, so it can take well over 10 s on a
 * cold backend. It gets its own client timeout. The UAT nginx `proxy_read_timeout` found in the repo
 * (xamops-service/.../seed/bash/nginx-reverse-proxy.sh) is 60 s, so this stays just under it.
 */
export const PLAN_CLIENT_TIMEOUT_MS = 45_000;
/** The server tells a replay that the first request with this key is still planning (retryable 409). */
export const PLAN_IN_PROGRESS_CODES = ['AS_PLAN_IN_PROGRESS', 'AS_PLAN_CONFLICT'];
const PLAN_MAX_TRIES = 4;
const PLAN_RETRY_DELAY_MS = 2_000;
export const PLAN_STILL_RUNNING = 'PLAN_STILL_RUNNING';
export interface RetryOptions {
  retryDelayMs?: number;
}
interface SendPolicy {
  timeoutMs: number;
  maxTries: number;
  defaultDelayMs: number;
  /** Retryable server codes that mean "ask again with the same key" (the first request is still running). */
  replayCodes?: string[];
  exhausted: () => AutoSpottingApiError;
}
const NETWORK_POLICY: SendPolicy = {
  timeoutMs: CLIENT_TIMEOUT_MS,
  maxTries: MAX_TRIES,
  defaultDelayMs: 500,
  exhausted: () =>
    new AutoSpottingApiError({
      status: 0,
      code: NETWORK_UNREACHABLE,
      detail: 'Could not reach XamOps. Your request may have been received.',
      retryable: true,
    }),
};
const PLAN_POLICY: SendPolicy = {
  timeoutMs: PLAN_CLIENT_TIMEOUT_MS,
  maxTries: PLAN_MAX_TRIES,
  defaultDelayMs: PLAN_RETRY_DELAY_MS,
  replayCodes: PLAN_IN_PROGRESS_CODES,
  exhausted: () =>
    new AutoSpottingApiError({
      status: 0,
      code: PLAN_STILL_RUNNING,
      detail: 'The plan is taking longer than expected and is still being prepared. Wait a moment and try again.',
      retryable: true,
    }),
};
/**
 * A non-GET that survives a lost response: on a network error or the client timeout the same request is
 * replayed with the same `Idempotency-Key`, so the backend returns the existing result if the first attempt
 * landed (core §3.7). The key is never changed, so a replay can never start a second plan. After the last
 * try it throws the policy's retryable error.
 */
async function sendWithRetry<T>(
  method: string,
  path: string,
  body: unknown,
  idempotencyKey: string,
  retry: RetryOptions = {},
  policy: SendPolicy = NETWORK_POLICY,
): Promise<T> {
  const delay = retry.retryDelayMs ?? policy.defaultDelayMs;
  for (let attempt = 1; ; attempt++) {
    try {
      return await request<T>(method, path, { body, idempotencyKey, timeoutMs: policy.timeoutMs });
    } catch (e) {
      if (e instanceof AutoSpottingApiError && !(policy.replayCodes?.includes(e.code) && e.retryable)) throw e;
      if (attempt >= policy.maxTries) throw policy.exhausted();
      if (delay > 0) await new Promise(r => setTimeout(r, delay * attempt));
    }
  }
}
// ---------------------------------------------------------------------------
// Endpoints
// ---------------------------------------------------------------------------

export const getConfig = (): Promise<AutoSpottingConfig> => request('GET', `${V2}/config`);

export const listGroups = (accountId: number, opts: { noCache?: boolean } = {}): Promise<GroupList> =>
  request('GET', `${V2}/accounts/${accountId}/groups`, { noCache: opts.noCache });

export const getGroup = (accountId: number, groupId: string): Promise<GroupDetail> =>
  request('GET', `${V2}/accounts/${accountId}/groups/${encodeURIComponent(groupId)}`);

/** One instance of a group, live from AWS. `lifecycle` is SPOT, ON_DEMAND or UNKNOWN (EC2 did not return it). */
export interface GroupInstance {
  instanceId: string;
  instanceType: string | null;
  lifecycle: 'SPOT' | 'ON_DEMAND' | 'UNKNOWN';
  availabilityZone: string | null;
  lifecycleState: string | null;
  healthStatus: string | null;
  launchTime: string | null;
  protectedFromScaleIn: boolean | null;
}
export interface GroupInstances {
  groupKey: string;
  asOf: string;
  summary: { total: number; onDemand: number; spot: number; unknown: number };
  items: GroupInstance[];
}
/** The instances of a group by its key (works for groups with no row yet). AWS only. */
export const getGroupInstances = (
  accountId: number,
  groupKey: string,
  opts: { noCache?: boolean } = {},
): Promise<GroupInstances> =>
  request('GET', `${V2}/accounts/${accountId}/groups/instances?groupKey=${encodeURIComponent(groupKey)}`, {
    noCache: opts.noCache,
  });
export const createPlan = (
  accountId: number,
  req: PlanRequest,
  idempotencyKey: string,
  retry?: RetryOptions,
): Promise<Plan> =>
  sendWithRetry('POST', `${V2}/accounts/${accountId}/plans`, req, idempotencyKey, retry, PLAN_POLICY);

export const getPlan = (accountId: number, planId: string): Promise<Plan> =>
  request('GET', `${V2}/accounts/${accountId}/plans/${planId}`);

export const confirmPlan = (
  accountId: number,
  planId: string,
  req: ConfirmRequest,
  idempotencyKey: string,
  opts: RetryOptions & { dryRun?: boolean } = {},
): Promise<{ operationId: string; status: string }> =>
  sendWithRetry(
    'POST',
    `${V2}/accounts/${accountId}/plans/${planId}/confirm${opts.dryRun ? '?dryRun=true' : ''}`,
    req,
    idempotencyKey,
    opts,
  );

export const getOperation = (accountId: number, operationId: string): Promise<Operation> =>
  request('GET', `${V2}/accounts/${accountId}/operations/${operationId}`);

/**
 * The Phase A disable for a legacy group (a non-v2 call). Used only while the cloud's
 * `v2MutationsEnabled` is false. `providerAccountId` is the 12-digit AWS account id the legacy
 * endpoint takes, not the numeric XamOps account id.
 */
export const disableLegacyGroup = (
  providerAccountId: string,
  region: string,
  asgName: string,
  idempotencyKey: string = newIdempotencyKey(),
): Promise<unknown> =>
  request(
    'POST',
    `/api/autospotting/asgs/${encodeURIComponent(providerAccountId)}/disable?region=${encodeURIComponent(
      region,
    )}&asgName=${encodeURIComponent(asgName)}`,
    { idempotencyKey },
  );

// ---------------------------------------------------------------------------
// Phase 14: Commitments, Analytics, Activity, potential
// ---------------------------------------------------------------------------
/** The legacy RI/SP coverage body, as the backend returns it (snake_case). */
export interface RispCoverageBody {
  collected_at?: string | null;
  /** True or false when known; null/absent when it could not be read. */
  has_commitments?: boolean | null;
  has_ri?: boolean | null;
  has_sp?: boolean | null;
  /** How much of the purchased RI hours / the Savings Plans commitment was used; null when none or unknown. */
  ri_utilization_percent?: number | null;
  sp_utilization_percent?: number | null;
  /** A plain sentence when Cost Explorer could not be read; the percentages are then null. */
  coverage_error?: string | null;
  /** RI coverage (the legacy name says utilization); null when there are no RIs or it is unknown. */
  total_ri_utilization_percent?: number | null;
  /** SP coverage; null when there are no Savings Plans or it is unknown. */
  total_sp_utilization_percent?: number | null;
  ri_coverages?: Array<{ instance_type?: string; region?: string; availability_zone?: string; coverage_percent?: number }>;
  sp_coverages?: Array<{ plan_type?: string; coverage_percent?: number }>;
}
export interface CommitmentSettings {
  respectRiSpCommitments: boolean;
  riSpUtilizationThreshold: number;
}
export interface AnalyticsFigures {
  spotLaunches: number | null;
  launchFailures: number | null;
  failuresByCause: Record<string, number>;
  interruptions: number | null;
  rebalanceRecommendations: number | null;
  successRate: number | null;
  launchFailuresCapacity?: number | null;
  launchFailuresSetup?: number | null;
  launchFailuresUnknown?: number | null;
  setupSuccessRate?: number | null;
}
export interface GroupAnalytics {
  groupId: string;
  groupKey: string;
  name: string;
  location: string | null;
  figures: AnalyticsFigures;
  byType: Array<{ instanceType: string; figures: AnalyticsFigures }>;
}
export interface Analytics {
  from: string;
  to: string;
  /** Metric names with no source for the account. A listed metric is "Not tracked", never 0. */
  notTracked: string[];
  totals: AnalyticsFigures;
  groups: GroupAnalytics[];
}
export interface AuditEntry {
  id: number;
  occurredAt: string;
  eventType: string;
  actorType: string;
  actorRole: string | null;
  operationId: string | null;
  planId: string | null;
  groupId: string | null;
  groupKey: string | null;
  action: string;
  outcome: string;
  errorCode: string | null;
}
export interface Potential {
  potentialMonthlySavings: number | null;
  pricedGroups: number;
  unpricedGroups: number;
  ineligibleGroups: number;
  partial: boolean;
  asOf: string | null;
}
export interface StackCapability {
  code: string;
  label: string;
  /** False for a capability a conversion does not need (an absent value is read as needed). */
  requiredForConversion?: boolean;
}
/** What the account's stack lacks for AutoSpotting (design-aws.md §10.1). */
export interface StackCapabilities {
  applicable: boolean;
  templateVersion: string | null;
  latestVersion: string;
  updateRequired: boolean;
  missing: StackCapability[];
  /** UNVERIFIED: no version is recorded and the stack could not be read yet (never "update"). Absent from an older backend. */
  versionStatus?: 'RECORDED' | 'UNVERIFIED' | 'LEGACY';
}
export const getStackCapabilities = (accountId: number): Promise<StackCapabilities> =>
  request('GET', `${V2}/accounts/${accountId}/stack-capabilities`);
// ---------------------------------------------------------------------------
// Stateful data preservation (AWS): slot volumes that move with the group's instances
// ---------------------------------------------------------------------------
export interface StatefulCheck {
  id: string;
  code: string;
  text: string;
}
export interface StatefulSlot {
  name: string;
  az: string;
  state: 'ATTACHED' | 'FENCED' | 'DETACHING' | 'AVAILABLE' | 'PENDING_RELEASE' | 'STRANDED';
  owner: string | null;
  volumeIds: string[];
  mountPath: string;
  generation: number;
  availableSince: string | null;
}
export interface StatefulHandoff {
  id: string;
  trigger: string;
  status: 'QUEUED' | 'RUNNING' | 'WAITING' | 'SUCCEEDED' | 'FAILED';
  decision: string | null;
  decisionRow: string | null;
  donor: string | null;
  recipient: string | null;
  errorCode: string | null;
  createdAt: string;
  finishedAt: string | null;
}
export interface StatefulStatus {
  featureEnabled: boolean;
  accountAllowed: boolean;
  /** NONE, DECLARED, ACTIVE, DISABLING or STATELESS. */
  state: string;
  acknowledgements: string[];
  requiredAcknowledgements: string[];
  missingAcknowledgements: string[];
  blockers: StatefulCheck[];
  warnings: StatefulCheck[];
  slots: StatefulSlot[];
  handoffs: StatefulHandoff[];
  maxSlots: number;
  maxVolumesPerSlot: number;
  documentName: string | null;
  /** Hours new instances were held for a data move in the last 30 days (deducted from savings, PD-09). */
  heldHours30d: number;
}
export interface StatefulDeclaration {
  declared: boolean;
  statelessAcknowledged: boolean;
  dataOnInstanceStore: boolean;
  acknowledgements: string[];
  slots?: { name: string; volumeIds: string[] }[];
}
const statefulPath = (accountId: number, groupId: string) => `${V2}/accounts/${accountId}/groups/${groupId}/stateful`;
export const getStateful = (accountId: number, groupId: string): Promise<StatefulStatus> =>
  request('GET', statefulPath(accountId, groupId));
export const declareStateful = (accountId: number, groupId: string, body: StatefulDeclaration): Promise<StatefulStatus> =>
  request('PUT', statefulPath(accountId, groupId), { body });
export const clearStateful = (accountId: number, groupId: string): Promise<StatefulStatus> =>
  request('DELETE', statefulPath(accountId, groupId));
/** Remove data preservation from a group that stays on Spot (PD-47). The removal finishes in the background. */
export const disableStateful = (accountId: number, groupId: string): Promise<StatefulStatus> =>
  request('POST', `${statefulPath(accountId, groupId)}/disable`, { body: {} });
/** The AWS event pipeline's coverage per region (design-aws.md §9.4). Only COVERED lets a group convert. */
export interface RegionCoverage {
  applicable: boolean;
  regions: { region: string; status: 'COVERED' | 'MISSING' | 'SKIPPED' | 'UNKNOWN'; checkedAt: string; lastEventAt: string | null }[];
}
export const getRegionCoverage = (accountId: number): Promise<RegionCoverage> =>
  request('GET', `${V2}/accounts/${accountId}/region-coverage`);
export const getCommitmentCoverage = (accountId: number): Promise<RispCoverageBody> =>
  request('GET', `${V2}/accounts/${accountId}/commitments/coverage`);
export const getCommitmentSettings = (accountId: number): Promise<CommitmentSettings> =>
  request('GET', `${V2}/accounts/${accountId}/commitments/settings`);
export const saveCommitmentSettings = (
  accountId: number,
  settings: CommitmentSettings,
  idempotencyKey: string = newIdempotencyKey(),
): Promise<CommitmentSettings> =>
  request('PUT', `${V2}/accounts/${accountId}/commitments/settings/risp-respect`, {
    body: settings,
    idempotencyKey,
  });
/** `from` and `to` are `YYYY-MM-DD` (UTC days); the default is the last 30 days, the maximum 92. */
export const getAnalytics = (accountId: number, range: { from?: string; to?: string } = {}): Promise<Analytics> =>
  request('GET', `${V2}/accounts/${accountId}/analytics${query(range)}`);
/** The Analytics tab aggregates (running instances, interruptions, heatmap, mix, events). */
export interface InsightsDay {
  day: string;
  spot: number;
  onDemand: number;
  interruptions: number;
  rebalance: number;
  /** Hours the account's groups spent on the fallback configuration that IST day (from the state history). */
  fallbackHours?: number;
}
export interface InsightsHeatEvent { occurredAt: string; eventType: string; outcome: string; instanceId: string | null }
export interface InsightsHeatCell { instanceType: string; zone: string; interruptions: number; rebalance: number; events?: InsightsHeatEvent[] }
export interface InsightsMixRow { instanceType: string; lifecycle: string; instanceHours: number }
export interface InsightsGroupRow {
  groupId: string;
  groupKey: string;
  state: string | null;
  instanceTypes: string[];
  spotNow: number | null;
  onDemandNow: number | null;
  lastInterruptionAt: string | null;
  inFallback: boolean;
  /** When the live counts were last read; null when they are not tracked. */
  capacityAsOf?: string | null;
  stateView?: GroupStateView | null;
  /** Times the group entered fallback in the range (the figure the Fallback card sums). */
  fallbacksInRange?: number;
}
export interface InsightsEvent {
  id: number;
  occurredAt: string;
  groupId: string;
  groupKey: string;
  eventType: string;
  outcome: string;
  instanceId: string | null;
  instanceType: string | null;
  zone: string | null;
  lifecycle: string | null;
  source: string;
}
export interface InsightsGroupDay { day: string; spot: number; onDemand: number }
/** A time-weighted average running count for one bucket (`at` is the UTC bucket start). */
export interface InsightsBucket { at: string; spot: number; onDemand: number }
export interface InsightsGroupSeries { groupId: string; groupKey: string; days: InsightsGroupDay[]; buckets?: InsightsBucket[] }
/** The range's cost estimate: a total and one entry per UTC day. NOT_PRICED carries a reason and no money. */
export interface InsightsCostDay {
  day: string;
  onDemandCost: { amount: string; currency: string };
  youPay: { amount: string; currency: string };
  saved: { amount: string; currency: string };
}
export interface InsightsCost {
  status: 'PRICED' | 'NOT_PRICED';
  basis: 'ESTIMATE';
  reason: string | null;
  onDemandCost: { amount: string; currency: string } | null;
  youPay: { amount: string; currency: string } | null;
  saved: { amount: string; currency: string } | null;
  savedPercent: number | null;
  days: InsightsCostDay[];
  coveragePercent?: number | null;
  pricedHours?: number | null;
  totalHours?: number | null;
}
export interface AnalyticsInsights {
  from: string;
  to: string;
  hasEvents: boolean;
  eventsDelivered: boolean;
  truncated: boolean;
  spotShare: number | null;
  spotHours: number;
  onDemandHours: number;
  /** Hours of instances whose lifecycle is not recorded; not in the Spot or On-Demand hours. */
  unclassifiedHours?: number;
  fallback: { count: number; hours: number };
  days: InsightsDay[];
  /** Size of one entry of `buckets`, in minutes (15, 60, 360 or 1440). */
  bucketMinutes?: number;
  buckets?: InsightsBucket[];
  heatmap: InsightsHeatCell[];
  mix: InsightsMixRow[];
  groups: InsightsGroupRow[];
  events: InsightsEvent[];
  spotLaunches: number;
  launchFailures: number;
  /** 0 to 100; null when there were no launch outcomes. */
  successRate: number | null;
  /** Failed launches where AWS had no capacity, setup errors, and failures with no mapped reason. */
  launchFailuresCapacity?: number;
  launchFailuresSetup?: number;
  launchFailuresUnknown?: number;
  /** The success rate leaving AWS-capacity failures out; null when there were no outcomes. */
  setupSuccessRate?: number | null;
  groupSeries: InsightsGroupSeries[];
  /** null when the estimate is not available at all (no groups). */
  cost: InsightsCost | null;
}
export const getAnalyticsInsights = (accountId: number, range: { from?: string; to?: string } = {}): Promise<AnalyticsInsights> =>
  request('GET', `${V2}/accounts/${accountId}/analytics/insights${query(range)}`);
/** One page of the received events list. */
export interface AnalyticsEventsPage {
  page: number;
  size: number;
  total: number;
  /** True when more than the newest 2000 events exist in the range. */
  capped: boolean;
  items: InsightsEvent[];
}
export const getAnalyticsEvents = (
  accountId: number,
  opts: { from?: string; to?: string; page?: number; size?: number } = {},
): Promise<AnalyticsEventsPage> => request('GET', `${V2}/accounts/${accountId}/analytics/events${query(opts)}`);
export const getAudit = (
  accountId: number,
  opts: { groupId?: string; from?: string; to?: string; limit?: number } = {},
): Promise<AuditEntry[]> => request('GET', `${V2}/accounts/${accountId}/audit${query(opts)}`);
/** A ledger amount: a decimal string with its currency (never a JSON number). */
export interface LedgerMoney {
  amount: string;
  currency: string;
}
/** The open month's accrual for the "Accruing MTD (not final)" KPI (plan-phase-17.md 17.4). */
export interface LedgerSummary {
  month: string;
  accruingNotFinal: LedgerMoney;
  label: 'Accruing (not final)';
}
/** A group's measured net for one month; the label says what kind of figure it is. */
export interface LedgerGroupMonth {
  month: string;
  status: 'OPEN' | 'CLOSED' | 'INVOICED';
  amount: LedgerMoney;
  label: 'Accruing (not final)' | 'Not invoiced';
}
export const getLedgerSummary = (accountId: number): Promise<LedgerSummary> =>
  request('GET', `${V2}/accounts/${accountId}/savings/summary`);
export const getGroupSavings = (accountId: number, groupId: string): Promise<LedgerGroupMonth[]> =>
  request('GET', `${V2}/accounts/${accountId}/groups/${encodeURIComponent(groupId)}/savings`);
/** A money amount of the cost view: a decimal string with its currency. */
export type CostMoney = LedgerMoney;
export type CostPeriod = 'TODAY' | 'MONTH_TO_DATE' | 'PROJECTED_MONTH';
/** One period of the cost estimate. NOT_PRICED carries a reason and no money (never 0). */
export interface CostFigure {
  status: 'PRICED' | 'NOT_PRICED';
  basis: 'ESTIMATE';
  reason: string | null;
  onDemandCost: CostMoney | null;
  youPay: CostMoney | null;
  saved: CostMoney | null;
  savedPercent: number | null;
  asOf: string;
  /** Share of the recorded instance-hours that could be priced (0 to 100); null when no hours were recorded. */
  coveragePercent?: number | null;
  pricedHours?: number | null;
  totalHours?: number | null;
}
export interface CostGroup {
  groupId: string;
  groupKey: string;
  periods: Record<CostPeriod, CostFigure>;
  /** The group's Auto Scaling group is gone from AWS; what it saved while it ran still counts. */
  removed?: boolean;
}
/** The ledger's accruing figure; `mtd` is null with a reason when the ledger is not tracked here. */
export interface CostLedger {
  enabled: boolean;
  mtd: CostMoney | null;
  label: 'Accruing (not final)' | 'Not invoiced' | null;
  reason: string | null;
}
/** What the customer would pay on On-Demand, what they pay now and what they save (an estimate). */
export interface CostView {
  currency: string;
  basis: 'ESTIMATE';
  asOf: string;
  account: Record<CostPeriod, CostFigure>;
  groups: CostGroup[];
  unpricedGroups: { groupId: string; groupKey: string; reason: string }[];
  ledger: CostLedger;
}
export const getCost = (accountId: number): Promise<CostView> => request('GET', `${V2}/accounts/${accountId}/cost`);
export const getPotential = (accountId: number): Promise<Potential> =>
  request('GET', `${V2}/accounts/${accountId}/groups/potential`);
/** The legacy URLs the old AWS page still uses until Phase 36 (the shell calls only v2). */
export const legacyRispCoveragePath = (awsAccountId: string): string =>
  `/api/autospotting/analytics/risp-coverage/${awsAccountId}`;
export const legacySettingsPath = (awsAccountId: string): string => `/api/autospotting/settings/${awsAccountId}`;
export const legacyRispRespectPath = (awsAccountId: string): string =>
  `/api/autospotting/settings/${awsAccountId}/risp-respect`;
function query(params: Record<string, string | number | undefined>): string {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => {
    if (v !== undefined && v !== '') p.set(k, String(v));
  });
  const q = p.toString();
  return q ? `?${q}` : '';
}
// ---------------------------------------------------------------------------
// Operator API (/api/xamops/autospotting-admin, Phase 09). Super admins and XamOps admins only.
// ---------------------------------------------------------------------------
const ADMIN = '/api/xamops/autospotting-admin';
export interface OperatorSwitch {
  scopeKey: string;
  propertyValue: boolean | null;
  engaged: boolean;
  effectiveValue: boolean | null;
  reason: string | null;
  changedBy: string | null;
  changedAt: string | null;
  version: number;
}
export interface OperatorOperations {
  operations: Operation[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}
export const listSwitches = (): Promise<OperatorSwitch[]> => request('GET', `${ADMIN}/switches`);
export const setSwitch = (
  scopeKey: string,
  change: { engaged: boolean; expectedVersion: number; reason: string },
  idempotencyKey: string = newIdempotencyKey(),
): Promise<OperatorSwitch> =>
  request('PUT', `${ADMIN}/switches/${encodeURIComponent(scopeKey)}`, { body: change, idempotencyKey });
export const listOperatorOperations = (
  opts: { waitReason?: string; provider?: string; page?: number; size?: number } = {},
): Promise<OperatorOperations> => request('GET', `${ADMIN}/operations${query(opts)}`);
export const pauseGroup = (
  groupId: string,
  reason: string,
  idempotencyKey: string = newIdempotencyKey(),
): Promise<{ groupId: string; state: string }> =>
  request('POST', `${ADMIN}/groups/${encodeURIComponent(groupId)}/pause`, { body: { reason }, idempotencyKey });
export const resumeGroup = (
  groupId: string,
  reason: string,
  idempotencyKey: string = newIdempotencyKey(),
): Promise<{ groupId: string; state: string }> =>
  request('POST', `${ADMIN}/groups/${encodeURIComponent(groupId)}/resume`, { body: { reason }, idempotencyKey });
// ---------------------------------------------------------------------------
// Allowlist with billing basis (Phase 15, design-core.md section 6.1). Super admins and XamOps admins only.
// ---------------------------------------------------------------------------
export type BillingBasis = 'CONTRACT' | 'NO_FEE';
export interface AllowlistRow {
  cloudAccountId: number;
  provider: string;
  accountName: string | null;
  clientId: number | null;
  billingBasis: BillingBasis;
  contractId: string | null;
  contractInForce: boolean;
  reason: string;
  addedBy: string;
  addedAt: string;
}
export interface AllowlistOptions {
  cloudAccountId: number;
  provider: string;
  accountName: string | null;
  clientId: number | null;
  contractInForce: boolean;
  contractId: string | null;
}
export const listAllowlist = (): Promise<AllowlistRow[]> => request('GET', `${ADMIN}/allowlist`);
export const getAllowlistOptions = (cloudAccountId: number): Promise<AllowlistOptions> =>
  request('GET', `${ADMIN}/allowlist/options/${encodeURIComponent(String(cloudAccountId))}`);
export const addToAllowlist = (
  body: { cloudAccountId: number; billingBasis: BillingBasis; reason: string },
  idempotencyKey: string = newIdempotencyKey(),
): Promise<AllowlistRow> => request('POST', `${ADMIN}/allowlist`, { body, idempotencyKey });
export const removeFromAllowlist = (
  cloudAccountId: number,
  reason: string,
  idempotencyKey: string = newIdempotencyKey(),
): Promise<void> =>
  request('DELETE', `${ADMIN}/allowlist/${encodeURIComponent(String(cloudAccountId))}`, {
    body: { reason },
    idempotencyKey,
  });
// ---------------------------------------------------------------------------
// Operator: AWS event dead-letter queue (Phase 22, design-aws.md section 9.8). No message bodies.
// ---------------------------------------------------------------------------
export interface DlqEntry {
  messageId: string;
  detailType: string | null;
  account: string | null;
  groupId: string | null;
  sentAt: string | null;
  receiveCount: number;
}
export interface DlqSummary {
  configured: boolean;
  queue: string | null;
  depth: number;
  messages: DlqEntry[];
  redriveRunning: boolean;
}
export interface DlqRedriveResult {
  /** REPLAY: processed from the DLQ with the original sender (D-23d-06). The older modes are kept for an older backend. */
  mode: 'REPLAY' | 'MOVE_TASK' | 'RESEND';
  taskHandle: string | null;
  moved: number;
  /** Messages left in the DLQ for retry (REPLAY only). */
  kept?: number;
}
export const getEventsDlq = (): Promise<DlqSummary> => request('GET', `${ADMIN}/events/dlq?provider=aws`);
export const redriveEventsDlq = (
  reason: string,
  idempotencyKey: string = newIdempotencyKey(),
): Promise<DlqRedriveResult> =>
  request('POST', `${ADMIN}/events/dlq/redrive?provider=aws`, { body: { reason }, idempotencyKey });
// ---------------------------------------------------------------------------
// BillOps admin: contracts and go-live (Phase 15, ledger design section 11.4). BillOps and super admins only.
// Percentages and amounts travel as decimal strings; the form never turns them into numbers.
// ---------------------------------------------------------------------------
const BILLOPS_ADMIN = '/api/xamops/billops-admin/autospotting';
export interface ContractRow {
  id: string;
  clientId: number;
  sharePct: string;
  monthlyCap: { amount: string; currency: string } | null;
  declaredDiscountPct: string | null;
  discountDeclaration: 'DECLARED' | 'NOT_DECLARED';
  effectiveFrom: string;
  effectiveTo: string | null;
  createdBy: string;
  createdAt: string;
  inForce: boolean;
}
export interface NewContract {
  sharePct: string;
  monthlyCap: string | null;
  discountDeclaration: 'DECLARED' | 'NOT_DECLARED';
  declaredDiscountPct: string | null;
  effectiveFrom: string | null;
  effectiveTo: string | null;
  reason: string;
}
export interface GoLiveRow {
  provider: string;
  goLiveAt: string;
  setBy: string;
  setAt: string;
}
export const listContracts = (clientId: number): Promise<ContractRow[]> =>
  request('GET', `${BILLOPS_ADMIN}/clients/${encodeURIComponent(String(clientId))}/contracts`);
/**
 * The body is serialized by hand so a decimal string becomes a JSON number with its digits intact.
 * JSON.stringify of a JS number would round-trip through a double.
 */
const DECIMAL = /^(0|[1-9]\d{0,11})(\.\d{1,6})?$/;
export const isDecimalText = (v: string): boolean => DECIMAL.test(v);
export const createContract = (
  clientId: number,
  c: NewContract,
  idempotencyKey: string = newIdempotencyKey(),
): Promise<ContractRow> => {
  // The decimals are spliced into the JSON text, so each one must be plain digits first.
  for (const v of [c.sharePct, c.monthlyCap, c.declaredDiscountPct]) {
    if (v !== null && !DECIMAL.test(v)) {
      return Promise.reject(new AutoSpottingApiError({ status: 422, code: 'CHECK_FAILED', detail: 'A number is not valid.' }));
    }
  }
  return request('POST', `${BILLOPS_ADMIN}/clients/${encodeURIComponent(String(clientId))}/contracts`, {
    rawBody: `{"sharePct":${c.sharePct},"monthlyCap":${c.monthlyCap ?? 'null'},"capCurrency":"USD",`
      + `"discountDeclaration":"${c.discountDeclaration}","declaredDiscountPct":${c.declaredDiscountPct ?? 'null'},`
      + `"effectiveFrom":${JSON.stringify(c.effectiveFrom)},"effectiveTo":${JSON.stringify(c.effectiveTo)},`
      + `"reason":${JSON.stringify(c.reason)}}`,
    idempotencyKey,
  });
};
export const endContract = (
  id: string,
  body: { effectiveTo: string | null; reason: string },
  idempotencyKey: string = newIdempotencyKey(),
): Promise<ContractRow> =>
  request('POST', `${BILLOPS_ADMIN}/contracts/${encodeURIComponent(id)}/end`, { body, idempotencyKey });
export const listGoLives = (): Promise<GoLiveRow[]> => request('GET', `${BILLOPS_ADMIN}/golive`);
export const setGoLive = (
  provider: string,
  body: { goLiveAt: string | null; reason: string },
  idempotencyKey: string = newIdempotencyKey(),
): Promise<GoLiveRow> =>
  request('POST', `${BILLOPS_ADMIN}/golive/${encodeURIComponent(provider.toLowerCase())}`, { body, idempotencyKey });
// ---------------------------------------------------------------------------
// Parsing helpers
// ---------------------------------------------------------------------------

function parseJson<T>(text: string | null | undefined, fallback: T): T {
  if (!text) return fallback;
  try {
    const v = JSON.parse(text);
    return v === null || v === undefined ? fallback : (v as T);
  } catch {
    return fallback;
  }
}

/** The plan's stored body document, with safe defaults for every section. */
export function parsePlanBody(plan: Pick<Plan, 'body'>): PlanBodyDoc {
  const raw = parseJson<Partial<PlanBodyDoc>>(plan.body, {});
  return {
    current: raw.current ?? null,
    target: raw.target ?? null,
    diff: Array.isArray(raw.diff) ? raw.diff : [],
    onDemandFloor: raw.onDemandFloor ?? null,
    feeBasis: raw.feeBasis ?? null,
    revertPath: raw.revertPath ?? null,
    rollout: raw.rollout ?? null,
    estimates: Array.isArray(raw.estimates) ? raw.estimates : [],
    eligibility: {
      blockers: Array.isArray(raw.eligibility?.blockers) ? raw.eligibility.blockers : [],
      warnings: Array.isArray(raw.eligibility?.warnings) ? raw.eligibility.warnings : [],
    },
    options: raw.options ?? null,
  };
}

/** The warning ids a plan needs acknowledged. */
export function parseWarningIds(plan: Pick<Plan, 'warningIds'>): string[] {
  const ids = parseJson<unknown>(plan.warningIds, []);
  return Array.isArray(ids) ? ids.filter((i): i is string => typeof i === 'string') : [];
}

// ---------------------------------------------------------------------------
// Account deletion check and "Revert all" (design-core.md §7.5, PO-21)
// ---------------------------------------------------------------------------

export interface ManagedGroupRef {
  groupId: string;
  groupKey: string;
  state: string;
}

export interface DeletionCheck {
  /** Groups in a state that blocks account deletion (APPLYING, ACTIVE, FALLBACK, REVERTING). */
  blocking: ManagedGroupRef[];
  /** DEGRADED, PAUSED and FAILED groups: still converted, do not block (PO-21a, open). */
  stillConverted: ManagedGroupRef[];
  revertAllPath: string;
  deletable: boolean;
}

export interface RevertAllItem {
  groupId: string;
  groupKey: string | null;
  groupState: string | null;
  plan: Plan | null;
  errorCode: string | null;
  errorDetail: string | null;
  operationId: string | null;
  operationStatus: string | null;
}

export interface RevertAllBatch {
  batchId: string;
  accountId: number;
  items: RevertAllItem[];
  total: number;
  reverted: number;
  failed: number;
  alreadyReverting: string[];
}

export const getDeletionCheck = (accountId: number): Promise<DeletionCheck> =>
  request('GET', `${V2}/accounts/${accountId}/deletion-check`);

export const createRevertAll = (accountId: number, idempotencyKey: string, retry?: RetryOptions): Promise<RevertAllBatch> =>
  sendWithRetry('POST', `${V2}/accounts/${accountId}/revert-all`, {}, idempotencyKey, retry);

export const getRevertAll = (accountId: number, batchId: string): Promise<RevertAllBatch> =>
  request('GET', `${V2}/accounts/${accountId}/revert-all/${batchId}`);

export const confirmRevertAll = (
  accountId: number,
  batchId: string,
  req: { acknowledgedWarningIds: string[]; reason?: string },
  idempotencyKey: string,
  retry?: RetryOptions,
): Promise<RevertAllBatch> =>
  sendWithRetry('POST', `${V2}/accounts/${accountId}/revert-all/${batchId}/confirm`, req, idempotencyKey, retry);
// ---------------------------------------------------------------------------
// AutoSpotting-only connection (read-only account plus one AutoSpotting role)
// ---------------------------------------------------------------------------
export type AsAccess = 'FULL' | 'AUTOSPOTTING_ONLY' | 'READ_ONLY';
export type AsConnectionStateName = 'PENDING' | 'CONNECTED' | 'STACK_UNREADABLE' | 'ROLE_MISSING' | 'DISCONNECTED';
/** The connection of one account; `state` is null when none was ever started. Mirrors AsConnectionDto. */
export interface AsConnection {
  available: boolean;
  access: AsAccess;
  state: AsConnectionStateName | null;
  canManage: boolean;
  templateVersion: string | null;
  latestVersion: string | null;
  updateRequired: boolean;
  missing: StackCapability[];
  versionStatus: string | null;
  roleName: string | null;
  stackName: string | null;
  stackRegion: string | null;
  stackStatus: string | null;
  permissionsVerified: boolean | null;
  missingActions: string[] | null;
  failureCode: string | null;
  /** SETTING_UP while the customer's stack is still being created: a wait, not a failure. */
  setupStatus: string | null;
  lastVerifiedAt: string | null;
  pendingExpiresAt: string | null;
  roleMissingSince: string | null;
  throttled: boolean;
  eventsEnabled: boolean;
  managedGroupCount: number;
  recheckAvailable: boolean;
  deleteStackUrl: string | null;
}
/** The link that creates the customer's stack. `url` carries a secret: keep it in component state only. */
export interface AsQuickCreate {
  url: string;
  stackName: string;
  region: string;
  roleName: string;
  expiresAt: string;
  capabilitiesNote: string | null;
  newExternalId: string | null;
  templateUrl: string | null;
}
export interface AsUpdateGuide {
  consoleUrl: string;
  templateUrl: string;
  currentVersion: string | null;
  latestVersion: string | null;
  parametersToKeep: string[];
}
/** The 409 AS_ONLY_GROUPS_MANAGED body: the groups that stop a disconnect. */
export interface AsGroupsManaged {
  blocking: ManagedGroupRef[];
  stillConverted: ManagedGroupRef[];
  revertAllPath: string | null;
}
export const getAsConnection = (accountId: number): Promise<AsConnection> =>
  request('GET', `${V2}/accounts/${accountId}/as-connection`, { noCache: true });
export const createAsQuickCreate = (accountId: number, rotate = false): Promise<AsQuickCreate> =>
  request('POST', `${V2}/accounts/${accountId}/as-connection/${rotate ? 'rotate' : 'quick-create'}`);
export const verifyAsConnection = (accountId: number): Promise<AsConnection> =>
  request('POST', `${V2}/accounts/${accountId}/as-connection/verify`);
export const disconnectAsConnection = (
  accountId: number,
  body: { reason?: string; confirmRoleMissing?: boolean } = {},
): Promise<AsConnection> => request('POST', `${V2}/accounts/${accountId}/as-connection/disconnect`, { body });
export const getAsUpdateGuide = (accountId: number): Promise<AsUpdateGuide> =>
  request('GET', `${V2}/accounts/${accountId}/as-connection/update-guide`);
