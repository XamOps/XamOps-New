/**
 * Main App Component
 *
 * This is the root component of the React application. 
 * Uses React Router for navigation between pages.
 *
 * Routes:
 * - / (root) - Login page
 * - /unified-dashboard - Unified dashboard (requires auth)
 * - /dashboard - Live dashboard with real-time updates (requires auth)
 * - /finops - FinOps report page (requires auth)
 */

import React, { lazy, Suspense } from 'react';
import { BrowserRouter as Router, Routes, Route, Navigate, useLocation, Outlet } from 'react-router-dom';
import { AnimatePresence, motion } from 'framer-motion';
import { QueryClientProvider } from '@tanstack/react-query';
import { queryClient } from './lib/queryClient';
import clsx from 'clsx';
import { AuthProvider, useAuth } from './contexts/AuthContext';
import { AccountProvider } from './contexts/AccountContext';
import { firstAllowedBillopsRoute } from './constants/billopsAdminTabs';
import { PermissionGapProvider } from './contexts/PermissionGapContext';
import { XamTabAccessProvider } from './contexts/XamTabAccessContext';
import XamTabRouteGuard from './components/Shared/XamTabRouteGuard';
import { MaintenanceProvider, useMaintenanceMode } from './contexts/MaintenanceContext';
import MaintenancePage from './pages/MaintenancePage';
import { VPCProvider } from './contexts/VPCContext';
import { EksDashboardCacheProvider } from './contexts/EksDashboardCacheContext';
import { AutoSpottingCacheProvider } from './contexts/AutoSpottingCacheContext';
import { CallProvider } from './contexts/CallContext';
import CallCenter from './components/calls/CallCenter';
import { Sidebar } from './components/Sidebar';
import { TopbarProvider } from './contexts/TopbarContext';
import { ThemeProvider, useTheme } from './contexts/ThemeContext';
import Topbar from './components/Shared/Topbar';
import { XamAiProvider } from './components/XamAI/XamAiContext';
import XamAiDrawer from './components/XamAI/XamAiDrawer';
import AdminSupportNotificationListener from './components/Shared/AdminSupportNotificationListener';
import UserSupportNotificationListener from './components/Shared/UserSupportNotificationListener';
import ErrorBoundary from './components/Shared/ErrorBoundary';
import UpdateBanner from './components/Shared/UpdateBanner';
import PermissionGapBanner from './components/Shared/PermissionGapBanner';
import RouteChangeHandler from './components/Shared/RouteChangeHandler';
import { CommandPalette } from './components/Shared/CommandPalette';
import OnboardingModal from './components/OnboardingModal';
import { apiFetch } from './utils/apiClient';
import { pageKeyOf } from './utils/inPageNavigation';
import { GooeyToaster } from 'goey-toast';
import 'goey-toast/styles.css';

// ─── Lazy page imports ────────────────────────────────────────────────────────
// Login is kept eager — it's the entry point, always needed immediately.
import LoginPage from './pages/LoginPage';
import SignupCompletePage from './pages/SignupCompletePage';
import TrialExpiredPage from './pages/TrialExpiredPage';
import FeedbackPage from './pages/FeedbackPage';
import TrialBanner from './components/Trial/TrialBanner';
import DashboardAnnouncementBanner from './components/Banners/DashboardAnnouncementBanner';

// XamOps client dashboards that show the admin announcement banners.
const ANNOUNCEMENT_BANNER_PATHS = new Set(['/unified-dashboard', '/dashboard', '/gcp-dashboard', '/azure-dashboard']);
import XamOpsLoader from './components/Shared/XamOpsLoader';

// Dashboards
const UnifiedDashboard = lazy(() => import('./pages/UnifiedDashboard').then(m => ({ default: m.UnifiedDashboard })));
const Dashboard = lazy(() => import('./pages/Dashboard'));
const GcpDashboard = lazy(() => import('./pages/GcpDashboard'));
const AzureDashboard = lazy(() => import('./pages/AzureDashboard'));

// AWS — FinOps & Cost
const FinOpsPage = lazy(() => import('./pages/FinOpsPage'));
const CostPage = lazy(() => import('./pages/CostPage'));
const WastePage = lazy(() => import('./pages/WastePage'));
const RightsizingPage = lazy(() => import('./pages/RightsizingPage'));
const ReservationPage = lazy(() => import('./pages/ReservationPage'));
const EbsRightsizingPage = lazy(() => import('./pages/EbsRightsizingPage'));
const FlexComputePage = lazy(() => import('./pages/FlexComputePage'));

// AWS — Infrastructure
const CloudSitterPage = lazy(() => import('./pages/CloudSitterPage'));
const GcpCloudSitterPage = lazy(() => import('./pages/GcpCloudSitterPage'));
const AzureCloudSitterPage = lazy(() => import('./pages/AzureCloudSitterPage'));
const ASGDetailPage = lazy(() => import('./pages/ASGDetailPage'));
const ASGConfigPage = lazy(() => import('./pages/ASGConfigPage'));
const CloudK8sPage = lazy(() => import('./pages/CloudK8sPage'));
const EksDetailsPage = lazy(() => import('./pages/EksDetailsPage'));
const CloudListPage = lazy(() => import('./pages/CloudListPage'));
const CloudMapPage = lazy(() => import('./pages/CloudMapPage'));
const CloudShellPage = lazy(() => import('./pages/CloudShellPage'));
const ResourceLabelsPage = lazy(() => import('./pages/ResourceLabelsPage'));

