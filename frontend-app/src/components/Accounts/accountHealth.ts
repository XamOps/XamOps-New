/**
 * What the Accounts page says about each connection: its status, the problem to fix when there is
 * one, where its cost data comes from, and its access level in two words.
 *
 * "Connected" used to mean only that the last sign-in worked, so a GCP project with no billing
 * table read Connected while every cost widget showed zero for it. Status here also counts cost
 * data: a connection that cannot report spend needs action, and says what to do about it.
 *
 * Only what the account response carries is used. A field an older backend does not send reads as
 * unknown, never as a problem.
 */
import type { CloudAccount, JenkinsConfig } from '../../types/accountManager';
import type { CloudProvider } from '../../types/account';
import type { AwsBillingSource } from '../../types/curSource';
import { gcpAccessLabel } from '../AccountManager/gcpAccessLabel';

export type Tone = 'ok' | 'warn' | 'bad' | 'info' | 'neutral';

/** The three statuses the page uses, everywhere. */
export type StatusKey = 'connected' | 'action' | 'pending';

export const STATUS_LABEL: Record<StatusKey, string> = {
  connected: 'Connected',
  action: 'Action needed',
  pending: 'Pending',
};

export const STATUS_TONE: Record<StatusKey, Tone> = {
  connected: 'ok',
  action: 'bad',
  pending: 'warn',
};

/** The one button that fixes a problem. The page decides what each kind opens. */
export type FixKind = 'verify' | 'billing-table' | 'azure-setup';

export interface Problem {
  /** What is wrong, in words the admin uses ("Costs aren't shown for this project"). */
  title: string;
  /** Why, and what it stops. */
  detail: string;
  fix?: { kind: FixKind; label: string };
}

/**
 * - reporting: spend arrives.
 * - waiting:   it will, nobody has to act (a first sync, the reseller dataset catching up).
 * - missing:   it never will until someone fixes the setup.
 * - unknown:   the response does not say (older backend, or the connection is not verified yet).
 */
export type CostState = 'reporting' | 'waiting' | 'missing' | 'unknown';

export interface CostData {
  /** Short label for the table. */
  label: string;
  state: CostState;
  /** A sentence for the details panel. */
  detail: string;
}

export interface Access {
  key: 'read-only' | 'read-write' | null;
  label: string;
  /** A qualifier where the two words are not the whole story (GCP's Spot-only role). */
  qualifier?: string;
  /** The full description, for the details panel. */
  detail?: string;
}

export interface Health {
  status: StatusKey;
  problem?: Problem;
  cost: CostData;
  access: Access;
}

export const PROVIDER_TAG: Record<string, string> = {
  AWS: 'AWS',
  GCP: 'GCP',
  Azure: 'AZ',
  GitHub: 'GH',
  Jenkins: 'JK',
  Slack: 'SL',
  GoogleChat: 'GC',
  Teams: 'MT',
};

export const PROVIDER_NAME: Record<CloudProvider, string> = {
  AWS: 'Amazon Web Services',
  GCP: 'Google Cloud',
  Azure: 'Microsoft Azure',
};

/** What the provider calls the thing an account row is. */
export function idLabelOf(provider: CloudProvider): string {
  switch (provider) {
    case 'AWS':
      return 'Account ID';
    case 'GCP':
      return 'Project ID';
    case 'Azure':
      return 'Subscription ID';
    default:
      return 'ID';
  }
}

/** The account's ID at its provider: AWS account ID, GCP project ID, Azure subscription ID. */
export function identifierOf(account: Pick<CloudAccount, 'id' | 'azureSubscriptionId'>): string {
  return account.id || account.azureSubscriptionId || '';
}

/** "3f2c9a41…d913" for IDs too long for a table cell; the full value stays in the details panel. */
export function shortId(id: string, max = 22): string {
  return id.length > max ? `${id.slice(0, 8)}…${id.slice(-4)}` : id;
}

const GCP_ACCESS: Record<string, Access> = {
  READ_ONLY: { key: 'read-only', label: 'Read-only' },
  AUTOSPOTTING: { key: 'read-write', label: 'Read & write', qualifier: 'Spot conversion only' },
  READ_WRITE: { key: 'read-write', label: 'Read & write' },
};

/**
 * One vocabulary for every provider: Read-only or Read & write. AWS stores read-only/read-write,
 * the Azure script records "Read", and GCP records what its connect-time check found.
 */
