import type { AuditEntry, GroupDetail } from '../../../api/autospottingApi';
import { auditSentence, transitionSentence } from './plainWords';
/** One line of a group's timeline: when, who, a sentence, and the codes that sit behind "Show codes". */
export interface TimelineEntry {
  key: string;
  at: string;
  by: 'You' | 'System' | 'XamOps support';
  sentence: string;
  failed: boolean;
  codes: string[];
}
export function actorLabel(actorType: string | null | undefined, actorRole?: string | null): TimelineEntry['by'] {
  const t = (actorType ?? '').toUpperCase();
  if (t === 'USER' || t === 'CUSTOMER') return 'You';
  if (t === 'OPERATOR' || t === 'ADMIN' || t === 'SUPPORT' || (actorRole ?? '').toUpperCase().includes('ADMIN')) return 'XamOps support';
  return 'System';
}
const failed = (outcome: string): boolean => /FAIL|ERROR|DENIED|REJECTED/.test(outcome.toUpperCase());
/**
 * History (state changes), Progress (the operation) and Audit (who did what) merged into one list, newest first. A
 * state change that the audit also recorded as GROUP_TRANSITION is listed once, from the history.
 */
export function mergeTimeline(detail: Pick<GroupDetail, 'transitions'>, audit: AuditEntry[]): TimelineEntry[] {
  const out: TimelineEntry[] = [];
  detail.transitions.forEach((t, i) =>
    out.push({
      key: `t-${i}-${t.occurredAt}`,
      at: t.occurredAt,
      by: actorLabel(t.actorType),
      sentence: transitionSentence(t),
      failed: false,
      codes: [`${t.fromState ?? 'NONE'} -> ${t.toState}`, t.reasonCode, t.operationId && `operation ${t.operationId}`].filter((x): x is string => !!x),
    }),
  );
  for (const e of audit) {
    if (e.action.toUpperCase() === 'GROUP_TRANSITION' || e.eventType?.toUpperCase() === 'GROUP_TRANSITION') continue;
    out.push({
      key: `a-${e.id}`,
      at: e.occurredAt,
      by: actorLabel(e.actorType, e.actorRole),
      sentence: auditSentence(e),
      failed: failed(e.outcome),
      codes: [e.action, e.outcome, e.errorCode, `actor ${e.actorRole ? `${e.actorType} (${e.actorRole})` : e.actorType}`, e.operationId && `operation ${e.operationId}`, e.planId && `plan ${e.planId}`].filter((x): x is string => !!x),
    });
  }
  return out.sort((a, b) => Date.parse(b.at) - Date.parse(a.at));
}