// AWS — Security & Monitoring
const SecurityPage = lazy(() => import('./pages/SecurityPage'));
// WAR — Workload Attack-surface Review (attacker/crypto-miner exposure).
// One shared implementation, one thin entry point per provider baseline.
const AwsWarPage = lazy(() => import('./pages/AwsWarPage'));
const GcpWarPage = lazy(() => import('./pages/GcpWarPage'));
const AzureWarPage = lazy(() => import('./pages/AzureWarPage'));
const XamSecurePage = lazy(() => import('./pages/XamSecurePage'));
// DSPM (Matters.ai). Its own module, separate from XamSecure (Upwind CNAPP).
const XamLensPage = lazy(() => import('./pages/XamLensPage'));
// XamPulse (Observability 1.0).
const XamPulsePage = lazy(() => import('./pages/XamPulsePage'));
const PerformancePage = lazy(() => import('./pages/PerformancePage'));
const AlertsPage = lazy(() => import('./pages/AlertsPage'));

// GCP
const GcpFinOpsPage = lazy(() => import('./pages/GcpFinOpsPage'));
const GcpCostPage = lazy(() => import('./pages/GcpCostPage'));
const GcpWastePage = lazy(() => import('./pages/GcpWastePage'));
const GcpRightsizingPage = lazy(() => import('./pages/GcpRightsizingPage'));
const GcpReservationsPage = lazy(() => import('./pages/GcpReservationsPage'));
const GcpCloudK8sPage = lazy(() => import('./pages/GcpCloudK8sPage'));
const GkeDetailsPage = lazy(() => import('./pages/GkeDetailsPage'));
const GcpCloudListPage = lazy(() => import('./pages/GcpCloudListPage'));
const GcpCloudMapPage = lazy(() => import('./pages/GcpCloudMapPage'));
const GcpSecurityPage = lazy(() => import('./pages/GcpSecurityPage'));
const GcpPerformancePage = lazy(() => import('./pages/GcpPerformancePage'));
const GcpAlertsPage = lazy(() => import('./pages/GcpAlertsPage'));
const GcpBillingPage = lazy(() => import('./pages/GcpBillingPage'));
const AutoSpottingRoute = lazy(() => import('./pages/autospotting/AutoSpottingRoute'));
const LegacyAsgRoute = lazy(() => import('./pages/autospotting/LegacyAsgRoute'));
const GcpDataOpsPage = lazy(() => import('./pages/GcpDataOpsPage'));
const GcpDiskRightsizingPage = lazy(() => import('./pages/GcpDiskRightsizingPage'));
const AzureDataOpsPage = lazy(() => import('./pages/AzureDataOpsPage'));
const AzureDiskRightsizingPage = lazy(() => import('./pages/AzureDiskRightsizingPage'));

// Azure
const AzureFinOpsPage = lazy(() => import('./pages/AzureFinOpsPage'));
const AzureCostPage = lazy(() => import('./pages/AzureCostPage'));
const AzureWastePage = lazy(() => import('./pages/AzureWastePage'));
const AzureRightsizingPage = lazy(() => import('./pages/AzureRightsizingPage'));
const AzureReservationsPage = lazy(() => import('./pages/AzureReservationsPage'));
const AzureCloudK8sPage = lazy(() => import('./pages/AzureCloudK8sPage'));
const AksDetailsPage = lazy(() => import('./pages/AksDetailsPage'));
const AzureCloudList = lazy(() => import('./pages/AzureCloudList'));
const AzureSecurityPage = lazy(() => import('./pages/AzureSecurityPage'));
const AzurePerformancePage = lazy(() => import('./pages/AzurePerformancePage'));
const AzureAlertsPage = lazy(() => import('./pages/AzureAlertsPage'));

