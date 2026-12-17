/**
 * AWS FinOps demo data (ROLE_XAMOPS): the Waste Management, Rightsizing and Reservation pages.
 *
 * Shapes and wording follow what xamops-service returns for each endpoint, so the demo reads like
 * a connected account: waste reasons are OptimizationService's strings, AWS rightsizing reasons
 * are Compute Optimizer finding codes, Cost Optimization Hub details use the flattened SDK member
 * names CostOptimizationHubService produces, and reservation recommendations respond to the Cost
 * Explorer filters the page sends.
 *
 * Prices are on-demand rates for the named region over 730 hours, so any row can be checked by
 * hand. Resource ids and names reuse the CloudList estate (demoCloudlistServices) and the EBS
 * fixtures where a resource appears on both. Both AWS demo accounts answer the same rows, like
 * the rest of the AWS demo.
 *
 * Dates that a page compares with today (reservation expiry, this month's realized savings) are
 * built relative to the moment they are requested, so they never go stale.
 *
 * DEMO figures.
 */

import type { WastedResource } from '../types/waste';
import type { AWSRecommendation } from '../hooks/useRightsizingData';
import type { RealizedRightsizingItem, RealizedRightsizingSummary } from '../api/realizedRightsizingApi';
import type { CohRecommendation, CohRecommendationDetail } from '../api/cohApi';
import type {
  PurchaseRecommendation,
  ReservationInventoryItem,
  SavingsPlan,
  SavingsPlanRecommendation,
} from '../types/reservation';

/** The AWS account number on the demo's ARNs (the same one the identity fixtures use). */
const ACCOUNT = '482036498712';
const DAY_MS = 86_400_000;
const HOURS_PER_MONTH = 730;

const round2 = (n: number) => Math.round(n * 100) / 100;

/** How Java's Double.toString prints these magnitudes: a whole number keeps its ".0". */
const javaDouble = (n: number) => (Number.isInteger(round2(n)) ? round2(n).toFixed(1) : String(round2(n)));

