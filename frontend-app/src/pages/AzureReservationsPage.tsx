import React from 'react';
import { useAccounts } from '../contexts/AccountContext';
import { useAzureReservationsData } from '../hooks/useAzureReservationsData';
import { AriaTabGroup } from '../components/ui';
import type { AzureReservationTabType } from '../types/azureReservations';
import { useTabState } from '../hooks/useTabState';
import {
  AzureReservationHeader,
  AzureReservationMetrics,
  AzureReservationInventory,
  AzureReservationRecommendations,
} from '../components/AzureReservations';

/** Where each tenant-level read role is assigned, for the collapsed technical details. */
const ROLE_SCOPE: Record<string, string> = {
  'Reservations Reader': '/providers/Microsoft.Capacity',
  'Savings plan Reader': '/providers/Microsoft.BillingBenefits',
};

/**
 * Shown when Azure refused the reservation or savings plan list. A client-facing state: one
 * sentence, the roles as a checklist, and the scopes for whoever assigns them kept behind
 * "Technical details" rather than in the main text.
 */
const PermissionNeeded: React.FC<{ roles: string[]; onRefresh: () => void }> = ({ roles, onRefresh }) => (
  <div className="glass-card rounded-xl p-10 shadow-sm">
    <div className="max-w-lg mx-auto text-center">
      <div className="w-14 h-14 bg-amber-50 border border-amber-100 rounded-full flex items-center justify-center mx-auto mb-4">
        <i className="fas fa-lock text-amber-500 text-xl"></i>
      </div>
      <h3 className="text-lg font-bold text-gray-800 mb-1">Permission needed</h3>
      <p className="text-sm text-gray-500">
        XamOps can't see this tenant's reservations and savings plans yet. Ask your Azure administrator
        to grant the XamOps app these read-only roles:
      </p>
      <ul className="mt-5 inline-flex flex-col gap-2 text-left">
        {roles.map(role => (
          <li key={role} className="flex items-center gap-2.5 text-sm font-semibold text-gray-800">
            <span className="w-5 h-5 rounded-full bg-amber-100 text-amber-600 flex items-center justify-center">
              <i className="fas fa-key text-[10px]"></i>
            </span>
            {role}
          </li>
        ))}
      </ul>
      <details className="mt-5 text-left text-xs text-gray-500">
        <summary className="cursor-pointer select-none text-center font-semibold text-gray-600 hover:text-gray-800">
          Technical details
        </summary>
        <div className="mt-3 rounded-lg border border-gray-200 bg-gray-50 px-4 py-3 space-y-1.5">
          <p>Reservations and savings plans are billing objects read at tenant level, not per subscription.</p>
          {roles.map(role => (
            <p key={role}>
              <span className="font-semibold text-gray-700">{role}</span>
              {ROLE_SCOPE[role] && <> on <code className="font-mono text-[11px] text-gray-700">{ROLE_SCOPE[role]}</code></>}
            </p>
          ))}
          <p>A reader role on the individual reservation or savings plan orders also works.</p>
        </div>
      </details>
      <button
        onClick={onRefresh}
        className="mt-6 inline-flex items-center gap-2 px-5 py-2.5 bg-blue-600 hover:bg-blue-700 text-white text-sm font-semibold rounded-lg shadow-sm transition-colors"
      >
        <i className="fas fa-sync-alt text-xs"></i>
        <span>Check again</span>
      </button>
    </div>
  </div>
);