// DevOps & Tools
const AccountManagerPage = lazy(() => import('./pages/AccountManagerPage'));
const AddAccountPage = lazy(() => import('./pages/AddAccountPage'));
const AddGcpAccountPage = lazy(() => import('./pages/AddGcpAccountPage'));
const GitHubConfigPage = lazy(() => import('./pages/GitHubConfigPage'));
const DevOpsInTheBoxPage = lazy(() => import('./pages/DevOpsInTheBoxPage'));
const CICDPipelinesPage = lazy(() => import('./pages/CICDPipelinesPage'));
const SonarQubePage = lazy(() => import('./pages/SonarQubePage'));
const AIOpsPage = lazy(() => import('./pages/AIOpsPage'));
const XamAiPage = lazy(() => import('./pages/XamAiPage'));
const AgentObservabilityPage = lazy(() => import('./pages/AgentObservabilityPage'));
const DataOpsPage = lazy(() => import('./pages/DataOpsPage'));
// SRE: XamPulse incidents with XamAI's view-only investigations. Replaces the earlier OpenSRE-based pages.
const SreIncidentsPage = lazy(() => import('./pages/sre/SreIncidentsPage'));
const SreIncidentDetailPage = lazy(() => import('./pages/sre/SreIncidentDetailPage'));
const SreKnowledgeReviewPage = lazy(() => import('./pages/sre/SreKnowledgeReviewPage'));
const MediaOpsPage = lazy(() => import('./pages/MediaOpsPage'));
const ComplianceOpsPage = lazy(() => import('./pages/ComplianceOpsPage'));
const Soc2ProgramPage = lazy(() => import('./pages/Soc2ProgramPage'));
const Soc2FrameworkDetailPage = lazy(() => import('./pages/soc2/Soc2FrameworkDetailPage'));
const Soc2ControlDetailPage = lazy(() => import('./pages/soc2/Soc2ControlDetailPage'));
const Soc2PolicyDetailPage = lazy(() => import('./pages/soc2/Soc2PolicyDetailPage'));
const Soc2VendorDetailPage = lazy(() => import('./pages/soc2/Soc2VendorDetailPage'));
const Soc2RiskDetailPage = lazy(() => import('./pages/soc2/Soc2RiskDetailPage'));
const CalculatorPage = lazy(() => import('./pages/CalculatorPage'));

// BillOps — User
const BillOpsUserDashboardPage = lazy(() => import('./pages/BillOpsUserDashboardPage'));
const BillingPage = lazy(() => import('./pages/BillingPage'));
const InvoicesPage = lazy(() => import('./pages/InvoicesPage'));
const CreditsPage = lazy(() => import('./pages/CreditsPage'));
const BillOpsTicketsPage = lazy(() => import('./pages/BillOpsTicketsPage'));
const BillOpsTicketDetailPage = lazy(() => import('./pages/BillOpsTicketDetailPage'));
const AgreementsPage = lazy(() => import('./pages/AgreementsPage'));
const MarketplacePurchasesPage = lazy(() => import('./pages/MarketplacePurchasesPage'));
const WorkspaceLicensesPage = lazy(() => import('./pages/WorkspaceLicensesPage'));

// BillOps — Admin
const BillOpsSupportDashboardPage = lazy(() => import('./pages/BillOpsSupportDashboardPage'));
const BillOpsAdminDashboardPage = lazy(() => import('./pages/BillOpsAdminDashboardPage'));
const AutoSpottingAdminDashboardPage = lazy(() => import('./pages/AutoSpottingAdminDashboardPage'));
const BillOpsAdminInvoicesPage = lazy(() => import('./pages/BillOpsAdminInvoicesPage'));
const BillOpsAdminInvoiceDetailPage = lazy(() => import('./pages/BillOpsAdminInvoiceDetailPage'));
const BillOpsAdminCreditsPage = lazy(() => import('./pages/BillOpsAdminCreditsPage'));
const BillOpsAdminTicketsPage = lazy(() => import('./pages/BillOpsAdminTicketsPage'));
const AutoSpottingBillingAdminPage = lazy(() => import('./pages/billops/AutoSpottingBillingAdminPage'));
const BillOpsAdminAgreementsPage = lazy(() => import('./pages/BillOpsAdminAgreementsPage'));
const BillOpsAdminMarketplaceBillingPage = lazy(() => import('./pages/BillOpsAdminMarketplaceBillingPage'));
const BillOpsAdminUserManagerPage = lazy(() => import('./pages/BillOpsAdminUserManagerPage'));
// Internal operator console for the Matters.ai DSPM add-on: org -> project mappings, per-customer
// credentials and the access audit trail. Its own page rather than a section of Accounts, because a
// credential per customer on a 180-day expiry needs a table that can be sorted by expiry.
const DspmAdminPage = lazy(() => import('./pages/DspmAdminPage'));
const ClientDetailsPage = lazy(() => import('./pages/ClientDetailsPage'));
const BillOpsAdminKyttePage = lazy(() => import('./pages/BillOpsAdminKyttePage'));
const BillOpsAdminDemoUsersPage = lazy(() => import('./pages/BillOpsAdminDemoUsersPage'));
const BillOpsClientIntakePage = lazy(() => import('./pages/BillOpsClientIntakePage'));

// AccessOps — Identity Management (temporarily hidden)
// const IdentityUsersPage  = lazy(() => import('./pages/identity/IdentityUsersPage'));
// const IdentityGroupsPage = lazy(() => import('./pages/identity/IdentityGroupsPage'));
// const IdentityAuditPage  = lazy(() => import('./pages/identity/IdentityAuditPage'));

// Settings & Profile
const TicketsPage = lazy(() => import('./pages/TicketsPage'));
const TicketDetailPage = lazy(() => import('./pages/TicketDetailPage'));
// /user-management was retired into the Security Center's Identity & Access tab.
const UserManagementRedirect = lazy(() => import('./pages/UserManagementRedirect'));
const MyProfilePage = lazy(() => import('./pages/MyProfilePage'));
// ─────────────────────────────────────────────────────────────────────────────