// ─── /api/xamops/waste — WastedResource[] ─────────────────────────────────────
// One row per finding, grouped on the page by resourceType. The three flags mean what they mean
// on the server: savingsUnknown is a real cost that could not be priced (monthlySavings is a
// placeholder 0), noCostImpact is a free resource kept for hygiene, and advisoryOnly marks a
// finding XamOps only recommends (downsizing, tiering, or a removal it will not make for you).
export const demoWasteData: WastedResource[] = [
  // Unattached and idle EBS volumes (gp2 $0.10, gp3 $0.08 per GB-month; eu-west-1 gp2 $0.11).
  { resourceId: 'vol-0c3d91a7e5f2b8046', resourceName: 'ml-scratch-volume',      resourceType: 'EBS Volume', region: 'us-east-1', reason: 'Unattached Volume', monthlySavings: 200.00 },
  { resourceId: 'vol-0b7e2f19c4a8d3e61', resourceName: 'jenkins-workspace-old',  resourceType: 'EBS Volume', region: 'us-east-1', reason: 'Unattached Volume', monthlySavings: 40.00 },
  { resourceId: 'vol-0e8a1c5b3d7f9e214', resourceName: 'eu-reporting-archive',   resourceType: 'EBS Volume', region: 'eu-west-1', reason: 'Unattached Volume', monthlySavings: 27.50 },
  { resourceId: 'vol-0a4f6e2d8b1c7e930', resourceName: 'prod-db-proxy-logs',     resourceType: 'EBS Volume', region: 'us-east-1', reason: 'Attached but 0 read/write ops in 30 days', monthlySavings: 16.00 },
  { resourceId: 'vol-0ghi7001',          resourceName: 'data-volume-01',         resourceType: 'EBS Volume', region: 'us-east-1', reason: 'Unattached Volume', monthlySavings: 10.00 },

  // Elastic IPs: $0.005/hour each while unassociated.
  { resourceId: 'eipalloc-0f3c2a1b9d8e7f601', resourceName: '52.23.145.67',  resourceType: 'Elastic IP', region: 'us-east-1', reason: 'Unassociated EIP', monthlySavings: 3.65 },
  { resourceId: 'eipalloc-0a9b8c7d6e5f4a302', resourceName: '54.172.88.19',  resourceType: 'Elastic IP', region: 'us-east-1', reason: 'Unassociated EIP', monthlySavings: 3.65 },
  { resourceId: 'eipalloc-0d4e5f6a7b8c9d103', resourceName: '34.243.17.202', resourceType: 'Elastic IP', region: 'eu-west-1', reason: 'Unassociated EIP', monthlySavings: 3.65 },

  // Snapshots and AMIs ($0.05 per GB-month stored). The third snapshot shares blocks with newer
  // snapshots of its volume, so the server reports it unpriced rather than at the volume's size.
  { resourceId: 'snap-0def4001',          resourceName: 'db-backup-jan',        resourceType: 'Snapshot', region: 'us-east-1', reason: 'Older than 90 days', monthlySavings: 18.00 },
  { resourceId: 'snap-0b5c6d7e8f9a0b112', resourceName: 'pre-upgrade-2025-11',  resourceType: 'Snapshot', region: 'us-east-1', reason: 'Older than 90 days', monthlySavings: 25.00 },
  { resourceId: 'snap-0c8d9e0f1a2b3c224', resourceName: 'prod-db-01-daily',     resourceType: 'Snapshot', region: 'eu-west-1',
    reason: 'Older than 90 days. Other snapshots of the same volume exist, so deleting this one frees only the blocks they do not share — the saving cannot be measured',
    monthlySavings: 0, savingsUnknown: true },
  { resourceId: 'ami-0f1e2d3c4b5a69788', resourceName: 'golden-image-2025-q3', resourceType: 'AMI', region: 'us-east-1', reason: 'Deregistered or Failed State', monthlySavings: 6.40 },

  // Networking: an ALB with no targets ($0.0225/hour) and a NAT gateway with no traffic ($0.056/hour in Mumbai).
  { resourceId: `arn:aws:elasticloadbalancing:us-east-1:${ACCOUNT}:loadbalancer/app/legacy-admin-alb/5f1c2b3a4d6e7f80`,
    resourceName: 'legacy-admin-alb', resourceType: 'Load Balancer', region: 'us-east-1', reason: 'Idle Load Balancer (no targets)', monthlySavings: 16.43 },
  { resourceId: 'nat-0bb22cc33dd44ee55', resourceName: 'staging-nat-b', resourceType: 'NAT Gateway', region: 'ap-south-1',
    reason: 'Near-zero traffic in 30 days (<1 MB outbound)', monthlySavings: 40.88 },

  // Compute and databases XamOps only recommends acting on.
  { resourceId: 'analytics-replica-old', resourceName: 'analytics-replica-old', resourceType: 'RDS Instance', region: 'us-east-1',
    reason: 'Idle RDS Instance (no connections)', monthlySavings: 350.40, advisoryOnly: true },
  { resourceId: 'staging-eks-cluster', resourceName: 'staging-eks-cluster', resourceType: 'EKS Cluster', region: 'us-east-1',
    reason: 'Idle Cluster (low CPU)', monthlySavings: 73.00, advisoryOnly: true },
  { resourceId: 'i-0abc1003', resourceName: 'prod-idle-01', resourceType: 'EC2 Instance', region: 'us-east-1',
    reason: 'Idle EC2 Instance (low CPU)', monthlySavings: 30.37, advisoryOnly: true },
  // A stopped instance still pays for its 30 GiB gp3 root volume.
  { resourceId: 'i-0abc1009', resourceName: 'dev-bastion', resourceType: 'EC2 Instance', region: 'us-east-1',
    reason: 'Stopped for >30 days', monthlySavings: 2.40, advisoryOnly: true },
  { resourceId: 'i-0abc1004', resourceName: 'staging-web-02', resourceType: 'EC2 Instance', region: 'ap-south-1',
    reason: 'Oversized: CPU averaged 3.4% and never exceeded 10% over 90 days (t3.small). Full compute cost is about $16.35/month; the saving depends on the target size.',
    monthlySavings: 0, savingsUnknown: true, advisoryOnly: true },

  // Idle managed services.
  { resourceId: 'fs-0a1b2c3d4e5f6a7b8', resourceName: 'shared-uploads-legacy', resourceType: 'EFS File System', region: 'us-east-1',
    reason: 'No I/O in 90 days - likely idle file system', monthlySavings: 36.00 },
  { resourceId: 'session-cache-v1', resourceName: 'session-cache-v1', resourceType: 'ElastiCache Cluster', region: 'us-east-1',
    reason: 'No connections in 90 days - likely idle cluster', monthlySavings: 150.38 },
  { resourceId: 'audit-events-2024', resourceName: 'audit-events-2024', resourceType: 'DynamoDB Table', region: 'us-east-1',
    reason: 'No read/write activity in 90 days', monthlySavings: 12.00 },
  { resourceId: 'feature-flags-legacy', resourceName: 'feature-flags-legacy', resourceType: 'DynamoDB Table', region: 'eu-west-1',
    reason: 'No read/write activity in 90 days', monthlySavings: 0.71 },
  { resourceId: `arn:aws:ecr:us-east-1:${ACCOUNT}:repository/legacy-billing-worker`, resourceName: 'legacy-billing-worker', resourceType: 'ECR Repository', region: 'us-east-1',
    reason: 'No image push or pull in 90 days', monthlySavings: 1.40 },
  { resourceId: '/aws/lambda/xammer-report-gen-v1', resourceName: '/aws/lambda/xammer-report-gen-v1', resourceType: 'Log Group', region: 'eu-west-1',
    reason: 'No new events in 60+ days (38.40 GB retained)', monthlySavings: 1.21 },
  { resourceId: 'Z08354123HX7Q9WLMN2R', resourceName: 'old-marketing-site.com.', resourceType: 'Route53 Hosted Zone', region: 'global',
    reason: 'Zero DNS queries in 30 days', monthlySavings: 0.50 },

  // Configuration changes with no measurable saving: what tiering or a retention policy frees
  // depends on read patterns and data age the server cannot see, so the ceiling stays in the text.
  { resourceId: 'xammer-logs-archive', resourceName: 'xammer-logs-archive', resourceType: 'S3 Bucket', region: 'eu-west-1',
    reason: '2310.0 GB in Standard storage - consider Intelligent-Tiering, which moves only objects that are not being read. At most about $24.26/month if none of it is read often.',
    monthlySavings: 0, savingsUnknown: true, advisoryOnly: true },
  { resourceId: 'xammer-ml-datasets', resourceName: 'xammer-ml-datasets', resourceType: 'S3 Bucket', region: 'us-east-1',
    reason: '5600.0 GB in Standard storage - consider Intelligent-Tiering, which moves only objects that are not being read. At most about $58.80/month if none of it is read often.',
    monthlySavings: 0, savingsUnknown: true, advisoryOnly: true },
  { resourceId: '/ecs/prod-api', resourceName: '/ecs/prod-api', resourceType: 'CloudWatch Log Group', region: 'us-east-1',
    reason: 'No retention policy — logs accumulate indefinitely. It stores 214.62 GB (about $6.44/month); a retention policy frees only the part older than the period you set.',
    monthlySavings: 0, savingsUnknown: true, advisoryOnly: true },
  { resourceId: '/aws/eks/prod-eks/cluster', resourceName: '/aws/eks/prod-eks/cluster', resourceType: 'CloudWatch Log Group', region: 'us-east-1',
    reason: 'No retention policy — logs accumulate indefinitely. It stores 96.18 GB (about $2.89/month); a retention policy frees only the part older than the period you set.',
    monthlySavings: 0, savingsUnknown: true, advisoryOnly: true },

  // Free resources: hygiene and blast-radius findings that free no spend.
  { resourceId: 'sg-0a1b2c3d4e5f60789', resourceName: 'launch-wizard-3', resourceType: 'Security Group', region: 'us-east-1', reason: 'Unused Security Group', monthlySavings: 0, noCostImpact: true },
  { resourceId: 'sg-0b2c3d4e5f6a70890', resourceName: 'temp-debug-sg',   resourceType: 'Security Group', region: 'eu-west-1', reason: 'Unused Security Group', monthlySavings: 0, noCostImpact: true },
  { resourceId: 'sg-0c3d4e5f6a7b80901', resourceName: 'old-jenkins-sg',  resourceType: 'Security Group', region: 'us-east-1', reason: 'Unused Security Group', monthlySavings: 0, noCostImpact: true },
  { resourceId: 'eni-0f9e8d7c6b5a43210', resourceName: 'eni-0f9e8d7c6b5a43210', resourceType: 'ENI', region: 'us-east-1',  reason: 'Unattached ENI', monthlySavings: 0, noCostImpact: true },
  { resourceId: 'eni-0e8d7c6b5a4f32109', resourceName: 'eni-0e8d7c6b5a4f32109', resourceType: 'ENI', region: 'ap-south-1', reason: 'Unattached ENI', monthlySavings: 0, noCostImpact: true },
  { resourceId: `arn:aws:lambda:us-east-1:${ACCOUNT}:function:legacy-thumbnail-generator`, resourceName: 'legacy-thumbnail-generator', resourceType: 'Lambda', region: 'us-east-1',
    reason: 'Low Invocations (<10 in 30d)', monthlySavings: 0, noCostImpact: true },
  { resourceId: `arn:aws:lambda:eu-west-1:${ACCOUNT}:function:migrate-users-2025`, resourceName: 'migrate-users-2025', resourceType: 'Lambda', region: 'eu-west-1',
    reason: 'Low Invocations (<10 in 30d)', monthlySavings: 0, noCostImpact: true },
  { resourceId: `arn:aws:ecs:us-east-1:${ACCOUNT}:cluster/staging-batch-cluster`, resourceName: 'staging-batch-cluster', resourceType: 'ECS Cluster', region: 'us-east-1',
    reason: 'Idle Cluster (0 tasks/services)', monthlySavings: 0, noCostImpact: true },
  { resourceId: `arn:aws:acm:us-east-1:${ACCOUNT}:certificate/3f6c1e2a-9b7d-4c58-a1e0-6d2f8b4c9e71`, resourceName: 'old.xammer.in', resourceType: 'Certificate Manager', region: 'us-east-1',
    reason: 'Certificate is EXPIRED - review and delete if unused', monthlySavings: 0, noCostImpact: true },
  { resourceId: `arn:aws:sns:us-east-1:${ACCOUNT}:deploy-notifications-legacy`, resourceName: 'deploy-notifications-legacy', resourceType: 'SNS Topic', region: 'us-east-1',
    reason: 'No messages published in 90 days', monthlySavings: 0, noCostImpact: true },
  { resourceId: `https://sqs.us-east-1.amazonaws.com/${ACCOUNT}/email-retry-queue-v1`, resourceName: 'email-retry-queue-v1', resourceType: 'SQS Queue', region: 'us-east-1',
    reason: 'No messages sent in 90 days and queue is empty', monthlySavings: 0, noCostImpact: true },
  { resourceId: `arn:aws:autoscaling:eu-west-1:${ACCOUNT}:autoScalingGroup:7c2e9f14-3b6a-4d8e-9f01-2a5c7e3b8d46:autoScalingGroupName/staging-asg`,
    resourceName: 'staging-asg', resourceType: 'Auto Scaling Group', region: 'eu-west-1',
    reason: 'No scale-in/scale-out activity in 30 days', monthlySavings: 0, noCostImpact: true, advisoryOnly: true },
  { resourceId: '/aws/lambda/test-function-01', resourceName: '/aws/lambda/test-function-01', resourceType: 'Log Group', region: 'us-east-1',
    reason: 'Empty and created over 60 days ago', monthlySavings: 0, noCostImpact: true },
  { resourceId: 'k3x9q2w7ve', resourceName: 'partner-webhook-api-v1', resourceType: 'API Gateway REST API', region: 'us-east-1',
    reason: 'Zero API calls in 30 days', monthlySavings: 0, noCostImpact: true },
  { resourceId: 'legacy-frontend-build', resourceName: 'legacy-frontend-build', resourceType: 'CodeBuild Project', region: 'us-east-1',
    reason: 'No builds in 60 days', monthlySavings: 0, noCostImpact: true },
];