export const AzureReservationsPage: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  const selectedAccountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : null;

  const { data, isLoading, error, refresh } = useAzureReservationsData(selectedAccountId);

  const [activeTab, setActiveTab] = useTabState<AzureReservationTabType>('overview');

  if (!selectedAccountId) {
    return (
      <main className="flex-1 flex items-center justify-center min-h-screen bg-gray-50">
        <div className="bg-white p-10 rounded-xl shadow-xl max-w-md w-full mx-4 text-center">
          <div className="flex items-center justify-center w-16 h-16 mx-auto mb-4 bg-blue-100 rounded-full">
            <i className="fas fa-file-contract text-blue-600 text-2xl"></i>
          </div>
          <h2 className="text-2xl font-bold mb-3 text-gray-800">No Azure Account Selected</h2>
          <p className="text-gray-500 text-sm">
            Select an Azure account from the sidebar to view reservation data.
          </p>
        </div>
      </main>
    );
  }

  if (error) {
    return (
      <main className="flex-1 flex items-center justify-center min-h-screen bg-gray-50">
        <div className="bg-white p-8 rounded-xl shadow-xl max-w-md w-full mx-4">
          <div className="flex items-center justify-center w-16 h-16 mx-auto mb-4 bg-red-100 rounded-full">
            <i className="fas fa-exclamation-triangle text-red-600 text-2xl"></i>
          </div>
          <h2 className="text-2xl font-bold text-center mb-4 text-gray-800">Error</h2>
          <p className="text-center text-gray-600 mb-6">{error.message}</p>
          <button
            onClick={refresh}
            className="w-full bg-red-600 text-white py-2 px-4 rounded-lg hover:bg-red-700 transition-colors"
          >
            Try Again
          </button>
        </div>
      </main>
    );
  }

  const hasData =
    data.reservations.length > 0 || data.savingsPlans.length > 0;
  const missingRoles = data.inventoryMissingRoles ?? [];

  return (
    <main className="flex flex-col min-h-screen bg-transparent">
      <AzureReservationHeader
        selectedAccountId={selectedAccountId}
        isLoading={isLoading}
        onRefresh={refresh}
      />

      <div className="flex-1 p-8 space-y-6 custom-scrollbar overflow-y-auto">
        {/* Tab navigation */}
        <AriaTabGroup
          variant="pill"
          tabs={[
            { id: 'overview',         label: 'Overview & Inventory', icon: 'fas fa-chart-line' },
            { id: 'recommendations',  label: 'Recommendations',      icon: 'fas fa-lightbulb' },
          ]}
          selectedKey={activeTab}
          onSelectionChange={(key) => setActiveTab(key as AzureReservationTabType)}
        />

        {/* Loading skeleton */}
        {isLoading && !hasData && (
          <div className="space-y-4 animate-pulse">
            <div className="grid grid-cols-4 gap-4">
              {[...Array(4)].map((_, i) => (
                <div key={i} className="glass-card rounded-xl h-24 bg-gray-100"></div>
              ))}
            </div>
            <div className="glass-card rounded-xl h-64 bg-gray-100"></div>
          </div>
        )}

        {/* Overview tab */}
        {!isLoading || hasData ? (
          <>
            {activeTab === 'overview' && (
              <div className="space-y-6 fade-in">
                <AzureReservationMetrics metrics={data.metrics} />

                {!hasData && missingRoles.length > 0 ? (
                  <PermissionNeeded roles={missingRoles} onRefresh={refresh} />
                ) : !hasData ? (
                  <div className="glass-card rounded-xl p-12 text-center shadow-sm">
                    <div className="flex flex-col items-center">
                      <div className="w-20 h-20 bg-gradient-to-br from-gray-100 to-gray-200 rounded-full flex items-center justify-center mb-5 shadow-sm">
                        <i className="fas fa-inbox text-gray-400 text-3xl"></i>
                      </div>
                      {/* A failed read says so instead of claiming there is nothing. */}
                      <h3 className="text-xl font-black text-gray-800 mb-2">
                        {data.inventoryUnavailableReason ? 'Reservation Data Unavailable' : 'No Reservation Data Available'}
                      </h3>
                      <p className="text-gray-500 text-sm mb-6 max-w-md">
                        {data.inventoryUnavailableReason
                          ?? 'No Reserved Instances or Savings Plans apply to this subscription.'}
                      </p>
                      <button
                        onClick={refresh}
                        className="flex items-center gap-2 px-6 py-3 bg-gradient-to-r from-blue-600 to-blue-700 hover:from-blue-700 hover:to-blue-800 text-white text-sm font-semibold rounded-lg shadow-md hover:shadow-lg transition-all active:scale-95 transform"
                      >
                        <i className="fas fa-sync-alt text-sm"></i>
                        <span>Refresh Data</span>
                      </button>
                    </div>
                  </div>
                ) : (
                  <AzureReservationInventory
                    reservations={data.reservations}
                    savingsPlans={data.savingsPlans}
                  />
                )}
              </div>
            )}

            {activeTab === 'recommendations' && (
              <div className="fade-in">
                <AzureReservationRecommendations
                  recommendations={data.recommendations}
                  unavailableReason={data.recommendationsUnavailableReason}
                  totalMonthlySavings={data.totalMonthlySavings}
                  indicativeRecommendationCount={data.indicativeRecommendationCount}
                  savingsUnavailableReason={data.savingsUnavailableReason}
                />
              </div>
            )}
          </>
        ) : null}
      </div>
    </main>
  );
};

export default AzureReservationsPage;
