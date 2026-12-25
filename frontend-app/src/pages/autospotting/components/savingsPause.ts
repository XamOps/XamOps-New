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
/** A plan that is only open (PLANNED) has changed nothing yet, so it saves nothing and is not counted either. */
export const isManagedState = (state: string | null | undefined): boolean => state !== 'UNMANAGED' && state !== 'PLANNED';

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
interface SummaryRow {
  state: string;
  stateView?: { inFallback: boolean } | null;
  removedFromAws?: boolean;
  savingsUnknown?: boolean;
  monthlySavings?: number | null;
}
export interface SavingsSummary {
  total: number | null;
  unpriced: number;
  /** Groups in fallback or reverted: counted as 0 in {@link total}. */
  paused: number;
  /** The forecast of the paused groups once back on Spot; never part of {@link total}. Null when none is priced. */
  expectedPaused: number | null;
}
/**
 * Sum of the Saves/mo estimates: priced rows only. Unpriced rows are counted, never added as 0. A group in fallback or
 * reverted saves 0 now (F9): it adds 0 to the total and its forecast is returned apart. A group XamOps does not manage
 * (or one removed from AWS) is left out of every figure.
 */
export function summarizeSavings<T extends SummaryRow>(rows: T[]): SavingsSummary {
  let total = 0;
  let priced = 0;
  let unpriced = 0;
  let paused = 0;
  let expected = 0;
  let expectedPriced = 0;
  for (const r of rows) {
    if (!isManagedRow(r)) continue;
    const has = !r.savingsUnknown && r.monthlySavings !== null && r.monthlySavings !== undefined;
    if (pauseLabelOfRow(r)) {
      paused += 1;
      priced += 1;
      if (has) {
        expected += r.monthlySavings as number;
        expectedPriced += 1;
      }
    } else if (r.savingsUnknown) unpriced += 1;
    else if (has) {
      total += r.monthlySavings as number;
      priced += 1;
    }
  }
  return { total: priced > 0 ? total : null, unpriced, paused, expectedPaused: expectedPriced > 0 ? expected : null };
}