// Import styles
import './styles/sidebar.css';
import './styles/dashboard.css';
import './styles/liveDashboard.css';
import './styles/finops.css';
import './styles/waste.css';
import './styles/rightsizing.css';
import './styles/reservation.css';
import './styles/cloudsitter.css';
import './styles/spotautomation.css';
import './styles/actionsHistory.css';
import './styles/cloudk8s.css';
import './styles/k8sSemanticTokens.css';
import './components/CloudK8s/shared/styles/k8sChromeTokens.css';
import './styles/eks-details.css';
import './styles/performance.css';
import './styles/alerts.css';
import './styles/tickets.css';
import './styles/ticket-detail.css';
import './styles/cloudlist.css';
import './styles/cloudshell.css';
import './styles/accountManager.css';
import './styles/addAccount.css';
import './styles/addGcpAccount.css';
import './styles/githubConfig.css';
import './styles/devopsInTheBox.css';
import './styles/cicdPipelines.css';
import './styles/sonarqube.css';
import './styles/aiops.css';
import './styles/dataops.css';
import './styles/billopsUserDashboard.css';
import './styles/billing.css';
import './styles/invoices.css';
import './styles/billopsTickets.css';
import './styles/billopsTicketDetail.css';
import './styles/supportDashboard.css';
import './styles/billopsAdminDashboard.css';
import './styles/billopsAdminInvoices.css';
import './styles/billopsAdminTickets.css';
import './styles/marketplacePurchases.css';
import './styles/workspaceLicenses.css';
import './styles/userManagement.css';
import './styles/myProfile.css';
import './styles/billopsAdminUserManager.css';
import './styles/gcpDashboard.css';
import './styles/gcpFinops.css';
import './styles/gcpCost.css';
import './styles/gcpWaste.css';
import './styles/gcpRightsizing.css';
import './styles/gcpReservations.css';
import './styles/gcpCloudK8s.css';
import './styles/gcpSecurity.css';
import './styles/gcpPerformance.css';
import './styles/gcpAlerts.css';
import './styles/gcpBilling.css';
import './styles/calculator.css';
import './styles/gcpCloudList.css';
import './styles/cloudmap.css';
import './styles/gcpCloudmap.css';
import './styles/azureDashboard.css';
import './styles/azureCloudList.css';
import './styles/azureFinops.css';
import './styles/flexCompute.css';
import './styles/autoscaling.css';
// import './styles/accessops.css';


// Development-only fixture preview. Production routes always keep the normal authentication gate.
const isXamPulseFixturePreview = (pathname: string): boolean =>
    import.meta.env.DEV && import.meta.env.VITE_XAMPULSE_DEMO === 'true' && pathname.startsWith('/xampulse');

// Protected Route wrapper — uses AuthContext so auth is checked once on app
// mount, not re-checked every time this component remounts on navigation.
const ProtectedRoute: React.FC<{ children: React.ReactNode }> = ({ children }) => {
    const location = useLocation();
    const { isLoading, authReady, userRoles } = useAuth();

    if (isXamPulseFixturePreview(location.pathname)) return <>{children}</>;

    if (isLoading || !authReady) {
        return (
            <div className="flex items-center justify-center h-screen">
                <div className="text-gray-600">Loading...</div>
            </div>
        );
    }

    if (userRoles.length === 0) {
        console.log('Not authenticated, redirecting to login');
        return <Navigate to="/" replace state={{ from: location }} />;
    }

    return <>{children}</>;
};

/**
 * Dashboard Guard - Redirects ROLE_BILLOPS (non-XAMOPS) users to BillOps dashboard
 * whenever they try to access standard dashboards.
 * An admin whose sections have been restricted is sent to the first one they hold, rather than to
 * an admin dashboard they cannot open. The key → route map lives in constants/billopsAdminTabs.ts
 * alongside the sidebar's, so a section added there is reachable here without a second edit.
 */
const DashboardGuard: React.FC = () => {
    const { hasAnyRole, isLoading } = useAuth();
    const [billopsRedirect, setBillopsRedirect] = React.useState<string | null>(null);

    React.useEffect(() => {
        if (isLoading || (!hasAnyRole('ROLE_BILLOPS_ADMIN') && !hasAnyRole('ROLE_BILLOPS_ADMIN_SUB')) || hasAnyRole('ROLE_SUPER_ADMIN')) return;

        fetch('/api/billops/team/profile', { credentials: 'include' })
            .then(r => r.ok ? r.json() : null)
            .then(data => {
                // Keyed off the section list alone, not isPrimaryUser: a primary admin can be
                // restricted from the User Manager too, and an empty list means unrestricted for
                // either kind of user, which lands on the admin dashboard as before.
                setBillopsRedirect(
                    firstAllowedBillopsRoute(data?.allowedTabs) ?? '/billops-admin-dashboard'
                );
            })
            .catch(() => setBillopsRedirect('/billops-admin-dashboard'));
    }, [isLoading]);

    if (isLoading) {
        return (
            <div className="flex items-center justify-center h-screen">
                <div className="text-gray-600">Checking permissions...</div>
            </div>
        );
    }

    if ((hasAnyRole('ROLE_BILLOPS_ADMIN') || hasAnyRole('ROLE_BILLOPS_ADMIN_SUB')) && !hasAnyRole('ROLE_SUPER_ADMIN')) {
        if (!billopsRedirect) {
            // Profile fetch still in-flight — show spinner to avoid flash to wrong page
            return (
                <div className="flex items-center justify-center h-screen">
                    <div className="text-gray-600">Checking permissions...</div>
                </div>
            );
        }
        console.log('🚫 BILLOPS_ADMIN redirecting to:', billopsRedirect);
        return <Navigate to={billopsRedirect} replace />;
    }

    if (hasAnyRole('ROLE_BILLOPS') && !hasAnyRole('ROLE_XAMOPS') && !hasAnyRole('ROLE_SUPER_ADMIN')) {
        console.log('🚫 Restricted role detected, redirecting to BillOps dashboard');
        return <Navigate to="/billops-dashboard" replace />;
    }

    return <Outlet />;
};

