import { apiFetch } from '../utils/apiClient';

/**
 * BillOps admin > AIOps Admin: Kytte Agent Observability customer onboarding (KytteCustomerAdminController).
 * Super admins and BillOps admins only. Agent keys are issued and revoked in Kytte by the server; Xammer's
 * Kytte organisation key never reaches the browser. The agent key itself is returned once, on create.
 */
const BASE = '/api/xamops/kytte-admin';

export type CustomerPlan = 'STARTER' | 'GROWTH' | 'ENTERPRISE';
export type CustomerStatus = 'TRIAL' | 'ACTIVE' | 'SUSPENDED';
export type GroupState = 'NOT_CREATED' | 'LINKED';

export const PLAN_LIMITS: Record<CustomerPlan, number> = { STARTER: 3, GROWTH: 10, ENTERPRISE: 50 };
export const PLAN_LABEL: Record<CustomerPlan, string> = { STARTER: 'Starter', GROWTH: 'Growth', ENTERPRISE: 'Enterprise' };

export interface Capabilities {
  createKey: boolean;
  revokeKey: boolean;
  createGroup: boolean;
  assignKeyToGroup: boolean;
  inviteMember: boolean;
  /** The Kytte endpoint each missing step waits for, keyed by step. */
  waitingOn: Partial<Record<'createGroup' | 'assignKeyToGroup' | 'inviteMember', string>>;
}

export interface OnboardingSteps {
  customer: boolean;
  group: boolean;
  key: boolean;
  sending: boolean;
}

export interface KytteCustomer {
  id: number;
  name: string;
  awsAccountId: string | null;
  contactEmail: string | null;
  plan: CustomerPlan;
  status: CustomerStatus;
  agentLimit: number;
  activeKeys: number;
  groupState: GroupState;
  kytteGroupId: string | null;
  lastUsedAt: string | null;
  createdAt: string | null;
  onboarding: OnboardingSteps;
}

export interface CustomerKey {
  id: number;
  name: string;
  prefix: string | null;
  agentName: string;
  createdAt: string | null;
  revokedAt: string | null;
  lastUsedAt: string | null;
  /** null when Kytte could not be read; false when an active key here is gone from Kytte. */
  inKytte: boolean | null;
}

export interface SdkSetup {
  ingestUrl: string;
  agentName: string;
  install: string;
  env: string;
  python: string;
}

export interface CustomerDetail extends KytteCustomer {
  keys: CustomerKey[];
  kytteError: string | null;
  capabilities: Capabilities;
  setup: SdkSetup;
}

export interface UnlinkedKey {
  kytteKeyId: string;
  name: string | null;
  prefix: string | null;
  createdAt: string | null;
  lastUsedAt: string | null;
}

export interface Overview {
  kytteConfigured: boolean;
  kytteError: string | null;
  ingestUrl: string;
  capabilities: Capabilities;
  customers: KytteCustomer[];
  unlinkedKeys: UnlinkedKey[];
}

export interface CreatedKey {
  key: CustomerKey;
  /** The agent key. Shown once; the server keeps only its id and prefix. */
  secret: string;
  setup: SdkSetup;
  groupAssigned: boolean;
}

export interface CustomerInput {
  name?: string;
  awsAccountId?: string;
  contactEmail?: string;
  plan?: CustomerPlan;
  status?: CustomerStatus;
  agentLimit?: number;
}

/** An answer the server refused, with its plain message and, for steps waiting on Kytte, the endpoint. */
export class KytteAdminError extends Error {
  constructor(message: string, readonly status: number, readonly endpoint?: string) {
    super(message);
  }
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const res = await apiFetch(`${BASE}${path}`, {
    method,
    // Every write is JSON, even one without a body: the backend's CSRF/origin filter refuses any other
    // content type on this route (apiClient adds the X-XamOps-Intent header it also requires).
    headers: method === 'GET' ? undefined : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await res.text();
  let data: unknown = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    data = null;
  }
  if (!res.ok) {
    const d = (data ?? {}) as { message?: string; endpoint?: string };
    const fallback = res.status === 403 ? 'You need a BillOps admin login for this.' : `Request failed (HTTP ${res.status}).`;
    throw new KytteAdminError(d.message || fallback, res.status, d.endpoint);
  }
  return data as T;
}

export const kytteAdmin = {
  overview: () => request<Overview>('GET', '/customers'),
  customer: (id: number) => request<CustomerDetail>('GET', `/customers/${id}`),
  create: (input: CustomerInput) => request<CustomerDetail>('POST', '/customers', input),
  update: (id: number, input: CustomerInput) => request<CustomerDetail>('PATCH', `/customers/${id}`, input),
  remove: (id: number) => request<null>('DELETE', `/customers/${id}`),
  createKey: (id: number, name: string, agentName: string) =>
    request<CreatedKey>('POST', `/customers/${id}/keys`, { name, agentName }),
  revokeKey: (id: number, keyId: number) => request<null>('DELETE', `/customers/${id}/keys/${keyId}`),
  linkKey: (id: number, kytteKeyId: string, agentName: string) =>
    request<CustomerDetail>('POST', `/customers/${id}/keys/link`, { kytteKeyId, agentName }),
  createGroup: (id: number) => request<CustomerDetail>('POST', `/customers/${id}/group`),
  setGroupId: (id: number, kytteGroupId: string) =>
    request<CustomerDetail>('PUT', `/customers/${id}/group`, { kytteGroupId }),
  inviteMember: (id: number, email: string) => request<null>('POST', `/customers/${id}/members`, { email }),
};
