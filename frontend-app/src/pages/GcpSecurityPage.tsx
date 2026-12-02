import React, { useCallback, useMemo } from 'react';
import { motion } from 'framer-motion';
import { Icon } from '@iconify/react';
import { useAccounts } from '../contexts/AccountContext';
import { useGcpSecurityData } from '../hooks/useGcpSecurityData';
import { AriaTabGroup } from '../components/ui';
import { useTabState } from '../hooks/useTabState';
import {
  IdentityAccessTab,
  SecurityFindingsTab,
  gcpFindingsToFindings,
  GCP_FINDINGS_CLOUD,
} from '../components/Security';
import { GcpIamDriftTable, GcpVulnerabilitiesTable } from '../components/GcpSecurity/GcpSecurityTables';

type ActiveTab = 'findings' | 'iam' | 'vulnerabilities' | 'identity';
const TABS: readonly ActiveTab[] = ['findings', 'iam', 'vulnerabilities', 'identity'];

const FADE = {
  initial: { opacity: 0, y: 8 },
  animate: { opacity: 1, y: 0 },
  transition: { duration: 0.18, ease: 'easeOut' as const },
};

/**
 * GCP Security Center, laid out as the AWS page: the Findings tab is the same Misconfigurations table
 * over the project's Security Command Center and Prowler findings, with IAM Policy Drift, Container
 * Vulnerabilities and Identity & Access as their own tabs.
 */
const GcpSecurityPage: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  const selectedAccountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : null;

  const [tabParam, setActiveTab] = useTabState<ActiveTab>('findings');
  const activeTab: ActiveTab = TABS.includes(tabParam) ? tabParam : 'findings';

  const {
    findings: rawFindings,
    iamDrift,
    vulnerabilities,
    error,
    iamDriftError,
    vulnerabilitiesError,
    isLoading,
    isRefreshing,
    loadAllData,
    exportData,
  } = useGcpSecurityData({ selectedAccountId });

  const findings = useMemo(() => gcpFindingsToFindings(rawFindings), [rawFindings]);
  const runScan = useCallback(() => { loadAllData(true); }, [loadAllData]);
  // A plain reload: the hook only marks a project loaded after a successful read, so this retries.
  const retry = useCallback(() => { loadAllData(false); }, [loadAllData]);

  const tabs = [
    { id: 'findings', label: 'Findings', icon: 'mdi:shield-search' },
    { id: 'iam', label: 'IAM Policy Drift', icon: 'mdi:shield-account-outline' },
    { id: 'vulnerabilities', label: 'Container Vulnerabilities', icon: 'mdi:package-variant' },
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
              Please select a GCP project from the sidebar to view security findings.
            </p>
          </div>
        )}

        {selectedAccountId && (
          <AriaTabGroup
            variant="neutral"
            tabs={tabs}
            selectedKey={activeTab}
            onSelectionChange={(key) => setActiveTab(key as ActiveTab)}
          />
        )}

        {selectedAccountId && activeTab === 'findings' && (
          <motion.div key="findings" {...FADE}>
            <SecurityFindingsTab
              key={selectedAccountId}
              accountId={selectedAccountId}
              findings={findings}
              loading={isLoading}
              error={error}
              scanning={isRefreshing}
              onRunScan={runScan}
              onRetry={retry}
              cloud={GCP_FINDINGS_CLOUD}
              scanNote="Auto-Scan runs daily"
            />
          </motion.div>
        )}

        {selectedAccountId && activeTab === 'iam' && (
          <motion.div key="iam" {...FADE}>
            <GcpIamDriftTable
              key={selectedAccountId}
              iamDrift={iamDrift}
              loading={isLoading}
              error={iamDriftError}
              onRetry={retry}
              onExport={() => exportData(['iamDrift'])}
            />
          </motion.div>
        )}

        {selectedAccountId && activeTab === 'vulnerabilities' && (
          <motion.div key="vulnerabilities" {...FADE}>
            <GcpVulnerabilitiesTable
              key={selectedAccountId}
              vulnerabilities={vulnerabilities}
              loading={isLoading}
              error={vulnerabilitiesError}
              onRetry={retry}
              onExport={() => exportData(['vulnerabilities'])}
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

export default GcpSecurityPage;
