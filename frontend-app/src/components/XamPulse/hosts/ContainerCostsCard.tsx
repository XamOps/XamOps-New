import React from 'react';
import { Link } from 'react-router-dom';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerCostRow, XpContainerCosts } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulseContainerPath } from '../../../constants/xampulseTabs';
import { formatBytes, NO_DATA } from '../../../utils/xampulse/format';

/** Dollars to the cent, so the rows visibly add up to the instance's price. */
export const usdCents = (v: number | null | undefined): string =>
  (v == null || !Number.isFinite(v) ? NO_DATA : v.toLocaleString('en-US', { style: 'currency', currency: 'USD', minimumFractionDigits: 2, maximumFractionDigits: 2 }));
const pct1 = (v: number | null | undefined): string => (v == null ? NO_DATA : `${v.toFixed(v > 0 && v < 10 ? 1 : 0)}%`);
/** Shares keep their decimal, so the column visibly adds up to 100%. */
const share1 = (v: number | null | undefined): string => (v == null ? NO_DATA : `${v.toFixed(1)}%`);
const vcpu = (v: number | null | undefined): string => (v == null ? NO_DATA : `${v < 0.1 && v > 0 ? v.toFixed(3) : v.toFixed(2)} vCPU`);

type Kind = 'container' | 'others' | 'rest';

const Row: React.FC<{ r: XpContainerCostRow; kind: Kind; href?: string; priced: boolean }> = ({ r, kind, href, priced }) => (
  <tr className={kind === 'container' ? undefined : 'xp-cc-row--rest'}>
    <td>
      {href ? <Link to={href}>{r.name}</Link> : <span>{r.name}</span>}
      {kind === 'rest' && <span className="xp-cc-sub">The kernel, the agent, programs outside Docker, and capacity nobody used</span>}
    </td>
    <td className="xp-num">
      {kind !== 'rest' && <span className="xp-mono">{vcpu(r.cores)}</span>}
      <span className={kind === 'rest' ? 'xp-mono' : 'xp-cc-sub xp-mono'}>{pct1(r.cpuPct)}</span>
    </td>
    <td className="xp-num">
      {kind !== 'rest' && <span className="xp-mono">{r.memoryBytes != null ? formatBytes(r.memoryBytes) : NO_DATA}</span>}
      <span className={kind === 'rest' ? 'xp-mono' : 'xp-cc-sub xp-mono'}>{pct1(r.memPct)}</span>
    </td>
    <td className="xp-num">
      <span className="xp-cc-share">
        {r.sharePct != null && (
          <span className="xp-cc-meter" aria-hidden="true"><i style={{ width: `${Math.max(0, Math.min(100, r.sharePct))}%` }} /></span>
        )}
        <span className="xp-mono">{share1(r.sharePct)}</span>
      </span>
    </td>
    {priced && <td className="xp-num xp-mono">{usdCents(r.monthlyUsd)}</td>}
  </tr>
);

/**
 * "What does each container cost?" The instance's price split over its containers the way OpenCost splits a node:
 * the price is divided between its vCPUs and its memory at OpenCost's default rates, and each container pays its
 * average share of both over the range. What no container used is a row of its own, so the rows add up to the price.
 * A host that ran no containers in the range shows nothing.
 */
export const ContainerCostsCard: React.FC<{ q: UseQueryResult<XpContainerCosts, XpApiError>; accountId: number; instanceId: string }> = ({ q, accountId, instanceId }) => {
  const ctx = useViewContext();
  const title = 'Cost per container';
  if (q.isLoading) return <SkeletonBlock height={90} label="Splitting the price over its containers" />;
  if (q.error) return <Card title={title} id="xp-ccost"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const c = q.data;
  if (!c || c.containers.length === 0) return null;
  const priced = c.monthlyUsd != null;
  const size = [c.instanceType, c.vcpus != null ? `${c.vcpus} vCPU` : null, c.memoryGiB != null ? `${c.memoryGiB} GiB` : null].filter(Boolean).join(' · ');
  return (
    <Card title={title} id="xp-ccost">
      <dl className="xp-depth-facts" style={{ margin: '0 0 10px' }}>
        <div><dt>Instance</dt><dd>{size || NO_DATA}</dd></div>
        <div title={c.priceBasis === 'SPOT_CURRENT' ? 'The current Spot price in its Availability Zone' : 'AWS on-demand list price'}>
          <dt>{c.priceBasis === 'SPOT_CURRENT' ? 'Spot price' : 'List price'}</dt>
          <dd className="xp-mono">{c.hourlyUsd != null ? `$${c.hourlyUsd.toFixed(4)}/h` : 'not stated'}</dd>
        </div>
        {priced && <div><dt>Per month</dt><dd className="xp-mono">{usdCents(c.monthlyUsd)}</dd></div>}
        {c.cpuWeight != null && (
          <div title="The share of the price that pays for its vCPUs; the rest pays for its memory (OpenCost's default rates)">
            <dt>Paid for CPU</dt><dd className="xp-mono">{Math.round(c.cpuWeight * 100)}%</dd>
          </div>
        )}
      </dl>
      <div className="xp-table-wrap">
        <table className="xp-table xp-table--compact xp-cc">
          <caption className="xp-sr">The instance's price split over its containers, biggest share first</caption>
          <thead>
            <tr>
              <th scope="col">Container</th>
              <th scope="col" className="xp-num" title="Its average CPU over the range, in vCPUs and as a share of the instance's">CPU (avg)</th>
              <th scope="col" className="xp-num" title="Its average memory in use (docker stats' MEM USAGE), and as a share of the instance's">Memory (avg)</th>
              <th scope="col" className="xp-num" title="Its share of the price: its CPU share weighted by the CPU part of the price, plus its memory share weighted by the rest">Share of price</th>
              {priced && <th scope="col" className="xp-num" title="That share of a month (730 hours) at this price">Per month</th>}
            </tr>
          </thead>
          <tbody>
            {c.containers.map((r) => (
              <Row key={r.name} r={r} kind="container" priced={priced} href={ctx.link(xamPulseContainerPath(instanceId, r.name, accountId))} />
            ))}
            {c.others && <Row r={c.others} kind="others" priced={priced} />}
            {c.rest && <Row r={c.rest} kind="rest" priced={priced} />}
          </tbody>
        </table>
      </div>
      {c.notes.length > 0 && <ul className="xp-backtest__notes" style={{ marginTop: 10 }}>{c.notes.map((n) => <li key={n}>{n}</li>)}</ul>}
    </Card>
  );
};

export default ContainerCostsCard;
