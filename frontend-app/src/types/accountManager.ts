/**
 * Account Manager TypeScript Types
 *
 * Types for the Account Manager page - managing cloud accounts, GitHub repos, and Jenkins servers
 */

import { CloudProvider } from './account';

export interface CloudAccount {
  id: string;
  dbId: number;
  name: string;
  provider: CloudProvider;
  status: 'CONNECTED' | 'PENDING' | 'FAILED';
  access?: string;
  externalId?: string;
  azureSubscriptionId?: string;
  billingExportTable?: string;
  cspManaged?: boolean;
  /** Where cost data is read from. Absent on responses from an older backend. */
  billingSource?: 'OWN_EXPORT' | 'XAMMER_CSP_DATASET' | 'XAMMER_EXPORT';
  billingDataAvailable?: boolean | null;
  /** GCP connect-time check: READ_ONLY, AUTOSPOTTING or READ_WRITE. Null/absent = not checked yet. */
  gcpAccessType?: 'READ_ONLY' | 'AUTOSPOTTING' | 'READ_WRITE' | null;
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
