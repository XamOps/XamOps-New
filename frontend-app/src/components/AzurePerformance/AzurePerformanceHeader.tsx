import React, { useEffect } from 'react';
import { Icon } from '@iconify/react';
import { useTopbar } from '../../contexts/TopbarContext';

interface AzurePerformanceHeaderProps {
  selectedAccountId: string | null;
  isRefreshing: boolean;
  /** First load in flight; a forced refresh alongside it would query Advisor twice. */
  isLoading?: boolean;
  onRefresh: () => void;
}

const AzurePerformanceHeader: React.FC<AzurePerformanceHeaderProps> = ({
  selectedAccountId,
  isRefreshing,
  isLoading = false,
  onRefresh,
}) => {
  const { setActions, clearActions } = useTopbar();

  useEffect(() => {
    setActions(
      <div className="flex items-center gap-4">
        <div className="flex items-center gap-1.5 bg-indigo-50 border border-indigo-200 text-indigo-700 text-xs font-semibold px-3 py-1.5 rounded-full">
          <Icon icon="mdi:lightbulb-outline" width={12} />
          <span>Powered by Azure Advisor</span>
        </div>
        {selectedAccountId && (
          <button
            onClick={onRefresh}
            disabled={isRefreshing || isLoading}
            className="flex items-center gap-2 px-4 py-2 bg-indigo-600 hover:bg-indigo-700 text-white text-xs font-bold rounded-xl transition-all disabled:opacity-50 active:scale-95"
          >
            <Icon icon="mdi:refresh" width={12} className={isRefreshing ? 'animate-spin' : ''} />
            <span>{isRefreshing ? 'Refreshing...' : 'Refresh'}</span>
          </button>
        )}
      </div>
    );
    return () => clearActions();
  }, [selectedAccountId, isRefreshing, isLoading, onRefresh, setActions, clearActions]);

  return null;
};

export default AzurePerformanceHeader;
