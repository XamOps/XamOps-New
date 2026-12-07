import { describe, it, expect, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import WasteResourceGroup from '../WasteResourceGroup';
import type { WastedResource } from '../../../types/waste';

const row = (overrides: Partial<WastedResource>): WastedResource => ({
  resourceId: 'r-1',
  resourceName: 'r-1',
  resourceType: 'Elastic IP',
  region: 'us-east-1',
  reason: 'Unassociated EIP',
  monthlySavings: 10,
  ...overrides,
});

const renderGroup = (resource: WastedResource) =>
  render(
    <WasteResourceGroup
      serviceType={resource.resourceType}
      resources={[resource]}
      isOpen
      onToggle={vi.fn()}
      canDelete
      onDelete={vi.fn()}
    />,
  );

const deleteButton = () => screen.getByRole('button', { name: /delete/i, hidden: true });

describe('WasteResourceGroup recommendation-only findings', () => {
  it('keeps Delete for an ordinary finding', () => {
    renderGroup(row({}));
    expect(deleteButton()).toBeEnabled();
  });

  it.each([
    'EC2 Instance', 'RDS Instance', 'EKS Cluster', 'Auto Scaling Group',
    'S3 Bucket', 'DynamoDB Table', 'ECR Repository', 'ElastiCache Cluster',
    'EBS Volume', 'Snapshot', 'DB Snapshot',
  ])(
    'offers no Delete for %s, even without the flag',
    (resourceType) => {
      renderGroup(row({ resourceType }));
      expect(deleteButton()).toBeDisabled();
      expect(deleteButton()).toHaveAttribute('title', expect.stringContaining('Recommendation only'));
    },
  );

  it('offers no Delete for a flagged configuration finding', () => {
    const { container } = renderGroup(row({ resourceType: 'CloudWatch Log Group', advisoryOnly: true }));
    expect(within(container).getByRole('button', { name: /delete/i, hidden: true })).toBeDisabled();
  });
});
