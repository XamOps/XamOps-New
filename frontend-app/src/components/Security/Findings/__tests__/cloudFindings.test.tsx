import { describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { AzureSecurityAssessment } from '../../../../types/azureSecurity';
import type { GcpSecurityFinding } from '../../../../types/gcpSecurity';
import SecurityFindingsTab from '../SecurityFindingsTab';
import {
  AZURE_FINDINGS_CLOUD, GCP_FINDINGS_CLOUD, armResourceType, azureAssessmentsToFindings,
  gcpFindingsToFindings, humanize,
} from '../cloudFindings';
import { groupFindings } from '../findingsModel';

const SUB = '4d5d91d7-1399-4ba0-aab0-e727a408c1ee';
const VM_A = `/subscriptions/${SUB}/resourceGroups/rg-a/providers/Microsoft.Compute/virtualMachines/vm-a`;
const VM_B = `/subscriptions/${SUB}/resourceGroups/rg-b/providers/Microsoft.Compute/virtualMachines/vm-b`;

const assessment = (over: Partial<AzureSecurityAssessment>): AzureSecurityAssessment => ({
  assessmentId: 'aaa-111',
  displayName: 'Machines should have vulnerability findings resolved',
  severity: 'High',
  statusCode: 'Unhealthy',
  resourceId: VM_A,
  resourceName: 'vm-a',
  category: 'Compute',
  remediation: 'Open the <b>Defender</b> page.<br>Apply the fix.',
  complianceControl: 'SOC2 CC7.1',
  ...over,
});

describe('azureAssessmentsToFindings', () => {
  it('groups one recommendation over its resources, with plain-text remediation and SOC2 control', () => {
    const rows = groupFindings(azureAssessmentsToFindings([
      assessment({}), assessment({ resourceId: VM_B, resourceName: 'vm-b' }),
    ]));
    expect(rows).toHaveLength(1);
    const row = rows[0];
    expect(row.title).toBe('Machines should have vulnerability findings resolved');
    expect(row.severity).toBe('HIGH');
    expect(row.category).toBe('Compute');
    expect(row.framework).toBe('SOC2');
    expect(row.controlId).toBe('CC7.1');
    expect(row.remediation).toBe('Open the Defender page.\nApply the fix.');
    expect(row.findings.map(f => f.resourceName)).toEqual(['vm-a', 'vm-b']);
    expect(row.findings[0].resourceType).toBe('Microsoft.Compute/virtualMachines');
  });

  it('keeps two resources with the same name in different resource groups apart', () => {
    const rows = groupFindings(azureAssessmentsToFindings([
      assessment({}),
      assessment({ resourceId: VM_A.replace('rg-a', 'rg-c'), resourceName: 'vm-a' }),
    ]));
    expect(rows[0].findings).toHaveLength(2);
  });

  it('does not let an em dash in a title split it', () => {
    const [f] = azureAssessmentsToFindings([assessment({ displayName: 'Storage \u2014 public access' })]);
    expect(groupFindings([f])[0].title).toBe('Storage - public access');
  });
});

describe('gcpFindingsToFindings', () => {
  const scc: GcpSecurityFinding = {
    resourceName: '//compute.googleapis.com/projects/p/global/firewalls/allow-all',
    category: 'OPEN_FIREWALL',
    description: 'Firewall rule allows ingress from 0.0.0.0/0.',
    severity: 'HIGH',
    complianceControl: 'SOC2 CC6.6',
  };
  const prowler: GcpSecurityFinding = {
    resourceName: 'my-bucket',
    category: 'CLOUDSTORAGE',
    description: 'Ensure that Cloud Storage bucket is not anonymously or publicly accessible',
    severity: 'CRITICAL',
    complianceControl: 'CIS 2.0 / 5.1',
  };

  it('titles an SCC finding by its type and keeps its explanation as the description', () => {
    const [row] = groupFindings(gcpFindingsToFindings([scc]));
    expect(row.title).toBe('Open firewall');
    expect(row.description).toBe('Firewall rule allows ingress from 0.0.0.0/0.');
    expect(row.category).toBe('Security Command Center');
    expect(row.framework).toBe('SOC2');
    expect(row.findings[0].resourceName).toBe('allow-all');
    expect(GCP_FINDINGS_CLOUD.learnMoreFor!(row)).toContain('#open_firewall');
  });

  it('titles a Prowler finding by its check, with the framework and control split out', () => {
    const [row] = groupFindings(gcpFindingsToFindings([prowler]));
    expect(row.title).toBe('Ensure that Cloud Storage bucket is not anonymously or publicly accessible');
    expect(row.category).toBe('Cloudstorage');
    expect(row.framework).toBe('CIS 2.0');
    expect(row.controlId).toBe('5.1');
  });

  it('drops an unspecified severity rather than showing it as a level', () => {
    const [f] = gcpFindingsToFindings([{ ...scc, severity: 'SEVERITY_UNSPECIFIED' as never }]);
    expect(groupFindings([f])[0].severity).toBeNull();
  });
});

describe('helpers', () => {
  it('humanizes Defender and SCC names', () => {
    expect(humanize('IdentityAndAccess')).toBe('Identity and access');
    expect(humanize('OPEN_FIREWALL')).toBe('Open firewall');
  });
  it('reads the ARM type, including a nested one', () => {
    expect(armResourceType(VM_A)).toBe('Microsoft.Compute/virtualMachines');
    expect(armResourceType(`/subscriptions/${SUB}/resourceGroups/r/providers/Microsoft.Sql/servers/s/databases/d`))
      .toBe('Microsoft.Sql/servers/databases');
    expect(armResourceType(`/subscriptions/${SUB}`)).toBe('Subscription');
  });
});

describe('SecurityFindingsTab on Azure', () => {
  const findings = azureAssessmentsToFindings([assessment({})]);

  it('uses the Azure labels and links, with no Mark fixed and no AWS CLI', async () => {
    render(
      <SecurityFindingsTab
        accountId={SUB}
        findings={findings}
        loading={false}
        error={null}
        scanning={false}
        onRunScan={vi.fn()}
        onRetry={vi.fn()}
        cloud={AZURE_FINDINGS_CLOUD}
        scanNote="Refreshed from Microsoft Defender daily"
        runLabel="Refresh"
        runningLabel="Refreshing…"
      />,
    );
    expect(screen.getByText('Refreshed from Microsoft Defender daily')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Refresh' })).toBeEnabled();

    const user = userEvent.setup();
    await user.click(screen.getByText('Machines should have vulnerability findings resolved'));
    const drawer = screen.getByRole('dialog', { name: 'Machines should have vulnerability findings resolved' });
    expect(within(drawer).getByText('Microsoft.Compute/virtualMachines')).toBeInTheDocument();
    expect(within(drawer).getByRole('link', { name: /Learn More/ }))
      .toHaveAttribute('href', expect.stringContaining('learn.microsoft.com'));

    await user.click(within(drawer).getByRole('tab', { name: 'Affected Resources' }));
    expect(within(drawer).queryByRole('button', { name: /Mark fixed/ })).toBeNull();
    expect(within(drawer).queryByRole('columnheader', { name: 'Actions' })).toBeNull();

    await user.click(within(drawer).getByRole('button', { name: 'vm-a' }));
    const resource = screen.getByRole('dialog', { name: 'vm-a' });
    expect(within(resource).getByText('Subscription')).toBeInTheDocument();
    expect(within(resource).getByRole('link', { name: /Go to Azure/ }))
      .toHaveAttribute('href', `https://portal.azure.com/#@/resource${VM_A}`);
    expect(within(resource).queryByText(/aws /i)).toBeNull();
  });
});