// ─── /api/xamops/rightsizing/recommendations — the AWS Recommendations tab ────
// Compute Optimizer's EC2, EBS and Lambda findings in the backend's OptimizationRecommendation
// shape. The reason is the finding-reason codes joined with ", " (EBS reports only its finding),
// EBS types are "type - sizeGiB", and Lambda types are memory sizes. Only EC2 rows carry a
// region and a name, as on the server. Every row is actionable: a no-change row would be
// dropped by isActionableAwsRecommendation before it reached the table.

type ComputeOptimizerRow = AWSRecommendation & {
  currentArchitecture?: string;
  recommendedArchitecture?: string;
  requiresArchitectureMigration?: boolean;
};

interface Rightsize {
  id: string;
  name?: string;
  region?: string;
  from: string;
  to: string;
  cost: number;
  newCost: number;
  reason: string;
}

const rightsize = (service: 'EC2' | 'EBS' | 'Lambda', r: Rightsize): ComputeOptimizerRow => ({
  service,
  resourceId: r.id,
  ...(r.name ? { instanceName: r.name } : {}),
  ...(r.region ? { region: r.region } : {}),
  currentType: r.from,
  recommendedType: r.to,
  currentMonthlyCost: r.cost,
  recommendedMonthlyCost: r.newCost,
  estimatedMonthlySavings: round2(r.cost - r.newCost),
  recommendationReason: r.reason,
  ...(service === 'EC2'
    ? { currentArchitecture: 'x86_64', recommendedArchitecture: 'x86_64', requiresArchitectureMigration: false }
    : {}),
});

export const demoRightsizingData: ComputeOptimizerRow[] = [
  // EC2, each priced at its own region's rate.
  rightsize('EC2', { id: 'i-0abc1012', name: 'prod-search-01',     region: 'us-east-1',  from: 'm5.4xlarge', to: 'm5.2xlarge', cost: 560.64, newCost: 280.32, reason: 'CPUOverprovisioned, MemoryOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1013', name: 'analytics-etl-01',   region: 'us-east-1',  from: 'c5.4xlarge', to: 'c5.2xlarge', cost: 496.40, newCost: 248.20, reason: 'CPUOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1011', name: 'prod-db-01',         region: 'eu-west-1',  from: 'r5.2xlarge', to: 'r5.xlarge',  cost: 411.72, newCost: 205.86, reason: 'MemoryOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1016', name: 'kafka-broker-03',    region: 'us-east-1',  from: 'm5.2xlarge', to: 'm6i.xlarge', cost: 280.32, newCost: 140.16, reason: 'CPUOverprovisioned, NetworkBandwidthOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1015', name: 'jenkins-agent-02',   region: 'us-east-1',  from: 'c5.2xlarge', to: 'c6i.xlarge', cost: 248.20, newCost: 124.10, reason: 'CPUOverprovisioned, EBSThroughputOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1014', name: 'prod-cache-node-01', region: 'us-east-1',  from: 'r5.xlarge',  to: 'r5.large',   cost: 183.96, newCost: 91.98,  reason: 'MemoryOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1018', name: 'eu-api-01',          region: 'eu-west-1',  from: 'm5.xlarge',  to: 'm5.large',   cost: 156.22, newCost: 78.11,  reason: 'CPUOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1002', name: 'prod-api-01',        region: 'us-east-1',  from: 'm5.xlarge',  to: 'm5.large',   cost: 140.16, newCost: 70.08,  reason: 'CPUOverprovisioned, MemoryOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1017', name: 'staging-api-01',     region: 'ap-south-1', from: 't3.xlarge',  to: 't3.large',   cost: 130.82, newCost: 65.41,  reason: 'CPUOverprovisioned' }),
  rightsize('EC2', { id: 'i-0abc1001', name: 'prod-web-01',        region: 'us-east-1',  from: 't3.large',   to: 't3.medium',  cost: 60.74,  newCost: 30.37,  reason: 'CPUOverprovisioned' }),

  // EBS. The io1 volume keeps its 6,000 IOPS on gp3 (3,000 included, the rest at $0.005 each).
  rightsize('EBS', { id: 'vol-0f3a9c2e7b1d4a865', from: 'io1 - 500GiB',  to: 'gp3 - 500GiB',  cost: 452.50, newCost: 55.00, reason: 'NotOptimized' }),
  rightsize('EBS', { id: 'vol-0d2b8e4f6a1c3e597', from: 'gp2 - 1000GiB', to: 'gp3 - 1000GiB', cost: 100.00, newCost: 80.00, reason: 'NotOptimized' }),
  rightsize('EBS', { id: 'vol-0ghi7002',          from: 'gp2 - 500GiB',  to: 'gp3 - 500GiB',  cost: 50.00,  newCost: 40.00, reason: 'NotOptimized' }),
  rightsize('EBS', { id: 'vol-0ghi7003',          from: 'gp2 - 200GiB',  to: 'gp3 - 200GiB',  cost: 20.00,  newCost: 16.00, reason: 'NotOptimized' }),

  // Lambda: memory sizes, priced from each function's invocation profile.
  rightsize('Lambda', { id: 'image-resizer',      from: '3008 MB', to: '1536 MB', cost: 118.40, newCost: 62.10, reason: 'MemoryOverprovisioned' }),
  rightsize('Lambda', { id: 'xammer-report-gen',  from: '1024 MB', to: '512 MB',  cost: 36.80,  newCost: 19.70, reason: 'MemoryOverprovisioned' }),
  rightsize('Lambda', { id: 'webhook-dispatcher', from: '2048 MB', to: '1024 MB', cost: 22.40,  newCost: 12.10, reason: 'MemoryOverprovisioned' }),
];

// ─── /api/xamops/rightsizing/realized — this month's realized savings ─────────
// Instances that now run exactly the type AWS recommended, so their recommendation dropped off
// the list. The total resets on the 1st, so a finding only counts once it falls inside the
// current UTC month: early in a month the panel shows fewer of these, as it would live.

interface RealizedSeed extends Omit<RealizedRightsizingItem, 'monthlySavings' | 'detectedAt'> {
  daysAgo: number;
}

const REALIZED_SEEDS: RealizedSeed[] = [
  { instanceId: 'i-0abc1019', instanceName: 'prod-worker-03',       region: 'us-east-1', oldType: 'c5.2xlarge', newType: 'c5.xlarge', oldMonthlyCost: 248.20, newMonthlyCost: 124.10, daysAgo: 2 },
  { instanceId: 'i-0abc1020', instanceName: 'reporting-db-replica', region: 'us-east-1', oldType: 'r5.xlarge',  newType: 'r5.large',  oldMonthlyCost: 183.96, newMonthlyCost: 91.98,  daysAgo: 6 },
  { instanceId: 'i-0abc1021', instanceName: 'ci-runner-01',         region: 'us-east-1', oldType: 'm5.2xlarge', newType: 'm5.xlarge', oldMonthlyCost: 280.32, newMonthlyCost: 140.16, daysAgo: 11 },
  { instanceId: 'i-0abc1022', instanceName: 'eu-batch-01',          region: 'eu-west-1', oldType: 'c5.xlarge',  newType: 'c5.large',  oldMonthlyCost: 140.16, newMonthlyCost: 70.08,  daysAgo: 15 },
];

export function demoRealizedRightsizing(now: Date = new Date()): RealizedRightsizingSummary {
  const monthStart = Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), 1);
  const items: RealizedRightsizingItem[] = REALIZED_SEEDS
    .map(({ daysAgo, ...seed }) => ({
      ...seed,
      monthlySavings: round2(seed.oldMonthlyCost - seed.newMonthlyCost),
      detectedAt: new Date(now.getTime() - daysAgo * DAY_MS).toISOString(),
    }))
    .filter((item) => Date.parse(item.detectedAt) >= monthStart);
  return {
    month: `${now.getUTCFullYear()}-${String(now.getUTCMonth() + 1).padStart(2, '0')}`,
    totalMonthlySavings: round2(items.reduce((sum, item) => sum + item.monthlySavings, 0)),
    items,
  };
}

