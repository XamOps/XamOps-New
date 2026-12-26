/**
 * Account Manager TypeScript Types
 *
 * Types for the Account Manager page - managing cloud accounts, GitHub repos, and Jenkins servers
 */

import { CloudProvider } from './account';
import type { AwsBillingSource } from './curSource';

export interface CloudAccount {
  id: string;
  dbId: number;
  name: string;
  provider: CloudProvider;
  status: 'CONNECTED' | 'PENDING' | 'FAILED';
  access?: string;
  /** AWS: FULL, AUTOSPOTTING_ONLY (read-only plus the AutoSpotting role) or READ_ONLY. Absent from an older backend. */
  autoSpottingAccess?: 'FULL' | 'AUTOSPOTTING_ONLY' | 'READ_ONLY' | null;
  /** How XamOps signs in, as the backend names it ("Cross-account role", "Service Principal"). */
  connection?: string;
  /** AWS: the role XamOps assumes. Null until the account is verified. */
  roleArn?: string | null;
  externalId?: string;
  azureSubscriptionId?: string;
  billingExportTable?: string;
  cspManaged?: boolean;
  /** Where cost data is read from. Absent on responses from an older backend. */
  billingSource?: 'OWN_EXPORT' | 'XAMMER_CSP_DATASET' | 'XAMMER_EXPORT';
  billingDataAvailable?: boolean | null;
  /** GCP connect-time check: READ_ONLY, AUTOSPOTTING or READ_WRITE. Null/absent = not checked yet. */
  gcpAccessType?: 'READ_ONLY' | 'AUTOSPOTTING' | 'READ_WRITE' | null;

  // Everything below is absent on responses from an older backend, and read as unknown then.
  /** AWS: where cost data is read from. Accounts predating the column read COST_EXPLORER_ONLY. */
  awsBillingSource?: AwsBillingSource | null;
  /** AWS: the connection stack as last recorded. */
  stackName?: string | null;
  stackRegion?: string | null;
  stackStatus?: string | null;
  /** AWS: ISO-8601 time the stack was last inspected. */
  stackCheckedAt?: string | null;
  azureTenantId?: string | null;
  /** Azure: whether onboarding created the cost export. False means no spend data arrives. */
  azureCostExportConfigured?: boolean | null;
  gcpServiceAccountEmail?: string | null;
  /** GCP: KEY (service account key) or WIF (workload identity federation). */
  gcpAuthMode?: string | null;
}

export interface GitHubConfig {
  id: number;
  owner: string;
  repo: string;
}

export interface JenkinsConfig {
  id: number;
  jenkinsUrl: string;
  username: string;
  /** Backend safety/health state. Optional while older deployments are rolling forward. */
  connectionStatus?: 'CONFIGURED' | 'SYNCED' | 'BLOCKED';
  statusMessage?: string | null;
  lastSyncedAt?: string | null;
}

export interface VerificationDetails {
  awsAccountId: string;
  roleName: string;
  externalId?: string;
}

export interface AccountManagerState {
  accounts: CloudAccount[];
  githubConfigs: GitHubConfig[];
  jenkinsConfigs: JenkinsConfig[];
  isLoading: boolean;
  isGithubLoading: boolean;
  isJenkinsLoading: boolean;
}
