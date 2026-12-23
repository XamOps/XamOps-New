import React, { type RefObject } from 'react';
import { Icon } from '@iconify/react';
import type { AutoSpottingConfig, CostView, GroupDetail, GroupRow } from '../../../api/autospottingApi';
import type { ProviderAdapter } from '../adapters/types';
import StateBadge from './StateBadge';
import AsTabs from './AsTabs';
import { CopyNameButton } from './ShortName';
import DrawerOverview from './DrawerOverview';
import SettingsTab from './SettingsTab';
import TimelineTab from './TimelineTab';
import SavingsTab from './SavingsTab';
import InstancesTab from './InstancesTab';
import StatefulPanel from './StatefulPanel';
import { PAUSED_REASON } from './reasons';
import { FALLBACK_WAIT_TEXT, plainStateOf } from './plainState';
import { Notice } from './theme';

export type TabId = 'overview' | 'instances' | 'settings' | 'timeline' | 'savings';

/** Managed groups get five tabs; a group XamOps does not manage (or cannot) gets Overview and Timeline only. */
const MANAGED_TABS: Array<{ id: TabId; label: string }> = [
  { id: 'overview', label: 'Overview' },
  { id: 'instances', label: 'Instances' },
  { id: 'settings', label: 'Settings' },
  { id: 'timeline', label: 'Timeline' },
  { id: 'savings', label: 'Savings' },
];
const UNMANAGED_TABS = MANAGED_TABS.filter(t => t.id === 'overview' || t.id === 'timeline');

export type ActionKind = 'plan' | 'revert' | 'legacyDisable';
export interface PanelAction {
  label: string;
  kind: ActionKind;
  planKind?: string;
  /** Conversion actions are held while conversions are paused or a switch is engaged. */
  conversion: boolean;
  /** What happens when it is clicked, in a line. The plan or revert dialog that follows is the confirm. */
  help?: string;
}

const REVERT: PanelAction = {
  label: 'Switch back to On-Demand',
  kind: 'revert',
  conversion: false,
  help: 'Turns Spot off. The group goes back to the settings it had before XamOps.',
};

/**
 * The actions each state offers (design-ux-ops.md §4.2; decisions D1 and D2). Every plan action opens the existing plan
 * dialog and Switch back opens the existing revert dialog, so each AWS change is reviewed and confirmed there. A paused
 * group offers the two outside-edit actions only when it was paused by an outside edit; a pause by XamOps support or by
 * a frozen account has no button. A group on fallback offers no change: it returns to Spot by itself.
 */
export function actionsFor(
  row: GroupRow,
  opts: { v2MutationsEnabled: boolean; drift: boolean },
): PanelAction[] {
  if (row.externalSpot) return [];
  const review = (): PanelAction => ({ label: 'Review plan', kind: 'plan', planKind: 'ENABLE', conversion: true, help: 'Shows what would change and what it could save. Nothing changes until you confirm.' });
  switch (row.stateView?.state ?? row.state) {
    case 'UNMANAGED':
      return row.enableAllowed ? [review()] : [];
    case 'PLANNED':
      return [review()];
    case 'APPLYING':
    case 'DEGRADED':
    case 'FALLBACK':
    case 'FAILED':
      return [REVERT];
    case 'ACTIVE':
      return [
        { label: 'Add types', kind: 'plan', planKind: 'PROFILE_CHANGE', conversion: true, help: 'Lets XamOps pick from more instance types, so Spot runs short less often.' },
        REVERT,
      ];
    case 'PAUSED':
      return opts.drift
        ? [
            { label: 'Re-apply XamOps settings', kind: 'plan', planKind: 'CONFIG_APPLY', conversion: true, help: 'Puts the XamOps settings back on the group and undoes your edit.' },
            { label: 'Keep AWS changes', kind: 'plan', planKind: 'ACCEPT_BASELINE', conversion: true, help: 'Keeps your edit as the new baseline. XamOps then carries on from it.' },
            REVERT,
          ]
        : [REVERT];
    case 'REVERTED':
      return [review()];
    case 'LEGACY_UNCONFIRMED':
      return opts.v2MutationsEnabled
        ? [{ label: 'Adopt', kind: 'plan', planKind: 'ADOPT', conversion: true }, REVERT]
        : [{ label: 'Disable', kind: 'legacyDisable', conversion: false }];
    default:
      return [];
  }
}

