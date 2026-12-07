import { describe, expect, it } from 'vitest';
import { isActionableAwsRecommendation } from './awsRightsizingFilter';

const row = (overrides: Partial<Parameters<typeof isActionableAwsRecommendation>[0]> = {}) => ({
  currentType: 'gp2 - 500GiB',
  recommendedType: 'gp3 - 500GiB',
  estimatedMonthlySavings: 10,
  recommendationReason: 'NotOptimized',
  ...overrides,
});

describe('isActionableAwsRecommendation', () => {
  it('keeps an EBS recommendation whose finding is NotOptimized', () => {
    expect(isActionableAwsRecommendation(row())).toBe(true);
  });

  it('keeps EC2 reason codes that mention provisioning', () => {
    expect(isActionableAwsRecommendation(row({
      currentType: 'm5.xlarge',
      recommendedType: 'm5.large',
      recommendationReason: 'CPUOverprovisioned, MemoryOverprovisioned',
    }))).toBe(true);
  });

  it('drops a row whose finding is exactly Optimized', () => {
    expect(isActionableAwsRecommendation(row({ recommendationReason: 'Optimized' }))).toBe(false);
    expect(isActionableAwsRecommendation(row({ recommendationReason: 'OPTIMIZED' }))).toBe(false);
  });

  it('drops no-change and zero-saving rows', () => {
    expect(isActionableAwsRecommendation(row({ recommendedType: 'gp2 - 500GiB' }))).toBe(false);
    expect(isActionableAwsRecommendation(row({ estimatedMonthlySavings: 0 }))).toBe(false);
    expect(isActionableAwsRecommendation(row({ recommendedType: null }))).toBe(false);
  });

  it('drops rows that say there is no recommendation', () => {
    expect(isActionableAwsRecommendation(row({ recommendationReason: 'No recommendation available' }))).toBe(false);
  });
});
