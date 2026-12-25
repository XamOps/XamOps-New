/**
 * F9 (decision-F9.md, option a): a group in On-Demand fallback, reverting or reverted runs no Spot now, so its
 * current savings are 0. The forecast it would save once back on Spot is shown apart and never added to current
 * savings. Returns the label to show, or null when the group is not paused.
 */
export function savingsPauseLabel(state: string | null | undefined): string | null {
  switch (state) {
    case 'FALLBACK':
      return 'Paused: in fallback';
    case 'REVERTING':
    case 'REVERTED':
      return 'Paused: reverted';
    default:
      return null;
  }
}

/** The text for the forecast of a paused group; never part of current savings. */
export const expectedBackOnSpot = (money: string): string => `Expected when back on Spot: ${money}/mo`;

/** A group AutoSpotting does not manage (eligible, not enabled) saves nothing: no savings figure, not in any total or count. */
export const isManagedState = (state: string | null | undefined): boolean => state !== 'UNMANAGED';

interface PausableRow {
  state: string;
  stateView?: { inFallback: boolean } | null;
  removedFromAws?: boolean;
}

/**
 * The F9 label of a row: a group on fallback (FALLBACK, DEGRADED or PAUSED from fallback, as the spine says it) or
 * reverted saves 0 now. Reads the one state view first, so a paused group that was on fallback is not missed.
 */
export function pauseLabelOfRow(row: PausableRow): string | null {
  if (row.removedFromAws) return null;
  if (row.stateView?.inFallback) return 'Paused: in fallback';
  return savingsPauseLabel(row.state);
}

/** A row that counts in the savings figures and group counts: managed, and still in AWS. */
export const isManagedRow = (row: PausableRow): boolean => isManagedState(row.state) && !row.removedFromAws;
