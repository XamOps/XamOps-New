/**
 * Account Manager: every connection XamOps reads from, and whether each one works.
 *
 * One console layout: four key numbers, the connections that need action with one fix each, then
 * one table per tab (cloud accounts, CI/CD, apps) with search and filters. A row opens its details
 * in a side panel, where the account's actions live. Status counts cost data as well as sign-in
 * (see components/Accounts/accountHealth.ts), so an account that cannot report spend says so.
 *
 * Removal, verification and billing-table edits happen in in-page dialogs; nothing uses
 * window.alert or window.confirm.
 */
import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { gooeyToast } from 'goey-toast';
import { useAccountManager } from '../hooks/useAccountManager';
import { useAppIntegrations, type AppId } from '../hooks/useAppIntegrations';
import { useTopbarActions } from '../contexts/TopbarContext';
import { inPageState } from '../utils/inPageNavigation';
import { getDeletionCheck } from '../api/autospottingApi';
import AccountDeletionDialog from './autospotting/components/AccountDeletionDialog';
import type { CloudAccount, GitHubConfig, JenkinsConfig } from '../types/accountManager';
import {
  BillingTableDialog, CloudAccountPanel, ConnectionsTable, HelpModal, NeedsActionList, RemoveAccountDialog,
  StackUpdateGuideDialog, StackUpdateModal, VerificationModal, useStackActions,
  AppPanel, GitHubPanel, JenkinsPanel, APP_META, NameCell, jenkinsHost, type ActionItem, type Column,
} from '../components/AccountManager';
import { ConfirmDialog } from '../components/Accounts/overlays';
import {
  BTN_GHOST, BTN_PRIMARY, EmptyState, FAINT, FONT_MONO, KpiStrip, MUTED, PlusIcon, ProviderTag, SELECT, SIZE_MD,
  SIZE_SM, StatusLabel, Tabs, INPUT_BASE, type Kpi,
} from '../components/Accounts/kit';
import {
  PROVIDER_TAG, STATUS_LABEL, STATUS_TONE, healthOf, identifierOf, jenkinsHealthOf, shortId,
  type FixKind, type Health, type StatusKey,
} from '../components/Accounts/accountHealth';

type TabId = 'cloud' | 'cicd' | 'apps';
const TABS: TabId[] = ['cloud', 'cicd', 'apps'];

type Selection =
  | { kind: 'cloud'; dbId: number }
  | { kind: 'github'; id: number }
  | { kind: 'jenkins'; id: number }
  | { kind: 'app'; app: AppId };

interface CloudRow { account: CloudAccount; health: Health }

type CicdRow =
  | { kind: 'github'; key: string; name: string; status: StatusKey; note: string | null; config: GitHubConfig }
  | { kind: 'jenkins'; key: string; name: string; status: StatusKey; note: string | null; config: JenkinsConfig };

interface AppRow { app: AppId; where: string | null }

const PROVIDER_FILTERS = ['AWS', 'GCP', 'Azure'] as const;
const STATUS_FILTERS: StatusKey[] = ['connected', 'action', 'pending'];

