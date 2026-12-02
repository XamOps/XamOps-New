/**
 * XamOps Demo Mock Data  (ROLE_XAMOPS)
 */

import type { Account } from '../types/account';
import type { Budget } from '../types/finops';
import type { FlexComputeCapacity } from '../types/flexCompute';
import type { ResourceChange, ResourceLineChange, DailyCost } from '../api/curInsightsApi';

// ─── /api/xamops/account-manager/accounts ────────────────────────────────────
export const demoAccounts: Account[] = [
  { id: 'demo-aws-001', dbId: 9001, name: 'Xammer Production',  provider: 'AWS',   status: 'CONNECTED', access: 'read-write', grafanaIp: 'play.grafana.org', grafanaDashboardUid: '000000012', grafanaDashboardSlug: 'grafana-play-home' },
  { id: 'demo-aws-002', dbId: 9002, name: 'Xammer Staging',     provider: 'AWS',   status: 'CONNECTED', access: 'read-only' },
  { id: 'demo-gcp-001', dbId: 9101, name: 'GCP Analytics',      provider: 'GCP',   status: 'CONNECTED' },
  { id: 'demo-azure-001', name: 'Azure Enterprise', provider: 'Azure', status: 'CONNECTED' },
];

// ─── /api/xamops/dashboard/granular/kpi ──────────────────────────────────────
export const demoGranularKPI = {
  accountId: 'demo-aws-001',
  lastUpdated: new Date().toISOString(),
  selectedAccount: {
    kpi: {
      mtdSpend: 18420.75,
      forecastedSpend: 24800.00,
      lastMonthSpend: 116101.00,
      potentialSavings: 3150.50,
    },
  },
};

// ─── /api/xamops/dashboard/granular/inventory ────────────────────────────────
export const demoGranularInventory = {
  accountId: 'demo-aws-001',
  selectedAccount: {
    resourceInventory: {
      ec2Count: 94,
      s3Count: 48,
      rdsCount: 22,
      vpcCount: 8,
      lambdaCount: 34,
      ebsCount: 67,
      route53Count: 12,
      loadBalancerCount: 6,
      ecsCount: 9,
      eksCount: 3,
      lightsailCount: 0,
      amplifyCount: 2,
    },
  },
};

// ─── /api/xamops/dashboard/granular/map ──────────────────────────────────────
export const demoGranularMap = {
  accountId: 'demo-aws-001',
  selectedAccount: {
    regionStatus: [
      { regionId: 'us-east-1',    latitude: 38.89,  longitude: -77.03, status: 'ACTIVE',      regionName: 'US East (N. Virginia)',  resourceCount: 142 },
      { regionId: 'eu-west-1',    latitude: 53.35,  longitude: -6.26,  status: 'ACTIVE',      regionName: 'Europe (Ireland)',       resourceCount: 86 },
      { regionId: 'ap-south-1',   latitude: 19.07,  longitude: 72.87,  status: 'SEMI_ACTIVE',  regionName: 'Asia Pacific (Mumbai)',  resourceCount: 54 },
      { regionId: 'us-west-2',    latitude: 45.52,  longitude: -122.67, status: 'SUSTAINABLE', regionName: 'US West (Oregon)',       resourceCount: 30 },
    ],
  },
};

// ─── /api/xamops/dashboard/granular/cost ─────────────────────────────────────
export const demoGranularCost = {
  accountId: 'demo-aws-001',
  selectedAccount: {
    costHistory: {
      labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'],
      costs:  [14200, 16800, 15400, 17900, 116101, 18420],
      anomalies: [false, false, false, false, false, false],
    },
    billingSummary: {
      totalCost: 18420.75,
      services: [
        { serviceName: 'EC2',         cost: 7840.00, percentage: 42.6 },
        { serviceName: 'RDS',         cost: 3680.50, percentage: 20.0 },
        { serviceName: 'S3',          cost: 1920.25, percentage: 10.4 },
        { serviceName: 'Lambda',      cost: 1240.00, percentage: 6.7  },
        { serviceName: 'CloudFront',  cost: 840.00,  percentage: 4.6  },
        { serviceName: 'Others',      cost: 2900.00, percentage: 15.7 },
      ],
    },
  },
};

// ─── /api/xamops/dashboard/granular/optimization ─────────────────────────────
export const demoGranularOptimization = {
  accountId: 'demo-aws-001',
  selectedAccount: {
    optimizationSummary: {
      totalRecommendations: 12,
      totalPotentialSavings: 3150.50,
      potentialMonthlySavings: 3150.50,
      criticalAlerts: 3,
      criticalAlertsCount: 3,
      ec2RecommendationCount: 5,
      ebsRecommendationCount: 4,
      lambdaRecommendationCount: 3,
    },
    costAnomalies: [],
    ec2Recommendations: [
      { instanceId: 'i-0abc1001', instanceType: 't3.large',   currentCost: 140.00, recommendedType: 't3.medium',  estimatedSavings: 70.00,  reason: 'Low CPU utilisation (<10% avg)' },
      { instanceId: 'i-0abc1002', instanceType: 'm5.xlarge',  currentCost: 320.00, recommendedType: 'm5.large',   estimatedSavings: 160.00, reason: 'Consistently under-utilised memory' },
      { instanceId: 'i-0abc1003', instanceType: 'r5.2xlarge', currentCost: 580.00, recommendedType: 'r5.xlarge',  estimatedSavings: 290.00, reason: 'Memory < 40% for 30 days' },
    ],
    ebsRecommendations: [
      { volumeId: 'vol-0def2001', volumeType: 'gp2', size: 500, currentCost: 50.00,  recommendation: 'Upgrade to gp3 for lower cost',   estimatedSavings: 15.00 },
      { volumeId: 'vol-0def2002', volumeType: 'gp2', size: 200, currentCost: 20.00,  recommendation: 'Delete — unattached for 60 days',   estimatedSavings: 20.00 },
    ],
    lambdaRecommendations: [
      { functionName: 'data-processor',  currentMemory: 1024, recommendedMemory: 512, currentCost: 48.00, estimatedSavings: 22.00, reason: 'Memory utilisation < 30%' },
    ],
  },
};

// ─── /api/xamops/dashboard/data/multi-account ────────────────────────────────
export const demoMultiAccountDashboard = {
  accounts: [
    {
      accountId: 'demo-aws-001',
      accountName: 'Xammer Production',
      provider: 'AWS',
      kpi: { mtdSpend: 12340.50, forecastedSpend: 16500.00, lastMonthSpend: 116101.00, potentialSavings: 2100.00 },
      resourceInventory: { ec2Count: 62, s3Count: 32, rdsCount: 14, vpcCount: 5, lambdaCount: 22, ebsCount: 44, route53Count: 8, loadBalancerCount: 4, ecsCount: 6, eksCount: 2, lightsailCount: 0, amplifyCount: 1 },
      regionStatus: demoGranularMap.selectedAccount.regionStatus,
      costHistory: { labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'], costs: [8900, 10200, 9600, 11100, 10200, 12340], anomalies: [false, false, false, false, false, false] },
      optimization: { summary: { totalRecommendations: 8, totalPotentialSavings: 2100, criticalAlerts: 2, ec2RecommendationCount: 3, ebsRecommendationCount: 3, lambdaRecommendationCount: 2 }, anomalies: [], ec2Recommendations: [], ebsRecommendations: [], lambdaRecommendations: [] },
      billingSummary: { totalCost: 12340.50, services: [{ serviceName: 'EC2', cost: 5200, percentage: 42.1 }, { serviceName: 'RDS', cost: 2400, percentage: 19.4 }] },
      lastUpdated: new Date().toISOString(),
    },
    {
      accountId: 'demo-aws-002',
      accountName: 'Xammer Staging',
      provider: 'AWS',
      kpi: { mtdSpend: 6080.25, forecastedSpend: 8300.00, lastMonthSpend: 116101.00, potentialSavings: 1050.50 },
      resourceInventory: { ec2Count: 32, s3Count: 16, rdsCount: 8, vpcCount: 3, lambdaCount: 12, ebsCount: 23, route53Count: 4, loadBalancerCount: 2, ecsCount: 3, eksCount: 1, lightsailCount: 0, amplifyCount: 1 },
      regionStatus: [],
      costHistory: { labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'], costs: [5300, 6600, 5800, 6800, 6140, 6080], anomalies: [false, false, false, false, false, false] },
      optimization: { summary: { totalRecommendations: 4, totalPotentialSavings: 1050, criticalAlerts: 1, ec2RecommendationCount: 2, ebsRecommendationCount: 1, lambdaRecommendationCount: 1 }, anomalies: [], ec2Recommendations: [], ebsRecommendations: [], lambdaRecommendations: [] },
      billingSummary: { totalCost: 6080.25, services: [{ serviceName: 'EC2', cost: 2640, percentage: 43.4 }, { serviceName: 'RDS', cost: 1280, percentage: 21.0 }] },
      lastUpdated: new Date().toISOString(),
    },
  ],
  aggregated: {
    accountId: 'all',
    accountName: 'All Accounts',
    provider: 'AWS',
    kpi: { mtdSpend: 18420.75, forecastedSpend: 24800.00, lastMonthSpend: 116101.00, potentialSavings: 3150.50 },
    resourceInventory: { ec2Count: 94, s3Count: 48, rdsCount: 22, vpcCount: 8, lambdaCount: 34, ebsCount: 67, route53Count: 12, loadBalancerCount: 6, ecsCount: 9, eksCount: 3, lightsailCount: 0, amplifyCount: 2 },
    regionStatus: demoGranularMap.selectedAccount.regionStatus,
    costHistory: { labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'], costs: [14200, 16800, 15400, 17900, 116101, 18420], anomalies: [false, false, false, false, false, false] },
    optimization: { summary: { totalRecommendations: 12, totalPotentialSavings: 3150, criticalAlerts: 3, ec2RecommendationCount: 5, ebsRecommendationCount: 4, lambdaRecommendationCount: 3 }, anomalies: [], ec2Recommendations: [], ebsRecommendations: [], lambdaRecommendations: [] },
    billingSummary: { totalCost: 18420.75, services: [{ serviceName: 'EC2', cost: 7840, percentage: 42.6 }, { serviceName: 'RDS', cost: 3680, percentage: 20.0 }, { serviceName: 'S3', cost: 1920, percentage: 10.4 }] },
    lastUpdated: new Date().toISOString(),
  },
};

// ─── /api/xamops/dashboard/layout ────────────────────────────────────────────
// These ids must match the top-level widgets rendered by pages/Dashboard.tsx,
// in the order the demo should present them — KPI row first, as on a real
// account. useLayout ignores an order that no longer names every widget on
// screen, so a stale list here silently falls back to the default order.
export const demoDashboardLayout = {
  widgetOrder: [
    'widget-kpi',
    'widget-summary-cards',
    'widget-insights',
    'widget-services',
    'widget-costs',
  ],
};

// ─── /api/xamops/dashboard/unified/summary ───────────────────────────────────
export const demoUnifiedSummary = {
  selectedAccount: { awsAccountCount: 2, gcpAccountCount: 1, azureAccountCount: 1 },
};

// /api/xamops/dashboard/unified/{aws,gcp,azure} and the Technical ticket count are derived from
// the per-page fixtures — see "Unified Command Center" at the end of this file.

export const demoHealth = { status: 'healthy' };

// ─── /api/xamops/costs/breakdown ─────────────────────────────────────────────
export const demoCostBreakdown = [
  { name: 'EC2',                  amount: 7840.00 },
  { name: 'RDS',                  amount: 3680.50 },
  { name: 'S3',                   amount: 1920.25 },
  { name: 'Lambda',               amount: 1240.00 },
  { name: 'CloudFront',           amount: 840.00  },
  { name: 'ElastiCache',          amount: 620.00  },
  { name: 'EKS',                  amount: 580.00  },
  { name: 'CloudWatch',           amount: 380.00  },
  { name: 'Route 53',             amount: 180.00  },
  { name: 'Data Transfer',        amount: 1140.00 },
];

// ─── /api/xamops/costs/historical-trend ──────────────────────────────────────
export const demoCostHistoricalTrend = {
  labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'],
  costs:  [14200, 16800, 15400, 17900, 116101, 18420],
};

// ─── /api/xamops/forecast/cost ───────────────────────────────────────────────
export const demoCostForecast = {
  status: 'success',
  forecast: {
    dates: ['2026-05-01', '2026-05-08', '2026-05-15', '2026-05-22', '2026-05-29', '2026-06-05'],
    predictions:  [4800, 5100, 5400, 5200, 5600, 5800],
    upperBounds:  [5200, 5500, 5900, 5700, 6100, 6300],
    lowerBounds:  [4400, 4700, 4900, 4700, 5100, 5300],
  },
};

// ─── /api/xamops/waste ────────────────────────────────────────────────────────
// WastedResource[] — matches the type in src/types/waste.ts
export const demoWasteData = [
  { resourceId: 'i-0abc1003', resourceName: 'prod-idle-01',   resourceType: 'EC2 Instance', region: 'us-east-1',  reason: 'Low CPU utilisation (<5%)',      monthlySavings: 420  },
  { resourceId: 'snap-0def4001', resourceName: 'db-backup-jan', resourceType: 'Snapshot',    region: 'us-east-1',  reason: 'Orphaned snapshot',               monthlySavings: 18   },
  { resourceId: 'vol-0ghi7001', resourceName: 'data-volume-01', resourceType: 'EBS Volume',  region: 'eu-west-1',  reason: 'Unattached EBS volume',           monthlySavings: 65   },
  { resourceId: 'eip-0jkl0001', resourceName: '52.23.145.67',  resourceType: 'Elastic IP',  region: 'us-west-2',  reason: 'Unassociated Elastic IP',         monthlySavings: 3.6  },
  { resourceId: 'i-0abc1004', resourceName: 'staging-web-02',  resourceType: 'EC2 Instance', region: 'ap-south-1', reason: 'Stopped instance (30+ days)',     monthlySavings: 280  },
];

// /api/xamops/security/findings — hook does Array.isArray(data) ? data : (data.findings || data)
// SecurityFinding type: resourceId, region, category, severity, description
export const demoSecurityData = [
  { resourceId: 's3-xammer-prod-001', region: 'us-east-1', category: 'Storage',  severity: 'CRITICAL', description: 'S3 bucket public access enabled',        complianceFramework: 'CIS', controlId: '2.1.5' },
  { resourceId: 'iam-policy-001',     region: 'us-east-1', category: 'Identity', severity: 'HIGH',     description: 'MFA not enabled on IAM user',            complianceFramework: 'CIS', controlId: '1.5'   },
  { resourceId: 'iam-key-002',        region: 'us-east-1', category: 'Identity', severity: 'MEDIUM',   description: 'Unused IAM access key older than 90 days',complianceFramework: 'CIS', controlId: '1.14'  },
  { resourceId: 'sg-0abc1001',        region: 'eu-west-1', category: 'Network',  severity: 'HIGH',     description: 'Security group allows 0.0.0.0/0 on SSH',  complianceFramework: 'CIS', controlId: '5.2'   },
  { resourceId: 'rds-xammer-001',     region: 'us-east-1', category: 'Database', severity: 'MEDIUM',   description: 'RDS instance not encrypted at rest',       complianceFramework: 'CIS', controlId: '2.3.1' },
  { resourceId: 'ec2-prod-web-01',    region: 'ap-south-1',category: 'Compute',  severity: 'LOW',      description: 'EC2 instance using IMDSv1',                complianceFramework: 'CIS', controlId: '5.6'   },
];

// /api/xamops/rightsizing/recommendations — AWSRecommendation[] (hook does Array.isArray check)
export const demoRightsizingData = [
  { resourceId: 'i-0abc1001', instanceName: 'prod-web-01',  service: 'EC2', currentType: 't3.large',   recommendedType: 't3.medium',  currentMonthlyCost: 840,  recommendedMonthlyCost: 420,  estimatedMonthlySavings: 420,  recommendationReason: 'CPU utilisation below 15% over 14 days', region: 'us-east-1' },
  { resourceId: 'i-0abc1002', instanceName: 'prod-api-01',  service: 'EC2', currentType: 'm5.xlarge',  recommendedType: 'm5.large',   currentMonthlyCost: 1360, recommendedMonthlyCost: 680,  estimatedMonthlySavings: 680,  recommendationReason: 'Average CPU < 20%, memory headroom available', region: 'us-east-1' },
  { resourceId: 'i-0abc1003', instanceName: 'prod-db-01',   service: 'EC2', currentType: 'r5.2xlarge', recommendedType: 'r5.xlarge',  currentMonthlyCost: 3480, recommendedMonthlyCost: 1740, estimatedMonthlySavings: 1740, recommendationReason: 'Memory utilisation consistently below 45%', region: 'eu-west-1' },
];

// ─── /api/xamops/optimization/rightsizing/live — XamOpsRecommendation[] ──────
// The "XamAi Recommendations" tab on the Rightsizing page. This endpoint had no demo route, so
// it fell to the generic `/api/xamops/optimization` catch-all that answers `[]`, and the tab
// rendered its "No XamAi Recommendations / Could not load custom recommendations" empty state.
//
// This is deliberately a DIFFERENT analysis from the AWS tab, not a relabelling of it:
//   • It reaches instances AWS Cost Optimization Hub leaves out (worker/cache/monitoring nodes),
//     and skips prod-db-01 — which the AWS tab already covers — so the two tabs don't duplicate.
//   • Every row proposes BOTH an Intel (x86) and an AMD/Graviton option, which is the
//     cross-architecture angle the table's subheader advertises. The arm64 column on an x86
//     instance is flagged requiresArchitectureMigration and marked not-applicable with a reason,
//     because it needs a rebuilt AMI and can't be applied in place.
//
// Field/format contract the table (XamOpsRecommendationsTable) enforces:
//   • intelRecommendation / amdRecommendation are "<type> (<util line>)" — the table splits on
//     the first '(' to get the instance type the Apply button sends, so the prefix must be a
//     real type and must differ from currentInstance.
//   • The Savings column prefers estimatedMonthlySavings (a number) and shows "Unknown" when
//     savingsUnknown is true; a priced figure must equal currentMonthlyCost minus the cheapest
//     APPLICABLE option, since a blocked column is not a realizable saving.
//   • Instances are named from the CloudList EC2 estate (demoCloudlistServices) so the ids,
//     names, regions and current types all agree with what CloudList reports.

interface XamAiSeed {
  instanceId: string;
  instanceName: string;
  currentInstance: string;
  region: string;
  currentUtil: string;        // shown under the current type
  loadRange: string;
  projectedMaxUtil: string;
  reason: string;
  intelType: string;
  intelUtil: string;
  amdType: string;
  amdUtil: string;
  currentMonthlyCost: number | null;
  intelMonthlyCost: number | null;
  amdMonthlyCost: number | null;
  /** Set when the AMD/Graviton option crosses x86 -> arm64 and cannot be applied in place. */
  amdMigration?: boolean;
}

// us-east-1 on-demand monthly rates (730h) used across the seeds, so the arithmetic is checkable.
const XAMAI_SEEDS: XamAiSeed[] = [
  // Covered by the AWS tab too (prod-web-01) — but XamAi reaches a cheaper cross-family target.
  { instanceId: 'i-0abc1001', instanceName: 'prod-web-01',    currentInstance: 't3.large',   region: 'us-east-1', currentUtil: 'CPU 12%', loadRange: '8–18%',  projectedMaxUtil: '34%', reason: 'Sustained low CPU with burst headroom — a smaller current-gen or Graviton node holds the same peak',
    intelType: 'c6i.large',  intelUtil: 'proj. 31% CPU', amdType: 'c7g.large',  amdUtil: 'proj. 29% CPU', currentMonthlyCost: 60.74, intelMonthlyCost: 50.37, amdMonthlyCost: 41.23, amdMigration: true },
  // AWS-only estate reaches these next three; the AWS tab does not.
  { instanceId: 'i-0abc1005', instanceName: 'prod-worker-01', currentInstance: 'c5.2xlarge', region: 'us-east-1', currentUtil: 'CPU 38%', loadRange: '22–54%', projectedMaxUtil: '61%', reason: 'Batch worker peaks well below provisioned vCPU — one size down absorbs the peak',
    intelType: 'c6i.xlarge', intelUtil: 'proj. 58% CPU', amdType: 'c7g.xlarge', amdUtil: 'proj. 55% CPU', currentMonthlyCost: 248.20, intelMonthlyCost: 124.10, amdMonthlyCost: 99.28, amdMigration: true },
  { instanceId: 'i-0abc1006', instanceName: 'prod-worker-02', currentInstance: 'c5.2xlarge', region: 'us-east-1', currentUtil: 'CPU 41%', loadRange: '25–57%', projectedMaxUtil: '64%', reason: 'Same workload profile as prod-worker-01 — downsize keeps peak under 70%',
    intelType: 'c6i.xlarge', intelUtil: 'proj. 61% CPU', amdType: 'c7g.xlarge', amdUtil: 'proj. 58% CPU', currentMonthlyCost: 248.20, intelMonthlyCost: 124.10, amdMonthlyCost: 99.28, amdMigration: true },
  { instanceId: 'i-0abc1010', instanceName: 'prod-monitoring',currentInstance: 'm5.large',   region: 'us-east-1', currentUtil: 'CPU 9%',  loadRange: '5–16%',  projectedMaxUtil: '28%', reason: 'Monitoring agent is memory-light and CPU-idle — a burstable node fits the duty cycle',
    intelType: 't3.medium',  intelUtil: 'proj. 27% CPU', amdType: 't4g.medium', amdUtil: 'proj. 25% CPU', currentMonthlyCost: 70.08, intelMonthlyCost: 30.37, amdMonthlyCost: 24.31, amdMigration: true },
  // eu-west-1 instance — a current-gen in-place swap (no migration), both columns applicable.
  { instanceId: 'i-0abc1008', instanceName: 'eu-web-01',      currentInstance: 't3.large',   region: 'eu-west-1', currentUtil: 'CPU 17%', loadRange: '10–24%', projectedMaxUtil: '39%', reason: 'Current-gen swap holds the peak at a lower rate without changing architecture',
    intelType: 't3.medium',  intelUtil: 'proj. 38% CPU', amdType: 't4g.medium', amdUtil: 'proj. 35% CPU', currentMonthlyCost: 66.87, intelMonthlyCost: 33.43, amdMonthlyCost: 26.75, amdMigration: true },
  // A row nothing could be priced in-region — exercises the savingsUnknown branch.
  { instanceId: 'i-0abc1007', instanceName: 'prod-db-proxy',  currentInstance: 'r5.2xlarge', region: 'us-east-1', currentUtil: 'CPU 22%', loadRange: '14–33%', projectedMaxUtil: '47%', reason: 'Memory-bound proxy — a memory-optimised downsize is indicated, but live pricing was unavailable in this region',
    intelType: 'r6i.xlarge', intelUtil: 'proj. 45% CPU', amdType: 'r7g.xlarge', amdUtil: 'proj. 43% CPU', currentMonthlyCost: null, intelMonthlyCost: null, amdMonthlyCost: null },
];

export const demoXamOpsRightsizing = XAMAI_SEEDS.map((s) => {
  const priced = s.currentMonthlyCost != null;
  // Best realizable saving: the AMD column is blocked on an x86 instance (needs an AMI rebuild),
  // so only the Intel option counts toward the figure even though AMD is cheaper on paper.
  const amdApplicable = !s.amdMigration;
  const candidates = priced
    ? [s.intelMonthlyCost!, amdApplicable ? s.amdMonthlyCost! : Infinity]
    : [];
  const bestCost = candidates.length ? Math.min(...candidates) : null;
  const estimatedMonthlySavings = priced && bestCost != null
    ? +(s.currentMonthlyCost! - bestCost).toFixed(2)
    : undefined;

  return {
    instanceId: s.instanceId,
    instanceName: s.instanceName,
    currentInstance: s.currentInstance,
    currentUtilization: s.currentUtil,
    loadRange: s.loadRange,
    intelRecommendation: `${s.intelType} (${s.intelUtil})`,
    amdRecommendation: `${s.amdType} (${s.amdUtil})`,
    projectedMaxUtil: s.projectedMaxUtil,
    approxCostSavings: priced ? `~${Math.round((estimatedMonthlySavings! / s.currentMonthlyCost!) * 100)}% lower` : 'see analysis',
    reason: s.reason,
    region: s.region,
    currentMonthlyCost: s.currentMonthlyCost,
    intelMonthlyCost: s.intelMonthlyCost,
    amdMonthlyCost: s.amdMonthlyCost,
    estimatedMonthlySavings,
    savingsUnknown: !priced,
    intelApplicable: true,
    intelBlockedReason: null,
    amdApplicable,
    amdBlockedReason: amdApplicable
      ? null
      : 'Crosses x86 → arm64 (Graviton). Needs an arm64 AMI rebuilt and tested before it can be applied in place.',
    requiresArchitectureMigration: Boolean(s.amdMigration),
  };
});

// ─── /api/xamops/metrics/insights ────────────────────────────────────────────
// PerformanceInsight[] — matches src/types/performance.ts PerformanceInsight interface
export const demoPerformanceInsights = [
  { id: 'pi-001', insight: 'High CPU Utilization', description: '3 EC2 instances with sustained CPU > 85%', severity: 'CRITICAL' as const, category: 'PERFORMANCE' as const, account: 'Xammer Production', quantity: 3, resourceType: 'EC2', resourceId: 'i-0abc1001', recommendation: 'Scale up instance type or optimise workload', potentialSavings: 0, region: 'us-east-1', createdDate: '2026-04-28' },
  { id: 'pi-002', insight: 'Memory Pressure Detected', description: 'RDS instance memory consistently above 90%', severity: 'CRITICAL' as const, category: 'PERFORMANCE' as const, account: 'Xammer Production', quantity: 1, resourceType: 'RDS', resourceId: 'rds-xammer-001', recommendation: 'Upgrade to a higher memory instance class', potentialSavings: 0, region: 'us-east-1', createdDate: '2026-04-27' },
  { id: 'pi-003', insight: 'Idle EC2 Instances', description: '2 instances with CPU < 5% for 14 days', severity: 'WARNING' as const, category: 'COST' as const, account: 'Xammer Staging', quantity: 2, resourceType: 'EC2', resourceId: 'i-0abc1003', recommendation: 'Stop or terminate idle instances to reduce costs', potentialSavings: 420, region: 'eu-west-1', createdDate: '2026-04-26' },
  { id: 'pi-004', insight: 'Unencrypted EBS Volumes', description: '4 EBS volumes without encryption enabled', severity: 'WARNING' as const, category: 'SECURITY' as const, account: 'Xammer Production', quantity: 4, resourceType: 'EBS', recommendation: 'Enable EBS encryption for data-at-rest protection', potentialSavings: 0, region: 'us-east-1', createdDate: '2026-04-25' },
  { id: 'pi-005', insight: 'Missing Resource Tags', description: '23 resources lack required cost allocation tags', severity: 'WARNING' as const, category: 'BEST_PRACTICE' as const, account: 'Xammer Production', quantity: 23, recommendation: 'Apply Environment, Owner, and Project tags consistently', potentialSavings: 0, region: 'us-east-1', createdDate: '2026-04-24' },
  { id: 'pi-006', insight: 'gp2 Volumes Should be gp3', description: '6 gp2 volumes can be upgraded to gp3 for cost savings', severity: 'WEAK_WARNING' as const, category: 'COST' as const, account: 'Xammer Staging', quantity: 6, resourceType: 'EBS', recommendation: 'Migrate gp2 volumes to gp3 for 20% cost reduction', potentialSavings: 84, region: 'us-east-1', createdDate: '2026-04-23' },
];

// PerformanceSummary — matches src/types/performance.ts PerformanceSummary interface
export const demoPerformanceSummary = {
  performanceScore: 72,
  totalInsights: 6,
  critical: 2,
  warning: 3,
  weakWarning: 1,
};

// Keep old name for any remaining imports
export const demoPerformanceData = demoPerformanceInsights;

// ─── /api/xamops/cloudguard/alerts ───────────────────────────────────────────
// AlertsResponse shape: {alerts: Alert[], errors: AlertError[], metadata: AlertsMetadata}
// Each Alert must have: id, service, type ('QUOTA'|'ANOMALY'|'SECURITY'), name, usage, description, region, limit? (for QUOTA)
export const demoAlertsData = {
  alerts: [
    { id: 'qa-001', service: 'EC2', type: 'QUOTA', name: 'Running On-Demand Standard Instances', limit: 100, usage: 94, description: 'vCPU quota at 94% — approaching service limit', region: 'us-east-1' },
    { id: 'qa-002', service: 'VPC', type: 'QUOTA', name: 'VPCs per Region', limit: 5, usage: 4, description: 'VPC count at 80% of regional limit', region: 'us-east-1' },
    { id: 'qa-003', service: 'RDS', type: 'QUOTA', name: 'DB Instances', limit: 40, usage: 22, description: 'RDS instance count within normal range', region: 'us-east-1' },
    { id: 'an-001', service: 'EC2', type: 'ANOMALY', name: 'EC2 Cost Spike', usage: 0, description: 'EC2 spend increased 42% vs prior week — possible runaway instance', region: 'us-east-1' },
    { id: 'an-002', service: 'S3', type: 'ANOMALY', name: 'S3 Data Transfer Anomaly', usage: 0, description: 'Unusual outbound data transfer from S3 bucket xammer-prod-assets', region: 'eu-west-1' },
  ],
  errors: [],
  metadata: {
    totalServices: 3,
    successfulServices: 3,
    failedServices: 0,
    cacheHit: false,
    fetchDuration: 1240,
  },
};

// ─── /api/xamops/aiops/* ──────────────────────────────────────────────────────
// LlmKpis
export const demoAIOpsKpis = {
  totalSpend: 1284.60,
  requestsToday: 4820,
  requestsThisMonth: 142600,
  todayVsYesterdayPct: 8.4,
  monthVsLastMonthPct: 12.1,
  inputTokens: 84200000,
  outputTokens: 21400000,
  avgLatencyMs: 842,
};

// AllTimeMetrics
export const demoAIOpsAllTimeMetrics = {
  allTimeCost: 6420.80,
  allTimeTokens: 480000000,
  allTimeRequests: 820400,
};

// CostTrend
export const demoAIOpsAdminCostTrend = {
  labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'],
  costs:  [680, 820, 940, 1020, 1140, 1285],
};

// ProviderCostBreakdown[]
export const demoAIOpsProviderBreakdown = [
  { provider: 'OPENAI',    cost: 620.40, requestCount: 68400 },
  { provider: 'ANTHROPIC', cost: 482.20, requestCount: 41200 },
  { provider: 'GEMINI',    cost: 182.00, requestCount: 33000 },
];

// ModelUsageStat[]
export const demoAIOpsModelUsage = [
  { model: 'gpt-4o',              provider: 'OPENAI',    requests: 42000, totalTokens: 62400000, cost: 480.20, avgLatencyMs: 1240 },
  { model: 'gpt-4o-mini',        provider: 'OPENAI',    requests: 26400, totalTokens: 21000000, cost: 140.20, avgLatencyMs: 620  },
  { model: 'claude-sonnet-4-6',  provider: 'ANTHROPIC', requests: 28000, totalTokens: 38200000, cost: 342.80, avgLatencyMs: 980  },
  { model: 'claude-haiku-4-5',   provider: 'ANTHROPIC', requests: 13200, totalTokens: 12400000, cost: 139.40, avgLatencyMs: 420  },
  { model: 'gemini-2.0-flash',   provider: 'GEMINI',    requests: 33000, totalTokens: 18400000, cost: 182.00, avgLatencyMs: 540  },
];

// CostAnomaly[]
export const demoAIOpsAnomalies = [
  { date: '2026-04-18', provider: 'OPENAI',    actualCost: 84.20, expectedCost: 42.10, deviationPct: 100.0, severity: 'CRITICAL' as const },
  { date: '2026-04-22', provider: 'ANTHROPIC', actualCost: 52.40, expectedCost: 38.20, deviationPct: 37.2,  severity: 'WARNING'  as const },
];

// LlmProviderConfig[] — empty so page shows "Add Provider" state, no crash
export const demoAIOpsProviders = [
  { id: 1, provider: 'OPENAI',    displayName: 'OpenAI GPT-4o',      status: 'ACTIVE',   proxyBaseUrl: 'https://api.openai.com',         trackingToken: 'xm-demo-openai-001',    createdAt: '2026-01-10T09:00:00Z' },
  { id: 2, provider: 'ANTHROPIC', displayName: 'Anthropic Claude',   status: 'ACTIVE',   proxyBaseUrl: 'https://api.anthropic.com',       trackingToken: 'xm-demo-anthropic-001', createdAt: '2026-01-12T11:00:00Z' },
  { id: 3, provider: 'GEMINI',    displayName: 'Google Gemini Flash', status: 'ACTIVE',  proxyBaseUrl: 'https://generativelanguage.googleapis.com', trackingToken: 'xm-demo-gemini-001', createdAt: '2026-02-01T08:00:00Z' },
];

// ─── /api/xamops/finops/* sub-paths ──────────────────────────────────────────
// billing-summary: Array<{ serviceName, monthToDateCost }>
export const demoFinOpsBillingSummary = [
  { serviceName: 'EC2',           monthToDateCost: 7840.00 },
  { serviceName: 'RDS',           monthToDateCost: 3680.50 },
  { serviceName: 'S3',            monthToDateCost: 1920.25 },
  { serviceName: 'Lambda',        monthToDateCost: 1240.00 },
  { serviceName: 'Data Transfer', monthToDateCost: 1140.00 },
  { serviceName: 'CloudFront',    monthToDateCost:  840.00 },
  { serviceName: 'EKS',           monthToDateCost:  540.00 },
  { serviceName: 'ElastiCache',   monthToDateCost:  520.00 },
  { serviceName: 'CloudWatch',    monthToDateCost:  420.00 },
  { serviceName: 'Route 53',      monthToDateCost:  279.25 },
]; // total = $18,420.00

// cost-trend: { labels, costs, anomalies }
// costs[length-2] drives lastMonthSpend KPI → must equal dashboard's $116,101
export const demoFinOpsCostTrend = {
  labels:    ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'],
  costs:     [11200, 12800, 13400, 14900, 116101, 18420],
  anomalies: [false, false, false, true,  false, false],
};

// regional-breakdown: Array<{ region, cost }>  — total aligned with MTD $18,420
export const demoFinOpsRegionalBreakdown = [
  { region: 'us-east-1',  cost: 8840 },
  { region: 'eu-west-1',  cost: 5120 },
  { region: 'ap-south-1', cost: 3200 },
  { region: 'us-west-2',  cost: 1260 },
];

// tagging-compliance: matches TaggingCompliance type in src/types/finops.ts
export const demoFinOpsTaggingCompliance = {
  compliancePercentage: 74,
  totalResourcesScanned: 191,
  untaggedResourcesCount: 49,
  untaggedResources: [
    { resourceId: 'i-0abc1001', resourceType: 'EC2',     region: 'us-east-1' },
    { resourceId: 'vol-0ghi001',resourceType: 'EBS',     region: 'us-east-1' },
    { resourceId: 'rds-0abc001',resourceType: 'RDS',     region: 'eu-west-1' },
    { resourceId: 'lmb-0abc001',resourceType: 'Lambda',  region: 'us-east-1' },
    { resourceId: 's3-bucket-01',resourceType: 'S3',    region: 'us-east-1' },
  ],
};

/**
 * budgets: matches Budget in src/types/finops.ts
 *
 * The account-wide entry is what the Cost Trend widget draws as its reference line, and
 * its limit sits under the demo forecast on purpose — the widget exists to answer "is the
 * projection heading past the budget", and an empty budget list hides that whole state.
 * Values line up with the MTD spend and forecast in demoGranularKPI.
 */
export const demoFinOpsBudgets: Budget[] = [
  { budgetName: 'Monthly-AWS-Total', budgetLimit: 22000, budgetUnit: 'USD', actualSpend: 18420.75, forecastedSpend: 24800, serviceName: null },
  { budgetName: 'EC2-Compute',       budgetLimit: 9500,  budgetUnit: 'USD', actualSpend: 8120.40,  forecastedSpend: 10450, serviceName: 'Amazon Elastic Compute Cloud - Compute' },
  { budgetName: 'S3-Storage',        budgetLimit: 2600,  budgetUnit: 'USD', actualSpend: 1740.20,  forecastedSpend: 2180,  serviceName: 'Amazon Simple Storage Service' },
  { budgetName: 'RDS-Database',      budgetLimit: 4200,  budgetUnit: 'USD', actualSpend: 3010.80,  forecastedSpend: 3960,  serviceName: 'Amazon Relational Database Service' },
];

// Keep old name for backward compat with anything that imported it
export const demoFinOpsReport = demoFinOpsBillingSummary;

// SonarQube: return empty array — shows empty state without crashing
export const demoSonarQubeProjects = [
  { id: 1, projectName: 'cloud-api-service',    projectKey: 'xammer:cloud-api-service',    serverUrl: 'https://sonarcloud.io', token: 'demo-token' },
  { id: 2, projectName: 'frontend-app',          projectKey: 'xammer:frontend-app',          serverUrl: 'https://sonarcloud.io', token: 'demo-token' },
  { id: 3, projectName: 'infra-terraform',       projectKey: 'xammer:infra-terraform',       serverUrl: 'https://sonarcloud.io', token: 'demo-token' },
  { id: 4, projectName: 'data-pipeline-service', projectKey: 'xammer:data-pipeline-service', serverUrl: 'https://sonarcloud.io', token: 'demo-token' },
];

export const demoSonarQubeMetrics = {
  qualityGateStatus: 'OK',
  linesOfCode: 42840,
  bugs: 3,
  vulnerabilities: 1,
  securityHotspots: 5,
  codeSmells: 47,
  coverage: 82.4,
  duplicationDensity: 3.1,
  duplicatedLines: 280,
  linesToCover: 18600,
  techDebt: 840,
  reliabilityRating: 'A',
  securityRating: 'A',
  securityReviewRating: 'B',
  maintainabilityRating: 'A',
};

// ─── /api/xamops/gcp/costs/breakdown ─────────────────────────────────────────
export const demoGcpCostBreakdown = [
  { name: 'Compute Engine', amount: 3240.00 },
  { name: 'Cloud SQL',      amount: 1620.00 },
  { name: 'Cloud Storage',  amount: 840.00  },
  { name: 'GKE',            amount: 940.00  },
  { name: 'BigQuery',       amount: 700.00  },
];

// ─── /api/xamops/reservations ─────────────────────────────────────────────────
export const demoReservationInventory = {
  analysis: { utilizationPercentage: 78.4, coveragePercentage: 65.2 },
  inventory: [
    { reservationId: 'ri-0abc0001', instanceType: 'm5.large',  instanceCount: 5, scope: 'Region', utilizationPercentage: 82.3, state: 'active', start: '2024-01-01', end: '2025-01-01' },
    { reservationId: 'ri-0abc0002', instanceType: 't3.medium', instanceCount: 3, scope: 'Region', utilizationPercentage: 94.1, state: 'active', start: '2024-06-01', end: '2025-06-01' },
    { reservationId: 'ri-0abc0003', instanceType: 'r5.xlarge', instanceCount: 2, scope: 'Region', utilizationPercentage: 71.0, state: 'active', start: '2023-12-01', end: '2024-12-01' },
  ],
  savingsPlans: [
    { savingsPlanId: 'sp-0abc0001', type: 'ComputeSavingsPlans', region: 'us-east-1', commitment: '0.50/hr', paymentOption: 'NoUpfront', state: 'active', start: '2024-01-01', end: '2026-01-01', utilizationPercentage: 84.6, usedCommitment: '0.42', unusedCommitment: '0.08', netSavings: '184.20' },
    { savingsPlanId: 'sp-0abc0002', type: 'EC2InstanceSavingsPlans', region: 'eu-west-1', commitment: '0.20/hr', paymentOption: 'PartialUpfront', state: 'active', start: '2025-01-01', end: '2026-01-01', utilizationPercentage: 97.1, usedCommitment: '0.19', unusedCommitment: '0.01', netSavings: '68.40' },
  ],
  savingsPlanRecommendations: [
    { savingsPlanType: 'COMPUTE_SP', region: null, instanceFamily: null, recommendedCommitment: '1.20', upfrontCost: '0.00', estimatedMonthlyCost: '876.00', estimatedMonthlySavings: '412.50', estimatedSavingsPercentage: '32.0', currentAverageHourlyOnDemandSpend: '1.77' },
    { savingsPlanType: 'EC2_INSTANCE_SP', region: 'us-east-1', instanceFamily: 'm5', recommendedCommitment: '0.35', upfrontCost: '0.00', estimatedMonthlyCost: '255.50', estimatedMonthlySavings: '98.20', estimatedSavingsPercentage: '27.8', currentAverageHourlyOnDemandSpend: '0.48' },
  ],
  historicalData: {
    labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'],
    utilizationPercentages: [72, 75, 78, 81, 78, 82],
    coveragePercentages:    [58, 61, 63, 65, 64, 67],
  },
};

// /api/xamops/reservations/recommendations
export const demoReservationRecommendations = [
  { instanceFamily: 'm5', region: 'us-east-1', platform: 'Linux', recommendedInstances: 3, onDemandCost: 420, estimatedMonthlyCost: 280, monthlySavings: 140 },
  { instanceFamily: 'r5', region: 'eu-west-1', platform: 'Linux', recommendedInstances: 2, onDemandCost: 680, estimatedMonthlyCost: 460, monthlySavings: 220 },
  { instanceFamily: 't3', region: 'us-east-1', platform: 'Linux', recommendedInstances: 5, onDemandCost: 240, estimatedMonthlyCost: 165, monthlySavings: 75  },
];

// /api/xamops/reservations/sp-recommendations
export const demoSpRecommendations = [
  { savingsPlanType: 'COMPUTE_SP',      region: null,        instanceFamily: null, recommendedCommitment: '1.20', upfrontCost: '0.00', estimatedMonthlyCost: '876.00', estimatedMonthlySavings: '412.50', estimatedSavingsPercentage: '32.0', currentAverageHourlyOnDemandSpend: '1.77' },
  { savingsPlanType: 'EC2_INSTANCE_SP', region: 'us-east-1', instanceFamily: 'm5', recommendedCommitment: '0.35', upfrontCost: '0.00', estimatedMonthlyCost: '255.50', estimatedMonthlySavings: '98.20',  estimatedSavingsPercentage: '27.8', currentAverageHourlyOnDemandSpend: '0.48' },
];

// ─── /api/autospotting/* ──────────────────────────────────────────────────────
export const demoAutoSpottingCosts = {
  summary: {
    total_current_hourly_cost:  4.82,
    total_ondemand_hourly_cost: 8.40,
    total_actual_savings:       3.58,
    total_potential_savings:    4.20,
  },
  asgs: [
    { asg_name: 'prod-web-asg',  region: 'us-east-1', autospotting_enabled: true,  instance_count: 5, spot_instance_count: 4, ondemand_instance_count: 1, instance_types: ['t3.large', 't3.xlarge'], current_hourly_cost: 1.82, ondemand_hourly_cost: 3.20, actual_hourly_savings: 1.38, potential_hourly_savings: 1.80, eks_managed: false },
    { asg_name: 'prod-api-asg',  region: 'us-east-1', autospotting_enabled: true,  instance_count: 3, spot_instance_count: 3, ondemand_instance_count: 0, instance_types: ['m5.large'],            current_hourly_cost: 1.20, ondemand_hourly_cost: 2.10, actual_hourly_savings: 0.90, potential_hourly_savings: 1.05, eks_managed: false },
    { asg_name: 'staging-asg',   region: 'eu-west-1', autospotting_enabled: false, instance_count: 2, spot_instance_count: 0, ondemand_instance_count: 2, instance_types: ['t3.medium'],           current_hourly_cost: 0.80, ondemand_hourly_cost: 0.80, actual_hourly_savings: 0,    potential_hourly_savings: 0.48, eks_managed: false },
  ],
};

export const demoAutoSpottingHistory = {
  data_points: [
    { timestamp: '2026-04-24T00:00:00Z', total_actual_savings: 78.4, total_potential_savings: 92.0 },
    { timestamp: '2026-04-25T00:00:00Z', total_actual_savings: 84.2, total_potential_savings: 94.5 },
    { timestamp: '2026-04-26T00:00:00Z', total_actual_savings: 82.6, total_potential_savings: 91.8 },
    { timestamp: '2026-04-27T00:00:00Z', total_actual_savings: 86.1, total_potential_savings: 95.2 },
    { timestamp: '2026-04-28T00:00:00Z', total_actual_savings: 85.3, total_potential_savings: 94.0 },
    { timestamp: '2026-04-29T00:00:00Z', total_actual_savings: 87.4, total_potential_savings: 96.1 },
    { timestamp: '2026-04-30T00:00:00Z', total_actual_savings: 85.9, total_potential_savings: 93.8 },
  ],
  summary: { total_savings: 589.9, average_hourly_savings: 3.45, peak_savings: 4.21 },
};

// ─── /api/ebs/volumes/* ───────────────────────────────────────────────────────
export const demoEbsVolumes = [
  { volumeId: 'vol-0ghi7001', region: 'us-east-1', volumeType: 'gp2', sizeGb: 100, state: 'available', attached: false, encrypted: true,  monthlyCost: 10.0, recommendation: 'DELETE_UNATTACHED', recommendationReason: 'Unattached for over 30 days', estimatedSavings: 10.0 },
  { volumeId: 'vol-0ghi7002', region: 'us-east-1', volumeType: 'gp2', sizeGb: 500, state: 'in-use',    attached: true,  instanceId: 'i-0abc1001', device: '/dev/sda1', isRootVolume: true,  encrypted: true,  monthlyCost: 50.0, usedPercent: 42, usedGb: 210, freeGb: 290, recommendation: 'SHRINK',        recommendationReason: 'Usage below 50% consistently',         recommendedSizeGb: 300, estimatedSavings: 20.0 },
  { volumeId: 'vol-0ghi7003', region: 'eu-west-1', volumeType: 'gp2', sizeGb: 200, state: 'in-use',    attached: true,  instanceId: 'i-0abc1002', device: '/dev/sdb',  isRootVolume: false, encrypted: false, monthlyCost: 20.0, usedPercent: 78, usedGb: 156, freeGb: 44,  recommendation: 'UPGRADE_TYPE',  recommendationReason: 'Upgrade to gp3 for 20% cost savings',  recommendedType: 'gp3',            estimatedSavings: 4.0  },
  { volumeId: 'vol-0ghi7004', region: 'us-east-1', volumeType: 'gp3', sizeGb: 50,  state: 'in-use',    attached: true,  instanceId: 'i-0abc1003', device: '/dev/sda1', isRootVolume: true,  encrypted: true,  monthlyCost: 4.0,  recommendation: 'NONE',          recommendationReason: 'Optimally configured' },
];

// ─── /api/ebs/monitoring/{accountId}/{volumeId} ───────────────────────────────
const _ebsPts = (fn: (i: number) => number) =>
  Array.from({ length: 60 }, (_, i) => ({
    ts: 1748174400000 - (59 - i) * 60_000,
    v: fn(i),
  }));

export const demoEbsMonitoringData = {
  volumeId: 'vol-0ghi7001',
  region: 'us-east-1',
  period: 60,
  metrics: {
    writeBytes:     _ebsPts(i => 90_000 + 40_000 * Math.sin(i * 0.3)),
    readBytes:      _ebsPts(i =>  8_000 +  3_000 * Math.sin(i * 0.25)),
    writeOps:       _ebsPts(i => 22 + 10  * Math.sin(i * 0.3)),
    readOps:        _ebsPts(i =>  3 +  1.5 * Math.sin(i * 0.25)),
    totalWriteTime: _ebsPts(i => (22 + 10  * Math.sin(i * 0.3))  * 0.002),
    totalReadTime:  _ebsPts(i => ( 3 +  1.5 * Math.sin(i * 0.25)) * 0.003),
    queueLength:    _ebsPts(i => 0.3 + 0.15 * Math.sin(i * 0.5)),
    idleTime:       _ebsPts(i => 52  +  5   * Math.sin(i * 0.4)),
  },
};

// ─── /api/autospotting/analytics/launches/{accountId} ────────────────────────
export const demoAutoSpottingLaunchAnalytics = {
  total_attempts: 1847,
  success_rate: 94.2,
  total_successes: 1740,
  total_failures: 107,
  by_instance_type: {
    'm5.large':   { attempts: 620, successes: 598, failures: 22, success_rate: 96.5 },
    'm5.xlarge':  { attempts: 410, successes: 392, failures: 18, success_rate: 95.6 },
    'c5.2xlarge': { attempts: 380, successes: 358, failures: 22, success_rate: 94.2 },
    't3.large':   { attempts: 290, successes: 260, failures: 30, success_rate: 89.7 },
    'r5.large':   { attempts: 147, successes: 132, failures: 15, success_rate: 89.8 },
  },
  by_region: {
    'us-east-1':  { attempts: 980, successes: 930, failures: 50, success_rate: 94.9 },
    'eu-west-1':  { attempts: 520, successes: 490, failures: 30, success_rate: 94.2 },
    'ap-south-1': { attempts: 347, successes: 320, failures: 27, success_rate: 92.2 },
  },
  top_failure_reasons: [
    { reason: 'InsufficientInstanceCapacity', count: 52, percentage: 48.6 },
    { reason: 'SpotMaxPriceTooLow',           count: 31, percentage: 29.0 },
    { reason: 'InstanceLimitExceeded',        count: 14, percentage: 13.1 },
    { reason: 'RequestExpired',               count: 10, percentage:  9.3 },
  ],
  recommended_types: [
    { instance_type: 'm5.large',   region: 'us-east-1', success_rate: 96.5, avg_launch_time: '< 1 min', total_launches: 598 },
    { instance_type: 'm5.xlarge',  region: 'us-east-1', success_rate: 95.6, avg_launch_time: '< 2 min', total_launches: 392 },
    { instance_type: 'c5.2xlarge', region: 'eu-west-1', success_rate: 94.2, avg_launch_time: '< 2 min', total_launches: 358 },
    { instance_type: 't3.large',   region: 'ap-south-1',success_rate: 89.7, avg_launch_time: '< 3 min', total_launches: 260 },
  ],
};

// ─── /api/autospotting/events/{accountId} ─────────────────────────────────────
export const demoAutoSpottingActionsHistory = {
  events: [
    { timestamp: '2026-05-04T14:22:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-web-asg',     region: 'us-east-1',  old_instance_id: 'i-0old001', old_instance_type: 't3.large',   old_lifecycle: 'on-demand', old_hourly_price: 0.0832, new_instance_id: 'i-0new001', new_instance_type: 'm5.large',   new_lifecycle: 'spot', new_hourly_price: 0.0218, estimated_savings: 45.20  },
    { timestamp: '2026-05-04T13:45:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-api-asg',     region: 'us-east-1',  old_instance_id: 'i-0old002', old_instance_type: 'm5.xlarge',  old_lifecycle: 'on-demand', old_hourly_price: 0.192,  new_instance_id: 'i-0new002', new_instance_type: 'm5.xlarge',  new_lifecycle: 'spot', new_hourly_price: 0.0512, estimated_savings: 103.68 },
    { timestamp: '2026-05-04T11:30:00Z', event_type: 'spot_interruption',  result: 'interruption', asg_name: 'prod-worker-asg',  region: 'eu-west-1',  old_instance_id: 'i-0old003', old_instance_type: 'c5.2xlarge', old_lifecycle: 'spot',      old_hourly_price: 0.062,  new_instance_id: 'i-0new003', new_instance_type: 'c5.2xlarge', new_lifecycle: 'spot', new_hourly_price: 0.058,  estimated_savings: 0,     reason: 'AWS spot interruption' },
    { timestamp: '2026-05-04T10:15:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-web-asg',     region: 'us-east-1',  old_instance_id: 'i-0old004', old_instance_type: 't3.large',   old_lifecycle: 'on-demand', old_hourly_price: 0.0832, new_instance_id: 'i-0new004', new_instance_type: 'm5.large',   new_lifecycle: 'spot', new_hourly_price: 0.0218, estimated_savings: 45.20  },
    { timestamp: '2026-05-03T16:40:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'staging-asg',      region: 'ap-south-1', old_instance_id: 'i-0old005', old_instance_type: 't3.medium',  old_lifecycle: 'on-demand', old_hourly_price: 0.0464, new_instance_id: 'i-0new005', new_instance_type: 't3.medium',  new_lifecycle: 'spot', new_hourly_price: 0.0124, estimated_savings: 24.48  },
    { timestamp: '2026-05-03T14:20:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-api-asg',     region: 'us-east-1',  old_instance_id: 'i-0old006', old_instance_type: 'm5.xlarge',  old_lifecycle: 'on-demand', old_hourly_price: 0.192,  new_instance_id: 'i-0new006', new_instance_type: 'm5.xlarge',  new_lifecycle: 'spot', new_hourly_price: 0.0512, estimated_savings: 103.68 },
    { timestamp: '2026-05-03T09:00:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-worker-asg',  region: 'eu-west-1',  old_instance_id: 'i-0old007', old_instance_type: 'c5.2xlarge', old_lifecycle: 'on-demand', old_hourly_price: 0.384,  new_instance_id: 'i-0new007', new_instance_type: 'c5.2xlarge', new_lifecycle: 'spot', new_hourly_price: 0.062,  estimated_savings: 235.44 },
    { timestamp: '2026-05-02T18:55:00Z', event_type: 'spot_interruption',  result: 'interruption', asg_name: 'prod-web-asg',     region: 'us-east-1',  old_instance_id: 'i-0old008', old_instance_type: 'm5.large',   old_lifecycle: 'spot',      old_hourly_price: 0.0218, new_instance_id: 'i-0new008', new_instance_type: 'm5.large',   new_lifecycle: 'spot', new_hourly_price: 0.0228, estimated_savings: 0,     reason: 'AWS spot interruption' },
    { timestamp: '2026-05-02T15:30:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-web-asg',     region: 'us-east-1',  old_instance_id: 'i-0old009', old_instance_type: 't3.large',   old_lifecycle: 'on-demand', old_hourly_price: 0.0832, new_instance_id: 'i-0new009', new_instance_type: 'm5.large',   new_lifecycle: 'spot', new_hourly_price: 0.0228, estimated_savings: 44.16  },
    { timestamp: '2026-05-02T11:10:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'staging-asg',      region: 'ap-south-1', old_instance_id: 'i-0old010', old_instance_type: 't3.medium',  old_lifecycle: 'on-demand', old_hourly_price: 0.0464, new_instance_id: 'i-0new010', new_instance_type: 't3.medium',  new_lifecycle: 'spot', new_hourly_price: 0.0124, estimated_savings: 24.48  },
    { timestamp: '2026-05-01T20:00:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-api-asg',     region: 'us-east-1',  old_instance_id: 'i-0old011', old_instance_type: 'm5.xlarge',  old_lifecycle: 'on-demand', old_hourly_price: 0.192,  new_instance_id: 'i-0new011', new_instance_type: 'm5.xlarge',  new_lifecycle: 'spot', new_hourly_price: 0.0512, estimated_savings: 103.68 },
    { timestamp: '2026-05-01T08:30:00Z', event_type: 'spot_launch',        result: 'success',      asg_name: 'prod-worker-asg',  region: 'eu-west-1',  old_instance_id: 'i-0old012', old_instance_type: 'c5.2xlarge', old_lifecycle: 'on-demand', old_hourly_price: 0.384,  new_instance_id: 'i-0new012', new_instance_type: 'c5.2xlarge', new_lifecycle: 'spot', new_hourly_price: 0.062,  estimated_savings: 235.44 },
  ],
  summary: {
    total_replacements: 1740,
    total_interruptions: 18,
    total_estimated_savings: 2613.40,
  },
};

// ─── /api/autospotting/analytics/risp-coverage/{accountId} ───────────────────
export const demoAutoSpottingRispCoverage = {
  collected_at: '2026-05-04T10:00:00Z',
  total_ri_utilization_percent: 78.5,
  total_sp_utilization_percent: 85.2,
  ri_coverages: [
    { instance_type: 'm5.large',   region: 'us-east-1',  availability_zone: 'us-east-1a', coverage_percent: 92.0 },
    { instance_type: 'm5.xlarge',  region: 'us-east-1',  availability_zone: 'us-east-1b', coverage_percent: 88.5 },
    { instance_type: 'r5.2xlarge', region: 'us-east-1',  availability_zone: 'us-east-1a', coverage_percent: 100.0 },
    { instance_type: 'c5.2xlarge', region: 'eu-west-1',  availability_zone: 'eu-west-1a', coverage_percent: 75.0 },
    { instance_type: 't3.large',   region: 'ap-south-1', availability_zone: 'ap-south-1a',coverage_percent: 60.0 },
    { instance_type: 'm5.large',   region: 'eu-west-1',  availability_zone: 'eu-west-1b', coverage_percent: 55.0 },
  ],
  sp_coverages: [
    { plan_type: 'Compute Savings Plan',       coverage_percent: 87.5 },
    { plan_type: 'EC2 Instance Savings Plan',  coverage_percent: 82.8 },
  ],
};

// ─── /api/xamops/cloudlist/services-paginated ────────────────────────────────
export const demoCloudlistServices = {
  services: [
    {
      serviceType: 'EC2 Instance',
      resources: [
        { id: 'i-0abc1001', name: 'prod-web-01',       type: 'EC2 Instance', region: 'us-east-1',  state: 'running', launchTime: '2026-01-15T08:00:00Z', details: { Type: 't3.large',   instanceType: 't3.large',   privateIp: '10.0.1.10', publicIp: '54.80.1.10',  vpcId: 'vpc-001', subnetId: 'subnet-001', keyName: 'prod-key' } },
        { id: 'i-0abc1002', name: 'prod-api-01',       type: 'EC2 Instance', region: 'us-east-1',  state: 'running', launchTime: '2026-01-15T08:05:00Z', details: { Type: 'm5.xlarge',  instanceType: 'm5.xlarge',  privateIp: '10.0.1.11', publicIp: '54.80.1.11',  vpcId: 'vpc-001', subnetId: 'subnet-001', keyName: 'prod-key' } },
        { id: 'i-0abc1003', name: 'prod-idle-01',      type: 'EC2 Instance', region: 'us-east-1',  state: 'running', launchTime: '2026-02-01T09:00:00Z', details: { Type: 't3.medium',  instanceType: 't3.medium',  privateIp: '10.0.1.12', publicIp: null,          vpcId: 'vpc-001', subnetId: 'subnet-002', keyName: 'prod-key' } },
        { id: 'i-0abc1004', name: 'staging-web-02',    type: 'EC2 Instance', region: 'ap-south-1', state: 'running', launchTime: '2026-02-10T10:00:00Z', details: { Type: 't3.small',   instanceType: 't3.small',   privateIp: '10.1.1.10', publicIp: '13.233.1.10', vpcId: 'vpc-002', subnetId: 'subnet-003', keyName: 'staging-key' } },
        { id: 'i-0abc1005', name: 'prod-worker-01',    type: 'EC2 Instance', region: 'us-east-1',  state: 'running', launchTime: '2026-01-20T07:30:00Z', details: { Type: 'c5.2xlarge', instanceType: 'c5.2xlarge', privateIp: '10.0.2.10', publicIp: null,          vpcId: 'vpc-001', subnetId: 'subnet-002', keyName: 'prod-key' } },
        { id: 'i-0abc1006', name: 'prod-worker-02',    type: 'EC2 Instance', region: 'us-east-1',  state: 'running', launchTime: '2026-01-20T07:35:00Z', details: { Type: 'c5.2xlarge', instanceType: 'c5.2xlarge', privateIp: '10.0.2.11', publicIp: null,          vpcId: 'vpc-001', subnetId: 'subnet-002', keyName: 'prod-key' } },
        { id: 'i-0abc1007', name: 'prod-db-proxy',     type: 'EC2 Instance', region: 'us-east-1',  state: 'running', launchTime: '2026-01-18T06:00:00Z', details: { Type: 'r5.2xlarge', instanceType: 'r5.2xlarge', privateIp: '10.0.3.10', publicIp: null,          vpcId: 'vpc-001', subnetId: 'subnet-004', keyName: 'prod-key' } },
        { id: 'i-0abc1008', name: 'eu-web-01',         type: 'EC2 Instance', region: 'eu-west-1',  state: 'running', launchTime: '2026-03-01T08:00:00Z', details: { Type: 't3.large',   instanceType: 't3.large',   privateIp: '10.2.1.10', publicIp: '52.18.1.10',  vpcId: 'vpc-003', subnetId: 'subnet-005', keyName: 'eu-key' } },
        { id: 'i-0abc1009', name: 'dev-bastion',       type: 'EC2 Instance', region: 'us-east-1',  state: 'stopped', launchTime: '2026-03-15T12:00:00Z', details: { Type: 't3.micro',   instanceType: 't3.micro',   privateIp: '10.0.1.20', publicIp: null,          vpcId: 'vpc-001', subnetId: 'subnet-001', keyName: 'dev-key' } },
        { id: 'i-0abc1010', name: 'prod-monitoring',   type: 'EC2 Instance', region: 'us-east-1',  state: 'running', launchTime: '2026-01-10T05:00:00Z', details: { Type: 'm5.large',   instanceType: 'm5.large',   privateIp: '10.0.4.10', publicIp: '54.80.2.10',  vpcId: 'vpc-001', subnetId: 'subnet-006', keyName: 'prod-key' } },
      ],
    },
    {
      serviceType: 'S3 Bucket',
      resources: [
        { id: 'xammer-prod-assets',    name: 'xammer-prod-assets',    type: 'S3 Bucket', region: 'us-east-1',  state: 'active', launchTime: '2025-06-01T00:00:00Z', details: { versioning: 'Enabled',  encryption: 'AES-256', accessControl: 'Private',      sizeGb: '142', objectCount: '48302' } },
        { id: 'xammer-prod-backups',   name: 'xammer-prod-backups',   type: 'S3 Bucket', region: 'us-east-1',  state: 'active', launchTime: '2025-06-01T00:00:00Z', details: { versioning: 'Enabled',  encryption: 'AES-256', accessControl: 'Private',      sizeGb: '890', objectCount: '12400' } },
        { id: 'xammer-logs-archive',   name: 'xammer-logs-archive',   type: 'S3 Bucket', region: 'eu-west-1',  state: 'active', launchTime: '2025-07-15T00:00:00Z', details: { versioning: 'Suspended',encryption: 'AES-256', accessControl: 'Private',      sizeGb: '2310',objectCount: '982100' } },
        { id: 'xammer-staging-data',   name: 'xammer-staging-data',   type: 'S3 Bucket', region: 'ap-south-1', state: 'active', launchTime: '2025-09-01T00:00:00Z', details: { versioning: 'Enabled',  encryption: 'AES-256', accessControl: 'Private',      sizeGb: '34',  objectCount: '5100' } },
        { id: 'xammer-static-web',     name: 'xammer-static-web',     type: 'S3 Bucket', region: 'us-east-1',  state: 'active', launchTime: '2025-06-10T00:00:00Z', details: { versioning: 'Enabled',  encryption: 'None',    accessControl: 'Public-read',  sizeGb: '4',   objectCount: '1230' } },
        { id: 'xammer-ml-datasets',    name: 'xammer-ml-datasets',    type: 'S3 Bucket', region: 'us-east-1',  state: 'active', launchTime: '2025-10-01T00:00:00Z', details: { versioning: 'Enabled',  encryption: 'AES-256', accessControl: 'Private',      sizeGb: '5600',objectCount: '320' } },
        { id: 'xammer-tf-state',       name: 'xammer-tf-state',       type: 'S3 Bucket', region: 'us-east-1',  state: 'active', launchTime: '2025-05-01T00:00:00Z', details: { versioning: 'Enabled',  encryption: 'aws:kms', accessControl: 'Private',      sizeGb: '1',   objectCount: '88' } },
        { id: 'xammer-codepipeline',   name: 'xammer-codepipeline',   type: 'S3 Bucket', region: 'us-east-1',  state: 'active', launchTime: '2025-05-15T00:00:00Z', details: { versioning: 'Suspended',encryption: 'AES-256', accessControl: 'Private',      sizeGb: '8',   objectCount: '4200' } },
      ],
    },
    {
      serviceType: 'RDS Instance',
      resources: [
        { id: 'rds-xammer-prod-001',  name: 'xammer-prod-mysql',   type: 'RDS Instance', region: 'us-east-1',  state: 'available', launchTime: '2026-01-10T06:00:00Z', details: { engine: 'mysql 8.0',      instanceClass: 'db.r5.2xlarge', multiAZ: 'true',  storage: '500 GB', backupRetention: '7 days', endpoint: 'xammer-prod-mysql.cluster-xyz.us-east-1.rds.amazonaws.com' } },
        { id: 'rds-xammer-prod-002',  name: 'xammer-prod-pg',      type: 'RDS Instance', region: 'us-east-1',  state: 'available', launchTime: '2026-01-12T06:00:00Z', details: { engine: 'postgres 15.3',  instanceClass: 'db.m5.xlarge',  multiAZ: 'true',  storage: '200 GB', backupRetention: '7 days', endpoint: 'xammer-prod-pg.xyz.us-east-1.rds.amazonaws.com' } },
        { id: 'rds-xammer-stage-001', name: 'xammer-stage-mysql',  type: 'RDS Instance', region: 'ap-south-1', state: 'available', launchTime: '2026-02-01T07:00:00Z', details: { engine: 'mysql 8.0',      instanceClass: 'db.t3.large',   multiAZ: 'false', storage: '100 GB', backupRetention: '3 days', endpoint: 'xammer-stage-mysql.xyz.ap-south-1.rds.amazonaws.com' } },
        { id: 'rds-xammer-eu-001',    name: 'xammer-eu-pg',        type: 'RDS Instance', region: 'eu-west-1',  state: 'available', launchTime: '2026-03-01T08:00:00Z', details: { engine: 'postgres 15.3',  instanceClass: 'db.m5.large',   multiAZ: 'true',  storage: '150 GB', backupRetention: '7 days', endpoint: 'xammer-eu-pg.xyz.eu-west-1.rds.amazonaws.com' } },
        { id: 'rds-xammer-dev-001',   name: 'xammer-dev-mysql',    type: 'RDS Instance', region: 'us-east-1',  state: 'stopped',   launchTime: '2026-03-10T09:00:00Z', details: { engine: 'mysql 8.0',      instanceClass: 'db.t3.medium',  multiAZ: 'false', storage: '50 GB',  backupRetention: '1 day',  endpoint: 'xammer-dev-mysql.xyz.us-east-1.rds.amazonaws.com' } },
      ],
    },
    {
      serviceType: 'VPC',
      resources: [
        { id: 'vpc-001', name: 'prod-vpc',    type: 'VPC', region: 'us-east-1',  state: 'available', launchTime: null, details: { cidr: '10.0.0.0/16',  isDefault: 'false', subnets: '6', routeTables: '4', internetGateway: 'igw-001', dhcpOptions: 'dopt-001' } },
        { id: 'vpc-002', name: 'staging-vpc', type: 'VPC', region: 'ap-south-1', state: 'available', launchTime: null, details: { cidr: '10.1.0.0/16',  isDefault: 'false', subnets: '3', routeTables: '2', internetGateway: 'igw-002', dhcpOptions: 'dopt-002' } },
        { id: 'vpc-003', name: 'eu-vpc',      type: 'VPC', region: 'eu-west-1',  state: 'available', launchTime: null, details: { cidr: '10.2.0.0/16',  isDefault: 'false', subnets: '4', routeTables: '3', internetGateway: 'igw-003', dhcpOptions: 'dopt-003' } },
        { id: 'vpc-004', name: 'default-vpc', type: 'VPC', region: 'us-east-1',  state: 'available', launchTime: null, details: { cidr: '172.31.0.0/16', isDefault: 'true',  subnets: '6', routeTables: '1', internetGateway: 'igw-004', dhcpOptions: 'dopt-004' } },
      ],
    },
    {
      serviceType: 'Load Balancer',
      resources: [
        { id: 'alb-prod-web-001',  name: 'prod-web-alb',  type: 'Load Balancer', region: 'us-east-1',  state: 'active', launchTime: '2026-01-15T08:00:00Z', details: { type: 'application', scheme: 'internet-facing', dns: 'prod-web-alb-123.us-east-1.elb.amazonaws.com', vpcId: 'vpc-001', zones: 'us-east-1a, us-east-1b' } },
        { id: 'alb-prod-api-001',  name: 'prod-api-alb',  type: 'Load Balancer', region: 'us-east-1',  state: 'active', launchTime: '2026-01-15T08:10:00Z', details: { type: 'application', scheme: 'internal',         dns: 'prod-api-alb-456.us-east-1.elb.amazonaws.com', vpcId: 'vpc-001', zones: 'us-east-1a, us-east-1b' } },
        { id: 'nlb-prod-data-001', name: 'prod-data-nlb', type: 'Load Balancer', region: 'eu-west-1',  state: 'active', launchTime: '2026-03-01T08:00:00Z', details: { type: 'network',     scheme: 'internal',         dns: 'prod-data-nlb-789.eu-west-1.elb.amazonaws.com', vpcId: 'vpc-003', zones: 'eu-west-1a, eu-west-1b' } },
      ],
    },
    {
      serviceType: 'Lambda Function',
      resources: [
        { id: 'lambda-cost-sync',       name: 'xammer-cost-sync',       type: 'Lambda Function', region: 'us-east-1',  state: 'active', launchTime: null, details: { runtime: 'python3.12', memory: '512 MB', timeout: '300s', lastModified: '2026-04-10' } },
        { id: 'lambda-alert-notifier',  name: 'xammer-alert-notifier',  type: 'Lambda Function', region: 'us-east-1',  state: 'active', launchTime: null, details: { runtime: 'nodejs20.x',memory: '256 MB', timeout: '30s',  lastModified: '2026-03-28' } },
        { id: 'lambda-report-gen',      name: 'xammer-report-gen',      type: 'Lambda Function', region: 'eu-west-1',  state: 'active', launchTime: null, details: { runtime: 'python3.12', memory: '1024 MB',timeout: '600s', lastModified: '2026-04-15' } },
        { id: 'lambda-tag-enforcer',    name: 'xammer-tag-enforcer',    type: 'Lambda Function', region: 'us-east-1',  state: 'active', launchTime: null, details: { runtime: 'python3.12', memory: '256 MB', timeout: '60s',  lastModified: '2026-04-01' } },
      ],
    },
  ],
  currentPage: 0,
  totalPages: 1,
  totalServices: 6,
  hasNext: false,
  hasPrevious: false,
};

// ─── /api/xamops/cloudlist/all — flat list used by CloudSitter ───────────────
export const demoCloudlistAll = (demoCloudlistServices.services as any[]).flatMap((g: any) => g.resources);

// ─── /api/xamops/gcp/cloudlist/services-paginated ────────────────────────────
export const demoGcpCloudListPage = {
  totalServices: 6,
  totalResources: 148,
  hasNext: false,
  services: [
    {
      serviceType: 'Compute Engine',
      resourceCount: 24,
      resources: [
        { id: 'gce-prod-001', name: 'gce-prod-analytics-01', type: 'Compute Engine', location: 'us-central1-a', status: 'RUNNING' },
        { id: 'gce-prod-002', name: 'gce-prod-batch-01',     type: 'Compute Engine', location: 'us-central1-b', status: 'RUNNING' },
        { id: 'gce-prod-003', name: 'gce-analytics-02',      type: 'Compute Engine', location: 'us-central1-a', status: 'RUNNING' },
        { id: 'gce-prod-004', name: 'gce-prod-worker-01',    type: 'Compute Engine', location: 'us-central1-c', status: 'RUNNING' },
        { id: 'gce-prod-005', name: 'gce-prod-worker-02',    type: 'Compute Engine', location: 'us-central1-c', status: 'RUNNING' },
        { id: 'gce-eu-001',   name: 'gce-eu-web-01',         type: 'Compute Engine', location: 'europe-west1-b', status: 'RUNNING' },
        { id: 'gce-eu-002',   name: 'gce-eu-api-01',         type: 'Compute Engine', location: 'europe-west1-b', status: 'RUNNING' },
        { id: 'gce-asia-001', name: 'gce-asia-web-01',       type: 'Compute Engine', location: 'asia-south1-a',  status: 'RUNNING' },
        { id: 'gce-dev-001',  name: 'gce-dev-bastion',       type: 'Compute Engine', location: 'us-central1-a', status: 'TERMINATED' },
      ],
    },
    {
      serviceType: 'Cloud Storage',
      resourceCount: 18,
      resources: [
        { id: 'gcs-001', name: 'xammer-gcs-data-lake',      type: 'Cloud Storage', location: 'US',          status: 'ACTIVE' },
        { id: 'gcs-002', name: 'xammer-gcs-backups',        type: 'Cloud Storage', location: 'US',          status: 'ACTIVE' },
        { id: 'gcs-003', name: 'xammer-gcs-ml-datasets',    type: 'Cloud Storage', location: 'EU',          status: 'ACTIVE' },
        { id: 'gcs-004', name: 'xammer-gcs-logs',           type: 'Cloud Storage', location: 'ASIA',        status: 'ACTIVE' },
        { id: 'gcs-005', name: 'xammer-gcs-artifacts',      type: 'Cloud Storage', location: 'US',          status: 'ACTIVE' },
        { id: 'gcs-006', name: 'xammer-gcs-terraform-state',type: 'Cloud Storage', location: 'US',          status: 'ACTIVE' },
      ],
    },
    {
      serviceType: 'Cloud SQL',
      resourceCount: 6,
      resources: [
        { id: 'sql-001', name: 'cloudsql-prod-postgres',  type: 'Cloud SQL', location: 'us-central1', status: 'RUNNABLE' },
        { id: 'sql-002', name: 'cloudsql-analytics-pg',   type: 'Cloud SQL', location: 'us-central1', status: 'RUNNABLE' },
        { id: 'sql-003', name: 'cloudsql-eu-mysql',        type: 'Cloud SQL', location: 'europe-west1', status: 'RUNNABLE' },
        { id: 'sql-004', name: 'cloudsql-staging-pg',      type: 'Cloud SQL', location: 'us-central1', status: 'RUNNABLE' },
        { id: 'sql-005', name: 'cloudsql-dev-pg',          type: 'Cloud SQL', location: 'us-central1', status: 'SUSPENDED' },
      ],
    },
    {
      serviceType: 'GKE Clusters',
      resourceCount: 2,
      resources: [
        { id: 'gke-001', name: 'prod-gke-cluster',    type: 'GKE Cluster', location: 'us-central1', status: 'RUNNING' },
        { id: 'gke-002', name: 'analytics-gke-cluster', type: 'GKE Cluster', location: 'europe-west1', status: 'RUNNING' },
      ],
    },
    {
      serviceType: 'Cloud Functions',
      resourceCount: 22,
      resources: [
        { id: 'fn-001', name: 'data-ingest-trigger',   type: 'Cloud Function', location: 'us-central1', status: 'ACTIVE' },
        { id: 'fn-002', name: 'alert-notifier',        type: 'Cloud Function', location: 'us-central1', status: 'ACTIVE' },
        { id: 'fn-003', name: 'report-generator',      type: 'Cloud Function', location: 'us-central1', status: 'ACTIVE' },
        { id: 'fn-004', name: 'cost-anomaly-detector', type: 'Cloud Function', location: 'europe-west1', status: 'ACTIVE' },
        { id: 'fn-005', name: 'resource-cleaner',      type: 'Cloud Function', location: 'us-central1', status: 'ACTIVE' },
      ],
    },
    {
      serviceType: 'BigQuery',
      resourceCount: 8,
      resources: [
        { id: 'bq-001', name: 'analytics_prod',      type: 'BigQuery Dataset', location: 'US', status: 'ACTIVE' },
        { id: 'bq-002', name: 'billing_export',      type: 'BigQuery Dataset', location: 'US', status: 'ACTIVE' },
        { id: 'bq-003', name: 'ml_training_data',    type: 'BigQuery Dataset', location: 'US', status: 'ACTIVE' },
        { id: 'bq-004', name: 'logs_archive',        type: 'BigQuery Dataset', location: 'EU', status: 'ACTIVE' },
      ],
    },
  ],
};

// ─── /api/azure/cloudlist/resources ──────────────────────────────────────────
export const demoAzureCloudListResources = [
  {
    serviceType: 'Virtual Machines',
    resources: [
      { id: '/subscriptions/demo/vm-prod-api-01',    name: 'vm-prod-api-01',    region: 'East US',       state: 'running',     type: 'Standard_D4s_v3' },
      { id: '/subscriptions/demo/vm-prod-web-01',    name: 'vm-prod-web-01',    region: 'East US',       state: 'running',     type: 'Standard_D2s_v3' },
      { id: '/subscriptions/demo/vm-prod-worker-01', name: 'vm-prod-worker-01', region: 'East US',       state: 'running',     type: 'Standard_D4s_v3' },
      { id: '/subscriptions/demo/vm-eu-web-01',      name: 'vm-eu-web-01',      region: 'West Europe',   state: 'running',     type: 'Standard_D2s_v3' },
      { id: '/subscriptions/demo/vm-eu-api-01',      name: 'vm-eu-api-01',      region: 'West Europe',   state: 'running',     type: 'Standard_D2s_v3' },
      { id: '/subscriptions/demo/vm-staging-web-01', name: 'vm-staging-web-01', region: 'East US',       state: 'running',     type: 'Standard_B2s' },
      { id: '/subscriptions/demo/vm-dev-bastion',    name: 'vm-dev-bastion',    region: 'Southeast Asia',state: 'deallocated', type: 'Standard_B1s' },
    ],
  },
  {
    serviceType: 'Storage Accounts',
    resources: [
      { id: '/subscriptions/demo/st-prod-data',    name: 'stproddata',    region: 'East US',     state: 'available', type: 'StorageV2 (LRS)' },
      { id: '/subscriptions/demo/st-prod-backups', name: 'stprodbackups', region: 'East US',     state: 'available', type: 'StorageV2 (GRS)' },
      { id: '/subscriptions/demo/st-eu-data',      name: 'steudata',      region: 'West Europe', state: 'available', type: 'StorageV2 (LRS)' },
      { id: '/subscriptions/demo/st-logs',         name: 'stlogs',        region: 'East US',     state: 'available', type: 'BlobStorage (LRS)' },
    ],
  },
  {
    serviceType: 'SQL Databases',
    resources: [
      { id: '/subscriptions/demo/sql-prod-001', name: 'sql-prod-analytics', region: 'East US',     state: 'online', type: 'Standard S3' },
      { id: '/subscriptions/demo/sql-prod-002', name: 'sql-prod-billing',   region: 'East US',     state: 'online', type: 'Standard S2' },
      { id: '/subscriptions/demo/sql-eu-001',   name: 'sql-eu-reporting',   region: 'West Europe', state: 'online', type: 'Standard S1' },
    ],
  },
  {
    serviceType: 'App Services',
    resources: [
      { id: '/subscriptions/demo/app-prod-api',     name: 'app-prod-api',     region: 'East US',     state: 'running', type: 'P2v3' },
      { id: '/subscriptions/demo/app-prod-web',     name: 'app-prod-web',     region: 'East US',     state: 'running', type: 'P1v3' },
      { id: '/subscriptions/demo/app-eu-web',       name: 'app-eu-web',       region: 'West Europe', state: 'running', type: 'P1v3' },
      { id: '/subscriptions/demo/app-staging-api',  name: 'app-staging-api',  region: 'East US',     state: 'running', type: 'S1' },
    ],
  },
  {
    serviceType: 'Virtual Networks',
    resources: [
      { id: '/subscriptions/demo/vnet-prod',    name: 'vnet-prod',    region: 'East US',       state: 'available', type: '10.0.0.0/16' },
      { id: '/subscriptions/demo/vnet-eu',      name: 'vnet-eu',      region: 'West Europe',   state: 'available', type: '10.1.0.0/16' },
      { id: '/subscriptions/demo/vnet-asia',    name: 'vnet-asia',    region: 'Southeast Asia',state: 'available', type: '10.2.0.0/16' },
      { id: '/subscriptions/demo/vnet-staging', name: 'vnet-staging', region: 'East US',       state: 'available', type: '10.3.0.0/16' },
    ],
  },
  {
    serviceType: 'Kubernetes Services',
    resources: [
      { id: '/subscriptions/demo/aks-prod-001',  name: 'aks-prod-cluster',  region: 'East US',     state: 'running', type: '3 nodes / Standard_D4s_v3' },
      { id: '/subscriptions/demo/aks-eu-001',    name: 'aks-eu-cluster',    region: 'West Europe', state: 'running', type: '2 nodes / Standard_D2s_v3' },
    ],
  },
  {
    serviceType: 'Function Apps',
    resources: [
      { id: '/subscriptions/demo/func-data-processor', name: 'func-data-processor', region: 'East US',     state: 'running', type: 'Premium P1v3' },
      { id: '/subscriptions/demo/func-alert-handler',  name: 'func-alert-handler',  region: 'East US',     state: 'running', type: 'Consumption' },
      { id: '/subscriptions/demo/func-report-gen',     name: 'func-report-gen',     region: 'West Europe', state: 'running', type: 'Consumption' },
    ],
  },
];

// ─── /api/xamops/gcp/cloudmap/vpcs ──────────────────────────────────────────
export const demoGcpCloudMapVpcs = [
  { id: 'vpc-gcp-001', name: 'prod-vpc',      region: 'us-central1'  },
  { id: 'vpc-gcp-002', name: 'analytics-vpc', region: 'europe-west1' },
  { id: 'vpc-gcp-003', name: 'asia-vpc',      region: 'asia-south1'  },
];

// ─── /api/xamops/gcp/cloudmap/graph ─────────────────────────────────────────
export const demoGcpCloudMapGraph: object[] = [
  { group: 'nodes', data: { id: 'vpc-gcp-001', label: 'prod-vpc\n10.10.0.0/16', type: 'VPC' } },
  { group: 'nodes', data: { id: 'subnet-gcp-001', label: 'subnet-us-central1\n10.10.1.0/24', type: 'Subnet', parent: 'vpc-gcp-001' } },
  { group: 'nodes', data: { id: 'subnet-gcp-002', label: 'subnet-us-central1b\n10.10.2.0/24', type: 'Subnet', parent: 'vpc-gcp-001' } },
  { group: 'nodes', data: { id: 'gce-prod-001', label: 'gce-prod-analytics-01\nn2-standard-8', type: 'GCE Instance', parent: 'subnet-gcp-001' } },
  { group: 'nodes', data: { id: 'gce-prod-002', label: 'gce-prod-batch-01\nn2-standard-4',     type: 'GCE Instance', parent: 'subnet-gcp-001' } },
  { group: 'nodes', data: { id: 'sql-prod-001', label: 'cloudsql-prod-postgres\ndb-n1-std-4',   type: 'Cloud SQL',    parent: 'subnet-gcp-002' } },
  { group: 'nodes', data: { id: 'gke-001',      label: 'prod-gke-cluster\n3 nodes',             type: 'GKE Cluster',  parent: 'subnet-gcp-002' } },
  { group: 'nodes', data: { id: 'gcs-001',      label: 'xammer-gcs-data\nCloud Storage'        , type: 'Cloud Storage' } },
  { group: 'nodes', data: { id: 'lb-gcp-001',   label: 'prod-http-lb\nHTTP(S) LB',             type: 'Load Balancer' } },
  { group: 'edges', data: { id: 'eg-lb-gce1',  source: 'lb-gcp-001',   target: 'gce-prod-001', label: ':80'   } },
  { group: 'edges', data: { id: 'eg-lb-gce2',  source: 'lb-gcp-001',   target: 'gce-prod-002', label: ':80'   } },
  { group: 'edges', data: { id: 'eg-gce-sql',  source: 'gce-prod-001', target: 'sql-prod-001', label: ':5432' } },
  { group: 'edges', data: { id: 'eg-gke-sql',  source: 'gke-001',      target: 'sql-prod-001', label: ':5432' } },
  { group: 'edges', data: { id: 'eg-gce-gcs',  source: 'gce-prod-002', target: 'gcs-001',      label: 'gs://' } },
];

// ─── /api/xamops/cloudmap/vpcs ───────────────────────────────────────────────
export const demoCloudMapVpcs = [
  { id: 'vpc-001', name: 'prod-vpc',    region: 'us-east-1'  },
  { id: 'vpc-002', name: 'staging-vpc', region: 'ap-south-1' },
  { id: 'vpc-003', name: 'eu-vpc',      region: 'eu-west-1'  },
  { id: 'vpc-004', name: 'default-vpc', region: 'us-east-1'  },
];

// ─── /api/xamops/cloudmap/graph ──────────────────────────────────────────────
//
// Node ids are the *inventory short id* of the matching `demoTopResources` row, not invented
// names, because the cost drawer's Connectivity tab matches a resource to a node by exact
// equality against those identifiers. Written independently, the two fixtures lined up on
// nothing — not one id was shared — so every demo resource landed in "not in the account
// topology" and a working feature looked broken.
//
// Labels are unchanged. Three nodes have no `demoTopResources` row at all (`i-0abc1006`,
// `i-0abc1007`, `igw-001`), and the two `alb-*` nodes keep their ids deliberately: a load
// balancer is exactly the type the billing-to-inventory join cannot reach on an account served by
// a describe scan, so they render the real "no cost attributable" sentence. A demo that quietly
// worked where production does not would be the worse of the two options.
export const demoCloudMapGraph: object[] = [
  // VPC node (parent)
  { group: 'nodes', data: { id: 'vpc-001', label: 'prod-vpc\n10.0.0.0/16', type: 'VPC' } },
  // Subnets
  { group: 'nodes', data: { id: 'subnet-001', label: 'subnet-001\n10.0.1.0/24\nus-east-1a', type: 'Subnet', parent: 'vpc-001' } },
  { group: 'nodes', data: { id: 'subnet-002', label: 'subnet-002\n10.0.2.0/24\nus-east-1b', type: 'Subnet', parent: 'vpc-001' } },
  { group: 'nodes', data: { id: 'subnet-003', label: 'subnet-003\n10.0.3.0/24\nus-east-1a', type: 'Subnet', parent: 'vpc-001' } },
  // Internet Gateway
  { group: 'nodes', data: { id: 'igw-001', label: 'igw-001\nInternet Gateway', type: 'Internet Gateway', parent: 'vpc-001' } },
  // Load Balancers — unpriceable by design, see the note above
  { group: 'nodes', data: { id: 'alb-prod-web-001', label: 'prod-web-alb\nApplication LB', type: 'Load Balancer', parent: 'subnet-001' } },
  { group: 'nodes', data: { id: 'alb-prod-api-001', label: 'prod-api-alb\nInternal LB',    type: 'Load Balancer', parent: 'subnet-002' } },
  // EC2 Instances
  { group: 'nodes', data: { id: 'i-0abc1001a2b3c4d5e', label: 'prod-web-01\nt3.large',   type: 'EC2 Instance', parent: 'subnet-001' } },
  { group: 'nodes', data: { id: 'i-0abc1002a2b3c4d5e', label: 'prod-api-01\nm5.xlarge',  type: 'EC2 Instance', parent: 'subnet-001' } },
  { group: 'nodes', data: { id: 'i-0abc1003a2b3c4d5e', label: 'prod-worker-01\nc5.2xl',  type: 'EC2 Instance', parent: 'subnet-002' } },
  { group: 'nodes', data: { id: 'i-0abc1006', label: 'prod-worker-02\nc5.2xl',  type: 'EC2 Instance', parent: 'subnet-002' } },
  { group: 'nodes', data: { id: 'i-0abc1007', label: 'prod-db-proxy\nr5.2xl',   type: 'EC2 Instance', parent: 'subnet-003' } },
  // EBS volume and NAT gateway: the two resources the connectivity flow is most often opened for,
  // and both were missing from this fixture entirely.
  { group: 'nodes', data: { id: 'vol-0aa1122334455667', label: 'prod-web-01-data\n500 GiB gp3', type: 'EBS Volume', parent: 'subnet-001' } },
  { group: 'nodes', data: { id: 'nat-0aa11bb22cc33dd44', label: 'prod-nat-a\nNAT Gateway', type: 'NAT Gateway', parent: 'subnet-002' } },
  // RDS — its short id is shared with the EKS cluster in demoTopResources, which is the
  // collision the join refuses to guess at. See demoResourceCosts.
  { group: 'nodes', data: { id: 'xammer-prod', label: 'rds-prod-postgres\ndb.r5.large', type: 'RDS Instance', parent: 'subnet-003' } },
  // S3 and Lambda carry no VPC, so they file under "Outside any VPC"
  { group: 'nodes', data: { id: 'xammer-prod-assets', label: 'xammer-data-lake\nS3 Bucket', type: 'S3 Bucket' } },
  { group: 'nodes', data: { id: 'image-processor', label: 'image-processor\nLambda', type: 'Lambda Function' } },
  // Edges
  { group: 'edges', data: { id: 'e-igw-alb1', source: 'igw-001',         target: 'alb-prod-web-001', label: 'inbound' } },
  { group: 'edges', data: { id: 'e-alb1-ec2-1', source: 'alb-prod-web-001', target: 'i-0abc1001a2b3c4d5e', label: ':80'    } },
  { group: 'edges', data: { id: 'e-alb1-ec2-2', source: 'alb-prod-web-001', target: 'i-0abc1002a2b3c4d5e', label: ':80'    } },
  { group: 'edges', data: { id: 'e-alb2-w1',  source: 'alb-prod-api-001', target: 'i-0abc1003a2b3c4d5e', label: ':8080'  } },
  { group: 'edges', data: { id: 'e-alb2-w2',  source: 'alb-prod-api-001', target: 'i-0abc1006',      label: ':8080'  } },
  { group: 'edges', data: { id: 'e-ec2-rds',  source: 'i-0abc1007',       target: 'xammer-prod',     label: ':5432'  } },
  { group: 'edges', data: { id: 'e-w1-rds',   source: 'i-0abc1003a2b3c4d5e', target: 'i-0abc1007',   label: 'proxy'  } },
  { group: 'edges', data: { id: 'e-w2-rds',   source: 'i-0abc1006',       target: 'i-0abc1007',      label: 'proxy'  } },
  { group: 'edges', data: { id: 'e-ec2-s3',   source: 'i-0abc1003a2b3c4d5e', target: 'xammer-prod-assets', label: 's3' } },
  { group: 'edges', data: { id: 'e-vol-web',  source: 'vol-0aa1122334455667', target: 'i-0abc1001a2b3c4d5e', label: 'attached to' } },
  { group: 'edges', data: { id: 'e-w1-nat',   source: 'i-0abc1003a2b3c4d5e', target: 'nat-0aa11bb22cc33dd44', label: 'egress via' } },
  { group: 'edges', data: { id: 'e-lambda-s3', source: 'image-processor',  target: 'xammer-prod-assets', label: 'reads' } },
];

// ─── Generic empty fallback ───────────────────────────────────────────────────
export const demoGenericEmpty = {};
export const demoEmptyList: never[] = [];

// ─── /api/xamops/k8s/clusters ─────────────────────────────────────────────────
// `connected` is the backend's Container Insights check (K8sClusterInfo); `containerInsights` its detail.
const demoContainerInsights = (status: 'CONFIGURED' | 'NOT_CONFIGURED') => ({ status, checkedAt: '2026-10-12T08:00:00Z', reason: null, action: null });
export const demoK8sClusters = [
  { name: 'prod-eks-cluster',    region: 'us-east-1', version: '1.29', connected: true,  containerInsights: demoContainerInsights('CONFIGURED') },
  { name: 'staging-eks-cluster', region: 'us-east-1', version: '1.28', connected: false, containerInsights: demoContainerInsights('NOT_CONFIGURED') },
  { name: 'eu-eks-cluster',      region: 'eu-west-1', version: '1.29', connected: true,  containerInsights: demoContainerInsights('CONFIGURED') },
];

// ─── /api/cicd/github/runs ────────────────────────────────────────────────────
export const demoGithubRuns = [
  { id: 11001, name: 'Deploy to Production',  status: 'completed', conclusion: 'success', displayStatus: 'Success', html_url: '', updated_at: '2026-04-30T10:15:00Z', run_number: 142, workflow_id: 1001, repository: { full_name: 'xammer/cloud-app' } },
  { id: 11002, name: 'Build & Test',           status: 'completed', conclusion: 'success', displayStatus: 'Success', html_url: '', updated_at: '2026-04-30T09:45:00Z', run_number: 141, workflow_id: 1002, repository: { full_name: 'xammer/cloud-app' } },
  { id: 11003, name: 'Security Scan',          status: 'completed', conclusion: 'failure', displayStatus: 'Failed',  html_url: '', updated_at: '2026-04-29T16:00:00Z', run_number: 140, workflow_id: 1003, repository: { full_name: 'xammer/cloud-app' } },
  { id: 11004, name: 'Infrastructure Preview', status: 'completed', conclusion: 'success', displayStatus: 'Success', html_url: '', updated_at: '2026-04-29T14:30:00Z', run_number: 139, workflow_id: 1004, repository: { full_name: 'xammer/infra'      } },
];

// ─── /api/cicd/*/metrics ─────────────────────────────────────────────────────
export const demoCicdGithubMetrics = {
  successRate: 87.5,
  totalRuns: 48,
  failureCount: 6,
  avgDurationSeconds: 342,
  prevSuccessRate: 82.0,
  prevTotalRuns: 44,
  prevFailureCount: 8,
  prevAvgDurationSeconds: 378,
  dora: { deploymentFrequency: 1.4, mttr: 5400, changeFailureRate: 12.5 },
  dailyStats: [
    { date: '2026-05-22', successCount: 5, failureCount: 1, avgDuration: 320 },
    { date: '2026-05-23', successCount: 7, failureCount: 0, avgDuration: 298 },
    { date: '2026-05-24', successCount: 6, failureCount: 2, avgDuration: 361 },
    { date: '2026-05-25', successCount: 8, failureCount: 1, avgDuration: 344 },
    { date: '2026-05-26', successCount: 4, failureCount: 1, avgDuration: 390 },
    { date: '2026-05-27', successCount: 9, failureCount: 1, avgDuration: 312 },
    { date: '2026-05-28', successCount: 3, failureCount: 0, avgDuration: 330 },
  ],
  topFailingStages: [
    { name: 'Build', failureCount: 3 },
    { name: 'Security Scan', failureCount: 2 },
    { name: 'Deploy', failureCount: 1 },
  ],
  topFailingWorkflows: [
    { name: 'Security Scan', failureCount: 2, successRate: 50.0 },
    { name: 'Deploy to Production', failureCount: 2, successRate: 60.0 },
    { name: 'Build & Test', failureCount: 2, successRate: 80.0 },
  ],
};

export const demoCicdJenkinsMetrics = {
  successRate: 75.0,
  totalRuns: 20,
  failureCount: 5,
  avgDurationSeconds: 480,
  prevSuccessRate: 70.0,
  prevTotalRuns: 18,
  prevFailureCount: 6,
  prevAvgDurationSeconds: 520,
  dora: null,
  dailyStats: [
    { date: '2026-05-22', successCount: 2, failureCount: 1, avgDuration: 460 },
    { date: '2026-05-23', successCount: 3, failureCount: 1, avgDuration: 500 },
    { date: '2026-05-24', successCount: 2, failureCount: 0, avgDuration: 440 },
    { date: '2026-05-25', successCount: 4, failureCount: 2, avgDuration: 520 },
    { date: '2026-05-26', successCount: 2, failureCount: 1, avgDuration: 480 },
    { date: '2026-05-27', successCount: 2, failureCount: 0, avgDuration: 490 },
    { date: '2026-05-28', successCount: 0, failureCount: 0, avgDuration: 0 },
  ],
  topFailingStages: [
    { name: 'Test', failureCount: 3 },
    { name: 'Package', failureCount: 2 },
  ],
  topFailingWorkflows: [
    { name: 'nightly-build', failureCount: 3, successRate: 40.0 },
    { name: 'integration-tests', failureCount: 2, successRate: 60.0 },
  ],
};

// ─── /api/dev_ops_script ──────────────────────────────────────────────────────
//
// DevOps-in-the-Box script catalogue. Each script carries `cloudProviders` so the page can
// brand it and — once the shelf is scoped to the selected account's provider — so a GCP project
// shows GCP tooling instead of EC2/S3/RDS scripts. The catalogue used to be five AWS-only
// scripts with no provider tag at all, which is why every account (GCP and Azure included) was
// offered `EC2 Auto Shutdown` and `S3 Lifecycle Policy`.
//
// The three single-cloud shelves mirror each other: one bash shutdown, one terraform lifecycle,
// one python backup validator, and one ansible identity auditor — so every category pill
// (terraform / bash / python / ansible) is covered on each provider. `K8s Resource Limits` is
// genuinely cloud-agnostic (it patches Kubernetes deployments, not a cloud API), so it is tagged
// `multi-cloud` and surfaces on all three shelves.
export const demoDevOpsScripts = [
  // ── AWS ──
  { id: 1, name: 'EC2 Auto Shutdown',       cloudProviders: ['aws'],   description: 'Automatically stop idle EC2 instances outside business hours to save cost',    category: 'bash',      code: '#!/bin/bash\nregion=${1:-us-east-1}\necho "Stopping idle EC2 in $region..."\naws ec2 stop-instances --region $region ...',              downloads: 142, lastUpdated: '2026-04-01', version: '1.2.0', usage: 'bash auto-shutdown.sh us-east-1'     },
  { id: 2, name: 'S3 Lifecycle Policy',     cloudProviders: ['aws'],   description: 'Apply intelligent-tiering lifecycle policies to reduce long-term storage costs', category: 'terraform', code: 'resource "aws_s3_bucket_lifecycle_configuration" "example" {\n  bucket = var.bucket_id\n  rule { id = "tier" status = "Enabled" ... }\n}', downloads: 98,  lastUpdated: '2026-03-15', version: '2.0.1', usage: 'terraform apply -var bucket_id=my-bucket' },
  { id: 3, name: 'RDS Backup Validator',    cloudProviders: ['aws'],   description: 'Validate that all RDS instances have automated backups enabled with 7-day retention', category: 'python', code: 'import boto3\n\ndef check_rds_backups(region="us-east-1"):\n    client = boto3.client("rds", region_name=region)\n    ...',        downloads: 76,  lastUpdated: '2026-04-10', version: '1.0.3', usage: 'python rds_backup_check.py'          },
  { id: 4, name: 'IAM Policy Auditor',      cloudProviders: ['aws'],   description: 'Scan IAM policies for overly-permissive wildcards and generate a remediation report', category: 'ansible', code: '---\n- name: Audit IAM policies\n  hosts: localhost\n  tasks:\n    - name: List local policies ...',                            downloads: 120, lastUpdated: '2026-04-20', version: '1.3.1', usage: 'ansible-playbook iam-audit.yml'       },

  // ── GCP ──
  { id: 5, name: 'GCE Idle VM Shutdown',    cloudProviders: ['gcp'],   description: 'Stop idle Compute Engine VMs outside business hours to reduce spend',          category: 'bash',      code: '#!/bin/bash\nproject=${1:-xammer-analytics-prod}\necho "Stopping idle GCE VMs in $project..."\ngcloud compute instances stop ...',       downloads: 88,  lastUpdated: '2026-04-02', version: '1.1.0', usage: 'bash gce-idle-shutdown.sh xammer-analytics-prod' },
  { id: 6, name: 'Cloud Storage Lifecycle', cloudProviders: ['gcp'],   description: 'Apply Nearline/Coldline lifecycle rules to GCS buckets to cut storage cost',     category: 'terraform', code: 'resource "google_storage_bucket" "example" {\n  name = var.bucket_name\n  lifecycle_rule { action { type = "SetStorageClass" ... } }\n}', downloads: 61, lastUpdated: '2026-03-18', version: '1.4.0', usage: 'terraform apply -var bucket_name=my-bucket' },
  { id: 7, name: 'Cloud SQL Backup Validator', cloudProviders: ['gcp'], description: 'Confirm every Cloud SQL instance has automated backups with point-in-time recovery', category: 'python', code: 'from google.cloud import sql_v1\n\ndef check_cloudsql_backups(project):\n    client = sql_v1.SqlInstancesServiceClient()\n    ...',       downloads: 47,  lastUpdated: '2026-04-11', version: '1.0.2', usage: 'python cloudsql_backup_check.py'    },
  { id: 8, name: 'IAM Role Auditor',        cloudProviders: ['gcp'],   description: 'Flag primitive roles and broad IAM bindings at the project level',               category: 'ansible',  code: '---\n- name: Audit GCP IAM bindings\n  hosts: localhost\n  tasks:\n    - name: Get IAM policy ...',                                   downloads: 72,  lastUpdated: '2026-04-21', version: '1.2.0', usage: 'ansible-playbook gcp-iam-audit.yml'   },

  // ── Azure ──
  { id: 9,  name: 'VM Auto Deallocate',     cloudProviders: ['azure'], description: 'Deallocate idle Azure VMs outside business hours so you stop paying for compute', category: 'bash',     code: '#!/bin/bash\nrg=${1:-xammer-prod}\necho "Deallocating idle VMs in $rg..."\naz vm deallocate --resource-group $rg ...',                downloads: 69,  lastUpdated: '2026-04-03', version: '1.1.0', usage: 'bash vm-auto-deallocate.sh xammer-prod' },
  { id: 10, name: 'Blob Lifecycle Policy',  cloudProviders: ['azure'], description: 'Tier blobs to Cool/Archive on a schedule to reduce storage account cost',          category: 'terraform', code: 'resource "azurerm_storage_management_policy" "example" {\n  storage_account_id = var.account_id\n  rule { ... }\n}',                 downloads: 53,  lastUpdated: '2026-03-20', version: '1.3.0', usage: 'terraform apply -var account_id=...'   },
  { id: 11, name: 'SQL Backup Validator',   cloudProviders: ['azure'], description: 'Validate that Azure SQL databases have long-term retention backups configured',   category: 'python',    code: 'from azure.mgmt.sql import SqlManagementClient\n\ndef check_sql_backups(subscription_id):\n    ...',                               downloads: 41,  lastUpdated: '2026-04-12', version: '1.0.1', usage: 'python sql_backup_check.py'        },
  { id: 12, name: 'RBAC Role Auditor',      cloudProviders: ['azure'], description: 'Report Owner/Contributor assignments at the subscription scope for review',       category: 'ansible',  code: '---\n- name: Audit Azure RBAC assignments\n  hosts: localhost\n  tasks:\n    - name: List role assignments ...',                     downloads: 58,  lastUpdated: '2026-04-22', version: '1.1.0', usage: 'ansible-playbook azure-rbac-audit.yml' },

  // ── Multi-cloud (Kubernetes is the same API on every cloud) ──
  { id: 13, name: 'K8s Resource Limits',    cloudProviders: ['multi-cloud'], description: 'Enforce CPU and memory resource limits on all Kubernetes deployments via Ansible', category: 'ansible', code: '---\n- name: Apply K8s Resource Limits\n  hosts: localhost\n  tasks:\n    - name: Patch deployments ...',                        downloads: 54,  lastUpdated: '2026-02-28', version: '1.1.0', usage: 'ansible-playbook k8s-limits.yml'      },
];

// ─── CI/CD run detail (/api/cicd/github/runs/{owner}/{repo}/{runId}/...) ─────
// The pipeline modal's three tabs. These are keyed by run id so the one failing run in
// demoGithubRuns (11003 "Security Scan") actually reads as a failure, rather than every run
// showing the same canned analysis.
//
// Shapes come from types/cicdPipelines.ts and are NOT forgiving: FailureAnalysis.snippets,
// ErrorSnippet.lines, DiffSummary.commits and DiffSummary.changedFiles are all required arrays
// that the components `.map` and read `.length` on without guards.

const CICD_RUN_IDS = { deploy: 11001, build: 11002, security: 11003, infra: 11004 } as const;

// `status` must be one of success | failure | running | skipped | pending (GitHubStage).
export const demoCicdStages: Record<number, { name: string; status: string; duration: string }[]> = {
  [CICD_RUN_IDS.deploy]: [
    { name: 'Checkout',    status: 'success', duration: '8s'    },
    { name: 'Build',       status: 'success', duration: '2m 14s' },
    { name: 'Test',        status: 'success', duration: '3m 02s' },
    { name: 'Deploy',      status: 'success', duration: '1m 48s' },
    { name: 'Smoke Test',  status: 'success', duration: '42s'   },
  ],
  [CICD_RUN_IDS.build]: [
    { name: 'Checkout',     status: 'success', duration: '7s'    },
    { name: 'Install Deps', status: 'success', duration: '54s'   },
    { name: 'Lint',         status: 'success', duration: '28s'   },
    { name: 'Unit Tests',   status: 'success', duration: '2m 36s' },
    { name: 'Build',        status: 'success', duration: '1m 52s' },
  ],
  [CICD_RUN_IDS.security]: [
    { name: 'Checkout',          status: 'success', duration: '6s'    },
    { name: 'Dependency Audit',  status: 'success', duration: '41s'   },
    { name: 'SAST Scan',         status: 'failure', duration: '1m 18s' },
    { name: 'Container Scan',    status: 'skipped', duration: '-'     },
    { name: 'Report',            status: 'skipped', duration: '-'     },
  ],
  [CICD_RUN_IDS.infra]: [
    { name: 'Checkout',        status: 'success', duration: '6s'    },
    { name: 'Terraform Init',  status: 'success', duration: '22s'   },
    { name: 'Terraform Plan',  status: 'success', duration: '1m 08s' },
    { name: 'Policy Check',    status: 'success', duration: '19s'   },
  ],
};

export const demoCicdRunStages = (runId: number) =>
  demoCicdStages[runId] ?? demoCicdStages[CICD_RUN_IDS.deploy];

// fallback: false means "we identified the error" and the tab titles itself "Why it failed";
// true means "here are the last log lines", which is the honest answer for a run that passed.
export const demoCicdFailureAnalysis = (runId: number) => {
  if (runId === CICD_RUN_IDS.security) {
    return {
      fallback: false,
      snippets: [
        {
          matchLine: 3,
          lines: [
            'Run semgrep --config=p/security-audit --sarif --output=results.sarif',
            '  semgrep scan report',
            '  ────────────────────',
            '  ERROR: 2 blocking findings (severity: HIGH)',
            '    src/api/auth/session.ts:88  jwt-hardcoded-secret',
            '    src/api/upload/handler.ts:42  path-traversal',
            '  Blocking policy: fail on HIGH or above',
          ],
        },
        {
          matchLine: 2,
          lines: [
            '  Uploading SARIF report to code scanning',
            '  ────────────────────',
            'Error: Process completed with exit code 1.',
            '##[error]SAST Scan failed after 1m 18s',
          ],
        },
      ],
    };
  }
  return {
    fallback: true,
    snippets: [
      {
        matchLine: 4,
        lines: [
          '  Finished: build',
          '  Uploading artifacts',
          '    dist/ (14.2 MB)',
          '  Job succeeded',
          '##[section]Finishing: Complete job',
        ],
      },
    ],
  };
};

export const demoCicdDiffSummary = (runId: number) => {
  if (runId === CICD_RUN_IDS.security) {
    return {
      noPreviousSuccess: false,
      filesChanged: 4,
      commits: [
        { sha: 'a4f21c8', message: 'Add signed upload URLs for tenant assets', author: 'priya',  timestamp: new Date(Date.now() - 7200_000).toISOString() },
        { sha: '9db30e1', message: 'Refactor session token helper',            author: 'rohan',  timestamp: new Date(Date.now() - 10800_000).toISOString() },
        { sha: '1c7a94f', message: 'Bump semgrep ruleset to p/security-audit', author: 'akshay', timestamp: new Date(Date.now() - 14400_000).toISOString() },
      ],
      changedFiles: [
        'src/api/auth/session.ts',
        'src/api/upload/handler.ts',
        '.github/workflows/security-scan.yml',
        'package-lock.json',
      ],
    };
  }
  return {
    noPreviousSuccess: false,
    filesChanged: 2,
    commits: [
      { sha: '7e52ab0', message: 'Tighten retry budget on cost sync job', author: 'ananya', timestamp: new Date(Date.now() - 5400_000).toISOString() },
      { sha: '3f1d6c4', message: 'Add unit tests for budget alert rules', author: 'vijay',  timestamp: new Date(Date.now() - 9000_000).toISOString() },
    ],
    changedFiles: [
      'src/jobs/costSync.ts',
      'src/jobs/__tests__/budgetAlerts.test.ts',
    ],
  };
};

// Plain string — CicdLogViewer does `typeof text === 'string' ? text : JSON.stringify(text)`,
// so anything else renders as a JSON blob.
export const demoCicdRunLog = (runId: number) =>
  runId === CICD_RUN_IDS.security
    ? [
        '##[section]Starting: Checkout',
        'Syncing repository: xammer/cloud-app',
        '##[section]Finishing: Checkout',
        '##[section]Starting: Dependency Audit',
        '  found 0 vulnerabilities',
        '##[section]Finishing: Dependency Audit',
        '##[section]Starting: SAST Scan',
        'Run semgrep --config=p/security-audit --sarif --output=results.sarif',
        '  semgrep scan report',
        '  ERROR: 2 blocking findings (severity: HIGH)',
        '    src/api/auth/session.ts:88  jwt-hardcoded-secret',
        '    src/api/upload/handler.ts:42  path-traversal',
        'Error: Process completed with exit code 1.',
        '##[error]SAST Scan failed after 1m 18s',
      ].join('\n')
    : [
        '##[section]Starting: Checkout',
        'Syncing repository: xammer/cloud-app',
        '##[section]Finishing: Checkout',
        '##[section]Starting: Build',
        '  vite v5.4.0 building for production...',
        '  ✓ 1842 modules transformed',
        '##[section]Finishing: Build',
        '##[section]Starting: Test',
        '  Test Files  150 passed (150)',
        '       Tests  2045 passed (2045)',
        '##[section]Finishing: Test',
        '  Job succeeded',
      ].join('\n');

// ─── /api/dbops/*/summary ─────────────────────────────────────────────────────
export const demoDbSavingsSummary = {
  totalDbMonthlyCost: 2840.00,
  totalInstances: 8,
  idleInstances: 2,
  idleSavingsPotential: 280.00,
  rightsizingCandidates: 3,
  rightsizingSavingsPotential: 440.00,
  snapshotWasteCost: 64.00,
  totalPotentialSavings: 784.00,
  savingsPercentage: 27.6,
};

export const demoDbInstances = [
  { instanceId: 'rds-prod-001', instanceClass: 'db.m5.xlarge', engine: 'postgres', engineVersion: '15.4', status: 'available', region: 'us-east-1', multiAz: 'true',  storageType: 'gp3', allocatedStorage: 200, publiclyAccessible: false, storageEncrypted: true,  backupEnabled: true, backupRetentionDays: '7', endpoint: 'rds-prod-001.us-east-1.rds.amazonaws.com', estimatedMonthlyCost: 680.00, maxConnections: 1000 },
  { instanceId: 'rds-prod-002', instanceClass: 'db.r5.large',  engine: 'mysql',    engineVersion: '8.0.35', status: 'available', region: 'us-east-1', multiAz: 'false', storageType: 'gp2', allocatedStorage: 100, publiclyAccessible: false, storageEncrypted: false, backupEnabled: true, backupRetentionDays: '7', endpoint: 'rds-prod-002.us-east-1.rds.amazonaws.com', estimatedMonthlyCost: 420.00, maxConnections: 500  },
  { instanceId: 'rds-staging-001', instanceClass: 'db.t3.medium', engine: 'postgres', engineVersion: '15.4', status: 'available', region: 'eu-west-1', multiAz: 'false', storageType: 'gp2', allocatedStorage: 50, publiclyAccessible: false, storageEncrypted: true, backupEnabled: true, backupRetentionDays: '3', endpoint: 'rds-staging-001.eu-west-1.rds.amazonaws.com', estimatedMonthlyCost: 140.00, maxConnections: 200 },
];

export const demoDbCosts = [
  { service: 'Amazon RDS', region: 'us-east-1', cost: 1680.00, percentOfTotal: 59.2 },
  { service: 'Amazon RDS', region: 'eu-west-1', cost:  620.00, percentOfTotal: 21.8 },
  { service: 'DB Snapshots', region: 'us-east-1', cost: 280.00, percentOfTotal: 9.9 },
  { service: 'DB Storage',   region: 'us-east-1', cost: 260.00, percentOfTotal: 9.1 },
];

export const demoDbIdle = [
  { instanceId: 'rds-dev-001',  instanceClass: 'db.t3.small', engine: 'mysql',    region: 'us-east-1', avgCpuPercent: 1.2, avgConnections: 0, estimatedMonthlyCost: 80.00, potentialSavings: 80.00, recommendation: 'Stop or delete — zero connections for 30 days' },
  { instanceId: 'rds-test-002', instanceClass: 'db.t3.micro', engine: 'postgres', region: 'eu-west-1', avgCpuPercent: 0.4, avgConnections: 0, estimatedMonthlyCost: 40.00, potentialSavings: 40.00, recommendation: 'Stop or delete — zero connections for 45 days' },
];

export const demoDbRightsizing = [
  { instanceId: 'rds-prod-002',    currentInstanceClass: 'db.r5.large',   recommendedInstanceClass: 'db.t3.medium', engine: 'mysql',    region: 'us-east-1', avgCpuPercent: 8.4, avgFreeableMemoryMb: 14200, currentMonthlyCost: 420.00, recommendedMonthlyCost: 140.00, estimatedSavings: 280.00, reason: 'CPU below 10%, memory utilisation low over 30 days' },
  { instanceId: 'rds-staging-001', currentInstanceClass: 'db.t3.medium', recommendedInstanceClass: 'db.t3.small',  engine: 'postgres', region: 'eu-west-1', avgCpuPercent: 4.2, avgFreeableMemoryMb: 3600,  currentMonthlyCost: 140.00, recommendedMonthlyCost: 80.00,  estimatedSavings:  60.00, reason: 'Average CPU below 5%, memory headroom available'    },
];

// ─── /api/xamops/aiops/* enhanced data ───────────────────────────────────────
export const demoAIOpsFilterOptions = {
  providers: ['OPENAI', 'ANTHROPIC', 'GEMINI'],
  models: ['gpt-4o', 'gpt-4o-mini', 'claude-sonnet-4-6', 'claude-haiku-4-5', 'gemini-2.0-flash'],
  agents: ['backend-agent', 'data-agent', 'frontend-agent'],
};

export const demoAIOpsModelDailyAnalysis = {
  labels: ['Apr 24', 'Apr 25', 'Apr 26', 'Apr 27', 'Apr 28', 'Apr 29', 'Apr 30'],
  models: ['gpt-4o', 'claude-sonnet-4-6', 'gemini-2.0-flash'],
  costByModel: {
    'gpt-4o':             [14.2, 15.8, 13.6, 16.4, 15.9, 17.2, 16.8],
    'claude-sonnet-4-6':  [10.8, 11.4, 10.2, 12.1, 11.6, 12.8, 11.9],
    'gemini-2.0-flash':   [ 5.4,  5.8,  5.2,  6.1,  5.7,  6.4,  5.9],
  },
  tokensByModel: {
    'gpt-4o':            [2100000, 2340000, 2010000, 2420000, 2350000, 2540000, 2480000],
    'claude-sonnet-4-6': [1580000, 1680000, 1500000, 1780000, 1710000, 1880000, 1750000],
    'gemini-2.0-flash':  [ 800000,  860000,  770000,  900000,  840000,  950000,  870000],
  },
};

export const demoAIOpsInsightsSummary = {
  insights: [
    { id: 'i-001', type: 'COST_OPTIMIZATION', severity: 'ACTIONABLE', title: 'Route batch jobs to Gemini Flash', description: 'Batch processing workloads could save 60% by routing to Gemini 2.0 Flash instead of GPT-4o', impact: '$280/month', actionable: true,  actionLabel: 'Create Routing Rule', metadata: {} },
    { id: 'i-002', type: 'USAGE_PATTERN',     severity: 'INFO',       title: 'Peak usage 9–11am weekdays',     description: 'Request volume spikes 3× during morning hours — consider pre-warming or rate limiting',  impact: null,         actionable: false, actionLabel: null,                  metadata: {} },
    { id: 'i-003', type: 'ANOMALY',           severity: 'WARNING',    title: 'OpenAI spend 42% above baseline', description: 'April 18 showed unusual spike in OpenAI costs. Investigate potential runaway requests.',  impact: '$42 excess', actionable: true,  actionLabel: 'View Anomaly',        metadata: {} },
  ],
  totalInsights: 3,
  actionableCount: 2,
  estimatedSavingsUsd: 280.00,
  generatedAt: new Date().toISOString(),
};

export const demoAIOpsRoutingStats = {
  totalRoutedRequests: 0,
  estimatedSavingsUsd: 0,
  actualSpendUsd: 0,
  wouldHaveSpentUsd: 0,
  rules: [],
  savingsByRule: [],
};

export const demoAIOpsTeamAnalytics = {
  teams: [
    { teamName: 'Backend Team',  requests: 68400, totalTokens: 48200000, cost: 620.40, avgLatencyMs: 980, modelsUsed: 3, costPct: 48.3 },
    { teamName: 'Frontend Team', requests: 41200, totalTokens: 28400000, cost: 382.20, avgLatencyMs: 740, modelsUsed: 2, costPct: 29.7 },
    { teamName: 'Data Science',  requests: 33000, totalTokens: 18400000, cost: 282.00, avgLatencyMs: 620, modelsUsed: 2, costPct: 22.0 },
  ],
  costTrend: {
    labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'],
    seriesByTeam: {
      'Backend Team':  [280, 340, 390, 420, 460, 620],
      'Frontend Team': [180, 220, 260, 290, 320, 382],
      'Data Science':  [120, 160, 190, 220, 250, 282],
    },
  },
  totalTeams: 3,
  totalCost: 1284.60,
};

export const demoAIOpsRequestLogs = {
  content: [
    { id: 1001, timestamp: '2026-04-30T10:14:32Z', provider: 'OPENAI',    model: 'gpt-4o',             agentName: 'backend-agent',  inputTokens: 1240, outputTokens: 480, cost: 0.0242, latencyMs: 1840, statusCode: 200, error: false },
    { id: 1002, timestamp: '2026-04-30T10:12:18Z', provider: 'ANTHROPIC', model: 'claude-sonnet-4-6',  agentName: null,             inputTokens: 860,  outputTokens: 320, cost: 0.0148, latencyMs: 960,  statusCode: 200, error: false },
    { id: 1003, timestamp: '2026-04-30T10:10:45Z', provider: 'GEMINI',    model: 'gemini-2.0-flash',   agentName: 'data-agent',     inputTokens: 2100, outputTokens: 840, cost: 0.0084, latencyMs: 520,  statusCode: 200, error: false },
    { id: 1004, timestamp: '2026-04-30T10:08:22Z', provider: 'OPENAI',    model: 'gpt-4o-mini',        agentName: null,             inputTokens: 420,  outputTokens: 180, cost: 0.0024, latencyMs: 480,  statusCode: 200, error: false },
    { id: 1005, timestamp: '2026-04-30T10:06:11Z', provider: 'ANTHROPIC', model: 'claude-haiku-4-5',   agentName: 'frontend-agent', inputTokens: 640,  outputTokens: 240, cost: 0.0044, latencyMs: 380,  statusCode: 200, error: false },
  ],
  page: 0, size: 10, totalElements: 142600, totalPages: 14260,
};

export const demoAIOpsPerformanceMetrics = {
  latencyByModel: [
    { model: 'gpt-4o',           provider: 'OPENAI',    p50: 1240, p95: 2840, p99: 4200, avgLatencyMs: 1420, totalRequests: 42000 },
    { model: 'claude-sonnet-4-6',provider: 'ANTHROPIC', p50: 840,  p95: 1980, p99: 2840, avgLatencyMs: 980,  totalRequests: 28000 },
    { model: 'gemini-2.0-flash', provider: 'GEMINI',    p50: 420,  p95: 980,  p99: 1420, avgLatencyMs: 540,  totalRequests: 33000 },
  ],
  errorRateTrend: [
    { date: '2026-04-24', totalRequests: 18400, errors: 92,  errorRate: 0.5 },
    { date: '2026-04-25', totalRequests: 19800, errors: 99,  errorRate: 0.5 },
    { date: '2026-04-26', totalRequests: 17600, errors: 106, errorRate: 0.6 },
    { date: '2026-04-27', totalRequests: 21200, errors: 127, errorRate: 0.6 },
    { date: '2026-04-28', totalRequests: 20400, errors: 102, errorRate: 0.5 },
    { date: '2026-04-29', totalRequests: 22400, errors: 112, errorRate: 0.5 },
    { date: '2026-04-30', totalRequests: 22800, errors: 137, errorRate: 0.6 },
  ],
  latencyDistribution: [
    { bucket: '0-500ms',    count: 42000 },
    { bucket: '500-1000ms', count: 38600 },
    { bucket: '1-2s',       count: 28400 },
    { bucket: '2-5s',       count: 18200 },
    { bucket: '5s+',        count:  4200 },
  ],
  modelReliability: [
    { model: 'gpt-4o',           provider: 'OPENAI',    totalRequests: 42000, errorCount: 210, errorRate: 0.5, avgLatencyMs: 1420, reliabilityScore: 96.8 },
    { model: 'claude-sonnet-4-6',provider: 'ANTHROPIC', totalRequests: 28000, errorCount: 140, errorRate: 0.5, avgLatencyMs: 980,  reliabilityScore: 97.2 },
    { model: 'gemini-2.0-flash', provider: 'GEMINI',    totalRequests: 33000, errorCount: 198, errorRate: 0.6, avgLatencyMs: 540,  reliabilityScore: 96.4 },
  ],
};

export const demoAIOpsComputeMetrics = {
  totalRequests: 142600,
  totalTokens: 105600000,
  totalComputeTimeSec: 124200,
  totalCost: 1284.60,
  providerBreakdown: [
    { provider: 'OPENAI',    totalRequests: 68400, totalInputTokens: 42000000, totalOutputTokens: 18000000, totalCost: 620.40, avgLatencyMs: 1240, computeTimeSec: 54200 },
    { provider: 'ANTHROPIC', totalRequests: 41200, totalInputTokens: 28400000, totalOutputTokens: 10200000, totalCost: 482.20, avgLatencyMs: 980,  computeTimeSec: 42400 },
    { provider: 'GEMINI',    totalRequests: 33000, totalInputTokens: 14400000, totalOutputTokens:  5600000, totalCost: 182.00, avgLatencyMs: 540,  computeTimeSec: 27600 },
  ],
  dailyTrend: {
    labels: ['Apr 24', 'Apr 25', 'Apr 26', 'Apr 27', 'Apr 28', 'Apr 29', 'Apr 30'],
    inputTokens:     [13400000, 14800000, 12800000, 15200000, 14600000, 16200000, 15800000],
    outputTokens:    [ 4200000,  4600000,  4000000,  4800000,  4600000,  5100000,  5000000],
    computeTimeSec:  [    16400,    18200,    15600,    18800,    18000,    20200,    19400],
  },
  modelAllocation: [
    { model: 'gpt-4o',           provider: 'OPENAI',    requests: 42000, totalTokens: 48000000, cost: 480.20, computeTimeSec: 38400, pctOfTotalCompute: 40.2 },
    { model: 'claude-sonnet-4-6',provider: 'ANTHROPIC', requests: 28000, totalTokens: 36800000, cost: 342.80, computeTimeSec: 32000, pctOfTotalCompute: 30.8 },
    { model: 'gemini-2.0-flash', provider: 'GEMINI',    requests: 33000, totalTokens: 18400000, cost: 182.00, computeTimeSec: 22800, pctOfTotalCompute: 22.0 },
    { model: 'gpt-4o-mini',      provider: 'OPENAI',    requests: 26400, totalTokens: 18200000, cost: 140.20, computeTimeSec: 14400, pctOfTotalCompute:  7.0 },
  ],
};

export const demoAIOpsInferenceOverview = {
  totalEndpoints: 5, activeEndpoints: 4, degradedEndpoints: 1,
  totalCost: 1284.60, avgLatency: 892,
  endpoints: [
    { id: 1, provider: 'OPENAI',    model: 'gpt-4o',           displayName: 'GPT-4o Production', status: 'ACTIVE',   totalRequests: 42000, totalCost: 480.20, avgLatencyMs: 1420, errorRate: 0.5, uptimePct: 99.8, lastRequestAt: '2026-04-30T10:14:32Z', createdAt: '2026-01-15T00:00:00Z' },
    { id: 2, provider: 'ANTHROPIC', model: 'claude-sonnet-4-6',displayName: 'Claude Sonnet',     status: 'ACTIVE',   totalRequests: 28000, totalCost: 342.80, avgLatencyMs: 980,  errorRate: 0.5, uptimePct: 99.9, lastRequestAt: '2026-04-30T10:12:18Z', createdAt: '2026-01-20T00:00:00Z' },
    { id: 3, provider: 'GEMINI',    model: 'gemini-2.0-flash', displayName: 'Gemini Flash',      status: 'ACTIVE',   totalRequests: 33000, totalCost: 182.00, avgLatencyMs: 540,  errorRate: 0.6, uptimePct: 99.7, lastRequestAt: '2026-04-30T10:10:45Z', createdAt: '2026-02-01T00:00:00Z' },
    { id: 4, provider: 'OPENAI',    model: 'gpt-4o-mini',      displayName: 'GPT-4o Mini',       status: 'ACTIVE',   totalRequests: 26400, totalCost: 140.20, avgLatencyMs: 480,  errorRate: 0.3, uptimePct: 99.9, lastRequestAt: '2026-04-30T10:08:22Z', createdAt: '2026-02-15T00:00:00Z' },
    { id: 5, provider: 'ANTHROPIC', model: 'claude-haiku-4-5', displayName: 'Claude Haiku',      status: 'DEGRADED', totalRequests: 13200, totalCost: 139.40, avgLatencyMs: 2840, errorRate: 4.2, uptimePct: 94.2, lastRequestAt: '2026-04-30T09:20:00Z', createdAt: '2026-03-01T00:00:00Z' },
  ],
};

export const demoAIOpsApiKeys = [
  { id: 1, provider: 'OPENAI',    displayName: 'GPT-4o Production Key', maskedKey: 'sk-...abc1',     status: 'ACTIVE', healthStatus: 'HEALTHY', requestCount: 68400, errorCount: 342, lastUsedAt: '2026-04-30T10:14:32Z', lastErrorAt: null, lastErrorMessage: null, usageLimit: null, createdAt: '2026-01-15T00:00:00Z' },
  { id: 2, provider: 'ANTHROPIC', displayName: 'Claude API Key',        maskedKey: 'sk-ant-...def2', status: 'ACTIVE', healthStatus: 'HEALTHY', requestCount: 41200, errorCount: 206, lastUsedAt: '2026-04-30T10:12:18Z', lastErrorAt: null, lastErrorMessage: null, usageLimit: null, createdAt: '2026-01-20T00:00:00Z' },
  { id: 3, provider: 'GEMINI',    displayName: 'Gemini API Key',        maskedKey: 'AIza...ghi3',    status: 'ACTIVE', healthStatus: 'HEALTHY', requestCount: 33000, errorCount: 198, lastUsedAt: '2026-04-30T10:10:45Z', lastErrorAt: null, lastErrorMessage: null, usageLimit: null, createdAt: '2026-02-01T00:00:00Z' },
];

export const demoAIOPsBudgetSummary = {
  totalBudgetUsd: 2000.00,
  totalSpendUsd: 1284.60,
  overallUsagePct: 64.2,
  activeBudgetCount: 2,
  alertsThisMonth: 1,
  budgets: [
    { budgetId: 1, budgetName: 'Monthly AI Budget', providerConfigId: null, providerName: null,     monthlyLimitUsd: 1500, currentSpendUsd: 1284.60, usagePct: 85.6, autoDisable: false, status: 'ACTIVE', thresholds: [75, 90, 100], breachedThresholds: [75], projectedSpend: 1485.00, burnRate: 41.44, estimatedRunoutDay: 5  },
    { budgetId: 2, budgetName: 'OpenAI Budget',     providerConfigId: 1,    providerName: 'OPENAI', monthlyLimitUsd: 800,  currentSpendUsd: 620.40,  usagePct: 77.6, autoDisable: true,  status: 'ACTIVE', thresholds: [75, 90, 100], breachedThresholds: [75], projectedSpend: 716.00,  burnRate: 20.01, estimatedRunoutDay: 12 },
  ],
  recentAlerts: [],
};

// ─── /api/xamops/eks/{cluster}/dashboard ─────────────────────────────────────
/** An ISO time `minutes` before the demo loaded, so "started 2m ago" style fields stay current. */
const eksAgo = (minutes: number) => new Date(Date.now() - minutes * 60_000).toISOString();

export const demoEksDashboard = {
  lastSyncedAt: new Date().toISOString(),
  clusterOverview: {
    totalNodes: 6,
    totalNamespaces: 8,
    // The agent counts these from the same pod list it sends (k8sPods below: 16 running, 2 pending).
    totalPods: 18,
    runningPods: 16,
    pendingPods: 2,
    failedPods: 0,
    cpuUsageMillicores: 12480,
    cpuCapacityMillicores: 24000,
    cpuUsagePercent: 52.0,
    memoryUsageBytes: 42949672960,
    memoryCapacityBytes: 68719476736,
    memoryUsagePercent: 62.5,
  },
  costMetrics: {
    dailyCost: 48.60,
    monthlyCost: 1480.20,
    nodeCosts: [
      { nodeName: 'ip-10-0-1-101.us-east-1.compute.internal', instanceType: 'm5.xlarge',  hourlyRate: 0.192, dailyCost: 4.61, cpuUsagePercent: 58.0 },
      { nodeName: 'ip-10-0-1-102.us-east-1.compute.internal', instanceType: 'm5.xlarge',  hourlyRate: 0.192, dailyCost: 4.61, cpuUsagePercent: 47.0 },
      { nodeName: 'ip-10-0-1-103.us-east-1.compute.internal', instanceType: 'm5.2xlarge', hourlyRate: 0.384, dailyCost: 9.22, cpuUsagePercent: 61.0 },
      { nodeName: 'ip-10-0-1-104.us-east-1.compute.internal', instanceType: 'c5.xlarge',  hourlyRate: 0.170, dailyCost: 4.08, cpuUsagePercent: 44.0 },
      { nodeName: 'ip-10-0-1-105.us-east-1.compute.internal', instanceType: 'c5.xlarge',  hourlyRate: 0.170, dailyCost: 4.08, cpuUsagePercent: 38.0 },
      { nodeName: 'ip-10-0-1-106.us-east-1.compute.internal', instanceType: 'r5.large',   hourlyRate: 0.126, dailyCost: 3.02, cpuUsagePercent: 31.0 },
    ],
    namespaceCosts: [
      { namespace: 'production',  dailyCost: 22.40, monthlyCost: 672.00,  cpuUsageMillicores: 6200, memoryUsageMb: 12288, podCount: 24, costPercentage: 45.4 },
      { namespace: 'staging',     dailyCost: 12.80, monthlyCost: 384.00,  cpuUsageMillicores: 3400, memoryUsageMb:  8192, podCount: 14, costPercentage: 26.3 },
      { namespace: 'monitoring',  dailyCost:  8.20, monthlyCost: 246.00,  cpuUsageMillicores: 1800, memoryUsageMb:  6144, podCount:  8, costPercentage: 16.6 },
      { namespace: 'kube-system', dailyCost:  5.20, monthlyCost: 156.00,  cpuUsageMillicores:  880, memoryUsageMb:  3072, podCount: 12, costPercentage: 10.6 },
    ],
  },
  securityMetrics: {
    totalEvents: 3,
    eventsByPriority: { WARNING: 2, NOTICE: 1 },
    alerts: [
      { rule: 'Terminal shell in container', priority: 'WARNING', count: 2, lastSeen: '2026-04-30T08:12:00Z', namespace: 'staging' },
      { rule: 'Read sensitive file',         priority: 'NOTICE',  count: 1, lastSeen: '2026-04-29T14:44:00Z', namespace: 'production' },
    ],
  },
  resourceUtilization: {
    nodes: [
      { nodeName: 'ip-10-0-1-101', cpuUsagePercent: 58.0, memoryUsagePercent: 64.0, cpuRequestsPercent: 72.0, memoryRequestsPercent: 68.0 },
      { nodeName: 'ip-10-0-1-102', cpuUsagePercent: 47.0, memoryUsagePercent: 59.0, cpuRequestsPercent: 61.0, memoryRequestsPercent: 62.0 },
      { nodeName: 'ip-10-0-1-103', cpuUsagePercent: 61.0, memoryUsagePercent: 67.0, cpuRequestsPercent: 74.0, memoryRequestsPercent: 70.0 },
      { nodeName: 'ip-10-0-1-104', cpuUsagePercent: 44.0, memoryUsagePercent: 51.0, cpuRequestsPercent: 55.0, memoryRequestsPercent: 58.0 },
      { nodeName: 'ip-10-0-1-105', cpuUsagePercent: 38.0, memoryUsagePercent: 48.0, cpuRequestsPercent: 50.0, memoryRequestsPercent: 52.0 },
      { nodeName: 'ip-10-0-1-106', cpuUsagePercent: 31.0, memoryUsagePercent: 42.0, cpuRequestsPercent: 40.0, memoryRequestsPercent: 45.0 },
    ],
  },
  // k8sNodes: the agent's k8s-resources node shape (xamops-agent collector NodeDetail): labels with
  // the managed node group, Karpenter NodePool and capacity type, conditions, allocatable quantities.
  // ip-10-0-1-106 carries neither group label, so it shows as Unmanaged.
  k8sNodes: [
    { name: 'ip-10-0-1-101', instanceType: 'm5.xlarge', capacityType: 'on-demand', zone: 'us-east-1a', kubeletVersion: 'v1.29.3-eks-ae9a62a', internalIp: '10.0.1.101', age: '2026-09-12T08:00:00Z', unschedulable: false,
      labels: { 'eks.amazonaws.com/nodegroup': 'general', 'eks.amazonaws.com/capacityType': 'ON_DEMAND', 'node.kubernetes.io/instance-type': 'm5.xlarge', 'topology.kubernetes.io/zone': 'us-east-1a' },
      capacityCpu: '4', capacityMemory: '16106116Ki', capacityPods: '58', allocatableCpu: '3920m', allocatableMemory: '15147652Ki', allocatablePods: '58',
      conditions: [{ type: 'Ready', status: 'True' }, { type: 'MemoryPressure', status: 'False' }, { type: 'DiskPressure', status: 'False' }, { type: 'PIDPressure', status: 'False' }] },
    { name: 'ip-10-0-1-102', instanceType: 'm5.xlarge', capacityType: 'spot', zone: 'us-east-1b', kubeletVersion: 'v1.29.3-eks-ae9a62a', internalIp: '10.0.1.102', age: '2026-10-06T11:20:00Z', unschedulable: false,
      labels: { 'karpenter.sh/nodepool': 'default', 'karpenter.sh/capacity-type': 'spot', 'node.kubernetes.io/instance-type': 'm5.xlarge', 'topology.kubernetes.io/zone': 'us-east-1b' },
      capacityCpu: '4', capacityMemory: '16106116Ki', capacityPods: '58', allocatableCpu: '3920m', allocatableMemory: '15147652Ki', allocatablePods: '58',
      conditions: [{ type: 'Ready', status: 'True' }, { type: 'MemoryPressure', status: 'False' }, { type: 'DiskPressure', status: 'False' }, { type: 'PIDPressure', status: 'False' }] },
    { name: 'ip-10-0-1-103', instanceType: 'm5.2xlarge', capacityType: 'on-demand', zone: 'us-east-1c', kubeletVersion: 'v1.29.3-eks-ae9a62a', internalIp: '10.0.1.103', age: '2026-09-12T08:00:00Z', unschedulable: false,
      labels: { 'eks.amazonaws.com/nodegroup': 'general', 'eks.amazonaws.com/capacityType': 'ON_DEMAND', 'node.kubernetes.io/instance-type': 'm5.2xlarge', 'topology.kubernetes.io/zone': 'us-east-1c' },
      capacityCpu: '8', capacityMemory: '32498112Ki', capacityPods: '58', allocatableCpu: '7910m', allocatableMemory: '31482304Ki', allocatablePods: '58',
      conditions: [{ type: 'Ready', status: 'True' }, { type: 'MemoryPressure', status: 'False' }, { type: 'DiskPressure', status: 'False' }, { type: 'PIDPressure', status: 'False' }] },
    { name: 'ip-10-0-1-104', instanceType: 'c5.xlarge', capacityType: 'spot', zone: 'us-east-1a', kubeletVersion: 'v1.29.3-eks-ae9a62a', internalIp: '10.0.1.104', age: '2026-10-08T02:45:00Z', unschedulable: false,
      labels: { 'karpenter.sh/nodepool': 'default', 'karpenter.sh/capacity-type': 'spot', 'node.kubernetes.io/instance-type': 'c5.xlarge', 'topology.kubernetes.io/zone': 'us-east-1a' },
      capacityCpu: '4', capacityMemory: '7934620Ki', capacityPods: '58', allocatableCpu: '3920m', allocatableMemory: '6976156Ki', allocatablePods: '58',
      conditions: [{ type: 'Ready', status: 'True' }, { type: 'MemoryPressure', status: 'False' }, { type: 'DiskPressure', status: 'False' }, { type: 'PIDPressure', status: 'False' }] },
    { name: 'ip-10-0-1-105', instanceType: 'c5.xlarge', capacityType: 'spot', zone: 'us-east-1b', kubeletVersion: 'v1.29.3-eks-ae9a62a', internalIp: '10.0.1.105', age: '2026-10-09T19:10:00Z', unschedulable: false,
      labels: { 'karpenter.sh/nodepool': 'default', 'karpenter.sh/capacity-type': 'spot', 'node.kubernetes.io/instance-type': 'c5.xlarge', 'topology.kubernetes.io/zone': 'us-east-1b' },
      capacityCpu: '4', capacityMemory: '7934620Ki', capacityPods: '58', allocatableCpu: '3920m', allocatableMemory: '6976156Ki', allocatablePods: '58',
      conditions: [{ type: 'Ready', status: 'True' }, { type: 'MemoryPressure', status: 'False' }, { type: 'DiskPressure', status: 'False' }, { type: 'PIDPressure', status: 'False' }] },
    { name: 'ip-10-0-1-106', instanceType: 'r5.large', capacityType: 'on-demand', zone: 'us-east-1c', kubeletVersion: 'v1.29.3-eks-ae9a62a', internalIp: '10.0.1.106', age: '2026-08-30T14:00:00Z', unschedulable: false,
      labels: { 'node.kubernetes.io/instance-type': 'r5.large', 'topology.kubernetes.io/zone': 'us-east-1c' },
      capacityCpu: '2', capacityMemory: '16106116Ki', capacityPods: '29', allocatableCpu: '1930m', allocatableMemory: '15371444Ki', allocatablePods: '29',
      conditions: [{ type: 'Ready', status: 'True' }, { type: 'MemoryPressure', status: 'False' }, { type: 'DiskPressure', status: 'False' }, { type: 'PIDPressure', status: 'False' }] },
  ],
  // k8sPods: preferred by hooks over workloadHealth.pods; each pod needs containers[] for the Containers tab
  k8sPods: [
    { name: 'api-server-6d8f7b9c4-xk2pq',  namespace: 'production',  phase: 'Running', qosClass: 'Guaranteed', nodeName: 'ip-10-0-1-101', cpuUsage: 320,  memoryUsage: 512,  podIp: '10.0.1.20', age: '18d', ownerKind: 'ReplicaSet', ownerName: 'api-server-6d8f7b9c4',  cpuRequest: 256,  memoryRequest: 512,  cpuLimit: 512,  memoryLimit: 1024, containers: [{ name: 'api-server',   image: 'xammer/api-server:v2.4.1',   state: 'running', ready: true, restartCount: 0, cpuRequest: '256m', cpuLimit: '512m', memoryRequest: '512Mi', memoryLimit: '1Gi'  }] },
    { name: 'api-server-6d8f7b9c4-ml9wr',  namespace: 'production',  phase: 'Running', qosClass: 'Guaranteed', nodeName: 'ip-10-0-1-102', cpuUsage: 280,  memoryUsage: 488,  podIp: '10.0.1.21', age: '18d', ownerKind: 'ReplicaSet', ownerName: 'api-server-6d8f7b9c4',  cpuRequest: 256,  memoryRequest: 512,  cpuLimit: 512,  memoryLimit: 1024, containers: [{ name: 'api-server',   image: 'xammer/api-server:v2.4.1',   state: 'running', ready: true, restartCount: 0, cpuRequest: '256m', cpuLimit: '512m', memoryRequest: '512Mi', memoryLimit: '1Gi'  }] },
    { name: 'api-server-6d8f7b9c4-rz8tq',  namespace: 'production',  phase: 'Running', qosClass: 'Guaranteed', nodeName: 'ip-10-0-1-103', cpuUsage: 295,  memoryUsage: 500,  podIp: '10.0.1.22', age: '18d', ownerKind: 'ReplicaSet', ownerName: 'api-server-6d8f7b9c4',  cpuRequest: 256,  memoryRequest: 512,  cpuLimit: 512,  memoryLimit: 1024, containers: [{ name: 'api-server',   image: 'xammer/api-server:v2.4.1',   state: 'running', ready: true, restartCount: 1, cpuRequest: '256m', cpuLimit: '512m', memoryRequest: '512Mi', memoryLimit: '1Gi'  }] },
    { name: 'worker-7c9f4d5e2-nt3vb',       namespace: 'production',  phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-103', cpuUsage: 180,  memoryUsage: 256,  podIp: '10.0.1.23', age: '12d', ownerKind: 'ReplicaSet', ownerName: 'worker-7c9f4d5e2',      cpuRequest: 100,  memoryRequest: 256,  cpuLimit: 400,  memoryLimit: 512,  containers: [{ name: 'worker',       image: 'xammer/worker:v1.8.0',       state: 'running', ready: true, restartCount: 0, cpuRequest: '100m', cpuLimit: '400m', memoryRequest: '256Mi', memoryLimit: '512Mi' }] },
    { name: 'worker-7c9f4d5e2-pk4cz',       namespace: 'production',  phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-104', cpuUsage: 165,  memoryUsage: 244,  podIp: '10.0.1.24', age: '12d', ownerKind: 'ReplicaSet', ownerName: 'worker-7c9f4d5e2',      cpuRequest: 100,  memoryRequest: 256,  cpuLimit: 400,  memoryLimit: 512,  containers: [{ name: 'worker',       image: 'xammer/worker:v1.8.0',       state: 'running', ready: true, restartCount: 0, cpuRequest: '100m', cpuLimit: '400m', memoryRequest: '256Mi', memoryLimit: '512Mi' }] },
    { name: 'frontend-5b8c9d7f6-qw2xp',     namespace: 'production',  phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-101', cpuUsage: 95,   memoryUsage: 180,  podIp: '10.0.1.25', age: '10d', ownerKind: 'ReplicaSet', ownerName: 'frontend-5b8c9d7f6',    cpuRequest: 50,   memoryRequest: 128,  cpuLimit: 200,  memoryLimit: 256,  containers: [{ name: 'frontend',     image: 'xammer/frontend:v3.1.2',     state: 'running', ready: true, restartCount: 0, cpuRequest: '50m',  cpuLimit: '200m', memoryRequest: '128Mi', memoryLimit: '256Mi' }] },
    { name: 'frontend-5b8c9d7f6-hm7vn',     namespace: 'production',  phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-102', cpuUsage: 88,   memoryUsage: 172,  podIp: '10.0.1.26', age: '10d', ownerKind: 'ReplicaSet', ownerName: 'frontend-5b8c9d7f6',    cpuRequest: 50,   memoryRequest: 128,  cpuLimit: 200,  memoryLimit: 256,  containers: [{ name: 'frontend',     image: 'xammer/frontend:v3.1.2',     state: 'running', ready: true, restartCount: 0, cpuRequest: '50m',  cpuLimit: '200m', memoryRequest: '128Mi', memoryLimit: '256Mi' }] },
    { name: 'prometheus-0',                  namespace: 'monitoring',  phase: 'Running', qosClass: 'Guaranteed', nodeName: 'ip-10-0-1-101', cpuUsage: 420,  memoryUsage: 1024, podIp: '10.0.2.10', age: '25d', ownerKind: 'StatefulSet', ownerName: 'prometheus',           cpuRequest: 500,  memoryRequest: 2048, cpuLimit: 1000, memoryLimit: 4096, containers: [{ name: 'prometheus',   image: 'prom/prometheus:v2.45.0',    state: 'running', ready: true, restartCount: 0, cpuRequest: '500m', cpuLimit: '1000m',memoryRequest: '2Gi', memoryLimit: '4Gi'  }] },
    { name: 'grafana-6c7d8e9f0-ab3kx',      namespace: 'monitoring',  phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-105', cpuUsage: 140,  memoryUsage: 320,  podIp: '10.0.2.11', age: '25d', ownerKind: 'ReplicaSet', ownerName: 'grafana-6c7d8e9f0',     cpuRequest: 100,  memoryRequest: 256,  cpuLimit: 300,  memoryLimit: 512,  containers: [{ name: 'grafana',      image: 'grafana/grafana:10.2.0',     state: 'running', ready: true, restartCount: 0, cpuRequest: '100m', cpuLimit: '300m', memoryRequest: '256Mi', memoryLimit: '512Mi' }] },
    { name: 'alertmanager-0',               namespace: 'monitoring',  phase: 'Running', qosClass: 'Guaranteed', nodeName: 'ip-10-0-1-106', cpuUsage: 55,   memoryUsage: 96,   podIp: '10.0.2.12', age: '25d', ownerKind: 'StatefulSet', ownerName: 'alertmanager',         cpuRequest: 50,   memoryRequest: 128,  cpuLimit: 200,  memoryLimit: 256,  containers: [{ name: 'alertmanager', image: 'prom/alertmanager:v0.26.0',  state: 'running', ready: true, restartCount: 0, cpuRequest: '50m',  cpuLimit: '200m', memoryRequest: '128Mi', memoryLimit: '256Mi' }] },
    { name: 'api-staging-84c6d9f7-vx5pt',   namespace: 'staging',     phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-104', cpuUsage: 120,  memoryUsage: 200,  podIp: '10.0.3.10', age: '5d',  ownerKind: 'ReplicaSet', ownerName: 'api-staging-84c6d9f7',  cpuRequest: 100,  memoryRequest: 256,  cpuLimit: 300,  memoryLimit: 512,  containers: [{ name: 'api-server',   image: 'xammer/api-server:v2.4.0',   state: 'running', ready: true, restartCount: 2, cpuRequest: '100m', cpuLimit: '300m', memoryRequest: '256Mi', memoryLimit: '512Mi' }] },
    { name: 'worker-staging-92f1e4c8-kd2mz',namespace: 'staging',     phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-105', cpuUsage: 75,   memoryUsage: 128,  podIp: '10.0.3.11', age: '5d',  ownerKind: 'ReplicaSet', ownerName: 'worker-staging-92f1e4c8', cpuRequest: 50,   memoryRequest: 128,  cpuLimit: 200,  memoryLimit: 256,  containers: [{ name: 'worker',       image: 'xammer/worker:v1.7.5',       state: 'running', ready: true, restartCount: 0, cpuRequest: '',     cpuLimit: '200m', memoryRequest: '',      memoryLimit: '256Mi' }] },
    { name: 'coredns-7c65d6d98-hz9kp',      namespace: 'kube-system', phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-101', cpuUsage: 18,   memoryUsage: 30,   podIp: '10.0.0.10', age: '30d', ownerKind: 'ReplicaSet', ownerName: 'coredns-7c65d6d98',     cpuRequest: 100,  memoryRequest: 70,   cpuLimit: 0,    memoryLimit: 170,  containers: [{ name: 'coredns',      image: 'registry.k8s.io/coredns/coredns:v1.10.1', state: 'running', ready: true, restartCount: 0, cpuRequest: '100m', cpuLimit: '',     memoryRequest: '70Mi',  memoryLimit: '170Mi' }] },
    { name: 'coredns-7c65d6d98-rn4qs',      namespace: 'kube-system', phase: 'Running', qosClass: 'Burstable',  nodeName: 'ip-10-0-1-102', cpuUsage: 14,   memoryUsage: 28,   podIp: '10.0.0.11', age: '30d', ownerKind: 'ReplicaSet', ownerName: 'coredns-7c65d6d98',     cpuRequest: 100,  memoryRequest: 70,   cpuLimit: 0,    memoryLimit: 170,  containers: [{ name: 'coredns',      image: 'registry.k8s.io/coredns/coredns:v1.10.1', state: 'running', ready: true, restartCount: 0, cpuRequest: '100m', cpuLimit: '',     memoryRequest: '70Mi',  memoryLimit: '170Mi' }] },
    { name: 'aws-node-t7bkx',               namespace: 'kube-system', phase: 'Running', qosClass: 'Guaranteed', nodeName: 'ip-10-0-1-103', cpuUsage: 8,    memoryUsage: 42,   podIp: '10.0.0.12', age: '30d', ownerKind: 'DaemonSet',  ownerName: 'aws-node',              cpuRequest: 25,   memoryRequest: 0,    cpuLimit: 0,    memoryLimit: 0,    containers: [{ name: 'aws-node',     image: '602401143452.dkr.ecr.us-east-1.amazonaws.com/amazon-k8s-cni:v1.15.5', state: 'running', ready: true, restartCount: 0, cpuRequest: '25m', cpuLimit: '', memoryRequest: '', memoryLimit: '' }] },
    { name: 'kube-proxy-9hvms',             namespace: 'kube-system', phase: 'Running', qosClass: 'Guaranteed', nodeName: 'ip-10-0-1-104', cpuUsage: 5,    memoryUsage: 20,   podIp: '10.0.0.13', age: '30d', ownerKind: 'DaemonSet',  ownerName: 'kube-proxy',            cpuRequest: 100,  memoryRequest: 0,    cpuLimit: 0,    memoryLimit: 0,    containers: [{ name: 'kube-proxy',   image: '602401143452.dkr.ecr.us-east-1.amazonaws.com/eks/kube-proxy:v1.29.0',  state: 'running', ready: true, restartCount: 0, cpuRequest: '100m',cpuLimit: '', memoryRequest: '', memoryLimit: '' }] },
    { name: 'data-pipeline-pending-1',      namespace: 'staging',     phase: 'Pending', qosClass: 'BestEffort', nodeName: '',              cpuUsage: 0,    memoryUsage: 0,    podIp: '',          age: '2m',  ownerKind: 'Job',        ownerName: 'data-pipeline',         cpuRequest: 0,    memoryRequest: 0,    cpuLimit: 0,    memoryLimit: 0,    containers: [{ name: 'pipeline',     image: 'xammer/data-pipeline:v0.9.1', state: 'waiting', ready: false, restartCount: 0, waitingReason: 'ContainerCreating' }] },
    { name: 'report-job-pending-1',         namespace: 'staging',     phase: 'Pending', qosClass: 'BestEffort', nodeName: '',              cpuUsage: 0,    memoryUsage: 0,    podIp: '',          age: '1m',  ownerKind: 'Job',        ownerName: 'report-job',            cpuRequest: 0,    memoryRequest: 0,    cpuLimit: 0,    memoryLimit: 0,    containers: [{ name: 'reporter',     image: 'xammer/reporter:v1.2.0',     state: 'waiting', ready: false, restartCount: 0, waitingReason: 'PodScheduled'      }] },
  ],
  workloadHealth: {
    pods: [],
    deployments: [
      { name: 'api-server', namespace: 'production', replicas: 3, availableReplicas: 3, readyReplicas: 3 },
      { name: 'worker',     namespace: 'production', replicas: 2, availableReplicas: 2, readyReplicas: 2 },
      { name: 'frontend',   namespace: 'production', replicas: 2, availableReplicas: 2, readyReplicas: 2 },
      { name: 'grafana',    namespace: 'monitoring', replicas: 1, availableReplicas: 1, readyReplicas: 1 },
      { name: 'api-staging',namespace: 'staging',    replicas: 1, availableReplicas: 1, readyReplicas: 1 },
    ],
  },
  nodeMetrics: {
    nodes: [
      { name: 'ip-10-0-1-101', ready: true, diskPressure: false, memoryPressure: false, pidPressure: false, instanceType: 'm5.xlarge',  cpuCapacity: 4000,  memoryCapacity: 16384, capacityType: 'on-demand', zone: 'us-east-1a', podCount: 18, runningPodsCount: 18 },
      { name: 'ip-10-0-1-102', ready: true, diskPressure: false, memoryPressure: false, pidPressure: false, instanceType: 'm5.xlarge',  cpuCapacity: 4000,  memoryCapacity: 16384, capacityType: 'spot',      zone: 'us-east-1b', podCount: 14, runningPodsCount: 14 },
      { name: 'ip-10-0-1-103', ready: true, diskPressure: false, memoryPressure: false, pidPressure: false, instanceType: 'm5.2xlarge', cpuCapacity: 8000,  memoryCapacity: 32768, capacityType: 'on-demand', zone: 'us-east-1c', podCount: 26, runningPodsCount: 26 },
      { name: 'ip-10-0-1-104', ready: true, diskPressure: false, memoryPressure: false, pidPressure: false, instanceType: 'c5.xlarge',  cpuCapacity: 4000,  memoryCapacity: 8192,  capacityType: 'spot',      zone: 'us-east-1a', podCount: 10, runningPodsCount: 10 },
      { name: 'ip-10-0-1-105', ready: true, diskPressure: false, memoryPressure: false, pidPressure: false, instanceType: 'c5.xlarge',  cpuCapacity: 4000,  memoryCapacity: 8192,  capacityType: 'spot',      zone: 'us-east-1b', podCount:  8, runningPodsCount:  8 },
      { name: 'ip-10-0-1-106', ready: true, diskPressure: false, memoryPressure: false, pidPressure: false, instanceType: 'r5.large',   cpuCapacity: 2000,  memoryCapacity: 16384, capacityType: 'on-demand', zone: 'us-east-1c', podCount:  6, runningPodsCount:  6 },
    ],
  },
  // Containers tab: enriched CPU/memory metrics per container
  containerMetrics: {
    containers: [
      { name: 'api-server',   pod: 'api-server-6d8f7b9c4-xk2pq',  namespace: 'production',  cpuUsage: 320, memoryUsage: 512,  fsUsage: 128 },
      { name: 'api-server',   pod: 'api-server-6d8f7b9c4-ml9wr',  namespace: 'production',  cpuUsage: 280, memoryUsage: 488,  fsUsage: 128 },
      { name: 'api-server',   pod: 'api-server-6d8f7b9c4-rz8tq',  namespace: 'production',  cpuUsage: 295, memoryUsage: 500,  fsUsage: 128 },
      { name: 'worker',       pod: 'worker-7c9f4d5e2-nt3vb',       namespace: 'production',  cpuUsage: 180, memoryUsage: 256,  fsUsage: 64  },
      { name: 'worker',       pod: 'worker-7c9f4d5e2-pk4cz',       namespace: 'production',  cpuUsage: 165, memoryUsage: 244,  fsUsage: 64  },
      { name: 'frontend',     pod: 'frontend-5b8c9d7f6-qw2xp',     namespace: 'production',  cpuUsage:  95, memoryUsage: 180,  fsUsage: 32  },
      { name: 'frontend',     pod: 'frontend-5b8c9d7f6-hm7vn',     namespace: 'production',  cpuUsage:  88, memoryUsage: 172,  fsUsage: 32  },
      { name: 'prometheus',   pod: 'prometheus-0',                  namespace: 'monitoring',  cpuUsage: 420, memoryUsage: 1024, fsUsage: 512 },
      { name: 'grafana',      pod: 'grafana-6c7d8e9f0-ab3kx',      namespace: 'monitoring',  cpuUsage: 140, memoryUsage: 320,  fsUsage: 96  },
      { name: 'alertmanager', pod: 'alertmanager-0',               namespace: 'monitoring',  cpuUsage:  55, memoryUsage:  96,  fsUsage: 24  },
      { name: 'api-server',   pod: 'api-staging-84c6d9f7-vx5pt',   namespace: 'staging',     cpuUsage: 120, memoryUsage: 200,  fsUsage: 64  },
      { name: 'worker',       pod: 'worker-staging-92f1e4c8-kd2mz',namespace: 'staging',     cpuUsage:  75, memoryUsage: 128,  fsUsage: 32  },
      { name: 'coredns',      pod: 'coredns-7c65d6d98-hz9kp',      namespace: 'kube-system', cpuUsage:  18, memoryUsage:  30,  fsUsage:  8  },
      { name: 'coredns',      pod: 'coredns-7c65d6d98-rn4qs',      namespace: 'kube-system', cpuUsage:  14, memoryUsage:  28,  fsUsage:  8  },
      { name: 'aws-node',     pod: 'aws-node-t7bkx',               namespace: 'kube-system', cpuUsage:   8, memoryUsage:  42,  fsUsage:  4  },
      { name: 'kube-proxy',   pod: 'kube-proxy-9hvms',             namespace: 'kube-system', cpuUsage:   5, memoryUsage:  20,  fsUsage:  4  },
    ],
  },
  // Overview tab: top CPU/memory pods and namespace utilization
  topCpuPods: [
    { name: 'prometheus-0',                 namespace: 'monitoring',  cpuMillicores: 420, memoryMB: 1024 },
    { name: 'api-server-6d8f7b9c4-xk2pq',  namespace: 'production',  cpuMillicores: 320, memoryMB:  512 },
    { name: 'api-server-6d8f7b9c4-rz8tq',  namespace: 'production',  cpuMillicores: 295, memoryMB:  500 },
    { name: 'api-server-6d8f7b9c4-ml9wr',  namespace: 'production',  cpuMillicores: 280, memoryMB:  488 },
    { name: 'worker-7c9f4d5e2-nt3vb',       namespace: 'production',  cpuMillicores: 180, memoryMB:  256 },
  ],
  topMemoryPods: [
    { name: 'prometheus-0',                 namespace: 'monitoring',  cpuMillicores: 420, memoryMB: 1024 },
    { name: 'api-server-6d8f7b9c4-xk2pq',  namespace: 'production',  cpuMillicores: 320, memoryMB:  512 },
    { name: 'api-server-6d8f7b9c4-rz8tq',  namespace: 'production',  cpuMillicores: 295, memoryMB:  500 },
    { name: 'api-server-6d8f7b9c4-ml9wr',  namespace: 'production',  cpuMillicores: 280, memoryMB:  488 },
    { name: 'grafana-6c7d8e9f0-ab3kx',      namespace: 'monitoring',  cpuMillicores: 140, memoryMB:  320 },
  ],
  namespaceUtilization: [
    { namespace: 'production',  cpuUsageMillicores: 1338, cpuLimitMillicores: 2224, memoryUsageMB: 2092,  memoryLimitMB: 4096,  podCount: 7  },
    { namespace: 'monitoring',  cpuUsageMillicores:  615, cpuLimitMillicores: 1500, memoryUsageMB: 1440,  memoryLimitMB: 4864,  podCount: 3  },
    { namespace: 'staging',     cpuUsageMillicores:  195, cpuLimitMillicores:  500, memoryUsageMB:  328,  memoryLimitMB:  768,  podCount: 4  },
    { namespace: 'kube-system', cpuUsageMillicores:   45, cpuLimitMillicores:  325, memoryUsageMB:  120,  memoryLimitMB:  510,  podCount: 4  },
  ],
  // Workloads, in the agent's k8s-resources shapes (xamops-agent collector DeploymentDetail and
  // StatefulSetDetail). They carry no requests: the page sums those from the pods above.
  k8sDeployments: [
    { name: 'api-server',     namespace: 'production',  replicas: 3, readyReplicas: 3, availableReplicas: 3, updatedReplicas: 3, strategy: 'RollingUpdate', age: '2026-09-23T09:00:00Z', images: ['xammer/api-server:v2.4.1'] },
    { name: 'worker',         namespace: 'production',  replicas: 2, readyReplicas: 2, availableReplicas: 2, updatedReplicas: 2, strategy: 'RollingUpdate', age: '2026-09-29T09:00:00Z', images: ['xammer/worker:v1.8.0'] },
    { name: 'frontend',       namespace: 'production',  replicas: 2, readyReplicas: 2, availableReplicas: 2, updatedReplicas: 2, strategy: 'RollingUpdate', age: '2026-10-01T09:00:00Z', images: ['xammer/frontend:v3.1.2'] },
    { name: 'grafana',        namespace: 'monitoring',  replicas: 1, readyReplicas: 1, availableReplicas: 1, updatedReplicas: 1, strategy: 'RollingUpdate', age: '2026-09-16T09:00:00Z', images: ['grafana/grafana:10.2.0'] },
    { name: 'api-staging',    namespace: 'staging',     replicas: 1, readyReplicas: 1, availableReplicas: 1, updatedReplicas: 1, strategy: 'RollingUpdate', age: '2026-10-06T09:00:00Z', images: ['xammer/api-server:v2.4.0'] },
    { name: 'worker-staging', namespace: 'staging',     replicas: 1, readyReplicas: 1, availableReplicas: 1, updatedReplicas: 1, strategy: 'RollingUpdate', age: '2026-10-06T09:00:00Z', images: ['xammer/worker:v1.7.5'] },
    { name: 'coredns',        namespace: 'kube-system', replicas: 2, readyReplicas: 2, availableReplicas: 2, updatedReplicas: 2, strategy: 'RollingUpdate', age: '2026-09-11T09:00:00Z', images: ['registry.k8s.io/coredns/coredns:v1.10.1'] },
  ],
  k8sStatefulSets: [
    { name: 'prometheus',   namespace: 'monitoring', replicas: 1, readyReplicas: 1, serviceName: 'prometheus-svc',   age: '2026-09-16T09:00:00Z', images: ['prom/prometheus:v2.45.0'] },
    { name: 'alertmanager', namespace: 'monitoring', replicas: 1, readyReplicas: 1, serviceName: 'alertmanager-svc', age: '2026-09-16T09:00:00Z', images: ['prom/alertmanager:v0.26.0'] },
  ],
  // Resources tab: k8sServices, k8sIngresses, k8sPvcs, k8sHpas, k8sEvents
  k8sServices: [
    { name: 'api-server-svc',    namespace: 'production',  type: 'ClusterIP',    clusterIP: '10.100.1.10', ports: '80:8080/TCP', age: '18d' },
    { name: 'api-server-lb',     namespace: 'production',  type: 'LoadBalancer', clusterIP: '10.100.1.11', externalIP: '54.80.1.20', ports: '443:8443/TCP', age: '18d' },
    { name: 'worker-svc',        namespace: 'production',  type: 'ClusterIP',    clusterIP: '10.100.1.12', ports: '9090/TCP',  age: '12d' },
    { name: 'frontend-svc',      namespace: 'production',  type: 'LoadBalancer', clusterIP: '10.100.1.13', externalIP: '54.80.1.21', ports: '80:3000/TCP', age: '10d' },
    { name: 'prometheus-svc',    namespace: 'monitoring',  type: 'ClusterIP',    clusterIP: '10.100.2.10', ports: '9090/TCP',  age: '25d' },
    { name: 'grafana-svc',       namespace: 'monitoring',  type: 'NodePort',     clusterIP: '10.100.2.11', ports: '3000:30900/TCP', age: '25d' },
    { name: 'alertmanager-svc',  namespace: 'monitoring',  type: 'ClusterIP',    clusterIP: '10.100.2.12', ports: '9093/TCP',  age: '25d' },
    { name: 'kube-dns',          namespace: 'kube-system', type: 'ClusterIP',    clusterIP: '10.100.0.10', ports: '53:53/UDP,53:53/TCP', age: '30d' },
  ],
  k8sIngresses: [
    { name: 'api-ingress',      namespace: 'production',  host: 'api.xammer.in',      path: '/',  tls: true,  ingressClass: 'nginx', age: '18d' },
    { name: 'frontend-ingress', namespace: 'production',  host: 'app.xammer.in',      path: '/',  tls: true,  ingressClass: 'nginx', age: '10d' },
    { name: 'grafana-ingress',  namespace: 'monitoring',  host: 'grafana.xammer.in',  path: '/',  tls: true,  ingressClass: 'nginx', age: '25d' },
  ],
  k8sPvcs: [
    { name: 'prometheus-data',   namespace: 'monitoring',  status: 'Bound',   storageClass: 'gp3', capacity: '50Gi',  accessMode: 'ReadWriteOnce', volumeName: 'pvc-prom-001', age: '25d' },
    { name: 'grafana-storage',   namespace: 'monitoring',  status: 'Bound',   storageClass: 'gp3', capacity: '10Gi',  accessMode: 'ReadWriteOnce', volumeName: 'pvc-graf-001', age: '25d' },
    { name: 'api-logs',          namespace: 'production',  status: 'Bound',   storageClass: 'gp3', capacity: '20Gi',  accessMode: 'ReadWriteMany', volumeName: 'pvc-api-logs', age: '18d' },
    { name: 'worker-queue',      namespace: 'production',  status: 'Bound',   storageClass: 'gp2', capacity: '5Gi',   accessMode: 'ReadWriteOnce', volumeName: 'pvc-wrkr-001', age: '12d' },
    { name: 'staging-data',      namespace: 'staging',     status: 'Pending', storageClass: 'gp3', capacity: '10Gi',  accessMode: 'ReadWriteOnce', volumeName: '',             age: '2d'  },
  ],
  k8sHpas: [
    { name: 'api-server-hpa', namespace: 'production', targetKind: 'Deployment', targetName: 'api-server', minReplicas: 2, maxReplicas: 10, currentReplicas: 3, desiredReplicas: 3, targetCPUUtilization: 70, currentCPUUtilization: 58, age: '18d' },
    { name: 'worker-hpa',     namespace: 'production', targetKind: 'Deployment', targetName: 'worker',     minReplicas: 1, maxReplicas:  5, currentReplicas: 2, desiredReplicas: 2, targetCPUUtilization: 60, currentCPUUtilization: 45, age: '12d' },
    { name: 'frontend-hpa',   namespace: 'production', targetKind: 'Deployment', targetName: 'frontend',   minReplicas: 2, maxReplicas:  8, currentReplicas: 2, desiredReplicas: 2, targetCPUUtilization: 65, currentCPUUtilization: 32, age: '10d' },
  ],
  k8sEvents: [
    { type: 'Warning', reason: 'BackOff',           namespace: 'staging',     name: 'api-staging-84c6d9f7-vx5pt',    message: 'Back-off restarting failed container api-server in pod',        lastTimestamp: '2026-05-04T14:10:00Z', count: 2 },
    { type: 'Normal',  reason: 'Pulled',            namespace: 'production',  name: 'api-server-6d8f7b9c4-rz8tq',   message: 'Successfully pulled image xammer/api-server:v2.4.1',           lastTimestamp: '2026-05-04T13:45:00Z', count: 1 },
    { type: 'Warning', reason: 'FailedScheduling',  namespace: 'staging',     name: 'data-pipeline-pending-1',       message: 'Insufficient cpu: 1 node(s) had insufficient CPU',              lastTimestamp: '2026-05-04T14:15:00Z', count: 3 },
    { type: 'Normal',  reason: 'ScalingReplicaSet', namespace: 'production',  name: 'api-server',                   message: 'Scaled up replica set api-server-6d8f7b9c4 to 3',              lastTimestamp: '2026-05-03T09:00:00Z', count: 1 },
    { type: 'Normal',  reason: 'NodeReady',         namespace: 'kube-system', name: 'ip-10-0-1-106',                message: 'Node ip-10-0-1-106 status is now: NodeReady',                  lastTimestamp: '2026-05-01T08:00:00Z', count: 1 },
  ],
  // Jobs, in the agent's k8s-resources shape (xamops-agent collector JobDetail). data-pipeline and
  // report-job own the two Pending pods above.
  k8sJobs: [
    { name: 'data-pipeline',               namespace: 'staging',    completions: 1, active: 1, succeeded: 0, failed: 0, startTime: eksAgo(2),            age: eksAgo(2) },
    { name: 'report-job',                  namespace: 'staging',    completions: 1, active: 1, succeeded: 0, failed: 0, startTime: eksAgo(1),            age: eksAgo(1) },
    { name: 'prometheus-snapshot-29112480',namespace: 'monitoring', completions: 1, active: 0, succeeded: 1, failed: 0, startTime: eksAgo(3 * 60),       completionTime: eksAgo(3 * 60 - 4), age: eksAgo(3 * 60) },
    { name: 'nightly-export-29111040',     namespace: 'staging',    completions: 1, active: 0, succeeded: 0, failed: 1, startTime: eksAgo(10 * 60),      age: eksAgo(10 * 60) },
    { name: 'db-migrate-v2-4-1',           namespace: 'production', completions: 1, active: 0, succeeded: 1, failed: 0, startTime: eksAgo(18 * 24 * 60), completionTime: eksAgo(18 * 24 * 60 - 2), age: eksAgo(18 * 24 * 60) },
  ],
  // Kubescape configuration scan (34 failed controls across 11 workloads). The namespace breakdown and
  // the per-workload counts sum to the totals; complianceScore is the mean of the framework scores.
  kubescape: {
    complianceScore: 78.4,
    totalCritical: 2,
    totalHigh: 9,
    totalMedium: 17,
    totalLow: 6,
    totalWorkloads: 11,
    namespaceBreakdown: {
      production:    { critical: 1, high: 4, medium: 6, low: 2 },
      monitoring:    { critical: 0, high: 2, medium: 5, low: 2 },
      staging:       { critical: 1, high: 2, medium: 4, low: 1 },
      'kube-system': { critical: 0, high: 1, medium: 2, low: 1 },
    },
    frameworks: [
      { name: 'NSA-CISA',                 score: 74.2, passedControls: 18, failedControls: 6 },
      { name: 'MITRE',                    score: 81.5, passedControls: 22, failedControls: 5 },
      { name: 'CIS Kubernetes Benchmark', score: 79.6, passedControls: 94, failedControls: 24 },
    ],
    vulnerabilities: [
      { workloadName: 'api-server',     namespace: 'production',  workloadKind: 'Deployment',  criticalCount: 1, highCount: 2, mediumCount: 2, lowCount: 1 },
      { workloadName: 'worker',         namespace: 'production',  workloadKind: 'Deployment',  criticalCount: 0, highCount: 1, mediumCount: 2, lowCount: 0 },
      { workloadName: 'frontend',       namespace: 'production',  workloadKind: 'Deployment',  criticalCount: 0, highCount: 1, mediumCount: 2, lowCount: 1 },
      { workloadName: 'prometheus',     namespace: 'monitoring',  workloadKind: 'StatefulSet', criticalCount: 0, highCount: 1, mediumCount: 2, lowCount: 1 },
      { workloadName: 'grafana',        namespace: 'monitoring',  workloadKind: 'Deployment',  criticalCount: 0, highCount: 1, mediumCount: 2, lowCount: 0 },
      { workloadName: 'alertmanager',   namespace: 'monitoring',  workloadKind: 'StatefulSet', criticalCount: 0, highCount: 0, mediumCount: 1, lowCount: 1 },
      { workloadName: 'api-staging',    namespace: 'staging',     workloadKind: 'Deployment',  criticalCount: 1, highCount: 1, mediumCount: 2, lowCount: 1 },
      { workloadName: 'worker-staging', namespace: 'staging',     workloadKind: 'Deployment',  criticalCount: 0, highCount: 1, mediumCount: 2, lowCount: 0 },
      { workloadName: 'coredns',        namespace: 'kube-system', workloadKind: 'Deployment',  criticalCount: 0, highCount: 0, mediumCount: 1, lowCount: 1 },
      { workloadName: 'aws-node',       namespace: 'kube-system', workloadKind: 'DaemonSet',   criticalCount: 0, highCount: 1, mediumCount: 1, lowCount: 0 },
    ],
  },
  // Trivy image scan: 13 unique images, 37 CVEs (1 critical, 5 high, 12 medium, 19 low). The per-image
  // counts sum to the summary; each image lists its most severe CVEs. Staging still runs api-server
  // v2.4.0, whose critical x/crypto CVE is fixed in the v2.4.1 that production runs.
  trivy: {
    summary: {
      uniqueImagesScanned: 13,
      namespacesCovered: 4,
      totalCritical: 1,
      totalHigh: 5,
      totalMedium: 12,
      totalLow: 19,
      totalExposedSecrets: 0,
      lastScanTime: eksAgo(52),
    },
    workloads: [
      { name: 'api-staging', namespace: 'staging', image: 'xammer/api-server', tag: 'v2.4.0', critical: 1, high: 1, medium: 2, low: 3, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2024-45337', severity: 'CRITICAL', title: 'golang.org/x/crypto/ssh: misuse of ServerConfig.PublicKeyCallback may cause authorization bypass', packageName: 'golang.org/x/crypto', installedVersion: 'v0.21.0', fixedVersion: '0.31.0', score: 9.1, target: 'app/api-server', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-45337' },
          { vulnerabilityId: 'CVE-2023-44487', severity: 'HIGH', title: 'HTTP/2: Rapid Reset attack can cause denial of service', packageName: 'golang.org/x/net', installedVersion: 'v0.15.0', fixedVersion: '0.17.0', score: 7.5, target: 'app/api-server', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-44487' },
          { vulnerabilityId: 'CVE-2023-45288', severity: 'MEDIUM', title: 'net/http: unlimited CONTINUATION frames can exhaust memory', packageName: 'golang.org/x/net', installedVersion: 'v0.15.0', fixedVersion: '0.23.0', score: 5.3, target: 'app/api-server', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-45288' },
        ] },
      { name: 'api-server', namespace: 'production', image: 'xammer/api-server', tag: 'v2.4.1', critical: 0, high: 1, medium: 2, low: 3, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2024-34156', severity: 'HIGH', title: 'encoding/gob: stack exhaustion when decoding deeply nested structures', packageName: 'stdlib', installedVersion: 'v1.22.4', fixedVersion: '1.22.7', score: 7.5, target: 'app/api-server', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-34156' },
          { vulnerabilityId: 'CVE-2023-45288', severity: 'MEDIUM', title: 'net/http: unlimited CONTINUATION frames can exhaust memory', packageName: 'golang.org/x/net', installedVersion: 'v0.20.0', fixedVersion: '0.23.0', score: 5.3, target: 'app/api-server', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-45288' },
        ] },
      { name: 'worker', namespace: 'production', image: 'xammer/worker', tag: 'v1.8.0', critical: 0, high: 1, medium: 2, low: 3, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2023-5363', severity: 'HIGH', title: 'openssl: incorrect cipher key and IV length processing', packageName: 'libssl3', installedVersion: '3.0.11-r0', fixedVersion: '3.0.12-r0', score: 7.5, target: 'xammer/worker:v1.8.0 (alpine 3.18.4)', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-5363' },
          { vulnerabilityId: 'CVE-2023-5678', severity: 'MEDIUM', title: 'openssl: generating excessively long X9.42 DH keys may be very slow', packageName: 'libssl3', installedVersion: '3.0.11-r0', fixedVersion: '3.0.12-r1', score: 5.3, target: 'xammer/worker:v1.8.0 (alpine 3.18.4)', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-5678' },
          { vulnerabilityId: 'CVE-2024-0727', severity: 'MEDIUM', title: 'openssl: denial of service via null dereference in PKCS12 parsing', packageName: 'libcrypto3', installedVersion: '3.0.11-r0', fixedVersion: '3.0.12-r2', score: 5.5, target: 'xammer/worker:v1.8.0 (alpine 3.18.4)', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-0727' },
        ] },
      { name: 'frontend', namespace: 'production', image: 'xammer/frontend', tag: 'v3.1.2', critical: 0, high: 1, medium: 2, low: 2, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2024-21538', severity: 'HIGH', title: 'cross-spawn: regular expression denial of service', packageName: 'cross-spawn', installedVersion: '7.0.3', fixedVersion: '7.0.5', score: 7.5, target: 'app/package-lock.json', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-21538' },
          { vulnerabilityId: 'CVE-2024-4067', severity: 'MEDIUM', title: 'micromatch: vulnerable to regular expression denial of service', packageName: 'micromatch', installedVersion: '4.0.5', fixedVersion: '4.0.8', score: 5.3, target: 'app/package-lock.json', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-4067' },
          { vulnerabilityId: 'CVE-2024-55565', severity: 'MEDIUM', title: 'nanoid: mishandles non-integer values', packageName: 'nanoid', installedVersion: '3.3.7', fixedVersion: '3.3.8', score: 4.3, target: 'app/package-lock.json', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-55565' },
        ] },
      { name: 'grafana', namespace: 'monitoring', image: 'grafana/grafana', tag: '10.2.0', critical: 0, high: 1, medium: 1, low: 2, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2023-39325', severity: 'HIGH', title: 'golang.org/x/net/http2: rapid stream resets can cause excessive work', packageName: 'golang.org/x/net', installedVersion: 'v0.15.0', fixedVersion: '0.17.0', score: 7.5, target: 'usr/share/grafana/bin/grafana', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-39325' },
          { vulnerabilityId: 'CVE-2024-1313', severity: 'MEDIUM', title: 'grafana: users outside an organization can delete a snapshot with its key', packageName: 'github.com/grafana/grafana', installedVersion: 'v10.2.0', fixedVersion: '10.2.6', score: 6.5, target: 'usr/share/grafana/bin/grafana', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-1313' },
        ] },
      { name: 'prometheus', namespace: 'monitoring', image: 'prom/prometheus', tag: 'v2.45.0', critical: 0, high: 0, medium: 1, low: 3, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2023-39326', severity: 'MEDIUM', title: 'net/http: excess memory use when reading a chunked request body', packageName: 'stdlib', installedVersion: 'v1.20.5', fixedVersion: '1.20.12', score: 5.3, target: 'bin/prometheus', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-39326' },
        ] },
      { name: 'coredns', namespace: 'kube-system', image: 'registry.k8s.io/coredns/coredns', tag: 'v1.10.1', critical: 0, high: 0, medium: 1, low: 1, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2024-24786', severity: 'MEDIUM', title: 'protobuf: protojson.Unmarshal can loop forever on invalid JSON', packageName: 'google.golang.org/protobuf', installedVersion: 'v1.30.0', fixedVersion: '1.33.0', score: 5.9, target: 'coredns', primaryLink: 'https://avd.aquasec.com/nvd/cve-2024-24786' },
        ] },
      { name: 'alertmanager', namespace: 'monitoring', image: 'prom/alertmanager', tag: 'v0.26.0', critical: 0, high: 0, medium: 1, low: 2, lastScanTime: eksAgo(52),
        vulnerabilities: [
          { vulnerabilityId: 'CVE-2023-45288', severity: 'MEDIUM', title: 'net/http: unlimited CONTINUATION frames can exhaust memory', packageName: 'golang.org/x/net', installedVersion: 'v0.17.0', fixedVersion: '0.23.0', score: 5.3, target: 'bin/alertmanager', primaryLink: 'https://avd.aquasec.com/nvd/cve-2023-45288' },
        ] },
      // Clean in the latest scan.
      { name: 'worker-staging', namespace: 'staging', image: 'xammer/worker', tag: 'v1.7.5', critical: 0, high: 0, medium: 0, low: 0, lastScanTime: eksAgo(52), vulnerabilities: [] },
      { name: 'kube-proxy', namespace: 'kube-system', image: '602401143452.dkr.ecr.us-east-1.amazonaws.com/eks/kube-proxy', tag: 'v1.29.0', critical: 0, high: 0, medium: 0, low: 0, lastScanTime: eksAgo(52), vulnerabilities: [] },
    ],
  },
  // What the agent reports about Karpenter: the controller, two NodePools, their EC2NodeClasses and
  // the NodeClaims behind the three Spot nodes, plus one still launching for the two Pending pods.
  karpenter: {
    healthy: true,
    version: 'v1.0.6',
    nodePools: [
      { name: 'default',    ready: true, nodeCount: 3, cpuLimit: '64', memoryLimit: '256Gi' },
      { name: 'batch-spot', ready: true, nodeCount: 0, cpuLimit: '32', memoryLimit: '128Gi' },
    ],
    ec2NodeClasses: [
      { name: 'default', ready: true, amiFamily: 'AL2023',      instanceProfile: 'KarpenterNodeInstanceProfile-prod-eks-cluster' },
      { name: 'batch',   ready: true, amiFamily: 'Bottlerocket', instanceProfile: 'KarpenterNodeInstanceProfile-prod-eks-cluster' },
    ],
    provisionedNodes: 3,
    pendingPods: 2,
    totalActiveClaims: 3,
    totalPendingClaims: 1,
    claimsPerNodePool: { default: 4, 'batch-spot': 0 },
    nodePoolClassMapping: { default: ['default'], 'batch-spot': ['batch'] },
    spotNodesCount: 3,
    onDemandNodesCount: 0,
    nodeClaims: [
      { name: 'default-x7k2p', nodePoolName: 'default', phase: 'Ready',    instanceType: 'm5.xlarge', capacityType: 'spot', zone: 'us-east-1b', nodeName: 'ip-10-0-1-102', createdAt: '2026-10-06T11:20:00Z' },
      { name: 'default-9fq4w', nodePoolName: 'default', phase: 'Ready',    instanceType: 'c5.xlarge', capacityType: 'spot', zone: 'us-east-1a', nodeName: 'ip-10-0-1-104', createdAt: '2026-10-08T02:45:00Z' },
      { name: 'default-m2r8d', nodePoolName: 'default', phase: 'Ready',    instanceType: 'c5.xlarge', capacityType: 'spot', zone: 'us-east-1b', nodeName: 'ip-10-0-1-105', createdAt: '2026-10-09T19:10:00Z' },
      { name: 'default-q8n4t', nodePoolName: 'default', phase: 'Launched', instanceType: 'c5.large',  capacityType: 'spot', zone: 'us-east-1c', createdAt: eksAgo(1) },
    ],
  },
};

/**
 * The dashboard the backend serves for a cluster nothing reports on (EksDashboardService's empty
 * shell): zero counts and usage, and `workloadHealth.clusterHealthScore` 100 by default. The page
 * must read it as Not monitored and never render the score or the zeros.
 */
export const demoEksEmptyShellDashboard = (clusterName: string) => ({
  clusterName,
  region: 'us-east-1',
  lastSyncedAt: new Date().toISOString(),
  clusterOverview: {
    clusterName, region: 'us-east-1', version: '1.28', status: 'ACTIVE',
    totalNodes: 0, totalPods: 0, totalNamespaces: 0, cpuUsagePercent: 0.0, memoryUsagePercent: 0.0,
  },
  costMetrics: {},
  securityMetrics: {},
  resourceUtilization: {},
  workloadHealth: { clusterHealthScore: 100.0 },
  kubescape: null,
  trivy: null,
  karpenter: null,
});

// ─── Observability (/api/observability/*) ────────────────────────────────────
export const demoObservabilityConfig = {
  orgId: 'xammer-demo-001',
  accountName: 'Xammer Production',
  retentionDays: 14,
  provisionedAt: '2026-01-10T09:00:00Z',
};

export const demoObservabilityStreams = [
  { name: 'k8s-logs',        stream_type: 'logs',    stats: { doc_count: 142600, storage_size: 2048000 } },
  { name: 'app-logs',        stream_type: 'logs',    stats: { doc_count: 284200, storage_size: 4096000 } },
  { name: 'nginx-logs',      stream_type: 'logs',    stats: { doc_count:  48000, storage_size:  512000 } },
  { name: 'node-metrics',    stream_type: 'metrics', stats: { doc_count: 864000, storage_size: 1024000 } },
  { name: 'k8s-metrics',     stream_type: 'metrics', stats: { doc_count: 432000, storage_size:  768000 } },
  { name: 'traces-default',  stream_type: 'traces',  stats: { doc_count:  32400, storage_size:  256000 } },
];

export const demoObservabilityOverview = {
  orgId: 'xammer-demo-001',
  accountName: 'Xammer Production',
  retentionDays: 14,
  streamCount: 6,
  logStreamCount: 3,
  metricStreamCount: 2,
  traceStreamCount: 1,
  totalEvents: 1803200,
  ingestedSizeMb: 8420.0,
  compressedSizeMb: 684.0,
  indexSizeMb: 142.0,
  streams: [
    { name: 'k8s-logs',       stream_type: 'logs',    stats: { doc_count: 142600, storage_size: 2048000 } },
    { name: 'app-logs',       stream_type: 'logs',    stats: { doc_count: 284200, storage_size: 4096000 } },
    { name: 'nginx-logs',     stream_type: 'logs',    stats: { doc_count:  48000, storage_size:  512000 } },
    { name: 'node-metrics',   stream_type: 'metrics', stats: { doc_count: 864000, storage_size: 1024000 } },
    { name: 'k8s-metrics',    stream_type: 'metrics', stats: { doc_count: 432000, storage_size:  768000 } },
    { name: 'traces-default', stream_type: 'traces',  stats: { doc_count:  32400, storage_size:  256000 } },
  ],
  provisionedAt: '2026-01-10T09:00:00Z',
};

export const demoObservabilityLogs = {
  hits: [
    { _timestamp: Date.now() - 5000,  level: 'info',  message: 'Request processed successfully',  service: 'api-server',   namespace: 'production', pod_name: 'api-server-6d8f7b9c4-xk2pq',  container_name: 'api-server'   },
    { _timestamp: Date.now() - 12000, level: 'warn',  message: 'High memory usage detected: 82%', service: 'worker',       namespace: 'production', pod_name: 'worker-7c9f4d5e2-nt3vb',       container_name: 'worker'       },
    { _timestamp: Date.now() - 24000, level: 'info',  message: 'Health check passed',              service: 'frontend',     namespace: 'production', pod_name: 'frontend-8b4d5e6f-pq7rs',     container_name: 'frontend'     },
    { _timestamp: Date.now() - 38000, level: 'error', message: 'Connection timeout to RDS after 30s', service: 'api-server', namespace: 'production', pod_name: 'api-server-6d8f7b9c4-ml9wr', container_name: 'api-server' },
    { _timestamp: Date.now() - 55000, level: 'info',  message: 'Synced 1240 records from S3',     service: 'data-sync',    namespace: 'production', pod_name: 'data-sync-5c3e4f2d-yz1ab',    container_name: 'data-sync'    },
    { _timestamp: Date.now() - 72000, level: 'info',  message: 'Cache warmed: 8420 keys loaded',  service: 'api-server',   namespace: 'production', pod_name: 'api-server-6d8f7b9c4-xk2pq',  container_name: 'api-server'   },
    { _timestamp: Date.now() - 90000, level: 'warn',  message: 'Retry attempt 2/3 for job #8821',  service: 'worker',      namespace: 'production', pod_name: 'worker-7c9f4d5e2-nt3vb',       container_name: 'worker'       },
    { _timestamp: Date.now() - 110000, level: 'info', message: 'Deployment rolled out: v2.14.1',  service: 'k8s-events',   namespace: 'kube-system', pod_name: 'kube-controller-manager',     container_name: 'controller'   },
  ],
  total: 142600,
};

export const demoObservabilityHistogram = {
  hits: [
    { key: new Date(Date.now() - 55 * 60000).toISOString(), num: 842  },
    { key: new Date(Date.now() - 50 * 60000).toISOString(), num: 1240 },
    { key: new Date(Date.now() - 45 * 60000).toISOString(), num: 980  },
    { key: new Date(Date.now() - 40 * 60000).toISOString(), num: 1480 },
    { key: new Date(Date.now() - 35 * 60000).toISOString(), num: 1860 },
    { key: new Date(Date.now() - 30 * 60000).toISOString(), num: 2240 },
    { key: new Date(Date.now() - 25 * 60000).toISOString(), num: 1920 },
    { key: new Date(Date.now() - 20 * 60000).toISOString(), num: 2480 },
    { key: new Date(Date.now() - 15 * 60000).toISOString(), num: 2840 },
    { key: new Date(Date.now() - 10 * 60000).toISOString(), num: 2160 },
    { key: new Date(Date.now() -  5 * 60000).toISOString(), num: 1640 },
    { key: new Date(Date.now()             ).toISOString(), num: 820  },
  ],
};

export const demoObservabilityAlerts = [
  { name: 'high-error-rate',    stream_type: 'logs',    stream_name: 'app-logs',      is_real_time: true,  enabled: true,  severity: 'critical', description: 'Error rate > 5% for 5 minutes',    destinations: ['slack-alerts'], query_condition: { type: 'promql', promql: 'rate(errors_total[5m]) > 0.05' }, trigger_condition: { period: 5, frequency: 1, silence: 30, threshold: 0.05, operator: 'gt' } },
  { name: 'pod-crash-loop',     stream_type: 'logs',    stream_name: 'k8s-logs',      is_real_time: true,  enabled: true,  severity: 'high',     description: 'Pod restart count > 3 in 10m',     destinations: ['slack-alerts'], query_condition: { type: 'custom' },                                                      trigger_condition: { period: 10, frequency: 2, silence: 60, threshold: 3, operator: 'gt' } },
  { name: 'high-memory',        stream_type: 'metrics', stream_name: 'k8s-metrics',   is_real_time: false, enabled: true,  severity: 'warning',  description: 'Container memory > 90% of limit',  destinations: [],               query_condition: { type: 'promql', promql: 'container_memory_usage > 0.9' },         trigger_condition: { period: 5, frequency: 1, silence: 15, threshold: 0.9,  operator: 'gt' } },
];

export const demoObservabilityDestinations = [
  { name: 'slack-alerts', url: 'https://hooks.slack.com/services/demo/alert-webhook', method: 'POST', type: 'slack', skip_tls_verify: false },
];

export const demoObservabilityClusters = [
  { clusterName: 'prod-eks-cluster',    region: 'us-east-1' },
  { clusterName: 'staging-eks-cluster', region: 'us-east-1' },
];

// ─── Observability Traces (/api/observability/traces/{search,stats,spans}) ───
//
// These three had no demo route, so they fell through to the `/api/observability/` catch-all
// and got `{}`. The explorer reads `data.traces` and `data.spans` off the envelope and treats
// `stats.summary.n` as the request count, so all three came back empty and TracesExplorer took
// its `!hasAnyData && noFilters` branch — the "No trace data yet / install a collector" screen —
// even though the Overview tab was simultaneously advertising a traces stream with 32,400 docs.
//
// Unit contract, from TracesExplorer: `duration` is MICROseconds (fmtDur divides by 1000) and
// `start_time` / `end_time` are NANOseconds (startMsOf divides by 1e6). Getting these wrong
// renders rows whose Time column reads "—" and drops them from the scatter chart.
//
// Unlike the other observability fixtures these vary by provider. The explorer sends the
// selected account as `providerAccountId` in the POST body (not the query string), and
// resolveDemoResponse already receives that body, so the host names and downstream span names
// can reflect the cloud the spans would really have come from: EC2/EKS for AWS, GKE for GCP,
// AKS for Azure. The application services are the same either way — that is the point of
// tracing an app rather than an estate.

type TraceProvider = 'AWS' | 'GCP' | 'Azure';

const TRACE_PROVIDER_BY_ACCOUNT: Record<string, TraceProvider> = {
  'demo-aws-001': 'AWS',
  'demo-aws-002': 'AWS',
  'demo-gcp-001': 'GCP',
  'demo-azure-001': 'Azure',
};

/** Reads providerAccountId out of the POST body; defaults to AWS when absent or unknown. */
const traceProviderOf = (body?: string): TraceProvider => {
  if (!body) return 'AWS';
  try {
    const id = (JSON.parse(body) as { providerAccountId?: string }).providerAccountId;
    return (id && TRACE_PROVIDER_BY_ACCOUNT[id]) || 'AWS';
  } catch {
    return 'AWS';
  }
};

interface TraceProviderProfile {
  hosts: string[];
  /** Downstream dependency span names, in the provider's own vocabulary. */
  db: string;
  cache: string;
  objectStore: string;
  queue: string;
  dbSpan: string;
  cacheSpan: string;
  objectSpan: string;
  queueSpan: string;
}

const TRACE_PROFILES: Record<TraceProvider, TraceProviderProfile> = {
  AWS: {
    hosts: ['ip-10-0-1-42.ec2.internal', 'ip-10-0-2-18.ec2.internal', 'ip-10-0-3-91.ec2.internal'],
    db: 'RDS', cache: 'ElastiCache', objectStore: 'S3', queue: 'SQS',
    dbSpan: 'SELECT orders', cacheSpan: 'GET session', objectSpan: 'S3.GetObject', queueSpan: 'SQS.SendMessage',
  },
  GCP: {
    hosts: ['gke-prod-cluster-default-pool-7f3a', 'gke-prod-cluster-default-pool-b2e9', 'gke-prod-cluster-batch-pool-4c17'],
    db: 'Cloud SQL', cache: 'Memorystore', objectStore: 'Cloud Storage', queue: 'Pub/Sub',
    dbSpan: 'SELECT orders', cacheSpan: 'GET session', objectSpan: 'storage.objects.get', queueSpan: 'pubsub.publish',
  },
  Azure: {
    hosts: ['aks-nodepool1-vmss000002', 'aks-nodepool1-vmss000005', 'aks-batchpool-vmss000001'],
    db: 'Azure SQL', cache: 'Redis Cache', objectStore: 'Blob Storage', queue: 'Service Bus',
    dbSpan: 'SELECT orders', cacheSpan: 'GET session', objectSpan: 'blob.download', queueSpan: 'servicebus.send',
  },
};

interface TraceSeed {
  op: string;
  service: string;
  /** Root duration in milliseconds. */
  ms: number;
  minutesAgo: number;
  http: string;
  method: string;
  spans: number;
  error?: boolean;
  statusMessage?: string;
}

/** 24 traces spread across the default 6-hour window, error-weighted like a real estate. */
const TRACE_SEEDS: TraceSeed[] = [
  { op: 'POST /api/v1/checkout',            service: 'checkout-service', ms: 1842, minutesAgo: 4,   http: '500', method: 'POST', spans: 11, error: true, statusMessage: 'payment gateway timeout after 1500ms' },
  { op: 'GET /api/v1/orders',               service: 'api-server',       ms: 96,   minutesAgo: 6,   http: '200', method: 'GET',  spans: 6 },
  { op: 'GET /api/v1/finops/breakdown',     service: 'api-server',       ms: 412,  minutesAgo: 9,   http: '200', method: 'GET',  spans: 8 },
  { op: 'POST /api/v1/billing/invoices',    service: 'billing-api',      ms: 284,  minutesAgo: 13,  http: '201', method: 'POST', spans: 7 },
  { op: 'GET /api/v1/search',               service: 'search-indexer',   ms: 61,   minutesAgo: 17,  http: '200', method: 'GET',  spans: 4 },
  { op: 'GET /api/v1/accounts',             service: 'api-server',       ms: 74,   minutesAgo: 22,  http: '200', method: 'GET',  spans: 5 },
  { op: 'POST /api/v1/auth/login',          service: 'api-server',       ms: 148,  minutesAgo: 28,  http: '200', method: 'POST', spans: 5 },
  { op: 'GET /api/v1/orders/{id}',          service: 'api-server',       ms: 3284, minutesAgo: 34,  http: '504', method: 'GET',  spans: 9, error: true, statusMessage: 'upstream read timeout' },
  { op: 'GET /api/v1/reports/export',       service: 'reporting-worker', ms: 8420, minutesAgo: 41,  http: '200', method: 'GET',  spans: 12 },
  { op: 'POST /api/v1/images/resize',       service: 'image-worker',     ms: 624,  minutesAgo: 48,  http: '200', method: 'POST', spans: 5 },
  { op: 'GET /api/v1/catalogue',            service: 'api-server',       ms: 42,   minutesAgo: 56,  http: '200', method: 'GET',  spans: 3 },
  { op: 'POST /api/v1/checkout/refund',     service: 'checkout-service', ms: 512,  minutesAgo: 64,  http: '200', method: 'POST', spans: 8 },
  { op: 'GET /api/v1/billing/usage',        service: 'billing-api',      ms: 196,  minutesAgo: 73,  http: '200', method: 'GET',  spans: 6 },
  { op: 'POST /api/v1/notifications/send',  service: 'notification-worker', ms: 88, minutesAgo: 82, http: '202', method: 'POST', spans: 4 },
  { op: 'GET /api/v1/orders',               service: 'api-server',       ms: 112,  minutesAgo: 94,  http: '200', method: 'GET',  spans: 6 },
  { op: 'POST /api/v1/billing/webhooks',    service: 'billing-api',      ms: 1284, minutesAgo: 108, http: '502', method: 'POST', spans: 7, error: true, statusMessage: 'connection reset by peer' },
  { op: 'GET /api/v2/analytics/events',     service: 'analytics-worker', ms: 2148, minutesAgo: 121, http: '200', method: 'GET',  spans: 10 },
  { op: 'GET /api/v1/search',               service: 'search-indexer',   ms: 54,   minutesAgo: 136, http: '200', method: 'GET',  spans: 4 },
  { op: 'PUT /api/v1/accounts/{id}',        service: 'api-server',       ms: 168,  minutesAgo: 152, http: '200', method: 'PUT',  spans: 6 },
  { op: 'GET /api/v1/finops/breakdown',     service: 'api-server',       ms: 486,  minutesAgo: 178, http: '200', method: 'GET',  spans: 8 },
  { op: 'POST /api/v1/files/upload',        service: 'api-server',       ms: 942,  minutesAgo: 204, http: '200', method: 'POST', spans: 7 },
  { op: 'GET /api/v1/support/tickets/{id}', service: 'api-server',       ms: 78,   minutesAgo: 238, http: '200', method: 'GET',  spans: 5 },
  { op: 'POST /internal/etl/trigger',       service: 'analytics-worker', ms: 14820, minutesAgo: 281, http: '200', method: 'POST', spans: 14 },
  { op: 'GET /api/v1/catalogue/{sku}',      service: 'api-server',       ms: 38,   minutesAgo: 326, http: '404', method: 'GET',  spans: 3, error: true, statusMessage: 'sku not found' },
];

/** Stable 32-hex id per seed, so the list and the span lookup agree across calls. */
const traceIdFor = (i: number) =>
  (0x9e3779b1 * (i + 1)).toString(16).padStart(8, '0').repeat(4).slice(0, 32);

const spanIdFor = (traceIdx: number, spanIdx: number) =>
  (0x7f4a7c15 * (traceIdx + 1) + spanIdx * 0x165667b1).toString(16).padStart(8, '0').slice(0, 16).padEnd(16, '0');

const buildTrace = (seed: TraceSeed, i: number, profile: TraceProviderProfile) => ({
  trace_id: traceIdFor(i),
  operation_name: seed.op,
  service_name: seed.service,
  duration: seed.ms * 1000,                                    // ms → µs
  start_time: (Date.now() - seed.minutesAgo * 60_000) * 1e6,   // ms → ns
  span_status: seed.error ? 'ERROR' : 'OK',
  status_message: seed.statusMessage ?? '',
  http_status_code: seed.http,
  http_method: seed.method,
  span_count: seed.spans,
  error_count: seed.error ? 1 : 0,
  service_count: seed.service === 'api-server' ? 3 : 2,
  service_host_name: profile.hosts[i % profile.hosts.length],
});

export const demoObservabilityTraces = (body?: string) => {
  const profile = TRACE_PROFILES[traceProviderOf(body)];
  return { traces: TRACE_SEEDS.map((seed, i) => buildTrace(seed, i, profile)) };
};

/**
 * The waterfall for one trace. `traceId` comes off the request body, so every row in the table
 * opens a tree whose root operation matches the row it was opened from rather than a single
 * canned trace.
 */
export const demoObservabilityTraceSpans = (body?: string) => {
  const provider = traceProviderOf(body);
  const profile = TRACE_PROFILES[provider];
  let traceId = '';
  try { traceId = (JSON.parse(body ?? '{}') as { traceId?: string }).traceId ?? ''; } catch { /* ignore */ }

  const idx = Math.max(0, TRACE_SEEDS.findIndex((_, i) => traceIdFor(i) === traceId));
  const seed = TRACE_SEEDS[idx];
  const host = profile.hosts[idx % profile.hosts.length];
  const rootStartNs = (Date.now() - seed.minutesAgo * 60_000) * 1e6;
  const totalUs = seed.ms * 1000;

  const span = (
    spanIdx: number, parent: number | null, name: string, svc: string,
    kind: string, offsetFrac: number, durFrac: number, isErr = false,
  ) => {
    const startNs = rootStartNs + Math.round(totalUs * offsetFrac) * 1000;
    const durUs = Math.max(Math.round(totalUs * durFrac), 1);
    return {
      trace_id: traceIdFor(idx),
      span_id: spanIdFor(idx, spanIdx),
      reference_parent_span_id: parent == null ? undefined : spanIdFor(idx, parent),
      operation_name: name,
      service_name: svc,
      duration: durUs,
      start_time: startNs,
      end_time: startNs + durUs * 1000,
      span_status: isErr ? 'ERROR' : 'OK',
      span_kind: kind,
      status_message: isErr ? (seed.statusMessage ?? 'span failed') : '',
      service_host_name: host,
    };
  };

  // Root server span, an auth check and a cache read, then the data-layer work the request
  // actually spends its time in. The failing trace's error is attached to the last child as
  // well as the root, which is how an OTLP tree reports a downstream failure.
  const spans = [
    span(0, null, seed.op, seed.service, '2', 0, 1, seed.error),
    span(1, 0, profile.cacheSpan, seed.service, '3', 0.04, 0.06),
    span(2, 0, 'auth.verify_token', 'api-server', '1', 0.11, 0.08),
    span(3, 0, `${profile.db}: ${profile.dbSpan}`, seed.service, '3', 0.22, 0.34),
    span(4, 3, `${profile.db}: SELECT line_items`, seed.service, '3', 0.30, 0.18),
    span(5, 0, profile.objectSpan, seed.service, '3', 0.60, 0.14),
  ];
  if (seed.spans > 6) spans.push(span(6, 0, profile.queueSpan, seed.service, '4', 0.76, 0.09));
  if (seed.spans > 7) spans.push(span(7, 0, 'render.response', seed.service, '1', 0.87, 0.11, seed.error));
  return { spans };
};

export const demoObservabilityTraceStats = (body?: string) => {
  const profile = TRACE_PROFILES[traceProviderOf(body)];

  // Buckets at 10-minute spacing, which is what histIntervalFor returns for the default
  // 6-hour range. Keys are ISO strings — parseBucketTs accepts those as well as epochs.
  const histogram = Array.from({ length: 36 }, (_, i) => {
    const ts = new Date(Date.now() - (35 - i) * 10 * 60_000);
    // A midday-shaped load curve plus a ripple, so the area chart has a believable profile.
    const wave = 0.72 + 0.28 * Math.sin((i / 36) * Math.PI) + 0.08 * Math.sin(i * 1.7);
    return {
      key: ts.toISOString(),
      total: Math.round(180 * wave),
      errors: i % 7 === 3 ? Math.round(4 * wave) : i % 11 === 0 ? 1 : 0,
    };
  });

  const byService = TRACE_SEEDS.reduce<Record<string, number>>((acc, s) => {
    acc[s.service] = (acc[s.service] ?? 0) + 1;
    return acc;
  }, {});

  return {
    // Consistent with the traces-default stream the Overview tab already reports
    // (32,400 spans ≈ 6,480 traces at the ~5 spans/trace this fixture averages).
    summary: { n: 6480, errors: 142, avg_us: 184_000, p50: 96_000, p95: 412_000, p99: 1_240_000 },
    histogram,
    operations: [
      { operation_name: 'GET /api/v1/orders',            service_name: 'api-server',          n: 1842, avg_us: 104_000,   p95: 268_000,   errors: 4  },
      { operation_name: 'GET /api/v1/catalogue',         service_name: 'api-server',          n: 1284, avg_us: 44_000,    p95: 96_000,    errors: 1  },
      { operation_name: 'POST /api/v1/checkout',         service_name: 'checkout-service',    n: 842,  avg_us: 918_000,   p95: 1_842_000, errors: 61 },
      { operation_name: 'GET /api/v1/finops/breakdown',  service_name: 'api-server',          n: 648,  avg_us: 448_000,   p95: 912_000,   errors: 2  },
      { operation_name: 'GET /api/v1/search',            service_name: 'search-indexer',      n: 612,  avg_us: 58_000,    p95: 124_000,   errors: 0  },
      { operation_name: 'POST /api/v1/billing/invoices', service_name: 'billing-api',         n: 484,  avg_us: 292_000,   p95: 684_000,   errors: 18 },
      { operation_name: 'GET /api/v2/analytics/events',  service_name: 'analytics-worker',    n: 324,  avg_us: 2_148_000, p95: 4_820_000, errors: 6  },
      { operation_name: 'GET /api/v1/reports/export',    service_name: 'reporting-worker',    n: 182,  avg_us: 8_420_000, p95: 14_800_000, errors: 3 },
      { operation_name: 'POST /internal/etl/trigger',    service_name: 'analytics-worker',    n: 96,   avg_us: 14_820_000, p95: 22_400_000, errors: 2 },
      { operation_name: 'POST /api/v1/images/resize',    service_name: 'image-worker',        n: 86,   avg_us: 624_000,   p95: 1_120_000, errors: 1  },
    ],
    services: Object.entries(byService)
      .map(([service_name, seedCount]) => ({ service_name, n: seedCount * 270 }))
      .sort((a, b) => b.n - a.n),
    hosts: profile.hosts.map((service_host_name, i) => ({
      service_host_name,
      n: [2840, 2160, 1480][i] ?? 980,
    })),
  };
};

// ─── /api/observability/agents ───────────────────────────────────────────────
// The Overview tab's Connected Instances list. Also had no route, so it took the same
// catch-all `{}` and `data?.agents || []` left the panel empty beside an overview that
// reported six active streams.
// Shape mirrors the real `/api/observability/agents` wire format (RawAgentHealth in
// useObservabilityData.ts): camelCase `hostName`, `lastSeenMs` as epoch millis, an
// uppercase status enum, `ageMs`, and `collectorAlive`. The previous fixture used
// `hostname`/`lastSeen`/`status: 'stale'`, none of which the hook reads — so every mapped
// instance had `hostName: undefined`, and the Overview tab's `inst.hostName.includes('.')`
// threw "Cannot read properties of undefined (reading 'includes')" for all three clouds.
export const demoObservabilityAgents = {
  agents: [
    { hostName: 'ip-10-0-1-42.ec2.internal', lastSeenMs: Date.now() - 42_000,      status: 'HEALTHY', ageMs: 42_000,      collectorAlive: true  },
    { hostName: 'ip-10-0-2-18.ec2.internal', lastSeenMs: Date.now() - 51_000,      status: 'HEALTHY', ageMs: 51_000,      collectorAlive: true  },
    { hostName: 'ip-10-0-3-91.ec2.internal', lastSeenMs: Date.now() - 38_000,      status: 'HEALTHY', ageMs: 38_000,      collectorAlive: true  },
    { hostName: 'ip-10-0-1-20.ec2.internal', lastSeenMs: Date.now() - 42 * 60_000, status: 'DELAYED', ageMs: 42 * 60_000, collectorAlive: false },
  ],
};

// ─── DbOps instance timeseries (/api/dbops/aws/*/instance/*/timeseries) ───────
// Generate simple time series points for the last 24 hours
function genTs(base: number, count = 24, jitter = 0.2) {
  const now = Date.now();
  return Array.from({ length: count }, (_, i) => ({
    ts: now - (count - i) * 3600_000,
    v: +(base * (1 + (Math.random() - 0.5) * jitter)).toFixed(2),
  }));
}
export const demoDbInstanceTimeseries = {
  instanceId: 'rds-prod-001',
  region: 'us-east-1',
  cpu:                genTs(34.0),
  connections:        genTs(142),
  readIops:           genTs(820),
  writeIops:          genTs(420),
  readLatencyMs:      genTs(1.8),
  writeLatencyMs:     genTs(2.4),
  freeStorageGb:      genTs(148),
  freeableMemoryMb:   genTs(4200),
  networkReceiveMbps: genTs(12.4),
  networkTransmitMbps: genTs(8.6),
};

// ─── Workspace Licenses (/api/workspace/*) ────────────────────────────────────
export const demoWorkspaceStatus = {
  connected: true,
  domain: 'xammer.in',
  adminEmail: 'admin@xammer.in',
  totalUsers: 84,
  activeUsers: 71,
  inactiveUsers: 9,
  suspendedUsers: 4,
  lastSyncedAt: new Date(Date.now() - 3600_000).toISOString(),
};

export const demoWorkspaceLicenseSummary = {
  totalSeats: 84,
  activeSeats: 71,
  inactiveSeats: 9,
  suspendedSeats: 4,
  utilizationPercent: 84.5,
  neverLoggedIn: 2,
};

export const demoWorkspaceUsers = [
  { email: 'akshay@xammer.in',   fullName: 'Akshay Sharma',    orgUnit: '/Engineering',  status: 'ACTIVE',    lastLoginTime: new Date(Date.now() - 86400_000).toISOString(),   daysSinceLogin: 1,  isAdmin: true  },
  { email: 'priya@xammer.in',    fullName: 'Priya Nair',       orgUnit: '/Engineering',  status: 'ACTIVE',    lastLoginTime: new Date(Date.now() - 172800_000).toISOString(),  daysSinceLogin: 2,  isAdmin: false },
  { email: 'rohan@xammer.in',    fullName: 'Rohan Mehta',      orgUnit: '/Marketing',    status: 'ACTIVE',    lastLoginTime: new Date(Date.now() - 259200_000).toISOString(),  daysSinceLogin: 3,  isAdmin: false },
  { email: 'sneha@xammer.in',    fullName: 'Sneha Patel',      orgUnit: '/Operations',   status: 'INACTIVE',  lastLoginTime: new Date(Date.now() - 4320000_000).toISOString(), daysSinceLogin: 50, isAdmin: false },
  { email: 'vijay@xammer.in',    fullName: 'Vijay Kumar',      orgUnit: '/Sales',        status: 'ACTIVE',    lastLoginTime: new Date(Date.now() - 345600_000).toISOString(),  daysSinceLogin: 4,  isAdmin: false },
  { email: 'ananya@xammer.in',   fullName: 'Ananya Reddy',     orgUnit: '/Engineering',  status: 'ACTIVE',    lastLoginTime: new Date(Date.now() - 432000_000).toISOString(),  daysSinceLogin: 5,  isAdmin: false },
  { email: 'deepak@xammer.in',   fullName: 'Deepak Singh',     orgUnit: '/Finance',      status: 'SUSPENDED', lastLoginTime: null,                                              daysSinceLogin: null, isAdmin: false },
  { email: 'meera@xammer.in',    fullName: 'Meera Joshi',      orgUnit: '/Operations',   status: 'INACTIVE',  lastLoginTime: new Date(Date.now() - 5184000_000).toISOString(), daysSinceLogin: 60, isAdmin: false },
];

export const demoWorkspaceOptimization = [
  { type: 'INACTIVE_USER',            email: 'sneha@xammer.in',  fullName: 'Sneha Patel',  orgUnit: '/Operations', daysSinceLogin: 50,   recommendation: 'Deactivate or remove — no login in 50 days' },
  { type: 'INACTIVE_USER',            email: 'meera@xammer.in',  fullName: 'Meera Joshi',  orgUnit: '/Operations', daysSinceLogin: 60,   recommendation: 'Deactivate or remove — no login in 60 days' },
  { type: 'SUSPENDED_WITH_LICENSE',   email: 'deepak@xammer.in', fullName: 'Deepak Singh', orgUnit: '/Finance',    daysSinceLogin: null, recommendation: 'Remove license from suspended user to save cost' },
];

// ─── MarketOps (/api/marketops/*) ────────────────────────────────────────────
export const demoMarketOpsSubscriptions = [
  { id: 1, productCode: 'prod-abc123', productTitle: 'XamOps Cloud Management Platform', vendorName: 'Xammer Inc.', subscriptionStatus: 'ACTIVE',   expiryDate: '2027-01-01T00:00:00Z', totalCostUsd: 4800.00, syncedAt: new Date().toISOString() },
  { id: 2, productCode: 'prod-def456', productTitle: 'CloudGuard Security Suite',        vendorName: 'Check Point', subscriptionStatus: 'ACTIVE',   expiryDate: '2026-12-31T00:00:00Z', totalCostUsd: 2400.00, syncedAt: new Date().toISOString() },
  { id: 3, productCode: 'prod-ghi789', productTitle: 'Datadog Infrastructure Monitoring', vendorName: 'Datadog',    subscriptionStatus: 'INACTIVE', expiryDate: '2026-03-31T00:00:00Z', totalCostUsd:  840.00, syncedAt: new Date().toISOString() },
];

// ─── Tickets (/api/xamops/tickets/category/Technical) ────────────────────────
export const demoTickets = [
  // AWS account tickets
  { id: 3001, subject: 'EC2 instance unreachable after SG change',   description: 'Instance i-0abc123 stopped responding after security group update. Need urgent review.', category: 'Technical', service: 'Compute / VMs',     severity: 'High',   status: 'open',        accountId: 'demo-aws-001', region: 'us-east-1',    createdAt: new Date(Date.now() - 3600_000).toISOString()   },
  { id: 3002, subject: 'S3 bucket policy - cross-account access',    description: 'Need cross-account read access configured for bucket xammer-data-lake.',                   category: 'Technical', service: 'Storage',           severity: 'Normal', status: 'in_progress', accountId: 'demo-aws-001', region: 'us-east-1',    createdAt: new Date(Date.now() - 86400_000).toISOString()  },
  { id: 3003, subject: 'RDS connection pool exhausted during peak',  description: 'PostgreSQL RDS hitting max_connections during morning traffic spike (9-11am).',           category: 'Technical', service: 'Database',          severity: 'High',   status: 'open',        accountId: 'demo-aws-001', region: 'us-east-1',    createdAt: new Date(Date.now() - 172800_000).toISOString() },
  { id: 3004, subject: 'CloudWatch alarm not firing for memory',     description: 'Memory utilisation alarm configured but not triggering when threshold exceeded.',          category: 'Technical', service: 'Monitoring & Logs', severity: 'Normal', status: 'closed',      accountId: 'demo-aws-001', region: 'eu-west-1',    createdAt: new Date(Date.now() - 432000_000).toISOString() },
  { id: 3005, subject: 'IAM role missing S3 write permission',       description: 'Lambda function getting AccessDenied when writing to xammer-reports bucket.',             category: 'Technical', service: 'Security & IAM',   severity: 'High',   status: 'open',        accountId: 'demo-aws-001', region: 'us-east-1',    createdAt: new Date(Date.now() - 604800_000).toISOString() },
  // GCP account tickets
  { id: 3006, subject: 'GCE instance unresponsive after firewall rule update', description: 'VM gce-prod-analytics-01 stopped responding after VPC firewall rule change. SSH timeout on port 22.', category: 'Technical', service: 'Compute / VMs',     severity: 'High',   status: 'open',        accountId: 'demo-gcp-001', region: 'us-central1',  createdAt: new Date(Date.now() - 7200_000).toISOString()   },
  { id: 3007, subject: 'BigQuery job quota exceeded for ETL pipeline', description: 'Nightly ETL pipeline failing with QUOTA_EXCEEDED on BigQuery concurrent queries. Need quota increase.', category: 'Technical', service: 'Database',          severity: 'Normal', status: 'in_progress', accountId: 'demo-gcp-001', region: 'us-central1',  createdAt: new Date(Date.now() - 180000_000).toISOString() },
  { id: 3008, subject: 'Cloud Storage bucket ACL misconfiguration',  description: 'Storage bucket xammer-gcp-exports has public read enabled — needs immediate lock-down.',             category: 'Technical', service: 'Security & IAM',   severity: 'High',   status: 'open',        accountId: 'demo-gcp-001', region: 'europe-west1', createdAt: new Date(Date.now() - 259200_000).toISOString() },
  // Azure account tickets
  { id: 3009, subject: 'Azure VM boot failure after OS update',      description: 'VM azure-prod-app-01 stuck in ProvisioningFailed state after applying latest OS patches.', category: 'Technical', service: 'Compute / VMs',     severity: 'High',   status: 'open',        accountId: 'demo-azure-001', region: 'eastus',     createdAt: new Date(Date.now() - 14400_000).toISOString()  },
  { id: 3010, subject: 'NSG blocking inbound traffic on port 443',   description: 'Application Gateway health probe failing — NSG rule blocking 443 from Azure health check IPs.', category: 'Technical', service: 'Networking',        severity: 'Normal', status: 'in_progress', accountId: 'demo-azure-001', region: 'eastus',     createdAt: new Date(Date.now() - 345600_000).toISOString() },
];

// Single ticket returned by /api/xamops/tickets/{id}
export const demoTicketDetail = {
  ...demoTickets[0],
  creatorUsername: 'akshay',
  assignedToId: null,
  assignedToUsername: null,
  replies: [
    { id: 9001, message: 'We have received your ticket and will investigate the security group change that impacted instance i-0abc123. Our team is reviewing the change log.', authorId: 2, authorUsername: 'Support Team', admin: true,  isInternal: false, createdAt: new Date(Date.now() - 2700_000).toISOString() },
    { id: 9002, message: 'Thanks for the update. The instance is still unreachable. Can you confirm if the SG rollback will be done today?',                                    authorId: 1, authorUsername: 'akshay',       admin: false, isInternal: false, createdAt: new Date(Date.now() - 1800_000).toISOString() },
    { id: 9003, message: 'Rolled back the inbound rule on port 443 that was inadvertently removed. Instance should be reachable now — please verify.',                          authorId: 2, authorUsername: 'Support Team', admin: true,  isInternal: false, createdAt: new Date(Date.now() - 900_000).toISOString()  },
  ],
};

// ─── DbOps Slow Queries (/api/dbops/aws/*/slow-queries) ──────────────────────
export const demoDbSlowQueries = {
  logsEnabled: true,
  message: null,
  queries: [
    { instanceId: 'rds-prod-001', region: 'us-east-1', queryTimeSeconds: 12.84, lockTimeSeconds: 0.42, rowsExamined: 284200, rowsSent: 142, query: 'SELECT u.*, p.* FROM users u LEFT JOIN profiles p ON u.id = p.user_id WHERE u.status = ? AND u.created_at > ? ORDER BY u.created_at DESC LIMIT 1000', queryTimestamp: new Date(Date.now() - 1800_000).toISOString() },
    { instanceId: 'rds-prod-001', region: 'us-east-1', queryTimeSeconds: 8.21,  lockTimeSeconds: 0.12, rowsExamined: 142600, rowsSent: 42,  query: 'UPDATE orders SET status = ?, updated_at = NOW() WHERE tenant_id = ? AND status IN (?, ?) AND created_at < ?',                                                      queryTimestamp: new Date(Date.now() - 3600_000).toISOString() },
    { instanceId: 'rds-prod-001', region: 'us-east-1', queryTimeSeconds: 5.96,  lockTimeSeconds: 0.08, rowsExamined: 98400,  rowsSent: 280, query: 'SELECT a.*, b.cost FROM aws_resources a JOIN billing_entries b ON a.resource_id = b.resource_id WHERE a.account_id = ? AND b.month = ?',                            queryTimestamp: new Date(Date.now() - 5400_000).toISOString() },
    { instanceId: 'rds-prod-002', region: 'us-east-1', queryTimeSeconds: 4.13,  lockTimeSeconds: 0.22, rowsExamined: 64800,  rowsSent: 18,  query: 'DELETE FROM audit_logs WHERE created_at < ? AND tenant_id = ?',                                                                                                        queryTimestamp: new Date(Date.now() - 7200_000).toISOString() },
  ],
};

// ─── DbOps Agent Vacuum Stats (/api/dbops/aws/*/agent-vacuum-stats) ───────────
export const demoAgentVacuumStats = [
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'users',         nLiveTup: 284200, nDeadTup: 4280, deadTupRatio: 1.48, lastVacuum: new Date(Date.now() - 86400_000).toISOString(),  lastAutoVacuum: new Date(Date.now() - 43200_000).toISOString(),  lastAnalyze: new Date(Date.now() - 86400_000).toISOString(), lastAutoAnalyze: new Date(Date.now() - 43200_000).toISOString(), collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'orders',        nLiveTup: 142600, nDeadTup: 8420, deadTupRatio: 5.57, lastVacuum: new Date(Date.now() - 172800_000).toISOString(), lastAutoVacuum: new Date(Date.now() - 86400_000).toISOString(),  lastAnalyze: new Date(Date.now() - 172800_000).toISOString(), lastAutoAnalyze: new Date(Date.now() - 86400_000).toISOString(), collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'billing_entries', nLiveTup: 864000, nDeadTup: 2160, deadTupRatio: 0.25, lastVacuum: new Date(Date.now() - 259200_000).toISOString(), lastAutoVacuum: new Date(Date.now() - 129600_000).toISOString(), lastAnalyze: new Date(Date.now() - 259200_000).toISOString(), lastAutoAnalyze: new Date(Date.now() - 129600_000).toISOString(), collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'audit_logs',    nLiveTup: 432000, nDeadTup: 21600, deadTupRatio: 4.76, lastVacuum: null,                                             lastAutoVacuum: new Date(Date.now() - 172800_000).toISOString(), lastAnalyze: null,                                             lastAutoAnalyze: new Date(Date.now() - 172800_000).toISOString(), collectedAt: new Date().toISOString() },
];

// ─── DbOps Agent User Activity (/api/dbops/aws/*/agent-user-activity) ─────────
export const demoAgentUserActivity = [
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', username: 'app_user',    activeConnections: 14, idleConnections: 8,  totalConnections: 22, callCount: 48420, totalTimeSeconds: 1840.2, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', username: 'read_only',   activeConnections: 6,  idleConnections: 12, totalConnections: 18, callCount: 28600, totalTimeSeconds: 420.8,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', username: 'migrations',  activeConnections: 0,  idleConnections: 2,  totalConnections: 2,  callCount: 84,    totalTimeSeconds: 12.4,   collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-002', dbEngine: 'mysql',    dbHost: 'rds-prod-002.us-east-1.rds.amazonaws.com', username: 'app_backend', activeConnections: 8,  idleConnections: 4,  totalConnections: 12, callCount: 18400, totalTimeSeconds: 680.6,  collectedAt: new Date().toISOString() },
];

// ─── DbOps Agent Query Stats (/api/dbops/aws/*/agent-query-stats) ────────────
export const demoAgentQueryStats = [
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', queryDigest: 'SELECT u.*, p.* FROM users u LEFT JOIN profiles p ON u.id = p.user_id WHERE u.status = $1 AND u.created_at > $2 ORDER BY u.created_at DESC LIMIT $3', callCount: 48420, totalTimeSeconds: 1840.2, avgTimeSeconds: 0.03799, maxTimeSeconds: 12.84, rowsExamined: 284200, rowsSent: 14200, sharedBlksHit: 982400, sharedBlksRead: 14200, noIndexUsed: false, lockTimeSeconds: 0.042, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', queryDigest: 'UPDATE orders SET status = $1, updated_at = NOW() WHERE tenant_id = $2 AND status IN ($3, $4) AND created_at < $5', callCount: 28600, totalTimeSeconds: 960.4, avgTimeSeconds: 0.03358, maxTimeSeconds: 8.21, rowsExamined: 142600, rowsSent: 0, sharedBlksHit: 284000, sharedBlksRead: 28600, noIndexUsed: false, lockTimeSeconds: 0.128, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', queryDigest: 'SELECT a.*, b.cost FROM aws_resources a JOIN billing_entries b ON a.resource_id = b.resource_id WHERE a.account_id = $1 AND b.month = $2', callCount: 12840, totalTimeSeconds: 720.6, avgTimeSeconds: 0.05612, maxTimeSeconds: 5.96, rowsExamined: 98400, rowsSent: 12840, sharedBlksHit: 196800, sharedBlksRead: 2400, noIndexUsed: false, lockTimeSeconds: 0.008, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', queryDigest: 'DELETE FROM audit_logs WHERE created_at < $1 AND tenant_id = $2', callCount: 84, totalTimeSeconds: 48.2, avgTimeSeconds: 0.57381, maxTimeSeconds: 4.13, rowsExamined: 64800, rowsSent: 0, sharedBlksHit: 8400, sharedBlksRead: 64800, noIndexUsed: true, lockTimeSeconds: 0.220, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', queryDigest: 'SELECT COUNT(*), SUM(cost), AVG(cost) FROM billing_entries WHERE account_id = $1 AND month BETWEEN $2 AND $3 GROUP BY service_name', callCount: 6420, totalTimeSeconds: 284.8, avgTimeSeconds: 0.04436, maxTimeSeconds: 2.84, rowsExamined: 864000, rowsSent: 6420, sharedBlksHit: 1728000, sharedBlksRead: 0, noIndexUsed: false, lockTimeSeconds: 0.000, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', queryDigest: 'INSERT INTO api_request_logs (tenant_id, user_id, endpoint, method, status_code, duration_ms, created_at) VALUES ($1, $2, $3, $4, $5, $6, NOW())', callCount: 184000, totalTimeSeconds: 184.0, avgTimeSeconds: 0.00100, maxTimeSeconds: 0.48, rowsExamined: 0, rowsSent: 184000, sharedBlksHit: 184000, sharedBlksRead: 0, noIndexUsed: false, lockTimeSeconds: 0.000, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', queryDigest: 'SELECT r.*, t.name AS tag_name FROM cloud_resources r LEFT JOIN resource_tags t ON r.id = t.resource_id WHERE r.account_id = $1 AND r.status = $2', callCount: 3280, totalTimeSeconds: 196.8, avgTimeSeconds: 0.06000, maxTimeSeconds: 1.92, rowsExamined: 432000, rowsSent: 3280, sharedBlksHit: 42000, sharedBlksRead: 8400, noIndexUsed: true, lockTimeSeconds: 0.000, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-002', dbEngine: 'mysql',    dbHost: 'rds-prod-002.us-east-1.rds.amazonaws.com', queryDigest: 'SELECT * FROM sessions WHERE user_id = ? AND expires_at > NOW() AND revoked = ?', callCount: 18400, totalTimeSeconds: 68.0, avgTimeSeconds: 0.00370, maxTimeSeconds: 0.62, rowsExamined: 18400, rowsSent: 18400, sharedBlksHit: 36800, sharedBlksRead: 0, noIndexUsed: false, lockTimeSeconds: 0.000, collectedAt: new Date().toISOString() },
];

// ─── DbOps Agent Timeseries (/api/dbops/*/agent-timeseries?hours=N) ──────────
// Feeds the instance drawer's Performance tab ("Agent Metrics" charts). Shape is
// AgentTimeseries[] from useDbOpsData: one entry per agent, each holding a snapshots[].
//
// Three things the chart code requires, learned the hard way from reading it:
//   • The drawer picks the entry whose `agentName` equals the instance id, or whose `dbHost`
//     is contained in the instance endpoint — so both are set to match demoDbInstances.
//   • `totalQueries`, `comSelect/Insert/Update/Delete` and `innodbRowLockWaits` are plotted as
//     per-second deltas (agentChartRate), so they MUST increase monotonically or every
//     throughput chart flatlines at zero.
//   • Charts need >= 2 snapshots to render at all, and the rate series drops the first point,
//     so anything under 3 looks like a single dot.
//
// `totalSlowQueries` is read as a gauge for postgres ("Slow Query Patterns") and as a rate for
// mysql ("Slow Query Rate"), hence `slowQueriesCumulative` per profile.
interface DemoAgentProfile {
  qpsBase: number;
  connectionsBase: number;
  maxConnections: number;
  threadsBase: number;
  slowQueriesCumulative: boolean;
  slowQueryBase: number;
}

// Named distinctly: this file already declares a `round2` further down.
const agentRound2 = (v: number) => +v.toFixed(2);

function buildDemoAgentSnapshots(hours: number, p: DemoAgentProfile) {
  // Fixed point count rather than a fixed interval, so 6h and 7d both come back as a readable
  // chart instead of 72 points one way and 2016 the other.
  const points = 72;
  const stepMs = (hours * 3600_000) / points;
  const stepSec = stepMs / 1000;
  const start = Date.now() - hours * 3600_000;

  let totalQueries = p.qpsBase * 86_400 * 7;
  let comSelect = totalQueries * 0.78;
  let comInsert = totalQueries * 0.13;
  let comUpdate = totalQueries * 0.07;
  let comDelete = totalQueries * 0.02;
  let rowLockWaits = 1_240;
  let deadlocks = 6;
  let slowQueries = p.slowQueryBase * 120;

  const snapshots = [];
  for (let i = 0; i < points; i++) {
    const ts = start + i * stepMs;
    const d = new Date(ts);
    const hourOfDay = d.getUTCHours() + d.getUTCMinutes() / 60;
    // Deterministic load curve — a daily trough around 04:00 and peak around 16:00, plus a
    // faster ripple for texture. No Math.random, so switching 6h/1d/2d/7d redraws a stable
    // shape rather than an unrelated random walk on every click.
    const daily = 0.675 - 0.325 * Math.cos(((hourOfDay - 4) / 24) * 2 * Math.PI);
    const ripple = 1 + 0.12 * Math.sin(i * 0.7) + 0.06 * Math.sin(i * 1.9);
    const load = Math.max(0.15, daily * ripple);

    const qps = p.qpsBase * load;
    totalQueries += qps * stepSec;
    comSelect += qps * 0.78 * stepSec;
    comInsert += qps * 0.13 * stepSec;
    comUpdate += qps * 0.07 * stepSec;
    comDelete += qps * 0.02 * stepSec;
    rowLockWaits += 0.04 * load * stepSec;
    if (i % 23 === 0) deadlocks += 1;
    if (p.slowQueriesCumulative) slowQueries += 0.012 * load * stepSec;

    snapshots.push({
      ts: d.toISOString(),
      connections: Math.round(p.connectionsBase * load),
      maxConnections: p.maxConnections,
      bufferPoolHitPct: agentRound2(99.4 - 0.6 * (load - 0.675)),
      totalQueries: Math.round(totalQueries),
      totalSlowQueries: p.slowQueriesCumulative
        ? Math.round(slowQueries)
        : Math.max(1, Math.round(p.slowQueryBase * load)),
      comSelect: Math.round(comSelect),
      comInsert: Math.round(comInsert),
      comUpdate: Math.round(comUpdate),
      comDelete: Math.round(comDelete),
      innodbRowLockWaits: Math.round(rowLockWaits),
      innodbDeadlocks: deadlocks,
      threadsRunning: Math.max(1, Math.round(p.threadsBase * load)),
    });
  }
  return snapshots;
}

export const demoAgentTimeseries = (hours = 24) => [
  {
    agentName: 'rds-prod-001',
    dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com',
    snapshots: buildDemoAgentSnapshots(hours, { qpsBase: 620, connectionsBase: 142, maxConnections: 1000, threadsBase: 9, slowQueriesCumulative: false, slowQueryBase: 7 }),
  },
  {
    agentName: 'rds-prod-002',
    dbHost: 'rds-prod-002.us-east-1.rds.amazonaws.com',
    snapshots: buildDemoAgentSnapshots(hours, { qpsBase: 240, connectionsBase: 68, maxConnections: 500, threadsBase: 5, slowQueriesCumulative: true, slowQueryBase: 2 }),
  },
  {
    agentName: 'rds-staging-001',
    dbHost: 'rds-staging-001.eu-west-1.rds.amazonaws.com',
    snapshots: buildDemoAgentSnapshots(hours, { qpsBase: 40, connectionsBase: 14, maxConnections: 200, threadsBase: 2, slowQueriesCumulative: false, slowQueryBase: 1 }),
  },
];

// ─── DbOps Agent Instance Metrics (/api/dbops/*/agent-instance-metrics) ──────
// Matched by `endpoint.includes(dbHost)`, so dbHost carries no port. This also drives the
// Performance tab's engine branch: without it `dbEngine` is undefined, so a postgres instance
// rendered the MySQL chart set (Buffer Pool Hit %, Row Lock Waits/s) instead of the postgres one.
// ec2* fields are deliberately omitted — these are managed instances, and populating them would
// put agent-derived EC2 pricing on the Cost & Savings tab.
export const demoAgentInstanceMetrics = [
  { agentName: 'rds-prod-001', dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', dbName: 'analytics', region: 'us-east-1', dbSizeBytes: 182_400_000_000, currentConnections: 142, maxConnections: 1000, maxUsedConnections: 318, totalQueries: 374_820_000, totalSlowQueries: 7, comSelect: 292_359_600, comInsert: 48_726_600, comUpdate: 26_237_400, comDelete: 7_496_400, innodbBufferPoolReads: 14_200, innodbBufferPoolHitPct: 99.4, innodbRowLockWaits: 1_240, innodbDeadlocks: 6, threadsRunning: 9, bytesReceived: 84_200_000_000, bytesSent: 412_800_000_000, uptime: 1_842_000, version: '15.4', collectedAt: new Date().toISOString() },
  { agentName: 'rds-prod-002', dsnAlias: 'rds-prod-002', dbEngine: 'mysql',    dbHost: 'rds-prod-002.us-east-1.rds.amazonaws.com', dbName: 'sessions',  region: 'us-east-1', dbSizeBytes: 64_800_000_000,  currentConnections: 68,  maxConnections: 500,  maxUsedConnections: 142, totalQueries: 145_152_000, totalSlowQueries: 284, comSelect: 113_218_560, comInsert: 18_869_760, comUpdate: 10_160_640, comDelete: 2_903_040, innodbBufferPoolReads: 28_600, innodbBufferPoolHitPct: 98.1, innodbRowLockWaits: 3_480, innodbDeadlocks: 14, threadsRunning: 5, bytesReceived: 32_400_000_000, bytesSent: 148_200_000_000, uptime: 2_640_000, version: '8.0.35', collectedAt: new Date().toISOString() },
  { agentName: 'rds-staging-001', dsnAlias: 'rds-staging-001', dbEngine: 'postgres', dbHost: 'rds-staging-001.eu-west-1.rds.amazonaws.com', dbName: 'staging', region: 'eu-west-1', dbSizeBytes: 8_400_000_000, currentConnections: 14, maxConnections: 200, maxUsedConnections: 42, totalQueries: 24_192_000, totalSlowQueries: 1, comSelect: 18_869_760, comInsert: 3_144_960, comUpdate: 1_693_440, comDelete: 483_840, innodbBufferPoolReads: 2_400, innodbBufferPoolHitPct: 99.8, innodbRowLockWaits: 120, innodbDeadlocks: 0, threadsRunning: 2, bytesReceived: 4_200_000_000, bytesSent: 18_600_000_000, uptime: 864_000, version: '15.4', collectedAt: new Date().toISOString() },
];

// ─── DbOps Agent Table Sizes (/api/dbops/*/agent-table-sizes) ────────────────
// The "Table Sizes" table at the bottom of the Performance tab; sorted by totalSizeBytes and
// capped at 20 rows by the drawer. Matched on dbHost only.
export const demoAgentTableSizes = [
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'billing_entries',   dataSizeBytes: 62_400_000_000, indexSizeBytes: 18_200_000_000, totalSizeBytes: 80_600_000_000, rows: 864_000,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'api_request_logs',  dataSizeBytes: 38_200_000_000, indexSizeBytes:  8_400_000_000, totalSizeBytes: 46_600_000_000, rows: 184_000_000, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'audit_logs',        dataSizeBytes: 21_800_000_000, indexSizeBytes:  4_200_000_000, totalSizeBytes: 26_000_000_000, rows: 432_000,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'cloud_resources',   dataSizeBytes: 12_400_000_000, indexSizeBytes:  3_800_000_000, totalSizeBytes: 16_200_000_000, rows: 284_200,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'orders',            dataSizeBytes:  8_600_000_000, indexSizeBytes:  2_400_000_000, totalSizeBytes: 11_000_000_000, rows: 142_600,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'users',             dataSizeBytes:  4_200_000_000, indexSizeBytes:  1_800_000_000, totalSizeBytes:  6_000_000_000, rows: 284_200,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'profiles',          dataSizeBytes:  2_800_000_000, indexSizeBytes:    840_000_000, totalSizeBytes:  3_640_000_000, rows: 284_200,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-001', dbEngine: 'postgres', dbHost: 'rds-prod-001.us-east-1.rds.amazonaws.com', schemaName: 'public', tableName: 'resource_tags',     dataSizeBytes:  1_240_000_000, indexSizeBytes:    420_000_000, totalSizeBytes:  1_660_000_000, rows: 864_000,  collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-002', dbEngine: 'mysql',    dbHost: 'rds-prod-002.us-east-1.rds.amazonaws.com', schemaName: 'app',    tableName: 'sessions',          dataSizeBytes: 18_400_000_000, indexSizeBytes:  4_800_000_000, totalSizeBytes: 23_200_000_000, rows: 18_400_000, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-prod-002', dbEngine: 'mysql',    dbHost: 'rds-prod-002.us-east-1.rds.amazonaws.com', schemaName: 'app',    tableName: 'user_tokens',       dataSizeBytes:  3_200_000_000, indexSizeBytes:    980_000_000, totalSizeBytes:  4_180_000_000, rows: 2_840_000, collectedAt: new Date().toISOString() },
  { dsnAlias: 'rds-staging-001', dbEngine: 'postgres', dbHost: 'rds-staging-001.eu-west-1.rds.amazonaws.com', schemaName: 'public', tableName: 'users',       dataSizeBytes:    420_000_000, indexSizeBytes:    120_000_000, totalSizeBytes:    540_000_000, rows: 28_400,   collectedAt: new Date().toISOString() },
];

// ─── BillOps User Tickets (/api/billops/tickets/category/Account%20and%20Billing) ──
export const demoBillopsUserTickets = [
  // AWS account tickets
  { id: 5001, subject: 'Invoice discrepancy for March billing cycle',         description: 'Charged $2,480 but invoice shows $2,650 — please clarify the $170 difference before we process payment.',          status: 'OPEN',        severity: 'High',   category: 'Account and Billing', service: 'Billing & Invoices',  region: 'us-east-1',    accountId: 'demo-aws-001',   createdAt: new Date(Date.now() - 7200_000).toISOString(),   creatorUsername: 'akshay', hasUnreadAdminReply: true  },
  { id: 5002, subject: 'Request to upgrade support plan to Business tier',    description: 'We need SLA-backed support with 4-hour response time. Please initiate upgrade from Developer to Business plan.',   status: 'IN_PROGRESS', severity: 'Normal', category: 'Account and Billing', service: 'Account Management', region: 'us-east-1',    accountId: 'demo-aws-001',   createdAt: new Date(Date.now() - 86400_000).toISOString(),  creatorUsername: 'akshay', hasUnreadAdminReply: false },
  { id: 5003, subject: 'Add secondary billing contact for finance team',      description: 'Finance team lead priya@xammer.in should receive all invoice emails going forward. Please update billing contacts.', status: 'CLOSED',      severity: 'Low',    category: 'Account and Billing', service: 'Account Management', region: 'us-east-1',    accountId: 'demo-aws-001',   createdAt: new Date(Date.now() - 432000_000).toISOString(), creatorUsername: 'akshay', hasUnreadAdminReply: false, closedAt: new Date(Date.now() - 259200_000).toISOString() },
  // GCP account tickets
  { id: 5004, subject: 'GCP billing spike — BigQuery charges 3× higher than forecast', description: 'April BigQuery spend is $3,240 vs forecast of $1,080. Need breakdown of unexpected query charges and a cost anomaly investigation.', status: 'OPEN',        severity: 'High',   category: 'Account and Billing', service: 'Billing & Invoices',  region: 'us-central1',  accountId: 'demo-gcp-001',   createdAt: new Date(Date.now() - 10800_000).toISOString(),  creatorUsername: 'akshay', hasUnreadAdminReply: true  },
  { id: 5005, subject: 'Request GCP committed-use discount review',                     description: 'We have been running Compute Engine at 80%+ capacity for 6 months. Please advise on CUD eligibility and expected savings.', status: 'IN_PROGRESS', severity: 'Normal', category: 'Account and Billing', service: 'Account Management', region: 'us-central1',  accountId: 'demo-gcp-001',   createdAt: new Date(Date.now() - 259200_000).toISOString(), creatorUsername: 'akshay', hasUnreadAdminReply: false },
  // Azure account tickets
  { id: 5006, subject: 'Azure Reserved Instance invoice not reflecting discount', description: 'March invoice shows on-demand pricing for VM instances that should be covered by our 1-year reservation. Please reconcile.', status: 'OPEN',        severity: 'High',   category: 'Account and Billing', service: 'Billing & Invoices',  region: 'eastus',       accountId: 'demo-azure-001', createdAt: new Date(Date.now() - 18000_000).toISOString(),  creatorUsername: 'akshay', hasUnreadAdminReply: false },
];

// Single BillOps ticket detail returned by /api/billops/tickets/{id}
export const demoBillopsTicketDetail = {
  ...demoBillopsUserTickets[0],
  replies: [
    { id: 8001, message: 'Thank you for reaching out. We have reviewed your March invoice. The $170 difference is due to a prorated charge for the mid-month account upgrade completed on March 15th. A detailed breakdown has been sent to your registered billing email.', authorId: 10, authorUsername: 'Support Team', admin: true,  isInternal: false, createdAt: new Date(Date.now() - 5400_000).toISOString() },
    { id: 8002, message: 'Thank you for the explanation. Could you also send a revised invoice PDF that includes this breakdown line item? Our finance team requires it for the payment approval.',                                                                            authorId: 1,  authorUsername: 'akshay',       admin: false, isInternal: false, createdAt: new Date(Date.now() - 3600_000).toISOString() },
    { id: 8003, message: 'Absolutely — the revised invoice (INV-2026-03-R1) with the prorated charge itemised has been emailed to billing@xammer.in. You can also download it from the Billing section of your account dashboard.',                                          authorId: 10, authorUsername: 'Support Team', admin: true,  isInternal: false, createdAt: new Date(Date.now() - 1800_000).toISOString() },
  ],
};

// ─── BillOps User Dashboard (/api/billops/dashboard/user) ────────────────────
export const demoBillopsUserDashboard = {
  currentMonthSpending: 18420.75,
  lastMonthSpending: 116101.00,
  totalAccounts: 4,
  awsAccountsCount: 2,
  gcpAccountsCount: 1,
  azureAccountsCount: 1,
  pendingInvoices: 2,
  openTickets: 3,
  spendingTrend: [
    { date: '2025-11', cost: 14200, costByProvider: { AWS: 9800,  GCP: 2400, Azure: 2000 } },
    { date: '2025-12', cost: 15800, costByProvider: { AWS: 10800, GCP: 2800, Azure: 2200 } },
    { date: '2026-01', cost: 14900, costByProvider: { AWS: 10200, GCP: 2600, Azure: 2100 } },
    { date: '2026-02', cost: 16800, costByProvider: { AWS: 11400, GCP: 3100, Azure: 2300 } },
    { date: '2026-03', cost: 116101, costByProvider: { AWS: 88000, GCP: 16101, Azure: 12000 } },
    { date: '2026-04', cost: 18420, costByProvider: { AWS: 12480, GCP: 3640, Azure: 2300 } },
  ],
  spendingByProvider: { AWS: 12480, GCP: 3640, Azure: 2300 },
  accounts: [
    { id: 'demo-aws-001',   accountName: 'Xammer Production',  provider: 'AWS',   status: 'ACTIVE',   currentMonthSpending: 9840,  lastMonthSpending: 60000  },
    { id: 'demo-aws-002',   accountName: 'Xammer Staging',     provider: 'AWS',   status: 'ACTIVE',   currentMonthSpending: 2640,  lastMonthSpending: 28000  },
    { id: 'demo-gcp-001',   accountName: 'GCP Analytics',      provider: 'GCP',   status: 'ACTIVE',   currentMonthSpending: 3640,  lastMonthSpending: 16101  },
    { id: 'demo-azure-001', accountName: 'Azure Enterprise',   provider: 'Azure', status: 'ACTIVE',   currentMonthSpending: 2300,  lastMonthSpending: 12000  },
  ],
  recentInvoices: [
    { id: 'inv-2026-04-001', invoiceNumber: 'INV-2026-04-001', billingPeriod: '2026-04', amount: 18420.75, status: 'FINALIZED' },
    { id: 'inv-2026-03-001', invoiceNumber: 'INV-2026-03-001', billingPeriod: '2026-03', amount: 116101.00, status: 'PAID'      },
  ],
  recentTickets: [
    { id: '3001', subject: 'EC2 instance unreachable after SG change', category: 'Technical',        severity: 'HIGH',   status: 'OPEN'        },
    { id: '3003', subject: 'RDS connection pool exhausted during peak', category: 'Technical',        severity: 'HIGH',   status: 'OPEN'        },
    { id: '5001', subject: 'Invoice discrepancy for March billing',    category: 'Account and Billing', severity: 'MEDIUM', status: 'IN_PROGRESS' },
  ],
  lastUpdated: new Date().toISOString(),
};

// ─── Billing Summary (/api/billops/billing) ───────────────────────────────────
export const demoBillingData = {
  costHistory: [
    { date: '2025-11', cost: 14200 },
    { date: '2025-12', cost: 15800 },
    { date: '2026-01', cost: 14900 },
    { date: '2026-02', cost: 16800 },
    { date: '2026-03', cost: 116101 },
    { date: '2026-04', cost: 18420 },
  ],
  serviceBreakdown: [
    { name: 'EC2',        cost: 7840.00 },
    { name: 'RDS',        cost: 3680.50 },
    { name: 'S3',         cost: 1920.25 },
    { name: 'Lambda',     cost: 1240.00 },
    { name: 'CloudFront', cost: 840.00  },
    { name: 'GCP Compute',cost: 2180.00 },
    { name: 'Azure VMs',  cost: 720.00  },
  ],
};

// ─── Billing Detailed Breakdown (/api/billops/detailed-breakdown) ─────────────
export const demoBillingDetailedBreakdown = [
  {
    serviceName: 'EC2', totalCost: 7840.00,
    regionCosts: [
      { regionName: 'us-east-1', cost: 5200.00, resources: [
        { resourceId: 'i-0abc1001', resourceName: 'prod-api-server-01', cost: 1840.00, quantity: 720, unit: 'Hrs' },
        { resourceId: 'i-0abc1002', resourceName: 'prod-api-server-02', cost: 1680.00, quantity: 720, unit: 'Hrs' },
        { resourceId: 'i-0abc1003', resourceName: 'prod-worker-01',     cost: 1680.00, quantity: 720, unit: 'Hrs' },
      ]},
      { regionName: 'eu-west-1',  cost: 2640.00, resources: [
        { resourceId: 'i-0def2001', resourceName: 'eu-api-server-01',   cost: 1380.00, quantity: 720, unit: 'Hrs' },
        { resourceId: 'i-0def2002', resourceName: 'eu-worker-01',       cost: 1260.00, quantity: 720, unit: 'Hrs' },
      ]},
    ],
  },
  {
    serviceName: 'RDS', totalCost: 3680.50,
    regionCosts: [
      { regionName: 'us-east-1', cost: 2480.50, resources: [
        { resourceId: 'rds-prod-001', resourceName: 'rds-prod-postgres', cost: 1640.00, quantity: 720, unit: 'Hrs' },
        { resourceId: 'rds-prod-002', resourceName: 'rds-prod-mysql',    cost: 840.50,  quantity: 720, unit: 'Hrs' },
      ]},
      { regionName: 'eu-west-1',  cost: 1200.00, resources: [
        { resourceId: 'rds-staging-001', resourceName: 'rds-staging-postgres', cost: 1200.00, quantity: 720, unit: 'Hrs' },
      ]},
    ],
  },
  {
    serviceName: 'S3', totalCost: 1920.25,
    regionCosts: [
      { regionName: 'us-east-1', cost: 1920.25, resources: [
        { resourceId: 's3-xammer-data', resourceName: 'xammer-data-lake',    cost: 980.00,  quantity: 18400, unit: 'GB-Mo' },
        { resourceId: 's3-xammer-bkp',  resourceName: 'xammer-backups',      cost: 520.25,  quantity: 8200,  unit: 'GB-Mo' },
        { resourceId: 's3-xammer-logs', resourceName: 'xammer-access-logs',  cost: 420.00,  quantity: 4200,  unit: 'GB-Mo' },
      ]},
    ],
  },
  {
    serviceName: 'Lambda', totalCost: 1240.00,
    regionCosts: [
      { regionName: 'us-east-1', cost: 1240.00, resources: [
        { resourceId: 'lambda-001', resourceName: 'xammer-api-handler',   cost: 620.00, quantity: 4200000, unit: 'Invocations' },
        { resourceId: 'lambda-002', resourceName: 'xammer-data-pipeline', cost: 620.00, quantity: 2100000, unit: 'Invocations' },
      ]},
    ],
  },
];

// ─── Invoices (/api/admin/invoices) ───────────────────────────────────────────
// awsAccountId / gcpProjectId / azureSubscriptionId must match the demo account IDs
// so the useInvoices filter (which compares against selectedAccountId) can find them.
export const demoBillopsUserInvoices = [
  {
    id: 1, invoiceNumber: 'INV-2026-04-001', awsAccountId: 'demo-aws-001', gcpProjectId: 'demo-gcp-001', azureSubscriptionId: 'demo-azure-001',
    accountName: 'Xammer Production', billingPeriod: '2026-04', invoiceDate: '2026-04-30',
    amount: 18420.75, preDiscountTotal: 19368.17, discountAmount: 947.42, taxAmount: 0,
    status: 'FINALIZED',
    lineItems: [
      { id: 101, serviceName: 'EC2',     regionName: 'us-east-1', resourceName: 'prod-api-server-01', usageQuantity: 720,     unit: 'Hrs',    cost: 1840.00 },
      { id: 102, serviceName: 'EC2',     regionName: 'us-east-1', resourceName: 'prod-api-server-02', usageQuantity: 720,     unit: 'Hrs',    cost: 1680.00 },
      { id: 103, serviceName: 'RDS',     regionName: 'us-east-1', resourceName: 'rds-prod-postgres',  usageQuantity: 720,     unit: 'Hrs',    cost: 1640.00 },
      { id: 104, serviceName: 'S3',      regionName: 'us-east-1', resourceName: 'xammer-data-lake',   usageQuantity: 18400,   unit: 'GB-Mo',  cost: 980.00  },
      { id: 105, serviceName: 'Lambda',  regionName: 'us-east-1', resourceName: 'api-handler',        usageQuantity: 4200000, unit: 'Reqs',   cost: 620.00  },
    ],
    discounts: [
      { id: 201, description: 'Committed Use Discount (12-month)', serviceName: 'EC2', percentage: 5 },
    ],
  },
  {
    id: 2, invoiceNumber: 'INV-2026-03-001', awsAccountId: 'demo-aws-001', gcpProjectId: 'demo-gcp-001', azureSubscriptionId: 'demo-azure-001',
    accountName: 'Xammer Production', billingPeriod: '2026-03', invoiceDate: '2026-03-31',
    amount: 116101.00, preDiscountTotal: 116961.01, discountAmount: 860.01, taxAmount: 0,
    status: 'FINALIZED',
    lineItems: [
      { id: 111, serviceName: 'EC2',    regionName: 'us-east-1', resourceName: 'prod-api-server-01', usageQuantity: 744,     unit: 'Hrs',   cost: 1897.20 },
      { id: 112, serviceName: 'RDS',    regionName: 'us-east-1', resourceName: 'rds-prod-postgres',  usageQuantity: 744,     unit: 'Hrs',   cost: 1690.80 },
      { id: 113, serviceName: 'S3',     regionName: 'us-east-1', resourceName: 'xammer-data-lake',   usageQuantity: 17200,   unit: 'GB-Mo', cost: 912.00  },
    ],
    discounts: [
      { id: 211, description: 'Committed Use Discount (12-month)', serviceName: 'EC2', percentage: 5 },
    ],
  },
  {
    id: 3, invoiceNumber: 'INV-2026-02-001', awsAccountId: 'demo-aws-001', gcpProjectId: 'demo-gcp-001', azureSubscriptionId: 'demo-azure-001',
    accountName: 'Xammer Production', billingPeriod: '2026-02', invoiceDate: '2026-02-28',
    amount: 16800.00, preDiscountTotal: 17640.00, discountAmount: 840.00, taxAmount: 0,
    status: 'FINALIZED',
    lineItems: [
      { id: 121, serviceName: 'EC2',    regionName: 'us-east-1', resourceName: 'prod-api-server-01', usageQuantity: 672, unit: 'Hrs',   cost: 1713.60 },
      { id: 122, serviceName: 'RDS',    regionName: 'us-east-1', resourceName: 'rds-prod-postgres',  usageQuantity: 672, unit: 'Hrs',   cost: 1528.80 },
    ],
    discounts: [],
  },
];

// ─── Credits (/api/billops/credits/user/:userId) ──────────────────────────────
export const demoBillopsUserCredits = [
  { id: 1, awsAccountId: 'demo-aws-001', expectedCredits: 500,  services: 'EC2, RDS',               useCase: 'Service disruption compensation for March us-east-1 outage (3h downtime on 2026-03-18)',     priority: 'high',   userId: 1, submittedDate: '2026-04-15T10:00:00Z', status: 'approved'               },
  { id: 2, awsAccountId: 'demo-aws-001', expectedCredits: 250,  services: 'S3, CloudFront',          useCase: 'Upgrade testing environment to mirror production storage for load testing in Q2',             priority: 'medium', userId: 1, submittedDate: '2026-04-10T14:30:00Z', status: 'documentation_review'  },
  { id: 3, awsAccountId: 'demo-gcp-001', expectedCredits: 1000, services: 'GCP Compute, BigQuery',   useCase: 'Startup program eligibility — requested GCP credits to offset data pipeline migration costs', priority: 'high',   userId: 1, submittedDate: '2026-03-20T09:00:00Z', status: 'business_approval' },
  { id: 4, awsAccountId: 'demo-aws-002', expectedCredits: 150,  services: 'Lambda, API Gateway',     useCase: 'Serverless workshop — credits to run architecture proof-of-concept in staging',               priority: 'low',    userId: 1, submittedDate: '2026-02-28T11:00:00Z', status: 'rejected'               },
];

// ─── Agreements (/api/billops/agreements/account/:accountId) ──────────────────
export const demoBillopsUserAgreements = [
  { id: 1, fileName: 'XamOps_Enterprise_MSA_2026.pdf',       status: 'FINALIZED', uploadedAt: '2026-01-03T09:00:00Z', finalizedAt: '2026-01-05T14:00:00Z', downloadUrl: '#', uploadedBy: 'admin@xammer.in',   cloudAccountId: 1 },
  { id: 2, fileName: 'AWS_Reseller_Agreement_2026.pdf',       status: 'FINALIZED', uploadedAt: '2026-01-10T10:00:00Z', finalizedAt: '2026-01-12T11:00:00Z', downloadUrl: '#', uploadedBy: 'contracts@xammer.in', cloudAccountId: 1 },
  { id: 3, fileName: 'GCP_Service_Addendum_Q1_2026.pdf',      status: 'FINALIZED', uploadedAt: '2026-02-01T08:00:00Z', finalizedAt: '2026-02-03T16:00:00Z', downloadUrl: '#', uploadedBy: 'admin@xammer.in',   cloudAccountId: 1 },
  { id: 4, fileName: 'Azure_Subscription_Amendment_Apr26.pdf',status: 'DRAFT',     uploadedAt: '2026-04-20T15:00:00Z', finalizedAt: null,                    downloadUrl: '#', uploadedBy: 'contracts@xammer.in', cloudAccountId: 1 },
];

// ─── GCP Dashboard (/api/xamops/gcp/dashboard) ───────────────────────────────
export const demoGcpDashboard = {
  accountId: 'demo-gcp-001',
  accountName: 'GCP Analytics',
  projectId: 'demo-gcp-001',
  provider: 'GCP',
  kpi: {
    mtdSpend: 7340.00,
    forecastedSpend: 9800.00,
    lastMonthSpend: 116101.00,
    potentialSavings: 1240.00,
  },
  resourceInventory: {
    gceInstances: 24,
    cloudStorageBuckets: 18,
    cloudSqlInstances: 6,
    gkeClusters: 2,
    vpcNetworks: 4,
    cloudDnsZones: 3,
    loadBalancers: 5,
    cloudNatGateways: 2,
    artifactRepositories: 8,
    kmsKeys: 12,
    cloudFunctions: 22,
    cloudBuildTriggers: 7,
    secrets: 14,
    cloudArmorPolicies: 3,
  },
  regionStatus: [
    { region: 'us-central1',   latitude: 41.8, longitude: -93.1, resourceCount: 62, status: 'active' },
    { region: 'europe-west1',  latitude: 50.4, longitude: 4.4,   resourceCount: 48, status: 'active' },
    { region: 'asia-south1',   latitude: 19.1, longitude: 72.9,  resourceCount: 38, status: 'active' },
    { region: 'us-east1',      latitude: 33.8, longitude: -81.0, resourceCount: 18, status: 'inactive' },
  ],
  costHistory: {
    monthlyCosts: [
      { date: '2025-11-01', cost: 5820, isAnomaly: false },
      { date: '2025-12-01', cost: 6340, isAnomaly: false },
      { date: '2026-01-01', cost: 6180, isAnomaly: false },
      { date: '2026-02-01', cost: 6540, isAnomaly: false },
      { date: '2026-03-01', cost: 6820, isAnomaly: false },
      { date: '2026-04-01', cost: 7340, isAnomaly: false },
    ],
    anomalies: [],
  },
  optimization: {
    summary: { totalRecommendations: 8, totalPotentialSavings: 1240.00, highConfidenceRecommendations: 4 },
    anomalies: [],
    gceRecommendations: [
      { resourceId: 'gce-prod-001', resourceName: 'gce-prod-analytics-01', resourceType: 'GCE', currentSize: 'n2-standard-8', recommendedSize: 'n2-standard-4', currentCost: 340, potentialSavings: 170, savingsPercentage: 50, zone: 'us-central1-a', reason: 'CPU utilization < 20% over 14 days', confidence: 'high' },
      { resourceId: 'gce-prod-002', resourceName: 'gce-prod-batch-01',     resourceType: 'GCE', currentSize: 'n2-standard-4', recommendedSize: 'n2-standard-2', currentCost: 170, potentialSavings: 85,  savingsPercentage: 50, zone: 'us-central1-b', reason: 'Idle outside business hours', confidence: 'medium' },
    ],
    cloudSqlRecommendations: [
      { resourceId: 'sql-prod-001', resourceName: 'cloudsql-prod-postgres', resourceType: 'CloudSQL', currentSize: 'db-n1-standard-4', recommendedSize: 'db-n1-standard-2', currentCost: 280, potentialSavings: 140, savingsPercentage: 50, zone: 'us-central1', reason: 'Memory utilization < 30%', confidence: 'high' },
    ],
    gkeRecommendations: [],
  },
  billingSummary: {
    topServices: [
      { serviceName: 'Compute Engine', cost: 2840.00, percentage: 38.7, trend: 'up' },
      { serviceName: 'BigQuery',        cost: 1620.00, percentage: 22.1, trend: 'stable' },
      { serviceName: 'Cloud SQL',       cost: 940.00,  percentage: 12.8, trend: 'up' },
      { serviceName: 'Cloud Storage',   cost: 820.00,  percentage: 11.2, trend: 'down' },
      { serviceName: 'Others',          cost: 1120.00, percentage: 15.2, trend: 'stable' },
    ],
    totalCost: 7340.00,
    serviceCount: 12,
  },
  lastUpdated: new Date().toISOString(),
  cacheStatus: 'fresh',
};

// ─── GCP FinOps (/api/xamops/gcp/finops/report) ──────────────────────────────
export const demoGcpFinOpsReport = {
  kpis: {
    monthToDateSpend: 7340.00,
    forecastedSpend: 9800.00,
    lastMonthSpend: 116101.00,
    potentialSavings: 1240.00,
  },
  costBreakdown: {
    byService: [
      { name: 'Compute Engine', amount: 2840.00 },
      { name: 'BigQuery',        amount: 1620.00 },
      { name: 'Cloud SQL',       amount: 940.00  },
      { name: 'Cloud Storage',   amount: 820.00  },
      { name: 'Cloud Functions', amount: 520.00  },
      { name: 'Others',          amount: 600.00  },
    ],
    byRegion: [
      { name: 'us-central1',  amount: 3280.00 },
      { name: 'europe-west1', amount: 2460.00 },
      { name: 'asia-south1',  amount: 1600.00 },
    ],
  },
  rightsizingRecommendations: [
    { resourceName: 'gce-prod-analytics-01', service: 'Compute Engine', location: 'us-central1-a', currentMachineType: 'n2-standard-8', recommendedMachineType: 'n2-standard-4', recommendationType: 'COST_SAVINGS', monthlySavings: 170 },
    { resourceName: 'cloudsql-prod-postgres', service: 'Cloud SQL',     location: 'us-central1',   currentMachineType: 'db-n1-standard-4', recommendedMachineType: 'db-n1-standard-2', recommendationType: 'COST_SAVINGS', monthlySavings: 140 },
    { resourceName: 'gce-prod-batch-01',      service: 'Compute Engine', location: 'us-central1-b', currentMachineType: 'n2-standard-4', recommendedMachineType: 'n2-standard-2', recommendationType: 'COST_SAVINGS', monthlySavings: 85 },
  ],
  wastedResources: [
    { resourceId: 'disk-orphan-001', resourceType: 'Persistent Disk', region: 'us-central1', reason: 'Unattached for 30+ days', monthlySavings: 48 },
    { resourceId: 'ip-unused-002',   resourceType: 'Static IP',       region: 'europe-west1', reason: 'Reserved but unassigned',  monthlySavings: 7  },
  ],
  costAnomalies: [],
  budgets: [],
};

// ─── GCP Cost Forecast (/api/xamops/gcp/forecast/cost) ───────────────────────
export const demoGcpCostForecast = Array.from({ length: 30 }, (_, i) => {
  const d = new Date(2026, 3, 30 + i);
  const base = 244 + Math.sin(i * 0.4) * 20;
  return {
    ds: d.toISOString().split('T')[0],
    yhat: parseFloat((base + (Math.random() - 0.5) * 30).toFixed(2)),
    yhat_lower: parseFloat((base - 40).toFixed(2)),
    yhat_upper: parseFloat((base + 40).toFixed(2)),
  };
});

// ─── GCP Waste (/api/xamops/gcp/optimization/waste-report) ───────────────────
export const demoGcpWasteData = [
  { resourceName: 'disk-orphan-us-001',    type: 'Persistent Disk', location: 'us-central1-a', monthlySavings: 48 },
  { resourceName: 'ip-static-eu-002',      type: 'Static IP',       location: 'europe-west1',   monthlySavings: 7  },
  { resourceName: 'gce-idle-batch-01',     type: 'Compute Engine',  location: 'us-central1-b', monthlySavings: 212 },
  { resourceName: 'snapshot-old-2025-q3',  type: 'Snapshot',        location: 'us-central1',   monthlySavings: 31 },
  { resourceName: 'nat-unused-asia-001',   type: 'Cloud NAT',       location: 'asia-south1',   monthlySavings: 18 },
];

// ─── GCP Rightsizing (/api/xamops/gcp/rightsizing/recommendations) ───────────
export const demoGcpRightsizingData = [
  { resourceName: 'gce-prod-analytics-01', service: 'Compute Engine', location: 'us-central1-a', currentMachineType: 'n2-standard-8', recommendedMachineType: 'n2-standard-4', recommendationType: 'COST_SAVINGS', monthlySavings: 170 },
  { resourceName: 'cloudsql-prod-postgres', service: 'Cloud SQL',      location: 'us-central1',   currentMachineType: 'db-n1-standard-4', recommendedMachineType: 'db-n1-standard-2', recommendationType: 'COST_SAVINGS', monthlySavings: 140 },
  { resourceName: 'gce-prod-batch-01',      service: 'Compute Engine', location: 'us-central1-b', currentMachineType: 'n2-standard-4', recommendedMachineType: 'n2-standard-2', recommendationType: 'COST_SAVINGS', monthlySavings: 85 },
  { resourceName: 'gce-staging-api-01',     service: 'Compute Engine', location: 'europe-west1-b', currentMachineType: 'n2-standard-4', recommendedMachineType: 'e2-standard-2', recommendationType: 'COST_SAVINGS', monthlySavings: 62 },
];

// ─── GCP Security (/api/xamops/gcp/security/findings|iam-drift|container-vulnerabilities)
export const demoGcpSecurityFindings = [
  { resourceName: 'gce-prod-analytics-01', category: 'NETWORK_SECURITY', description: 'Firewall rule allows ingress from 0.0.0.0/0 on port 22', severity: 'HIGH', compliance: 'CIS GCP 3.6' },
  { resourceName: 'storage-bucket-logs',   category: 'IAM',             description: 'Cloud Storage bucket is publicly accessible', severity: 'CRITICAL', compliance: 'CIS GCP 5.1' },
  { resourceName: 'cloudsql-prod-postgres',category: 'SQL',              description: 'Database instance has no authorized networks configured', severity: 'HIGH', compliance: 'CIS GCP 6.2' },
  { resourceName: 'gke-prod-cluster-01',   category: 'CONTAINER',       description: 'GKE cluster master authorized networks not enabled', severity: 'MEDIUM', compliance: 'CIS GCP 7.5' },
  { resourceName: 'iam-binding-compute',   category: 'IAM',             description: 'Service account has overly broad roles/editor binding', severity: 'HIGH', compliance: 'CIS GCP 1.5' },
  { resourceName: 'kms-key-prod-001',      category: 'ENCRYPTION',      description: 'KMS key rotation period exceeds 90 days', severity: 'MEDIUM', compliance: 'CIS GCP 1.10' },
];

export const demoGcpIamDrift = [
  { principal: 'serviceAccount:ci-pipeline@demo-gcp-001.iam.gserviceaccount.com', role: 'roles/storage.admin',   resource: 'projects/demo-gcp-001', changeType: 'ADDED',   detectedAt: new Date(Date.now() - 86400_000 * 2).toISOString() },
  { principal: 'user:dev@xammer.in',                                               role: 'roles/compute.admin',  resource: 'projects/demo-gcp-001', changeType: 'REMOVED', detectedAt: new Date(Date.now() - 86400_000 * 5).toISOString() },
];

export const demoGcpContainerVulns = [
  { imageName: 'gcr.io/demo-gcp-001/api-server:v2.1', severity: 'HIGH',   cveId: 'CVE-2024-1234', packageName: 'openssl', fixedVersion: '3.1.4', description: 'Buffer overflow in TLS handshake' },
  { imageName: 'gcr.io/demo-gcp-001/worker:v1.8',     severity: 'MEDIUM', cveId: 'CVE-2024-5678', packageName: 'libssl',  fixedVersion: '3.0.9', description: 'Memory leak in SSL context' },
  { imageName: 'gcr.io/demo-gcp-001/api-server:v2.1', severity: 'LOW',    cveId: 'CVE-2023-9012', packageName: 'curl',    fixedVersion: '8.4.0', description: 'Integer overflow in URL parsing' },
];

// ─── GCP Performance (/api/xamops/gcp/performance-insights/insights|summary) ─
export const demoGcpPerformanceInsights = [
  { id: 'pi-001', insight: 'High CPU utilization on gce-prod-analytics-01', description: 'Average CPU > 85% over last 7 days, consider scaling up', severity: 'CRITICAL', category: 'PERFORMANCE', account: 'demo-gcp-001', resourceType: 'GCE Instance', resourceId: 'gce-prod-analytics-01', recommendation: 'Upgrade to n2-standard-16 or enable autoscaling', potentialSavings: 0, region: 'us-central1-a' },
  { id: 'pi-002', insight: 'BigQuery slot utilization near limit',           description: 'Peak slot usage at 92% for the analytics dataset', severity: 'WARNING',  category: 'PERFORMANCE', account: 'demo-gcp-001', resourceType: 'BigQuery',      resourceId: 'analytics_dataset',     recommendation: 'Purchase flex slots or optimize query concurrency', potentialSavings: 0, region: 'us-central1' },
  { id: 'pi-003', insight: 'Cloud SQL connection pool exhaustion risk',      description: 'max_connections approaching limit during peak hours', severity: 'WARNING',  category: 'PERFORMANCE', account: 'demo-gcp-001', resourceType: 'Cloud SQL',     resourceId: 'cloudsql-prod-postgres', recommendation: 'Enable connection pooling via Cloud SQL Proxy', potentialSavings: 0, region: 'us-central1' },
  { id: 'pi-004', insight: 'GKE node pool not using autoscaling',           description: 'Node pool is statically sized — wastes capacity at low-load', severity: 'WEAK_WARNING', category: 'BEST_PRACTICE', account: 'demo-gcp-001', resourceType: 'GKE',    resourceId: 'gke-prod-cluster-01',   recommendation: 'Enable cluster autoscaler with min=2 max=10', potentialSavings: 280, region: 'us-central1' },
];

export const demoGcpPerformanceSummary = {
  performanceScore: 72,
  totalInsights: 4,
  critical: 1,
  warning: 2,
  weakWarning: 1,
};

// ─── GCP Alerts (/api/xamops/gcp/cloudguard/alerts) ──────────────────────────
// Envelope shape, matching GcpAlertsResponse. Security rows are grouped, so they carry
// affectedCount and the resource list behind the group.
const demoGcpAlertRows = [
  { id: 'gcp-alert-001', service: 'Compute Engine', name: 'CPU Quota — us-central1',  description: 'CPUS quota at 78% in us-central1',     status: 'WARNING',  usage: 78,  limit: 100, type: 'QUOTA',   region: 'us-central1',  affectedCount: 0, resources: [] as string[] },
  { id: 'gcp-alert-002', service: 'BigQuery',        name: 'BigQuery Bytes Processed', description: 'Daily bytes processed quota at 91%',    status: 'HIGH',     usage: 91,  limit: 100, type: 'QUOTA',   region: 'global',       affectedCount: 0, resources: [] as string[] },
  { id: 'gcp-alert-003', service: 'Cloud SQL',       name: 'Cost Anomaly — Cloud SQL', description: 'Unexpected 34% cost spike on Cloud SQL', status: 'CRITICAL', usage: 134, limit: 100, type: 'ANOMALY', region: 'us-central1', affectedCount: 0, resources: [] as string[] },
  { id: 'gcp-alert-004', service: 'Cloud Storage',   name: 'Bucket Egress Warning',   description: 'Inter-region egress near budget limit',  status: 'WARNING',  usage: 68,  limit: 100, type: 'QUOTA',   region: 'europe-west1', affectedCount: 0, resources: [] as string[] },
  {
    id: 'gcp-alert-005',
    service: 'CONTAINER_IMAGE_VULNERABILITY',
    name: 'Container image vulnerability',
    description: 'Known vulnerabilities were found in stored container images. 214 findings across 3 resources.',
    status: 'CRITICAL',
    usage: 0,
    limit: 0,
    type: 'SECURITY',
    region: 'global',
    affectedCount: 214,
    resources: [
      '//artifactregistry.googleapis.com/projects/demo-project/locations/asia/repositories/gcr-registry-asia-dev/dockerImages/api-server@sha256:55b824a4a5fab685e0c84a17b28a911aa52fd82df31ab55d4fb48633f682b7408',
      '//artifactregistry.googleapis.com/projects/demo-project/locations/asia/repositories/gcr-registry-asia-dev/dockerImages/worker@sha256:a2a335c7f347db9b3a0b4d3991c57e07ef5487eb648bf5be7fb58e8ea9d2f527',
      '//artifactregistry.googleapis.com/projects/demo-project/locations/asia/repositories/gcr-registry-asia-dev/dockerImages/web@sha256:7a7541600168c7c13e4cec79d3a7a7798af63dc8b9982417bfde2a4a236ce258',
    ],
  },
  {
    id: 'gcp-alert-006',
    service: 'IAM_ANOMALOUS_GRANT',
    name: 'IAM anomalous grant',
    description: 'A service account holds a primitive owner role. 2 findings across 2 resources.',
    status: 'HIGH',
    usage: 0,
    limit: 0,
    type: 'SECURITY',
    region: 'global',
    affectedCount: 2,
    resources: [
      '//cloudresourcemanager.googleapis.com/projects/demo-project/serviceAccounts/deploy-bot',
      '//cloudresourcemanager.googleapis.com/projects/demo-project/serviceAccounts/ci-runner',
    ],
  },
];

export const demoGcpAlerts = {
  alerts: demoGcpAlertRows,
  generatedAt: new Date().toISOString(),
  degraded: false,
  degradedReasons: [] as string[],
  fromCache: false,
  totalFindings: demoGcpAlertRows.reduce((sum, a) => sum + Math.max(a.affectedCount, 1), 0),
};

// ─── GCP Billing (/api/billops/billing/gcp/dashboard) ───────────────────────
export const demoGcpBillingDashboard = {
  totalCost: 7340.00,
  costThisMonth: 7340.00,
  costLastMonth: 6820.00,
  costHistory: [
    { month: '2025-11', date: '2025-11', amount: 5820,  cost: 5820  },
    { month: '2025-12', date: '2025-12', amount: 6340,  cost: 6340  },
    { month: '2026-01', date: '2026-01', amount: 6180,  cost: 6180  },
    { month: '2026-02', date: '2026-02', amount: 6540,  cost: 6540  },
    { month: '2026-03', date: '2026-03', amount: 6820,  cost: 6820  },
    { month: '2026-04', date: '2026-04', amount: 7340,  cost: 7340  },
  ],
  serviceBreakdown: [
    { serviceName: 'Compute Engine',   name: 'Compute Engine',   amount: 2840.00 },
    { serviceName: 'BigQuery',          name: 'BigQuery',          amount: 1620.00 },
    { serviceName: 'Cloud SQL',         name: 'Cloud SQL',         amount: 940.00  },
    { serviceName: 'Cloud Storage',     name: 'Cloud Storage',     amount: 820.00  },
    { serviceName: 'Cloud Functions',   name: 'Cloud Functions',   amount: 520.00  },
    { serviceName: 'Kubernetes Engine', name: 'Kubernetes Engine', amount: 380.00  },
    { serviceName: 'Others',            name: 'Others',            amount: 220.00  },
  ],
};

// ─── GKE Clusters (/api/xamops/gke/clusters) ─────────────────────────────────
export const demoGkeClusters = [
  { name: 'gke-prod-cluster-01',    location: 'us-central1',   region: 'us-central1',   zone: 'us-central1-a',  version: '1.28.5-gke.1217000', currentNodeVersion: '1.28.5-gke.1217000', connected: true,  status: 'RUNNING', nodeCount: 6, endpoint: '10.128.0.2', masterAuthorizedNetworksEnabled: true, loggingService: 'logging.googleapis.com/kubernetes',  monitoringService: 'monitoring.googleapis.com/kubernetes' },
  { name: 'gke-staging-cluster-01', location: 'europe-west1',  region: 'europe-west1',  zone: 'europe-west1-b', version: '1.28.3-gke.1418000', currentNodeVersion: '1.28.3-gke.1418000', connected: true,  status: 'RUNNING', nodeCount: 3, endpoint: '10.132.0.4', masterAuthorizedNetworksEnabled: false,loggingService: 'logging.googleapis.com/kubernetes',  monitoringService: 'monitoring.googleapis.com/kubernetes' },
];

// ─── GCP Disk Rightsizing (/api/gcp/disks/{accountId}) ───────────────────────
export const demoGcpDisks = [
  { diskName: 'data-disk-prod-01',      zone: 'us-central1-a', region: 'us-central1', diskType: 'pd-ssd',      sizeGb: 500, status: 'READY', attached: true,  instanceName: 'gce-prod-analytics-01', monthlyCost: 85,  usedPercent: 31, usedGb: 155, freeGb: 345, agentDeployed: true,  recommendation: 'SHRINK',             recommendedSizeGb: 200, estimatedSavings: 51, recommendationReason: 'Average usage 31% over 30 days — 200 GB is sufficient' },
  { diskName: 'data-disk-prod-02',      zone: 'us-central1-b', region: 'us-central1', diskType: 'pd-ssd',      sizeGb: 200, status: 'READY', attached: true,  instanceName: 'gce-prod-batch-01',    monthlyCost: 34,  usedPercent: 88, usedGb: 176, freeGb: 24,  agentDeployed: true,  recommendation: 'EXPAND',             recommendedSizeGb: 300, estimatedSavings: -17,recommendationReason: 'Disk usage at 88% — approaching capacity' },
  { diskName: 'orphan-snapshot-disk-01',zone: 'us-central1-a', region: 'us-central1', diskType: 'pd-standard', sizeGb: 100, status: 'READY', attached: false, instanceName: undefined,              monthlyCost: 4,   usedPercent: 0,  usedGb: 0,   freeGb: 100, agentDeployed: false, recommendation: 'DELETE_UNATTACHED',  recommendedSizeGb: 0,   estimatedSavings: 4,  recommendationReason: 'Disk unattached for 45+ days' },
  { diskName: 'boot-disk-staging-01',   zone: 'europe-west1-b',region: 'europe-west1',diskType: 'pd-balanced', sizeGb: 100, status: 'READY', attached: true,  instanceName: 'gce-staging-api-01',  monthlyCost: 10,  usedPercent: 24, usedGb: 24,  freeGb: 76,  agentDeployed: true,  recommendation: 'SHRINK',             recommendedSizeGb: 50,  estimatedSavings: 5,  recommendationReason: 'Usage consistently below 30% over 30 days' },
  { diskName: 'sql-data-disk-prod',     zone: 'us-central1-a', region: 'us-central1', diskType: 'pd-ssd',      sizeGb: 250, status: 'READY', attached: true,  instanceName: 'cloudsql-prod-postgres',monthlyCost: 42,  usedPercent: 54, usedGb: 135, freeGb: 115, agentDeployed: true,  recommendation: 'NONE',               recommendedSizeGb: 250, estimatedSavings: 0,  recommendationReason: 'Utilization optimal' },
];

// ─── GCP CUD Recommendations (/api/xamops/gcp/reservations/cuds) ─────────────
export const demoGcpCudRecommendations = [
  { recommendationId: 'gcp-cud-001', currentMachineType: 'n2-standard-4', location: 'us-central1', monthlySavings: 310, reason: 'High steady-state Compute Engine usage (>80% over 30 days)', description: 'Purchase a 1-year committed use discount for n2-standard-4 in us-central1' },
  { recommendationId: 'gcp-cud-002', currentMachineType: 'db-n1-standard-2', location: 'us-central1', monthlySavings: 140, reason: 'Cloud SQL instance runs continuously with consistent load', description: 'Purchase a 1-year CUD for Cloud SQL db-n1-standard-2' },
  { recommendationId: 'gcp-cud-003', currentMachineType: 'n2-standard-8', location: 'europe-west1', monthlySavings: 220, reason: 'Consistent high memory workload, no scaling observed', description: 'Purchase a 3-year committed use discount for n2-standard-8 in europe-west1 (55% savings)' },
];

// ─── GCP AutoSpotting (/api/gcp/autospotting/migs/all-regions) ───────────────
// Field names match what useGcpSpotAutomationData maps: name, isEnabled,
// instanceCount, spotInstanceCount, ondemandInstanceCount,
// currentHourlyCost, actualHourlySavings, potentialHourlySavings
export const demoGcpAutoSpottingMigs = [
  { name: 'prod-worker-mig', region: 'us-central1',  zone: 'us-central1-a',  isEnabled: true,  instanceCount: 4, spotInstanceCount: 3, ondemandInstanceCount: 1, currentHourlyCost: 0.84, actualHourlySavings: 0.52, potentialHourlySavings: 0.58 },
  { name: 'batch-jobs-mig',  region: 'us-central1',  zone: 'us-central1-b',  isEnabled: true,  instanceCount: 6, spotInstanceCount: 4, ondemandInstanceCount: 2, currentHourlyCost: 1.12, actualHourlySavings: 0.68, potentialHourlySavings: 0.78 },
  { name: 'staging-api-mig', region: 'europe-west1', zone: 'europe-west1-b', isEnabled: false, instanceCount: 2, spotInstanceCount: 0, ondemandInstanceCount: 2, currentHourlyCost: 0.48, actualHourlySavings: 0,    potentialHourlySavings: 0.27 },
];

// History shape: { data_points: GcpHistoryDataPoint[], summary: GcpHistorySummary }
export const demoGcpAutoSpottingHistory = {
  data_points: Array.from({ length: 14 }, (_, i) => ({
    timestamp: new Date(Date.now() - (13 - i) * 86400_000).toISOString(),
    total_actual_savings:    parseFloat((0.9 + Math.random() * 0.4).toFixed(4)),
    total_potential_savings: parseFloat((1.2 + Math.random() * 0.4).toFixed(4)),
  })),
  summary: {
    total_savings: 17.4,
    average_hourly_savings: 0.87,
    peak_savings: 1.42,
  },
};

// ─── GCP AutoSpotting events (/api/gcp/autospotting/events/{accountId}) ──────
// Feeds BOTH the "Launch Analytics" tab and the "Actions History" tab, which share this
// endpoint. Envelope mirrors the backend EventsResponse: { start, end, count, summary, events }.
//
// Two shape constraints worth keeping:
//   • `event_type` must be one of instance_replacement | spot_interruption | launch_failure —
//     those are the literals AnalyticsTab counts for its KPI cards. Anything else counts as zero.
//   • the savings total is read as `total_estimated_savings` by ActionsHistory and as
//     `totalEstimatedSavings` by AnalyticsTab, so both keys are present.
// `asg_name` reuses the MIG names from demoGcpAutoSpottingMigs so all three tabs agree, and the
// interruptions are spread across different days so the MTBI card reads in days rather than hours.
const demoGcpAutoSpottingEventRows = [
  { daysAgo: 1,  event_type: 'instance_replacement', result: 'Success',     asg_name: 'prod-worker-mig', region: 'us-central1',  old_instance_type: 'n2-standard-4', new_instance_type: 'n2-standard-4', old_hourly_price: 0.1942, new_hourly_price: 0.0582, estimated_savings: 99.28, reason: 'On-demand VM replaced with a Spot VM of the same machine type' },
  { daysAgo: 2,  event_type: 'spot_interruption',    result: 'Interrupted', asg_name: 'batch-jobs-mig',  region: 'us-central1',  old_instance_type: 'e2-standard-4', new_instance_type: 'e2-standard-4', old_hourly_price: 0.0402, new_hourly_price: 0.0402, estimated_savings: 0,     reason: 'GCP Spot VM preemption — the MIG autoscaler recreated the VM' },
  { daysAgo: 4,  event_type: 'instance_replacement', result: 'Success',     asg_name: 'batch-jobs-mig',  region: 'us-central1',  old_instance_type: 'e2-standard-4', new_instance_type: 'e2-standard-4', old_hourly_price: 0.1340, new_hourly_price: 0.0402, estimated_savings: 68.47, reason: 'On-demand VM replaced with a Spot VM of the same machine type' },
  { daysAgo: 6,  event_type: 'launch_failure',       result: 'Failed',      asg_name: 'staging-api-mig', region: 'europe-west1', old_instance_type: 'n2-standard-2', new_instance_type: 'n2-standard-2', old_hourly_price: 0.0971, new_hourly_price: 0.0291, estimated_savings: 0,     reason: 'ZONE_RESOURCE_POOL_EXHAUSTED — no Spot capacity in europe-west1-b' },
  { daysAgo: 8,  event_type: 'instance_replacement', result: 'Success',     asg_name: 'prod-worker-mig', region: 'us-central1',  old_instance_type: 'n2-standard-4', new_instance_type: 'n2-standard-4', old_hourly_price: 0.1942, new_hourly_price: 0.0582, estimated_savings: 99.28, reason: 'On-demand VM replaced with a Spot VM of the same machine type' },
  { daysAgo: 11, event_type: 'spot_interruption',    result: 'Interrupted', asg_name: 'prod-worker-mig', region: 'us-central1',  old_instance_type: 'n2-standard-4', new_instance_type: 'n2-standard-4', old_hourly_price: 0.0582, new_hourly_price: 0.0594, estimated_savings: 0,     reason: 'GCP Spot VM preemption — the MIG autoscaler recreated the VM' },
  { daysAgo: 14, event_type: 'instance_replacement', result: 'Success',     asg_name: 'batch-jobs-mig',  region: 'us-central1',  old_instance_type: 'e2-standard-4', new_instance_type: 'e2-standard-4', old_hourly_price: 0.1340, new_hourly_price: 0.0402, estimated_savings: 68.47, reason: 'On-demand VM replaced with a Spot VM of the same machine type' },
  { daysAgo: 17, event_type: 'instance_replacement', result: 'Success',     asg_name: 'prod-worker-mig', region: 'us-central1',  old_instance_type: 'n2-standard-8', new_instance_type: 'n2-standard-8', old_hourly_price: 0.3885, new_hourly_price: 0.1165, estimated_savings: 198.56, reason: 'On-demand VM replaced with a Spot VM of the same machine type' },
  { daysAgo: 21, event_type: 'spot_interruption',    result: 'Interrupted', asg_name: 'batch-jobs-mig',  region: 'us-central1',  old_instance_type: 'e2-standard-4', new_instance_type: 'e2-standard-4', old_hourly_price: 0.0402, new_hourly_price: 0.0410, estimated_savings: 0,     reason: 'GCP Spot VM preemption — the MIG autoscaler recreated the VM' },
  { daysAgo: 24, event_type: 'instance_replacement', result: 'Success',     asg_name: 'batch-jobs-mig',  region: 'us-central1',  old_instance_type: 'e2-standard-2', new_instance_type: 'e2-standard-2', old_hourly_price: 0.0670, new_hourly_price: 0.0201, estimated_savings: 34.24, reason: 'On-demand VM replaced with a Spot VM of the same machine type' },
  { daysAgo: 27, event_type: 'launch_failure',       result: 'Failed',      asg_name: 'staging-api-mig', region: 'europe-west1', old_instance_type: 'n2-standard-2', new_instance_type: 'n2-standard-2', old_hourly_price: 0.0971, new_hourly_price: 0.0291, estimated_savings: 0,     reason: 'Spot price above the configured maximum — conversion skipped' },
  { daysAgo: 29, event_type: 'instance_replacement', result: 'Success',     asg_name: 'prod-worker-mig', region: 'us-central1',  old_instance_type: 'n2-standard-4', new_instance_type: 'n2-standard-4', old_hourly_price: 0.1942, new_hourly_price: 0.0582, estimated_savings: 99.28, reason: 'On-demand VM replaced with a Spot VM of the same machine type' },
];

const demoGcpAutoSpottingEventList = demoGcpAutoSpottingEventRows.map((row, i) => {
  const { daysAgo, ...rest } = row;
  const slug = rest.asg_name.replace('-mig', '');
  return {
    ...rest,
    timestamp: new Date(Date.now() - daysAgo * 86400_000).toISOString(),
    old_instance_id: `${slug}-${(i + 11).toString(36)}${i}a`,
    new_instance_id: `${slug}-${(i + 23).toString(36)}${i}b`,
    old_lifecycle: rest.event_type === 'spot_interruption' ? 'spot' : 'on-demand',
    new_lifecycle: 'spot',
  };
});

const demoGcpAutoSpottingSavingsTotal = parseFloat(
  demoGcpAutoSpottingEventList.reduce((sum, e) => sum + e.estimated_savings, 0).toFixed(2),
);

export const demoGcpAutoSpottingEvents = {
  start: new Date(Date.now() - 30 * 86400_000).toISOString(),
  end:   new Date().toISOString(),
  count: demoGcpAutoSpottingEventList.length,
  summary: {
    total_replacements:  demoGcpAutoSpottingEventList.filter(e => e.event_type === 'instance_replacement').length,
    total_interruptions: demoGcpAutoSpottingEventList.filter(e => e.event_type === 'spot_interruption').length,
    total_estimated_savings: demoGcpAutoSpottingSavingsTotal,
    totalEstimatedSavings:   demoGcpAutoSpottingSavingsTotal,
  },
  events: demoGcpAutoSpottingEventList,
};

// ─── GCP CloudSitter (/api/gcp/cloudsitter/vms|policies|assignments) ─────────
// `/vms` returns a flat string map per VM, exactly as GcpCloudsitterService.listVmsForProject
// builds it: name, zone, machineType (last path segment) and status in GCP's own upper case.
// useGcpCloudSitter maps each row to an EC2Resource and keys it `${name}|${zone}`.
export const demoGcpCloudSitterVms = [
  { name: 'gce-prod-analytics-01', zone: 'us-central1-a',  machineType: 'n2-standard-8', status: 'RUNNING' },
  { name: 'gce-prod-batch-01',     zone: 'us-central1-b',  machineType: 'n2-standard-4', status: 'RUNNING' },
  { name: 'gce-prod-worker-01',    zone: 'us-central1-c',  machineType: 'n2-standard-4', status: 'RUNNING' },
  { name: 'gce-prod-worker-02',    zone: 'us-central1-c',  machineType: 'n2-standard-4', status: 'RUNNING' },
  { name: 'gce-analytics-02',      zone: 'us-central1-a',  machineType: 'e2-standard-4', status: 'RUNNING' },
  { name: 'gce-eu-web-01',         zone: 'europe-west1-b', machineType: 'e2-standard-2', status: 'RUNNING' },
  { name: 'gce-staging-api-01',    zone: 'europe-west1-b', machineType: 'n2-standard-4', status: 'RUNNING' },
  { name: 'gce-asia-web-01',       zone: 'asia-south1-a',  machineType: 'e2-standard-2', status: 'RUNNING' },
  { name: 'gce-dev-bastion',       zone: 'us-central1-a',  machineType: 'e2-micro',      status: 'TERMINATED' },
];

// Office-hours grid: Mon–Fri 08:00–20:00. The policy form reads scheduleJson as
// { DAY: [activeHours] } with upper-case day names.
const demoOfficeHoursSchedule = JSON.stringify(
  Object.fromEntries(
    ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY'].map(d => [
      d,
      Array.from({ length: 12 }, (_, i) => i + 8),
    ]),
  ),
);

// Overnight batch window: 00:00–06:00 every day, when on-demand capacity is cheapest to idle.
const demoBatchWindowSchedule = JSON.stringify(
  Object.fromEntries(
    ['MONDAY', 'TUESDAY', 'WEDNESDAY', 'THURSDAY', 'FRIDAY', 'SATURDAY', 'SUNDAY'].map(d => [
      d,
      Array.from({ length: 6 }, (_, i) => i),
    ]),
  ),
);

export const demoGcpCloudSitterPolicies = [
  { id: 901, name: 'Office Hours (IST)',   type: 'SCHEDULE', timeZone: 'Asia/Kolkata', notificationsEnabled: true,  scheduleJson: demoOfficeHoursSchedule },
  { id: 902, name: 'Batch Window',         type: 'SCHEDULE', timeZone: 'Asia/Kolkata', notificationsEnabled: false, scheduleJson: demoBatchWindowSchedule },
  { id: 903, name: 'Always On (Prod)',     type: 'SCHEDULE', timeZone: 'Asia/Kolkata', notificationsEnabled: true,  scheduleJson: '' },
];

// Object map keyed `${name}|${zone}` — NOT an array. useGcpCloudSitter does
// assignResponse[resourceKey], so an array here silently leaves every row unmanaged.
export const demoGcpCloudSitterAssignments: Record<string, { policy: typeof demoGcpCloudSitterPolicies[number]; monthlySavings: number }> = {
  'gce-prod-batch-01|us-central1-b':  { policy: demoGcpCloudSitterPolicies[1], monthlySavings: 182.40 },
  'gce-analytics-02|us-central1-a':   { policy: demoGcpCloudSitterPolicies[0], monthlySavings: 124.80 },
  'gce-staging-api-01|europe-west1-b':{ policy: demoGcpCloudSitterPolicies[0], monthlySavings: 148.20 },
  'gce-asia-web-01|asia-south1-a':    { policy: demoGcpCloudSitterPolicies[0], monthlySavings: 64.50 },
  'gce-eu-web-01|europe-west1-b':     { policy: demoGcpCloudSitterPolicies[2], monthlySavings: 0 },
};

// ─── Azure Dashboard (/api/xamops/azure/dashboard-data) ──────────────────────
export const demoAzureDashboard = {
  accountId: 'demo-azure-001',
  accountName: 'Azure Enterprise',
  provider: 'Azure',
  // Top-level fields read by fetchAzureDashboardData transform
  monthToDateSpend: 5210.30,
  forecastedSpend: 6900.00,
  lastMonthSpend: 116101.00,
  kpi: {
    mtdSpend: 5210.30,
    forecastedSpend: 6900.00,
    lastMonthSpend: 116101.00,
    potentialSavings: 880.00,
  },
  resourceInventory: {
    virtualMachines: 18,
    storageAccounts: 12,
    sqlDatabases: 8,
    virtualNetworks: 5,
    functions: 14,
    disks: 32,
    dnsZones: 3,
    loadBalancers: 4,
    containerInstances: 6,
    kubernetesServices: 2,
    appServices: 10,
    staticWebApps: 3,
  },
  regionStatus: [
    { name: 'East US',       latitude: 37.4, longitude: -78.6,  status: 'ACTIVE'      },
    { name: 'West Europe',   latitude: 52.4, longitude: 4.9,    status: 'ACTIVE'      },
    { name: 'Southeast Asia',latitude: 1.3,  longitude: 103.8,  status: 'SEMI_ACTIVE' },
    { name: 'Central India', latitude: 18.5, longitude: 73.9,   status: 'SUSTAINABLE' },
  ],
  costHistory: {
    labels: ['Nov', 'Dec', 'Jan', 'Feb', 'Mar', 'Apr'],
    costs: [4200, 4680, 4420, 4780, 4840, 5210],
    anomalies: [false, false, false, false, false, false],
  },
  optimization: {
    summary: { totalPotentialSavings: 880.00, criticalAlertsCount: 2 },
    vmRecommendations: [
      { resourceId: '/subscriptions/demo/vm-prod-001', currentType: 'Standard_D4s_v3', recommendedType: 'Standard_D2s_v3', estimatedMonthlySavings: 220, currentMonthlyCost: 440 },
    ],
    diskRecommendations: [
      { resourceId: '/subscriptions/demo/disk-001', currentType: 'Premium_LRS', recommendedType: 'Standard_LRS', estimatedMonthlySavings: 85, currentMonthlyCost: 120 },
    ],
    functionRecommendations: [],
    costAnomalies: [],
  },
  billingSummary: [
    { serviceName: 'Virtual Machines', monthToDateCost: 1840 },
    { serviceName: 'SQL Database',     monthToDateCost: 980  },
    { serviceName: 'Storage',          monthToDateCost: 620  },
    { serviceName: 'App Service',      monthToDateCost: 540  },
    { serviceName: 'Functions',        monthToDateCost: 320  },
    { serviceName: 'Others',           monthToDateCost: 910  },
  ],
  costByRegion: { 'East US': 2840, 'West Europe': 1640, 'Southeast Asia': 730 },
  optimizationSummary: { totalPotentialSavings: 880.00, criticalAlertsCount: 2 },
  vmRecommendations: [
    { resourceId: '/subscriptions/demo/vm-prod-001', currentType: 'Standard_D4s_v3', recommendedType: 'Standard_D2s_v3', estimatedMonthlySavings: 220, currentMonthlyCost: 440 },
  ],
  diskRecommendations: [
    { resourceId: '/subscriptions/demo/disk-001', currentType: 'Premium_LRS', recommendedType: 'Standard_LRS', estimatedMonthlySavings: 85, currentMonthlyCost: 120 },
  ],
  functionRecommendations: [],
  costAnomalies: [],
  lastUpdated: new Date().toISOString(),
  cacheStatus: 'fresh',
};

// ─── Azure FinOps (/api/azure/finops-report) ─────────────────────────────────
export const demoAzureFinOpsReport = {
  kpis: {
    totalSpend: 5210.30,
    forecastedSpend: 6900.00,
    yoyChange: 12.4,
    momChange: 7.7,
  },
  totalPotentialSavings: 360,
  costBreakdown: [
    { service: 'Virtual Machines', cost: 1840, change: 8.2  },
    { service: 'SQL Database',     cost: 980,  change: 3.4  },
    { service: 'Storage',          cost: 620,  change: -1.2 },
    { service: 'App Service',      cost: 540,  change: 5.8  },
    { service: 'Functions',        cost: 320,  change: 11.3 },
    { service: 'Others',           cost: 910,  change: 4.0  },
  ],
  costByRegion: [
    { region: 'East US',        cost: 2840 },
    { region: 'West Europe',    cost: 1640 },
    { region: 'Southeast Asia', cost: 730  },
  ],
  rightsizingItems: [
    { resourceName: 'vm-prod-api-01',    resourceType: 'Virtual Machine', currentSku: 'Standard_D4s_v3', targetSku: 'Standard_D2s_v3', monthlySavings: 220, annualSavings: 2640, impact: 'High',   location: 'East US'     },
    { resourceName: 'vm-staging-web-01', resourceType: 'Virtual Machine', currentSku: 'Standard_D2s_v3', targetSku: 'Standard_B2s',    monthlySavings: 85,  annualSavings: 1020, impact: 'Medium', location: 'East US'     },
    { resourceName: 'func-data-processor',resourceType: 'Function App',   currentSku: 'Premium_P1v3',    targetSku: 'Consumption',     monthlySavings: 55,  annualSavings: 660,  impact: 'Low',    location: 'West Europe' },
  ],
  wasteItems: [
    { resourceId: '/subscriptions/demo/disk-orphan-001', resourceName: 'data-disk-prod-orphan',  resourceType: 'Unattached Disk',    region: 'East US',       reason: 'Unattached for 30+ days',         monthlySavings: 52 },
    { resourceId: '/subscriptions/demo/ip-unused-001',   resourceName: 'public-ip-east-unused',  resourceType: 'Orphaned Public IP', region: 'West Europe',   reason: 'Not associated with any resource', monthlySavings: 3  },
    { resourceId: '/subscriptions/demo/vm-stopped-001',  resourceName: 'vm-dev-stopped-01',      resourceType: 'Stopped VM',         region: 'East US',       reason: 'Stopped 14+ days, incurring disk charges', monthlySavings: 134 },
  ],
  // Legacy fields for backward compatibility
  rightsizingRecommendations: [
    { resourceId: '/subscriptions/demo/vm-prod-001', service: 'Virtual Machines', currentType: 'Standard_D4s_v3', recommendedType: 'Standard_D2s_v3', estimatedMonthlySavings: 220 },
    { resourceId: '/subscriptions/demo/disk-001',    service: 'Disk Storage',     currentType: 'Premium_LRS',     recommendedType: 'Standard_LRS',     estimatedMonthlySavings: 85  },
  ],
  wastedResources: [
    { resourceId: '/subscriptions/demo/disk-orphan-001', resourceType: 'Unattached Disk', region: 'East US',     reason: 'Unattached for 30+ days', monthlySavings: 52 },
    { resourceId: '/subscriptions/demo/ip-unused-001',   resourceType: 'Orphaned Public IP', region: 'West Europe', reason: 'Not associated with any resource', monthlySavings: 3  },
  ],
  costAnomalies: [],
  budgets: [],
};

// ─── Azure Waste (/api/xamops/azure/waste) ────────────────────────────────────
export const demoAzureWasteData = [
  { resourceId: '/subscriptions/demo/disk-orphan-001', resourceName: 'data-disk-prod-orphan',  resourceType: 'Unattached Disk',    region: 'East US',       reason: 'Unattached for 30+ days',                  monthlySavings: 52  },
  { resourceId: '/subscriptions/demo/ip-unused-001',   resourceName: 'public-ip-east-unused',  resourceType: 'Orphaned Public IP', region: 'West Europe',   reason: 'Not associated with any resource',          monthlySavings: 3   },
  { resourceId: '/subscriptions/demo/vm-stopped-001',  resourceName: 'vm-dev-stopped-01',      resourceType: 'Stopped VM',         region: 'East US',       reason: 'Stopped for 14+ days, still incurring disk charges', monthlySavings: 134 },
  { resourceId: '/subscriptions/demo/nic-unused-001',  resourceName: 'nic-detached-staging',   resourceType: 'Unattached NIC',     region: 'Southeast Asia', reason: 'NIC not attached to any VM',               monthlySavings: 1   },
];

// ─── Azure Rightsizing (/api/xamops/azure/rightsizing/recommendations) ────────
export const demoAzureRightsizingData = {
  status: 'OK',
  recommendations: [
    { recommendationId: 'az-rs-001', resourceId: '/subscriptions/demo/vm-prod-001',    resourceName: 'vm-prod-api-01',    resourceType: 'Virtual Machine', category: 'Cost Savings',    impact: 'High',   currentSku: 'Standard_D4s_v3', targetSku: 'Standard_D2s_v3', monthlySavings: 220, annualSavings: 2640, currency: 'USD', problem: 'CPU P95 < 15%', solution: 'Downsize VM', maxCpuObserved: '14.2', maxMemoryObserved: '42.0', location: 'East US'       },
    { recommendationId: 'az-rs-002', resourceId: '/subscriptions/demo/vm-staging-001', resourceName: 'vm-staging-web-01', resourceType: 'Virtual Machine', category: 'Cost Savings',    impact: 'Medium', currentSku: 'Standard_D2s_v3', targetSku: 'Standard_B2s',    monthlySavings: 85,  annualSavings: 1020, currency: 'USD', problem: 'Low utilization outside business hours', solution: 'Switch to burstable tier', maxCpuObserved: '22.8', maxMemoryObserved: '38.6', location: 'East US'       },
    { recommendationId: 'az-rs-003', resourceId: '/subscriptions/demo/func-001',       resourceName: 'func-data-processor', resourceType: 'Function App',  category: 'Best Practice',   impact: 'Low',    currentSku: 'Premium_P1v3',    targetSku: 'Consumption',     monthlySavings: 62,  annualSavings: 744,  currency: 'USD', problem: 'Function runs infrequently',             solution: 'Switch to Consumption plan', maxCpuObserved: '8.0', maxMemoryObserved: '24.0',  location: 'West Europe'   },
  ],
};

// ─── Azure Reservations (/api/xamops/azure/reservations) ─────────────────────
export const demoAzureReservations = {
  reservations: [
    { reservationId: 'az-ri-001', displayName: 'VM Reserved — D4s v3 East US',   sku: 'Standard_D4s_v3', quantity: 2, state: 'Succeeded', term: 'P1Y', billingPlan: 'Upfront', expiryDate: '2027-01-01', location: 'eastus',     scope: 'Single subscription', utilizationPercentage: 88 },
    { reservationId: 'az-ri-002', displayName: 'SQL DB Reserved — GP Gen5 2 vCores', sku: 'GP_Gen5_2', quantity: 1, state: 'Succeeded', term: 'P3Y', billingPlan: 'Upfront', expiryDate: '2029-01-01', location: 'eastus',     scope: 'Single subscription', utilizationPercentage: 95 },
    { reservationId: 'az-ri-003', displayName: 'App Service Reserved — P2v3',    sku: 'P2v3',            quantity: 1, state: 'Succeeded', term: 'P1Y', billingPlan: 'Monthly', expiryDate: '2027-03-15', location: 'westeurope', scope: 'Single subscription', utilizationPercentage: 72 },
  ],
  savingsPlans: [
    { savingsPlanId: 'az-sp-001', displayName: 'Compute Savings Plan — $200/hr', commitment: '$200.00/hour', paymentOption: 'Monthly', term: 'P3Y', state: 'Active', startDate: '2026-01-01', expiryDate: '2029-01-01', appliedScope: 'All subscriptions' },
  ],
  metrics: { totalReservations: 3, activeReservations: 3, totalSavingsPlans: 1, activeSavingsPlans: 1 },
  recommendations: [
    { serviceName: 'Virtual Machines', currentMonthlyCost: 1840, estimatedSavingsPercentage: 40, estimatedMonthlySavings: 736, recommendedTerm: '1 year', reason: 'High steady-state usage (> 80% utilization)' },
  ],
};

// ─── Azure Security (/api/xamops/azure/security) ──────────────────────────────
export const demoAzureSecurityData = {
  status: 'OK',
  secureScore: 68,
  maxScore: 100,
  alerts: [
    { alertId: 'az-sec-001', alertName: 'VM brute force detected',      severity: 'High',   status: 'Active',   resourceName: 'vm-prod-api-01',     description: 'Multiple failed SSH login attempts detected',              timeGenerated: new Date(Date.now() - 3600_000).toISOString()     },
    { alertId: 'az-sec-002', alertName: 'Suspicious IP communication',  severity: 'Medium', status: 'Active',   resourceName: 'vm-staging-web-01',  description: 'Outbound traffic to known malicious IP 45.227.255.0',      timeGenerated: new Date(Date.now() - 7200_000).toISOString()     },
    { alertId: 'az-sec-003', alertName: 'Storage account public access',severity: 'Medium', status: 'Dismissed',resourceName: 'storageprod001',      description: 'Storage account allows public blob access',                timeGenerated: new Date(Date.now() - 86400_000).toISOString()    },
  ],
  assessments: [
    { assessmentId: 'az-asm-001', displayName: 'MFA not enabled for subscription owners',       severity: 'High',   statusCode: 'Unhealthy', resourceId: '/subscriptions/demo',                    resourceName: 'Azure Enterprise',  category: 'Identity',  remediation: 'Enable MFA for all privileged accounts', complianceControl: 'SOC2 CC6.1' },
    { assessmentId: 'az-asm-002', displayName: 'SQL servers should use customer-managed keys',  severity: 'Medium', statusCode: 'Unhealthy', resourceId: '/subscriptions/demo/sql-prod-001',        resourceName: 'sql-prod-postgres', category: 'Data',      remediation: 'Configure CMK for SQL server encryption' },
    { assessmentId: 'az-asm-003', displayName: 'Endpoint protection should be installed on VMs',severity: 'High',  statusCode: 'Unhealthy', resourceId: '/subscriptions/demo/vm-staging-web-01',   resourceName: 'vm-staging-web-01', category: 'Compute',   remediation: 'Install Microsoft Defender for Endpoint' },
  ],
  // The Score Controls tab. This key was simply absent, and useAzureSecurityData normalises with
  // `Array.isArray(raw.scoreControls) ? raw.scoreControls : []` — so the tab rendered its
  // "Enable Microsoft Defender for Cloud" prompt while every other tab on the page had data.
  //
  // currentScore / maxScore are weighted points, not resource counts, and they are chosen to
  // reconcile with the secureScore above: 31.9 of 47 points is 67.9%, which is the 68.0 the KPI
  // card shows. The component divides and calls .toFixed on each number, so none may be absent.
  scoreControls: [
    { controlName: 'Enable MFA',                             currentScore: 5.0, maxScore: 10, percentage: 50,  healthyResourceCount: 3,  unhealthyResourceCount: 3, recoverableScore: 5.0 },
    { controlName: 'Secure management ports',                currentScore: 6.0, maxScore: 8,  percentage: 75,  healthyResourceCount: 14, unhealthyResourceCount: 4, recoverableScore: 2.0 },
    { controlName: 'Apply system updates',                   currentScore: 6.0, maxScore: 6,  percentage: 100, healthyResourceCount: 18, unhealthyResourceCount: 0, recoverableScore: 0.0 },
    { controlName: 'Remediate vulnerabilities',              currentScore: 3.6, maxScore: 6,  percentage: 60,  healthyResourceCount: 12, unhealthyResourceCount: 8, recoverableScore: 2.4 },
    { controlName: 'Encrypt data at rest',                   currentScore: 3.0, maxScore: 4,  percentage: 75,  healthyResourceCount: 7,  unhealthyResourceCount: 1, recoverableScore: 1.0 },
    { controlName: 'Manage access and permissions',          currentScore: 2.0, maxScore: 4,  percentage: 50,  healthyResourceCount: 16, unhealthyResourceCount: 6, recoverableScore: 2.0 },
    { controlName: 'Restrict unauthorized network access',   currentScore: 2.8, maxScore: 4,  percentage: 70,  healthyResourceCount: 21, unhealthyResourceCount: 5, recoverableScore: 1.2 },
    { controlName: 'Enable endpoint protection',             currentScore: 0.5, maxScore: 2,  percentage: 25,  healthyResourceCount: 17, unhealthyResourceCount: 1, recoverableScore: 1.5 },
    { controlName: 'Protect applications against DDoS',      currentScore: 2.0, maxScore: 2,  percentage: 100, healthyResourceCount: 4,  unhealthyResourceCount: 0, recoverableScore: 0.0 },
    { controlName: 'Enable auditing and logging',            currentScore: 1.0, maxScore: 1,  percentage: 100, healthyResourceCount: 9,  unhealthyResourceCount: 0, recoverableScore: 0.0 },
  ],
};

// ─── Azure Disk Rightsizing (/api/azure/disks/volumes/{accountId}) ───────────
// Mirrors demoGcpDisks, but with Azure's vocabulary: resourceGroup instead of zone, and a
// diskType from Premium_LRS | Standard_LRS | StandardSSD_LRS | UltraSSD_LRS, which is what
// diskTypeLabel() on the page maps to a friendly name.
//
// The KPI cards are all derived from this one array — potential savings sums estimatedSavings,
// and the three counters filter on `recommendation` — so there is no separate summary fixture.
// Attached disks carry a numeric usedPercent and agentDeployed: true, because the page shows an
// amber "install the disk agent" banner for any attached disk missing usage data.
export const demoAzureDisks = [
  { diskName: 'vm-prod-api-01-datadisk',  resourceGroup: 'rg-production', region: 'eastus',       diskType: 'Premium_LRS',     sizeGb: 512, status: 'Attached', attached: true,  instanceName: 'vm-prod-api-01',    monthlyCost: 5248, usedPercent: 28, usedGb: 143, freeGb: 369, agentDeployed: true,  recommendation: 'SHRINK',            recommendedSizeGb: 256, estimatedSavings: 2624, recommendationReason: 'Average usage 28% over 30 days — 256 GB is sufficient' },
  { diskName: 'vm-analytics-01-datadisk', resourceGroup: 'rg-data',       region: 'centralindia', diskType: 'StandardSSD_LRS', sizeGb: 256, status: 'Attached', attached: true,  instanceName: 'vm-analytics-01',   monthlyCost: 1536, usedPercent: 91, usedGb: 233, freeGb: 23,  agentDeployed: true,  recommendation: 'EXPAND',            recommendedSizeGb: 512, estimatedSavings: -1536, recommendationReason: 'Disk usage at 91% — approaching capacity' },
  { diskName: 'vm-legacy-web-01-osdisk',  resourceGroup: 'rg-legacy',     region: 'eastus',       diskType: 'Premium_LRS',     sizeGb: 128, status: 'Unattached', attached: false, instanceName: undefined,         monthlyCost: 1312, usedPercent: 0,  usedGb: 0,   freeGb: 128, agentDeployed: false, recommendation: 'DELETE_UNATTACHED', recommendedSizeGb: 0,   estimatedSavings: 1312, recommendationReason: 'Unattached for 52 days — the VM was deleted on 30 Aug' },
  { diskName: 'vmss-batch-restore-disk',  resourceGroup: 'rg-data',       region: 'centralindia', diskType: 'Standard_LRS',    sizeGb: 1024, status: 'Unattached', attached: false, instanceName: undefined,        monthlyCost: 3686, usedPercent: 0,  usedGb: 0,   freeGb: 1024, agentDeployed: false, recommendation: 'DELETE_UNATTACHED', recommendedSizeGb: 0,  estimatedSavings: 3686, recommendationReason: 'Restore-point disk unattached for 38 days' },
  { diskName: 'vm-staging-web-01-osdisk', resourceGroup: 'rg-staging',    region: 'westeurope',   diskType: 'StandardSSD_LRS', sizeGb: 128, status: 'Attached', attached: true,  instanceName: 'vm-staging-web-01', monthlyCost: 768,  usedPercent: 22, usedGb: 28,  freeGb: 100, agentDeployed: true,  recommendation: 'SHRINK',            recommendedSizeGb: 64,  estimatedSavings: 384,  recommendationReason: 'Usage consistently below 30% over 30 days' },
  { diskName: 'vm-prod-api-01-osdisk',    resourceGroup: 'rg-production', region: 'eastus',       diskType: 'Premium_LRS',     sizeGb: 128, status: 'Attached', attached: true,  instanceName: 'vm-prod-api-01',    monthlyCost: 1312, usedPercent: 57, usedGb: 73,  freeGb: 55,  agentDeployed: true,  recommendation: 'NONE',              recommendedSizeGb: 128, estimatedSavings: 0,    recommendationReason: 'Utilization optimal' },
  { diskName: 'sqldb-prod-datadisk',      resourceGroup: 'rg-production', region: 'eastus',       diskType: 'Premium_LRS',     sizeGb: 256, status: 'Attached', attached: true,  instanceName: 'sqldb-prod-orders', monthlyCost: 2624, usedPercent: 64, usedGb: 164, freeGb: 92,  agentDeployed: true,  recommendation: 'NONE',              recommendedSizeGb: 256, estimatedSavings: 0,    recommendationReason: 'Utilization optimal' },
];

// ─── Azure disk action history (/api/azure/disks/history/{accountId}) ────────
// The Action History tab renders `volumeId` in its Disk column, not diskName.
export const demoAzureDiskActions = [
  { id: 4102, volumeId: 'vm-dev-sandbox-01-osdisk',  region: 'eastus',       actionType: 'DELETE_UNATTACHED', oldSizeGb: 128, newSizeGb: 0,   estimatedSavings: 1312, status: 'SUCCESS',     initiatedAt: new Date(Date.now() - 3 * 86400_000).toISOString(),  completedAt: new Date(Date.now() - 3 * 86400_000 + 42_000).toISOString() },
  { id: 4101, volumeId: 'vm-etl-runner-02-datadisk', region: 'centralindia', actionType: 'SHRINK',            oldSizeGb: 512, newSizeGb: 256, estimatedSavings: 2624, status: 'SUCCESS',     initiatedAt: new Date(Date.now() - 6 * 86400_000).toISOString(),  completedAt: new Date(Date.now() - 6 * 86400_000 + 318_000).toISOString() },
  { id: 4100, volumeId: 'vm-analytics-02-datadisk',  region: 'centralindia', actionType: 'EXPAND',            oldSizeGb: 256, newSizeGb: 512, estimatedSavings: -1536, status: 'SUCCESS',    initiatedAt: new Date(Date.now() - 11 * 86400_000).toISOString(), completedAt: new Date(Date.now() - 11 * 86400_000 + 266_000).toISOString() },
  { id: 4099, volumeId: 'vm-legacy-db-01-datadisk',  region: 'westeurope',   actionType: 'SHRINK',            oldSizeGb: 1024, newSizeGb: 512, estimatedSavings: 3686, status: 'FAILED',     initiatedAt: new Date(Date.now() - 14 * 86400_000).toISOString(), completedAt: new Date(Date.now() - 14 * 86400_000 + 94_000).toISOString(), errorMessage: 'Azure rejected the resize: the disk must be detached before shrinking. Deallocate vm-legacy-db-01 and retry.' },
];

// ─── Azure CloudSitter (/api/azure/cloudsitter/vms|policies|assignments) ────
// `/vms` returns a flat string map per VM, exactly as AzureCloudsitterService.fetchVmsFromAzure
// builds it: name, resourceGroup, region, size and state. `state` is Azure's own
// PowerState.toString(), hence the "PowerState/" prefix.
//
// useAzureCloudSitter keys each row `${name}|${resourceGroup}` — note resourceGroup, not region,
// unlike GCP which keys on the zone.
export const demoAzureCloudSitterVms = [
  { name: 'vm-prod-api-01',    resourceGroup: 'rg-production', region: 'eastus',       size: 'Standard_D4s_v3',  state: 'PowerState/running' },
  { name: 'vm-prod-api-02',    resourceGroup: 'rg-production', region: 'eastus',       size: 'Standard_D4s_v3',  state: 'PowerState/running' },
  { name: 'vm-prod-web-01',    resourceGroup: 'rg-production', region: 'eastus',       size: 'Standard_D2s_v3',  state: 'PowerState/running' },
  { name: 'vm-staging-web-01', resourceGroup: 'rg-staging',    region: 'westeurope',   size: 'Standard_B2ms',    state: 'PowerState/running' },
  { name: 'vm-analytics-01',   resourceGroup: 'rg-data',       region: 'centralindia', size: 'Standard_E8s_v3',  state: 'PowerState/running' },
  { name: 'vm-analytics-02',   resourceGroup: 'rg-data',       region: 'centralindia', size: 'Standard_E8s_v3',  state: 'PowerState/running' },
  { name: 'vm-etl-runner-01',  resourceGroup: 'rg-data',       region: 'centralindia', size: 'Standard_D8s_v3',  state: 'PowerState/running' },
  { name: 'vm-dev-bastion',    resourceGroup: 'rg-dev',        region: 'eastus',       size: 'Standard_B1s',     state: 'PowerState/deallocated' },
];

export const demoAzureCloudSitterPolicies = [
  { id: 801, name: 'Office Hours (IST)', type: 'SCHEDULE', timeZone: 'Asia/Kolkata', notificationsEnabled: true,  scheduleJson: demoOfficeHoursSchedule },
  { id: 802, name: 'Batch Window',       type: 'SCHEDULE', timeZone: 'Asia/Kolkata', notificationsEnabled: false, scheduleJson: demoBatchWindowSchedule },
  { id: 803, name: 'Always On (Prod)',   type: 'SCHEDULE', timeZone: 'Asia/Kolkata', notificationsEnabled: true,  scheduleJson: '' },
];

// Object map keyed `${name}|${resourceGroup}` — NOT an array. The hook does
// assignResponse[resourceKey] and then reads assignment.policy.name unguarded, so the empty
// array that used to be served here was the wrong shape as well as empty.
export const demoAzureCloudSitterAssignments: Record<string, { policy: typeof demoAzureCloudSitterPolicies[number]; monthlySavings: number }> = {
  'vm-staging-web-01|rg-staging': { policy: demoAzureCloudSitterPolicies[0], monthlySavings: 164.80 },
  'vm-analytics-02|rg-data':      { policy: demoAzureCloudSitterPolicies[1], monthlySavings: 412.60 },
  'vm-etl-runner-01|rg-data':     { policy: demoAzureCloudSitterPolicies[1], monthlySavings: 286.40 },
  'vm-dev-bastion|rg-dev':        { policy: demoAzureCloudSitterPolicies[0], monthlySavings: 42.20 },
  'vm-prod-api-01|rg-production': { policy: demoAzureCloudSitterPolicies[2], monthlySavings: 0 },
};

// ─── Azure Performance (/api/xamops/azure/performance) ───────────────────────
export const demoAzurePerformanceData = {
  status: 'OK',
  performanceScore: 74,
  insights: [
    { insightId: 'az-pi-001', resourceName: 'vm-prod-api-01',    resourceType: 'Virtual Machine', region: 'East US',       severity: 'High',   description: 'CPU utilization consistently above 85%',            recommendation: 'Scale up to Standard_D8s_v3 or enable VMSS autoscaling' },
    { insightId: 'az-pi-002', resourceName: 'sql-prod-postgres',  resourceType: 'SQL Database',    region: 'East US',       severity: 'Medium', description: 'DTU consumption near limit during business hours',  recommendation: 'Upgrade to vCore model or enable elastic pool' },
    { insightId: 'az-pi-003', resourceName: 'func-data-processor',resourceType: 'Function App',    region: 'West Europe',   severity: 'Low',    description: 'Cold start latency > 3s on first invocation',       recommendation: 'Enable Always On or use Premium plan' },
    { insightId: 'az-pi-004', resourceName: 'storageprod001',     resourceType: 'Storage Account', region: 'Southeast Asia',severity: 'Medium', description: 'Throttling detected on blob operations',            recommendation: 'Increase request rate limits or use geo-redundant storage' },
  ],
};

// ─── Azure Alerts (/api/xamops/azure/alerts) ──────────────────────────────────
export const demoAzureAlertsData = {
  status: 'OK',
  alerts: [
    { alertId: 'az-alert-001', alertName: 'High CPU — vm-prod-api-01',      description: 'CPU > 90% for 15 minutes', severity: 'Sev1', severityLabel: 'Critical',      alertState: 'New',          monitorCondition: 'Fired',    signalType: 'Metric',      resourceName: 'vm-prod-api-01',     resourceGroup: 'rg-production', resourceType: 'Microsoft.Compute/virtualMachines', startDateTime: new Date(Date.now() - 1800_000).toISOString()  },
    { alertId: 'az-alert-002', alertName: 'SQL DTU Limit Warning',           description: 'DTU usage at 88%',         severity: 'Sev2', severityLabel: 'Error',         alertState: 'Acknowledged', monitorCondition: 'Fired',    signalType: 'Metric',      resourceName: 'sql-prod-postgres',  resourceGroup: 'rg-production', resourceType: 'Microsoft.Sql/servers/databases',   startDateTime: new Date(Date.now() - 3600_000).toISOString()  },
    { alertId: 'az-alert-003', alertName: 'Storage Throttling Detected',     description: 'Blob operations throttled',severity: 'Sev2', severityLabel: 'Error',         alertState: 'New',          monitorCondition: 'Fired',    signalType: 'Metric',      resourceName: 'storageprod001',     resourceGroup: 'rg-data',       resourceType: 'Microsoft.Storage/storageAccounts', startDateTime: new Date(Date.now() - 7200_000).toISOString()  },
    { alertId: 'az-alert-004', alertName: 'App Service Response Time Spike', description: 'P95 latency > 2s',         severity: 'Sev3', severityLabel: 'Warning',       alertState: 'New',          monitorCondition: 'Fired',    signalType: 'Metric',      resourceName: 'app-service-prod',   resourceGroup: 'rg-production', resourceType: 'Microsoft.Web/sites',               startDateTime: new Date(Date.now() - 900_000).toISOString()   },
    { alertId: 'az-alert-005', alertName: 'AKS Node CPU Alert',              description: 'Node pool CPU > 80%',      severity: 'Sev3', severityLabel: 'Warning',       alertState: 'Resolved',     monitorCondition: 'Resolved', signalType: 'Metric',      resourceName: 'aks-prod-cluster',   resourceGroup: 'rg-production', resourceType: 'Microsoft.ContainerService/managedClusters', startDateTime: new Date(Date.now() - 86400_000).toISOString() },
  ],
};

// ─── AKS Clusters (/api/xamops/aks/clusters) ─────────────────────────────────
export const demoAksClusters = [
  { name: 'aks-prod-cluster',    resourceGroup: 'rg-production', location: 'eastus',       kubernetesVersion: '1.28.5', provisioningState: 'Succeeded', nodeCount: 5, connected: true  },
  { name: 'aks-staging-cluster', resourceGroup: 'rg-staging',    location: 'westeurope',   kubernetesVersion: '1.27.9', provisioningState: 'Succeeded', nodeCount: 2, connected: true  },
  { name: 'aks-data-cluster',    resourceGroup: 'rg-data',       location: 'centralindia', kubernetesVersion: '1.27.9', provisioningState: 'Succeeded', nodeCount: 3, connected: false },
];

// ─── Observability Metrics (/api/observability/metrics/query) ─────────────────
// PromQL matrix format expected by useObservabilityData fetchMetrics()
function genMetricValues(base: number, count = 24, jitter = 0.15): [number, string][] {
  const now = Math.floor(Date.now() / 1000);
  return Array.from({ length: count }, (_, i) => [
    now - (count - i) * 300,
    (base * (1 + (Math.random() - 0.5) * jitter)).toFixed(2),
  ]);
}
export const demoObservabilityMetrics = {
  data: {
    resultType: 'matrix',
    result: [
      { metric: { host: 'prod-server-01', job: 'node-exporter' }, values: genMetricValues(62.4) },
      { metric: { host: 'prod-server-02', job: 'node-exporter' }, values: genMetricValues(48.8) },
      { metric: { host: 'staging-server', job: 'node-exporter' }, values: genMetricValues(31.2) },
    ],
  },
};

// ─── GKE Cluster Dashboard (/api/xamops/gke/{name}/dashboard) ─────────────────
export const demoGkeDashboard = {
  clusterName: 'gke-prod-cluster-01',
  location: 'us-central1',
  status: 'RUNNING',
  version: '1.28.5-gke.1217000',
  endpoint: '34.122.45.67',
  connected: true,
  lastSyncedAt: new Date().toISOString(),
  overview: {
    totalNodes: 6,
    totalPods: 48,
    totalNamespaces: 8,
    cpuUsageMillicores: 14200,
    cpuCapacityMillicores: 24000,
    cpuUsagePercent: 59.2,
    memoryUsageBytes: 52_428_800_000,
    memoryCapacityBytes: 103_079_510_016,
    memoryUsagePercent: 50.9,
  },
  nodePools: [
    { name: 'default-pool', machineType: 'n2-standard-4', nodeCount: 3, version: '1.28.5-gke.1217000', autoscalingEnabled: true, minNodes: 2, maxNodes: 6, status: 'RUNNING', diskSizeGb: '100', imageType: 'COS_CONTAINERD' },
    { name: 'batch-pool',   machineType: 'n2-standard-8', nodeCount: 3, version: '1.28.5-gke.1217000', autoscalingEnabled: true, minNodes: 1, maxNodes: 5, status: 'RUNNING', diskSizeGb: '200', imageType: 'COS_CONTAINERD' },
  ],
  workloadHealth: {
    clusterHealthScore: 92,
    pods: [
      { name: 'api-server-7d9f4b-xk2p', namespace: 'production', phase: 'Running', nodeName: 'gke-prod-node-001', restartCount: 0, cpuUsage: 420, memoryUsage: 512, cpuRequest: 500, memoryRequest: 512, age: '14d', podIp: '10.0.1.4', ownerKind: 'Deployment', ownerName: 'api-server' },
      { name: 'api-server-7d9f4b-mn3q', namespace: 'production', phase: 'Running', nodeName: 'gke-prod-node-002', restartCount: 1, cpuUsage: 380, memoryUsage: 490, cpuRequest: 500, memoryRequest: 512, age: '14d', podIp: '10.0.1.5', ownerKind: 'Deployment', ownerName: 'api-server' },
      { name: 'worker-6c8d5f-pq7r',     namespace: 'production', phase: 'Running', nodeName: 'gke-prod-node-003', restartCount: 0, cpuUsage: 1840, memoryUsage: 2048, cpuRequest: 2000, memoryRequest: 2048, age: '8d', podIp: '10.0.1.6', ownerKind: 'Deployment', ownerName: 'worker' },
      { name: 'postgres-0',             namespace: 'databases',  phase: 'Running', nodeName: 'gke-prod-node-004', restartCount: 0, cpuUsage: 620, memoryUsage: 1536, cpuRequest: 1000, memoryRequest: 2048, age: '30d', podIp: '10.0.2.1', ownerKind: 'StatefulSet', ownerName: 'postgres' },
      { name: 'redis-0',                namespace: 'databases',  phase: 'Running', nodeName: 'gke-prod-node-005', restartCount: 0, cpuUsage: 80,  memoryUsage: 256,  cpuRequest: 100,  memoryRequest: 256, age: '30d', podIp: '10.0.2.2', ownerKind: 'StatefulSet', ownerName: 'redis' },
      { name: 'nginx-ingress-abc12',    namespace: 'ingress',    phase: 'Running', nodeName: 'gke-prod-node-001', restartCount: 0, cpuUsage: 120, memoryUsage: 128,  cpuRequest: 200,  memoryRequest: 256, age: '45d', podIp: '10.0.3.1', ownerKind: 'DaemonSet',  ownerName: 'nginx-ingress' },
      { name: 'batch-job-etl-9xk2m',   namespace: 'batch',      phase: 'Running', nodeName: 'gke-prod-node-006', restartCount: 0, cpuUsage: 3200, memoryUsage: 4096, cpuRequest: 4000, memoryRequest: 4096, age: '2d', podIp: '10.0.4.1', ownerKind: 'Job', ownerName: 'batch-etl' },
      { name: 'monitoring-agent-n1',    namespace: 'monitoring', phase: 'Running', nodeName: 'gke-prod-node-002', restartCount: 0, cpuUsage: 60,  memoryUsage: 192,  cpuRequest: 100,  memoryRequest: 256, age: '60d', podIp: '10.0.5.1', ownerKind: 'DaemonSet',  ownerName: 'monitoring-agent' },
    ],
    deployments: [
      { name: 'api-server', namespace: 'production', replicas: 2, availableReplicas: 2, readyReplicas: 2 },
      { name: 'worker',     namespace: 'production', replicas: 1, availableReplicas: 1, readyReplicas: 1 },
      { name: 'frontend',   namespace: 'production', replicas: 2, availableReplicas: 2, readyReplicas: 2 },
    ],
    statefulsets: [
      { name: 'postgres', namespace: 'databases', replicas: 1, readyReplicas: 1, kind: 'StatefulSet' },
      { name: 'redis',    namespace: 'databases', replicas: 1, readyReplicas: 1, kind: 'StatefulSet' },
    ],
    daemonsets: [
      { name: 'nginx-ingress',    namespace: 'ingress',    replicas: 6, readyReplicas: 6, kind: 'DaemonSet' },
      { name: 'monitoring-agent', namespace: 'monitoring', replicas: 6, readyReplicas: 6, kind: 'DaemonSet' },
    ],
  },
  costMetrics: {
    dailyCost: 48.20,
    namespaceCosts: [
      { namespace: 'production', cpuUsageMillicores: 8400, memoryUsageMb: 6144, podCount: 5, dailyCost: 28.40, monthlyCost: 852.00 },
      { namespace: 'databases',  cpuUsageMillicores: 2800, memoryUsageMb: 4096, podCount: 2, dailyCost: 12.60, monthlyCost: 378.00 },
      { namespace: 'batch',      cpuUsageMillicores: 2400, memoryUsageMb: 4096, podCount: 1, dailyCost: 5.80,  monthlyCost: 174.00 },
      { namespace: 'ingress',    cpuUsageMillicores: 600,  memoryUsageMb: 768,  podCount: 6, dailyCost: 1.40,  monthlyCost: 42.00  },
    ],
    workloadCosts: [
      { name: 'worker',     namespace: 'production', kind: 'Deployment', cpuUsageMillicores: 3200, memoryUsageMb: 4096, podCount: 1, dailyCost: 18.20, monthlyCost: 546.00 },
      { name: 'postgres',   namespace: 'databases',  kind: 'StatefulSet', cpuUsageMillicores: 2200, memoryUsageMb: 3072, podCount: 1, dailyCost: 10.80, monthlyCost: 324.00 },
      { name: 'api-server', namespace: 'production', kind: 'Deployment', cpuUsageMillicores: 2800, memoryUsageMb: 2048, podCount: 2, dailyCost: 8.40,  monthlyCost: 252.00 },
      { name: 'batch-etl',  namespace: 'batch',      kind: 'Job',        cpuUsageMillicores: 3200, memoryUsageMb: 4096, podCount: 1, dailyCost: 5.80,  monthlyCost: 174.00 },
    ],
  },
  resourceUtilization: {
    nodes: [
      { nodeName: 'gke-prod-node-001', cpuUsagePercent: 62.4, memoryUsagePercent: 58.2, cpuUsageMillicores: 2496, cpuCapacityMillicores: 4000, cpuRequestsPercent: 70.0, memoryRequestsPercent: 65.0 },
      { nodeName: 'gke-prod-node-002', cpuUsagePercent: 54.8, memoryUsagePercent: 48.6, cpuUsageMillicores: 2192, cpuCapacityMillicores: 4000, cpuRequestsPercent: 60.0, memoryRequestsPercent: 55.0 },
      { nodeName: 'gke-prod-node-003', cpuUsagePercent: 78.2, memoryUsagePercent: 72.4, cpuUsageMillicores: 3128, cpuCapacityMillicores: 4000, cpuRequestsPercent: 85.0, memoryRequestsPercent: 80.0 },
      { nodeName: 'gke-prod-node-004', cpuUsagePercent: 42.1, memoryUsagePercent: 62.8, cpuUsageMillicores: 3368, cpuCapacityMillicores: 8000, cpuRequestsPercent: 50.0, memoryRequestsPercent: 70.0 },
      { nodeName: 'gke-prod-node-005', cpuUsagePercent: 38.4, memoryUsagePercent: 44.2, cpuUsageMillicores: 3072, cpuCapacityMillicores: 8000, cpuRequestsPercent: 45.0, memoryRequestsPercent: 50.0 },
      { nodeName: 'gke-prod-node-006', cpuUsagePercent: 84.6, memoryUsagePercent: 78.1, cpuUsageMillicores: 6768, cpuCapacityMillicores: 8000, cpuRequestsPercent: 90.0, memoryRequestsPercent: 85.0 },
    ],
  },
  nodeMetrics: {
    nodes: [
      { name: 'gke-prod-node-001', ready: true, diskPressure: false, memoryPressure: false, instanceType: 'n2-standard-4', zone: 'us-central1-a', internalIp: '10.128.0.1', kubeletVersion: 'v1.28.5', nodePool: 'default-pool', cpuCapacity: 4000, memoryCapacity: 15360, cpuUsage: 62, cpuUsageMillicores: 2496, memoryUsage: 58, podCount: 14 },
      { name: 'gke-prod-node-002', ready: true, diskPressure: false, memoryPressure: false, instanceType: 'n2-standard-4', zone: 'us-central1-b', internalIp: '10.128.0.2', kubeletVersion: 'v1.28.5', nodePool: 'default-pool', cpuCapacity: 4000, memoryCapacity: 15360, cpuUsage: 55, cpuUsageMillicores: 2192, memoryUsage: 49, podCount: 12 },
      { name: 'gke-prod-node-003', ready: true, diskPressure: false, memoryPressure: false, instanceType: 'n2-standard-4', zone: 'us-central1-c', internalIp: '10.128.0.3', kubeletVersion: 'v1.28.5', nodePool: 'default-pool', cpuCapacity: 4000, memoryCapacity: 15360, cpuUsage: 78, cpuUsageMillicores: 3128, memoryUsage: 72, podCount: 10 },
      { name: 'gke-prod-node-004', ready: true, diskPressure: false, memoryPressure: false, instanceType: 'n2-standard-8', zone: 'us-central1-a', internalIp: '10.128.0.4', kubeletVersion: 'v1.28.5', nodePool: 'batch-pool',   cpuCapacity: 8000, memoryCapacity: 30720, cpuUsage: 42, cpuUsageMillicores: 3368, memoryUsage: 63, podCount: 6  },
      { name: 'gke-prod-node-005', ready: true, diskPressure: false, memoryPressure: false, instanceType: 'n2-standard-8', zone: 'us-central1-b', internalIp: '10.128.0.5', kubeletVersion: 'v1.28.5', nodePool: 'batch-pool',   cpuCapacity: 8000, memoryCapacity: 30720, cpuUsage: 38, cpuUsageMillicores: 3072, memoryUsage: 44, podCount: 4  },
      { name: 'gke-prod-node-006', ready: true, diskPressure: false, memoryPressure: true,  instanceType: 'n2-standard-8', zone: 'us-central1-c', internalIp: '10.128.0.6', kubeletVersion: 'v1.28.5', nodePool: 'batch-pool',   cpuCapacity: 8000, memoryCapacity: 30720, cpuUsage: 85, cpuUsageMillicores: 6768, memoryUsage: 78, podCount: 2  },
    ],
  },
  containerMetrics: {
    containers: [
      { name: 'api-server',      pod: 'api-server-7d9f4b-xk2p', namespace: 'production', image: 'gcr.io/xammer/api-server:v2.4.1',  state: 'running', ready: true,  restartCount: 0, cpuUsage: 420,  memoryUsage: 512,  fsUsage: 2.1 },
      { name: 'api-server',      pod: 'api-server-7d9f4b-mn3q', namespace: 'production', image: 'gcr.io/xammer/api-server:v2.4.1',  state: 'running', ready: true,  restartCount: 1, cpuUsage: 380,  memoryUsage: 490,  fsUsage: 2.0 },
      { name: 'worker',          pod: 'worker-6c8d5f-pq7r',     namespace: 'production', image: 'gcr.io/xammer/worker:v1.8.3',     state: 'running', ready: true,  restartCount: 0, cpuUsage: 1840, memoryUsage: 2048, fsUsage: 5.4 },
      { name: 'postgres',        pod: 'postgres-0',             namespace: 'databases',  image: 'postgres:15.2',                   state: 'running', ready: true,  restartCount: 0, cpuUsage: 620,  memoryUsage: 1536, fsUsage: 45.2 },
      { name: 'redis',           pod: 'redis-0',                namespace: 'databases',  image: 'redis:7.2-alpine',               state: 'running', ready: true,  restartCount: 0, cpuUsage: 80,   memoryUsage: 256,  fsUsage: 0.8 },
      { name: 'nginx-ingress',   pod: 'nginx-ingress-abc12',    namespace: 'ingress',    image: 'k8s.gcr.io/ingress-nginx:v1.8.1', state: 'running', ready: true,  restartCount: 0, cpuUsage: 120,  memoryUsage: 128,  fsUsage: 0.2 },
      { name: 'etl-processor',   pod: 'batch-job-etl-9xk2m',   namespace: 'batch',      image: 'gcr.io/xammer/etl:v3.1.0',       state: 'running', ready: true,  restartCount: 0, cpuUsage: 3200, memoryUsage: 4096, fsUsage: 12.6 },
      { name: 'monitoring-agent',pod: 'monitoring-agent-n1',    namespace: 'monitoring', image: 'gcr.io/google-containers/prometheus-to-sd:v0.11.3', state: 'running', ready: true, restartCount: 0, cpuUsage: 60, memoryUsage: 192, fsUsage: 0.4 },
    ],
  },
  securityMetrics: {
    totalEvents: 3,
    eventsByPriority: { WARNING: 2, NOTICE: 1 },
    alerts: [
      { rule: 'Terminal shell in container', priority: 'WARNING', count: 2, lastSeen: new Date(Date.now() - 7200_000).toISOString(), namespace: 'production' },
      { rule: 'Sensitive file opened',       priority: 'NOTICE',  count: 1, lastSeen: new Date(Date.now() - 14400_000).toISOString(), namespace: 'databases' },
    ],
  },
};

// ─── AWS Prowler Compliance (/api/xamops/security/prowler/*) ─────────────────
// The demo sidebar defaults to an AWS account, so this is the set ComplianceOps
// actually shows on first load. Findings carry `remediation` and `metadata`
// alongside the GCP/Azure fields — the drawer reads both.
export const demoAwsProwlerStatus = { status: 'COMPLETED', findingsCount: 22 };
export const demoAwsProwlerFindings = [
  { status_code: 'FAIL', severity: 'critical', metadata: { event_code: 's3_bucket_public_read_acl' },     message: 'Bucket xammer-prod-assets grants READ to AllUsers.',            finding_info: { title: 'S3 buckets should block public read access', desc: 'The bucket ACL grants s3:GetObject to AllUsers, exposing every object to the internet.' }, resources: [{ uid: 'arn:aws:s3:::xammer-prod-assets', name: 'xammer-prod-assets', type: 'AwsS3Bucket', region: 'ap-south-1' }], remediation: { desc: 'Enable S3 Block Public Access at the account level and remove the AllUsers grant.', references: ['https://docs.aws.amazon.com/AmazonS3/latest/userguide/access-control-block-public-access.html'] }, unmapped: { compliance: { CIS: ['2.1.5'], SOC2: ['CC6.1', 'CC6.6'], 'PCI-DSS': ['1.3.2'], HIPAA: ['164.312(a)(1)'], 'ISO-27001': ['A.8.3'] } } },
  { status_code: 'FAIL', severity: 'critical', metadata: { event_code: 'iam_root_access_key_present' },   message: 'Root account has 1 active access key.',                         finding_info: { title: 'Root account should not have active access keys', desc: 'An active root access key bypasses per-user accountability and cannot be scoped down.' }, resources: [{ uid: 'arn:aws:iam::112233445566:root', name: 'root', type: 'AwsIamUser', region: 'global' }], remediation: { desc: 'Delete the root access key and use IAM roles for programmatic access.', references: ['https://docs.aws.amazon.com/IAM/latest/UserGuide/id_root-user.html'] }, unmapped: { compliance: { CIS: ['1.4'], SOC2: ['CC6.1'], 'PCI-DSS': ['8.2.1'], NIST: ['AC-2'] } } },
  { status_code: 'FAIL', severity: 'critical', metadata: { event_code: 'rds_instance_publicly_accessible' }, message: 'RDS instance prod-orders-db is internet-facing.',             finding_info: { title: 'RDS instances should not be publicly accessible', desc: 'The instance has a public endpoint, exposing the database directly to the internet.' }, resources: [{ uid: 'arn:aws:rds:ap-south-1:112233445566:db:prod-orders-db', name: 'prod-orders-db', type: 'AwsRdsDbInstance', region: 'ap-south-1' }], remediation: { desc: 'Set PubliclyAccessible to false and reach the instance through a private subnet or VPN.', references: ['https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/USER_VPC.html'] }, unmapped: { compliance: { CIS: ['2.3.3'], SOC2: ['CC6.6'], 'PCI-DSS': ['1.3.1'], HIPAA: ['164.312(e)(1)'] } } },
  { status_code: 'FAIL', severity: 'high',     metadata: { event_code: 'ec2_sg_ssh_open_to_world' },      message: '4 security groups allow 0.0.0.0/0 on port 22.',                 finding_info: { title: 'Security groups should not allow unrestricted SSH', desc: 'Inbound TCP/22 is open to the entire internet on several production security groups.' }, resources: [{ uid: 'sg-0a1b2c3d4e5f', name: 'prod-web-sg', type: 'AwsEc2SecurityGroup', region: 'ap-south-1' }], remediation: { desc: 'Restrict ingress to your VPN CIDR, or replace SSH with SSM Session Manager.', references: ['https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager.html'] }, unmapped: { compliance: { CIS: ['5.2'], SOC2: ['CC6.6'], 'PCI-DSS': ['1.2.1'], NIST: ['SC-7'], 'ISO-27001': ['A.8.20'] } } },
  { status_code: 'FAIL', severity: 'high',     metadata: { event_code: 'ebs_volume_encryption_disabled' }, message: '17 EBS volumes are unencrypted.',                              finding_info: { title: 'EBS volumes should be encrypted at rest', desc: 'Volumes created without a KMS key store data and snapshots in plaintext.' }, resources: [{ uid: 'vol-0f1e2d3c4b5a', name: 'prod-api-root', type: 'AwsEc2Volume', region: 'ap-south-1' }], remediation: { desc: 'Enable EBS encryption by default, then snapshot and restore each volume with encryption on.', references: ['https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/EBSEncryption.html'] }, unmapped: { compliance: { CIS: ['2.2.1'], SOC2: ['CC6.7'], HIPAA: ['164.312(a)(2)(iv)'], 'ISO-27001': ['A.8.24'] } } },
  { status_code: 'FAIL', severity: 'high',     metadata: { event_code: 'iam_user_mfa_disabled' },         message: '6 IAM users have no MFA device.',                              finding_info: { title: 'IAM users should have MFA enabled', desc: 'Console users without MFA are vulnerable to credential stuffing and phishing.' }, resources: [{ uid: 'arn:aws:iam::112233445566:user/svc-deploy', name: 'svc-deploy', type: 'AwsIamUser', region: 'global' }], remediation: { desc: 'Enforce MFA with an IAM policy condition on aws:MultiFactorAuthPresent.', references: ['https://docs.aws.amazon.com/IAM/latest/UserGuide/id_credentials_mfa.html'] }, unmapped: { compliance: { CIS: ['1.10'], SOC2: ['CC6.1'], 'PCI-DSS': ['8.3.1'], NIST: ['IA-2'] } } },
  { status_code: 'FAIL', severity: 'high',     metadata: { event_code: 'kms_cmk_rotation_disabled' },     message: '5 customer-managed keys have rotation disabled.',              finding_info: { title: 'KMS customer-managed keys should have rotation enabled', desc: 'Keys without annual rotation increase the blast radius of a key compromise.' }, resources: [{ uid: 'arn:aws:kms:ap-south-1:112233445566:key/8f2c', name: 'prod-data-key', type: 'AwsKmsKey', region: 'ap-south-1' }], remediation: { desc: 'Enable automatic key rotation on every customer-managed key.', references: ['https://docs.aws.amazon.com/kms/latest/developerguide/rotate-keys.html'] }, unmapped: { compliance: { CIS: ['3.6'], SOC2: ['CC6.7'], 'PCI-DSS': ['3.6.4'], NIST: ['SC-12'] } } },
  { status_code: 'FAIL', severity: 'medium',   metadata: { event_code: 'cloudtrail_log_file_validation_disabled' }, message: 'Log file validation is off on xammer-org-trail.',      finding_info: { title: 'CloudTrail log file validation should be enabled', desc: 'Without validation digests, tampering with delivered log files cannot be detected.' }, resources: [{ uid: 'arn:aws:cloudtrail:ap-south-1:112233445566:trail/xammer-org-trail', name: 'xammer-org-trail', type: 'AwsCloudTrailTrail', region: 'ap-south-1' }], remediation: { desc: 'Re-create the trail with EnableLogFileValidation set to true.', references: ['https://docs.aws.amazon.com/awscloudtrail/latest/userguide/cloudtrail-log-file-validation-intro.html'] }, unmapped: { compliance: { CIS: ['3.2'], SOC2: ['CC7.2'], NIST: ['AU-9'] } } },
  { status_code: 'FAIL', severity: 'medium',   metadata: { event_code: 'elbv2_access_logs_disabled' },    message: 'Access logging is off on 4 load balancers.',                   finding_info: { title: 'Load balancers should have access logging enabled', desc: 'Without access logs there is no record of requests reaching the application tier.' }, resources: [{ uid: 'arn:aws:elasticloadbalancing:ap-south-1:112233445566:loadbalancer/app/prod-public-alb', name: 'prod-public-alb', type: 'AwsElbv2LoadBalancer', region: 'ap-south-1' }], remediation: { desc: 'Enable access logs and deliver them to a dedicated S3 bucket with lifecycle rules.', references: ['https://docs.aws.amazon.com/elasticloadbalancing/latest/application/load-balancer-access-logs.html'] }, unmapped: { compliance: { SOC2: ['CC7.2'], 'ISO-27001': ['A.8.15'], NIST: ['AU-2'] } } },
  { status_code: 'FAIL', severity: 'medium',   metadata: { event_code: 'vpc_flow_logs_disabled' },        message: 'Flow logs are not enabled on 3 VPCs.',                         finding_info: { title: 'VPC flow logs should be enabled', desc: 'Network traffic cannot be reconstructed during an incident without flow logs.' }, resources: [{ uid: 'vpc-0abc1234', name: 'prod-vpc', type: 'AwsEc2Vpc', region: 'ap-south-1' }], remediation: { desc: 'Enable flow logs on every VPC and ship them to CloudWatch Logs or S3.', references: ['https://docs.aws.amazon.com/vpc/latest/userguide/flow-logs.html'] }, unmapped: { compliance: { CIS: ['3.9'], SOC2: ['CC7.2'], 'PCI-DSS': ['10.2'], NIST: ['AU-12'] } } },
  { status_code: 'FAIL', severity: 'low',      metadata: { event_code: 's3_bucket_versioning_disabled' }, message: 'Versioning is disabled on 11 buckets.',                        finding_info: { title: 'S3 buckets should have versioning enabled', desc: 'Without versioning, an accidental or malicious overwrite is unrecoverable.' }, resources: [{ uid: 'arn:aws:s3:::xammer-logs-archive', name: 'xammer-logs-archive', type: 'AwsS3Bucket', region: 'us-east-1' }], remediation: { desc: 'Enable versioning and pair it with an object lifecycle policy.', references: ['https://docs.aws.amazon.com/AmazonS3/latest/userguide/Versioning.html'] }, unmapped: { compliance: { SOC2: ['A1.2'], 'ISO-27001': ['A.8.13'] } } },
  { status_code: 'PASS', severity: 'high',     metadata: { event_code: 'cloudtrail_multi_region_enabled' }, message: 'Multi-region trail is enabled.',                             finding_info: { title: 'CloudTrail should be enabled in all regions', desc: 'A multi-region trail is configured and delivering to S3.' }, resources: [{ uid: 'arn:aws:cloudtrail:ap-south-1:112233445566:trail/xammer-org-trail', name: 'xammer-org-trail', type: 'AwsCloudTrailTrail', region: 'ap-south-1' }], remediation: { desc: 'No action required.', references: [] }, unmapped: { compliance: { CIS: ['3.1'], SOC2: ['CC7.2'], 'PCI-DSS': ['10.1'], NIST: ['AU-2'] } } },
  { status_code: 'PASS', severity: 'high',     metadata: { event_code: 'iam_password_policy_strong' },    message: 'Password policy meets the baseline.',                          finding_info: { title: 'IAM password policy should meet complexity requirements', desc: 'Minimum length 14, reuse prevention and expiry are configured.' }, resources: [{ uid: 'arn:aws:iam::112233445566:account-password-policy', name: 'account-password-policy', type: 'AwsIamAccount', region: 'global' }], remediation: { desc: 'No action required.', references: [] }, unmapped: { compliance: { CIS: ['1.8'], SOC2: ['CC6.1'], 'PCI-DSS': ['8.3.6'] } } },
  { status_code: 'PASS', severity: 'medium',   metadata: { event_code: 's3_bucket_default_encryption' },  message: 'Default encryption is on for 46 of 48 buckets.',               finding_info: { title: 'S3 buckets should have default encryption enabled', desc: 'Server-side encryption is applied to newly written objects.' }, resources: [{ uid: 'arn:aws:s3:::xammer-prod-assets', name: 'xammer-prod-assets', type: 'AwsS3Bucket', region: 'ap-south-1' }], remediation: { desc: 'No action required.', references: [] }, unmapped: { compliance: { CIS: ['2.1.1'], SOC2: ['CC6.7'], HIPAA: ['164.312(a)(2)(iv)'] } } },
  { status_code: 'PASS', severity: 'medium',   metadata: { event_code: 'rds_backup_retention_configured' }, message: 'All RDS instances retain backups for 7+ days.',               finding_info: { title: 'RDS instances should have automated backups enabled', desc: 'Automated backups with an adequate retention window are configured.' }, resources: [{ uid: 'arn:aws:rds:ap-south-1:112233445566:db:prod-orders-db', name: 'prod-orders-db', type: 'AwsRdsDbInstance', region: 'ap-south-1' }], remediation: { desc: 'No action required.', references: [] }, unmapped: { compliance: { SOC2: ['A1.2'], 'ISO-27001': ['A.8.13'], NIST: ['CP-9'] } } },
  { status_code: 'PASS', severity: 'low',      metadata: { event_code: 'ec2_imdsv2_enforced' },           message: 'IMDSv2 is required on all instances.',                         finding_info: { title: 'EC2 instances should require IMDSv2', desc: 'Instance metadata service v2 is enforced, blocking SSRF-based credential theft.' }, resources: [{ uid: 'i-0abcdef1234567890', name: 'prod-api-01', type: 'AwsEc2Instance', region: 'ap-south-1' }], remediation: { desc: 'No action required.', references: [] }, unmapped: { compliance: { CIS: ['5.6'], SOC2: ['CC6.6'], NIST: ['SC-7'] } } },
];

// ─── GCP/Azure Prowler Compliance (/api/xamops/gcp/security/prowler/*) ────────
// The ComplianceOps page calls prowler/status and prowler/findings (not /security/findings).
// findings shape: { status_code, severity, finding_info: {title, desc}, resources: [{uid, region}], unmapped: { compliance: { 'CIS': ['1.2'], 'SOC2': ['CC6.1'] } } }
export const demoGcpProwlerStatus = { status: 'COMPLETED', findingsCount: 24 };
export const demoGcpProwlerFindings = [
  { status_code: 'FAIL', severity: 'critical', finding_info: { title: 'GCE instances should not use default service account', desc: 'Default service account with editor role attached to 3 GCE instances grants excessive permissions.' }, resources: [{ uid: 'gce-prod-analytics-01', region: 'us-central1' }], unmapped: { compliance: { CIS: ['4.1', '4.2'], SOC2: ['CC6.1', 'CC6.3'], 'PCI-DSS': ['7.1.2'] } } },
  { status_code: 'FAIL', severity: 'high',     finding_info: { title: 'Cloud Storage buckets should not be publicly accessible', desc: 'Bucket xammer-gcp-exports has allUsers read permission — data exposure risk.' },                    resources: [{ uid: 'xammer-gcp-exports', region: 'us-central1' }],   unmapped: { compliance: { CIS: ['5.1'], SOC2: ['CC6.1', 'CC7.2'], 'PCI-DSS': ['1.3.2'], HIPAA: ['164.312(a)(1)'] } } },
  { status_code: 'FAIL', severity: 'high',     finding_info: { title: 'Cloud SQL instances should have SSL enforcement enabled', desc: 'CloudSQL instance cloudsql-prod-postgres does not enforce SSL connections.' },                        resources: [{ uid: 'cloudsql-prod-postgres', region: 'us-central1' }], unmapped: { compliance: { CIS: ['6.2'], SOC2: ['CC6.7'], 'PCI-DSS': ['4.1'], NIST: ['AC-17', 'SC-8'] } } },
  { status_code: 'FAIL', severity: 'medium',   finding_info: { title: 'GKE clusters should have binary authorization enabled', desc: 'Binary Authorization not enforced on gke-prod-cluster-01 — arbitrary container images can run.' },    resources: [{ uid: 'gke-prod-cluster-01', region: 'us-central1' }],    unmapped: { compliance: { CIS: ['7.3'], SOC2: ['CC6.6'], 'ISO-27001': ['A.14.2.7'] } } },
  { status_code: 'FAIL', severity: 'medium',   finding_info: { title: 'Cloud KMS keys should have rotation enabled', desc: '4 KMS keys have not been rotated in over 90 days — exceeds key rotation policy.' },                             resources: [{ uid: 'projects/xammer/locations/global/keyRings/prod', region: 'global' }], unmapped: { compliance: { CIS: ['1.8'], SOC2: ['CC6.7'], 'PCI-DSS': ['3.6.4'], NIST: ['SC-12'] } } },
  { status_code: 'FAIL', severity: 'medium',   finding_info: { title: 'GCP project audit logging should be enabled for all services', desc: 'Data access audit logs are not enabled for BigQuery, Compute Engine, and Cloud Storage.' },  resources: [{ uid: 'project/xammer-analytics-prod', region: 'global' }], unmapped: { compliance: { CIS: ['2.1'], SOC2: ['CC7.2', 'CC7.3'], HIPAA: ['164.312(b)'], NIST: ['AU-2'] } } },
  { status_code: 'FAIL', severity: 'low',      finding_info: { title: 'VPC networks should restrict firewall rules with 0.0.0.0/0', desc: '2 firewall rules allow unrestricted SSH ingress from any source IP.' },                         resources: [{ uid: 'vpc-prod-network', region: 'global' }],              unmapped: { compliance: { CIS: ['3.6', '3.7'], SOC2: ['CC6.6'], 'PCI-DSS': ['1.2.1'] } } },
  { status_code: 'PASS', severity: 'medium',   finding_info: { title: 'GKE nodes should have shielded nodes enabled', desc: 'Shielded nodes are enabled on all node pools.' },                                                               resources: [{ uid: 'gke-prod-cluster-01', region: 'us-central1' }],    unmapped: { compliance: { CIS: ['7.5'], SOC2: ['CC6.6'] } } },
];

export const demoAzureProwlerStatus = { status: 'COMPLETED', findingsCount: 18 };
export const demoAzureProwlerFindings = [
  { status_code: 'FAIL', severity: 'critical', finding_info: { title: 'Azure subscriptions should have MFA enabled for all users', desc: 'Multi-factor authentication is not enforced for 3 users with privileged roles.' },       resources: [{ uid: 'subscription/demo-azure-001', region: 'eastus' }],   unmapped: { compliance: { CIS: ['1.1.2'], SOC2: ['CC6.1'], 'PCI-DSS': ['8.3'] } } },
  { status_code: 'FAIL', severity: 'high',     finding_info: { title: 'Storage accounts should restrict public blob access', desc: 'Azure Blob Storage account xammer-prod-storage has public access enabled.' },                 resources: [{ uid: 'xammer-prod-storage', region: 'eastus' }],            unmapped: { compliance: { CIS: ['3.5'], SOC2: ['CC6.1', 'CC7.2'], 'PCI-DSS': ['1.3.2'] } } },
  { status_code: 'FAIL', severity: 'high',     finding_info: { title: 'Azure SQL servers should have auditing enabled', desc: 'SQL Server xammer-prod-sql does not have server-level auditing configured.' },                     resources: [{ uid: 'xammer-prod-sql', region: 'eastus' }],                unmapped: { compliance: { CIS: ['4.1'], SOC2: ['CC7.2'], HIPAA: ['164.312(b)'], NIST: ['AU-2'] } } },
  { status_code: 'FAIL', severity: 'medium',   finding_info: { title: 'Azure VM disks should be encrypted with customer-managed keys', desc: '5 VM disks using platform-managed keys instead of customer-managed keys.' },       resources: [{ uid: 'azure-prod-app-01', region: 'eastus' }],              unmapped: { compliance: { CIS: ['7.2'], SOC2: ['CC6.7'], 'PCI-DSS': ['3.4'] } } },
  { status_code: 'FAIL', severity: 'medium',   finding_info: { title: 'Network Security Groups should not allow unrestricted inbound SSH', desc: 'NSG rule allows inbound SSH (port 22) from any source (0.0.0.0/0).' },        resources: [{ uid: 'nsg-prod-eastus', region: 'eastus' }],                unmapped: { compliance: { CIS: ['6.2'], SOC2: ['CC6.6'], 'PCI-DSS': ['1.2.1'] } } },
  { status_code: 'FAIL', severity: 'low',      finding_info: { title: 'Azure Key Vault should have purge protection enabled', desc: 'Key Vault xammer-prod-kv does not have purge protection — keys can be permanently deleted.' }, resources: [{ uid: 'xammer-prod-kv', region: 'eastus' }],                unmapped: { compliance: { CIS: ['8.1'], SOC2: ['A1.2'], NIST: ['SC-12'] } } },
];

// ─── Flex Compute / CloudiDR (/api/flexcompute/*) ─────────────────────────────
// linked-accounts must expose accountId values matching the demo sidebar AWS
// accounts (demo-aws-001 / demo-aws-002) so FlexComputePage's account filter
// keeps the capacities. Capacity `accountName` must match the linked account
// name for the page-level filtering + KPI aggregation to include them.
export const demoFlexComputeLinkedAccounts = [
  {
    accountId: 'demo-aws-001',
    accountName: 'Xammer Production',
    provider: 'AWS',
    status: 'ACTIVE',
    linkedAt: new Date(Date.now() - 90 * 86400_000).toISOString(),
    accountRegions: ['us-east-1', 'us-west-2', 'eu-west-1'],
  },
  {
    accountId: 'demo-aws-002',
    accountName: 'Xammer Staging',
    provider: 'AWS',
    status: 'ACTIVE',
    linkedAt: new Date(Date.now() - 60 * 86400_000).toISOString(),
    accountRegions: ['us-east-1', 'ap-south-1'],
  },
];

const nowMs = Date.now();
const iso = (offsetDays: number) => new Date(nowMs + offsetDays * 86400_000).toISOString();

export const demoFlexComputeCapacities: FlexComputeCapacity[] = [
  {
    id: 'cidr-demo-0001a2b3c4d5e6f7',
    name: 'prod-batch-render-fleet',
    accountName: 'Xammer Production',
    policyStatus: 'ACTIVE',
    instanceState: 'Running',
    policyOperatingState: 'ACTIVE',
    instanceType: 'c5.4xlarge',
    quantities: 4,
    regionZoneId: 'us-east-1/us-east-1a',
    estimatedSavings: 1284.60,
    totalSavings: 1284.60,
    totalCost: 3853.80,
    totalUsageHours: 720,
    remainingHours: 168,
    consumptionPercent: 81,
    startDate: iso(-25),
    endDate: iso(7),
    autoRenewal: true,
    vcpu: 16,
    memory: 32,
    platform: 'Linux/UNIX',
    tenancy: 'Shared',
    region: 'us-east-1',
    zoneId: 'us-east-1a',
    ourPrice: 3853.80,
    awsPrice: 5138.40,
    savingsPercent: 25,
    vpc: 'vpc-0a1b2c3d',
    securityGroups: 'sg-0render01',
    amiImage: 'ami-0c94855ba95c71c99',
    sshPairKey: 'prod-render-key',
    ebsVolumeSize: 100,
    frequency: 'one-month',
    createdDate: iso(-25),
    activityLog: [
      { createdDate: iso(-25), message: 'Capacity purchased and provisioned' },
      { createdDate: iso(-25), message: 'Instances launched successfully' },
    ],
  },
  {
    id: 'cidr-demo-0002b3c4d5e6f708',
    name: 'ml-training-gpu-run',
    accountName: 'Xammer Production',
    policyStatus: 'ACTIVE',
    instanceState: 'Running',
    policyOperatingState: 'ACTIVE',
    instanceType: 'g5.24xlarge',
    quantities: 2,
    regionZoneId: 'us-west-2/us-west-2b',
    estimatedSavings: 4820.00,
    totalSavings: 4820.00,
    totalCost: 14460.00,
    totalUsageHours: 336,
    remainingHours: 96,
    consumptionPercent: 71,
    startDate: iso(-14),
    endDate: iso(4),
    autoRenewal: false,
    vcpu: 96,
    memory: 384,
    platform: 'Linux/UNIX',
    tenancy: 'Shared',
    region: 'us-west-2',
    zoneId: 'us-west-2b',
    ourPrice: 14460.00,
    awsPrice: 19280.00,
    savingsPercent: 25,
    vpc: 'vpc-0d4e5f6a',
    securityGroups: 'sg-0mltrain02',
    amiImage: 'ami-0e2c8caa62fdb1c6f',
    sshPairKey: 'ml-training-key',
    ebsVolumeSize: 500,
    frequency: 'one-week',
    createdDate: iso(-14),
    activityLog: [
      { createdDate: iso(-14), message: 'Capacity purchased and provisioned' },
    ],
  },
  {
    id: 'cidr-demo-0003c4d5e6f70819',
    name: 'staging-loadtest-cluster',
    accountName: 'Xammer Staging',
    policyStatus: 'COMPLETED',
    instanceState: 'Stopped',
    policyOperatingState: 'COMPLETED',
    instanceType: 'm6i.2xlarge',
    quantities: 6,
    regionZoneId: 'us-east-1/us-east-1c',
    estimatedSavings: 946.20,
    totalSavings: 946.20,
    totalCost: 2838.60,
    totalUsageHours: 480,
    remainingHours: 0,
    consumptionPercent: 100,
    startDate: iso(-40),
    endDate: iso(-8),
    autoRenewal: false,
    vcpu: 8,
    memory: 32,
    platform: 'Linux/UNIX',
    tenancy: 'Shared',
    region: 'us-east-1',
    zoneId: 'us-east-1c',
    ourPrice: 2838.60,
    awsPrice: 3784.80,
    savingsPercent: 25,
    vpc: 'vpc-0f7a8b9c',
    securityGroups: 'sg-0loadtest3',
    amiImage: 'ami-0c94855ba95c71c99',
    sshPairKey: 'staging-key',
    ebsVolumeSize: 50,
    frequency: 'one-month',
    createdDate: iso(-40),
    activityLog: [
      { createdDate: iso(-40), message: 'Capacity purchased and provisioned' },
      { createdDate: iso(-8),  message: 'Capacity completed and released' },
    ],
  },
  {
    id: 'cidr-demo-0004d5e6f7081920',
    name: 'prod-api-burst-capacity',
    accountName: 'Xammer Production',
    policyStatus: 'READY_FOR_PURCHASE',
    instanceState: 'Pending',
    policyOperatingState: 'READY_FOR_PURCHASE',
    instanceType: 'c5.2xlarge',
    quantities: 3,
    regionZoneId: 'eu-west-1/eu-west-1a',
    estimatedSavings: 612.90,
    totalSavings: 0,
    totalCost: 1838.70,
    totalUsageHours: 0,
    remainingHours: 360,
    consumptionPercent: 0,
    startDate: iso(2),
    endDate: iso(17),
    autoRenewal: false,
    vcpu: 8,
    memory: 16,
    platform: 'Linux/UNIX',
    tenancy: 'Shared',
    region: 'eu-west-1',
    zoneId: 'eu-west-1a',
    ourPrice: 1838.70,
    awsPrice: 2451.60,
    savingsPercent: 25,
    frequency: 'one-month',
    createdDate: iso(-1),
    activityLog: [
      { createdDate: iso(-1), message: 'Capacity reserved — awaiting purchase confirmation' },
    ],
  },
  {
    id: 'cidr-demo-0005e6f708192031',
    name: 'staging-nightly-etl',
    accountName: 'Xammer Staging',
    policyStatus: 'EXPIRED',
    instanceState: 'Terminated',
    policyOperatingState: 'EXPIRED_NOT_PURCHASED',
    instanceType: 'm6i.large',
    quantities: 2,
    regionZoneId: 'ap-south-1/ap-south-1a',
    estimatedSavings: 214.80,
    totalSavings: 0,
    totalCost: 644.40,
    totalUsageHours: 0,
    remainingHours: 0,
    consumptionPercent: 0,
    startDate: iso(-30),
    endDate: iso(-2),
    autoRenewal: false,
    vcpu: 2,
    memory: 8,
    platform: 'Linux/UNIX',
    tenancy: 'Shared',
    region: 'ap-south-1',
    zoneId: 'ap-south-1a',
    ourPrice: 644.40,
    awsPrice: 859.20,
    savingsPercent: 25,
    frequency: 'one-week',
    createdDate: iso(-30),
    activityLog: [
      { createdDate: iso(-30), message: 'Capacity reserved' },
      { createdDate: iso(-2),  message: 'Reservation expired without purchase' },
    ],
  },
];

/**
 * Builds the paginated CloudiDR capacity response the frontend hook expects
 * ({ data, totalElements, totalPageNumbers }). Optionally filters by status
 * so the dashboard status pills behave like production.
 */
export function buildDemoFlexComputeCapacityResponse(
  statuses?: string[],
  page = 1,
  pageSize = 10,
) {
  let items = demoFlexComputeCapacities;
  if (statuses && statuses.length > 0) {
    const wanted = new Set(statuses.map((s) => s.toUpperCase()));
    items = items.filter((c) => wanted.has((c.policyStatus || '').toUpperCase()));
  }
  const totalElements = items.length;
  const totalPageNumbers = Math.max(1, Math.ceil(totalElements / pageSize));
  const start = (page - 1) * pageSize;
  const data = items.slice(start, start + pageSize);
  return { data, totalElements, totalPageNumbers, total: totalElements };
}

// ─── CUR Insights — Cost page sections that read the Cost and Usage Report ────
// These sections (Charges by service, the per-service resource panel that opens from it,
// and Data transfer & network costs) call /api/xamops/cur-insights/* and have no Cost
// Explorer fallback, so in a real account without a CUR they hide themselves. The demo has
// no CUR either, so these fixtures stand in for one.
//
// Reconciled to demoCostBreakdown (which sums to 18,420.75 = demoGranularKPI.mtdSpend):
//   EC2 7,840 · RDS 3,680.50 · S3 1,920.25 · Lambda 1,240 · CloudFront 840 ·
//   ElastiCache 620 · EKS 580 · CloudWatch 380 · Route 53 180 · Data Transfer 1,140.
// "Charges by service" reproduces those service totals in AWS-invoice form, so its
// grand total matches the Cost Breakdown widget directly beneath it on the page.

// ─── /api/xamops/cur-insights/charges-by-service/{accountId} ──────────────────
// ServiceCharge[]: { service, region, description, usageType, unit, quantity, cost }
// Region codes are mapped to display names via AWS_REGIONS; "Global" for region-less
// charges. Multiple usageType rows per service so the drill-down has something to open.
export const demoChargesByService = [
  // EC2 — 7,840.00
  { service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', description: '$0.1152 per On Demand Linux m5.xlarge Instance Hour', usageType: 'APS3-BoxUsage:m5.xlarge', unit: 'Hrs', quantity: 42240, cost: 4866.05 },
  { service: 'Amazon Elastic Compute Cloud', region: 'us-east-1', description: '$0.0928 per On Demand Linux t3.large Instance Hour', usageType: 'BoxUsage:t3.large', unit: 'Hrs', quantity: 21600, cost: 2004.48 },
  { service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', description: '$0.10 per GB-month of provisioned gp3 storage', usageType: 'APS3-EBS:VolumeUsage.gp3', unit: 'GB-Mo', quantity: 9695, cost: 969.47 },
  // RDS — 3,680.50
  { service: 'Amazon Relational Database Service', region: 'ap-south-1', description: '$0.29 per RDS db.r5.large Multi-AZ instance hour', usageType: 'APS3-Multi-AZUsage:db.r5.large', unit: 'Hrs', quantity: 8760, cost: 2540.40 },
  { service: 'Amazon Relational Database Service', region: 'ap-south-1', description: '$0.138 per GB-month of provisioned gp2 storage', usageType: 'APS3-RDS:GP2-Storage', unit: 'GB-Mo', quantity: 8261, cost: 1140.10 },
  // S3 — 1,920.25
  { service: 'Amazon Simple Storage Service', region: 'ap-south-1', description: '$0.025 per GB - first 50 TB / month of storage used', usageType: 'APS3-TimedStorage-ByteHrs', unit: 'GB-Mo', quantity: 47210, cost: 1180.25 },
  { service: 'Amazon Simple Storage Service', region: 'ap-south-1', description: '$0.005 per 1,000 PUT, COPY, POST or LIST requests', usageType: 'APS3-Requests-Tier1', unit: 'Requests', quantity: 108000000, cost: 540.00 },
  { service: 'Amazon Simple Storage Service', region: 'ap-south-1', description: '$0.0004 per 1,000 GET and all other requests', usageType: 'APS3-Requests-Tier2', unit: 'Requests', quantity: 500000000, cost: 200.00 },
  // Lambda — 1,240.00
  { service: 'AWS Lambda', region: 'ap-south-1', description: '$0.0000166667 per GB-second', usageType: 'APS3-Lambda-GB-Second', unit: 'seconds', quantity: 66000000, cost: 1100.00 },
  { service: 'AWS Lambda', region: 'ap-south-1', description: '$0.20 per 1M requests', usageType: 'APS3-Lambda-Request', unit: 'Requests', quantity: 700000000, cost: 140.00 },
  // CloudFront — 840.00
  { service: 'Amazon CloudFront', region: 'Global', description: '$0.085 per GB - data transfer out to internet', usageType: 'DataTransfer-Out-Bytes', unit: 'GB', quantity: 8470.6, cost: 720.00 },
  { service: 'Amazon CloudFront', region: 'Global', description: '$0.0075 per 10,000 HTTPS requests', usageType: 'Requests-Tier1-HTTPS', unit: 'Requests', quantity: 160000000, cost: 120.00 },
  // ElastiCache — 620.00
  { service: 'Amazon ElastiCache', region: 'ap-south-1', description: '$0.068 per cache.r6g.large node-hour', usageType: 'APS3-NodeUsage:cache.r6g.large', unit: 'Hrs', quantity: 8760, cost: 620.00 },
  // EKS — 580.00
  { service: 'Amazon Elastic Container Service for Kubernetes', region: 'ap-south-1', description: '$0.10 per EKS cluster hour', usageType: 'APS3-AmazonEKS-Hours:perCluster', unit: 'Hrs', quantity: 5800, cost: 580.00 },
  // CloudWatch — 380.00
  { service: 'AmazonCloudWatch', region: 'ap-south-1', description: '$0.30 per metric-month for the first 10,000 metrics', usageType: 'APS3-CW:MetricMonthUsage', unit: 'Metrics', quantity: 1000, cost: 300.00 },
  { service: 'AmazonCloudWatch', region: 'ap-south-1', description: '$0.50 per GB ingested for logs', usageType: 'APS3-CW:DataProcessing-Bytes', unit: 'GB', quantity: 160, cost: 80.00 },
  // Route 53 — 180.00
  { service: 'Amazon Route 53', region: 'Global', description: '$0.50 per hosted zone / month for the first 25 hosted zones', usageType: 'DNS-HostedZone', unit: 'HostedZone', quantity: 40, cost: 20.00 },
  { service: 'Amazon Route 53', region: 'Global', description: '$0.40 per million standard DNS queries', usageType: 'DNS-Queries', unit: 'Queries', quantity: 400000000, cost: 160.00 },
  // Data transfer — 1,140.00 (matches demoDataTransferCosts total below)
  { service: 'Amazon Virtual Private Cloud', region: 'ap-south-1', description: '$0.045 per NAT Gateway Hour', usageType: 'APS3-NatGateway-Hours', unit: 'Hrs', quantity: 6489, cost: 292.00 },
  { service: 'Amazon Virtual Private Cloud', region: 'ap-south-1', description: '$0.045 per GB data processed by NAT Gateways', usageType: 'APS3-NatGateway-Bytes', unit: 'GB', quantity: 8400, cost: 378.00 },
  { service: 'AWS Data Transfer', region: 'ap-south-1', description: '$0.01 per GB - regional data transfer between AZs', usageType: 'APS3-DataTransfer-Regional-Bytes', unit: 'GB', quantity: 24500, cost: 245.00 },
  { service: 'AWS Data Transfer', region: 'ap-south-1', description: '$0.1093 per GB - data transfer out to internet', usageType: 'APS3-DataTransfer-Out-Bytes', unit: 'GB', quantity: 1875, cost: 205.00 },
  { service: 'AWS Data Transfer', region: 'us-east-1', description: '$0.02 per GB - inter-region data transfer out', usageType: 'APS3-USE1-AWS-Out-Bytes', unit: 'GB', quantity: 1000, cost: 20.00 },
  // Support & tax — account-level, region-less. Small negative credit included so the
  // section demonstrates how credits render.
  { service: 'AWS Support (Business)', region: 'Global', description: '3% of monthly AWS usage (Business support tier)', usageType: 'Dollar-AWSSupportBusiness', unit: '', quantity: 1, cost: 0 },
  { service: 'Refund', region: 'Global', description: 'Service credit applied', usageType: 'Credit', unit: '', quantity: 1, cost: 0 },
];

// ─── /api/xamops/cur-insights/top-resources/{accountId} ───────────────────────
// { resources: ResourceCost[], totalCost, groupCount }
// ResourceCost: { resourceId, name, service, region, instanceType, cost }
// resourceId "" = account-level charge (rendered in its own block). groupCount is set
// above resources.length so the "showing the N costliest of M" footnote appears.
export const demoTopResources = {
  resources: [
    // EC2 instances
    { resourceId: 'i-0abc1001a2b3c4d5e', name: 'prod-web-01', service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', instanceType: 'm5.xlarge', cost: 1621.35 },
    { resourceId: 'i-0abc1002a2b3c4d5e', name: 'prod-api-01', service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', instanceType: 'm5.xlarge', cost: 1621.35 },
    { resourceId: 'i-0abc1003a2b3c4d5e', name: 'prod-worker-01', service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', instanceType: 'm5.xlarge', cost: 1623.35 },
    { resourceId: 'i-0abc1004a2b3c4d5e', name: 'staging-web-01', service: 'Amazon Elastic Compute Cloud', region: 'us-east-1', instanceType: 't3.large', cost: 1002.24 },
    { resourceId: 'i-0abc1005a2b3c4d5e', name: 'staging-api-01', service: 'Amazon Elastic Compute Cloud', region: 'us-east-1', instanceType: 't3.large', cost: 1002.24 },
    { resourceId: 'vol-0aa1122334455667', name: 'prod-web-01-data', service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', instanceType: '', cost: 484.74 },
    { resourceId: 'vol-0bb1122334455667', name: 'prod-api-01-data', service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', instanceType: '', cost: 484.73 },
    // RDS
    { resourceId: 'arn:aws:rds:ap-south-1:605134400000:db:xammer-prod', name: 'xammer-prod', service: 'Amazon Relational Database Service', region: 'ap-south-1', instanceType: 'db.r5.large', cost: 2540.40 },
    { resourceId: 'arn:aws:rds:ap-south-1:605134400000:db:xammer-analytics', name: '', service: 'Amazon Relational Database Service', region: 'ap-south-1', instanceType: 'db.r5.large', cost: 1140.10 },
    // S3
    { resourceId: 'arn:aws:s3:::xammer-prod-assets', name: 'xammer-prod-assets', service: 'Amazon Simple Storage Service', region: 'ap-south-1', instanceType: '', cost: 1180.25 },
    { resourceId: 'arn:aws:s3:::xammer-prod-logs', name: 'xammer-prod-logs', service: 'Amazon Simple Storage Service', region: 'ap-south-1', instanceType: '', cost: 540.00 },
    { resourceId: 'arn:aws:s3:::xammer-backups', name: 'xammer-backups', service: 'Amazon Simple Storage Service', region: 'ap-south-1', instanceType: '', cost: 200.00 },
    // Lambda
    { resourceId: 'arn:aws:lambda:ap-south-1:605134400000:function:image-processor', name: 'image-processor', service: 'AWS Lambda', region: 'ap-south-1', instanceType: '', cost: 720.00 },
    { resourceId: 'arn:aws:lambda:ap-south-1:605134400000:function:event-router', name: 'event-router', service: 'AWS Lambda', region: 'ap-south-1', instanceType: '', cost: 520.00 },
    // CloudFront
    { resourceId: 'arn:aws:cloudfront::605134400000:distribution/E1XAMMERPROD', name: 'cdn.xammer.in', service: 'Amazon CloudFront', region: 'Global', instanceType: '', cost: 840.00 },
    // ElastiCache
    { resourceId: 'arn:aws:elasticache:ap-south-1:605134400000:cluster:prod-redis', name: 'prod-redis', service: 'Amazon ElastiCache', region: 'ap-south-1', instanceType: 'cache.r6g.large', cost: 620.00 },
    // EKS
    { resourceId: 'arn:aws:eks:ap-south-1:605134400000:cluster/xammer-prod', name: 'xammer-prod', service: 'Amazon Elastic Container Service for Kubernetes', region: 'ap-south-1', instanceType: '', cost: 580.00 },
    // Account-level charges (resourceId "") — tax, support
    { resourceId: '', name: '', service: 'AmazonCloudWatch', region: 'ap-south-1', instanceType: '', cost: 380.00 },
    { resourceId: '', name: '', service: 'Amazon Route 53', region: 'Global', instanceType: '', cost: 180.00 },
    { resourceId: '', name: '', service: 'AWS Support (Business)', region: 'Global', instanceType: '', cost: 0 },
    // VPC and Data Transfer appeared in demoChargesByService with no resource rows at all, so the
    // rows summed to 17,280.75 against the 18,420.75 declared below — and the per-service panel,
    // which derives from these rows, would have told a viewer the report cannot break down a
    // service showing $670 in the row they just clicked.
    //
    // One NAT row, not two: both NAT usage types in demoChargesByService carry the same gateway id
    // in a real report, and the panel groups by resource — so this also demonstrates that grouping.
    { resourceId: 'nat-0aa11bb22cc33dd44', name: 'prod-nat-a', service: 'Amazon Virtual Private Cloud', region: 'ap-south-1', instanceType: '', cost: 670.00 },
    // Resource-less on purpose: regional and inter-region transfer bills to the account, not to a
    // resource. Exercises the "Charges with no resource" block on the scoped path, in two regions,
    // and matches demoChargesByService per region to the cent (245 + 205 = 450; 20).
    { resourceId: '', name: '', service: 'AWS Data Transfer', region: 'ap-south-1', instanceType: '', cost: 450.00 },
    { resourceId: '', name: '', service: 'AWS Data Transfer', region: 'us-east-1', instanceType: '', cost: 20.00 },
    // Zero-total, so test coverage of "every service in the invoice resolves to a panel" holds
    // without a special case for the two services whose totals are 0.
    { resourceId: '', name: '', service: 'Refund', region: 'Global', instanceType: '', cost: 0 },
  ],
  totalCost: 18420.75,
  // Above resources.length so the account-wide "showing the N costliest of M" footnote appears.
  // Only reachable in demo through the GCP and Azure pages now: the AWS card takes the scoped
  // per-service path, whose truncation note is driven by demoServiceResources instead.
  groupCount: 214,
};

// ─── /api/xamops/cur-insights/charge-types/{accountId} ────────────────────────
// ChargeTypeAmount[]: { chargeType, cost }
//
// Sums to exactly 18,420.75, so the reconciliation ledger under the invoice tree shows its
// "matches the total above" branch rather than the sub-cent-groups explanation. Two negative rows
// so the credits-and-adjustments group is populated and the sign grouping is exercised;
// DiscountedUsage and SavingsPlanCoveredUsage so the two labels most readers have never seen
// spelled out are the ones on screen.
export const demoChargeTypes = [
  { chargeType: 'Usage', cost: 15980.75 },
  { chargeType: 'DiscountedUsage', cost: 1240.00 },
  { chargeType: 'SavingsPlanCoveredUsage', cost: 980.00 },
  { chargeType: 'Tax', cost: 620.00 },
  { chargeType: 'Credit', cost: -250.00 },
  { chargeType: 'Refund', cost: -150.00 },
];

// ─── /api/xamops/cur-insights/capabilities/{accountId} ────────────────────────
// ReportCapabilities: { amortizedAvailable, amortizedMissingColumns, unitAvailable,
//                       amortizedDetail, unitDetail }
//
// The amortized basis is reported unavailable on purpose. demoRouter matches on a URL substring
// and ignores the query string, so ?basis=amortized would be served the unblended fixture —
// identical figures under a different label, which is precisely the dishonesty the real guard
// exists to prevent. Reporting it unavailable with a reason also puts the
// disabled-with-an-explanation state in front of anyone looking at the demo, which is the more
// interesting of the two states to show.
//
// The rejected alternative was a second amortized charges fixture; to be honest it would have to
// total something other than 18,420.75, which would make the card disagree with the Cost Breakdown
// widget directly beneath it and turn correct behaviour into a demo that looks broken.
export const demoReportCapabilities = {
  amortizedAvailable: false,
  amortizedMissingColumns: ['reservation_effective_cost'],
  unitAvailable: true,
  amortizedDetail: 'Demo data is unblended only, so the amortized basis is not available here.',
  unitDetail: '',
};

/**
 * One service's resources — /api/xamops/cur-insights/service-resources/{accountId}?service=…
 *
 * A function rather than a constant, because the endpoint is scoped. Derived from
 * `demoTopResources` rather than hand-written so it cannot drift from it: S3's panel totals
 * 1,920.25, the S3 figure in `demoChargesByService`, automatically.
 */
export const demoServiceResources = (service: string) => {
  const resources = demoTopResources.resources.filter((r) => r.service === service);
  return {
    resources,
    totalCost: resources.reduce((sum, r) => sum + r.cost, 0),
    groupCount: resources.length,
  };
};

// ─── /api/xamops/cur-insights/resource-change/{accountId} ─────────────────────
// ResourceChange: the per-resource drill-down drawer's whole payload — the
// month-over-month split, the per-usage-type lines, and the daily series.
//
// Derived from `demoTopResources` the same way `demoServiceResources` and
// `demoResourceCosts` are, so the figure the drawer reconciles to is exactly the
// row that opened it and nothing can drift from the page's 18,420.75 total. The
// row's `cost` is `currentCost`; everything else is a believable, deterministic
// story built around it.
//
// Why deterministic: the drawer re-opens on the same resource whenever a reader
// clicks back into it, and the test re-requests the same URL to assert stability.
// A `new Date()` or an un-seeded random would make the fixture disagree with
// itself between opens, so every figure here is a pure function of `resourceId`
// (via `seed`) and the passed `period` — never of wall-clock time.

/** Cents, so the price/volume split and the per-line sums reconcile exactly. */
const round2 = (x: number): number => Math.round(x * 100) / 100;

/**
 * A stable value in [0,1) from a string. FNV-1a — deterministic, no deps — so the
 * same resource always tells the same story and different resources differ.
 */
const seed = (s: string): number => {
  let h = 2166136261; // FNV offset basis
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 16777619); // FNV prime
  }
  return ((h >>> 0) % 1000) / 1000; // 0.000 … 0.999
};

/**
 * Per-service usage-type vocabulary for the Breakdown lines, reusing the words
 * already in `demoChargesByService` so a line reads like a real invoice row. Each
 * entry is one `{ usageType, unit, description }`; the first is the dominant line.
 * Any service not listed falls back to a single generic 'Usage' line.
 */
const DEMO_LINE_VOCAB: Record<string, { usageType: string; unit: string; description: string }[]> = {
  'Amazon Elastic Compute Cloud': [
    { usageType: 'APS3-BoxUsage:m5.xlarge', unit: 'Hrs', description: 'On Demand Linux m5.xlarge Instance Hour' },
    { usageType: 'APS3-EBS:VolumeUsage.gp3', unit: 'GB-Mo', description: 'Provisioned gp3 storage' },
  ],
  'Amazon Relational Database Service': [
    { usageType: 'APS3-Multi-AZUsage:db.r5.large', unit: 'Hrs', description: 'RDS db.r5.large Multi-AZ instance hour' },
    { usageType: 'APS3-RDS:GP2-Storage', unit: 'GB-Mo', description: 'Provisioned gp2 storage' },
  ],
  'Amazon Simple Storage Service': [
    { usageType: 'APS3-TimedStorage-ByteHrs', unit: 'GB-Mo', description: 'Standard storage' },
    { usageType: 'APS3-Requests-Tier1', unit: 'Requests', description: 'PUT, COPY, POST or LIST requests' },
  ],
  'AWS Lambda': [
    { usageType: 'APS3-Lambda-GB-Second', unit: 'seconds', description: 'Compute GB-second' },
    { usageType: 'APS3-Lambda-Request', unit: 'Requests', description: 'Invocation request' },
  ],
  'Amazon CloudFront': [
    { usageType: 'DataTransfer-Out-Bytes', unit: 'GB', description: 'Data transfer out to internet' },
    { usageType: 'Requests-Tier1-HTTPS', unit: 'Requests', description: 'HTTPS requests' },
  ],
  'Amazon ElastiCache': [
    { usageType: 'APS3-NodeUsage:cache.r6g.large', unit: 'Hrs', description: 'cache.r6g.large node-hour' },
  ],
  'Amazon Elastic Container Service for Kubernetes': [
    { usageType: 'APS3-AmazonEKS-Hours:perCluster', unit: 'Hrs', description: 'EKS cluster hour' },
  ],
  'Amazon Virtual Private Cloud': [
    { usageType: 'APS3-NatGateway-Hours', unit: 'Hrs', description: 'NAT Gateway Hour' },
    { usageType: 'APS3-NatGateway-Bytes', unit: 'GB', description: 'Data processed by NAT Gateways' },
  ],
};

/** The number of days in a `YYYY-MM` month (deterministic, no `new Date()` for "today"). */
const daysInMonth = (year: number, month1to12: number): number =>
  new Date(year, month1to12, 0).getDate();

/** The demo month used when the drawer passes no `period`. The drawer always passes one. */
const DEMO_CURRENT_MONTH = '2026-08';

/**
 * One resource's month-over-month movement, which usage types moved, and its daily
 * spend — /api/xamops/cur-insights/resource-change/{accountId}?resourceId=…
 *
 * <p>Returns null when nothing can be said about a single resource: a blank
 * `resourceId` (an account-level charge — tax, support, transfer — which is not one
 * resource), or an id that no `demoTopResources` row carries. `makeResponse(null)`
 * then sends the body "null", which fails the fetcher's
 * `isRecordWith(['lines','daily'],['costChange'])` check and reads as "No detail
 * available for this resource" — the same empty state a real account with no CUR shows.
 *
 * <p>When `service`/`region` are supplied (the drawer always supplies them, because the
 * table groups by resource+service+region) the match is filtered to that scope, so the
 * drawer's figure equals the row the reader clicked rather than the resource's total
 * across every scope.
 *
 * <p>The invariant `priceEffect + volumeEffect === costChange` holds exactly at both
 * the resource and the per-line level. `priceEffect` is computed from rounded inputs and
 * `volumeEffect` is taken as the residual `costChange - priceEffect`, so the two always
 * sum to `costChange` to the cent with no floating-point drift. The Change tab renders
 * that split, so the two figures also read as a plausible rate-vs-usage decomposition.
 *
 * <p>`excludedCost` is omitted deliberately: it is optional and AWS-only, and the demo AWS
 * card runs on the unblended basis (amortized reported unavailable), so neither the
 * ExcludedNote nor the BasisNote has a reason to render.
 */
export const demoResourceChange = (
  resourceId: string,
  service?: string,
  region?: string,
  period?: string,
): ResourceChange | null => {
  // Account-level charges carry an empty id and match several rows, so there is no single
  // resource to describe. Treat a blank/whitespace id as "no resource".
  const id = (resourceId ?? '').trim();
  if (!id) return null;

  // Match the row(s) the drawer opened. Filter to the row's scope when given, which mirrors
  // the backend grouping so the panel figure equals the clicked row rather than the id's total.
  let rows = demoTopResources.resources.filter((r) => r.resourceId === id);
  if (service) rows = rows.filter((r) => r.service === service);
  if (region) rows = rows.filter((r) => r.region === region);
  if (rows.length === 0) return null;

  // When several rows share the id (no scope was passed), pick the costliest deterministically.
  // The drawer always passes scope, so this is the defensive branch.
  const row = rows.reduce((a, b) => (b.cost > a.cost ? b : a));

  const r = seed(id);
  const currentCost = round2(row.cost);

  // A believable change fraction in roughly [-0.18, +0.22] — a rise or a fall, both worth
  // showing on the Change tab. `priorCost` is `currentCost` divided back out by it.
  const f = round2(-0.18 + 0.4 * r);
  const priorCost = Math.max(0.01, round2(currentCost / (1 + f)));
  const costChange = round2(currentCost - priorCost);

  // Quantities from a plausible unit rate in a sane band, with the prior rate nudged by a small
  // deterministic factor so that BOTH a rate change and a volume change are present (otherwise
  // priceEffect is 0 and the "rate vs usage" headline is trivial). Keep both quantities > 0 so
  // the drawer's priorRate = priorCost/priorQuantity is non-zero.
  const unitRate = round2(0.5 + 2.5 * r); // 0.50 … 3.00 per unit
  const priorUnitRate = round2(unitRate * (0.9 + 0.2 * seed(id + ':prior'))); // ±10% of current
  const currentQuantity = round2(currentCost / unitRate);
  const priorQuantity = round2(priorCost / priorUnitRate);

  // Standard price-volume decomposition, residual for exactness. priceEffect isolates the part
  // of the change caused by a different unit rate (evaluated at the current quantity);
  // volumeEffect is whatever is left, so the two sum to costChange to the cent by construction.
  const currentRate = currentQuantity > 0 ? currentCost / currentQuantity : 0;
  const priorRate = priorQuantity > 0 ? priorCost / priorQuantity : 0;
  const priceEffect = round2((currentRate - priorRate) * currentQuantity);
  const volumeEffect = round2(costChange - priceEffect);

  // Lines: 1–3 usage-type rows that reconcile to the resource totals. Allocate currentCost,
  // priorCost and costChange across the lines with deterministic weights, round each to cents,
  // and give the LAST line the residual so the sums are exact. Per line the price/volume split
  // uses the same residual method so each line's invariant is exact too. Every retained line is
  // kept well above the drawer's MIN_LINE_CHANGE (0.01), so none is filtered and the Breakdown
  // (count) label matches the array length.
  const vocab = DEMO_LINE_VOCAB[row.service] ?? [
    { usageType: 'Usage', unit: '', description: 'Usage' },
  ];
  const n = Math.min(vocab.length, 1 + Math.floor(r * 3)); // 1 … 3, capped by the vocabulary
  const baseWeights = [0.6, 0.3, 0.1].slice(0, n);
  const weightTotal = baseWeights.reduce((s, w) => s + w, 0);
  const weights = baseWeights.map((w) => w / weightTotal); // renormalised to sum to 1

  const lines: ResourceLineChange[] = [];
  let currentRemainder = currentCost;
  let priorRemainder = priorCost;
  let changeRemainder = costChange;
  for (let i = 0; i < n; i++) {
    const last = i === n - 1;
    const lineCurrent = last ? round2(currentRemainder) : round2(currentCost * weights[i]);
    const linePrior = last ? round2(priorRemainder) : round2(priorCost * weights[i]);
    const lineChange = last ? round2(changeRemainder) : round2(costChange * weights[i]);
    currentRemainder = round2(currentRemainder - lineCurrent);
    priorRemainder = round2(priorRemainder - linePrior);
    changeRemainder = round2(changeRemainder - lineChange);

    // Per-line quantities from a line-specific rate, so the per-line rate decomposition is real
    // and not a scaled copy of the resource-level one.
    const lineRate = round2(0.5 + 2.5 * seed(id + ':' + vocab[i].usageType));
    const linePriorRate = round2(lineRate * (0.9 + 0.2 * seed(id + ':' + vocab[i].usageType + ':prior')));
    const lineCurrentQty = lineRate > 0 ? round2(lineCurrent / lineRate) : 0;
    const linePriorQty = linePriorRate > 0 ? round2(linePrior / linePriorRate) : 0;
    const lineCurRate = lineCurrentQty > 0 ? lineCurrent / lineCurrentQty : 0;
    const linePrRate = linePriorQty > 0 ? linePrior / linePriorQty : 0;
    const linePriceEffect = round2((lineCurRate - linePrRate) * lineCurrentQty);
    const lineVolumeEffect = round2(lineChange - linePriceEffect);

    lines.push({
      description: vocab[i].description,
      usageType: vocab[i].usageType,
      unit: vocab[i].unit,
      priorCost: linePrior,
      currentCost: lineCurrent,
      costChange: lineChange,
      priorQuantity: linePriorQty,
      currentQuantity: lineCurrentQty,
      priceEffect: linePriceEffect,
      volumeEffect: lineVolumeEffect,
    });
  }

  // Daily series for the selected month (or the fixed demo month when none is passed — the
  // drawer always passes one, but this keeps the fixture and its test deterministic). Spread
  // currentCost across the days with a gentle deterministic wobble, round each to cents, and put
  // the rounding residual on the last day so the series sums to currentCost exactly.
  const ym = /^\d{4}-\d{2}$/.test(period ?? '') ? (period as string) : DEMO_CURRENT_MONTH;
  const [yearStr, monthStr] = ym.split('-');
  const year = Number(yearStr);
  const month = Number(monthStr);
  const dayCount = daysInMonth(year, month);
  const daily: DailyCost[] = [];
  const perDay = currentCost / dayCount;
  let dailyRemainder = currentCost;
  for (let d = 1; d <= dayCount; d++) {
    const last = d === dayCount;
    // A ±12% wobble keyed to the day and the id, so the trend line is not flat but is stable.
    const wobble = 1 + 0.12 * Math.sin((d / dayCount) * Math.PI * 2 + r * Math.PI * 2);
    const cost = last ? round2(dailyRemainder) : round2(perDay * wobble);
    dailyRemainder = round2(dailyRemainder - cost);
    daily.push({ date: `${ym}-${String(d).padStart(2, '0')}`, cost });
  }

  return {
    resourceId: id,
    name: row.name,
    service: row.service,
    region: row.region,
    instanceType: row.instanceType,
    priorCost,
    currentCost,
    costChange,
    priorQuantity,
    currentQuantity,
    priceEffect,
    volumeEffect,
    comparisonAvailable: true,
    lines,
    daily,
  };
};

// ─── /api/xamops/cur-insights/resource-identities + /resource-costs ───────────
//
// The two reads behind the cost drawer's Connectivity tab. The first says which resource a
// billing id names and which graph node ids could be it; the second prices a set of them.
//
// This table is the demo's stand-in for `aws_cloud_resource`, which is the only place a
// resource's ARN and its short id sit on one row. Keyed by the CUR id — what
// `demoTopResources` holds — with the short id being the graph node id in `demoCloudMapGraph`.
// Only resources that are in the graph are listed, plus the two rows that are here precisely
// because they are not: the EKS cluster, whose short id collides with the RDS instance's, and the
// SSM facet of the first instance, whose short id collides with the instance's own.
const DEMO_INVENTORY: {
  curId: string; shortId: string; type: string; name: string; region: string;
}[] = [
  { curId: 'i-0abc1001a2b3c4d5e', shortId: 'i-0abc1001a2b3c4d5e', type: 'EC2 Instance', name: 'prod-web-01', region: 'ap-south-1' },
  // The same machine, indexed again under the SSM agent's ARN — which is how production looks:
  // on account 605134457560 every EC2 instance is claimed by its EC2, SSM and STS ARNs, and 73 of
  // 80 instances were blanked by counting those strings. Listed so the demo exercises the
  // AWS-generated carve-out, not just the name collision below.
  { curId: 'arn:aws:ssm:ap-south-1:605134400000:managed-instance/i-0abc1001a2b3c4d5e', shortId: 'i-0abc1001a2b3c4d5e', type: 'SSM Managed Instance', name: 'prod-web-01', region: 'ap-south-1' },
  { curId: 'i-0abc1002a2b3c4d5e', shortId: 'i-0abc1002a2b3c4d5e', type: 'EC2 Instance', name: 'prod-api-01', region: 'ap-south-1' },
  { curId: 'i-0abc1003a2b3c4d5e', shortId: 'i-0abc1003a2b3c4d5e', type: 'EC2 Instance', name: 'prod-worker-01', region: 'ap-south-1' },
  { curId: 'vol-0aa1122334455667', shortId: 'vol-0aa1122334455667', type: 'EBS Volume', name: 'prod-web-01-data', region: 'ap-south-1' },
  { curId: 'nat-0aa11bb22cc33dd44', shortId: 'nat-0aa11bb22cc33dd44', type: 'NAT Gateway', name: 'prod-nat-a', region: 'ap-south-1' },
  { curId: 'arn:aws:rds:ap-south-1:605134400000:db:xammer-prod', shortId: 'xammer-prod', type: 'RDS Instance', name: 'xammer-prod', region: 'ap-south-1' },
  // Same short id as the RDS instance above — `db:xammer-prod` and `cluster/xammer-prod` both
  // tail to `xammer-prod`. Both are live, so neither can be priced under that bare name.
  { curId: 'arn:aws:eks:ap-south-1:605134400000:cluster/xammer-prod', shortId: 'xammer-prod', type: 'EKS Cluster', name: 'xammer-prod', region: 'ap-south-1' },
  { curId: 'arn:aws:s3:::xammer-prod-assets', shortId: 'xammer-prod-assets', type: 'S3 Bucket', name: 'xammer-prod-assets', region: 'ap-south-1' },
  { curId: 'arn:aws:lambda:ap-south-1:605134400000:function:image-processor', shortId: 'image-processor', type: 'Lambda Function', name: 'image-processor', region: 'ap-south-1' },
];

/**
 * Every inventory row claiming an identifier, in either vocabulary.
 *
 * <p>Matched against both forms, like the real repository query, so the answer does not depend on
 * which vocabulary the caller holds. More than one row means the identifier names two live
 * resources, which is the case the real resolver refuses to guess at.
 */
const demoClaimants = (id: string) =>
  DEMO_INVENTORY.filter((row) => row.curId === id || row.shortId === id);

/**
 * The id space AWS mints and never reissues — a short lowercase prefix, a hyphen, eight or more
 * hex digits. Mirrors `ResourceIdResolver.isAwsGeneratedId`, so demo and production disagree about
 * nothing: several claimants on one of these are facets of one machine, while two resources
 * genuinely can both be named `xammer-prod`.
 */
const DEMO_AWS_GENERATED_ID = /^[a-z]{1,12}-[0-9a-f]{8,}$/;

/**
 * The one resource an identifier names, or null when nothing can be said.
 *
 * <p>Null for an id no row claims, and for a customer-chosen name two rows claim. An
 * AWS-generated id resolves through its facets to the first of them, which is what lets an EC2
 * instance price while the bare `xammer-prod` still cannot.
 */
const demoNamedResource = (id: string) => {
  const claimants = demoClaimants(id);
  if (claimants.length === 1) return claimants[0];
  return claimants.length > 1 && DEMO_AWS_GENERATED_ID.test(id) ? claimants[0] : null;
};

/** Comma-separated ids as the endpoints receive them, cleaned the way the backend cleans them. */
const demoIds = (ids: string): string[] =>
  Array.from(new Set(ids.split(',').map((id) => id.trim()).filter(Boolean)));

/**
 * Which resource each id names — /api/xamops/cur-insights/resource-identities/{accountId}
 *
 * <p>An id the table does not know comes back **present**, with `resourceId: null` and itself as
 * the only node-id candidate. That is what the real endpoint does, and it is what keeps "this
 * resource is not in the account topology" reachable in demo rather than unreachable.
 */
export const demoResourceIdentities = (ids: string) => {
  const requested = demoIds(ids);
  const identities = requested.map((id) => {
    // Two live claimants on a name: the id is still locatable — it names a node — but no row can
    // be named as "the" resource without picking one arbitrarily.
    const row = demoNamedResource(id);
    return {
      requestedId: id,
      nodeIdCandidates: row
        ? Array.from(new Set([row.shortId, row.curId]))
        : [id],
      resourceId: row ? row.shortId : null,
      resourceType: row ? row.type : null,
      resourceName: row ? row.name : null,
      region: row ? row.region : null,
    };
  });
  return {
    identities,
    requested: requested.length,
    resolved: identities.filter((entry) => entry.resourceId !== null).length,
  };
};

/**
 * What a set of resources cost — /api/xamops/cur-insights/resource-costs/{accountId}
 *
 * <p>Derived from `demoTopResources` rather than hand-written, so the figures here cannot drift
 * from the 18,420.75 the rest of the Cost page reconciles to.
 *
 * <p>Reproduces the collision honestly rather than papering over it: a request for the RDS
 * instance's own ARN prices, because an ARN is single-claimant by construction, while a request
 * for the bare `xammer-prod` — which is what the graph node sends when the database appears as
 * someone else's peer — comes back in `ambiguous` with no figure, and the row renders "cost not
 * attributable to this resource alone". Ids with no row come back absent, which is the
 * "no cost attributable" case.
 *
 * <p>And reproduces the carve-out with it: `i-0abc1001a2b3c4d5e` is claimed twice as well, by the
 * instance and by its SSM facet, and prices anyway — AWS minted that id, so the two claimants are
 * one machine. The two cases sit side by side on purpose, because they are the pair that cannot be
 * told apart by ARN structure.
 */
export const demoResourceCosts = (ids: string) => {
  const requested = demoIds(ids);
  const ambiguous: string[] = [];
  const costs: { resourceId: string; cost: number }[] = [];

  for (const id of requested) {
    const row = demoNamedResource(id);
    if (!row && demoClaimants(id).length > 1) {
      ambiguous.push(id);
      continue;
    }
    const curId = row ? row.curId : id;
    const cost = demoTopResources.resources
      .filter((resource) => resource.resourceId === curId)
      .reduce((sum, resource) => sum + resource.cost, 0);
    // Charges and credits that cancel within a tenth of a cent are dropped rather than reported
    // as a real zero, exactly as the query's own HAVING does.
    if (Math.abs(cost) > 0.001) costs.push({ resourceId: id, cost });
  }

  costs.sort((a, b) => b.cost - a.cost);
  return {
    costs,
    ambiguous,
    requestedCount: requested.length,
    pricedCount: costs.length,
    totalCost: costs.reduce((sum, entry) => sum + entry.cost, 0),
    groupCount: costs.length,
    basis: 'unblended',
  };
};

// ─── /api/xamops/cur-insights/data-transfer/{accountId} ───────────────────────
// DataTransferBreakdown: { charges, flows, routeDataAvailable, resourceDataAvailable }
//
// charges[]: { category, service, usageType, unit, quantity, cost, region,
//              fromLocation, toLocation, routeDerived }
// flows[]:   { category, resourceId, name, service, region, availabilityZone,
//              fromLocation, toLocation, routeDerived, usageType,
//              gigabytes, hours, cost, categoryCost, categoryFlows }
//
// category MUST be one of the known labels for the icon/blurb to render:
//   'NAT Gateway' | 'VPC endpoint' | 'Transit Gateway' | 'Cross-AZ' | 'Inter-region' |
//   'Internet egress' | 'Internet ingress' | 'Other network'. Only unit 'GB' rows are
// summed into the displayed GB quantity, so hourly rows use 'Hrs'. Total = 1,140.00,
// matching the "Data Transfer" line in demoCostBreakdown.
//
// Shapes worth keeping as they are, because each one exercises a different branch:
//   - the NAT hourly charge has no route, so it lands in "No route recorded"
//   - the NAT and cross-AZ routes are same-to-same, which renders as "within Mumbai"
//   - one inter-region row is routeDerived, so the "inferred" badge renders
//   - flows carry both gigabytes and hours for the gateways, proving the two stay apart
//   - categoryFlows exceeds the listed rows so the "top N of M" footer renders
export const demoDataTransferCosts = {
  routeDataAvailable: true,
  resourceDataAvailable: true,
  charges: [
    { category: 'NAT Gateway', service: 'Amazon Virtual Private Cloud', usageType: 'APS3-NatGateway-Hours', unit: 'Hrs', quantity: 6489, cost: 292.00, region: 'ap-south-1', fromLocation: '', toLocation: '', routeDerived: false },
    { category: 'NAT Gateway', service: 'Amazon Virtual Private Cloud', usageType: 'APS3-NatGateway-Bytes', unit: 'GB', quantity: 8400, cost: 378.00, region: 'ap-south-1', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Asia Pacific (Mumbai)', routeDerived: false },
    { category: 'Cross-AZ', service: 'AWS Data Transfer', usageType: 'APS3-DataTransfer-Regional-Bytes', unit: 'GB', quantity: 24500, cost: 245.00, region: 'ap-south-1', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Asia Pacific (Mumbai)', routeDerived: false },
    // toLocation is 'Internet', not AWS's raw 'External': the backend normalises the two to one
    // spelling so a route does not split across both. Demo data has to match what ships.
    { category: 'Internet egress', service: 'AWS Data Transfer', usageType: 'APS3-DataTransfer-Out-Bytes', unit: 'GB', quantity: 1875, cost: 205.00, region: 'ap-south-1', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Internet', routeDerived: false },
    { category: 'Inter-region', service: 'AWS Data Transfer', usageType: 'APS3-USE1-AWS-Out-Bytes', unit: 'GB', quantity: 800, cost: 16.00, region: 'ap-south-1', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'US East (N. Virginia)', routeDerived: false },
    { category: 'Inter-region', service: 'AWS Data Transfer', usageType: 'APS3-EUW1-AWS-Out-Bytes', unit: 'GB', quantity: 200, cost: 4.00, region: 'ap-south-1', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Europe (Ireland)', routeDerived: true },
  ],
  flows: [
    { category: 'NAT Gateway', resourceId: 'arn:aws:ec2:ap-south-1:123456789012:natgateway/nat-0a1b2c3d4e5f60718', name: 'prod-nat-1a', service: 'Amazon Virtual Private Cloud', region: 'ap-south-1', availabilityZone: 'ap-south-1a', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Asia Pacific (Mumbai)', routeDerived: false, usageType: 'APS3-NatGateway-Bytes', gigabytes: 5100, hours: 0, cost: 229.50, categoryCost: 670.00, categoryFlows: 6 },
    { category: 'NAT Gateway', resourceId: 'arn:aws:ec2:ap-south-1:123456789012:natgateway/nat-0a1b2c3d4e5f60718', name: 'prod-nat-1a', service: 'Amazon Virtual Private Cloud', region: 'ap-south-1', availabilityZone: 'ap-south-1a', fromLocation: '', toLocation: '', routeDerived: false, usageType: 'APS3-NatGateway-Hours', gigabytes: 0, hours: 3245, cost: 146.00, categoryCost: 670.00, categoryFlows: 6 },
    { category: 'NAT Gateway', resourceId: 'arn:aws:ec2:ap-south-1:123456789012:natgateway/nat-07f6e5d4c3b2a1908', name: 'prod-nat-1b', service: 'Amazon Virtual Private Cloud', region: 'ap-south-1', availabilityZone: 'ap-south-1b', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Asia Pacific (Mumbai)', routeDerived: false, usageType: 'APS3-NatGateway-Bytes', gigabytes: 3300, hours: 0, cost: 148.50, categoryCost: 670.00, categoryFlows: 6 },
    { category: 'NAT Gateway', resourceId: 'arn:aws:ec2:ap-south-1:123456789012:natgateway/nat-07f6e5d4c3b2a1908', name: 'prod-nat-1b', service: 'Amazon Virtual Private Cloud', region: 'ap-south-1', availabilityZone: 'ap-south-1b', fromLocation: '', toLocation: '', routeDerived: false, usageType: 'APS3-NatGateway-Hours', gigabytes: 0, hours: 3244, cost: 146.00, categoryCost: 670.00, categoryFlows: 6 },
    { category: 'Cross-AZ', resourceId: 'i-089ccf1b5a839880a', name: 'prod-api-01', service: 'Amazon Elastic Compute Cloud', region: 'ap-south-1', availabilityZone: 'ap-south-1a', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Asia Pacific (Mumbai)', routeDerived: false, usageType: 'APS3-DataTransfer-Regional-Bytes', gigabytes: 14200, hours: 0, cost: 142.00, categoryCost: 245.00, categoryFlows: 18 },
    { category: 'Cross-AZ', resourceId: 'arn:aws:rds:ap-south-1:123456789012:db:prod-postgres', name: 'prod-postgres', service: 'Amazon Relational Database Service', region: 'ap-south-1', availabilityZone: 'ap-south-1b', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Asia Pacific (Mumbai)', routeDerived: false, usageType: 'APS3-DataTransfer-Regional-Bytes', gigabytes: 7400, hours: 0, cost: 74.00, categoryCost: 245.00, categoryFlows: 18 },
    { category: 'Internet egress', resourceId: 'arn:aws:elasticloadbalancing:ap-south-1:123456789012:loadbalancer/app/prod-alb/9f2c', name: 'prod-alb', service: 'AWS Data Transfer', region: 'ap-south-1', availabilityZone: '', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Internet', routeDerived: false, usageType: 'APS3-DataTransfer-Out-Bytes', gigabytes: 1520, hours: 0, cost: 166.00, categoryCost: 205.00, categoryFlows: 6 },
    { category: 'Inter-region', resourceId: 'arn:aws:s3:::xammer-prod-assets', name: '', service: 'Amazon Simple Storage Service', region: 'ap-south-1', availabilityZone: '', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'US East (N. Virginia)', routeDerived: false, usageType: 'APS3-USE1-AWS-Out-Bytes', gigabytes: 800, hours: 0, cost: 16.00, categoryCost: 20.00, categoryFlows: 2 },
    { category: 'Inter-region', resourceId: 'arn:aws:rds:ap-south-1:123456789012:db:prod-postgres', name: 'prod-postgres', service: 'Amazon Relational Database Service', region: 'ap-south-1', availabilityZone: 'ap-south-1b', fromLocation: 'Asia Pacific (Mumbai)', toLocation: 'Europe (Ireland)', routeDerived: true, usageType: 'APS3-EUW1-AWS-Out-Bytes', gigabytes: 200, hours: 0, cost: 4.00, categoryCost: 20.00, categoryFlows: 2 },
  ],
};

// ─── Unified Command Center (/api/xamops/dashboard/unified/*) ────────────────
// The unified page never reads other pages. It calls its own /dashboard/unified/{provider}
// endpoints, and in production the backend (DashboardDataService) fills each subAccount from
// the same per-account caches the other pages read: wastedResourceCount = size of the waste
// list, activeAlertCount = size of the alerts snapshot, costHistory = monthly cost trend.
//
// In demo mode there is no backend, so these payloads are built here the same way — from the
// fixtures the Waste Management, Alerts, Support and provider dashboards render — instead of
// carrying their own copies that drift. They live at the end of the module so every source
// fixture is already initialised.

// Spend Velocity (CostChart) only plots labels that carry a year ("Nov 2025"); bare month names
// are discarded, which is what left the chart empty. The GCP dashboard is the one fixture with
// dated months, and every provider's trend covers the same six-month window.
const MONTH_ABBR = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const DEMO_COST_MONTHS = demoGcpDashboard.costHistory.monthlyCosts.map((m) => {
  const [year, month] = m.date.split('-').map(Number);
  return `${MONTH_ABBR[month - 1]} ${year}`;
});

// Azure Alerts counts "Active" as New or Acknowledged (AzureAlertsKPICards), so a resolved
// alert is not a current one.
const azureActiveAlerts = demoAzureAlertsData.alerts.filter(
  (a) => a.alertState === 'New' || a.alertState === 'Acknowledged',
).length;

// AWS Waste (/api/xamops/waste) and Alerts (/api/xamops/cloudguard/alerts) answer the same rows
// for either AWS account, so both accounts report what their own pages show.
const awsAccount = (accountId: string, securityScore: number) => {
  const acc = demoMultiAccountDashboard.accounts.find((a) => a.accountId === accountId)!;
  const resourceCount = Object.values(acc.resourceInventory).reduce((s, n) => s + n, 0);
  return {
    id: acc.accountId,
    name: acc.accountName,
    provider: 'AWS',
    monthToDateSpend: acc.kpi.mtdSpend,
    forecastedSpend: acc.kpi.forecastedSpend,
    resourceCount,
    resourceInventory: { totalCount: resourceCount },
    optimizationSummary: {
      criticalAlerts: acc.optimization.summary.criticalAlerts,
      totalPotentialSavings: acc.kpi.potentialSavings,
    },
    securityScore,
    wastedResourceCount: demoWasteData.length,
    activeAlertCount: demoAlertsData.alerts.length,
  };
};

const awsSubAccounts = [awsAccount('demo-aws-001', 80), awsAccount('demo-aws-002', 86)];
const awsAgg = demoMultiAccountDashboard.aggregated;

export const demoAwsData = {
  lastUpdated: new Date().toISOString(),
  selectedAccount: {
    monthToDateSpend: awsAgg.kpi.mtdSpend,
    forecastedSpend: awsAgg.kpi.forecastedSpend,
    securityScore: 82,
    resourceInventory: {
      totalCount: awsSubAccounts.reduce((s, a) => s + a.resourceCount, 0),
      ec2Count: awsAgg.resourceInventory.ec2Count,
      s3Count: awsAgg.resourceInventory.s3Count,
      rdsCount: awsAgg.resourceInventory.rdsCount,
    },
    optimizationSummary: {
      criticalAlerts: awsAgg.optimization.summary.criticalAlerts,
      totalPotentialSavings: awsAgg.kpi.potentialSavings,
    },
    costHistory: { labels: DEMO_COST_MONTHS, costs: awsAgg.costHistory.costs },
    subAccounts: awsSubAccounts,
  },
};

const gcpSubAccount = {
  id: demoGcpDashboard.accountId,
  name: demoGcpDashboard.accountName,
  provider: 'GCP',
  monthToDateSpend: demoGcpDashboard.kpi.mtdSpend,
  forecastedSpend: demoGcpDashboard.kpi.forecastedSpend,
  resourceCount: 148,
  resourceInventory: { totalCount: 148 },
  optimizationSummary: { criticalAlerts: 1, totalPotentialSavings: demoGcpDashboard.kpi.potentialSavings },
  securityScore: 78,
  wastedResourceCount: demoGcpWasteData.length,
  activeAlertCount: demoGcpAlerts.alerts.length,
};

export const demoGcpData = {
  lastUpdated: new Date().toISOString(),
  selectedAccount: {
    monthToDateSpend: gcpSubAccount.monthToDateSpend,
    forecastedSpend: gcpSubAccount.forecastedSpend,
    securityScore: gcpSubAccount.securityScore,
    resourceInventory: gcpSubAccount.resourceInventory,
    optimizationSummary: gcpSubAccount.optimizationSummary,
    costHistory: {
      labels: DEMO_COST_MONTHS,
      costs: demoGcpDashboard.costHistory.monthlyCosts.map((m) => m.cost),
    },
    subAccounts: [gcpSubAccount],
  },
};

const azureSubAccount = {
  id: demoAzureDashboard.accountId,
  name: demoAzureDashboard.accountName,
  provider: 'Azure',
  monthToDateSpend: demoAzureDashboard.kpi.mtdSpend,
  forecastedSpend: demoAzureDashboard.kpi.forecastedSpend,
  resourceCount: 96,
  resourceInventory: { totalCount: 96 },
  optimizationSummary: { criticalAlerts: 2, totalPotentialSavings: demoAzureDashboard.kpi.potentialSavings },
  securityScore: 75,
  wastedResourceCount: demoAzureWasteData.length,
  activeAlertCount: azureActiveAlerts,
};

export const demoAzureData = {
  lastUpdated: new Date().toISOString(),
  selectedAccount: {
    monthToDateSpend: azureSubAccount.monthToDateSpend,
    forecastedSpend: azureSubAccount.forecastedSpend,
    securityScore: azureSubAccount.securityScore,
    resourceInventory: azureSubAccount.resourceInventory,
    optimizationSummary: azureSubAccount.optimizationSummary,
    costHistory: { labels: DEMO_COST_MONTHS, costs: demoAzureDashboard.costHistory.costs },
    subAccounts: [azureSubAccount],
  },
};

// /api/xamops/tickets/category/Technical/count — the backend counts Technical tickets that are
// not CLOSED (TicketRepository.countActiveByCategoryName); same rule over the Support page list.
export const demoTicketCount = {
  count: demoTickets.filter((t) => t.category === 'Technical' && t.status.toLowerCase() !== 'closed').length,
};

// ── Phase 2 DbOps console fixtures (render the Health view + access/FK graphs in demo mode) ──

export const demoDbHealthView = {
  dsnAlias: 'db-0',
  dbHost: 'orders-prod.internal',
  status: 'warning',
  collectedAt: '2026-10-29T12:00:00Z',
  stale: false,
  dsnCount: 1,
  availableDsnAliases: ['db-0'],
  findings: [
    { id: 'locks:4821', severity: 'critical', metric: 'locks', title: 'Blocked session',
      evidence: 'pid 4821, user app, app checkout-svc, Lock/transactionid, txn age 142s, blocked by pid(s) 4790',
      recommendation: 'Investigate the holding session; consider a statement/lock timeout for this workload.' },
    { id: 'slow-queries', severity: 'warning', metric: 'slowQueries', title: 'Slow queries',
      evidence: '214.63 ms weighted avg over 48,210 calls across 50 tracked digests; top digest 612.40 ms mean × 310 calls: SELECT * FROM orders WHERE customer_id = $1',
      recommendation: 'Review the highest-total-time digests; add indexes or reduce call volume.' },
    { id: 'unused-index:public.orders.idx_orders_legacy', severity: 'info', metric: 'unusedIndex', title: 'Unused index',
      evidence: 'idx_orders_legacy on public.orders: 0 scans since reset, 128.0 MB reclaimable',
      recommendation: 'If this index is genuinely unused it can be dropped to reclaim space and speed writes.' },
    { id: 'cache-hit', severity: 'warning', metric: 'cacheHit', title: 'Low cache-hit ratio',
      evidence: '97.80% of block reads served from shared buffers (instance-wide)',
      recommendation: 'Frequent disk reads — consider more shared_buffers/RAM or indexing to reduce reads.' },
  ],
};

export const demoDbLockWaits = [
  { dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: 'orders-prod.internal', category: 'blocked',
    pid: 4821, usename: 'app', applicationName: 'checkout-svc', state: 'active',
    waitEventType: 'Lock', waitEvent: 'transactionid', backendXid: '90210',
    xactStart: '2026-10-29T11:57:38Z', queryStart: '2026-10-29T11:57:38Z', stateChange: '2026-10-29T11:57:38Z',
    xactAgeSeconds: 142, blockedByPids: '4790', queryId: '-512938471', collectedAt: '2026-10-29T12:00:00Z' },
  { dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: 'orders-prod.internal', category: 'blocking',
    pid: 4790, usename: 'batch', applicationName: 'nightly-reconcile', state: 'idle in transaction',
    waitEventType: 'Client', waitEvent: 'ClientRead', backendXid: '90180',
    xactStart: '2026-10-29T11:55:10Z', queryStart: '2026-10-29T11:55:12Z', stateChange: '2026-10-29T11:55:12Z',
    xactAgeSeconds: 290, blockedByPids: '', queryId: '771233120', collectedAt: '2026-10-29T12:00:00Z' },
];

export const demoDbReplication = [
  { dsnAlias: 'db-0', dbEngine: 'postgres', dbHost: 'orders-prod.internal', role: 'primary',
    clientAddr: '10.0.3.21', applicationName: 'standby-1', state: 'streaming',
    writeLagSeconds: 0.4, flushLagSeconds: 0.6, replayLagSeconds: 1.2, collectedAt: '2026-10-29T12:00:00Z' },
];

// One datastore → READ/WRITE/DDL/ADMIN buckets → 3 group roles → 8 principals, with one superuser
// and one unused grant flagged.
export const demoAccessGraph = (() => {
  const principals = ['alice', 'bob', 'carol', 'dan', 'erin', 'frank', 'grace', 'heidi'];
  const nodes: Array<Record<string, unknown>> = [
    { id: 'ds:db-0', kind: 'datastore', label: 'orders-prod.internal',
      data: { dbHost: 'orders-prod.internal', roleCount: 11, principalCount: 8 }, severity: null },
    { id: 'priv:READ', kind: 'privilege', label: 'Read', data: { privilegeClass: 'READ', objectCount: 120, hasPublic: false }, severity: null },
    { id: 'priv:WRITE', kind: 'privilege', label: 'Write', data: { privilegeClass: 'WRITE', objectCount: 64, hasPublic: false }, severity: null },
    { id: 'priv:DDL', kind: 'privilege', label: 'DDL', data: { privilegeClass: 'DDL', objectCount: 12, hasPublic: false }, severity: null },
    { id: 'priv:ADMIN', kind: 'privilege', label: 'Admin', data: { privilegeClass: 'ADMIN', objectCount: 3, hasPublic: false }, severity: null },
    { id: 'priv:CONNECT', kind: 'privilege', label: 'Connect', data: { privilegeClass: 'CONNECT', objectCount: 1, hasPublic: true }, severity: 'warning' },
    { id: 'role:app_read', kind: 'role', label: 'app_read', data: { isGroup: true, memberOf: [], grantsClasses: ['READ'] }, severity: null },
    { id: 'role:app_write', kind: 'role', label: 'app_write', data: { isGroup: true, memberOf: ['app_read'], grantsClasses: ['WRITE'] }, severity: null },
    { id: 'role:migrations', kind: 'role', label: 'migrations', data: { isGroup: true, memberOf: [], grantsClasses: ['DDL'] }, severity: null },
  ];
  const edges: Array<Record<string, string>> = [
    { id: 'ds:db-0->priv:READ', source: 'ds:db-0', target: 'priv:READ', kind: 'datastore-class' },
    { id: 'ds:db-0->priv:WRITE', source: 'ds:db-0', target: 'priv:WRITE', kind: 'datastore-class' },
    { id: 'ds:db-0->priv:DDL', source: 'ds:db-0', target: 'priv:DDL', kind: 'datastore-class' },
    { id: 'ds:db-0->priv:ADMIN', source: 'ds:db-0', target: 'priv:ADMIN', kind: 'datastore-class' },
    { id: 'ds:db-0->priv:CONNECT', source: 'ds:db-0', target: 'priv:CONNECT', kind: 'datastore-class' },
    { id: 'priv:READ->role:app_read', source: 'priv:READ', target: 'role:app_read', kind: 'holds-class' },
    { id: 'priv:WRITE->role:app_write', source: 'priv:WRITE', target: 'role:app_write', kind: 'holds-class' },
    { id: 'priv:DDL->role:migrations', source: 'priv:DDL', target: 'role:migrations', kind: 'holds-class' },
    { id: 'role:app_read->role:app_write', source: 'role:app_read', target: 'role:app_write', kind: 'membership' },
  ];
  principals.forEach((p, i) => {
    const isSuper = p === 'heidi';
    nodes.push({
      id: `principal:${p}`, kind: 'principal', label: p,
      data: { canLogin: true, isSuperuser: isSuper, bypassRls: false, connLimit: -1,
        inheritedFrom: i < 4 ? ['app_read'] : [], effectivePrivilegeClasses: isSuper ? ['ADMIN'] : (i < 4 ? ['READ'] : ['READ', 'WRITE']),
        flags: isSuper ? ['superuser'] : [] },
      severity: isSuper ? 'critical' : null,
    });
    const group = isSuper ? 'priv:ADMIN' : (i < 4 ? 'role:app_read' : 'role:app_write');
    edges.push({ id: `${group}->principal:${p}`, source: group, target: `principal:${p}`, kind: group.startsWith('priv:') ? 'holds-class' : 'membership' });
  });
  return {
    dsnAlias: 'db-0', collectedAt: '2026-10-29T12:00:00Z', stale: false,
    nodes, edges,
    insights: [
      { id: 'over-privileged:heidi', severity: 'critical', subject: 'heidi', title: 'Superuser account',
        detail: 'Role heidi is a superuser (bypasses all permission checks). Least-privilege: grant only what is needed.' },
      { id: 'unused:frank', severity: 'info', subject: 'frank', title: 'Granted, not observed in use',
        detail: 'As of 2026-10-29T12:00:00Z; based on cumulative call counts since the last stats reset — a recent reset, or a role simply idle at snapshot time, can read as unused.' },
      { id: 'public-grant:CONNECT', severity: 'warning', subject: 'CONNECT', title: 'PUBLIC grant',
        detail: 'Privilege class CONNECT is granted to PUBLIC (every role).' },
    ],
    meta: { hiddenPrincipalCount: 0, truncated: false, totalPrincipals: 8 },
    availableDsnAliases: ['db-0'],
  };
})();

// 15 tables + FK edges + one isolated table.
export const demoFkGraph = (() => {
  const tableDefs: Array<[string, number, number]> = [
    ['orders', 4_000_000_000, 12_000_000], ['order_items', 2_500_000_000, 48_000_000],
    ['customers', 900_000_000, 3_200_000], ['payments', 1_200_000_000, 11_500_000],
    ['shipments', 600_000_000, 9_800_000], ['products', 300_000_000, 85_000],
    ['categories', 4_000_000, 1_200], ['inventory', 500_000_000, 900_000],
    ['addresses', 180_000_000, 4_100_000], ['refunds', 90_000_000, 820_000],
    ['invoices', 220_000_000, 7_400_000], ['invoice_lines', 480_000_000, 31_000_000],
    ['carts', 140_000_000, 2_600_000], ['cart_items', 260_000_000, 14_900_000],
    ['audit_log_archive', 50_000_000, 400_000], // isolated — no FKs
  ];
  const nodes = tableDefs.map(([name, size, rows], i) => ({
    id: `public.${name}`, schema: 'public', table: name,
    sizeBytes: size, rowEstimate: rows,
    activityScore: name === 'audit_log_archive' ? null : Math.min(1, (i + 1) / tableDefs.length),
    boundary: false,
  }));
  const fk = (child: string, parent: string, col: string, onDelete = 'NO ACTION') => ({
    id: `fk_${child}_${parent}`, source: `public.${child}`, target: `public.${parent}`,
    columns: [col], onDelete, onUpdate: 'NO ACTION',
  });
  const edges = [
    fk('order_items', 'orders', 'order_id', 'CASCADE'),
    fk('order_items', 'products', 'product_id'),
    fk('orders', 'customers', 'customer_id'),
    fk('payments', 'orders', 'order_id', 'CASCADE'),
    fk('shipments', 'orders', 'order_id'),
    fk('products', 'categories', 'category_id'),
    fk('inventory', 'products', 'product_id'),
    fk('addresses', 'customers', 'customer_id'),
    fk('refunds', 'payments', 'payment_id'),
    fk('invoices', 'orders', 'order_id'),
    fk('invoice_lines', 'invoices', 'invoice_id', 'CASCADE'),
    fk('carts', 'customers', 'customer_id'),
    fk('cart_items', 'carts', 'cart_id', 'CASCADE'),
    fk('cart_items', 'products', 'product_id'),
  ];
  return {
    dsnAlias: 'db-0', collectedAt: '2026-10-29T12:00:00Z', stale: false,
    nodes, edges,
    meta: { declaredFkCount: edges.length, tableCount: nodes.length, boundaryNodeCount: 0, droppedEdgeCount: 0, truncated: false },
    availableDsnAliases: ['db-0'],
  };
})();

// Sparse variant — a schema that declares no foreign keys (the honest empty state).
export const demoFkGraphSparse = {
  dsnAlias: 'db-0', collectedAt: '2026-10-29T12:00:00Z', stale: false,
  nodes: [{ id: 'analytics.events', schema: 'analytics', table: 'events', sizeBytes: 900_000_000, rowEstimate: 40_000_000, activityScore: 1, boundary: false }],
  edges: [],
  meta: { declaredFkCount: 0, tableCount: 1, boundaryNodeCount: 0, droppedEdgeCount: 0, truncated: false },
  availableDsnAliases: ['db-0'],
};
