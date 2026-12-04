/**
 * Sidebar Component
 *
 * Main navigation sidebar with account selection, role-based menu items, and responsive design
 *
 * Converted from: _sidebar.html
 */

import React, { useState, useCallback, useEffect } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { useAuth } from '../../contexts/AuthContext';
import { useAccounts } from '../../contexts/AccountContext';
import AccountSelector from './AccountSelector';
import NavItem from './NavItem';
import NavSection from './NavSection';
import SubNav from './SubNav';
import { useTheme } from '../../contexts/ThemeContext';
import { useXamTabAccess } from '../../contexts/XamTabAccessContext';
import { DSPM_ADMIN_ROLES, makeBillopsTabGate } from '../../constants/billopsAdminTabs';
import { XAMSECURE_SIDEBAR_TABS } from '../../constants/xamsecureTabs';
import { XAMLENS_HOME, XAMLENS_SIDEBAR_TABS } from '../../constants/xamlensTabs';
import { XAMPULSE_TABS } from '../../constants/xampulseTabs';
import { ClusterSectionsNav } from '../CloudK8s/shared/ClusterSectionsNav';
import { useKytteAccessFor } from '../../hooks/useKytte';
import clsx from 'clsx';

// XamSecure nested entries come from the tab catalog rather than a copy kept in step by hand.
// The copy that used to live here had drifted: Packages still read "Components" and the Code
// tab was missing entirely, so a shipped tab was reachable only by typing its URL.

const SOC2_SUBTABS: { id: string; label: string; icon: string; tooltip: string }[] = [
  { id: 'overview', label: 'Overview', icon: 'fas fa-gauge',
    tooltip: 'Audit readiness at a glance — control status, policies, tasks, personnel, vendors and open risks.' },
  { id: 'frameworks', label: 'Frameworks', icon: 'fas fa-layer-group',
    tooltip: 'Compliance frameworks (SOC 2) and their controls, mapped to Trust Service Criteria with status, policies and tasks.' },
  { id: 'policies', label: 'Policies', icon: 'fas fa-file-lines',
    tooltip: 'Security policy documents and their approval status — the written commitments behind each control.' },
  { id: 'evidence-tasks', label: 'Evidence & Tasks', icon: 'fas fa-clipboard-check',
    tooltip: 'Compliance tasks and the evidence collected for them, each with an owner and status.' },
  { id: 'documents', label: 'Documents', icon: 'fas fa-folder-open',
    tooltip: 'Required and optional evidence documents (policies, reports, diagrams) grouped by area, each tracked to completion.' },
  { id: 'personnel', label: 'Personnel', icon: 'fas fa-users',
    tooltip: 'People in scope for the audit — their roles, departments and access.' },
  { id: 'vendors', label: 'Vendors', icon: 'fas fa-building',
    tooltip: 'Third-party vendors and subprocessors, with inherent and residual risk ratings.' },
  { id: 'risks', label: 'Risks', icon: 'fas fa-triangle-exclamation',
    tooltip: 'Risk register — identified risks with severity, owner and treatment status.' },
  { id: 'integrations', label: 'Integrations', icon: 'fas fa-plug',
    tooltip: 'Connected tools that feed automated evidence into the program.' },
  { id: 'cloud-tests', label: 'Cloud Tests', icon: 'fas fa-cloud',
    tooltip: 'Automated cloud-security checks and their pass/fail findings across your cloud accounts.' },
];

