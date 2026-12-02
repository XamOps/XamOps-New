import React from 'react';
import { Icon } from '@iconify/react';
import type { AzureSecurityStatus } from '../../types/azureSecurity';

interface AzureSecurityStatusBannerProps {
  status: AzureSecurityStatus | null;
  /** Request-level failure (network, HTTP error) from the hook; null when none. */
  error?: string | null;
  /** Server-reported reason for API_ERROR / PERMISSION_ERROR. */
  errorMessage?: string | null;
  /** Defender parts that could not be read this time. */
  unavailable?: string[];
  /** True when the failure happened on a refresh and older data is still shown. */
  hasData?: boolean;
}

const PART_LABELS: Record<string, string> = {
  secureScores: 'secure score',
  secureScoreControls: 'score controls',
  alerts: 'alerts',
  assessments: 'assessments',
  assessmentMetadata: 'assessment severity and remediation details',
};

const AzureSecurityStatusBanner: React.FC<AzureSecurityStatusBannerProps> = ({
  status, error, errorMessage, unavailable, hasData,
}) => {
  if (error) {
    return (
      <div className="flex items-start gap-3 bg-red-50 border border-red-200 text-red-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:alert-circle-outline" width={16} className="text-red-500 mt-0.5 shrink-0" />
        <div>
          <p className="font-semibold">{hasData ? 'Refresh failed' : 'Failed to load security data'}</p>
          <p className="text-red-700 text-xs mt-0.5">
            {error}{hasData ? ' The data below is from the previous load.' : ''}
          </p>
        </div>
      </div>
    );
  }

  if (status === 'PERMISSION_ERROR') {
    return (
      <div className="flex items-start gap-3 bg-amber-50 border border-amber-200 text-amber-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:lock-outline" width={16} className="text-amber-500 mt-0.5 shrink-0" />
        <div>
          <p className="font-semibold">Security Reader role required</p>
          <p className="text-amber-700 text-xs mt-0.5">
            Assign the <strong>Security Reader</strong> role to your service principal on this subscription
            to enable Microsoft Defender for Cloud data (Secure Score, Alerts, Assessments).
          </p>
        </div>
      </div>
    );
  }

  if (status === 'API_ERROR') {
    return (
      <div className="flex items-start gap-3 bg-red-50 border border-red-200 text-red-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:alert-circle-outline" width={16} className="text-red-500 mt-0.5 shrink-0" />
        <div>
          <p className="font-semibold">Failed to load security data</p>
          <p className="text-red-700 text-xs mt-0.5">
            {errorMessage || 'An error occurred while fetching data from Microsoft Defender for Cloud. Try refreshing.'}
          </p>
        </div>
      </div>
    );
  }

  const missing = (unavailable ?? []).map((p) => PART_LABELS[p] ?? p);
  if (missing.length > 0) {
    return (
      <div className="flex items-start gap-3 bg-amber-50 border border-amber-200 text-amber-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:alert-outline" width={16} className="text-amber-500 mt-0.5 shrink-0" />
        <div>
          <p className="font-semibold">Some security data could not be loaded</p>
          <p className="text-amber-700 text-xs mt-0.5">
            Microsoft Defender did not return: {missing.join(', ')}. Those sections may be incomplete. Try refreshing.
          </p>
        </div>
      </div>
    );
  }

  if (status === 'NO_DATA') {
    return (
      <div className="flex items-start gap-3 bg-blue-50 border border-blue-200 text-blue-800 rounded-xl px-5 py-4 text-sm shadow-sm">
        <Icon icon="mdi:information-outline" width={16} className="text-blue-500 mt-0.5 shrink-0" />
        <div>
          <p className="font-semibold">No security data available</p>
          <p className="text-blue-700 text-xs mt-0.5">
            Microsoft Defender for Cloud may not be enabled for this subscription, or no findings were detected.
          </p>
        </div>
      </div>
    );
  }

  return null;
};

export default AzureSecurityStatusBanner;
