import type { AuditEntry, GroupDetail } from '../../../api/autospottingApi';
import { failureReasonText } from './failureReasons';
import { formatISTPrecise } from '../../../utils/timeUtils';
/**
 * Words for the codes the backend stores (product-review item 9). A code is never shown by default; the Timeline and
 * Activity put it behind "Show codes". An unknown code falls back to a generic sentence, never the raw code.
 */
const GENERIC = 'Something changed on this group.';
const FAMILIES: Array<[RegExp, string, string]> = [
  // [action family, success sentence, failure sentence]
  [/^(OP_)?ENABLE_PLAN_CREATED|^PLAN_CREATED/, 'A plan to turn on Spot was prepared.', 'Preparing a plan to turn on Spot failed.'],
  [/^(OP_)?ENABLE(D|_STARTED|_VERIFIED)?$|^ENABLE_STARTED|^OP_ENABLE/, 'Spot was turned on.', 'Turning on Spot did not finish.'],
  [/^ENABLE_COMPENSATING/, 'Turning on Spot failed. The original settings are being restored.', 'Restoring the original settings failed.'],
  [/^(OP_)?REVERT/, 'Switched back to On-Demand.', 'Switching back to On-Demand did not finish.'],
  [/^(OP_)?FALLBACK_ENTER|^FALLBACK(_APPLIED)?$/, 'Moved to On-Demand because Spot capacity was not available.', 'Moving to On-Demand did not finish.'],
  [/^(OP_)?FALLBACK_EXIT/, 'Returned to Spot.', 'Returning to Spot did not finish. The group stays on On-Demand.'],
  [/^FALLBACK_(NOT_NEEDED|FROZEN|CAPACITY_SHORT)/, 'Checked whether to move to On-Demand. No change was made.', 'The On-Demand check did not finish.'],
  [/^(OP_)?CONFIG_APPLY/, 'XamOps settings were applied again.', 'Applying the XamOps settings again did not finish.'],
  [/^(OP_)?ACCEPT_BASELINE/, 'The changes made in AWS were kept.', 'Keeping the changes made in AWS did not finish.'],
  [/^(OP_)?ADOPT/, 'The group was confirmed as managed.', 'Confirming the group did not finish.'],
  [/^(OP_)?PROFILE_CHANGE|^PROFILE/, 'The instance types were changed.', 'Changing the instance types did not finish.'],
  [/^PLAN_CONFIRMED/, 'A plan was confirmed.', 'Confirming the plan failed.'],
  [/^PLAN_(STALE|EXPIRED|VERSION_MISMATCH|FAILED|REQUIRED|TARGET_MISSING)/, 'A plan was no longer valid and was not applied.', 'A plan was no longer valid and was not applied.'],
  [/^OP_RESUMED|^OPERATOR_RESUME/, 'XamOps support resumed the group.', 'Resuming the group failed.'],
  [/^OPERATOR_PAUSE/, 'XamOps support paused the group.', 'Pausing the group failed.'],
  [/^(OP_)?(STUCK)/, 'A change is taking longer than expected. XamOps is looking into it.', 'A change is taking longer than expected.'],
  [/^(OP_)?CANCELLED/, 'A change was stopped.', 'A change was stopped.'],
  [/^(OP_)?SUCCEEDED/, 'A change finished.', 'A change failed.'],
  [/^(OP_)?FAILED/, 'A change did not finish.', 'A change did not finish.'],
  [/^GROUP_TRANSITION/, 'The group changed state.', 'The group changed state.'],
  [/^SWITCH|^FREEZE/, 'Changes were held because the account is frozen.', 'Changes were held because the account is frozen.'],
];
const isFailure = (outcome: string): boolean => /FAIL|ERROR|DENIED|REJECTED/.test(outcome.toUpperCase());
/** One sentence for an audit row (an action and its outcome). */
export function auditSentence(e: Pick<AuditEntry, 'action' | 'outcome' | 'errorCode' | 'eventType'>): string {
  const action = e.action.toUpperCase();
  const fail = isFailure(e.outcome);
  const dry = e.outcome.toUpperCase() === 'WOULD_DO';
  const hit = FAMILIES.find(([re]) => re.test(action));
  const base = hit ? (fail ? hit[2] : hit[1]) : GENERIC;
  const why = fail && e.errorCode ? ` ${reasonSentence(e.errorCode)}` : '';
  return `${dry ? 'Dry run: ' : ''}${base}${why}`;
}
const ERROR_TEXT: Record<string, string> = {
  PERMISSION: 'XamOps does not have the AWS permission it needs.',
  DRIFT: 'The group was edited outside XamOps.',
  REVERT_NEEDS_PERMISSION: 'Switching back needs a permission the XamOps stack does not have yet.',
  REVERT_NEEDS_PASSROLE: 'Switching back needs a permission the XamOps stack does not have yet.',
  PREEMPTED_BY_FALLBACK: 'Spot capacity was not available, so the group stayed on On-Demand.',
  PLAN_STALE: 'The group changed after the plan was made.',
  PLAN_EXPIRED: 'The plan expired before it was confirmed.',
};
/** A sentence for an error or reason code; a launch-failure code uses the AWS reason text. */
export function reasonSentence(code: string): string {
  const c = code.toUpperCase();
  if (ERROR_TEXT[c]) return ERROR_TEXT[c];
  const f = failureReasonText(c);
  if (f !== c) return `${f}.`;
  return 'XamOps recorded a problem with this change.';
}
/** Why a group changed state (the reason code of a transition), in words. */
const TRANSITION_TEXT: Record<string, string> = {
  DR2_MANAGED_FIELD: 'was changed outside XamOps',
  DRIFT: 'was changed outside XamOps',
  OPERATOR_PAUSE: 'was paused by XamOps support',
  OPERATOR_RESUME: 'was resumed by XamOps support',
  FREEZE_ENGAGED: 'was paused because the account is frozen',
  SWITCH_RELEASED: 'was resumed because the freeze ended',
  FALLBACK_ENTERED: 'moved to On-Demand because Spot capacity was not available',
  FALLBACK_EXITED: 'returned to Spot',
  ENABLED: 'was turned on for Spot',
  OP_ENABLE_VERIFIED: 'was turned on for Spot',
  OP_REVERT_VERIFIED: 'was switched back to On-Demand',
  OP_FALLBACK_EXIT_VERIFIED: 'returned to Spot',
  OP_CONFIG_APPLY_VERIFIED: 'had the XamOps settings applied again',
};
export const STATE_WORDS: Record<string, string> = {
  UNMANAGED: 'not managed',
  PLANNED: 'planned',
  APPLYING: 'starting',
  ACTIVE: 'saving',
  DEGRADED: 'needing attention',
  FALLBACK: 'on On-Demand for now',
  PAUSED: 'paused',
  REVERTING: 'switching back',
  REVERTED: 'not managed',
  FAILED: 'needing attention',
  LEGACY_UNCONFIRMED: 'needing attention',
  GONE: 'removed from AWS',
};
type Transition = GroupDetail['transitions'][number];
export function transitionSentence(t: Transition): string {
  const reason = t.reasonCode ? TRANSITION_TEXT[t.reasonCode.toUpperCase()] : null;
  if (reason) return `The group ${reason}.`;
  const to = STATE_WORDS[t.toState] ?? 'in a new state';
  return `The group is now ${to}.`;
}
/** Where a blocker is shown: a reason and a fix, from the blocker code. Falls back to the blocker's own text. */
const FIXES: Record<string, { reason: string; fix: string }> = {
  DESIRED_TOO_SMALL: { reason: 'Needs 2 or more instances', fix: 'Set the desired size to 2 or more in AWS, then check again.' },
  KUBERNETES_NODES: { reason: 'Kubernetes nodes, handled by nk8', fix: 'Kubernetes node groups are managed by nk8.' },
  LAUNCH_CONFIGURATION: { reason: 'Uses a launch configuration', fix: 'Move the group to a launch template in AWS, then check again.' },
  ELASTIC_BEANSTALK: { reason: 'Managed by Elastic Beanstalk', fix: 'Change the capacity settings in the Elastic Beanstalk environment instead of here.' },
  WARM_POOL: { reason: 'Has a warm pool', fix: 'Remove the warm pool in AWS, then check again.' },
  EXTERNAL_SPOT: { reason: 'Already runs Spot that XamOps did not set up', fix: 'Remove the existing Spot settings in AWS if you want XamOps to manage this group.' },
  CAPACITY_TYPE_UNSUPPORTED: { reason: 'Capacity type not supported', fix: 'Use a standard On-Demand group, then check again.' },
  IMP_TERMINATE_FIRST: { reason: 'Replaces instances after terminating them', fix: 'Change the instance maintenance policy in AWS so new instances start first, then check again.' },
  EC2_HEALTH_WITH_LB: { reason: 'Health check settings need a change', fix: 'Add a load balancer health check or lengthen the grace period in AWS, then check again.' },
  READ_ONLY_CONNECTION: { reason: 'XamOps has read-only access to this account', fix: 'Update the XamOps stack in Account Manager to allow changes.' },
  STACK_TOO_OLD: { reason: 'The XamOps stack is out of date', fix: 'Update the XamOps stack in Account Manager, then check again.' },
  REGION_NOT_COVERED: { reason: 'XamOps has no rules installed in this region', fix: 'Update the XamOps stack in Account Manager to cover this region.' },
};
export function blockerFix(code: string, text?: string): { reason: string; fix: string } {
  const known = FIXES[code.toUpperCase()];
  if (known) return known;
  return { reason: text || 'XamOps cannot manage this group yet.', fix: text ? `${text} Fix this in AWS, then check again.` : 'Fix this in AWS, then check again.' };
}
/** Drift in words: what kind of outside change and when (decision D4). No field list. */
export function driftSentence(code: string | null | undefined, when: string | null | undefined): string {
  const ist = formatISTPrecise(when);
  const kind = code && /MANAGED_FIELD/.test(code.toUpperCase()) ? 'Settings XamOps manages were changed' : 'The group was changed';
  return ist ? `${kind} outside XamOps on ${ist}.` : `${kind} outside XamOps.`;
}
/** Terms for the Glossary panel (mockup-spec.md). Static copy. */
export const GLOSSARY: Array<{ term: string; text: string }> = [
  { term: 'Spot', text: 'Spare AWS capacity sold at a discount. AWS can take an instance back with a two-minute warning.' },
  { term: 'On-Demand', text: 'Standard AWS instances at the full price. They are never taken back.' },
  { term: 'On Spot now', text: 'The share of running instances in your managed groups that are Spot right now.' },
  { term: 'Interruption', text: 'AWS takes a Spot instance back. XamOps starts a replacement.' },
  { term: 'On-Demand for now', text: 'Spot capacity ran short, so the group runs On-Demand until Spot is available again. It returns to Spot on its own.' },
  { term: 'Paused', text: 'XamOps has stopped changing the group. It was edited outside XamOps, or the account is frozen.' },
  { term: 'Spread', text: 'How many instance types and zones a group can use. More of each means fewer Spot shortages.' },
  { term: 'Estimate', text: 'Worked out from recorded instance-hours at AWS list and Spot prices. Your AWS bill is final.' },
];