const AccountManagerPage: React.FC = () => {
  const {
    accounts, githubConfigs, jenkinsConfigs, isLoading, isGithubLoading, isJenkinsLoading,
    removeAccount, removeGitHubConfig, removeJenkinsConfig, verifyAccount, updateBillingTable,
  } = useAccountManager();
  const apps = useAppIntegrations();
  const stack = useStackActions();
  const navigate = useNavigate();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const { setActions, clearActions, setOnHelpClick, setSubtitle } = useTopbarActions();

  const requestedTab = searchParams.get('tab') as TabId | null;
  const tab: TabId = requestedTab && TABS.includes(requestedTab) ? requestedTab : 'cloud';

  const [query, setQuery] = useState('');
  const [providerFilter, setProviderFilter] = useState('');
  const [statusFilter, setStatusFilter] = useState('');
  const [accessFilter, setAccessFilter] = useState('');
  const [selected, setSelected] = useState<Selection | null>(null);
  const [helpOpen, setHelpOpen] = useState(false);
  const [verifyTarget, setVerifyTarget] = useState<CloudAccount | null>(null);
  const [billingTarget, setBillingTarget] = useState<CloudAccount | null>(null);
  const [autospottingTarget, setAutospottingTarget] = useState<CloudAccount | null>(null);
  const [removeTarget, setRemoveTarget] = useState<CloudAccount | null>(null);
  const [cicdTarget, setCicdTarget] = useState<CicdRow | null>(null);
  const [appTarget, setAppTarget] = useState<AppId | null>(null);
  const [busy, setBusy] = useState(false);
  const [dialogError, setDialogError] = useState<string | null>(null);

  useEffect(() => {
    setActions(
      <Link to="/add-account" className={`${BTN_PRIMARY} h-8 px-3 text-[12.5px]`}>
        <PlusIcon />
        Add account
      </Link>,
    );
    setSubtitle('Cloud accounts, CI/CD servers and apps XamOps reads from');
    setOnHelpClick(() => setHelpOpen(true));
    return () => {
      clearActions();
      setSubtitle(null);
      setOnHelpClick(null);
    };
  }, [setActions, clearActions, setOnHelpClick, setSubtitle]);

  // StackUpdateModal is not a react-aria modal, so the details panel must not sit over it.
  useEffect(() => {
    if (stack.updating) setSelected(null);
  }, [stack.updating]);

  const setTab = useCallback((next: TabId) => {
    setQuery('');
    setProviderFilter('');
    setStatusFilter('');
    setAccessFilter('');
    navigate({ search: next === 'cloud' ? '' : `?tab=${next}` }, { replace: true, state: inPageState(location) });
  }, [navigate, location]);

  /* ── Derived ──────────────────────────────────────────────────────────────────────────── */

  const cloudRows: CloudRow[] = useMemo(
    () => accounts.map((account) => ({ account, health: healthOf(account) })),
    [accounts],
  );

  const cicdRows: CicdRow[] = useMemo(() => [
    ...githubConfigs.map((config): CicdRow => ({
      kind: 'github', key: `gh-${config.id}`, name: `${config.owner}/${config.repo}`, status: 'connected', note: null, config,
    })),
    ...jenkinsConfigs.map((config): CicdRow => {
      const h = jenkinsHealthOf(config);
      return { kind: 'jenkins', key: `jk-${config.id}`, name: jenkinsHost(config.jenkinsUrl), status: h.status, note: h.note, config };
    }),
  ], [githubConfigs, jenkinsConfigs]);

  const appRows: AppRow[] = useMemo(() => {
    const rows: AppRow[] = [];
    if (apps.slack.connected) rows.push({ app: 'slack', where: apps.slack.workspaceId ?? null });
    if (apps.gchat.connected) rows.push({ app: 'gchat', where: apps.gchat.spaceName ?? null });
    return rows;
  }, [apps.slack, apps.gchat]);

  const onFix = useCallback((account: CloudAccount, kind: FixKind) => {
    if (kind === 'verify') setVerifyTarget(account);
    else if (kind === 'billing-table') setBillingTarget(account);
    else navigate(`/add-account?provider=azure&subscription=${encodeURIComponent(account.id)}`);
  }, [navigate]);

  const actionItems: ActionItem[] = useMemo(() => [
    ...cloudRows
      .filter((r) => r.health.status === 'action' && r.health.problem)
      .map((r): ActionItem => ({
        key: `cloud-${r.account.dbId}`,
        name: r.account.name,
        provider: r.account.provider,
        title: r.health.problem!.title,
        detail: r.health.problem!.detail,
        fixLabel: r.health.problem!.fix?.label,
        onFix: r.health.problem!.fix ? () => onFix(r.account, r.health.problem!.fix!.kind) : undefined,
        onOpen: () => setSelected({ kind: 'cloud', dbId: r.account.dbId }),
      })),
    ...cicdRows
      .filter((r) => r.kind === 'jenkins' && r.status === 'action')
      .map((r): ActionItem => ({
        key: r.key,
        name: r.name,
        provider: 'Jenkins',
        title: 'Requests to this server are turned off',
        detail: `${r.note ?? ''} Remove it and add the server again.`.trim(),
        onOpen: () => setSelected({ kind: 'jenkins', id: r.config.id }),
      })),
  ], [cloudRows, cicdRows, onFix]);

  const kpis: Kpi[] = useMemo(() => {
    const total = accounts.length;
    const connected = cloudRows.filter((r) => r.account.status === 'CONNECTED');
    const pending = accounts.filter((a) => a.status === 'PENDING').length;
    const failed = accounts.filter((a) => a.status === 'FAILED').length;
    const noCost = connected.filter((r) => r.health.cost.state === 'missing' || r.health.cost.state === 'waiting').length;
    const github = githubConfigs.length;
    const jenkins = jenkinsConfigs.length;
    const breakdown = [pending && `${pending} pending`, failed && `${failed} failed`].filter(Boolean).join(' · ');
    return [
      {
        label: 'Cloud accounts connected',
        value: connected.length,
        of: `of ${total}`,
        note: total === 0 ? 'None yet' : breakdown || 'All connected',
      },
      {
        label: 'Need action',
        value: actionItems.length,
        warn: actionItems.length > 0,
        note: actionItems.length ? 'Listed below' : 'Nothing to fix',
      },
      {
        label: 'Cost data coverage',
        value: connected.length - noCost,
        of: `of ${connected.length}`,
        note: connected.length === 0
          ? 'No connected accounts'
          : noCost
            ? `${noCost} connected account${noCost === 1 ? ' shows' : 's show'} no costs yet`
            : 'Every connected account reports costs',
      },
      {
        label: 'CI/CD and apps',
        value: github + jenkins + appRows.length,
        note: `GitHub ${github} · Jenkins ${jenkins} · Apps ${appRows.length}`,
      },
    ];
  }, [accounts, cloudRows, actionItems.length, githubConfigs.length, jenkinsConfigs.length, appRows.length]);

  const q = query.trim().toLowerCase();
  const filteredCloud = cloudRows.filter(({ account, health }) =>
    (!q || `${account.name} ${identifierOf(account)}`.toLowerCase().includes(q))
    && (!providerFilter || account.provider === providerFilter)
    && (!statusFilter || health.status === statusFilter)
    && (!accessFilter || health.access.key === accessFilter));
  const filteredCicd = cicdRows.filter((r) =>
    (!q || `${r.name} ${r.kind === 'jenkins' ? `${r.config.jenkinsUrl} ${r.config.username}` : ''}`.toLowerCase().includes(q))
    && (!providerFilter || r.kind === providerFilter)
    && (!statusFilter || r.status === statusFilter));
  const filtersOn = !!(q || providerFilter || statusFilter || accessFilter);
  const clearFilters = () => {
    setQuery('');
    setProviderFilter('');
    setStatusFilter('');
    setAccessFilter('');
  };

  /* ── Actions ──────────────────────────────────────────────────────────────────────────── */

  const startRemove = useCallback(async (account: CloudAccount) => {
    setDialogError(null);
    // AutoSpotting groups still converted in an AWS account go through its own dialog first. If the
    // check itself fails, the server-side 409 still protects the removal.
    if (account.provider === 'AWS') {
      try {
        const check = await getDeletionCheck(account.dbId);
        if (check.blocking.length > 0 || check.stillConverted.length > 0) {
          setAutospottingTarget(account);
          return;
        }
      } catch {
        // fall through
      }
    }
    setRemoveTarget(account);
  }, []);

  const confirmRemove = useCallback(async (account: CloudAccount) => {
    const selectedIds: string[] = JSON.parse(sessionStorage.getItem('selectedAccountIds') || '[]');
    const wasSelected = selectedIds.includes(account.id);
    setBusy(true);
    setDialogError(null);
    try {
      await removeAccount(account);
      setRemoveTarget(null);
      setSelected(null);
      gooeyToast.success(`${account.name} was removed`);
      // The account switcher still points at it; the dashboard reload picks another.
      if (wasSelected) globalThis.location.href = '/dashboard';
    } catch (err) {
      setDialogError(err instanceof Error ? err.message : 'Could not remove the account.');
    } finally {
      setBusy(false);
    }
  }, [removeAccount]);

  const confirmCicdRemove = useCallback(async (row: CicdRow) => {
    setBusy(true);
    setDialogError(null);
    try {
      if (row.kind === 'github') await removeGitHubConfig(row.config);
      else await removeJenkinsConfig(row.config);
      setCicdTarget(null);
      setSelected(null);
      gooeyToast.success(`${row.name} was removed`);
    } catch (err) {
      setDialogError(err instanceof Error ? err.message : 'Could not remove it.');
    } finally {
      setBusy(false);
    }
  }, [removeGitHubConfig, removeJenkinsConfig]);

  const confirmDisconnect = useCallback(async (app: AppId) => {
    setDialogError(null);
    const result = await apps.disconnect(app);
    if (result.ok) {
      setAppTarget(null);
      setSelected(null);
      gooeyToast.success(`${APP_META[app].name} was disconnected`);
    } else {
      setDialogError(result.message ?? 'Could not disconnect.');
    }
  }, [apps]);

  /* ── Tables ───────────────────────────────────────────────────────────────────────────── */

  const cloudColumns: Column<CloudRow>[] = [
    {
      key: 'name',
      header: 'Account',
      cell: ({ account }) => (
        <NameCell tag={<ProviderTag tag={PROVIDER_TAG[account.provider] ?? account.provider} />} name={account.name} sub={account.provider} />
      ),
    },
    {
      key: 'id',
      header: 'Account or project ID',
      hideBelow: 'md',
      cell: ({ account }) => {
        const id = identifierOf(account);
        return id
          ? <span title={id} className={`${FONT_MONO} text-[12.5px]`}>{shortId(id)}</span>
          : <span className={FAINT}>Not known yet</span>;
      },
    },
    {
      key: 'access',
      header: 'Access',
      hideBelow: 'lg',
      cell: ({ health }) => (
        <span className="whitespace-nowrap">
          {health.access.label}
          {health.access.qualifier && <span className={`block text-[12px] ${FAINT}`}>{health.access.qualifier}</span>}
        </span>
      ),
    },
    {
      key: 'cost',
      header: 'Cost data',
      cell: ({ health }) => {
        if (health.cost.state === 'missing') return <StatusLabel tone="bad">{health.cost.label}</StatusLabel>;
        if (health.cost.state === 'waiting') return <StatusLabel tone="warn">{health.cost.label}</StatusLabel>;
        return <span className={health.cost.state === 'unknown' ? FAINT : MUTED}>{health.cost.label}</span>;
      },
    },
    {
      key: 'status',
      header: 'Status',
      cell: ({ health }) => <StatusLabel tone={STATUS_TONE[health.status]}>{STATUS_LABEL[health.status]}</StatusLabel>,
    },
  ];

  const cicdColumns: Column<CicdRow>[] = [
    {
      key: 'name',
      header: 'Name',
      cell: (r) => (
        <NameCell
          tag={<ProviderTag tag={r.kind === 'github' ? PROVIDER_TAG.GitHub : PROVIDER_TAG.Jenkins} />}
          name={r.name}
          sub={r.kind === 'github' ? 'GitHub' : 'Jenkins'}
        />
      ),
    },
    { key: 'type', header: 'Type', hideBelow: 'md', cell: (r) => <span className={MUTED}>{r.kind === 'github' ? 'GitHub Actions' : 'Jenkins server'}</span> },
    {
      key: 'signin',
      header: 'Signs in as',
      hideBelow: 'lg',
      cell: (r) => (r.kind === 'github'
        ? <span className={MUTED}>Personal access token</span>
        : <span className={`${FONT_MONO} text-[12.5px] ${MUTED}`}>{r.config.username}</span>),
    },
    {
      key: 'status',
      header: 'Status',
      cell: (r) => (
        <span>
          <StatusLabel tone={STATUS_TONE[r.status]}>{STATUS_LABEL[r.status]}</StatusLabel>
          {r.note && <span className={`block max-w-[320px] truncate text-[12px] ${r.status === 'action' ? 'text-[#b42318]' : FAINT}`}>{r.note}</span>}
        </span>
      ),
    },
  ];

  const appColumns: Column<AppRow>[] = [
    {
      key: 'name',
      header: 'App',
      cell: (r) => <NameCell tag={<ProviderTag tag={APP_META[r.app].tag} />} name={APP_META[r.app].name} sub="Support messages" />,
    },
    { key: 'where', header: 'Workspace or space', hideBelow: 'md', cell: (r) => <span className={MUTED}>{r.where ?? '—'}</span> },
    { key: 'status', header: 'Status', cell: () => <StatusLabel tone="ok">Connected</StatusLabel> },
  ];

  const addLink = (
    <Link to="/add-account" className={`${BTN_PRIMARY} ${SIZE_MD}`}>
      <PlusIcon />
      Add account
    </Link>
  );
  const noMatches = (
    <EmptyState title="Nothing matches these filters" action={<button type="button" onClick={clearFilters} className={`${BTN_GHOST} ${SIZE_SM}`}>Clear filters</button>} />
  );

  const selectedCloud = selected?.kind === 'cloud' ? accounts.find((a) => a.dbId === selected.dbId) ?? null : null;
  const selectedGithub = selected?.kind === 'github' ? githubConfigs.find((c) => c.id === selected.id) ?? null : null;
  const selectedJenkins = selected?.kind === 'jenkins' ? jenkinsConfigs.find((c) => c.id === selected.id) ?? null : null;
  const selectedApp = selected?.kind === 'app' ? selected.app : null;
  const total = tab === 'cloud' ? cloudRows.length : tab === 'cicd' ? cicdRows.length : appRows.length;
  const shown = tab === 'cloud' ? filteredCloud.length : tab === 'cicd' ? filteredCicd.length : appRows.length;

  return (
    <div className="px-6 pb-12 pt-5">
      <div className="mx-auto max-w-[1360px] space-y-4">
        <KpiStrip items={kpis} loading={isLoading} />

        {!isLoading && <NeedsActionList items={actionItems} />}

        <section aria-label="Connections">
          <Tabs<TabId>
            label="Connection types"
            idPrefix="connections"
            value={tab}
            onChange={setTab}
            items={[
              { id: 'cloud', label: 'Cloud accounts', count: accounts.length },
              { id: 'cicd', label: 'CI/CD', count: cicdRows.length },
              { id: 'apps', label: 'Apps', count: appRows.length },
            ]}
          />

          <div id="connections-panel" role="tabpanel" aria-labelledby={`connections-tab-${tab}`} className="pt-3">
            {tab !== 'apps' && (
              <div className="mb-2.5 flex flex-wrap items-center gap-2">
                <input
                  type="search"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  placeholder={tab === 'cloud' ? 'Search by name or ID' : 'Search by name or address'}
                  aria-label="Search connections"
                  className={`${INPUT_BASE} h-9 w-[280px] max-w-full text-[13.5px]`}
                />
                <select aria-label="Provider" value={providerFilter} onChange={(e) => setProviderFilter(e.target.value)} className={SELECT}>
                  {tab === 'cloud' ? (
                    <>
                      <option value="">All providers</option>
                      {PROVIDER_FILTERS.map((p) => <option key={p} value={p}>{p}</option>)}
                    </>
                  ) : (
                    <>
                      <option value="">All types</option>
                      <option value="github">GitHub Actions</option>
                      <option value="jenkins">Jenkins</option>
                    </>
                  )}
                </select>
                <select aria-label="Status" value={statusFilter} onChange={(e) => setStatusFilter(e.target.value)} className={SELECT}>
                  <option value="">All statuses</option>
                  {STATUS_FILTERS.map((s) => <option key={s} value={s}>{STATUS_LABEL[s]}</option>)}
                </select>
                {tab === 'cloud' && (
                  <select aria-label="Access" value={accessFilter} onChange={(e) => setAccessFilter(e.target.value)} className={SELECT}>
                    <option value="">Any access</option>
                    <option value="read-only">Read-only</option>
                    <option value="read-write">Read &amp; write</option>
                  </select>
                )}
                {filtersOn && (
                  <button type="button" onClick={clearFilters} className={`${BTN_GHOST} ${SIZE_SM}`}>Clear</button>
                )}
                <span className={`ml-auto text-[12.5px] ${FAINT}`} aria-live="polite">Showing {shown} of {total}</span>
              </div>
            )}

            {tab === 'cloud' && (
              <ConnectionsTable
                caption="Cloud accounts"
                rows={filteredCloud}
                columns={cloudColumns}
                rowKey={(r) => String(r.account.dbId)}
                rowLabel={(r) => r.account.name}
                onOpen={(r) => setSelected({ kind: 'cloud', dbId: r.account.dbId })}
                selectedKey={selected?.kind === 'cloud' ? String(selected.dbId) : null}
                loading={isLoading}
                empty={accounts.length === 0 ? (
                  <EmptyState title="No cloud accounts yet" action={addLink}>
                    Connect an AWS account, Google Cloud project or Azure subscription to see its costs and resources here.
                  </EmptyState>
                ) : noMatches}
              />
            )}

            {tab === 'cicd' && (
              <ConnectionsTable
                caption="CI/CD connections"
                rows={filteredCicd}
                columns={cicdColumns}
                rowKey={(r) => r.key}
                rowLabel={(r) => r.name}
                onOpen={(r) => setSelected(r.kind === 'github' ? { kind: 'github', id: r.config.id } : { kind: 'jenkins', id: r.config.id })}
                selectedKey={selected?.kind === 'github' ? `gh-${selected.id}` : selected?.kind === 'jenkins' ? `jk-${selected.id}` : null}
                loading={isGithubLoading || isJenkinsLoading}
                empty={cicdRows.length === 0 ? (
                  <EmptyState title="No CI/CD connections yet" action={addLink}>
                    Connect a GitHub repository or a Jenkins server to track its builds and deployments.
                  </EmptyState>
                ) : noMatches}
              />
            )}

            {tab === 'apps' && (
              <ConnectionsTable
                caption="Connected apps"
                rows={appRows}
                columns={appColumns}
                rowKey={(r) => r.app}
                rowLabel={(r) => APP_META[r.app].name}
                onOpen={(r) => setSelected({ kind: 'app', app: r.app })}
                selectedKey={selectedApp}
                loading={apps.loading}
                empty={
                  <EmptyState title="No apps connected" action={addLink}>
                    Connect Slack or Google Chat to get your support messages and ticket updates there.
                  </EmptyState>
                }
              />
            )}
          </div>
        </section>
      </div>

      {/* Details panels */}
      <CloudAccountPanel
        account={selectedCloud}
        onClose={() => { setSelected(null); stack.clearCheck(); }}
        onFix={onFix}
        onEditBillingTable={setBillingTarget}
        onRemove={(a) => void startRemove(a)}
        stack={stack}
      />
      {selectedGithub && (
        <GitHubPanel config={selectedGithub} onClose={() => setSelected(null)} onRemove={(config) => { setDialogError(null); setCicdTarget(cicdRows.find((r) => r.key === `gh-${config.id}`) ?? null); }} />
      )}
      {selectedJenkins && (
        <JenkinsPanel config={selectedJenkins} onClose={() => setSelected(null)} onRemove={(config) => { setDialogError(null); setCicdTarget(cicdRows.find((r) => r.key === `jk-${config.id}`) ?? null); }} />
      )}
      {selectedApp && (
        <AppPanel
          app={selectedApp}
          connection={selectedApp === 'slack' ? apps.slack : apps.gchat}
          onClose={() => setSelected(null)}
          onDisconnect={(app) => { setDialogError(null); setAppTarget(app); }}
        />
      )}

      {/* Dialogs */}
      <VerificationModal
        isOpen={!!verifyTarget}
        account={verifyTarget}
        onClose={() => setVerifyTarget(null)}
        onVerify={verifyAccount}
        onVerified={(a) => gooeyToast.success(`${a.name} is connected`)}
      />
      <BillingTableDialog
        account={billingTarget}
        onClose={() => setBillingTarget(null)}
        onSave={updateBillingTable}
        onSaved={(a) => { setBillingTarget(null); gooeyToast.success(`Billing table saved for ${a.name}`); }}
      />
      <RemoveAccountDialog
        account={removeTarget}
        busy={busy}
        error={dialogError}
        onCancel={() => setRemoveTarget(null)}
        onConfirm={(a) => void confirmRemove(a)}
      />
      {autospottingTarget && (
        <AccountDeletionDialog
          accountId={autospottingTarget.dbId}
          accountName={autospottingTarget.name}
          onClose={() => setAutospottingTarget(null)}
          onDelete={() => {
            const account = autospottingTarget;
            setAutospottingTarget(null);
            setRemoveTarget(account);
          }}
        />
      )}
      <ConfirmDialog
        isOpen={!!cicdTarget}
        title={cicdTarget ? `Remove ${cicdTarget.name}?` : ''}
        confirmLabel="Remove"
        danger
        busy={busy}
        error={dialogError}
        onCancel={() => setCicdTarget(null)}
        onConfirm={() => cicdTarget && void confirmCicdRemove(cicdTarget)}
      >
        {cicdTarget?.kind === 'github'
          ? 'XamOps stops reading workflow runs for this repository. The token stays valid on GitHub; revoke it there if nothing else uses it.'
          : 'XamOps stops reading builds from this server. The API token stays valid in Jenkins; revoke it there if nothing else uses it.'}
      </ConfirmDialog>
      <ConfirmDialog
        isOpen={!!appTarget}
        title={appTarget ? `Disconnect ${APP_META[appTarget].name}?` : ''}
        confirmLabel="Disconnect"
        danger
        busy={!!apps.busy}
        error={dialogError}
        onCancel={() => setAppTarget(null)}
        onConfirm={() => appTarget && void confirmDisconnect(appTarget)}
      >
        {appTarget && `You’ll stop getting support messages and ticket updates in ${APP_META[appTarget].name}. You can connect it again from Add account.`}
      </ConfirmDialog>
      <StackUpdateGuideDialog guide={stack.guide} onClose={stack.closeGuide} />
      {stack.updating && (
        <StackUpdateModal accountId={stack.updating.id} accountName={stack.updating.name} onClose={stack.closeUpdate} />
      )}
      <HelpModal isOpen={helpOpen} onClose={() => setHelpOpen(false)} />
    </div>
  );
};

export default AccountManagerPage;
