/**
 * Which Compute Optimizer rows the AWS Rightsizing table shows.
 *
 * The backend sets an EBS row's reason to the Compute Optimizer finding, and the only finding
 * an EBS recommendation can carry is `NotOptimized`. The previous substring test
 * (`reason.includes('optimized')`) matched that, so every EBS recommendation was dropped. A
 * reason is "already optimized" only when one of its comma-separated codes is exactly
 * `Optimized`.
 */
export interface AwsRightsizingRow {
  currentType?: string | null;
  recommendedType?: string | null;
  estimatedMonthlySavings: number;
  recommendationReason?: string | null;
}

function hasOptimizedCode(text: string): boolean {
  return text
    .split(',')
    .map(code => code.trim().toLowerCase())
    .some(code => code === 'optimized');
}

export function isActionableAwsRecommendation(rec: AwsRightsizingRow): boolean {
  // Drop "no-change" rows: AWS sometimes returns the current type as the best
  // option with $0 savings (e.g. "t4g.small -> t4g.small / $0.00").
  if (!rec.recommendedType || !rec.currentType) return false;
  if (rec.recommendedType.trim().toLowerCase() === rec.currentType.trim().toLowerCase()) return false;
  if (!(rec.estimatedMonthlySavings > 0)) return false;

  if (hasOptimizedCode(rec.recommendedType)) return false;

  if (rec.recommendationReason) {
    if (hasOptimizedCode(rec.recommendationReason)) return false;
    if (rec.recommendationReason.toLowerCase().includes('no recommendation')) return false;
  }
  return true;
}
