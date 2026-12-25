import React from 'react';
import type { GroupDetail } from '../../../api/autospottingApi';
import type { ProviderAdapter } from '../adapters/types';
import GcpConfigTab from './GcpConfigTab';
import { driftSentence } from './plainWords';
import { MUTED } from './theme';
const str = (v: unknown): string | null => (v === null || v === undefined || v === '' ? null : String(v));
const STRATEGY: Record<string, string> = {
  'price-capacity-optimized': 'Cheapest pools with the most spare capacity (recommended)',
  'capacity-optimized': 'Pools with the most spare capacity',
  'capacity-optimized-prioritized': 'Pools with the most spare capacity, in your order of preference',
  'lowest-price': 'Lowest price, even if capacity is thin',
};
interface Row {
  key: string;
  label: string;
  value: React.ReactNode;
  help: string;
}
const NA = 'Not available';
/** "$Default" / "$Latest" / "3" from DescribeAutoScalingGroups, in words. */
const versionText = (v: string | null): string | null => {
  if (!v) return null;
  if (v === '$Default') return 'default version';
  if (v === '$Latest') return 'latest version';
  return `version ${v}`;
};
const HEALTH: Record<string, string> = {
  EC2: 'EC2 status checks',
  ELB: 'Load balancer health checks',
  EBS: 'EBS volume checks',
  VPC_LATTICE: 'VPC Lattice health checks',
};
/**
 * The settings the group runs with in AWS, in plain words with a help line each. They come from the read-only
 * DescribeAutoScalingGroups data (launch template, mixed-instances policy, CapacityRebalance, health check,
 * instance maintenance policy), so they show for every group, managed or not. A value shows "Not available" only
 * when XamOps could not read it.
 */
