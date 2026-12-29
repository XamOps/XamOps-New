/**
 * AutoSpotting shared shell (design-ux-ops.md §2). One provider-neutral page: KPI strip, filters, the
 * group table and the detail panel. The provider comes from the selected account; everything that
 * differs lives in the provider adapter. Built on the v2 API only (through `autospottingApi`).
 *
 * Ships behind `autospotting.ui.shell-enabled` (see AutoSpottingRoute); with it false the legacy
 * pages render as before.
 */
import React, { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import { useParams, useSearchParams } from 'react-router-dom';
import { motion } from 'framer-motion';
import { useAccounts } from '../../contexts/AccountContext';
import { useAutoSpottingConfig } from '../../hooks/autospotting/useAutoSpottingConfig';
import { useSpotGroups } from '../../hooks/autospotting/useSpotGroups';
import { useSpotGroup } from '../../hooks/autospotting/useSpotGroup';
import { useLedgerSummary } from '../../hooks/autospotting/useLedgerSavings';
import { useCostView } from '../../hooks/autospotting/useCostView';
import { useStackCapabilities } from '../../hooks/autospotting/useStackCapabilities';
import { useAsConnection, useAsUpdateGuide } from '../../hooks/autospotting/useAsConnection';
import EnableAutoSpottingOnlyPanel, { needsAsPanel } from './components/EnableAutoSpottingOnlyPanel';
import AsConnectionStatus from './components/AsConnectionStatus';
import DisconnectAsDialog from './components/DisconnectAsDialog';
import RotateAsDialog from './components/RotateAsDialog';
import RevertAllBatch from './components/RevertAllBatch';
import StackUpdateModal from '../../components/AccountManager/StackUpdateModal';
import UpdateStackBanner from './components/UpdateStackBanner';
import Glossary from './components/Glossary';
import { useRegionCoverage } from '../../hooks/autospotting/useRegionCoverage';
import { AutoSpottingApiError, disableLegacyGroup, type GroupRow } from '../../api/autospottingApi';
import { awsAdapter } from './adapters/awsAdapter';
import { gcpAdapter } from './adapters/gcpAdapter';
import type { ProviderAdapter } from './adapters/types';
import Filters, { EMPTY_FILTERS, REMOVED_FILTER, parseStateFilter, type FilterValues } from './components/Filters';
import GroupTable, { rowKey, type SpotCounts } from './components/GroupTable';
import { plainStateOf, type RowAction, type StateBucket } from './components/plainState';
import { previewView } from './components/readOnlyPreview';
import { attentionRows } from './components/AttentionList';
import { DrawerShell } from '../../components/Dspm/datastores/drawer/DrawerShell';
import DetailPanel, { disabledReason, type PanelAction, type TabId } from './components/DetailPanel';
import ViewSwitch, { DEFAULT_VIEW, parseView, type ViewId } from './components/ViewSwitch';
import OverviewView from './views/OverviewView';
import InsightsView from './views/InsightsView';
import { lastDays, monthSoFar } from './views/dateRange';
import { useAnalytics } from '../../hooks/autospotting/useAnalytics';
import { useAnalyticsInsights } from '../../hooks/autospotting/useAnalyticsInsights';
import ActivityView from './views/ActivityView';
import CommitmentsView from './views/CommitmentsView';
import PlanDialog from './components/PlanDialog';
import RevertDialog from './components/RevertDialog';
import { DrawerViewContext } from './components/AsDialog';
import {
  EmptyPanel,
  LoadErrorPanel,
  LoadingPanel,
  PartialBanner,
  PermissionPanel,
  isPermissionFailure,
} from './components/StatePanels';
import { reasonForError } from './components/reasons';
import AutoSpottingHeader from './components/AutoSpottingHeader';
import { EmptyState, LINK, Notice } from './components/theme';
import { isManagedRow } from './components/savingsPause';

const ADAPTERS: Record<string, ProviderAdapter> = { AWS: awsAdapter, GCP: gcpAdapter };

/** The group drawer is 580px from `lg` up (mockup-spec.md); below `lg` it is a full-width sheet (DrawerShell's own `w-full`). */
export const AS_DRAWER_WIDTH = 'lg:w-[min(580px,92vw)]';
/** The plan and revert view needs room for its tables, so the same drawer widens while one is open. */
export const AS_DRAWER_WIDE = 'lg:w-[min(960px,92vw)]';

type DialogState =
  | { type: 'plan'; kind: string; row: GroupRow; policyEdit?: Record<string, unknown> }
  | { type: 'revert'; row: GroupRow }
  | null;

/** `preselect` opens the shell on a cloud (`/gcp-autospotting`): the selected account if it is one, else the first. */
const AutoSpottingPage: React.FC<{ preselect?: 'AWS' | 'GCP' }> = ({ preselect }) => {
  const { accounts, selectedAccountIds } = useAccounts();
  const [params, setParams] = useSearchParams();
  const { groupId: routeGroupId } = useParams<{ groupId?: string }>();

  const selected = accounts.find(a => a.id === selectedAccountIds[0]);
  const account =
    preselect && selected?.provider !== preselect ? accounts.find(a => a.provider === preselect) ?? selected : selected;
  const adapter = ADAPTERS[account?.provider ?? 'AWS'];
  const accountId = account?.dbId ?? null;

  const { data: config } = useAutoSpottingConfig();
  const groups = useSpotGroups(adapter ? accountId : null);
  // The open month's ledger accrual; "Not tracked" while it can't be read (shadow figure, not final).
  const ledgerSummary = useLedgerSummary(adapter ? accountId : null);
  // The customer's cost estimate (AWS only): KPI row, table columns and the drawer's Savings tab.
  const cost = useCostView(adapter && account?.provider === 'AWS' ? accountId : null);
  // The CloudFormation stack is AWS only.
  const stackCapabilities = useStackCapabilities(adapter && account?.provider !== 'GCP' ? accountId : null);
  const regionCoverage = useRegionCoverage(adapter && account?.provider === 'AWS' ? accountId : null);
  // The AutoSpotting-only connection (AWS only). A read-only account that can enable it shows the setup panel on Overview and a preview table on Groups.
  const asConnection = useAsConnection(adapter && account?.provider === 'AWS' ? accountId : null);
  const asData = asConnection.data;
  const asPreview = !!asData && asData.available && asData.access === 'READ_ONLY';
  const asOnly = !!asData && asData.available && asData.access === 'AUTOSPOTTING_ONLY';
  // Only a user who can manage the connection reads the guide (the server refuses it otherwise, OQ-05).
  const asUpdateGuide = useAsUpdateGuide(accountId, asOnly && !!asData?.canManage && !!stackCapabilities.data?.updateRequired);
  const [disconnecting, setDisconnecting] = useState(false);
  const [rotating, setRotating] = useState(false);
  const [revertingAll, setRevertingAll] = useState(false);
  const [updatingStack, setUpdatingStack] = useState(false);
  const isAws = account?.provider === 'AWS';
  // Live Spot counts and 7-day interruptions for the Groups table (the Overview reads the same cached queries).
  const monthRange = monthSoFar();
  const weekRange = lastDays(7);
  const insights = useAnalyticsInsights(adapter && isAws ? accountId : null, monthRange.from, monthRange.to);
  const week = useAnalytics(adapter && isAws ? accountId : null, weekRange.from, weekRange.to);
  const [glossaryOpen, setGlossaryOpen] = useState(false);
  const toggleGlossary = useCallback(() => setGlossaryOpen(o => !o), []);
  const accruingNotFinal = ledgerSummary.data ? Number(ledgerSummary.data.accruingNotFinal.amount) : null;

  const filters: FilterValues = {
    region: params.get('region') ?? '',
    state: parseStateFilter(params.get('state')),
    q: params.get('q') ?? '',
  };
  const setFilters = (next: FilterValues) => {
    const p = new URLSearchParams(params);
    (Object.keys(EMPTY_FILTERS) as Array<keyof FilterValues>).forEach(k => {
      if (next[k]) p.set(k, next[k]);
      else p.delete(k);
    });
    setParams(p, { replace: true });
  };

  const view: ViewId = parseView(params.get('view'));
  const setView = (next: ViewId) => {
    const p = new URLSearchParams(params);
    if (next === DEFAULT_VIEW) p.delete('view');
    else p.set('view', next);
    setParams(p, { replace: true });
  };
  const [tab, setTab] = useState<TabId>('overview');
  const [dialog, setDialog] = useState<DialogState>(null);
  const [activeOp, setActiveOp] = useState<{ key: string; operationId: string } | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const items = groups.data?.items ?? [];
  const failed = groups.data?.failedLocations ?? [];
  const partial = groups.data?.partial ?? false;

  /** The plain-state bucket of a row; in the read-only preview the read-only reason is left out. */
  const bucketOf = (r: GroupRow): StateBucket => (asPreview ? previewView(r).plain.bucket : plainStateOf(r).bucket);
  const rows = useMemo(() => {
    const q = filters.q.trim().toLowerCase();
    return items.filter(r => {
      if (filters.region && r.location !== filters.region) return false;
      // Removed groups sit behind their own filter; every other view of the table leaves them out.
      if (filters.state === REMOVED_FILTER) {
        if (!r.removedFromAws) return false;
      } else {
        if (r.removedFromAws) return false;
        if (filters.state && bucketOf(r) !== filters.state) return false;
      }
      if (q && !r.name.toLowerCase().includes(q)) return false;
      return true;
    });
  }, [items, filters.region, filters.state, filters.q, asPreview]);
  const bucketCounts = useMemo(() => {
    const c: Record<StateBucket | 'all', number> = { all: 0, saving: 0, attention: 0, starting: 0, notManaged: 0, notSupported: 0, removed: 0 };
    for (const r of items) {
      const b = bucketOf(r);
      if (b === 'removed') c.removed += 1;
      else {
        c.all += 1;
        c[b] += 1;
      }
    }
    return c;
  }, [items, asPreview]);
  const spotCounts: SpotCounts | undefined = useMemo(
    () => (insights.data ? new Map(insights.data.groups.map(g => [g.groupId, { spotNow: g.spotNow, onDemandNow: g.onDemandNow }])) : undefined),
    [insights.data],
  );
  const interruptions = useMemo(() => {
    if (!isAws) return undefined;
    const m = new Map<string, number | null>();
    if (week.data && !week.data.notTracked.includes('interruptions')) {
      for (const r of items) if (r.id && isManagedRow(r)) m.set(r.id, week.data.groups.find(g => g.groupId === r.id)?.figures.interruptions ?? 0);
    }
    return m;
  }, [isAws, week.data, items]);
  const locations = useMemo(() => Array.from(new Set(items.map(r => r.location))).sort(), [items]);

  const selectedParam = params.get('group');
  const selectedRow =
    items.find(r => (routeGroupId && r.id === routeGroupId) || (selectedParam && (rowKey(r) === selectedParam || r.groupKey === selectedParam))) ?? null;
  const detailQuery = useSpotGroup(accountId, selectedRow?.id ?? null);

  const drawerTitleId = useId();
  const planTitleId = useId();
  /** The action that opened the plan view, focused again when the view goes back to the details. */
  const returnAction = useRef<string | null>(null);
  const drawerClose = useRef<HTMLButtonElement>(null);
  /** The row control that opened the drawer; focused again on close. */
  const opener = useRef<HTMLElement | null>(null);
  const select = useCallback(
    (row: GroupRow) => {
      opener.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      const p = new URLSearchParams(params);
      p.set('group', rowKey(row));
      setParams(p, { replace: true });
      setTab('overview');
    },
    [params, setParams],
  );
  const refreshGroupsFn = groups.refresh;
  const refreshGroups = useCallback(() => void refreshGroupsFn(), [refreshGroupsFn]);
  // While the plan or revert view is shown in the drawer, Escape goes back to the details (the view's Escape-stack
  // entry) and an outside click does nothing, so a plan being reviewed is never lost.
  const dialogOpen = useRef(false);
  dialogOpen.current = dialog !== null;
  const closePanel = () => {
    if (dialogOpen.current) return;
    const key = selectedRow ? rowKey(selectedRow) : null;
    const p = new URLSearchParams(params);
    p.delete('group');
    setParams(p, { replace: true });
    const target =
      opener.current?.isConnected && opener.current.closest('table')
        ? opener.current
        : key
          ? document.querySelector<HTMLElement>(`[data-row-key="${CSS.escape(key)}"]`)
          : null;
    opener.current = null;
    target?.focus();
  };

  const onAction = async (action: PanelAction) => {
    if (!selectedRow) return;
    setActionError(null);
    returnAction.current = action.label;
    if (action.kind === 'plan' && action.planKind) {
      setDialog({ type: 'plan', kind: action.planKind, row: selectedRow });
    } else if (action.kind === 'revert') {
      setDialog({ type: 'revert', row: selectedRow });
    } else if (account && adapter?.provider === 'GCP') {
      setActionError('Turn off Spot for this group from the legacy GCP AutoSpotting page.');
    } else if (account) {
      // The Phase A disable for a legacy group; used only while the cloud's v2 mutations are off.
      try {
        await disableLegacyGroup(account.id, selectedRow.location, selectedRow.name);
        await groups.refetch();
      } catch (e) {
        setActionError(e instanceof AutoSpottingApiError ? reasonForError(e) : 'Request failed. Try again.');
      }
    }
  };

  /**
   * A row or attention button: open the drawer on the group and, for a plan action, the existing plan dialog. The same
   * disabled checks as the drawer's buttons apply, so a held action only opens the drawer and says why.
   */
  const onRowAction: RowAction = (row, next) => {
    opener.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const p = new URLSearchParams(params);
    p.set('group', rowKey(row));
    setParams(p, { replace: true });
    setTab('overview');
    setActionError(null);
    if (next.kind === 'plan' && next.planKind) {
      const held = disabledReason({ label: next.label, kind: 'plan', planKind: next.planKind, conversion: true }, config, adapter?.provider ?? 'AWS');
      if (held) {
        setActionError(held);
        return;
      }
      returnAction.current = null;
      setDialog({ type: 'plan', kind: next.planKind, row });
    }
  };
  const onConfirmed = (operationId: string) => {
    if (dialog) setActiveOp({ key: rowKey(dialog.row), operationId });
    setDialog(null);
    setTab('timeline');
    void groups.refetch();
    if (selectedRow?.id) void detailQuery.refetch();
  };

  // Back from the plan view: focus the action that opened it, else the drawer's close X.
  const hadDialog = useRef(false);
  useEffect(() => {
    if (dialog) {
      hadDialog.current = true;
      return;
    }
    if (!hadDialog.current) return;
    hadDialog.current = false;
    const label = returnAction.current;
    returnAction.current = null;
    const target = label ? document.querySelector<HTMLElement>(`[data-as-action="${CSS.escape(label)}"]`) : null;
    (target && !(target as HTMLButtonElement).disabled ? target : drawerClose.current)?.focus();
  }, [dialog]);

  const dialogView: React.ReactNode =
    dialog?.type === 'plan' ? (
      <PlanDialog
        accountId={accountId}
        row={dialog.row}
        kind={dialog.kind}
        policyEdit={dialog.policyEdit}
        adapter={adapter}
        dryRun={config?.dryRun}
        onClose={() => setDialog(null)}
        onConfirmed={onConfirmed}
        onViewProgress={() => {
          setDialog(null);
          setTab('timeline');
        }}
      />
    ) : dialog?.type === 'revert' ? (
      <RevertDialog
        accountId={accountId}
        row={dialog.row}
        adapter={adapter}
        onClose={() => setDialog(null)}
        onConfirmed={onConfirmed}
        onViewProgress={() => {
          setDialog(null);
          setTab('timeline');
        }}
      />
    ) : null;

  if (!adapter) {
    return (
      <main className="flex-1 px-6 pb-6 pt-4">
        <EmptyState icon="mdi:cloud-off-outline" title={`AutoSpotting for ${account?.provider ?? 'this cloud'} is not available in this view yet.`} />
      </main>
    );
  }
  const error = groups.error;
  const permissionError =
    (error instanceof AutoSpottingApiError && (error.status === 403 || error.code === 'PERMISSION')) ||
    isPermissionFailure(items, failed);
  /** The states every data tab shares: no account, loading, no permission, load error, nothing found. Null when there are groups to show. */
  let gate: React.ReactNode = null;
  if (accountId === null) {
    gate = (
      <EmptyState
        icon="mdi:account-search-outline"
        title={
          adapter.provider === 'GCP'
            ? 'Select a GCP project to see its Managed Instance Groups.'
            : 'Select an AWS account to see its Auto Scaling Groups.'
        }
      />
    );
  } else if (groups.isLoading) {
    gate = <LoadingPanel />;
  } else if (permissionError) {
    gate = <PermissionPanel guidance={adapter.permissionGuidance('PERMISSION')} groupNoun={adapter.groupNoun} />;
  } else if (error && !groups.data) {
    gate = <LoadErrorPanel error={error} onRetry={() => void groups.refetch()} />;
  } else if (items.length === 0 && !partial) {
    gate = <EmptyPanel groupNoun={adapter.groupNoun} />;
  }
  const dataReady = gate === null;
  const drawer =
    dataReady && (selectedRow || dialog) ? (
      <DrawerShell
        label={undefined}
        labelledBy={dialog ? planTitleId : drawerTitleId}
        onClose={closePanel}
        initialFocus={drawerClose}
        widthClass={dialog ? AS_DRAWER_WIDE : AS_DRAWER_WIDTH}
      >
        {dialog ? (
          <DrawerViewContext.Provider value={{ titleId: planTitleId }}>{dialogView}</DrawerViewContext.Provider>
        ) : (
          selectedRow && (
            <DetailPanel
              row={selectedRow}
              detail={detailQuery.data}
              detailError={detailQuery.isError}
              adapter={adapter}
              config={config}
              accountId={accountId}
              cost={isAws ? cost.data ?? null : null}
              activeOperationId={activeOp && activeOp.key === rowKey(selectedRow) ? activeOp.operationId : null}
              tab={tab}
              onTab={setTab}
              onAction={a => void onAction(a)}
              onEditPolicy={(kind, policyEdit) => {
                returnAction.current = null;
                setDialog({ type: 'plan', kind, row: selectedRow, policyEdit });
              }}
              onClose={closePanel}
              closeRef={drawerClose}
              titleId={drawerTitleId}
            />
          )
        )}
      </DrawerShell>
    ) : null;
  const managedCount = items.filter(r => !r.removedFromAws).length;
  const attention = attentionRows(items).length;
  const coverage = regionCoverage.data;
  return (
    <main className="min-h-full flex-1 bg-neutral-100 px-6 pb-8 pt-3 font-['Plus_Jakarta_Sans',Inter,system-ui,sans-serif] text-[13px] text-neutral-900" data-testid="as-page">
      <AutoSpottingHeader
        refreshDisabled={accountId === null}
        onRefresh={refreshGroups}
        coverage={asPreview ? undefined : coverage}
        glossaryOpen={glossaryOpen}
        onToggleGlossary={toggleGlossary}
      />
      {glossaryOpen && <Glossary />}
      {asData && asData.available && asData.access !== 'FULL' && asData.state !== null && asData.state !== 'DISCONNECTED' && asData.state !== 'PENDING' && (
        <div className="mb-5 flex justify-end">
          <AsConnectionStatus
            connection={asData}
            updateGuide={asUpdateGuide.data}
            onDisconnect={() => setDisconnecting(true)}
            onRotate={() => setRotating(true)}
          />
        </div>
      )}
      {rotating && accountId !== null && <RotateAsDialog accountId={accountId} onClose={() => setRotating(false)} />}
      {disconnecting && asData && accountId !== null && (
        <DisconnectAsDialog
          accountId={accountId}
          connection={asData}
          onClose={() => setDisconnecting(false)}
          onRevertAll={() => {
            setDisconnecting(false);
            setRevertingAll(true);
          }}
        />
      )}
      {revertingAll && accountId !== null && (
        <RevertAllBatch accountId={accountId} onClose={() => setRevertingAll(false)} onAllReverted={refreshGroups} />
      )}
      {config?.dryRun && (
        <Notice tone="warning" icon="mdi:test-tube" className="mb-5">
          <p className="font-semibold">Dry run</p>
        </Notice>
      )}
      <div className="space-y-5 [&:not(:empty)]:mb-5">
        <UpdateStackBanner
          capabilities={stackCapabilities.data}
          onUpdate={() => setUpdatingStack(true)}
          consoleHref={asOnly ? asUpdateGuide.data?.consoleUrl ?? '/account-manager' : '/account-manager'}
          asOnly={asOnly}
        />
      </div>
      {updatingStack && account && (
        <StackUpdateModal accountId={account.id} accountName={account.name} onClose={() => setUpdatingStack(false)} />
      )}
      <ViewSwitch view={view} onChange={setView} attentionCount={attention} groupCount={dataReady ? managedCount : undefined} />
      <motion.div key={view} initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.18 }}>
        {view === 'insights' && <InsightsView accountId={accountId} />}
        {view === 'activity' && <ActivityView accountId={accountId} />}
        {view === 'commitments' && <CommitmentsView accountId={accountId} accountLabel={account?.name ?? null} />}
        {(view === 'overview' || view === 'groups') && (
          <>
            {actionError && (
              <Notice tone="danger" role="alert" className="mb-5">
                {actionError}
              </Notice>
            )}
            {/* A read-only account has nothing managed: Overview is the setup panel, with no savings figures or charts. */}
            {accountId !== null && asData && view === 'overview' && needsAsPanel(asData) && (
              <EnableAutoSpottingOnlyPanel accountId={accountId} connection={asData} />
            )}
            {gate}
            {dataReady && view === 'overview' && !asPreview && (
              <OverviewView
                accountId={accountId}
                rows={items}
                cost={isAws ? cost : null}
                accruingNotFinal={accruingNotFinal}
                partial={partial}
                onAction={onRowAction}
                onOpen={select}
              />
            )}
            {dataReady && view === 'groups' && (
              <>
                {asPreview && (
                  <Notice tone="info" icon="mdi:eye-outline" className="mb-5" role="status" aria-label="Preview">
                    <p>
                      <span className="font-semibold">Preview.</span> These groups are read from your account. To let XamOps move them to Spot,{' '}
                      <button type="button" onClick={() => setView('overview')} className={`${LINK}`}>
                        enable AutoSpotting only
                      </button>
                      .
                    </p>
                  </Notice>
                )}
                <Filters
                  values={filters}
                  locations={locations}
                  locationLabel={adapter.locationLabel}
                  onChange={setFilters}
                  counts={bucketCounts}
                />
                {rows.length === 0 ? (
                  <EmptyState icon="mdi:filter-off-outline" title="No groups match these filters." />
                ) : (
                  <GroupTable
                    rows={rows}
                    adapter={adapter}
                    selectedKey={selectedRow ? rowKey(selectedRow) : null}
                    onSelect={select}
                    onRowAction={onRowAction}
                    cost={isAws ? cost.data ?? null : undefined}
                    spotCounts={spotCounts}
                    interruptions={interruptions}
                    preview={asPreview}
                  />
                )}
                <p className="mt-3 text-[12px] text-neutral-600">Groups removed from AWS stay in Activity and under Removed from AWS.</p>
                {partial && (
                  <PartialBanner failed={failed} locationLabel={adapter.locationLabel} onRetry={() => void groups.refresh()} />
                )}
              </>
            )}
          </>
        )}
      </motion.div>
      {drawer}
    </main>
  );
};
export default AutoSpottingPage;
