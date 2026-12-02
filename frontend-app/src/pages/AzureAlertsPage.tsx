import React, { useCallback, useMemo } from 'react';
import { AnimatePresence, motion } from 'framer-motion';
import { Icon } from '@iconify/react';
import { useAccounts } from '../contexts/AccountContext';
import { useAzureAlertsData } from '../hooks/useAzureAlertsData';
import { useAlertsData } from '../hooks/useAlertsData';
import {
  AzureAlertsHeader,
  AzureAlertsTable,
  AzureAlertsStatusBanner,
} from '../components/AzureAlerts';
import AlertsKPICards from '../components/Alerts/AlertsKPICards';
import { AlertsErrorBanner } from '../components/Alerts/AlertsErrorBanner';
import AlertsSecuritySection from '../components/Alerts/AlertsSecuritySection';
import AlertsCostSection from '../components/Alerts/AlertsCostSection';
import { categorise, incompleteCategories } from '../components/Alerts/alertGroups';
import type { Alert, AlertLink } from '../types/alerts';

const FADE = {
  initial: { opacity: 0, y: 8 },
  animate: { opacity: 1, y: 0 },
  exit: { opacity: 0, y: -4 },
  transition: { duration: 0.18, ease: 'easeOut' as const },
};

/** Where each alert's action goes: both open in XamOps, where the full detail lives. */
const azureAlertLink = (alert: Alert): AlertLink => (alert.type === 'ANOMALY'
  ? { href: '/azure-finops', label: 'Open FinOps', external: false }
  : { href: '/azure-security?tab=alerts', label: 'Open Security Center', external: false });

/**
 * Azure Alerts, laid out as the AWS page: the counts and the Security and Cost sections read the
 * same list as the dashboard's Alerts & Anomalies card (`/api/xamops/azure/cloudguard/alerts`), as
 * AWS's page and card both read `/cloudguard/alerts`. They used to read different lists, so the
 * card reported six cost spikes and the page "No active alerts".
 *
 * Azure Monitor alerts, which AWS has no counterpart for here, keep their own section below.
 */
const AzureAlertsPage: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  const selectedAccountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : null;

  const {
    alerts, filteredAlerts, isLoading, isRefreshing, alertCounts, errors, metadata,
    hasErrors, isPartialSuccess, loadAlerts, retryFailedServices,
  } = useAlertsData({ selectedAccountId, endpoint: '/api/xamops/azure/cloudguard/alerts' });

  const {
    alertsData: monitorData, isLoading: monitorLoading, isRefreshing: monitorRefreshing, loadAlertsData,
  } = useAzureAlertsData({ selectedAccountId });

  const all = useMemo(() => categorise(alerts), [alerts]);
  const shown = useMemo(() => categorise(filteredAlerts), [filteredAlerts]);
  const incomplete = useMemo(() => incompleteCategories(errors), [errors]);

  const refresh = useCallback(() => {
    void loadAlerts(true);
    void loadAlertsData(true);
  }, [loadAlerts, loadAlertsData]);

  const monitorAlerts = monitorData?.alerts ?? [];

  return (
    <main className="flex-1 px-6 pt-4 pb-24 bg-white min-h-screen">
      <motion.div initial={{ opacity: 0, y: 10 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.28, ease: [0.22, 1, 0.36, 1] }} className="space-y-5">
        <AzureAlertsHeader
          selectedAccountId={selectedAccountId}
          isRefreshing={isRefreshing || monitorRefreshing}
          onRefresh={refresh}
        />

        <AnimatePresence mode="wait">
          {!selectedAccountId && (
            <motion.div key="no-account" {...FADE}>
              <div className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl shadow-sm p-16 text-center">
                <div className="flex flex-col items-center">
                  <div className="w-14 h-14 bg-orange-50 border border-orange-100 rounded-xl flex items-center justify-center mb-4">
                    <Icon icon="mdi:bell-outline" width={28} className="text-orange-500" />
                  </div>
                  <h3 className="text-[15px] font-semibold text-[rgba(0,0,0,0.88)] mb-1">No Account Selected</h3>
                  <p className="text-[13px] text-[rgba(0,0,0,0.45)] max-w-md">
                    Please select an Azure subscription from the sidebar to view alerts.
                  </p>
                </div>
              </div>
            </motion.div>
          )}

          {selectedAccountId && (
            <motion.div key="content" {...FADE} className="space-y-5">
              <AlertsKPICards
                alertCounts={alertCounts}
                isLoading={isLoading}
                metadata={metadata}
                totalSub="cost spikes and Defender alerts"
              />

              {hasErrors && (
                <AlertsErrorBanner errors={errors} onRetry={retryFailedServices} isPartialSuccess={isPartialSuccess} />
              )}

              <AlertsSecuritySection
                alerts={shown.security}
                total={all.security.length}
                isLoading={isLoading}
                incomplete={incomplete.has('SECURITY')}
                getAlertLink={azureAlertLink}
                description="Active alerts from Microsoft Defender for Cloud. Resolved and dismissed alerts are in the Security Center."
                emptyText="No active Defender alerts."
              />

              <AlertsCostSection
                alerts={shown.cost}
                total={all.cost.length}
                isLoading={isLoading}
                incomplete={incomplete.has('COST')}
                getAlertLink={azureAlertLink}
                description="Days a service spent at least 1.5 times its trailing 7-day average, over the last 60 days. The FinOps page has the full cost history."
                emptyText="No cost spikes in the last 60 days."
              />

              {/* Azure-only: fired alert rules. */}
              <section className="space-y-3" aria-labelledby="azure-monitor-alerts">
                <h2 id="azure-monitor-alerts" className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">
                  Azure Monitor alerts
                </h2>
                <AzureAlertsStatusBanner status={monitorData?.status ?? null} />
                <AzureAlertsTable alerts={monitorAlerts} isLoading={monitorLoading} />
              </section>
            </motion.div>
          )}
        </AnimatePresence>
      </motion.div>
    </main>
  );
};

export default AzureAlertsPage;