/** The line shown where a state has no button to press (decisions D1 and D2), or null. */
export function stateNote(row: GroupRow, drift: boolean): string | null {
  const state = row.stateView?.state ?? row.state;
  if (state === 'FALLBACK') return FALLBACK_WAIT_TEXT;
  if (state !== 'PAUSED' || drift) return null;
  const reason = row.stateView?.pauseReason;
  if (reason === 'OPERATOR') return 'Paused by XamOps support. Contact support to resume.';
  if (reason === 'ACCOUNT_SWITCH' || reason === 'FREEZE') return 'Paused while the account is frozen. Resumes automatically.';
  return null;
}

/** Why an action is disabled, from the config (paused conversions, engaged switches, provider not ready). */
export function disabledReason(
  action: PanelAction,
  config: AutoSpottingConfig | undefined,
  provider: string,
): string | null {
  if (action.kind === 'legacyDisable') return null;
  // D-23d-05: GCP has no Accept as baseline operation yet; the backend refuses the plan (AS_KIND_NOT_SUPPORTED).
  if (action.planKind === 'ACCEPT_BASELINE' && provider.toUpperCase() === 'GCP') {
    return 'Keeping AWS changes is not available for Google Cloud yet. Re-apply or switch back instead.';
  }
  const p = config?.providers?.[provider];
  if (!p || !p.enabled) return `AutoSpotting changes for ${provider} aren't available yet.`;
  if (action.conversion) {
    if (!p.conversionsEnabled) return PAUSED_REASON;
    const engaged = config?.engagedSwitches?.[0];
    if (engaged) return `AutoSpotting changes are paused for ${engaged}.`;
  }
  return null;
}

interface DetailPanelProps {
  row: GroupRow;
  detail: GroupDetail | undefined;
  detailError?: boolean;
  adapter: ProviderAdapter;
  config: AutoSpottingConfig | undefined;
  accountId: number | null;
  /** The cost estimate (AWS), for the Saved this month fact. */
  cost?: CostView | null;
  /** The operation just confirmed from a dialog, if any. */
  activeOperationId: string | null;
  tab: TabId;
  onTab: (tab: TabId) => void;
  onAction: (action: PanelAction) => void;
  /** GCP: review a rolling-update policy edit as a plan. */
  onEditPolicy?: (kind: string, policyEdit: Record<string, unknown>) => void;
  onClose: () => void;
  /** Attached to the close X so the drawer can focus it on open. */
  closeRef?: RefObject<HTMLButtonElement | null>;
  /** Id of the group name heading, which names the drawer dialog. */
  titleId?: string;
  /** The current plan's `current` block, when a plan has been read. */
  current?: Record<string, unknown> | null;
}

