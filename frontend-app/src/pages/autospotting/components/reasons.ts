import { AutoSpottingApiError, NETWORK_UNREACHABLE } from '../../../api/autospottingApi';

export const PAUSED_REASON = 'New Spot conversions are paused while AutoSpotting is being upgraded.';
export const SWITCH_UNREADABLE_TEXT =
  "AutoSpotting can't read its safety switches right now; revert is held until it can";

/** Plain text for the AutoSpotting-only connection codes (design 6.2). */
export const AS_ONLY_REASONS: Record<string, string> = {
  AS_ONLY_NOT_AVAILABLE: 'Enabling AutoSpotting only is not available for this account.',
  AS_ONLY_NOT_NEEDED: 'This account already allows AutoSpotting changes.',
  AS_ONLY_ALREADY_CONNECTED: 'AutoSpotting is already connected for this account.',
  AS_ONLY_NOT_CONNECTED: 'AutoSpotting is not connected for this account.',
  AS_ONLY_NOT_CONFIGURED: 'Enabling AutoSpotting only is not set up yet. Try again later.',
  AS_ONLY_EVENTS_NOT_CONFIGURED: 'Enabling AutoSpotting only is not set up yet. Try again later.',
  AS_ONLY_GROUPS_MANAGED: 'Some groups are still on Spot. Revert them first.',
  AS_RATE_LIMITED: 'XamOps checked a moment ago. Try again in a few seconds.',
};
/** The reason a read-only group row shows. A read-only connection that can enable AutoSpotting only offers it. */
export const READ_ONLY_PREVIEW_CAPTION = 'Preview. Enable AutoSpotting only to change these.';

/** Plain text for an API error code and optional switch scope (core §11). Never a raw provider message. */
export function reasonForError(e: unknown, provider = 'AWS'): string {
  if (!(e instanceof AutoSpottingApiError)) return 'Request failed. Try again.';
  if (e.code === NETWORK_UNREACHABLE) return e.detail;
  if (AS_ONLY_REASONS[e.code]) return AS_ONLY_REASONS[e.code];
  if (e.code === 'AS_SWITCH_UNREADABLE') return SWITCH_UNREADABLE_TEXT;
  if (e.code === 'AUTOSPOTTING_CONVERSIONS_PAUSED') return PAUSED_REASON;
  if (e.code === 'AS_GROUP_BUSY') return 'Another change is running on this group.';
  if (e.code === 'AS_PROVIDER_NOT_READY') return `AutoSpotting changes for ${provider} aren't available yet.`;
  if (e.code === 'AS_FORBIDDEN_ROLE') return 'Your role can view this plan but not confirm it.';
  if (e.code === 'PLAN_KIND_NOT_ALLOWED') return e.detail || 'This change is not available for the group in its current state.';
  if (e.code === 'AS_STATEFUL_NOT_AVAILABLE') return 'Stateful data preservation is not available for this account yet.';
  if (e.code === 'AS_STATEFUL_ACTIVE') return 'This group is protected now. Revert the group or turn off data protection first.';
  if (e.code === 'AS_STATEFUL_DISABLING') return 'Data protection is being removed from this group. Try again when it has finished.';
  if (e.switch) return `AutoSpotting changes are paused for ${e.switch}.`;
  return e.detail || 'Request failed. Try again.';
}

export type ConfirmOutcome =
  | { kind: 'stale'; title: string; message: string }
  | { kind: 'ack'; message: string }
  | { kind: 'busy'; message: string }
  | { kind: 'forbidden'; message: string }
  | { kind: 'message'; message: string };

/** The confirm outcomes of design-ux-ops.md §3.3 (202 is handled by the caller). */
export function classifyConfirmError(e: unknown, provider = 'AWS'): ConfirmOutcome {
  if (e instanceof AutoSpottingApiError) {
    if (e.code === 'PLAN_STALE') {
      return { kind: 'stale', title: 'The group changed', message: 'The group changed after this plan was made.' };
    }
    if (e.code === 'PLAN_EXPIRED') {
      return { kind: 'stale', title: 'The plan expired', message: 'This plan expired before it was confirmed.' };
    }
    if (e.code === 'PLAN_VERSION_MISMATCH') {
      return { kind: 'stale', title: 'The plan changed', message: 'This plan was replaced by a newer version.' };
    }
    if (e.status === 422 && e.code === 'ACK_REQUIRED') {
      return { kind: 'ack', message: 'Tick every acknowledgment before confirming.' };
    }
    if (e.code === 'AS_GROUP_BUSY') return { kind: 'busy', message: reasonForError(e, provider) };
    if (e.status === 403) return { kind: 'forbidden', message: reasonForError(e, provider) };
  }
  return { kind: 'message', message: reasonForError(e, provider) };
}

/** A fallback sentence for a warning id whose text the list did not carry. */
export function warningText(id: string, known?: string): string {
  if (known) return known;
  if (id.includes('REVERT_FROM_FAILED')) {
    return 'I understand this group is in a failed state and the revert may not restore every setting.';
  }
  return `I acknowledge the warning ${id}.`;
}