// ─── /api/xamops/cost-optimization-hub/* — the Cost Optimization Hub tab ──────
// Cross-service recommendations: rightsizing, idle stops and deletes, Graviton migration, EBS
// upgrades and commitment purchases. The drill-down maps use the keys
// CostOptimizationHubService.flattenResourceDetails builds from the SDK's member names. A
// purchase has no current resource and a Stop or Delete no recommended one, so that side of the
// drill-down is empty.

type Details = Record<string, string>;

interface CohSeed {
  key: string;
  actionType: string;
  currentResourceType: string;
  recommendedResourceType: string;
  currentSummary: string | null;
  recommendedSummary: string | null;
  resourceId: string;
  resourceArn: string | null;
  region: string | null;
  /** The current monthly cost (for a purchase, the eligible on-demand spend). */
  monthlyCost: number;
  monthlySavings: number;
  effort: 'VeryLow' | 'Low' | 'Medium' | 'High' | 'VeryHigh';
  restartNeeded: boolean;
  rollbackPossible: boolean;
  tags: Record<string, string>;
  current: Details;
  recommended: Details;
}

/** ResourcePricing, flattened: no discounts apply to these on-demand resources. */
const pricing = (prefix: string, monthly: number): Details => ({
  [`${prefix}.costCalculation.pricing.estimatedCostBeforeDiscounts`]: javaDouble(monthly),
  [`${prefix}.costCalculation.pricing.estimatedNetUnusedAmortizedCommitments`]: '0.0',
  [`${prefix}.costCalculation.pricing.estimatedDiscounts.savingsPlansDiscount`]: '0.0',
  [`${prefix}.costCalculation.pricing.estimatedDiscounts.reservedInstancesDiscount`]: '0.0',
  [`${prefix}.costCalculation.pricing.estimatedDiscounts.otherDiscount`]: '0.0',
  [`${prefix}.costCalculation.pricing.estimatedCostAfterDiscounts`]: javaDouble(monthly),
});

const ec2Details = (type: string, monthly: number, prefix = 'ec2Instance'): Details => ({
  [`${prefix}.configuration.instance.type`]: type,
  [`${prefix}.costCalculation.usages`]:
    `[Usage(UsageType=BoxUsage:${type}, UsageAmount=730.0, Operation=RunInstances, ProductCode=AmazonEC2, Unit=Hrs)]`,
  ...pricing(prefix, monthly),
});

const ebsDetails = (type: string, sizeGb: number, iops: number, throughput: number, attached: boolean, monthly: number): Details => ({
  'ebsVolume.configuration.storage.type': type,
  'ebsVolume.configuration.storage.sizeInGb': javaDouble(sizeGb),
  'ebsVolume.configuration.performance.iops': javaDouble(iops),
  'ebsVolume.configuration.performance.throughput': javaDouble(throughput),
  'ebsVolume.configuration.attachmentState': attached ? 'attached' : 'detached',
  ...pricing('ebsVolume', monthly),
});

const lambdaDetails = (memoryMb: number, monthly: number): Details => ({
  'lambdaFunction.configuration.compute.memorySizeInMB': String(memoryMb),
  'lambdaFunction.configuration.compute.architecture': 'x86_64',
  ...pricing('lambdaFunction', monthly),
});

const configuration = (prefix: string, config: Details): Details =>
  Object.fromEntries(Object.entries(config).map(([k, v]) => [`${prefix}.configuration.${k}`, v]));

/**
 * A Savings Plans purchase (SavingsPlansPricing): the eligible on-demand spend, the commitment
 * that replaces it, and the on-demand remainder left uncovered.
 */
const spPurchaseDetails = (prefix: string, config: Details, eligible: number, commitment: number, savings: number): Details => ({
  ...configuration(prefix, config),
  [`${prefix}.costCalculation.pricing.monthlySavingsPlansEligibleCost`]: javaDouble(eligible),
  [`${prefix}.costCalculation.pricing.estimatedMonthlyCommitment`]: javaDouble(commitment),
  [`${prefix}.costCalculation.pricing.estimatedOnDemandCost`]: javaDouble(eligible - commitment - savings),
  [`${prefix}.costCalculation.pricing.savingsPercentage`]: javaDouble((savings / eligible) * 100),
});

/** A Reserved Instances purchase (ReservedInstancesPricing): eligible spend and its amortized replacement. */
const riPurchaseDetails = (prefix: string, config: Details, eligible: number, savings: number): Details => ({
  ...configuration(prefix, config),
  [`${prefix}.costCalculation.pricing.monthlyReservationEligibleCost`]: javaDouble(eligible),
  [`${prefix}.costCalculation.pricing.estimatedMonthlyAmortizedReservationCost`]: javaDouble(eligible - savings),
  [`${prefix}.costCalculation.pricing.estimatedOnDemandCost`]: '0.0',
  [`${prefix}.costCalculation.pricing.savingsPercentage`]: javaDouble((savings / eligible) * 100),
});

const ec2Arn = (kind: 'instance' | 'volume', id: string, region = 'us-east-1') => `arn:aws:ec2:${region}:${ACCOUNT}:${kind}/${id}`;

