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
/** The settings the group runs with, in plain words with a help line each. A row with no value is not shown. */
export function awsSettingsRows(detail: GroupDetail): Row[] {
  const g = detail.group;
  const c = (detail.currentConfig ?? {}) as Record<string, unknown>;
  const dist = (c.instancesDistribution ?? {}) as Record<string, unknown>;
  const overrides = Array.isArray(c.overrides) ? c.overrides.map(String) : null;
  const rows: Row[] = [];
  if (g.location) rows.push({ key: 'region', label: 'Region', value: g.location, help: 'Where the group runs in AWS.' });
  const base = dist.onDemandBaseCapacity;
  if (base !== undefined && base !== null) {
    rows.push({ key: 'base', label: 'Always On-Demand', value: `${base} ${Number(base) === 1 ? 'instance' : 'instances'}`, help: 'Instances that always stay On-Demand, so the group keeps running if Spot runs out.' });
  }
  if (g.min !== null || g.desired !== null || g.max !== null) {
    rows.push({ key: 'size', label: 'Size (min / desired / max)', value: `${g.min ?? '--'} / ${g.desired ?? '--'} / ${g.max ?? '--'}`, help: 'Set in AWS. XamOps never changes these.' });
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
  }
  if (!(overrides && overrides.length > 0) && g.instanceType) {
    rows.push({ key: 'type', label: 'Instance type', value: g.instanceType, help: 'The type the group launches today.' });
  }
  const strategy = str(dist.spotAllocationStrategy);
  if (strategy) {
    rows.push({ key: 'strategy', label: 'Spot choice', value: STRATEGY[strategy] ?? strategy, help: 'How AWS picks the Spot pool a new instance launches from.' });
  }
  if (c.capacityRebalance !== undefined && c.capacityRebalance !== null) {
    rows.push({ key: 'rebalance', label: 'Replace early on AWS warning', value: c.capacityRebalance ? 'On' : 'Off', help: 'When on, XamOps starts a replacement as soon as AWS warns an instance is at risk, before it is taken back.' });
  }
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
  const c = (detail.currentConfig ?? {}) as Record<string, unknown>;
  const unread = !c.overrides && !c.instancesDistribution && c.capacityRebalance === undefined;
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
    {unread && <p className={`mt-3 text-[12px] ${MUTED}`} data-testid="settings-unread">XamOps has not read the instance types, Spot choice or rebalance setting for this group. They show once a plan reads them.</p>}
    </>
  );
};
export default SettingsTab;
