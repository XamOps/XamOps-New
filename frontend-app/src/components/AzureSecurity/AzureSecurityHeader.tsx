import React, { useEffect } from 'react';
import { Icon } from '@iconify/react';
import { useTopbar } from '../../contexts/TopbarContext';

interface AzureSecurityHeaderProps {
  selectedAccountId: string | null;
  isRefreshing: boolean;
  /** The first load is in flight; a forced refresh alongside it would query Defender twice. */
  isLoading?: boolean;
  onRefresh: () => void;
}

const AzureSecurityHeader: React.FC<AzureSecurityHeaderProps> = ({
  selectedAccountId,
  isRefreshing,
  isLoading = false,
  onRefresh,
}) => {
  const { setActions, clearActions } = useTopbar();

  useEffect(() => {
    setActions(
      <div className="flex items-center gap-4">
        <div className="flex items-center gap-1.5 bg-red-50 border border-red-200 text-red-700 text-xs font-semibold px-3 py-1.5 rounded-full">
          <Icon icon="mdi:shield-half-full" width={13} />
          <span>Powered by Microsoft Defender</span>
        </div>
        {selectedAccountId && (
          <button
            onClick={onRefresh}
            disabled={isRefreshing || isLoading}
            className="flex items-center gap-2 px-4 py-2 bg-red-600 hover:bg-red-700 text-white text-xs font-bold rounded-xl transition-all disabled:opacity-50 active:scale-95"
          >
            <Icon icon="mdi:refresh" width={14} className={isRefreshing ? 'animate-spin' : ''} />
            {/* Re-reads Defender's results; it does not start a Defender scan. */}
            <span>{isRefreshing ? 'Refreshing...' : 'Refresh'}</span>
          </button>
        )}
      </div>
    );
    return () => clearActions();
  }, [selectedAccountId, isRefreshing, isLoading, onRefresh, setActions, clearActions]);

  return null;
};

export default AzureSecurityHeader;