const COH_SEEDS: CohSeed[] = [
  {
    key: 'ec2-rightsize-i-0abc1012', actionType: 'Rightsize', currentResourceType: 'Ec2Instance', recommendedResourceType: 'Ec2Instance',
    currentSummary: 'm5.4xlarge', recommendedSummary: 'm5.2xlarge', resourceId: 'i-0abc1012', resourceArn: ec2Arn('instance', 'i-0abc1012'), region: 'us-east-1',
    monthlyCost: 560.64, monthlySavings: 280.32, effort: 'Medium', restartNeeded: true, rollbackPossible: true,
    tags: { Name: 'prod-search-01', Environment: 'production', Team: 'search' },
    current: ec2Details('m5.4xlarge', 560.64), recommended: ec2Details('m5.2xlarge', 280.32),
  },
  {
    key: 'ec2-rightsize-i-0abc1013', actionType: 'Rightsize', currentResourceType: 'Ec2Instance', recommendedResourceType: 'Ec2Instance',
    currentSummary: 'c5.4xlarge', recommendedSummary: 'c5.2xlarge', resourceId: 'i-0abc1013', resourceArn: ec2Arn('instance', 'i-0abc1013'), region: 'us-east-1',
    monthlyCost: 496.40, monthlySavings: 248.20, effort: 'Medium', restartNeeded: true, rollbackPossible: true,
    tags: { Name: 'analytics-etl-01', Environment: 'production', Team: 'data' },
    current: ec2Details('c5.4xlarge', 496.40), recommended: ec2Details('c5.2xlarge', 248.20),
  },
  {
    key: 'asg-rightsize-prod-web-asg', actionType: 'Rightsize', currentResourceType: 'Ec2AutoScalingGroup', recommendedResourceType: 'Ec2AutoScalingGroup',
    currentSummary: 't3.xlarge', recommendedSummary: 't3.large', resourceId: 'prod-web-asg',
    resourceArn: `arn:aws:autoscaling:us-east-1:${ACCOUNT}:autoScalingGroup:2b8d4f61-9c3e-4a7b-8e5d-1f6a0c9b3e72:autoScalingGroupName/prod-web-asg`, region: 'us-east-1',
    monthlyCost: 607.35, monthlySavings: 303.65, effort: 'Medium', restartNeeded: true, rollbackPossible: true,
    tags: { Name: 'prod-web-asg', Environment: 'production', Team: 'web' },
    current: ec2Details('t3.xlarge', 607.35, 'ec2AutoScalingGroup'), recommended: ec2Details('t3.large', 303.70, 'ec2AutoScalingGroup'),
  },
  {
    key: 'rds-rightsize-xammer-prod-pg', actionType: 'Rightsize', currentResourceType: 'RdsDbInstance', recommendedResourceType: 'RdsDbInstance',
    currentSummary: 'db.m5.xlarge', recommendedSummary: 'db.m5.large', resourceId: 'xammer-prod-pg',
    resourceArn: `arn:aws:rds:us-east-1:${ACCOUNT}:db:xammer-prod-pg`, region: 'us-east-1',
    monthlyCost: 519.76, monthlySavings: 259.88, effort: 'Medium', restartNeeded: true, rollbackPossible: true,
    tags: { Name: 'xammer-prod-pg', Environment: 'production', Team: 'platform' },
    current: { 'rdsDbInstance.configuration.instance.dbInstanceClass': 'db.m5.xlarge', ...pricing('rdsDbInstance', 519.76) },
    recommended: { 'rdsDbInstance.configuration.instance.dbInstanceClass': 'db.m5.large', ...pricing('rdsDbInstance', 259.88) },
  },
  {
    key: 'ebs-rightsize-vol-0f3a9c2e7b1d4a865', actionType: 'Rightsize', currentResourceType: 'EbsVolume', recommendedResourceType: 'EbsVolume',
    currentSummary: 'io1 · 500 GB · 6000 IOPS', recommendedSummary: 'gp3 · 500 GB · 6000 IOPS', resourceId: 'vol-0f3a9c2e7b1d4a865',
    resourceArn: ec2Arn('volume', 'vol-0f3a9c2e7b1d4a865'), region: 'us-east-1',
    monthlyCost: 452.50, monthlySavings: 397.50, effort: 'Low', restartNeeded: false, rollbackPossible: true,
    tags: { Name: 'prod-db-01-data', Environment: 'production' },
    current: ebsDetails('io1', 500, 6000, 500, true, 452.50), recommended: ebsDetails('gp3', 500, 6000, 125, true, 55.00),
  },
  {
    key: 'ebs-delete-vol-0c3d91a7e5f2b8046', actionType: 'Delete', currentResourceType: 'EbsVolume', recommendedResourceType: 'EbsVolume',
    currentSummary: 'gp2 · 2000 GB', recommendedSummary: null, resourceId: 'vol-0c3d91a7e5f2b8046',
    resourceArn: ec2Arn('volume', 'vol-0c3d91a7e5f2b8046'), region: 'us-east-1',
    monthlyCost: 200.00, monthlySavings: 200.00, effort: 'Low', restartNeeded: false, rollbackPossible: false,
    tags: { Name: 'ml-scratch-volume', Team: 'ml' },
    current: ebsDetails('gp2', 2000, 6000, 250, false, 200.00), recommended: {},
  },
  {
    key: 'ebs-upgrade-vol-0d2b8e4f6a1c3e597', actionType: 'Upgrade', currentResourceType: 'EbsVolume', recommendedResourceType: 'EbsVolume',
    currentSummary: 'gp2 · 1000 GB', recommendedSummary: 'gp3 · 1000 GB', resourceId: 'vol-0d2b8e4f6a1c3e597',
    resourceArn: ec2Arn('volume', 'vol-0d2b8e4f6a1c3e597'), region: 'us-east-1',
    monthlyCost: 100.00, monthlySavings: 20.00, effort: 'VeryLow', restartNeeded: false, rollbackPossible: true,
    tags: { Name: 'kafka-broker-03-data', Environment: 'production' },
    current: ebsDetails('gp2', 1000, 3000, 250, true, 100.00), recommended: ebsDetails('gp3', 1000, 3000, 125, true, 80.00),
  },
  {
    key: 'ec2-graviton-i-0abc1002', actionType: 'MigrateToGraviton', currentResourceType: 'Ec2Instance', recommendedResourceType: 'Ec2Instance',
    currentSummary: 'm5.xlarge', recommendedSummary: 'm7g.large', resourceId: 'i-0abc1002', resourceArn: ec2Arn('instance', 'i-0abc1002'), region: 'us-east-1',
    monthlyCost: 140.16, monthlySavings: 80.59, effort: 'High', restartNeeded: true, rollbackPossible: true,
    tags: { Name: 'prod-api-01', Environment: 'production', Team: 'api' },
    current: ec2Details('m5.xlarge', 140.16), recommended: ec2Details('m7g.large', 59.57),
  },
  {
    key: 'ecs-rightsize-prod-api-service', actionType: 'Rightsize', currentResourceType: 'EcsService', recommendedResourceType: 'EcsService',
    currentSummary: '2 vCPU · 4096 MB · 2 tasks', recommendedSummary: '1 vCPU · 2048 MB · 2 tasks', resourceId: 'prod-api-service',
    resourceArn: `arn:aws:ecs:us-east-1:${ACCOUNT}:service/prod-cluster/prod-api-service`, region: 'us-east-1',
    monthlyCost: 144.16, monthlySavings: 72.08, effort: 'Low', restartNeeded: true, rollbackPossible: true,
    tags: { Environment: 'production', Team: 'api' },
    current: {
      'ecsService.configuration.compute.vCpu': '2.0', 'ecsService.configuration.compute.memorySizeInMB': '4096',
      'ecsService.configuration.compute.architecture': 'x86_64', ...pricing('ecsService', 144.16),
    },
    recommended: {
      'ecsService.configuration.compute.vCpu': '1.0', 'ecsService.configuration.compute.memorySizeInMB': '2048',
      'ecsService.configuration.compute.architecture': 'x86_64', ...pricing('ecsService', 72.08),
    },
  },
  {
    key: 'lambda-rightsize-image-resizer', actionType: 'Rightsize', currentResourceType: 'LambdaFunction', recommendedResourceType: 'LambdaFunction',
    currentSummary: '3008 MB', recommendedSummary: '1536 MB', resourceId: 'image-resizer',
    resourceArn: `arn:aws:lambda:us-east-1:${ACCOUNT}:function:image-resizer`, region: 'us-east-1',
    monthlyCost: 118.40, monthlySavings: 56.30, effort: 'VeryLow', restartNeeded: false, rollbackPossible: true,
    tags: { Team: 'media' },
    current: lambdaDetails(3008, 118.40), recommended: lambdaDetails(1536, 62.10),
  },
  {
    key: 'ec2-stop-i-0abc1003', actionType: 'Stop', currentResourceType: 'Ec2Instance', recommendedResourceType: 'Ec2Instance',
    currentSummary: 't3.medium', recommendedSummary: null, resourceId: 'i-0abc1003', resourceArn: ec2Arn('instance', 'i-0abc1003'), region: 'us-east-1',
    monthlyCost: 30.37, monthlySavings: 30.37, effort: 'Low', restartNeeded: false, rollbackPossible: true,
    tags: { Name: 'prod-idle-01', Environment: 'production' },
    current: ec2Details('t3.medium', 30.37), recommended: {},
  },
  {
    key: 'sp-compute-1yr', actionType: 'PurchaseSavingsPlans', currentResourceType: 'ComputeSavingsPlans', recommendedResourceType: 'ComputeSavingsPlans',
    currentSummary: null, recommendedSummary: '$1.202/hour', resourceId: ACCOUNT, resourceArn: null, region: null,
    monthlyCost: 1292.10, monthlySavings: 376.00, effort: 'VeryLow', restartNeeded: false, rollbackPossible: false, tags: {},
    current: {},
    // The same plan the Savings Plans tab recommends for its default filters.
    recommended: spPurchaseDetails('computeSavingsPlans',
      { accountScope: 'Payer', term: 'OneYear', paymentOption: 'NoUpfront', hourlyCommitment: '1.202' }, 1292.10, 877.34, 376.00),
  },
  {
    key: 'sp-ec2-m5-us-east-1', actionType: 'PurchaseSavingsPlans', currentResourceType: 'Ec2InstanceSavingsPlans', recommendedResourceType: 'Ec2InstanceSavingsPlans',
    currentSummary: null, recommendedSummary: '$0.397/hour · m5 · us-east-1', resourceId: ACCOUNT, resourceArn: null, region: 'us-east-1',
    monthlyCost: 452.60, monthlySavings: 149.27, effort: 'VeryLow', restartNeeded: false, rollbackPossible: false, tags: {},
    current: {},
    recommended: spPurchaseDetails('ec2InstanceSavingsPlans',
      { accountScope: 'Payer', term: 'OneYear', paymentOption: 'NoUpfront', hourlyCommitment: '0.397', instanceFamily: 'm5', savingsPlansRegion: 'us-east-1' },
      452.60, 289.75, 149.27),
  },
  {
    key: 'ri-elasticache-cache.r6g.large', actionType: 'PurchaseReservedInstances', currentResourceType: 'ElastiCacheReservedInstances', recommendedResourceType: 'ElastiCacheReservedInstances',
    currentSummary: null, recommendedSummary: '3 × cache.r6g.large (Redis)', resourceId: ACCOUNT, resourceArn: null, region: 'us-east-1',
    monthlyCost: 451.14, monthlySavings: 139.85, effort: 'VeryLow', restartNeeded: false, rollbackPossible: false, tags: {},
    current: {},
    recommended: riPurchaseDetails('elastiCacheReservedInstances',
      { accountScope: 'Payer', term: 'OneYear', paymentOption: 'NoUpfront', instanceType: 'cache.r6g.large', numberOfInstancesToPurchase: '3' },
      451.14, 139.85),
  },
  {
    key: 'ri-rds-db.r6g.large', actionType: 'PurchaseReservedInstances', currentResourceType: 'RdsReservedInstances', recommendedResourceType: 'RdsReservedInstances',
    currentSummary: null, recommendedSummary: '2 × db.r6g.large (PostgreSQL)', resourceId: ACCOUNT, resourceArn: null, region: 'us-east-1',
    monthlyCost: 328.50, monthlySavings: 97.76, effort: 'VeryLow', restartNeeded: false, rollbackPossible: false, tags: {},
    current: {},
    recommended: riPurchaseDetails('rdsReservedInstances',
      { accountScope: 'Payer', term: 'OneYear', paymentOption: 'NoUpfront', instanceType: 'db.r6g.large', databaseEngine: 'PostgreSQL', deploymentOption: 'Single-AZ', numberOfInstancesToPurchase: '2' },
      328.50, 97.76),
  },
];

