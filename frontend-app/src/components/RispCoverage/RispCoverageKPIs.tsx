import React from 'react';
import { Icon } from '@iconify/react';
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
  const none = data.hasCommitments === false;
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
  return (
    <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 xl:grid-cols-5 gap-6">
      {/* Last Checked */}
      <div className="bg-white rounded-2xl shadow-sm p-6 border border-[rgba(0,0,0,0.06)] hover:shadow-md transition-shadow relative overflow-hidden">
        <div className="text-center">
          <p className="text-[12px] font-semibold uppercase tracking-[0.09em] leading-[15px] text-[rgba(0,0,0,0.5)] mb-2">Last Checked</p>
          <span style={{ fontFamily: "'Bebas Neue', 'Barlow Condensed', sans-serif", fontSize: '32px', fontWeight: 400, lineHeight: '32px', color: 'rgb(10,10,10)', fontVariantNumeric: 'tabular-nums' }}>{formatTimeAgo(data.collectedAt)}</span>
          <p className="text-xs text-[rgba(0,0,0,0.4)] mt-1">Account: {accountLabel || accountId || 'Not selected'}</p>
        </div>
        <svg className="absolute right-2 bottom-2 opacity-[0.07]" width="80" height="60" viewBox="0 0 80 60">
          <path d="M65 48H20a18 18 0 010-36c1 0 2 0 3 .1A24 24 0 0168 28h-.5A16 16 0 0165 48z" fill="currentColor" />
        </svg>
      </div>

      {/* RI Coverage */}
      <div className="bg-white rounded-2xl shadow-sm p-6 border border-[rgba(0,0,0,0.06)] hover:shadow-md transition-shadow relative overflow-hidden">
        <div className="text-center">
          <p className="text-[12px] font-semibold uppercase tracking-[0.09em] leading-[15px] text-[rgba(0,0,0,0.5)] mb-2">RI Coverage</p>
          <span style={{ fontFamily: "'Bebas Neue', 'Barlow Condensed', sans-serif", fontSize: '32px', fontWeight: 400, lineHeight: '32px', fontVariantNumeric: 'tabular-nums' }} className={(ri ?? 0) >= 70 ? 'text-gray-700' : 'text-gray-700'}>
            {riValue}
          </span>
          <p className="text-xs text-[rgba(0,0,0,0.4)] mt-1">{riNote}</p>
        </div>
        <svg className="absolute right-2 bottom-2 opacity-[0.07]" width="80" height="60" viewBox="0 0 80 60">
          <path d="M65 48H20a18 18 0 010-36c1 0 2 0 3 .1A24 24 0 0168 28h-.5A16 16 0 0165 48z" fill="currentColor" />
        </svg>
      </div>

      {/* SP Coverage */}
      <div className="bg-white rounded-2xl shadow-sm p-6 border border-[rgba(0,0,0,0.06)] hover:shadow-md transition-shadow relative overflow-hidden">
        <div className="text-center">
          <p className="text-[12px] font-semibold uppercase tracking-[0.09em] leading-[15px] text-[rgba(0,0,0,0.5)] mb-2">SP Coverage</p>
          <span style={{ fontFamily: "'Bebas Neue', 'Barlow Condensed', sans-serif", fontSize: '32px', fontWeight: 400, lineHeight: '32px', fontVariantNumeric: 'tabular-nums' }} className={(sp ?? 0) >= 70 ? 'text-gray-700' : 'text-gray-700'}>
            {spValue}
          </span>
          <p className="text-xs text-[rgba(0,0,0,0.4)] mt-1">{spNote}</p>
        </div>
        <svg className="absolute right-2 bottom-2 opacity-[0.07]" width="80" height="60" viewBox="0 0 80 60">
          <path d="M65 48H20a18 18 0 010-36c1 0 2 0 3 .1A24 24 0 0168 28h-.5A16 16 0 0165 48z" fill="currentColor" />
        </svg>
      </div>

      {/* Commitment Waste: only when the account has RIs and their utilization is known */}
      {showWaste && (
      <div className="bg-white rounded-2xl shadow-sm p-6 border border-[rgba(0,0,0,0.06)] relative overflow-hidden hover:shadow-md transition-shadow">
        <div className="absolute top-0 right-0 p-2 opacity-10">
          <Icon icon="mdi:trash-can-outline" className="text-[rgba(0,0,0,0.5)]" width={60} />
        </div>
        <div className="text-center relative z-10">
          <p className="text-[12px] font-semibold uppercase tracking-[0.09em] leading-[15px] text-[rgba(0,0,0,0.5)] mb-2">Commitment Waste</p>
          <span style={{ fontFamily: "'Bebas Neue', 'Barlow Condensed', sans-serif", fontSize: '32px', fontWeight: 400, lineHeight: '32px', fontVariantNumeric: 'tabular-nums' }} className="text-gray-700">
            {`${(unusedRi as number).toFixed(1)}%`}
          </span>
          <p className="text-xs text-[rgba(0,0,0,0.4)] mt-1">Unused RIs</p>

          <div className="w-full bg-[rgba(0,0,0,0.06)] rounded-full h-1.5 mt-3">
            <div
              className="h-1.5 rounded-full transition-all duration-500 bg-gray-700"
              style={{ width: `${Math.min(unusedRi ?? 0, 100)}%` }}
            ></div>
          </div>
        </div>
        <svg className="absolute right-2 bottom-2 opacity-[0.07]" width="80" height="60" viewBox="0 0 80 60">
          <path d="M65 48H20a18 18 0 010-36c1 0 2 0 3 .1A24 24 0 0168 28h-.5A16 16 0 0165 48z" fill="currentColor" />
        </svg>
      </div>

      )}
      {/* AutoSpotting Strategy: only when the account has commitments to respect */}
      {known && (
      <div className="bg-white rounded-2xl shadow-sm p-6 border border-[rgba(0,0,0,0.06)] hover:shadow-md transition-shadow relative overflow-hidden">
        <div className="text-center">
          <p className="text-[12px] font-semibold uppercase tracking-[0.09em] leading-[15px] text-[rgba(0,0,0,0.5)] mb-2">AutoSpotting Strategy</p>
          <h3 className="text-2xl font-bold text-gray-700">{shouldUseSpot ? 'Use Spot' : 'Use On-Demand'}</h3>
          <p className="text-[10px] text-[rgba(0,0,0,0.4)] mt-2 leading-tight" data-testid="risp-strategy">{strategyText}</p>
        </div>
        <svg className="absolute right-2 bottom-2 opacity-[0.07]" width="80" height="60" viewBox="0 0 80 60">
          <path d="M65 48H20a18 18 0 010-36c1 0 2 0 3 .1A24 24 0 0168 28h-.5A16 16 0 0165 48z" fill="currentColor" />
        </svg>
      </div>
      )}
      {none && (
        <p className="md:col-span-2 lg:col-span-3 xl:col-span-2 self-center text-sm text-[rgba(0,0,0,0.6)]" data-testid="risp-none">
          No Reserved Instances or Savings Plans found in this account.
        </p>
      )}
      {data.coverageError && (
        <p className="md:col-span-2 lg:col-span-3 xl:col-span-2 self-center text-sm text-[rgba(0,0,0,0.6)]" data-testid="risp-error">
          {data.coverageError}
        </p>
      )}
    </div>
  );
};
export default RispCoverageKPIs;
