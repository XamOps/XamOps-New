import type { GroupDetail, GroupRow, GroupStateView } from '../../../api/autospottingApi';

/** The one wording of a group's state, used by the badge, the Config and Progress tabs, the history and Analytics. */
export interface StateDescription {
  /** Short label for a badge or a table cell. */
  label: string;
  /** One sentence for the drawer. */
  sentence: string;
  inFallback: boolean;
  removed: boolean;
}

const SENTENCES: Record<string, string> = {
  UNMANAGED: 'Not managed by AutoSpotting.',
  PLANNED: 'A plan is open for this group.',
  APPLYING: 'Turning on Spot.',
  ACTIVE: 'Saving: running on Spot.',
  DEGRADED: 'Spot is short; running partly on On-Demand.',
  FALLBACK: 'On On-Demand fallback because Spot capacity was not available.',
  REVERTING: 'Turning Spot off.',
  REVERTED: 'Spot is off; the group is back on its original settings.',
  FAILED: 'Needs attention: the last change did not complete.',
  LEGACY_UNCONFIRMED: 'Converted before XamOps tracked it.',
  GONE: 'Removed from AWS.',
};

const PAUSE_REASONS: Record<string, string> = {
  DRIFT: 'The settings were changed outside XamOps.',
};

type StateSource = Pick<GroupRow, 'state'> & { stateView?: GroupStateView | null; removedFromAws?: boolean };

/** The state of a list row, a detail head or an Analytics row; the spine view wins over the plain state string. */
export function describeState(src: StateSource | GroupDetail | null | undefined): StateDescription {
  const row: StateSource | null = src && 'group' in src ? src.group : (src ?? null);
  const view = row?.stateView ?? null;
  const state = view?.state ?? row?.state ?? '';
  const removed = Boolean(row?.removedFromAws) || state === 'GONE';
  const inFallback = view?.inFallback ?? (state === 'FALLBACK' || state === 'DEGRADED');
  if (removed) {
    return { label: 'Removed from AWS', sentence: 'Removed from AWS. What it saved while it ran still counts.', inFallback: false, removed: true };
  }
  if (state === 'PAUSED') {
    const from = view?.pausedFromState ?? null;
    const why = view?.pauseReason ? PAUSE_REASONS[view.pauseReason] ?? '' : '';
    const base = from === 'FALLBACK' ? 'Paused. It was on On-Demand fallback.' : 'Paused.';
    return { label: 'Paused', sentence: why ? `${base} ${why}` : base, inFallback, removed: false };
  }
  const label = state ? state.charAt(0) + state.slice(1).toLowerCase().replace(/_/g, ' ') : 'Unknown';
  return { label, sentence: SENTENCES[state] ?? `State: ${label}.`, inFallback, removed: false };
}

/** What the group's settings are right now, for the Config tab: never the raw FALLBACK/MANAGED word. */
export function settingsInForce(detail: Pick<GroupDetail, 'configMode' | 'group'>): string {
  const mode = detail.group.stateView?.configMode ?? detail.configMode;
  if (!mode) return 'Not set';
  return mode === 'FALLBACK' ? 'On-Demand fallback settings' : 'Spot settings';
}

const TERMINAL_OPS = new Set(['SUCCEEDED', 'FAILED', 'CANCELLED', 'ROLLED_BACK']);

/** True when an operation has ended; the Progress tab then says "Last operation", not the group's state. */
export const isOperationOver = (status: string | null | undefined): boolean => !!status && TERMINAL_OPS.has(status.toUpperCase());