/** An opaque id in the Hub's style. Base64, so the page has to URL-encode it in the detail path. */
const cohId = (key: string) => btoa(`${ACCOUNT}_${key}`);

const cohLastRefresh = () => new Date(Date.now() - 7 * 3_600_000).toISOString().replace(/\.\d{3}Z$/, 'Z');

const toCoh = (s: CohSeed): CohRecommendation => ({
  recommendationId: cohId(s.key),
  accountId: ACCOUNT,
  actionType: s.actionType,
  currentResourceType: s.currentResourceType,
  currentResourceSummary: s.currentSummary,
  recommendedResourceType: s.recommendedResourceType,
  recommendedResourceSummary: s.recommendedSummary,
  resourceArn: s.resourceArn,
  resourceId: s.resourceId,
  region: s.region,
  estimatedMonthlySavings: s.monthlySavings,
  estimatedSavingsPercentage: round2((s.monthlySavings / s.monthlyCost) * 100),
  estimatedMonthlyCost: s.monthlyCost,
  implementationEffort: s.effort,
  restartNeeded: s.restartNeeded,
  rollbackPossible: s.rollbackPossible,
  currencyCode: 'USD',
  lastRefreshTimestamp: cohLastRefresh(),
  tags: s.tags,
});

/** The Hub's list, savings-descending as the backend returns it. */
export const demoCohRecommendations: CohRecommendation[] = COH_SEEDS.map(toCoh).sort(
  (a, b) => (b.estimatedMonthlySavings ?? 0) - (a.estimatedMonthlySavings ?? 0),
);

/** One recommendation's drill-down. The detail call does not return the two summaries. */
export function demoCohRecommendationDetail(recommendationId: string): CohRecommendationDetail | null {
  const seed = COH_SEEDS.find((s) => cohId(s.key) === recommendationId);
  if (!seed) return null;
  const isPurchase = seed.actionType.startsWith('Purchase');
  return {
    ...toCoh(seed),
    currentResourceSummary: null,
    recommendedResourceSummary: null,
    currentResourceDetails: seed.current,
    recommendedResourceDetails: seed.recommended,
    recommendationLookbackPeriodInDays: isPurchase ? 30 : 14,
    costCalculationLookbackPeriodInDays: 30,
    estimatedSavingsOverCostCalculationLookbackPeriod: round2((seed.monthlySavings * 30) / (HOURS_PER_MONTH / 24)),
  };
}

// ─── /api/xamops/reservations — the Overview & Inventory tab ──────────────────
// EC2 Reserved Instances and Savings Plans in the backend DTO shapes. Two RIs and one plan end
// within 60 days of today, so the inventory always shows its Expiring Soon state.

type DemoReservation = ReservationInventoryItem & { duration: number; utilizationMeasured: boolean };
type DemoSavingsPlan = SavingsPlan & { savingsPlanArn: string; description: string; upfrontCost: string; currency: string };

interface RiSeed {
  id: string;
  instanceType: string;
  count: number;
  /** Set for an AZ-scoped reservation; regional ones report no zone. */
  az?: string;
  offeringType: 'No Upfront' | 'Partial Upfront' | 'All Upfront';
  years: 1 | 3;
  daysLeft: number;
  utilization: number;
}

const RI_SEEDS: RiSeed[] = [
  { id: '9f3c2a71-4b8e-4d2a-a6f1-2c7e5b9d0a13', instanceType: 'm5.large',   count: 6, offeringType: 'No Upfront',      years: 1, daysLeft: 41,  utilization: 96.2 },
  { id: 'b2d84e60-7a1c-4f95-8e3b-61c0d2f7a948', instanceType: 'm5.xlarge',  count: 4, offeringType: 'Partial Upfront', years: 3, daysLeft: 395, utilization: 91.4 },
  { id: 'c7e1f9a2-3d5b-4c86-9a0e-4b8f2d6c1e57', instanceType: 'r5.2xlarge', count: 2, offeringType: 'All Upfront',     years: 1, daysLeft: 152, utilization: 99.1, az: 'us-east-1a' },
  { id: 'd4a6b8c0-2e1f-4a73-b5d9-7c3e9f1a0b62', instanceType: 'c5.2xlarge', count: 3, offeringType: 'No Upfront',      years: 1, daysLeft: 245, utilization: 78.6 },
  { id: 'e8f0a2c4-6b3d-4e19-8c7a-5d1f3b9e2a04', instanceType: 't3.large',   count: 8, offeringType: 'No Upfront',      years: 1, daysLeft: 165, utilization: 64.3 },
  { id: 'f1b3d5e7-9a2c-4b68-a0e4-3c6f8d2b1a95', instanceType: 'm5.large',   count: 2, offeringType: 'Partial Upfront', years: 1, daysLeft: 305, utilization: 88.0, az: 'eu-west-1b' },
  { id: '0a2c4e6f-8b1d-4c3a-9e5f-7b2d4f6a8c10', instanceType: 'c5.xlarge',  count: 4, offeringType: 'No Upfront',      years: 3, daysLeft: 695, utilization: 82.5 },
  { id: '1b3d5f7a-9c2e-4d4b-8f6a-0c3e5a7b9d21', instanceType: 'r5.large',   count: 2, offeringType: 'All Upfront',     years: 3, daysLeft: 19,  utilization: 93.8 },
];

interface SpSeed {
  id: string;
  type: 'Compute' | 'EC2Instance' | 'SageMaker';
  region: string | null;
  paymentOption: 'No Upfront' | 'Partial Upfront' | 'All Upfront';
  years: 1 | 3;
  /** Hourly commitment, USD. */
  commitment: number;
  daysLeft: number;
  utilization: number;
  /** Net savings over the last 30 days, USD. */
  netSavings: number;
}