// Onboarding modal controller — shows once per user/org on first login
const OnboardingController: React.FC = () => {
    const { authReady, userProfile, userRoles, hasAnyRole } = useAuth();
    const [showModal, setShowModal] = React.useState(false);

    React.useEffect(() => {
        if (!authReady || !userProfile || userRoles.length === 0) return;
        // Only trigger for XAMOPS / admin users — BillOps-only users have a separate onboarding path
        const isXamopsUser = hasAnyRole('ROLE_XAMOPS') || hasAnyRole('ROLE_ADMIN') || hasAnyRole('ROLE_SUPER_ADMIN');
        if (!isXamopsUser) return;

        const key = `xamops_onboarding_v1_${userProfile.id ?? userProfile.email}`;

        // Fast path: already marked done in this browser
        if (localStorage.getItem(key)) return;

        // Backend check: covers different devices, incognito, and org-wide (sub-users)
        apiFetch('/api/billops/admin/client-intake/has-submitted', { credentials: 'include' })
            .then(r => r.ok ? r.json() : { submitted: false })
            .then((data: { submitted: boolean }) => {
                if (data.submitted) {
                    // Cache the result locally so we skip the API call next time
                    localStorage.setItem(key, 'done');
                } else {
                    setShowModal(true);
                }
            })
            .catch(() => {
                // On API error, fall back to showing the modal
                setShowModal(true);
            });
    }, [authReady, userProfile, userRoles]);

    if (!showModal || !userProfile) return null;

    const handleClose = () => {
        const key = `xamops_onboarding_v1_${userProfile.id ?? userProfile.email}`;
        localStorage.setItem(key, 'done');
        setShowModal(false);
    };

    return (
        <OnboardingModal
            userEmail={userProfile.email}
            userName={userProfile.username}
            onClose={handleClose}
        />
    );
};

// Authenticated Layout - Just handles the visual wrapper for protected routes
const AuthenticatedLayout: React.FC = () => {
    const location = useLocation();
    const mainContentRef = React.useRef<HTMLDivElement>(null);
    const { theme } = useTheme();

    // Scroll to top when route changes
    React.useEffect(() => {
        console.log('🔄 [App] Route changed to:', location.pathname);
        if (mainContentRef.current) {
            mainContentRef.current.scrollTo(0, 0);
        }
    }, [location.pathname]);

    // Debug theme
    console.log('🌗 [App] Render - theme:', theme);

    return (
        <ErrorBoundary>
          <XamAiProvider>
          <PermissionGapProvider>
          {/* XamOps page access (own tab list + platform-wide rules), shared by Sidebar and the URL guard. */}
          <XamTabAccessProvider>
            <div className={clsx(
                'flex h-screen overflow-hidden',
                theme === 'dark' ? 'bg-[#020617] text-slate-100' : 'bg-white text-gray-900'
            )}>
                <Sidebar />
                {/* Header on top; below it the page and the XamAI drawer side by side. The drawer pushes the
                    page narrower (it reflows, never overlaid), and survives navigation because it lives here. */}
                <div className={clsx('flex-1 flex flex-col h-full min-w-0', 'lg:pl-[220px]')}>
                <Topbar />
                <div className="flex-1 flex min-h-0 relative">
                <div
                    id="main-content"
                    ref={mainContentRef}
                    className={clsx(
                        'flex-1 min-w-0 flex flex-col h-full overflow-y-auto relative scroll-smooth main-content-scroll',
                        theme === 'dark' ? 'bg-[#020617]' : 'bg-white'
                    )}
                    style={{ WebkitOverflowScrolling: 'touch' }}
                >
                    <TrialBanner />
                    {/* Permission gap alert: explains why data is missing when IAM policies are restricted */}
                    <PermissionGapBanner />
                    {/* Announcements written by BillOps admins for this client */}
                    {ANNOUNCEMENT_BANNER_PATHS.has(location.pathname) && <DashboardAnnouncementBanner />}
                    <AnimatePresence mode="wait" initial={false}>
                        {/* A new key per navigation re-enters the page; in-page navigations
                            (utils/inPageNavigation) keep their page's key so it stays mounted. */}
                        <motion.div
                            key={pageKeyOf(location)}
                            className="flex-1 pt-0"
                            initial={{ opacity: 0, y: 10 }}
                            animate={{ opacity: 1, y: 0 }}
                            exit={{ opacity: 0, y: -6 }}
                            transition={{ duration: 0.18, ease: 'easeOut' }}
                        >
                            <Suspense fallback={
                                // min-h approximates viewport minus topbar so the mark
                                // sits at the visual center, not high under the header
                                <div className="flex items-center justify-center w-full min-h-[calc(100dvh-160px)]">
                                    <XamOpsLoader size={56} delay={300} />
                                </div>
                            }>
                                {/* Blocks XamOps pages hidden for everyone by a platform-wide rule. */}
                                <XamTabRouteGuard>
                                    <Outlet />
                                </XamTabRouteGuard>
                            </Suspense>
                        </motion.div>
                    </AnimatePresence>
                </div>
                {/* XamAI assistant: read-only agent over XamOps data (Cmd/Ctrl+J) */}
                <XamAiDrawer />
                </div>
                </div>
                {/* Global Command Palette — open with Cmd+K / Ctrl+K */}
                <CommandPalette />
                {/* Incoming/active ticket calls — app-wide so a ring reaches an
                    admin on any page, not only the tickets list */}
                <CallCenter />
                {/* Admin Support Notifications - Background listener for ROLE_BILLOPS_ADMIN */}
                <AdminSupportNotificationListener />
                {/* User Support Notifications - Background listener for ROLE_XAMOPS users */}
                <UserSupportNotificationListener />
                {/* First-time user onboarding modal */}
                <OnboardingController />
            </div>
            <GooeyToaster position="bottom-right" />
            <UpdateBanner />
          </XamTabAccessProvider>
          </PermissionGapProvider>
          </XamAiProvider>
        </ErrorBoundary>
    );
};

