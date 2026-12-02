import React from 'react';
import { Icon } from '@iconify/react';
import type { AzurePerformanceStatus } from '../../types/azurePerformance';

interface AzurePerformanceStatusBannerProps {
  status: AzurePerformanceStatus | null;
  /** Request-level failure from the hook; null when none. */
  error?: string | null;
  /** True when older data is still on screen after a failed refresh. */
  hasData?: boolean;
}

const AzurePerformanceStatusBanner: React.FC<AzurePerformanceStatusBannerProps> = ({ status, error, hasData }) => {
  if (error) {
    return (
      <div className="flex items-start gap-3 bg-red-50 border border-red-200 text-red-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:alert-circle-outline" width={16} className="text-red-500 mt-0.5 flex-shrink-0" />
        <div>
          <p className="font-semibold">{hasData ? 'Refresh failed' : 'Failed to load performance data'}</p>
          <p className="text-red-700 text-xs mt-0.5">
            {error}{hasData ? ' The data below is from the previous load.' : ''}
          </p>
        </div>
      </div>
    );
  }
  if (!status || status === 'OK') return null;

  if (status === 'PERMISSION_ERROR') {
    return (
      <div className="flex items-start gap-3 bg-amber-50 border border-amber-200 text-amber-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:lock-outline" width={16} className="text-amber-500 mt-0.5 flex-shrink-0" />
        <div>
          <p className="font-semibold">Advisor Reviews Reader role required</p>
          <p className="text-amber-700 text-xs mt-0.5">
            Assign the <strong>Advisor Reviews Reader</strong> or <strong>Reader</strong> role to your service principal
            on this subscription to enable Azure Advisor Performance insights.
          </p>
        </div>
      </div>
    );
  }

  if (status === 'NO_DATA') {
    return (
      <div className="flex items-start gap-3 bg-green-50 border border-green-200 text-green-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:check-circle-outline" width={16} className="text-green-500 mt-0.5 flex-shrink-0" />
        <div>
          <p className="font-semibold">No performance issues detected</p>
          <p className="text-green-700 text-xs mt-0.5">
            Azure Advisor found no performance recommendations for this subscription. Your resources are well-optimised.
          </p>
        </div>
      </div>
    );
  }

  if (status === 'API_ERROR') {
    return (
      <div className="flex items-start gap-3 bg-red-50 border border-red-200 text-red-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:alert-circle-outline" width={16} className="text-red-500 mt-0.5 flex-shrink-0" />
        <div>
          <p className="font-semibold">Failed to load performance data</p>
          <p className="text-red-700 text-xs mt-0.5">
            An error occurred while fetching data from Azure Advisor. Try refreshing.
          </p>
        </div>
      </div>
    );
  }

  return null;
};

export default AzurePerformanceStatusBanner;