const SP_SEEDS: SpSeed[] = [
  { id: 'a7c2e91f-3b5d-4f08-9e6a-1d4b8c2f7e30', type: 'Compute',     region: null,        paymentOption: 'No Upfront',      years: 3, commitment: 1.25, daysLeft: 675, utilization: 97.8, netSavings: 468.20 },
  { id: 'b8d3fa20-4c6e-4019-8f7b-2e5c9d3a8f41', type: 'EC2Instance', region: 'us-east-1', paymentOption: 'Partial Upfront', years: 1, commitment: 0.40, daysLeft: 85,  utilization: 94.6, netSavings: 96.80 },
  { id: 'c9e40b31-5d7f-4a2a-9a8c-3f6dae4b9052', type: 'Compute',     region: null,        paymentOption: 'All Upfront',     years: 1, commitment: 0.60, daysLeft: 35,  utilization: 88.9, netSavings: 142.10 },
  { id: 'd0f51c42-6e8a-4b3b-8b9d-4a7ebf5ca163', type: 'SageMaker',   region: null,        paymentOption: 'No Upfront',      years: 1, commitment: 0.35, daysLeft: 275, utilization: 72.4, netSavings: 38.60 },
];

const SP_LABEL: Record<SpSeed['type'], string> = { Compute: 'Compute', EC2Instance: 'EC2 Instance', SageMaker: 'SageMaker' };

/** Midnight UTC `days` from now. */
const dayOffset = (now: Date, days: number) =>
  new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth(), now.getUTCDate() + days));

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/**
 * 30-day utilization and coverage, and the last six months that led to them. Utilization is the
 * inventory's average weighted by normalized units (large = 4, xlarge = 8, 2xlarge = 16).
 */
const RESERVATION_ANALYSIS = { utilizationPercentage: 84.9, coveragePercentage: 68.9 };
const UTILIZATION_TREND = [77.2, 79.5, 81.8, 83.0, 84.1, 84.9];
const COVERAGE_TREND = [58.2, 61.0, 63.7, 65.1, 67.4, 68.9];

export function demoReservationData(now: Date = new Date()) {
  const inventory: DemoReservation[] = RI_SEEDS.map((s) => {
    const end = dayOffset(now, s.daysLeft);
    return {
      reservationId: s.id,
      offeringType: s.offeringType,
      instanceType: s.instanceType,
      scope: s.az ? 'Availability Zone' : 'Region',
      ...(s.az ? { availabilityZone: s.az } : {}),
      duration: s.years * 31_536_000,
      start: dayOffset(now, s.daysLeft - s.years * 365).toISOString(),
      end: end.toISOString(),
      instanceCount: s.count,
      state: 'active',
      utilizationPercentage: s.utilization,
      utilizationMeasured: true,
    };
  });

  const savingsPlans: DemoSavingsPlan[] = SP_SEEDS.map((s) => {
    const upfrontShare = s.paymentOption === 'All Upfront' ? 1 : s.paymentOption === 'Partial Upfront' ? 0.5 : 0;
    const used = s.commitment * (s.utilization / 100);
    return {
      savingsPlanId: s.id,
      savingsPlanArn: `arn:aws:savingsplans::${ACCOUNT}:savingsplan/${s.id}`,
      description: `${s.years} year ${s.paymentOption} ${SP_LABEL[s.type]} Savings Plan`,
      state: 'active',
      type: s.type,
      paymentOption: s.paymentOption,
      start: dayOffset(now, s.daysLeft - s.years * 365).toISOString(),
      end: dayOffset(now, s.daysLeft).toISOString(),
      ...(s.region ? { region: s.region } : {}),
      commitment: `${s.commitment.toFixed(3)}/hr`,
      upfrontCost: (s.commitment * 8760 * s.years * upfrontShare).toFixed(2),
      currency: 'USD',
      utilizationPercentage: s.utilization,
      usedCommitment: used.toFixed(4),
      unusedCommitment: (s.commitment - used).toFixed(4),
      netSavings: s.netSavings.toFixed(2),
    };
  });

  const labels = UTILIZATION_TREND.map((_, i) => {
    const d = new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() - (UTILIZATION_TREND.length - 1 - i), 1));
    return `${MONTHS[d.getUTCMonth()]} ${d.getUTCFullYear()}`;
  });

  return {
    analysis: RESERVATION_ANALYSIS,
    historicalData: { labels, utilizationPercentages: UTILIZATION_TREND, coveragePercentages: COVERAGE_TREND },
    inventory,
    savingsPlans,
    // Bundled for the default filters, as the backend does; the tab refetches for its own.
    purchaseRecommendations: demoRiPurchaseRecommendations({}),
    savingsPlanRecommendations: demoSpPurchaseRecommendations({}),
  };
}

// ─── /api/xamops/reservations/recommendations — RI purchase recommendations ───
// The table refetches whenever a filter changes, so the rows follow the filters the way Cost
// Explorer's would: longer terms and more upfront raise the discount, Convertible lowers it, and
// the lookback window moves the steady-state counts. Offering class applies to EC2 only, and RDS
// sells no 3-year No Upfront reservation, so those rows drop out for that combination.

type Term = 'ONE_YEAR' | 'THREE_YEARS';
type Payment = 'NO_UPFRONT' | 'PARTIAL_UPFRONT' | 'ALL_UPFRONT';
type Lookback = 'SEVEN_DAYS' | 'THIRTY_DAYS' | 'SIXTY_DAYS';

const pick = <T extends string>(value: string | undefined, allowed: readonly T[], fallback: T): T =>
  (allowed as readonly string[]).includes(value ?? '') ? (value as T) : fallback;

const TERMS = ['ONE_YEAR', 'THREE_YEARS'] as const;
const PAYMENTS = ['NO_UPFRONT', 'PARTIAL_UPFRONT', 'ALL_UPFRONT'] as const;
const LOOKBACKS = ['SEVEN_DAYS', 'THIRTY_DAYS', 'SIXTY_DAYS'] as const;

/** Recent usage runs a little above the 30-day average and the 60-day average a little below. */
const LOOKBACK_SCALE: Record<Lookback, number> = { SEVEN_DAYS: 1.15, THIRTY_DAYS: 1, SIXTY_DAYS: 0.85 };

/** Discount against on-demand for an EC2 reservation. */
const RI_DISCOUNT: Record<'STANDARD' | 'CONVERTIBLE', Record<Term, Record<Payment, number>>> = {
  STANDARD: {
    ONE_YEAR: { NO_UPFRONT: 0.31, PARTIAL_UPFRONT: 0.35, ALL_UPFRONT: 0.37 },
    THREE_YEARS: { NO_UPFRONT: 0.5, PARTIAL_UPFRONT: 0.56, ALL_UPFRONT: 0.59 },
  },
  CONVERTIBLE: {
    ONE_YEAR: { NO_UPFRONT: 0.21, PARTIAL_UPFRONT: 0.24, ALL_UPFRONT: 0.26 },
    THREE_YEARS: { NO_UPFRONT: 0.4, PARTIAL_UPFRONT: 0.46, ALL_UPFRONT: 0.49 },
  },
};

interface RiCandidate {
  service: 'EC2' | 'RDS' | 'ElastiCache';
  family: string;
  instanceType: string;
  region: string;
  platform: string;
  tenancy: string;
  /** Instances in steady use over the 30-day window. */
  count: number;
  /** On-demand cost of one instance per month. */
  unitMonthly: number;
  /** Normalized units per instance (large = 4, xlarge = 8, 2xlarge = 16). */
  units: number;
  /** Windows license hours are not discounted, so its reservation saves less. */
  discountScale: number;
  sizeFlex: boolean;
}

