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
