import { describe, it, expect } from 'vitest';
import { disabledReason } from '../DetailPanel';

const accept = { label: 'Accept as baseline', kind: 'plan', planKind: 'ACCEPT_BASELINE', conversion: true } as const;
const config = {
  providers: { GCP: { enabled: true, conversionsEnabled: true }, AWS: { enabled: true, conversionsEnabled: true } },
} as never;

describe('disabledReason (D-23d-05)', () => {
  it('disables Accept as baseline on GCP, which has no such operation', () => {
    expect(disabledReason(accept as never, config, 'GCP')).toContain('not available for Google Cloud');
  });
  it('keeps Accept as baseline on AWS', () => {
    expect(disabledReason(accept as never, config, 'AWS')).toBeNull();
  });
});
