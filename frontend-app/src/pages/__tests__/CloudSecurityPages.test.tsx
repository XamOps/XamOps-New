import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';

let selected: string[] = [];
vi.mock('../../contexts/AccountContext', async importOriginal => ({
  ...(await importOriginal<typeof import('../../contexts/AccountContext')>()),
  useAccounts: () => ({ selectedAccountIds: selected }),
}));
// Identity & Access has its own data; these tests are about the Findings layout.
vi.mock('../../components/Security/Identity', () => ({
  IdentityAccessTab: () => <div>identity</div>,
  IdentityAccessCanvas: () => null,
  IdentityAccessGraph: () => null,
  IdentityCard: () => null,
}));

import AzureSecurityPage from '../AzureSecurityPage';
import GcpSecurityPage from '../GcpSecurityPage';

const SUB = '4d5d91d7-1399-4ba0-aab0-e727a408c1ee';
const VM = `/subscriptions/${SUB}/resourceGroups/rg/providers/Microsoft.Compute/virtualMachines/vm-a`;

type Route = (url: string) => { status: number; body: unknown } | null;
let route: Route;

beforeEach(() => {
  localStorage.clear();
  vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL) => {
    const answer = route(String(input)) ?? { status: 404, body: {} };
    return new Response(JSON.stringify(answer.body), {
      status: answer.status,
      headers: { 'Content-Type': 'application/json' },
    });
  }));
});
afterEach(() => {
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

const page = (el: React.ReactElement, path: string) =>
  render(<MemoryRouter initialEntries={[path]}>{el}</MemoryRouter>);
const pageTable = () => screen.getAllByRole('table')[0];

describe('AzureSecurityPage in the AWS layout', () => {
  beforeEach(() => { selected = [SUB]; });

  it('shows Defender recommendations in the Misconfigurations table', async () => {
    route = url => (url.startsWith('/api/xamops/azure/security?') ? {
      status: 200,
      body: {
        status: 'OK', secureScore: 12.1, maxScore: 36, alerts: [], scoreControls: [], unavailable: [],
        assessments: [{
          assessmentId: 'a1', displayName: 'Enable MFA for owners', severity: 'High', statusCode: 'Unhealthy',
          resourceId: VM, resourceName: 'vm-a', category: 'IdentityAndAccess', remediation: '',
        }],
      },
    } : null);
    page(<AzureSecurityPage />, '/azure-security');

    expect(await screen.findByText('Enable MFA for owners')).toBeInTheDocument();
    expect(screen.getByRole('heading', { level: 1, name: 'Misconfigurations' })).toBeInTheDocument();
    expect(screen.getByRole('group', { name: 'Total Affected Resources' })).toHaveTextContent('1');
    const row = within(pageTable()).getAllByRole('row')[1];
    expect(within(row).getByText('High')).toBeInTheDocument();
    expect(within(row).getByText('Identity and access')).toBeInTheDocument();
    for (const tab of ['Findings', 'Score Controls', 'Alerts', 'Identity & Access']) {
      expect(screen.getByRole('tab', { name: tab })).toBeInTheDocument();
    }
  });

  it('reports a failed Defender read in the table instead of "No misconfigurations found"', async () => {
    route = url => (url.startsWith('/api/xamops/azure/security?') ? {
      status: 200,
      body: { status: 'API_ERROR', secureScore: 0, maxScore: 100, alerts: [], assessments: [], errorMessage: 'boom' },
    } : null);
    page(<AzureSecurityPage />, '/azure-security');

    expect(await screen.findByText(/Could not load the security findings \(boom\)/)).toBeInTheDocument();
    expect(screen.queryByText('No misconfigurations found.')).toBeNull();
  });

  it('opens Findings for an old ?tab=assessments link', async () => {
    route = () => ({ status: 200, body: { status: 'NO_DATA', assessments: [], alerts: [] } });
    page(<AzureSecurityPage />, '/azure-security?tab=assessments');
    expect(await screen.findByRole('heading', { level: 1, name: 'Misconfigurations' })).toBeInTheDocument();
  });
});

describe('GcpSecurityPage in the AWS layout', () => {
  beforeEach(() => { selected = ['my-project']; });

  it('shows SCC and Prowler findings in the Misconfigurations table', async () => {
    route = url => {
      if (url.startsWith('/api/xamops/gcp/security/findings')) {
        return { status: 200, body: [
          { resourceName: '//compute.googleapis.com/projects/p/global/firewalls/fw1', category: 'OPEN_FIREWALL',
            description: 'Allows 0.0.0.0/0', severity: 'HIGH', complianceControl: 'SOC2 CC6.6' },
          { resourceName: 'bucket-1', category: 'CLOUDSTORAGE', description: 'Bucket is public',
            severity: 'CRITICAL', complianceControl: 'CIS 2.0 / 5.1' },
        ] };
      }
      if (url.includes('/iam-drift') || url.includes('/container-vulnerabilities')) return { status: 200, body: [] };
      return null;
    };
    page(<GcpSecurityPage />, '/gcp-security');

    expect(await screen.findByText('Bucket is public')).toBeInTheDocument();
    expect(screen.getByText('Open firewall')).toBeInTheDocument();
    expect(screen.getByRole('group', { name: 'Total Affected Resources' })).toHaveTextContent('2');
    for (const tab of ['Findings', 'IAM Policy Drift', 'Container Vulnerabilities', 'Identity & Access']) {
      expect(screen.getByRole('tab', { name: tab })).toBeInTheDocument();
    }
  });

  it('keeps the findings when only IAM drift fails', async () => {
    route = url => {
      if (url.startsWith('/api/xamops/gcp/security/findings')) {
        return { status: 200, body: [{ resourceName: 'b', category: 'IAM', description: 'Check A',
          severity: 'LOW', complianceControl: 'CIS 2.0 / 1.1' }] };
      }
      if (url.includes('/iam-drift')) return { status: 500, body: {} };
      if (url.includes('/container-vulnerabilities')) return { status: 200, body: [] };
      return null;
    };
    page(<GcpSecurityPage />, '/gcp-security');
    expect(await screen.findByText('Check A')).toBeInTheDocument();
    expect(screen.queryByText(/Could not load the security findings/)).toBeNull();
  });
});
