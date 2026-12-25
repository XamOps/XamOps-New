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
import StackUpdateModal from '../../components/AccountManager/StackUpdateModal';
import UpdateStackBanner from './components/UpdateStackBanner';
import RegionCoverageList from './components/RegionCoverageList';
import { useRegionCoverage } from '../../hooks/autospotting/useRegionCoverage';
import { AutoSpottingApiError, disableLegacyGroup, type CostPeriod, type GroupRow } from '../../api/autospottingApi';
import { awsAdapter } from './adapters/awsAdapter';
import { gcpAdapter } from './adapters/gcpAdapter';
import type { ProviderAdapter } from './adapters/types';
import GroupsOverview from './components/GroupsOverview';
import Filters, { EMPTY_FILTERS, REMOVED_FILTER, type FilterValues } from './components/Filters';
import GroupTable, { rowKey } from './components/GroupTable';
import { DrawerShell } from '../../components/Dspm/datastores/drawer/DrawerShell';
import DetailPanel, { type PanelAction, type TabId } from './components/DetailPanel';
import ViewSwitch, { VIEWS, type ViewId } from './components/ViewSwitch';
import AnalyticsView from './views/AnalyticsView';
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
import { EmptyState, Notice } from './components/theme';

const ADAPTERS: Record<string, ProviderAdapter> = { AWS: awsAdapter, GCP: gcpAdapter };

/**
 * The group drawer's width from `lg` up: wider than the XamLens drawer, so plan tables and the instance list fit.
 * Below `lg` the drawer is a full-width sheet (DrawerShell's own `w-full`).
 */
