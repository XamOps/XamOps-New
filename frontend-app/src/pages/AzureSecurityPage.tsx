import React, { useCallback, useMemo } from 'react';
import { motion } from 'framer-motion';
import { Icon } from '@iconify/react';
import { useAccounts } from '../contexts/AccountContext';
import { useAzureSecurityData } from '../hooks/useAzureSecurityData';
import { AriaTabGroup } from '../components/ui';
import { useTabState } from '../hooks/useTabState';
import {
  AzureSecurityScoreControls,
  AzureSecurityAlertsTable,
  AzureSecurityStatusBanner,
} from '../components/AzureSecurity';
import {
  IdentityAccessTab,
  SecurityFindingsTab,
  azureAssessmentsToFindings,
  AZURE_FINDINGS_CLOUD,
} from '../components/Security';

type ActiveTab = 'findings' | 'controls' | 'alerts' | 'identity';
const TABS: readonly ActiveTab[] = ['findings', 'controls', 'alerts', 'identity'];

const FADE = {
  initial: { opacity: 0, y: 8 },
  animate: { opacity: 1, y: 0 },
  transition: { duration: 0.18, ease: 'easeOut' as const },
};

/**
 * Azure Security Center, laid out as the AWS page: the Findings tab is the same Misconfigurations
 * table (one row per Defender recommendation with its affected resources, search, filters, Group By,
 * Columns, Export and the drawer), with Score Controls, Alerts and Identity & Access beside it.
 *
 * Defender's own states (missing Security Reader, partial answers, nothing to report) stay in the
 * banner above the tabs, because they qualify every tab rather than one.
 */
const AzureSecurityPage: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  const selectedAccountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : null;

  const [tabParam, setActiveTab] = useTabState<ActiveTab>('findings');
  // Unknown values (older links used ?tab=assessments) open Findings rather than a blank page.
  const activeTab: ActiveTab = TABS.includes(tabParam) ? tabParam : 'findings';

  const { securityData, isLoading, isRefreshing, error, loadSecurityData } =
    useAzureSecurityData({ selectedAccountId });

  const findings = useMemo(
    () => azureAssessmentsToFindings(securityData?.assessments ?? []),
    [securityData],
  );
  const missing = new Set(securityData?.unavailable ?? []);
  const failed = securityData?.status === 'API_ERROR' || securityData?.status === 'PERMISSION_ERROR';

  // Why the findings are unknown, if they are: the table then shows "-" and Retry instead of
  // "No misconfigurations found".
  const findingsError = error
    ?? (failed ? (securityData?.errorMessage || 'Microsoft Defender for Cloud could not be read.') : null)
    ?? (missing.has('assessments') ? 'Microsoft Defender did not return its assessments.' : null);

  const refresh = useCallback(() => { void loadSecurityData(true); }, [loadSecurityData]);
  const retry = useCallback(() => { void loadSecurityData(false); }, [loadSecurityData]);

  const tabs = [
    { id: 'findings', label: 'Findings', icon: 'mdi:shield-search' },
    { id: 'controls', label: 'Score Controls', icon: 'mdi:gauge' },
    { id: 'alerts', label: 'Alerts', icon: 'mdi:bell-outline' },
    { id: 'identity', label: 'Identity & Access', icon: 'mdi:account-key-outline' },
  ];

  return (
    <main className="flex-1 flex flex-col min-h-screen bg-white">
      {/* pb-24 keeps the pager clear of the floating chat-support widget (bottom-right). */}
      <div className="px-6 pt-4 pb-24 space-y-6">
        {!selectedAccountId && !isLoading && (
          <div className="text-center py-24 bg-white border border-[rgba(0,0,0,0.12)] rounded-xl shadow-sm">
            <div className="w-14 h-14 rounded-xl bg-indigo-50 border border-indigo-100 flex items-center justify-center mx-auto mb-4">
              <Icon icon="mdi:shield-half-full" width={28} color="#4f46e5" />
            </div>
            <h4 className="text-[15px] font-semibold text-[rgba(0,0,0,0.88)] mb-1">No Account Selected</h4>
            <p className="text-sm text-[rgba(0,0,0,0.5)]">
              Please select an Azure subscription from the sidebar to view security findings.
            </p>
          </div>
        )}

        {selectedAccountId && (
          <>
            <AzureSecurityStatusBanner
              // On Findings an API error is already reported in the table, with Retry.
              status={activeTab === 'findings' && securityData?.status === 'API_ERROR'
                ? null : (securityData?.status ?? null)}
              // The Findings tab reports its own load failure; the banner covers the other tabs.
              error={activeTab === 'findings' ? null : error}
              errorMessage={securityData?.errorMessage ?? null}
              unavailable={securityData?.unavailable ?? []}
              hasData={!!securityData}
            />
            <AriaTabGroup
              variant="neutral"
              tabs={tabs}
              selectedKey={activeTab}
              onSelectionChange={(key) => setActiveTab(key as ActiveTab)}
            />
          </>
        )}

        {selectedAccountId && activeTab === 'findings' && (
          <motion.div key="findings" {...FADE}>
            {/* Keyed by subscription: search, filters and an open drawer belong to the one they were set on. */}
            <SecurityFindingsTab
              key={selectedAccountId}
              accountId={selectedAccountId}
              findings={findings}
              loading={isLoading}
              error={findingsError}
              scanning={isRefreshing}
              onRunScan={refresh}
              onRetry={retry}
              cloud={AZURE_FINDINGS_CLOUD}
              scanNote="Refreshed from Microsoft Defender daily"
              // Defender evaluates continuously; this re-reads its results rather than starting a scan.
              runLabel="Refresh"
              runningLabel="Refreshing…"
            />
          </motion.div>
        )}

        {selectedAccountId && activeTab === 'controls' && (
          <motion.div key="controls" {...FADE}>
            <AzureSecurityScoreControls
              controls={securityData?.scoreControls ?? []}
              isLoading={isLoading}
              unavailable={!securityData || failed || missing.has('secureScoreControls')}
              secureScore={securityData && !failed && !missing.has('secureScores') ? securityData.secureScore : null}
              maxScore={securityData && !failed ? securityData.maxScore : null}
            />
          </motion.div>
        )}

        {selectedAccountId && activeTab === 'alerts' && (
          <motion.div key="alerts" {...FADE}>
            <AzureSecurityAlertsTable
              alerts={securityData?.alerts ?? []}
              isLoading={isLoading}
              unavailable={!securityData || failed || missing.has('alerts')}
            />
          </motion.div>
        )}

        {selectedAccountId && activeTab === 'identity' && (
          <motion.div key="identity" {...FADE}>
            <IdentityAccessTab />
          </motion.div>
        )}
      </div>
    </main>
  );
};

export default AzureSecurityPage;