export const DetailPanel: React.FC<DetailPanelProps> = ({
  row,
  detail,
  detailError,
  adapter,
  config,
  accountId,
  cost,
  activeOperationId,
  tab,
  onTab,
  onAction,
  onEditPolicy,
  onClose,
  closeRef,
  titleId,
  current,
}) => {
  const providerCfg = config?.providers?.[adapter.provider];
  const effective: GroupDetail = detail ?? {
    group: row,
    configMode: null,
    driftStatus: null,
    lastErrorCode: null,
    transitions: [],
    currentOperation: null,
  };
  // The detail reads the spine row fresh; the list row can be a minute old. The drawer shows the fresher state.
  const shown: GroupRow = detail?.group.stateView
    ? { ...row, state: detail.group.state, stateView: detail.group.stateView ?? row.stateView, removedFromAws: detail.group.removedFromAws ?? row.removedFromAws }
    : row;
  const paused = (shown.stateView?.state ?? shown.state) === 'PAUSED';
  const drift =
    paused &&
    (shown.stateView?.pauseReason === 'DRIFT' ||
      effective.driftStatus === 'DRIFT' ||
      effective.driftStatus === 'MATERIAL' ||
      effective.lastErrorCode === 'DRIFT');
  const actions = actionsFor(shown, { v2MutationsEnabled: providerCfg?.v2MutationsEnabled ?? false, drift });
  const operationId = activeOperationId ?? effective.currentOperation?.operationId ?? null;
  const plain = plainStateOf(shown);
  const manageable = plain.bucket !== 'notManaged' && plain.bucket !== 'notSupported' && plain.bucket !== 'removed';
  const tabs = (manageable ? MANAGED_TABS : UNMANAGED_TABS).filter(t => t.id !== 'instances' || adapter.supportsInstances);
  const activeTab: TabId = tabs.some(t => t.id === tab) ? tab : 'overview';
  const subtitle = `${row.location}${row.desired !== null && row.desired !== undefined ? ` · ${row.desired} ${row.desired === 1 ? 'instance' : 'instances'}` : ''}${row.instanceType ? ` · ${row.instanceType}` : ''}`;
  return (
    <div className="min-h-0 flex-1 overflow-y-auto overflow-x-hidden p-6 text-[13px] text-neutral-900 [overflow-wrap:anywhere]">
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <div className="flex min-w-0 items-center gap-1">
            <h2 id={titleId} className="break-all font-mono text-[15px] font-semibold">{row.name}</h2>
            <CopyNameButton value={row.name} />
          </div>
          <div className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1">
            <StateBadge row={shown} />
            <span className="text-[12px] text-neutral-600">{subtitle}</span>
          </div>
        </div>
        <button
          type="button"
          ref={closeRef}
          onClick={onClose}
          aria-label="Close"
          title="Close"
          className="flex h-8 w-8 shrink-0 items-center justify-center rounded-md text-neutral-600 transition-colors hover:bg-neutral-100 hover:text-neutral-900 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900"
        >
          <Icon icon="mdi:close" width={18} aria-hidden="true" />
        </button>
      </div>
      {row.state === 'LEGACY_UNCONFIRMED' && !(providerCfg?.v2MutationsEnabled ?? false) && (
        <p className="mt-2 text-[12px] text-neutral-600">Adopt and Switch back are not available yet for converted groups.</p>
      )}
      <AsTabs label="Group details" tabs={tabs} selectedKey={activeTab} onSelectionChange={k => onTab(k as TabId)} className="-mx-6 mt-4 px-4" />
      <div role="tabpanel" className="mt-4">
        {detailError && (
          <Notice tone="danger" className="mb-3">
            Couldn't load the group details.
          </Notice>
        )}
        {activeTab === 'overview' && (
          <DrawerOverview
            row={shown}
            detail={effective}
            adapter={adapter}
            accountId={accountId}
            cost={cost}
            actions={actions}
            actionReason={a => disabledReason(a, config, adapter.provider)}
            onAction={onAction}
            drift={drift}
            note={stateNote(shown, drift)}
            providerReady={!!providerCfg?.enabled}
            onOpenTimeline={() => onTab('timeline')}
          />
        )}
        {activeTab === 'instances' && adapter.supportsInstances && <InstancesTab accountId={accountId} groupKey={row.groupKey} groupId={adapter.provider === 'AWS' ? row.id ?? undefined : undefined} />}
        {activeTab === 'settings' && <SettingsTab detail={effective} adapter={adapter} current={current} onEditPolicy={onEditPolicy} />}
        {activeTab === 'settings' && adapter.provider === 'AWS' && accountId !== null && row.id && <StatefulPanel accountId={accountId} groupId={row.id} />}
        {activeTab === 'timeline' && <TimelineTab accountId={accountId} groupId={row.id} detail={effective} adapter={adapter} operationId={operationId} />}
        {activeTab === 'savings' && <SavingsTab row={row} accountId={accountId} />}
      </div>
    </div>
  );
};

export default DetailPanel;