export const AS_DRAWER_WIDTH = 'lg:w-[min(960px,92vw)]';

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
  const [updatingStack, setUpdatingStack] = useState(false);
  // One Today / Month / Projected choice for the savings summary and the group table.
  const [costPeriod, setCostPeriod] = useState<CostPeriod>('MONTH_TO_DATE');
  const accruingNotFinal = ledgerSummary.data ? Number(ledgerSummary.data.accruingNotFinal.amount) : null;

  const filters: FilterValues = {
    region: params.get('region') ?? '',
    state: params.get('state') ?? '',
    eligibility: params.get('eligibility') ?? '',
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

  const requestedView = params.get('view');
  const view: ViewId = VIEWS.some(v => v.id === requestedView) ? (requestedView as ViewId) : 'groups';
  const setView = (next: ViewId) => {
    const p = new URLSearchParams(params);
    if (next === 'groups') p.delete('view');
    else p.set('view', next);
    setParams(p, { replace: true });
  };
  const [tab, setTab] = useState<TabId>('config');
  const [dialog, setDialog] = useState<DialogState>(null);
  const [activeOp, setActiveOp] = useState<{ key: string; operationId: string } | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const items = groups.data?.items ?? [];
  const failed = groups.data?.failedLocations ?? [];
  const partial = groups.data?.partial ?? false;

  const rows = useMemo(() => {
    const q = filters.q.trim().toLowerCase();
    return items.filter(r => {
      if (filters.region && r.location !== filters.region) return false;
      // Removed groups sit behind their own filter; every other view of the table leaves them out.
      if (filters.state === REMOVED_FILTER) {
        if (!r.removedFromAws) return false;
      } else {
        if (r.removedFromAws) return false;
        if (filters.state && r.state !== filters.state) return false;
      }
      if (filters.eligibility === 'eligible' && !r.enableAllowed) return false;
      if (filters.eligibility === 'ineligible' && r.enableAllowed) return false;
      if (q && !r.name.toLowerCase().includes(q)) return false;
      return true;
    });
  }, [items, filters.region, filters.state, filters.eligibility, filters.q]);

  const locations = useMemo(() => Array.from(new Set(items.map(r => r.location))).sort(), [items]);
  const removedCount = useMemo(() => items.filter(r => r.removedFromAws).length, [items]);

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
      setTab('config');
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

  const onConfirmed = (operationId: string) => {
    if (dialog) setActiveOp({ key: rowKey(dialog.row), operationId });
    setDialog(null);
    setTab('progress');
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
          setTab('progress');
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
          setTab('progress');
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

  let body: React.ReactNode;
  if (accountId === null) {
    body = (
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
    body = <LoadingPanel />;
  } else if (permissionError) {
    body = <PermissionPanel guidance={adapter.permissionGuidance('PERMISSION')} groupNoun={adapter.groupNoun} />;
  } else if (error && !groups.data) {
    body = <LoadErrorPanel error={error} onRetry={() => void groups.refetch()} />;
  } else if (items.length === 0 && !partial) {
    body = <EmptyPanel groupNoun={adapter.groupNoun} />;
  } else {
    body = (
      <>
        <div className="min-w-0">
          {rows.length === 0 ? (
            <EmptyState icon="mdi:filter-off-outline" title="No groups match these filters." />
          ) : (
            <GroupTable
              rows={rows}
              adapter={adapter}
              selectedKey={selectedRow ? rowKey(selectedRow) : null}
              onSelect={select}
              cost={account?.provider === 'AWS' ? cost.data ?? null : undefined}
              period={costPeriod}
            />
          )}
        </div>
        {(selectedRow || dialog) && (
          <DrawerShell
            label={undefined}
            labelledBy={dialog ? planTitleId : drawerTitleId}
            onClose={closePanel}
            initialFocus={drawerClose}
            widthClass={AS_DRAWER_WIDTH}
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
        )}
      </>
    );
  }

  return (
    <main className="flex-1 px-6 pb-6 pt-4 text-[rgba(0,0,0,0.88)]">
      <AutoSpottingHeader
        accountName={account?.name}
        refreshDisabled={accountId === null}
        onRefresh={refreshGroups}
      />
      {config?.dryRun && (
        <Notice tone="warning" icon="mdi:test-tube" className="mb-5">
          <p className="font-semibold">Dry run</p>
        </Notice>
      )}
      <div className="space-y-5 [&:not(:empty)]:mb-5">
      <UpdateStackBanner
        capabilities={stackCapabilities.data}
        onUpdate={() => setUpdatingStack(true)}
        consoleHref="/account-manager"
      />
      <RegionCoverageList coverage={regionCoverage.data} />
      </div>
      {updatingStack && account && (
        <StackUpdateModal accountId={account.id} accountName={account.name} onClose={() => setUpdatingStack(false)} />
      )}

      <ViewSwitch view={view} onChange={setView} />
      <motion.div key={view} initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.18 }}>
      {view === 'analytics' && <AnalyticsView accountId={accountId} />}
      {view === 'activity' && <ActivityView accountId={accountId} />}
      {view === 'commitments' && <CommitmentsView accountId={accountId} accountLabel={account?.name ?? null} />}
      {view === 'groups' && (
        <>
        {accountId !== null && !permissionError && (!error || groups.data) && !groups.isLoading && (
          <GroupsOverview
            rows={items}
            partial={partial}
            accruingNotFinal={accruingNotFinal}
            cost={account?.provider === 'AWS' ? cost : null}
            period={costPeriod}
            onPeriodChange={setCostPeriod}
            accountId={account?.provider === 'AWS' && !permissionError ? accountId : null}
          />
        )}
        {items.length > 0 && (
          <Filters values={filters} locations={locations} locationLabel={adapter.locationLabel} onChange={setFilters} removedCount={removedCount} />
        )}
        {actionError && (
          <Notice tone="danger" role="alert" className="mb-5">
            {actionError}
          </Notice>
        )}
        {body}
        {partial && (
          <PartialBanner failed={failed} locationLabel={adapter.locationLabel} onRetry={() => void groups.refresh()} />
        )}
        </>
      )}
      </motion.div>
    </main>
  );
};

export default AutoSpottingPage;
