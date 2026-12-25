import type { GroupRow } from '../../../api/autospottingApi';
import { blockerFix } from './plainWords';
/**
 * The plain states of the redesign (product-review item 7, decision D7): the 13 technical states collapse into a few
 * words a customer can act on. Built on the one state view of Part A (`stateView.state` wins over `state`), so the
 * badge, the table, the drawer and the Overview all say the same thing.
 */
export type StateBucket = 'saving' | 'attention' | 'starting' | 'notManaged' | 'notSupported' | 'removed';
/** Dot colour of a plain state. Colour is only for state (mockup-spec.md); the label always says the same in words. */
export type Dot = 'saving' | 'attention' | 'starting' | 'neutral' | 'notSupported' | 'danger';
export interface PlainState {
  label: string;
  bucket: StateBucket;
  dot: Dot;
  /** One line that says why. */
  reason: string;
  /** The row's next step, in words. `view` opens the drawer; `plan` opens the plan flow for `planKind`. */
  next: { label: string; kind: 'view' | 'plan'; planKind?: string; primary: boolean } | null;
}
type Src = Pick<GroupRow, 'state' | 'enableAllowed' | 'externalSpot'> &
  Partial<Pick<GroupRow, 'stateView' | 'removedFromAws' | 'blockers' | 'enableBlockedBy'>>;
/** Why a group is paused, in words, from the reason the spine row carries. */
export function pauseReasonText(reason: string | null | undefined, fromFallback: boolean): string {
  switch (reason) {
    case 'DRIFT':
      return 'Edited outside XamOps';
    case 'OPERATOR':
      return 'Paused by XamOps support';
    case 'ACCOUNT_SWITCH':
    case 'FREEZE':
      return 'Account is frozen';
    default:
      return fromFallback ? 'Paused while on On-Demand' : 'Paused';
  }
}
export const FALLBACK_WAIT_TEXT =
  'Waiting for Spot capacity. XamOps retries on its own, first after about an hour, and returns to Spot when capacity is back.';
export const NK8_TEXT = 'Kubernetes node groups are managed by nk8.';
const isEks = (r: Src): boolean => (r.blockers ?? []).some(b => b.code === 'KUBERNETES_NODES');
export function plainStateOf(row: Src): PlainState {
  if (row.removedFromAws) {
    return { label: 'Removed from AWS', bucket: 'removed', dot: 'neutral', reason: 'The group is gone from AWS. What it saved while it ran still counts.', next: null };
  }
  const state = row.stateView?.state ?? row.state;
  if (row.externalSpot) {
    return { label: 'Spot, not managed by XamOps', bucket: 'notManaged', dot: 'neutral', reason: 'It already runs Spot that XamOps did not set up.', next: { label: 'View', kind: 'view', primary: false } };
  }
  switch (state) {
    case 'UNMANAGED': {
      if (row.enableAllowed) {
        return {
          label: 'Not managed',
          bucket: 'notManaged',
          dot: 'neutral',
          // An unmanaged group shows no savings figure (F9 / PO decision): the plan review is where an estimate appears.
          reason: 'Not on Spot yet. Review a plan to see what it could save.',
          next: { label: 'Review plan', kind: 'plan', planKind: 'ENABLE', primary: true },
        };
      }
      const first = row.blockers?.[0];
      return {
        label: 'Not supported',
        bucket: 'notSupported',
        dot: 'notSupported',
        reason: isEks(row) ? NK8_TEXT : first ? blockerFix(first.code, first.text).reason : 'XamOps cannot manage this group yet.',
        next: { label: isEks(row) ? 'View' : 'How to fix', kind: 'view', primary: false },
      };
    }
    case 'PLANNED':
      return { label: 'Not managed', bucket: 'notManaged', dot: 'neutral', reason: 'A plan is open and waiting for your review.', next: { label: 'Review plan', kind: 'plan', planKind: 'ENABLE', primary: true } };
    case 'REVERTED':
      return {
        label: 'Not managed',
        bucket: 'notManaged',
        dot: 'neutral',
        reason: 'Spot is off. The group is back on its original settings.',
        next: row.enableAllowed ? { label: 'Review plan', kind: 'plan', planKind: 'ENABLE', primary: true } : { label: 'View', kind: 'view', primary: false },
      };
    case 'ACTIVE':
      return { label: 'Saving', bucket: 'saving', dot: 'saving', reason: 'On Spot as planned', next: { label: 'View', kind: 'view', primary: false } };
    case 'APPLYING':
      return { label: 'Starting', bucket: 'starting', dot: 'starting', reason: 'Turning on Spot.', next: { label: 'View', kind: 'view', primary: false } };
    case 'REVERTING':
      return { label: 'Switching back', bucket: 'starting', dot: 'starting', reason: 'Turning Spot off and going back to On-Demand.', next: { label: 'View', kind: 'view', primary: false } };
    case 'FALLBACK':
      return { label: 'On-Demand for now', bucket: 'attention', dot: 'attention', reason: 'Spot capacity was not available.', next: { label: 'View', kind: 'view', primary: false } };
    case 'DEGRADED':
      return { label: 'Needs attention', bucket: 'attention', dot: 'attention', reason: 'Spot is short. Part of the group runs On-Demand.', next: { label: 'View', kind: 'view', primary: false } };
    case 'PAUSED': {
      const v = row.stateView;
      const reason = pauseReasonText(v?.pauseReason, v?.pausedFromState === 'FALLBACK');
      return {
        label: 'Paused',
        bucket: 'attention',
        dot: 'attention',
        reason,
        next: { label: v?.pauseReason === 'DRIFT' ? 'Review and resume' : 'View', kind: 'view', primary: v?.pauseReason === 'DRIFT' },
      };
    }
    case 'FAILED':
      return { label: 'Needs attention', bucket: 'attention', dot: 'danger', reason: 'The last change did not finish.', next: { label: 'View', kind: 'view', primary: true } };
    case 'LEGACY_UNCONFIRMED':
      return { label: 'Needs attention', bucket: 'attention', dot: 'attention', reason: 'Converted before XamOps tracked it. Confirm it to manage it here.', next: { label: 'View', kind: 'view', primary: true } };
    case 'GONE':
      return { label: 'Removed from AWS', bucket: 'removed', dot: 'neutral', reason: 'The group is gone from AWS.', next: null };
    default:
      return { label: 'Not managed', bucket: 'notManaged', dot: 'neutral', reason: 'State not recorded.', next: { label: 'View', kind: 'view', primary: false } };
  }
}
export const BUCKETS: Array<{ id: StateBucket | 'all'; label: string }> = [
  { id: 'all', label: 'All' },
  { id: 'saving', label: 'Saving' },
  { id: 'attention', label: 'Needs attention' },
  { id: 'starting', label: 'Starting' },
  { id: 'notManaged', label: 'Not managed' },
  { id: 'notSupported', label: 'Not supported' },
];
/** Every technical state the list can carry, for the mapping test. */
export const ALL_STATES = ['UNMANAGED', 'PLANNED', 'APPLYING', 'ACTIVE', 'DEGRADED', 'FALLBACK', 'PAUSED', 'REVERTING', 'REVERTED', 'FAILED', 'LEGACY_UNCONFIRMED', 'GONE'] as const;
/** What a row or attention button does: open the drawer (`view`), or open the existing plan flow for `planKind`. */
export type RowAction = (row: GroupRow, next: NonNullable<PlainState['next']>) => void;
