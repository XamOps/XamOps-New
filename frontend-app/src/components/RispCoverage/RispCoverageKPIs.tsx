import React from 'react';
import { RispCoverageData } from '../../hooks/useRispCoverage';

/** The Respect RI/SP setting as the page holds it, edited or saved. */
export interface RispPolicy {
  respect: boolean;
  threshold: number;
}
interface RispCoverageKPIsProps {
  data: RispCoverageData;
  accountId: string | null;
  /** The account's name, shown in the first card; the AWS id is the fallback. */
  accountLabel?: string | null;
  /** The setting as shown now (before it is saved); the strategy card follows it. Unknown until loaded. */
  policy?: RispPolicy | null;
}
const RispCoverageKPIs: React.FC<RispCoverageKPIsProps> = ({ data, accountId, accountLabel, policy }) => {
  const formatTimeAgo = (dateString: string | null): string => {
    if (!dateString) return 'Never';

    const date = new Date(dateString);
    const now = new Date();
    const diffMs = now.getTime() - date.getTime();
    const diffHours = Math.floor(diffMs / (1000 * 60 * 60));

    if (diffHours < 1) return 'Just now';
    if (diffHours === 1) return '1 hour ago';
    if (diffHours < 24) return `${diffHours} hours ago`;

    const diffDays = Math.floor(diffHours / 24);
    if (diffDays === 1) return '1 day ago';
    return `${diffDays} days ago`;
  };

  const ri = data.totalRiUtilizationPercent;
  const sp = data.totalSpUtilizationPercent;
  const pct = (v: number | null): string => (v === null ? 'Not available' : `${v.toFixed(1)}%`);
  // Only an explicit "no commitments" hides the waste and strategy cards; unknown keeps them off too, because a
  // waste or strategy figure with nothing behind it is exactly the contradiction this page used to show.
  const known = data.hasCommitments === true;
  const riValue = data.hasRi === false ? 'None' : pct(ri);
  const spValue = data.hasSp === false ? 'None' : pct(sp);
  const riNote = data.hasRi === false ? 'No Reserved Instances' : 'Coverage, last 30 days';
  const spNote = data.hasSp === false ? 'No Savings Plans' : 'Coverage, last 30 days';
  const unusedRi = data.riUtilizationPercent === null || data.riUtilizationPercent === undefined ? null : 100 - data.riUtilizationPercent;
  const showWaste = known && data.hasRi !== false && unusedRi !== null;
  // The strategy follows the toggle as set on the page; it mirrors the rule applied when Spot is enabled (the average
  // of the RI and SP figures against the threshold).
  const average = ((ri ?? 0) + (sp ?? 0)) / 2;
  const respect = policy?.respect ?? false;
  const threshold = policy?.threshold ?? 90;
  const shouldUseSpot = !respect || average >= threshold;
  const strategyText = !respect
    ? 'Respect RI/SP is off. Spot is used whatever your commitments cover.'
    : shouldUseSpot
      ? `Respect RI/SP is on at ${threshold}%. Your RI and SP figures average ${average.toFixed(1)}%, at or above it, so Spot is used.`
      : `Respect RI/SP is on at ${threshold}%. Your RI and SP figures average ${average.toFixed(1)}%, below it, so On-Demand is used to protect your commitments.`;
  const label = 'text-[12px] font-medium text-neutral-600';
  const value = 'font-[\'Barlow_Condensed\',sans-serif] text-[28px] font-semibold leading-none tabular-nums text-neutral-900';
  const cell = 'min-w-0 px-5 py-4';
  return (
    <section aria-label="Commitment coverage" className="grid grid-cols-1 divide-neutral-100 rounded-lg border border-neutral-200 bg-white md:grid-cols-2 md:divide-x lg:grid-cols-4">
      <div className={cell}>
        <p className={label}>Last checked</p>
        <p className={`mt-2 ${value}`}>{formatTimeAgo(data.collectedAt)}</p>
        <p className="mt-1 text-[12px] text-neutral-600">Account: {accountLabel || accountId || 'Not selected'}</p>
      </div>
      <div className={cell}>
        <p className={label}>RI coverage</p>
        <p className={`mt-2 ${value}`}>{riValue}</p>
        <p className="mt-1 text-[12px] text-neutral-600">{riNote}</p>
      </div>
      <div className={cell}>
        <p className={label}>SP coverage</p>
        <p className={`mt-2 ${value}`}>{spValue}</p>
        <p className="mt-1 text-[12px] text-neutral-600">{spNote}</p>
      </div>
      {showWaste && (
        <div className={cell}>
          <p className={label}>Commitment Waste</p>
          <p className={`mt-2 ${value}`}>{`${(unusedRi as number).toFixed(1)}%`}</p>
          <p className="mt-1 text-[12px] text-neutral-600">Unused RIs</p>
          <div className="mt-2 h-1 w-full rounded-sm bg-neutral-200">
            <div className="h-1 rounded-sm bg-neutral-900" style={{ width: `${Math.min(unusedRi ?? 0, 100)}%` }} />
          </div>
        </div>
      )}
      {known && (
        <div className={`${cell} md:col-span-2 lg:col-span-4 lg:border-t lg:border-neutral-100`}>
          <p className={label}>AutoSpotting Strategy</p>
          <p className="mt-2 text-[15px] font-semibold text-neutral-900">{shouldUseSpot ? 'Use Spot' : 'Use On-Demand'}</p>
          <p className="mt-1 text-[12px] text-neutral-600" data-testid="risp-strategy">{strategyText}</p>
        </div>
      )}
      {data.coverageError && (
        <p className="px-5 py-3 text-[13px] text-neutral-600 md:col-span-2 lg:col-span-4" data-testid="risp-error">
          {data.coverageError}
        </p>
      )}
    </section>
  );
};
export default RispCoverageKPIs;
