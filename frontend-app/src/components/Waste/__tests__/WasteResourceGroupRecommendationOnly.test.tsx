import { describe, it, expect, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import WasteResourceGroup from '../WasteResourceGroup';
import type { WastedResource } from '../../../types/waste';

const row = (resourceType: string): WastedResource => ({
  resourceId: 'r-1',
  resourceName: 'r-1',
  resourceType,
  region: 'us-east-1',
  reason: 'reason',
  monthlySavings: 10,
});

describe('WasteResourceGroup', () => {
  it.each(['EBS Volume', 'Elastic IP', 'EC2 Instance', 'S3 Bucket', 'Security Group', 'Auto Scaling Group'])(
    'shows a %s finding as a recommendation with no Delete',
    (resourceType) => {
      render(
        <WasteResourceGroup
          serviceType={resourceType}
          resources={[row(resourceType)]}
          isOpen
          onToggle={vi.fn()}
        />,
      );
      expect(screen.queryByRole('button', { name: /delete/i, hidden: true })).toBeNull();
      expect(screen.getByTitle(/Recommendation only/)).toBeInTheDocument();
    },
  );
});

describe('WasteResourceGroup unpriced finding', () => {
  it('explains that an unpriced resource still costs money and is left out of the totals', () => {
    render(
      <WasteResourceGroup
        serviceType="RDS Instance"
        resources={[{ ...row('RDS Instance'), monthlySavings: 0, savingsUnknown: true }]}
        isOpen
        onToggle={vi.fn()}
      />,
    );
    const badge = screen.getByTitle(/AWS lists no single price for it in this region/);
    expect(badge).toHaveTextContent('Unpriced');
    expect(badge.getAttribute('title')).toContain('left out of the totals');
  });
});

describe('WasteResourceGroup header total', () => {
  const unpriced = { ...row('RDS Instance'), resourceId: 'db-2', monthlySavings: 0, savingsUnknown: true };

  it('says Unpriced, not $0.00/mo, when every finding in the group is unpriced', () => {
    render(<WasteResourceGroup serviceType="RDS Instance" resources={[unpriced]} isOpen={false} onToggle={vi.fn()} />);
    expect(screen.queryByText('$0.00/mo')).toBeNull();
    expect(screen.getAllByText('Unpriced').length).toBeGreaterThan(0);
  });

  it('shows the priced total and how many findings it leaves out', () => {
    render(
      <WasteResourceGroup serviceType="RDS Instance" resources={[row('RDS Instance'), unpriced]} isOpen={false} onToggle={vi.fn()} />,
    );
    expect(screen.getByText('$10.00/mo')).toBeInTheDocument();
    expect(screen.getByText('+ 1 unpriced')).toBeInTheDocument();
  });
});

describe('WasteResourceGroup managed-service icons', () => {
  // The resource types the backend's managed-service and provisioned-service checks report.
  it.each([
    ['Redshift Cluster', 'mdi:warehouse'],
    ['OpenSearch Domain', 'mdi:text-search'],
    ['SageMaker Endpoint', 'mdi:brain'],
    ['MSK Cluster', 'mdi:apache-kafka'],
    ['DocumentDB Cluster', 'mdi:file-document-multiple'],
    ['Neptune Cluster', 'mdi:graph'],
    ['MemoryDB Cluster', 'mdi:memory'],
    ['EMR Cluster', 'mdi:cogs'],
    ['Capacity Reservation', 'mdi:calendar-lock'],
    ['Route 53 Resolver Endpoint', 'mdi:dns'],
    ['Network Firewall', 'mdi:wall-fire'],
    ['Classic Load Balancer', 'mdi:scale-balance'],
    ['VPC Endpoint', 'mdi:connection'],
    ['Transit Gateway Attachment', 'mdi:transit-connection-variant'],
    // ProvisionedServiceWasteChecks
    ['Amazon MQ Broker', 'mdi:message-processing-outline'],
    ['DMS Replication Instance', 'mdi:database-sync'],
    ['FSx File System', 'mdi:folder-network'],
    ['WorkSpace', 'mdi:monitor-account'],
    ['Transfer Family Server', 'mdi:file-swap'],
    ['Client VPN Endpoint', 'mdi:vpn'],
    ['Site-to-Site VPN Connection', 'mdi:lan-connect'],
    ['Global Accelerator', 'mdi:earth-arrow-right'],
    ['Dedicated Host', 'mdi:server-security'],
    ['Bedrock Provisioned Throughput', 'mdi:robot-outline'],
    ['SageMaker Notebook Instance', 'mdi:notebook-outline'],
    ['Elastic Beanstalk Environment', 'mdi:sprout'],
    ['Lightsail Instance', 'mdi:sail-boat'],
    ['Lightsail Static IP', 'mdi:ip-outline'],
    ['Lightsail Disk', 'mdi:harddisk'],
    ['Secrets Manager Secret', 'mdi:shield-key-outline'],
    ['KMS Key', 'mdi:key-variant'],
    ['CloudWatch Alarm', 'mdi:bell-sleep-outline'],
    ['S3 Multipart Uploads', 'mdi:file-upload-outline'],
    ['Backup Recovery Points', 'mdi:backup-restore'],
  ])('shows a %s group with its own icon, as a recommendation', (resourceType, icon) => {
    const { container } = render(
      <WasteResourceGroup serviceType={resourceType} resources={[row(resourceType)]} isOpen onToggle={vi.fn()} />,
    );
    expect(container.querySelector(`svg[data-icon="${icon}"]`)).not.toBeNull();
    expect(container.querySelector('svg[data-icon="mdi:cube-outline"]')).toBeNull();
    expect(screen.getByTitle(/Recommendation only/)).toBeInTheDocument();
  });
});
