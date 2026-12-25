import React, { useEffect, useState } from 'react';
import { Icon } from '@iconify/react';
import { useRispCoverage } from '../../hooks/useRispCoverage';
import RispCoverageKPIs, { type RispPolicy } from './RispCoverageKPIs';
import RispCoverageTable from './RispCoverageTable';
import RispSettings from './RispSettings';
import { useTopbar } from '../../contexts/TopbarContext';
import { IstTime } from '../../pages/autospotting/components/IstTime';
import '../../styles/rispCoverage.css';

interface RispCoverageProps {
  accountId: string | null;
  /** The XamOps account id: the shell's Commitments view reads and saves through the v2 API. */
  v2AccountId?: number | null;
  /** The account's name for the first card. */
  accountLabel?: string | null;
}

const RispCoverage: React.FC<RispCoverageProps> = ({ accountId, v2AccountId, accountLabel }) => {
  const [policy, setPolicy] = useState<RispPolicy | null>(null);
  const hasAccount = !!accountId || v2AccountId != null;
  const { loading, error, data, fetchRispCoverage } = useRispCoverage(accountId, v2AccountId);
  const { setActions } = useTopbar();

  // Load data on mount and when account changes
  useEffect(() => {
    if (hasAccount) {
      fetchRispCoverage();
    }
  }, [hasAccount, fetchRispCoverage]);

  const handleRefresh = () => {
    fetchRispCoverage();
  };

  // Add refresh button to topbar
  useEffect(() => {
    setActions(
      <button
        onClick={handleRefresh}
        disabled={loading}
        className="flex items-center rounded-md bg-neutral-900 px-3.5 py-2 text-[13px] font-semibold text-white hover:bg-neutral-700 disabled:cursor-not-allowed disabled:opacity-50"
      >
        <Icon icon={loading ? 'mdi:loading' : 'mdi:refresh'} className={`mr-2 ${loading ? 'animate-spin' : ''}`} width={16} />
        <span>{loading ? 'Refreshing...' : 'Refresh'}</span>
      </button>
    );

    // Cleanup: remove actions when component unmounts
    return () => setActions(null);
  }, [loading, setActions]);

  if (!hasAccount) {
    return (
      <div className="flex h-64 items-center justify-center">
        <div className="text-center">
          <p className="font-semibold text-neutral-900">No account selected</p>
          <p className="mt-2 text-[13px] text-neutral-600">Please select an AWS account to view RI/SP coverage</p>
        </div>
      </div>
    );
  }
  const none = data.hasCommitments === false;
  return (
    <div className="risp-coverage-container space-y-5">
      {error && (
        <div role="alert" className="rounded-lg border border-red-200 bg-red-50 p-4">
          <p className="font-semibold text-red-900">Failed to load RI/SP coverage data</p>
          <p className="mt-1 text-[13px] text-red-900">{error}</p>
        </div>
      )}
      {loading && (
        <div role="status" className="rounded-lg border border-neutral-200 bg-white p-8 text-center">
          <p className="font-semibold text-neutral-900">Loading coverage data...</p>
          <p className="mt-1 text-[13px] text-neutral-600">Reading your Reserved Instance and Savings Plan coverage</p>
        </div>
      )}
      {!loading && (
        <>
          {none ? (
            <section aria-label="Commitments" className="rounded-lg border border-neutral-200 bg-white p-5" data-testid="risp-none">
              <p className="text-[13px] font-semibold text-neutral-900">
                No Reserved Instances or Savings Plans found in this account.
                {data.collectedAt && (
                  <span className="font-normal text-neutral-600">
                    {' '}
                    Checked <IstTime value={data.collectedAt} />.
                  </span>
                )}
              </p>
            </section>
          ) : (
            <>
              <RispCoverageKPIs data={data} accountId={accountId} accountLabel={accountLabel} policy={policy} />
              {(data.hasRi !== false || data.hasSp !== false) && (
                <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
                  {data.hasRi !== false && <RispCoverageTable title="RI Coverage" type="ri" data={data.riCoverages} />}
                  {data.hasSp !== false && <RispCoverageTable title="SP Coverage" type="sp" data={data.spCoverages} />}
                </div>
              )}
            </>
          )}
          <RispSettings accountId={accountId} v2AccountId={v2AccountId} onChange={setPolicy} hasCommitments={data.hasCommitments} />
        </>
      )}
    </div>
  );
};
export default RispCoverage;