export function accessOf(account: Pick<CloudAccount, 'provider' | 'access' | 'gcpAccessType'>): Access {
  if (account.provider === 'GCP' && account.gcpAccessType && GCP_ACCESS[account.gcpAccessType]) {
    return { ...GCP_ACCESS[account.gcpAccessType], detail: gcpAccessLabel(account.gcpAccessType) ?? undefined };
  }
  const raw = (account.access ?? '').trim();
  const lower = raw.toLowerCase();
  if (!lower) return { key: null, label: 'Not recorded' };
  if (/write|contributor|owner/.test(lower)) return { key: 'read-write', label: 'Read & write' };
  if (/read/.test(lower)) return { key: 'read-only', label: 'Read-only' };
  return { key: null, label: raw };
}

const AWS_COST: Record<AwsBillingSource, CostData> = {
  OWN_CUR: {
    label: 'Cost and Usage Report',
    state: 'reporting',
    detail:
      'Read from the Cost and Usage Report in this account. The first report arrives within 24 hours of '
      + 'connecting; until then costs come from Cost Explorer.',
  },
  EXISTING_CUR: {
    label: 'Existing Cost and Usage Report',
    state: 'reporting',
    detail: 'Read from a Cost and Usage Report the account already had.',
  },
  XAMMER_MPA_CUR: {
    label: 'Billed through Xammer',
    state: 'reporting',
    detail: 'Read from the Cost and Usage Report of the Xammer payer account this account sits under.',
  },
  COST_EXPLORER_ONLY: {
    label: 'Cost Explorer API',
    state: 'reporting',
    detail:
      'Read from the Cost Explorer API. Totals and service breakdowns work; resource-level costs need a '
      + 'Cost and Usage Report.',
  },
};

/** What an older backend's response leaves out. The panel shows no sentence for it. */
export const UNKNOWN_COST: CostData = { label: '—', state: 'unknown', detail: '' };

/** Where the account's cost data comes from, and whether any arrives. */
export function costDataOf(account: CloudAccount): CostData {
  if (account.status === 'PENDING') {
    return { label: 'After setup', state: 'unknown', detail: 'Costs start once the connection is verified.' };
  }
  if (account.status !== 'CONNECTED') {
    return { label: 'Not updating', state: 'unknown', detail: 'Costs are not updating while XamOps cannot sign in.' };
  }

  if (account.provider === 'AWS') {
    return account.awsBillingSource && AWS_COST[account.awsBillingSource]
      ? AWS_COST[account.awsBillingSource]
      : UNKNOWN_COST;
  }

  if (account.provider === 'GCP') {
    // Older backends omit billingSource; cspManaged carries the same meaning there.
    const source = account.billingSource ?? (account.cspManaged ? 'XAMMER_CSP_DATASET' : 'OWN_EXPORT');
    if (source === 'XAMMER_CSP_DATASET') {
      if (account.billingDataAvailable === true) {
        return { label: 'Xammer billing dataset', state: 'reporting', detail: "Read from Xammer's billing dataset." };
      }
      if (account.billingDataAvailable === false) {
        return {
          label: 'Not in billing data yet',
          state: 'waiting',
          detail: "Xammer's billing dataset has no rows for this project yet. Costs appear once it does.",
        };
      }
      return {
        label: 'Waiting for first sync',
        state: 'waiting',
        detail: "Costs appear after the first sync from Xammer's billing dataset.",
      };
    }
    if (account.billingExportTable) {
      return {
        label: source === 'XAMMER_EXPORT' ? 'BigQuery export, Xammer billed' : 'BigQuery billing export',
        state: 'reporting',
        detail: `Read from the BigQuery table ${account.billingExportTable}.`,
      };
    }
    return {
      label: 'Not set',
      state: 'missing',
      detail: 'No BigQuery billing export table is set, so no costs are read for this project.',
    };
  }

  if (account.provider === 'Azure') {
    if (account.azureCostExportConfigured === true) {
      return {
        label: 'Cost Management export',
        state: 'reporting',
        detail: 'Read from the Cost Management export created when the subscription was connected.',
      };
    }
    if (account.azureCostExportConfigured === false) {
      return {
        label: 'Not set up',
        state: 'missing',
        detail: 'No cost export was created when this subscription was connected, so no spend data arrives.',
      };
    }
    return UNKNOWN_COST;
  }

  return UNKNOWN_COST;
}