const Sidebar: React.FC = () => {
  const { hasAnyRole } = useAuth();
  const { selectedAccountDisplay, accounts, selectedAccountIds } = useAccounts();
  const { theme } = useTheme();
  const location = useLocation();

  // Fetch billops team profile to get isPrimaryUser + allowedTabs for ROLE_BILLOPS_ADMIN / ROLE_BILLOPS_ADMIN_SUB
  // undefined = still loading, null = loaded (primary user / no restrictions), object = loaded sub-user
  const isBillopsAdminAny = hasAnyRole('ROLE_BILLOPS_ADMIN') || hasAnyRole('ROLE_BILLOPS_ADMIN_SUB');
  // Always start as undefined (loading) — isBillopsAdminAny is false at mount while roles are still
  // being fetched, so we cannot use it as the initial value or the profile would never be fetched.
  const [billopsProfile, setBillopsProfile] = useState<{ isPrimaryUser: boolean; allowedTabs: string[] } | null | undefined>(undefined);

  useEffect(() => {
    if (isBillopsAdminAny) {
      setBillopsProfile(undefined); // show skeleton while fetching
      fetch('/api/billops/team/profile', { credentials: 'include' })
        .then(r => r.ok ? r.json() : null)
        .then(data => {
          setBillopsProfile(data ? {
            isPrimaryUser: !!data.isPrimaryUser,
            allowedTabs: data.allowedTabs || []
          } : null);
        })
        .catch(() => setBillopsProfile(null));
    } else {
      // Roles not yet loaded or user is not a billops admin — keep undefined until roles resolve.
      // Once isBillopsAdminAny becomes true this effect re-runs and fetches the profile.
    }
  }, [isBillopsAdminAny]);

  // undefined = profile still loading; hide all admin tabs until resolved
  const billopsProfileLoading = billopsProfile === undefined;
  /**
   * Admin nav gate, driven purely by the assigned section list: no sections = full admin sidebar,
   * one or more = exactly those. Same rule as the XamOps side (makeBillopsTabGate), and the same
   * rule the picker in the BillOps admin User Manager states.
   *
   * It used to additionally require the user to be a sub-user, which meant a primary admin was
   * handed the whole sidebar no matter what had been selected for them — so restricting one from
   * the User Manager had no visible effect. Keying off the list alone fixes that and changes
   * nothing for anyone unrestricted, who has an empty list either way.
   */
  const billopsGate = makeBillopsTabGate(billopsProfile?.allowedTabs);
  const isTabAllowed = (tabKey: string): boolean => {
    // Only BillOps admins have an admin section list. For anyone else reaching these items —
    // ROLE_SUPER_ADMIN, which gets the User Manager without being a BillOps admin — no profile is
    // ever fetched, so `billopsProfileLoading` would stay true and gate them out permanently.
    if (!isBillopsAdminAny) return true;
    if (billopsProfileLoading) return false; // hide everything until we know access
    return billopsGate.isTabAllowed(tabKey);
  };
  // Separate from the gate above: "My Team" manages the sub-users a primary admin created, so it
  // is about position in the user tree rather than about section access.
  const isAdminSubUser = hasAnyRole('ROLE_BILLOPS_ADMIN') && !hasAnyRole('ROLE_BILLOPS_ADMIN_SUB') && billopsProfile !== null && billopsProfile !== undefined && !billopsProfile.isPrimaryUser;

  // ── XamOps sidebar module/tab access ──
  // From XamTabAccessContext, which reads /api/xamops/team/profile once for the Sidebar and the URL
  // guard. Combines the user's own allowedTabs (empty = full sidebar, a list = exactly those tabs)
  // with the platform-wide rules set in the BillOps admin User Manager → XamOps Page Visibility
  // (HIDE removes a page for everyone, GRANT adds it for everyone, minus per-user exceptions).
  // While the first profile request is in flight the XamOps nav renders as a skeleton (below).
  const { isXamops, loaded: xamAccessLoaded, gate: xamGate, dspmEnabled } = useXamTabAccess();
  const isXamTabAllowed = xamGate.isTabAllowed;
  const isXamModuleAllowed = xamGate.isModuleAllowed;
  // AIOps > Agent Observability (Kytte) is Xammer's own agent data: listed only when the backend
  // lets this user read it with the current dropdown selection (admins, or Xammer's own AWS account
  // selected). Asked only of users who can see AIOps, and again when the selection changes.
  const showsAiops = (hasAnyRole('ROLE_XAMOPS') || hasAnyRole('ROLE_SUPER_ADMIN'))
    && xamAccessLoaded && isXamModuleAllowed('cloudops') && isXamTabAllowed('cloudops-aiops');
  const kytteAccess = useKytteAccessFor((selectedAccountIds ?? []).join(','), showsAiops);

  // Whether this org holds XamLens (the Matters.ai DSPM add-on) only decides the "Locked" pill: the
  // module is listed either way so its Request access screen stays reachable. Not before the profile
  // has loaded, or every entitled org would see the pill flash on each page load.
  const xamLensLocked = isXamops && xamAccessLoaded && !dspmEnabled;

  // Dropdown state - only one can be open at a time
  const [openDropdown, setOpenDropdown] = useState<string | null>(null);
  const [accountSelectorOpen, setAccountSelectorOpen] = useState(false);
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);

  /**
   * Toggle dropdown (only one can be open at a time)
   */
  const toggleDropdown = useCallback((dropdownId: string) => {
    setOpenDropdown(prev => (prev === dropdownId ? null : dropdownId));
  }, []);

  // Auto-open the section that owns the current route
  useEffect(() => {
    const path = location.pathname;
    const finopsRoutes = ['/cost', '/gcp-cost', '/azure-cost', '/reservation', '/gcp-reservations', '/azure-reservations',
      '/finops', '/gcp-finops', '/azure-finops', '/waste', '/gcp-waste', '/azure-waste',
      '/rightsizing', '/gcp-rightsizing', '/azure-rightsizing', '/ebs-rightsizing', '/gcp-disk-rightsizing',
      '/cloudsitter', '/gcp-cloudsitter', '/azure-cloudsitter', '/flex-compute', '/autospotting', '/gcp-autospotting'];
    const cloudopsRoutes = ['/cloudk8s', '/gcp-cloudk8s', '/azure-cloudk8s', '/eks-details', '/aks-details',
      '/sonarqube', '/cicd-pipelines', '/devops-in-the-box', '/aiops', '/dataops', '/gcp-dataops', '/azure-dataops', '/ebs-rightsizing'];
    const ticketsRoutes = ['/tickets', '/billops-tickets'];
    const secopsRoutes = ['/xamsecure', '/xamlens', '/security', '/gcp-security', '/azure-security', '/war', '/gcp-war', '/azure-war', '/complianceops', '/soc2-program',
      '/performance', '/gcp-performance', '/azure-performance', '/alerts', '/gcp-alerts', '/azure-alerts'];
    const licensesRoutes = ['/marketplace-purchases', '/workspace-licenses', '/isv-metering'];
    const observabilityRoutes = ['/observability', '/grafana-dashboard'];
    const xampulseRoutes = ['/xampulse'];
    const sreRoutes = ['/sre'];
    const mediaopsRoutes = ['/media-ops'];
    // const accessopsRoutes = ['/identity/users', '/identity/groups', '/identity/audit'];

    if (finopsRoutes.some(r => path.startsWith(r))) setOpenDropdown('finops');
    else if (cloudopsRoutes.some(r => path.startsWith(r))) setOpenDropdown('cloudops');
    else if (ticketsRoutes.some(r => path.startsWith(r))) setOpenDropdown('tickets');
    else if (secopsRoutes.some(r => path.startsWith(r))) setOpenDropdown('security');
    else if (licensesRoutes.some(r => path.startsWith(r))) setOpenDropdown('licenses');
    else if (observabilityRoutes.some(r => path.startsWith(r))) setOpenDropdown('observability');
    else if (xampulseRoutes.some(r => path.startsWith(r))) setOpenDropdown('xampulse');
    else if (sreRoutes.some(r => path.startsWith(r))) setOpenDropdown('sre');
    else if (mediaopsRoutes.some(r => path.startsWith(r))) setOpenDropdown('mediaops');
    // else if (accessopsRoutes.some(r => path.startsWith(r))) setOpenDropdown('accessops');
  }, [location.pathname]);

  /**
   * Close account selector
   */
  const closeAccountSelector = useCallback(() => {
    setAccountSelectorOpen(false);
  }, []);

  /**
   * Toggle mobile menu
   */
  const toggleMobileMenu = useCallback(() => {
    setMobileMenuOpen(prev => !prev);
  }, []);

  /**
   * Close mobile menu
   */
  const closeMobileMenu = useCallback(() => {
    setMobileMenuOpen(false);
  }, []);

  /**
   * Get billing URL based on selected account provider
   */
  const getBillingUrl = useCallback((): string => {
    if (selectedAccountIds.length > 0) {
      const selectedAccount = accounts.find(acc => acc.id === selectedAccountIds[0]);
      if (selectedAccount) {
        switch (selectedAccount.provider) {
          case 'GCP':
            return '/billops-gcp-billing';
          case 'Azure':
            return '/billops-billing';
          case 'AWS':
          default:
            return '/billops-billing';
        }
      }
    }
    return '/billops-billing';
  }, [selectedAccountIds, accounts]);

  /**
   * Check if current path matches the nav item
   */
  const isActive = useCallback((path: string) => {
    if (path === '/' && location.pathname === '/') return true;
    if (path !== '/' && location.pathname.startsWith(path)) return true;
    return false;
  }, [location.pathname]);

  return (
    <>
      {/* Mobile Hamburger Button */}
      <button
        onClick={toggleMobileMenu}
        className="lg:hidden fixed top-3 left-3 z-50 p-2 rounded-md border border-[rgba(0,0,0,0.06)] bg-white text-[rgba(0,0,0,0.6)] hover:bg-[rgba(0,0,0,0.06)] transition-colors"
        aria-label="Toggle sidebar menu"
      >
        <svg className="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
          <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M4 6h16M4 12h16M4 18h16" />
        </svg>
      </button>

      {/* Mobile Overlay */}
      {mobileMenuOpen && (
        <div
          className="lg:hidden fixed inset-0 bg-black/20 z-20"
          onClick={closeMobileMenu}
        />
      )}

      {/* Sidebar Container — 220px */}
      <div
        className={clsx(
          'fixed inset-y-0 left-0 flex flex-col transition-[transform,background-color] duration-200 ease-in-out z-40 w-[220px] border-r',
          theme === 'dark' ? 'bg-[#0d0d0f] border-[rgba(255,255,255,0.07)]' : 'bg-[#fafafa] border-[rgba(0,0,0,0.06)]',
          mobileMenuOpen ? 'translate-x-0' : '-translate-x-full lg:translate-x-0'
        )}
      >
        {/* Header — 48px, logo + wordmark */}
        <div className="h-12 flex items-center px-3 flex-shrink-0">
          <Link
            to="/unified-dashboard"
            className="flex items-center gap-2.5 hover:opacity-80 transition-opacity"
          >
            <img
              src="/icons/XamOps.png"
              alt="XamOps Logo"
              className="w-6 h-6 object-contain flex-shrink-0"
            />
            <span
              className="text-[18px] font-bold leading-7 text-nowrap"
              style={{ fontFamily: "'Barlow Condensed', 'Inter', sans-serif", letterSpacing: '0px', color: theme === 'dark' ? 'rgb(255,255,255)' : 'rgb(17,24,39)', fontStretch: '100%' }}
            >
              XamOps
            </span>
          </Link>
        </div>

        {/* Account Selector */}
        {!isBillopsAdminAny && (
          <div className="px-2 py-2">
            <AccountSelector
              isOpen={accountSelectorOpen}
              onToggle={() => setAccountSelectorOpen(prev => !prev)}
              onClose={closeAccountSelector}
            />
          </div>
        )}

        {/* Navigation Menu */}
        <div className="flex-1 overflow-y-auto sidebar-scroll px-2 py-2 space-y-0.5">

          {/* ROLE_BILLOPS (Non-Admin) Specific Items */}
          {hasAnyRole('ROLE_BILLOPS') && !hasAnyRole('ROLE_XAMOPS') && (
            <>
              <NavItem href="/billops-dashboard" icon="fas fa-tachometer-alt" label="Dashboard" isActive={isActive('/billops-dashboard')} />
              <NavItem href={getBillingUrl()} icon="fas fa-dollar-sign" label="Billing" isActive={isActive('/billops-billing')} />
              <NavItem href="/billops-invoices" icon="fas fa-file-invoice" label="Invoices" isActive={isActive('/billops-invoices')} />
              <NavItem href="/billops-credits" icon="fas fa-coins" label="Credits" isActive={isActive('/billops-credits')} />
              <NavItem href="/billops-tickets" icon="fas fa-ticket-alt" label="Tickets" isActive={isActive('/billops-tickets')} />
              <NavItem href="/billops-agreements" icon="fas fa-file-contract" label="Agreements" isActive={isActive('/billops-agreements')} />
            </>
          )}

          {/* ROLE_BILLOPS_ADMIN / ROLE_BILLOPS_ADMIN_SUB Specific Items */}
          {isBillopsAdminAny && (
            <>
              {billopsProfileLoading ? (
                [1, 2, 3].map(i => (
                  <div key={i} className={`mx-2 my-0.5 h-[33px] rounded-md animate-pulse ${theme === 'dark' ? 'bg-[rgba(255,255,255,0.06)]' : 'bg-[rgba(0,0,0,0.04)]'}`} />
                ))
              ) : (
                <>
                  {isTabAllowed('admin-dashboard') && <NavItem href="/billops-admin-dashboard" icon="fas fa-chart-bar" label="Dashboard" isActive={isActive('/billops-admin-dashboard')} />}
                  {isTabAllowed('support-inbox') && <NavItem href="/billops-support-dashboard" icon="fas fa-headset" label="Chat" isActive={isActive('/billops-support-dashboard')} />}
                  {isTabAllowed('all-tickets') && <NavItem href="/billops-admin-tickets" icon="fas fa-ticket-alt" label="Tickets" isActive={isActive('/billops-admin-tickets')} />}
                  {isTabAllowed('all-invoices') && <NavItem href="/billops-admin-invoices" icon="fas fa-file-invoice" label="Billing" isActive={isActive('/billops-admin-invoices')} />}
                  {isTabAllowed('credit-requests') && <NavItem href="/billops-admin-credits" icon="fas fa-coins" label="Credit" isActive={isActive('/billops-admin-credits')} />}
                  {isTabAllowed('client-details') && <NavItem href="/billops-client-details" icon="fas fa-users-cog" label="Accounts" isActive={isActive('/billops-client-details')} />}
                  {/* Demo Users — a sub-item of Accounts: the real, stored sign-in activity of
                      everyone who has logged in on the demo host (demo.xamops.com). */}
                  {isTabAllowed('demo-users') && <NavItem href="/billops-admin-demo-users" icon="fas fa-user-clock" label="Demo Users" isActive={isActive('/billops-admin-demo-users')} />}
                  {isTabAllowed('agreement-admin') && <NavItem href="/billops-admin-agreements" icon="fas fa-file-signature" label="Agreement" isActive={isActive('/billops-admin-agreements')} />}
                  {isTabAllowed('autospotting-admin') && <NavItem href="/autospotting-admin" icon="fas fa-magic" label="AutoSpotting" isActive={isActive('/autospotting-admin')} />}
                  {isTabAllowed('kytte-admin') && <NavItem href="/billops-admin-kytte" icon="fas fa-satellite-dish" label="AIOps Admin" isActive={isActive('/billops-admin-kytte')} />}
                  {isTabAllowed('historical-billing') && <NavItem href="/billops-admin-historical-billing" icon="fas fa-history" label="Historical Billing" isActive={isActive('/billops-admin-historical-billing')} />}
                  {isTabAllowed('autospotting-billing') && <NavItem href="/billops-admin-autospotting" icon="fas fa-file-contract" label="AutoSpotting Billing" isActive={isActive('/billops-admin-autospotting')} />}
                  {isTabAllowed('client-intake') && <NavItem href="/billops-client-intake" icon="fas fa-clipboard-list" label="Client Intake" isActive={isActive('/billops-client-intake')} />}
                  {/* DSPM add-on administration: org -> Matters project mappings, the per-customer API
                      keys and the access audit trail. Sits next to Accounts because it is the other
                      place a customer's entitlements are granted. Shown only to the roles its API
                      admits, so not to BillOps sub-admins. */}
                  {isTabAllowed('dspm-admin') && hasAnyRole(DSPM_ADMIN_ROLES) && <NavItem href="/dspm-admin" icon="fas fa-database" label="XamLens" isActive={isActive('/dspm-admin')} />}
                </>
              )}
            </>
          )}

          {/* Standard Cloud Ops / FinOps Sections */}
          {/* Skeleton until the XamOps profile answers: drawing the full nav first and removing hidden
              pages a moment later made a page hidden for everyone flash on every reload. */}
          {(hasAnyRole('ROLE_XAMOPS') || hasAnyRole('ROLE_SUPER_ADMIN')) && (isXamops && !xamAccessLoaded ? (
            [1, 2, 3, 4, 5, 6].map(i => (
              <div key={i} className={`mx-2 my-0.5 h-[33px] rounded-md animate-pulse ${theme === 'dark' ? 'bg-[rgba(255,255,255,0.06)]' : 'bg-[rgba(0,0,0,0.04)]'}`} />
            ))
          ) : (
            <>
              {isXamTabAllowed('account-dashboard') && (
                <NavItem
                  href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-dashboard' : selectedAccountDisplay.provider === 'Azure' ? '/azure-dashboard' : '/dashboard'}
                  icon="fas fa-chart-line"
                  label="Account Dashboard"
                  gradientClass="from-blue-500 to-indigo-600"
                  isActive={isActive('/dashboard')}
                />
              )}

              {isXamModuleAllowed('finops') && (
              <NavSection
                icon="fas fa-dollar-sign"
                label="FinOps"
                gradientClass="from-green-500 to-teal-600"
                isOpen={openDropdown === 'finops'}
                onToggle={() => toggleDropdown('finops')}
              >
                {isXamTabAllowed('finops-cost') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-cost' : selectedAccountDisplay.provider === 'Azure' ? '/azure-cost' : '/cost'} icon="fas fa-dollar-sign" label="Cost Management" isActive={isActive('/cost') || isActive('/gcp-cost') || isActive('/azure-cost')} />}
                {isXamTabAllowed('finops-reservations') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-reservations' : selectedAccountDisplay.provider === 'Azure' ? '/azure-reservations' : '/reservation'} icon="fas fa-file-contract" label="Reservations" isActive={isActive('/reservation') || isActive('/gcp-reservations') || isActive('/azure-reservations')} />}
                {isXamTabAllowed('finops-reports') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-finops' : selectedAccountDisplay.provider === 'Azure' ? '/azure-finops' : '/finops'} icon="fas fa-file-invoice-dollar" label="FinOps Reports" isActive={isActive('/finops') || isActive('/gcp-finops') || isActive('/azure-finops')} />}
                {isXamTabAllowed('finops-waste') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-waste' : selectedAccountDisplay.provider === 'Azure' ? '/azure-waste' : '/waste'} icon="fas fa-recycle" label="Waste Management" isActive={isActive('/waste') || isActive('/gcp-waste') || isActive('/azure-waste')} />}
                {isXamTabAllowed('finops-rightsizing') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-rightsizing' : selectedAccountDisplay.provider === 'Azure' ? '/azure-rightsizing' : '/rightsizing'} icon="fas fa-compress-arrows-alt" label="Rightsizing" isActive={isActive('/rightsizing') || isActive('/gcp-rightsizing') || isActive('/azure-rightsizing')} />}
                {/* Provider-derived href, matching every other item in this section. The two
                    provider-specific blocks this replaces covered AWS and GCP only, so
                    /azure-disk-rightsizing — which exists as a route and in PROVIDER_PAGE_MAP —
                    had no way in from the nav. */}
                {isXamTabAllowed('finops-disk-rightsizing') && (
                  <NavItem
                    href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-disk-rightsizing' : selectedAccountDisplay.provider === 'Azure' ? '/azure-disk-rightsizing' : '/ebs-rightsizing'}
                    icon="fas fa-hdd"
                    label="Disk Rightsizing"
                    isActive={isActive('/ebs-rightsizing') || isActive('/gcp-disk-rightsizing') || isActive('/azure-disk-rightsizing')}
                  />
                )}
                {selectedAccountDisplay.provider === 'AWS' && (
                  <>
                    {isXamTabAllowed('finops-cloudsitter') && <NavItem href="/cloudsitter" icon="fas fa-clock" label="CloudSitter" isActive={isActive('/cloudsitter')} />}
                    {isXamTabAllowed('finops-flex-compute') && <NavItem href="/flex-compute" icon="fas fa-microchip" label="Flex Compute" isActive={isActive('/flex-compute')} />}
                    {isXamTabAllowed('finops-autospotting') && <NavItem href="/autospotting" icon="fas fa-magic" label="AutoSpotting" isActive={isActive('/autospotting')} />}
                  </>
                )}
                {selectedAccountDisplay.provider === 'GCP' && (
                  <>
                    {isXamTabAllowed('finops-cloudsitter') && <NavItem href="/gcp-cloudsitter" icon="fas fa-clock" label="CloudSitter" isActive={isActive('/gcp-cloudsitter')} />}
                    {isXamTabAllowed('finops-autospotting') && <NavItem href="/gcp-autospotting" icon="" iconSrc="/icons/gcp-compute-engine.png" label="AutoSpotting" isActive={isActive('/gcp-autospotting')} />}
                  </>
                )}
                {selectedAccountDisplay.provider === 'Azure' && (
                  <>
                    {isXamTabAllowed('finops-cloudsitter') && <NavItem href="/azure-cloudsitter" icon="fas fa-clock" label="CloudSitter" isActive={isActive('/azure-cloudsitter')} />}
                  </>
                )}
              </NavSection>
              )}

              {isXamModuleAllowed('cloudops') && (
              <NavSection
                icon="fas fa-server"
                label="CloudOps"
                gradientClass="from-indigo-500 to-purple-600"
                isOpen={openDropdown === 'cloudops'}
                onToggle={() => toggleDropdown('cloudops')}
              >
                {/* CloudK8s, and on an EKS cluster page that cluster's sections (Addendum 1), laid out
                    like XamSecure below. */}
                {isXamTabAllowed('cloudops-cloudk8s') && (
                  <>
                    <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-cloudk8s' : selectedAccountDisplay.provider === 'Azure' ? '/azure-cloudk8s' : '/cloudk8s'} icon="fas fa-dharmachakra" label="CloudK8s" isActive={isActive('/cloudk8s') || isActive('/eks-details') || isActive('/azure-cloudk8s') || isActive('/aks-details')} />
                    <ClusterSectionsNav dark={theme === 'dark'} />
                  </>
                )}
                {isXamTabAllowed('cloudops-code-quality') && <NavItem href="/sonarqube" icon="fas fa-chart-line" label="Code Quality" isActive={isActive('/sonarqube')} />}
                {isXamTabAllowed('cloudops-cicd') && <NavItem href="/cicd-pipelines" icon="fas fa-cogs" label="CICD Pipelines" isActive={isActive('/cicd-pipelines')} />}
                {isXamTabAllowed('cloudops-devops-box') && <NavItem href="/devops-in-the-box" icon="fas fa-toolbox" label="DevOps-in-the-Box" isActive={isActive('/devops-in-the-box')} />}
                {isXamTabAllowed('cloudops-aiops') && (
                  <>
                    <NavItem href="/aiops" icon="fas fa-brain" label="AIOps" isActive={isActive('/aiops')} />
                    {kytteAccess === true && (
                      <SubNav isOpen={location.pathname.startsWith('/aiops')} dark={theme === 'dark'}>
                        <NavItem href="/aiops/agent-observability" icon="fas fa-satellite-dish" label="Agent Observability"
                          isActive={location.pathname.startsWith('/aiops/agent-observability')}
                          tooltip="Xammer's agent traces, issues and detectors from Kytte" />
                      </SubNav>
                    )}
                  </>
                )}
                {isXamTabAllowed('cloudops-dbops') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-dataops' : selectedAccountDisplay.provider === 'Azure' ? '/azure-dataops' : '/dataops'} icon="fas fa-database" label="DbOps" isActive={isActive('/dataops') || isActive('/gcp-dataops') || isActive('/azure-dataops')} />}
              </NavSection>
              )}

              {isXamModuleAllowed('secops') && (
              <NavSection
                icon="fas fa-shield-alt"
                label="SecOps"
                gradientClass="from-red-500 to-orange-600"
                isOpen={openDropdown === 'security'}
                onToggle={() => toggleDropdown('security')}
              >
                {isXamTabAllowed('secops-security-center') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-security' : selectedAccountDisplay.provider === 'Azure' ? '/azure-security' : '/security'} icon="fas fa-shield-alt" label="Security Center" isActive={isActive('/security') || isActive('/gcp-security') || isActive('/azure-security')} />}
                {isXamTabAllowed('secops-war') && <NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-war' : selectedAccountDisplay.provider === 'Azure' ? '/azure-war' : '/war'} icon="fas fa-crosshairs" label="WAR" isActive={isActive('/war') || isActive('/gcp-war') || isActive('/azure-war')} tooltip="Workload Attack-surface Review — infrastructure exposure to attackers and crypto-miners" />}
                {isXamTabAllowed('secops-xamsecure') && (
                  <>
                    <NavItem href="/xamsecure/overview" icon="fas fa-user-shield" label="XamSecure" isActive={isActive('/xamsecure')} />
                    <SubNav isOpen={location.pathname.startsWith('/xamsecure')} dark={theme === 'dark'}>
                      {XAMSECURE_SIDEBAR_TABS.map((s) => (
                        <NavItem
                          key={s.id}
                          href={`/xamsecure/${s.id}`}
                          icon={s.icon}
                          label={s.label}
                          isActive={location.pathname === `/xamsecure/${s.id}`}
                        />
                      ))}
                    </SubNav>
                  </>
                )}
                {/* XamLens (DSPM, Matters.ai), laid out like XamSecure above. Listed even when the org has
                    not bought it, with a Locked pill, so the Request access screen stays reachable. */}
                {isXamTabAllowed('secops-xamlens') && (
                  <>
                    <NavItem
                      href={XAMLENS_HOME}
                      icon="fas fa-eye"
                      label="XamLens"
                      badge={xamLensLocked ? 'Locked' : undefined}
                      tooltip={xamLensLocked ? 'Not enabled for your organisation — open it to request access' : undefined}
                      isActive={isActive('/xamlens')}
                    />
                    <SubNav isOpen={location.pathname.startsWith('/xamlens')} dark={theme === 'dark'}>
                      {XAMLENS_SIDEBAR_TABS.map((t, i) => (
                        <React.Fragment key={t.id}>
                          {/* The console's section label ("DATA INVENTORY"), once, before its first entry. Muted
                              but above 4.5:1 on the sidebar in both themes. */}
                          {t.section && t.section !== XAMLENS_SIDEBAR_TABS[i - 1]?.section && (
                            <p className={clsx(
                              'px-2.5 pt-2 pb-1 text-[10px] font-semibold uppercase tracking-widest',
                              theme === 'dark' ? 'text-[rgba(255,255,255,0.5)]' : 'text-[rgba(0,0,0,0.55)]'
                            )}>
                              {t.section}
                            </p>
                          )}
                          <NavItem
                            href={t.href}
                            icon={t.icon}
                            label={t.label}
                            isActive={location.pathname.startsWith(t.activePrefix)}
                          />
                        </React.Fragment>
                      ))}
                    </SubNav>
                  </>
                )}
                {isXamTabAllowed('secops-compliance') && <NavItem href="/complianceops" icon="fas fa-file-contract" label="ComplianceOps" isActive={isActive('/complianceops')} />}
                {isXamTabAllowed('secops-compliance') && (
                  <>
                    <NavItem href="/soc2-program/overview" icon="fas fa-clipboard-check" label="Program" isActive={isActive('/soc2-program')} />
                    <SubNav isOpen={location.pathname.startsWith('/soc2-program')} dark={theme === 'dark'}>
                      {SOC2_SUBTABS.map((s) => (
                        <NavItem
                          key={s.id}
                          href={`/soc2-program/${s.id}`}
                          icon={s.icon}
                          label={s.label}
                          tooltip={s.tooltip}
                          isActive={location.pathname === `/soc2-program/${s.id}`}
                        />
                      ))}
                    </SubNav>
                  </>
                )}
                {isXamTabAllowed('secops-performance') &&<NavItem href={selectedAccountDisplay.provider === 'GCP' ? '/gcp-performance' : selectedAccountDisplay.provider === 'Azure' ? '/azure-performance' : '/performance'} icon="fas fa-chart-line" label="Performance Insights" isActive={isActive('/performance') || isActive('/gcp-performance') || isActive('/azure-performance')} />}
              </NavSection>
              )}



              {isXamModuleAllowed('observability') && (
              <NavSection
                icon="fas fa-satellite-dish"
                label="Observability"
                gradientClass="from-violet-500 to-purple-600"
                badge="Beta"
                isOpen={openDropdown === 'observability'}
                onToggle={() => toggleDropdown('observability')}
              >
                {isXamTabAllowed('obs-overview') && <NavItem href="/observability" icon="fas fa-chart-pie" label="Overview" isActive={location.pathname === '/observability'} />}
                {isXamTabAllowed('obs-logs') && <NavItem href="/observability/logs" icon="fas fa-list-alt" label="Logs" isActive={isActive('/observability/logs')} />}
                {isXamTabAllowed('obs-metrics') && <NavItem href="/observability/metrics" icon="fas fa-chart-line" label="Metrics" isActive={isActive('/observability/metrics')} />}
                {isXamTabAllowed('obs-traces') && <NavItem href="/observability/traces" icon="fas fa-project-diagram" label="Traces" isActive={isActive('/observability/traces')} />}
                {isXamTabAllowed('obs-alerts') && <NavItem href="/observability/alerts" icon="fas fa-bell" label="Alerts" isActive={isActive('/observability/alerts')} />}
                {isXamTabAllowed('obs-setup') && <NavItem href="/observability/setup" icon="fas fa-cog" label="Setup" isActive={isActive('/observability/setup')} />}
                {isXamTabAllowed('obs-grafana') && <NavItem href="/grafana-dashboard" icon="fas fa-chart-line" label="Grafana" isActive={isActive('/grafana-dashboard')} />}
              </NavSection>
              )}
              {/* XamPulse (Observability 1.0): its own top-level entry with its own sub-tabs, next to the Beta entry above. */}
              {isXamModuleAllowed('xampulse') && (
              <NavSection
                icon="fas fa-heart-pulse"
                label="XamPulse"
                gradientClass="from-teal-500 to-cyan-600"
                isOpen={openDropdown === 'xampulse'}
                onToggle={() => toggleDropdown('xampulse')}
              >
                {XAMPULSE_TABS.map((t) => isXamTabAllowed(t.accessKey) && (
                  <NavItem key={t.id} href={`/xampulse/${t.id}`} icon={t.icon} label={t.label} isActive={location.pathname.startsWith(`/xampulse/${t.id}`) || (t.id === 'hosts' && location.pathname.startsWith('/xampulse/hosts'))} />
                ))}
              </NavSection>
              )}

              {isXamModuleAllowed('sre') && (
              <NavSection
                icon="fas fa-stethoscope"
                label="SRE"
                gradientClass="from-indigo-500 to-violet-600"
                badge="Coming Soon"
                isOpen={openDropdown === 'sre'}
                onToggle={() => toggleDropdown('sre')}
              >
                {isXamTabAllowed('sre-dashboard') && <NavItem href="/sre" icon="fas fa-chart-pie" label="Dashboard" isActive={location.pathname === '/sre'} />}
                {isXamTabAllowed('sre-investigations') && <NavItem href="/sre/investigations" icon="fas fa-search" label="Investigations" isActive={isActive('/sre/investigations')} />}
                {isXamTabAllowed('sre-setup') && <NavItem href="/sre/setup" icon="fas fa-cog" label="Setup" isActive={isActive('/sre/setup')} />}
              </NavSection>
              )}

              {isXamModuleAllowed('mediaops') && (
              <NavSection
                icon="fas fa-film"
                label="MediaOps"
                gradientClass="from-pink-500 to-rose-600"
                badge="Beta"
                isOpen={openDropdown === 'mediaops'}
                onToggle={() => toggleDropdown('mediaops')}
              >
                {isXamTabAllowed('mediaops-overview') && <NavItem href="/media-ops" icon="fas fa-chart-pie" label="Overview" isActive={location.pathname === '/media-ops'} />}
                {isXamTabAllowed('mediaops-transcode') && <NavItem href="/media-ops/transcode" icon="fas fa-exchange-alt" label="Transcoding Jobs" isActive={isActive('/media-ops/transcode')} />}
                {isXamTabAllowed('mediaops-streams') && <NavItem href="/media-ops/streams" icon="fas fa-broadcast-tower" label="Live Streams" isActive={isActive('/media-ops/streams')} />}
                {isXamTabAllowed('mediaops-storage') && <NavItem href="/media-ops/storage" icon="fas fa-database" label="Media Storage" isActive={isActive('/media-ops/storage')} />}
                {/* Cost Savings hidden for now — re-enable by uncommenting.
                {isXamTabAllowed('mediaops-cost-savings') && <NavItem href="/media-ops/cost-savings" icon="fas fa-piggy-bank" label="Cost Savings" isActive={isActive('/media-ops/cost-savings')} />}
                */}
              </NavSection>
              )}

              {isXamModuleAllowed('licenses') && (
              <NavSection
                icon="fas fa-key"
                label="Licenses"
                gradientClass="from-cyan-500 to-blue-600"
                isOpen={openDropdown === 'licenses'}
                onToggle={() => toggleDropdown('licenses')}
              >
                {isXamTabAllowed('licenses-marketops') && <NavItem href="/marketplace-purchases" icon="fas fa-store" label="MarketOps" isActive={isActive('/marketplace-purchases')} />}
                {isXamTabAllowed('licenses-tools') && <NavItem href="/workspace-licenses" icon="fas fa-key" label="Licenses & Tools" isActive={isActive('/workspace-licenses')} />}
              </NavSection>
              )}

              {/* AccessOps — temporarily hidden
              <NavSection
                icon="fas fa-id-card"
                label="AccessOps"
                gradientClass="from-violet-500 to-indigo-600"
                isOpen={openDropdown === 'accessops'}
                onToggle={() => toggleDropdown('accessops')}
              >
                <NavItem href="/identity/users"  icon="fas fa-users"          label="Users"      isActive={isActive('/identity/users')} />
                <NavItem href="/identity/groups" icon="fas fa-layer-group"    label="Groups"     isActive={isActive('/identity/groups')} />
                <NavItem href="/identity/audit"  icon="fas fa-clipboard-list" label="Audit Log"  isActive={isActive('/identity/audit')} />
              </NavSection>
              */}

              {isXamModuleAllowed('tickets') && (
              <NavSection
                icon="fas fa-ticket-alt"
                label="Tickets"
                gradientClass="from-yellow-500 to-orange-500"
                isOpen={openDropdown === 'tickets'}
                onToggle={() => toggleDropdown('tickets')}
              >
                {isXamTabAllowed('xam-tickets-technical') && <NavItem href="/tickets" icon="fas fa-tools" label="Technical" isActive={isActive('/tickets')} />}
                {isXamTabAllowed('xam-tickets-account-billing') && <NavItem href="/billops-tickets" icon="fas fa-file-invoice-dollar" label="Account & Billing" isActive={isActive('/billops-tickets')} />}
              </NavSection>
              )}
            </>
          ))}
        </div>

        {/* Sidebar Footer */}
        <div className={`px-2 py-2 space-y-0.5 border-t ${theme === 'dark' ? 'border-[rgba(255,255,255,0.08)]' : 'border-[rgba(0,0,0,0.06)]'}`}>
          {(hasAnyRole('ROLE_XAMOPS') || hasAnyRole('ROLE_SUPER_ADMIN')) && (
            <NavSection
              icon="fas fa-file-invoice-dollar"
              label="BillOps"
              gradientClass="from-cyan-500 to-blue-600"
              isOpen={openDropdown === 'billops'}
              onToggle={() => toggleDropdown('billops')}
              direction="up"
            >
              <NavItem href="/billops-dashboard" icon="fas fa-tachometer-alt" label="Dashboard" isActive={isActive('/billops-dashboard')} />
              <NavItem href={getBillingUrl()} icon="fas fa-dollar-sign" label="Billing" isActive={isActive('/billops-billing')} />
              <NavItem href="/billops-invoices" icon="fas fa-file-invoice" label="Invoices" isActive={isActive('/billops-invoices')} />
              <NavItem href="/billops-credits" icon="fas fa-coins" label="Credits" isActive={isActive('/billops-credits')} />
              <NavItem href="/billops-agreements" icon="fas fa-file-contract" label="Agreements" isActive={isActive('/billops-agreements')} />
            </NavSection>
          )}

          <NavSection
            icon="fas fa-cog"
            label="Settings"
            gradientClass="from-gray-500 to-gray-700"
            isOpen={openDropdown === 'settings'}
            onToggle={() => toggleDropdown('settings')}
            direction="up"
          >
            {hasAnyRole(['ROLE_XAMOPS', 'ROLE_BILLOPS', 'ROLE_SUPER_ADMIN']) && (
              <NavItem href="/account-manager" icon="fas fa-cloud" label="Account Management" isActive={isActive('/account-manager')} />
            )}
            {/* "User Management" (cloud IAM users and roles) was folded into the Security
                Center's Identity & Access tab, reachable from the Security Center nav item
                above. /user-management still resolves — it redirects there. Not to be confused
                with "User Manager" below, which manages XamOps console users. */}
            {/* Gated on the section list alone, like every other admin item. The sub-user check
                that used to guard it let a restricted primary admin keep the User Manager — and
                with it the ability to widen their own access. */}
            {(isBillopsAdminAny || hasAnyRole('ROLE_SUPER_ADMIN')) && isTabAllowed('user-manager') && (
              <NavItem href="/billops-admin-user-manager" icon="fas fa-user-cog" label="User Manager" isActive={isActive('/billops-admin-user-manager')} />
            )}
            {isBillopsAdminAny && !isAdminSubUser && (
              <NavItem href="/my-profile" icon="fas fa-users-gear" label="My Team" isActive={isActive('/my-profile')} />
            )}
          </NavSection>
        </div>
      </div>
    </>
  );
};

export default Sidebar;