export function awsSettingsRows(detail: GroupDetail): Row[] {
  const g = detail.group;
  const read = detail.currentConfig !== null && detail.currentConfig !== undefined;
  const c = (detail.currentConfig ?? {}) as Record<string, unknown>;
  const mixed = c.shape === 'MIXED_INSTANCES_POLICY' || (!!c.instancesDistribution && typeof c.instancesDistribution === 'object');
  const singleTemplate = c.shape === 'LAUNCH_TEMPLATE' && !mixed;
  const dist = (c.instancesDistribution ?? {}) as Record<string, unknown>;
  const overrides = Array.isArray(c.overrides) ? c.overrides.map(String) : null;
  const rows: Row[] = [];
  if (g.location) rows.push({ key: 'region', label: 'Region', value: g.location, help: 'Where the group runs in AWS.' });
  if (g.min !== null || g.desired !== null || g.max !== null) {
    rows.push({ key: 'size', label: 'Size (min / desired / max)', value: `${g.min ?? '--'} / ${g.desired ?? '--'} / ${g.max ?? '--'}`, help: 'Set in AWS. XamOps never changes these.' });
  }
  const lt = (c.launchTemplate ?? null) as Record<string, unknown> | null;
  const ltName = lt ? str(lt.name) ?? str(lt.id) : null;
  const lc = str(c.launchConfigurationName);
  rows.push({
    key: 'launch',
    label: lc && !ltName ? 'Launch configuration' : 'Launch template',
    value: ltName ? [ltName, versionText(str(lt?.version))].filter(Boolean).join(', ') : lc ?? NA,
    help: lc && !ltName
      ? 'An older AWS launch setup. AWS needs a launch template before a group can mix Spot and On-Demand.'
      : 'What each new instance starts from: the image, network and disk settings.',
  });
  rows.push({
    key: 'mix',
    label: 'Spot and On-Demand mix',
    value: mixed ? 'Set up (mixed instances policy)' : singleTemplate || lc ? 'Not set up. Every instance is On-Demand' : NA,
    help: 'A mixed instances policy is what lets AWS run part of the group on Spot.',
  });
  if (mixed) {
    const base = dist.onDemandBaseCapacity;
    rows.push({
      key: 'base',
      label: 'Always On-Demand',
      value: base !== undefined && base !== null ? `${base} ${Number(base) === 1 ? 'instance' : 'instances'}` : NA,
      help: 'Instances that always stay On-Demand, so the group keeps running if Spot runs out.',
    });
    const pct = dist.onDemandPercentageAboveBaseCapacity;
    if (pct !== undefined && pct !== null) {
      rows.push({ key: 'above', label: 'Above that', value: `${100 - Number(pct)}% Spot, ${Number(pct)}% On-Demand`, help: 'How the instances past the always-On-Demand ones are split.' });
    }
  }
  if (overrides && overrides.length > 0) {
    rows.push({
      key: 'types',
      label: 'Instance types',
      value: (
        <ul className="flex flex-wrap justify-end gap-1">
          {overrides.map(t => (
            <li key={t} className="rounded border border-neutral-200 bg-white px-1.5 py-0.5 font-mono text-[12px]">{t}</li>
          ))}
        </ul>
      ),
      help: 'The types XamOps can pick from. More types means fewer Spot shortages.',
    });
  } else {
    rows.push({ key: 'type', label: 'Instance type', value: g.instanceType ?? NA, help: 'The type the group launches today. One type means more Spot shortages.' });
  }
  const strategy = str(dist.spotAllocationStrategy);
  rows.push({
    key: 'strategy',
    label: 'Spot choice',
    value: strategy ? STRATEGY[strategy] ?? strategy : read && !mixed ? 'Not used, the group has no Spot mix' : NA,
    help: 'How AWS picks the Spot pool a new instance launches from.',
  });
  rows.push({
    key: 'rebalance',
    label: 'Replace early on AWS warning',
    value: typeof c.capacityRebalance === 'boolean' ? (c.capacityRebalance ? 'On' : 'Off') : NA,
    help: 'When on, AWS starts a replacement as soon as it warns a Spot instance is at risk, before it is taken back.',
  });
  const hc = str(c.healthCheckType);
  const grace = c.healthCheckGracePeriod;
  rows.push({
    key: 'health',
    label: 'Health check',
    value: hc ? `${HEALTH[hc] ?? hc}${grace !== undefined && grace !== null ? `, ${grace} s grace after launch` : ''}` : NA,
    help: 'How AWS decides an instance is unhealthy and replaces it.',
  });
  const mp = (c.instanceMaintenancePolicy ?? undefined) as Record<string, unknown> | null | undefined;
  const mpMin = mp ? mp.min ?? mp.minHealthyPercentage : null;
  const mpMax = mp ? mp.max ?? mp.maxHealthyPercentage : null;
  rows.push({
    key: 'maintenance',
    label: 'Replacement limits',
    value:
      mp === undefined
        ? NA
        : mpMin === null || mpMin === undefined
          ? 'Not set. AWS uses its default'
          : `Keeps at least ${mpMin}% healthy, up to ${mpMax ?? '--'}% while replacing`,
    help: 'The instance maintenance policy: how far AWS may go below or above the desired size while it replaces instances.',
  });
  return rows;
}
/** Drift shown as "what changed, when" (decision D4): in words from the drift code and its time. */
export function driftRow(detail: GroupDetail): Row | null {
  const g = detail.group;
  const view = g.stateView;
  const drifted = view?.pauseReason === 'DRIFT' || detail.driftStatus === 'DRIFT' || detail.driftStatus === 'MATERIAL' || detail.lastErrorCode === 'DRIFT';
  if (!drifted) return null;
  const t = detail.transitions.find(x => x.toState === 'PAUSED') ?? null;
  const code = t?.reasonCode ?? detail.lastErrorCode;
  return {
    key: 'drift',
    label: 'Edited outside XamOps',
    value: driftSentence(code, t?.occurredAt),
    help: 'XamOps stopped changing the group so it does not overwrite your edit. The before and after of each setting is shown when you review Re-apply or Keep.',
  };
}
const SettingsTab: React.FC<{
  detail: GroupDetail;
  adapter: ProviderAdapter;
  current?: Record<string, unknown> | null;
  onEditPolicy?: (kind: string, policyEdit: Record<string, unknown>) => void;
}> = ({ detail, adapter, current, onEditPolicy }) => {
  if (adapter.provider === 'GCP') {
    return (
      <div className="space-y-4 text-[13px]">
        <adapter.ConfigFields group={detail} current={current ?? detail.currentConfig ?? null} />
        {onEditPolicy && <GcpConfigTab detail={detail} current={current} onReview={onEditPolicy} />}
      </div>
    );
  }
  const rows = [...awsSettingsRows(detail), ...(driftRow(detail) ? [driftRow(detail) as Row] : [])];
  if (rows.length === 0) {
    return <p className={`text-[13px] ${MUTED}`}>XamOps has not read this group's settings yet. They show here once it has.</p>;
  }
  return (
    <>
    <p className={`mb-1 text-[12px] ${MUTED}`}>The group's current settings in AWS. This view only reads them.</p>
    <dl className="text-[13px]" data-testid="settings">
      {rows.map(r => (
        <div key={r.key} className="border-b border-neutral-100 py-3" data-testid={`setting-${r.key}`}>
          <div className="flex justify-between gap-4">
            <dt className="shrink-0 font-semibold text-neutral-900">{r.label}</dt>
            <dd className="min-w-0 break-words text-right [overflow-wrap:anywhere]">{r.value}</dd>
          </div>
          <p className={`mt-1 text-[12px] ${MUTED}`}>{r.help}</p>
        </div>
      ))}
    </dl>
    </>
  );
};
export default SettingsTab;