function signInProblem(account: CloudAccount): Problem {
  switch (account.provider) {
    case 'AWS':
      return {
        title: 'XamOps can’t sign in to this account',
        detail:
          'The last check could not assume the XamOps role. Usually the stack was deleted or changed, or the '
          + 'role’s trust policy no longer lists the External ID. Costs and inventory are not updating.',
        fix: { kind: 'verify', label: 'Verify again' },
      };
    case 'Azure':
      return {
        title: 'XamOps can’t sign in to this subscription',
        detail:
          'Azure rejected the service principal. Its client secret may have expired. Running the setup again '
          + 'for the same subscription replaces the credentials.',
        fix: { kind: 'azure-setup', label: 'Run setup again' },
      };
    default:
      return {
        title: 'XamOps can’t sign in to this project',
        detail: 'The last check with the service account failed. Check that the service account and its key still exist.',
      };
  }
}

function pendingProblem(account: CloudAccount): Problem {
  if (account.provider === 'AWS') {
    return {
      title: 'Setup isn’t finished',
      detail:
        'XamOps is waiting for the CloudFormation stack to report in, or for someone to verify the role. If the '
        + 'stack shows CREATE_COMPLETE, enter the account ID and role name to finish.',
      fix: { kind: 'verify', label: 'Finish setup' },
    };
  }
  return { title: 'Setup isn’t finished', detail: 'XamOps has not verified this connection yet.' };
}

function costProblem(account: CloudAccount): Problem {
  if (account.provider === 'Azure') {
    return {
      title: 'Costs aren’t shown for this subscription',
      detail:
        'The cost export was not created when the subscription was connected, so no spend data arrives. Run the '
        + 'setup again with a billing resource group and storage account.',
      fix: { kind: 'azure-setup', label: 'Run setup again' },
    };
  }
  return {
    title: 'Costs aren’t shown for this project',
    detail: 'No BigQuery billing export table is set, so XamOps sees the project’s resources but not what they cost.',
    fix: { kind: 'billing-table', label: 'Set billing table' },
  };
}

export function healthOf(account: CloudAccount): Health {
  const access = accessOf(account);
  const cost = costDataOf(account);
  if (account.status === 'FAILED') return { status: 'action', problem: signInProblem(account), cost, access };
  if (account.status === 'PENDING') return { status: 'pending', problem: pendingProblem(account), cost, access };
  if (cost.state === 'missing') return { status: 'action', problem: costProblem(account), cost, access };
  return { status: 'connected', cost, access };
}

/** True when the saved URL is one the page may link to: http(s), no credentials, query or fragment. */
export function isSafeDashboardUrl(value: string): boolean {
  try {
    const parsed = new URL(value);
    return (parsed.protocol === 'https:' || parsed.protocol === 'http:')
      && !parsed.username && !parsed.password && !parsed.search && !parsed.hash;
  } catch {
    return false;
  }
}

export interface JenkinsHealth {
  status: StatusKey;
  blocked: boolean;
  /** A line under the status: why it is blocked, or when it last synced. */
  note: string | null;
}

/**
 * A blocked server has outbound requests turned off by the backend (or a saved URL whose shape the page
 * refuses to link to), and only removing and re-adding it fixes that. A server that never synced is
 * still connected: syncing happens when its builds are read.
 */
export function jenkinsHealthOf(config: JenkinsConfig): JenkinsHealth {
  const blocked = config.connectionStatus === 'BLOCKED' || !isSafeDashboardUrl(config.jenkinsUrl);
  if (blocked) {
    return {
      status: 'action',
      blocked: true,
      note: config.statusMessage || 'This saved Jenkins URL has an unsupported format.',
    };
  }
  if (config.connectionStatus === 'CONFIGURED') return { status: 'connected', blocked: false, note: 'Not synced yet' };
  return { status: 'connected', blocked: false, note: config.lastSyncedAt ? `Synced ${relativeTime(config.lastSyncedAt)}` : null };
}

/** "12 min ago", "3 h ago", "Dec 18". Falls back to the raw value when it is not a date. */
export function relativeTime(iso: string, now: Date = new Date()): string {
  const then = new Date(iso);
  if (Number.isNaN(then.getTime())) return iso;
  const minutes = Math.round((now.getTime() - then.getTime()) / 60_000);
  if (minutes < 1) return 'just now';
  if (minutes < 60) return `${minutes} min ago`;
  const hours = Math.round(minutes / 60);
  if (hours < 24) return `${hours} h ago`;
  const days = Math.round(hours / 24);
  if (days < 7) return `${days} d ago`;
  return then.toLocaleDateString('en-US', { month: 'short', day: 'numeric', year: then.getFullYear() === now.getFullYear() ? undefined : 'numeric' });
}
