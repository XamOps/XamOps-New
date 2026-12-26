import type { GroupRow } from '../../../api/autospottingApi';
import { plainStateOf, type PlainState } from './plainState';
/**
 * The read-only preview of a group (an account connected read-only that can enable AutoSpotting only). The
 * read-only reason is left out of every row, because the setup panel says what to do. A group that nothing else holds
 * back reads "Not managed" with the note that enabling AutoSpotting only turns it on; any other group keeps its own
 * reason in the usual "Not supported" wording. No savings figure is shown: an unmanaged group has none.
 */
export const PREVIEW_ELIGIBLE_REASON = 'Not on Spot yet. Enable AutoSpotting only to turn it on.';
const isReadOnlyBlocker = (code: string): boolean => code.includes('READ_ONLY_CONNECTION');
export interface PreviewView {
  row: GroupRow;
  plain: PlainState;
  /** True when only the read-only connection holds the group back. */
  eligible: boolean;
}
export function previewView(r: GroupRow): PreviewView {
  if (r.state !== 'UNMANAGED' || r.removedFromAws || r.externalSpot) return { row: r, plain: plainStateOf(r), eligible: false };
  const blockers = r.blockers.filter(b => !isReadOnlyBlocker(b.code));
  if (blockers.length === 0) {
    const row = { ...r, blockers, enableAllowed: true };
    return { row, plain: { ...plainStateOf(row), reason: PREVIEW_ELIGIBLE_REASON, next: null }, eligible: true };
  }
  const row = { ...r, blockers, enableAllowed: false };
  return { row, plain: plainStateOf(row), eligible: false };
}
