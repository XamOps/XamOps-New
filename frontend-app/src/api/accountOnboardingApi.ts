/**
 * The connect calls of the Add account flows for Google Cloud, Azure, GitHub and Jenkins.
 *
 * Each resolves to a result instead of throwing, alerting or redirecting, so the flow can show the
 * outcome in place: an error under the form, or a warning on the success screen.
 */
import { apiFetch } from '../utils/apiClient';
import type { AzureCredentials } from '../types/addAccount';

export interface ConnectResult {
  ok: boolean;
  /** Why it failed, in the backend's words where it gave any. */
  error?: string;
  /** Connected, but something is missing (an Azure subscription without its cost export). */
  warning?: string;
  /** GCP: the access level the connect-time check found. */
  gcpAccessType?: string;
}

/**
 * The backend's reason from a JSON or short plain-text body; never an HTML error page. The GCP
 * endpoint puts it in `error`, the CI/CD endpoints in `message`.
 */
async function reasonOf(res: Response, fallback: string, prefer: 'error' | 'message' = 'message'): Promise<string> {
  const text = await res.text().catch(() => '');
  if (!text.trim()) return fallback;
  try {
    const body = JSON.parse(text) as { message?: string; error?: string };
    return (prefer === 'error' ? body.error || body.message : body.message || body.error) || fallback;
  } catch {
    return text.trim().startsWith('<') ? fallback : text.trim();
  }
}

async function post(url: string, body: unknown): Promise<Response> {
  return apiFetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  });
}

export interface GcpConnectInput {
  accountName: string;
  projectId: string;
  accessType: 'read-only' | 'read-write';
  serviceAccountKey: string;
  billingSource: 'OWN_EXPORT' | 'XAMMER_CSP_DATASET';
  billingExportTable?: string;
}

export async function connectGcpProject(input: GcpConnectInput): Promise<ConnectResult> {
  try {
    const res = await post('/api/xamops/account-manager/add-gcp-account', {
      accountName: input.accountName,
      projectId: input.projectId,
      accessType: input.accessType,
      serviceAccountKey: input.serviceAccountKey,
      billingSource: input.billingSource,
      // Still sent so an older backend keeps behaving correctly; the server prefers billingSource.
      cspManaged: input.billingSource === 'XAMMER_CSP_DATASET',
      ...(input.billingSource !== 'XAMMER_CSP_DATASET' && input.billingExportTable
        ? { billingExportTable: input.billingExportTable }
        : {}),
    });
    if (!res.ok) return { ok: false, error: await reasonOf(res, 'Could not connect the project.', 'error') };
    const body = (await res.json().catch(() => ({}))) as { gcpAccessType?: string };
    return { ok: true, gcpAccessType: body.gcpAccessType && body.gcpAccessType !== 'null' ? body.gcpAccessType : undefined };
  } catch {
    return { ok: false, error: 'Could not reach XamOps.' };
  }
}

export async function connectAzureSubscription(payload: AzureCredentials): Promise<ConnectResult> {
  try {
    const res = await post('/api/xamops/account-manager/azure', payload);
    if (!res.ok) return { ok: false, error: await reasonOf(res, 'Could not connect the subscription.') };
    // The backend saves the subscription even when its cost export could not be created, and says
    // so in these headers. Without them every cost figure reads 0.00 with no explanation.
    if (res.headers.get('X-XamOps-Warning')) {
      return {
        ok: true,
        warning: res.headers.get('X-XamOps-Warning-Detail')
          ?? 'The subscription is connected, but its cost export could not be created, so spend data will not be available.',
      };
    }
    return { ok: true };
  } catch {
    return { ok: false, error: 'Could not reach XamOps.' };
  }
}

export async function connectGitHubRepo(input: { owner: string; repo: string; pat: string }): Promise<ConnectResult> {
  try {
    const res = await post('/api/cicd/config/github', input);
    if (res.ok) return { ok: true };
    if (res.status === 401 || res.status === 403) {
      return { ok: false, error: await reasonOf(res, 'GitHub rejected the token. Check that it is valid and can read this repository.') };
    }
    return { ok: false, error: await reasonOf(res, `Could not connect the repository (status ${res.status}).`) };
  } catch {
    return { ok: false, error: 'Could not reach XamOps.' };
  }
}

export async function connectJenkinsServer(input: { jenkinsUrl: string; username: string; apiToken: string }): Promise<ConnectResult> {
  try {
    const res = await post('/api/cicd/config/jenkins', input);
    if (res.ok) return { ok: true };
    return { ok: false, error: await reasonOf(res, 'Could not connect to Jenkins.') };
  } catch {
    return { ok: false, error: 'Could not reach XamOps.' };
  }
}