// Main App Content (needs to be inside Router to use hooks)
const AppContent: React.FC = () => {
    return (
        <ThemeProvider>
            <TopbarProvider>
                <Routes>
                    {/* Login Route - No Auth/Account providers */}
                    <Route path="/" element={<LoginPage />} />

                    {/* Temporary: preview the branded loader at /loader-preview */}
                    <Route path="/loader-preview" element={<XamOpsLoader fullScreen />} />

                    {/* Public self-service signup & trial routes (no auth required) */}
                    <Route path="/signup/complete" element={<SignupCompletePage />} />
                    <Route path="/trial-expired" element={<TrialExpiredPage />} />
                    <Route path="/feedback" element={<FeedbackPage />} />

                    {/* Protected Routes Wrapper */}
                    <Route
                        element={
                            <ProtectedRoute>
                                <AuthenticatedLayout />
                            </ProtectedRoute>
                        }
                    >
                        {/* Route Change Handler - Forces remounts */}
                        <Route element={<RouteChangeHandler />}>
                            <Route element={<DashboardGuard />}>
                                <Route path="/unified-dashboard" element={<UnifiedDashboard />} />
                                <Route path="/dashboard" element={<Dashboard />} />
                                <Route path="/gcp-dashboard" element={<GcpDashboard />} />
                                <Route path="/azure-dashboard" element={<AzureDashboard />} />
                            </Route>

                            {/* Core FinOps & CloudOps Routes */}
                            <Route path="/azure-finops" element={<AzureFinOpsPage />} />
                            <Route path="/finops" element={<FinOpsPage />} />
                            <Route path="/gcp-finops" element={<GcpFinOpsPage />} />
                            <Route path="/cost" element={<CostPage />} />
                            <Route path="/gcp-cost" element={<GcpCostPage />} />
                            <Route path="/azure-cost" element={<AzureCostPage />} />
                            <Route path="/waste" element={<WastePage />} />
                            <Route path="/gcp-waste" element={<GcpWastePage />} />
                            <Route path="/azure-waste" element={<AzureWastePage />} />
                            <Route path="/rightsizing" element={<RightsizingPage />} />
                            <Route path="/gcp-rightsizing" element={<GcpRightsizingPage />} />
                            <Route path="/azure-rightsizing" element={<AzureRightsizingPage />} />
                            <Route path="/reservation" element={<ReservationPage />} />
                            <Route path="/gcp-reservations" element={<GcpReservationsPage />} />
                            <Route path="/azure-reservations" element={<AzureReservationsPage />} />
                            <Route path="/cloudsitter" element={<CloudSitterPage />} />
                            <Route path="/spot-automation" element={<AutoSpottingRoute canonical />} />
                            <Route path="/autospotting" element={<AutoSpottingRoute />} />
                            <Route path="/autospotting/groups/:groupId" element={<AutoSpottingRoute />} />
                            <Route path="/asg-detail" element={<LegacyAsgRoute legacy={<ASGDetailPage />} />} />
                            <Route path="/asg-config" element={<LegacyAsgRoute legacy={<ASGConfigPage />} />} />
                            <Route path="/flex-compute" element={<FlexComputePage />} />
                            <Route path="/ebs-rightsizing" element={<EbsRightsizingPage />} />
                            <Route path="/gcp-disk-rightsizing" element={<GcpDiskRightsizingPage />} />
                            <Route path="/azure-disk-rightsizing" element={<AzureDiskRightsizingPage />} />
                            <Route path="/cloudk8s" element={<CloudK8sPage />} />
                            <Route path="/gcp-cloudk8s" element={<GcpCloudK8sPage />} />
                            <Route path="/azure-cloudk8s" element={<AzureCloudK8sPage />} />
                            <Route path="/eks-details" element={<EksDetailsPage />} />
                            <Route path="/gke-details" element={<GkeDetailsPage />} />
                            <Route path="/aks-details" element={<AksDetailsPage />} />
                            <Route path="/security" element={<SecurityPage />} />
                            <Route path="/xamsecure" element={<Navigate to="/xamsecure/overview" replace />} />
                            <Route path="/xamsecure/:tab" element={<XamSecurePage />} />
                            <Route path="/xampulse" element={<Navigate to="/xampulse/overview" replace />} />
                            <Route path="/xampulse/hosts/:instanceId" element={<XamPulsePage />} />
                            <Route path="/xampulse/containers/:instanceId/:name" element={<XamPulsePage />} />
                            <Route path="/xampulse/:tab" element={<XamPulsePage />} />
                            <Route path="/xamlens" element={<Navigate to="/xamlens/datastores/all" replace />} />
                            <Route path="/xamlens/datastores/:datastoreTab" element={<XamLensPage />} />
                            <Route path="/xamlens/files/:filesTab" element={<XamLensPage />} />
                            <Route path="/xamlens/:tab" element={<XamLensPage />} />
                            <Route path="/gcp-security" element={<GcpSecurityPage />} />
                            <Route path="/azure-security" element={<AzureSecurityPage />} />
                            <Route path="/war" element={<AwsWarPage />} />
                            <Route path="/gcp-war" element={<GcpWarPage />} />
                            <Route path="/azure-war" element={<AzureWarPage />} />
                            <Route path="/performance" element={<PerformancePage />} />
                            <Route path="/gcp-performance" element={<GcpPerformancePage />} />
                            <Route path="/azure-performance" element={<AzurePerformancePage />} />
                            <Route path="/alerts" element={<AlertsPage />} />
                            <Route path="/gcp-alerts" element={<GcpAlertsPage />} />
                            <Route path="/azure-alerts" element={<AzureAlertsPage />} />
                            <Route path="/tickets" element={<TicketsPage />} />
                            <Route path="/ticket-detail" element={<TicketDetailPage />} />
                            <Route path="/cloudlist" element={<CloudListPage />} />
                            <Route path="/resource-labels" element={<ResourceLabelsPage />} />
                            <Route path="/cloudshell" element={<CloudShellPage />} />
                            <Route path="/account-manager" element={<AccountManagerPage />} />
                            <Route path="/cloudmap" element={<CloudMapPage />} />
                            <Route path="/gcp-cloudmap" element={<GcpCloudMapPage />} />
                            <Route path="/add-account" element={<AddAccountPage />} />
                            <Route path="/add-gcp-account" element={<AddGcpAccountPage />} />
                            <Route path="/add-github-config" element={<GitHubConfigPage />} />
                            <Route path="/devops-in-the-box" element={<DevOpsInTheBoxPage />} />
                            <Route path="/cicd-pipelines" element={<CICDPipelinesPage />} />
                            <Route path="/sonarqube" element={<SonarQubePage />} />
                            <Route path="/aiops" element={<AIOpsPage />} />
                            <Route path="/xamai" element={<XamAiPage />} />
                            <Route path="/aiops/agent-observability/*" element={<AgentObservabilityPage />} />
                            <Route path="/dataops" element={<DataOpsPage />} />
                            <Route path="/gcp-dataops" element={<GcpDataOpsPage />} />
                            <Route path="/azure-dataops" element={<AzureDataOpsPage />} />
                            <Route path="/sre" element={<SreIncidentsPage />} />
                            <Route path="/sre/incidents/knowledge" element={<SreKnowledgeReviewPage />} />
                            <Route path="/sre/incidents/:id" element={<SreIncidentDetailPage />} />
                            {/* Old SRE paths (bookmarks) land on the new incident list. */}
                            <Route path="/sre/investigations" element={<Navigate to="/sre" replace />} />
                            <Route path="/sre/investigations/:id" element={<Navigate to="/sre" replace />} />
                            <Route path="/sre/setup" element={<Navigate to="/sre" replace />} />

                            {/* MediaOps Routes */}
                            <Route path="/media-ops" element={<MediaOpsPage />} />
                            <Route path="/media-ops/transcode" element={<MediaOpsPage />} />
                            <Route path="/media-ops/streams" element={<MediaOpsPage />} />
                            <Route path="/media-ops/storage" element={<MediaOpsPage />} />
                            {/* Cost Savings hidden for now — redirect old links to Overview */}
                            <Route path="/media-ops/cost-savings" element={<Navigate to="/media-ops" replace />} />

                            {/* BillOps Routes */}
                            <Route path="/billops-dashboard" element={<BillOpsUserDashboardPage />} />
                            <Route path="/billops-billing" element={<BillingPage />} />
                            <Route path="/billops-invoices" element={<InvoicesPage />} />
                            <Route path="/billops-gcp-billing" element={<GcpBillingPage />} />
                            <Route path="/billops-client-details" element={<ClientDetailsPage />} />
                            <Route path="/billops-admin-demo-users" element={<BillOpsAdminDemoUsersPage />} />
                            <Route path="/billops-credits" element={<CreditsPage />} />
                            <Route path="/billops-tickets" element={<BillOpsTicketsPage />} />
                            <Route path="/billops-ticket-detail" element={<BillOpsTicketDetailPage />} />
                            <Route path="/billops-support-dashboard" element={<BillOpsSupportDashboardPage />} />
                            <Route path="/billops-admin-dashboard" element={<BillOpsAdminDashboardPage />} />
                            <Route path="/autospotting-admin" element={<AutoSpottingAdminDashboardPage />} />
                            <Route path="/billops-admin-kytte" element={<BillOpsAdminKyttePage />} />
                            <Route path="/billops-admin-autospotting" element={<AutoSpottingBillingAdminPage />} />
                            <Route path="/billops-admin-invoices" element={<BillOpsAdminInvoicesPage />} />
                            <Route path="/billops-admin-invoice-detail" element={<BillOpsAdminInvoiceDetailPage />} />
                            <Route path="/billops-admin-credits" element={<BillOpsAdminCreditsPage />} />
                            <Route path="/billops-admin-tickets" element={<BillOpsAdminTicketsPage />} />
                            <Route path="/billops-agreements" element={<AgreementsPage />} />
                            <Route path="/billops-admin-agreements" element={<BillOpsAdminAgreementsPage />} />
                            <Route path="/billops-admin-historical-billing" element={<BillOpsAdminMarketplaceBillingPage />} />
                            <Route path="/billops-client-intake" element={<BillOpsClientIntakePage />} />
                            <Route path="/marketplace-purchases" element={<MarketplacePurchasesPage />} />
                            <Route path="/workspace-licenses" element={<WorkspaceLicensesPage />} />
                            <Route path="/user-management" element={<UserManagementRedirect />} />
                            <Route path="/my-profile" element={<MyProfilePage />} />
                            <Route path="/complianceops" element={<ComplianceOpsPage />} />
                            <Route path="/soc2-program" element={<Navigate to="/soc2-program/overview" replace />} />
                            <Route path="/soc2-program/frameworks/:frameworkId/controls/:controlId" element={<Soc2ControlDetailPage />} />
                            <Route path="/soc2-program/frameworks/:frameworkId" element={<Soc2FrameworkDetailPage />} />
                            <Route path="/soc2-program/policies/:policyId" element={<Soc2PolicyDetailPage />} />
                            <Route path="/soc2-program/vendors/:vendorId" element={<Soc2VendorDetailPage />} />
                            <Route path="/soc2-program/risks/:riskId" element={<Soc2RiskDetailPage />} />
                            <Route path="/soc2-program/:tab" element={<Soc2ProgramPage />} />
                            <Route path="/billops-admin-user-manager" element={<BillOpsAdminUserManagerPage />} />
                            <Route path="/dspm-admin" element={<DspmAdminPage />} />
                            <Route path="/gcp-autospotting" element={<AutoSpottingRoute gcp />} />
                            <Route path="/azure-autospotting" element={<Navigate to="/azure-dashboard" replace />} />
                            <Route path="/gcp-cloudsitter" element={<GcpCloudSitterPage />} />
                            <Route path="/azure-cloudsitter" element={<AzureCloudSitterPage />} />
                            <Route path="/calculator" element={<CalculatorPage />} />
                            <Route path="/gcp-cloudlist" element={<GcpCloudListPage />} />
                            <Route path="/azure-cloudlist" element={<AzureCloudList />} />
                        </Route> {/* Close RouteChangeHandler */}

                        {/* Catch all - redirect to login */}
                        <Route path="*" element={<Navigate to="/" replace />} />
                    </Route> {/* Close ProtectedRoute wrapper */}
                </Routes>
            </TopbarProvider>
        </ThemeProvider>
    );
};

const MaintenanceGate: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const { isMaintenanceMode } = useMaintenanceMode();
  if (isMaintenanceMode) return <MaintenancePage />;
  return <>{children}</>;
};

const App: React.FC = () => {
    return (
        <QueryClientProvider client={queryClient}>
            <MaintenanceProvider>
                <MaintenanceGate>
                    <Router>
                        <AuthProvider>
                            <AccountProvider>
                                <VPCProvider>
                                    <EksDashboardCacheProvider>
                                        <AutoSpottingCacheProvider>
                                            {/* Inside AuthProvider: the call socket only opens
                                                once we know who the user is. */}
                                            <CallProvider>
                                                <AppContent />
                                            </CallProvider>
                                        </AutoSpottingCacheProvider>
                                    </EksDashboardCacheProvider>
                                </VPCProvider>
                            </AccountProvider>
                        </AuthProvider>
                    </Router>
                </MaintenanceGate>
            </MaintenanceProvider>
        </QueryClientProvider>
    );
};

export default App;