const RI_CANDIDATES: RiCandidate[] = [
  { service: 'EC2', family: 'c5',  instanceType: 'c5.2xlarge', region: 'us-east-1',  platform: 'Linux/UNIX', tenancy: 'Shared', count: 3, unitMonthly: 248.20, units: 16, discountScale: 1, sizeFlex: true },
  { service: 'EC2', family: 'm5',  instanceType: 'm5.xlarge',  region: 'us-east-1',  platform: 'Linux/UNIX', tenancy: 'Shared', count: 4, unitMonthly: 140.16, units: 8,  discountScale: 1, sizeFlex: true },
  { service: 'EC2', family: 'r5',  instanceType: 'r5.xlarge',  region: 'eu-west-1',  platform: 'Linux/UNIX', tenancy: 'Shared', count: 2, unitMonthly: 205.86, units: 8,  discountScale: 1, sizeFlex: true },
  { service: 'EC2', family: 't3',  instanceType: 't3.large',   region: 'ap-south-1', platform: 'Linux/UNIX', tenancy: 'Shared', count: 6, unitMonthly: 65.41,  units: 4,  discountScale: 1, sizeFlex: true },
  { service: 'EC2', family: 'm6i', instanceType: 'm6i.large',  region: 'us-east-1',  platform: 'Windows',    tenancy: 'Shared', count: 2, unitMonthly: 137.24, units: 4,  discountScale: 0.62, sizeFlex: false },
  { service: 'RDS', family: 'db.m6g', instanceType: 'db.m6g.xlarge', region: 'eu-west-1', platform: 'MySQL',      tenancy: 'Multi-AZ',  count: 1, unitMonthly: 490.56, units: 16, discountScale: 0.96, sizeFlex: true },
  { service: 'RDS', family: 'db.r6g', instanceType: 'db.r6g.large',  region: 'us-east-1', platform: 'PostgreSQL', tenancy: 'Single-AZ', count: 2, unitMonthly: 164.25, units: 4,  discountScale: 0.96, sizeFlex: true },
  { service: 'ElastiCache', family: 'cache.r6g', instanceType: 'cache.r6g.large', region: 'us-east-1', platform: 'Redis', tenancy: 'N/A', count: 3, unitMonthly: 150.38, units: 4, discountScale: 1, sizeFlex: true },
];

export interface RiFilterParams {
  term?: string;
  paymentOption?: string;
  lookback?: string;
  offeringClass?: string;
}

export function demoRiPurchaseRecommendations(filters: RiFilterParams): PurchaseRecommendation[] {
  const term = pick(filters.term, TERMS, 'ONE_YEAR');
  const payment = pick(filters.paymentOption, PAYMENTS, 'NO_UPFRONT');
  const lookback = pick(filters.lookback, LOOKBACKS, 'THIRTY_DAYS');
  const offeringClass = pick(filters.offeringClass, ['STANDARD', 'CONVERTIBLE'] as const, 'STANDARD');

  return RI_CANDIDATES
    .filter((c) => !(c.service === 'RDS' && term === 'THREE_YEARS' && payment === 'NO_UPFRONT'))
    .map((c) => {
      const cls = c.service === 'EC2' ? offeringClass : 'STANDARD';
      const count = Math.max(1, Math.round(c.count * LOOKBACK_SCALE[lookback]));
      const onDemand = round2(count * c.unitMonthly);
      const savings = round2(onDemand * RI_DISCOUNT[cls][term][payment] * c.discountScale);
      return {
        instanceFamily: c.family,
        recommendedInstances: String(count),
        recommendedUnits: String(count * c.units),
        minimumUnits: String(Math.max(1, count - 1)),
        monthlySavings: javaDouble(savings),
        onDemandCost: javaDouble(onDemand),
        estimatedMonthlyCost: javaDouble(onDemand - savings),
        term,
        instanceType: c.instanceType,
        region: c.region,
        platform: c.platform,
        tenancy: c.tenancy,
        generation: 'Current',
        sizeFlex: c.sizeFlex,
      };
    });
}

// ─── /api/xamops/reservations/sp-recommendations — Savings Plans recommendations
// One response per plan type, as Cost Explorer answers: Compute and SageMaker plans have no
// region or family, EC2 Instance plans have one row per family and region. The commitment covers
// 97% of the average on-demand spend, and the saving is the plan's discount on that share.

type SpType = 'COMPUTE_SP' | 'EC2_INSTANCE_SP' | 'SAGEMAKER_SP';

type DemoSpRecommendation = Omit<SavingsPlanRecommendation, 'region' | 'instanceFamily'> & {
  region: string | null;
  instanceFamily: string | null;
};

const SP_DISCOUNT: Record<SpType, Record<Term, Record<Payment, number>>> = {
  COMPUTE_SP: {
    ONE_YEAR: { NO_UPFRONT: 0.3, PARTIAL_UPFRONT: 0.33, ALL_UPFRONT: 0.35 },
    THREE_YEARS: { NO_UPFRONT: 0.48, PARTIAL_UPFRONT: 0.52, ALL_UPFRONT: 0.54 },
  },
  EC2_INSTANCE_SP: {
    ONE_YEAR: { NO_UPFRONT: 0.34, PARTIAL_UPFRONT: 0.37, ALL_UPFRONT: 0.39 },
    THREE_YEARS: { NO_UPFRONT: 0.55, PARTIAL_UPFRONT: 0.59, ALL_UPFRONT: 0.61 },
  },
  SAGEMAKER_SP: {
    ONE_YEAR: { NO_UPFRONT: 0.22, PARTIAL_UPFRONT: 0.25, ALL_UPFRONT: 0.27 },
    THREE_YEARS: { NO_UPFRONT: 0.45, PARTIAL_UPFRONT: 0.48, ALL_UPFRONT: 0.5 },
  },
};

/** Average on-demand spend per hour each plan type could cover over the 30-day window. */
const SP_USAGE: Record<SpType, { region: string | null; family: string | null; hourly: number }[]> = {
  COMPUTE_SP: [{ region: null, family: null, hourly: 1.77 }],
  EC2_INSTANCE_SP: [
    { region: 'us-east-1', family: 'm5', hourly: 0.62 },
    { region: 'us-east-1', family: 'c5', hourly: 0.51 },
    { region: 'eu-west-1', family: 'r5', hourly: 0.56 },
    { region: 'ap-south-1', family: 't3', hourly: 0.54 },
  ],
  SAGEMAKER_SP: [{ region: null, family: null, hourly: 0.42 }],
};

const STEADY_SHARE = 0.97;

export interface SpFilterParams {
  spType?: string;
  term?: string;
  paymentOption?: string;
  lookback?: string;
}

export function demoSpPurchaseRecommendations(filters: SpFilterParams): DemoSpRecommendation[] {
  const spType = pick(filters.spType, ['COMPUTE_SP', 'EC2_INSTANCE_SP', 'SAGEMAKER_SP'] as const, 'COMPUTE_SP');
  const term = pick(filters.term, TERMS, 'ONE_YEAR');
  const payment = pick(filters.paymentOption, PAYMENTS, 'NO_UPFRONT');
  const lookback = pick(filters.lookback, LOOKBACKS, 'THIRTY_DAYS');
  const discount = SP_DISCOUNT[spType][term][payment];
  const years = term === 'THREE_YEARS' ? 3 : 1;
  const upfrontShare = payment === 'ALL_UPFRONT' ? 1 : payment === 'PARTIAL_UPFRONT' ? 0.5 : 0;

  return SP_USAGE[spType].map((u) => {
    const hourly = u.hourly * LOOKBACK_SCALE[lookback];
    const covered = hourly * STEADY_SHARE;
    const commitment = covered * (1 - discount);
    const savings = covered * discount * HOURS_PER_MONTH;
    return {
      savingsPlanType: spType,
      region: u.region,
      instanceFamily: u.family,
      recommendedCommitment: commitment.toFixed(3),
      upfrontCost: (commitment * 8760 * years * upfrontShare).toFixed(2),
      estimatedMonthlyCost: (commitment * HOURS_PER_MONTH).toFixed(2),
      estimatedMonthlySavings: savings.toFixed(2),
      estimatedSavingsPercentage: ((savings / (hourly * HOURS_PER_MONTH)) * 100).toFixed(1),
      currentAverageHourlyOnDemandSpend: hourly.toFixed(2),
    };
  });
}
