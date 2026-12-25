import { describe, it, expect } from 'vitest';
import { auditSentence, blockerFix, driftSentence, reasonSentence, transitionSentence, GLOSSARY } from '../plainWords';
import { mergeTimeline, actorLabel } from '../timeline';
const audit = (over: Record<string, unknown> = {}) => ({
  id: 1, occurredAt: '2026-12-24T10:00:00Z', eventType: 'OPERATION', actorType: 'SYSTEM', actorRole: null, operationId: 'op-uuid-1', planId: null,
  groupId: 'g', groupKey: 'r/g', action: 'OP_ENABLE_VERIFIED', outcome: 'OK', errorCode: null, ...over,
}) as never;
describe('plain words', () => {
  it('turns audit actions into sentences with no code in them', () => {
    expect(auditSentence(audit())).toBe('Spot was turned on.');
    expect(auditSentence(audit({ action: 'REVERT', outcome: 'FAILED', errorCode: 'REVERT_NEEDS_PERMISSION' }))).toBe('Switching back to On-Demand did not finish. Switching back needs a permission the XamOps stack does not have yet.');
    expect(auditSentence(audit({ action: 'FALLBACK_ENTER' }))).toMatch(/On-Demand/);
    expect(auditSentence(audit({ outcome: 'WOULD_DO' }))).toBe('Dry run: Spot was turned on.');
  });
  it('never shows a raw code or UUID, and falls back to a generic sentence for an unknown code', () => {
    const s = auditSentence(audit({ action: 'SOMETHING_NEW', errorCode: null }));
    expect(s).toBe('Something changed on this group.');
    expect(auditSentence(audit({ action: 'OP_ENABLE_VERIFIED' }))).not.toMatch(/op-uuid|OP_/);
    expect(reasonSentence('WHO_KNOWS')).not.toMatch(/WHO_KNOWS/);
  });
  it('maps launch-failure codes to the AWS reason', () => {
    expect(reasonSentence('SPOT_NO_CAPACITY')).toBe('AWS had no Spot capacity.');
  });
  it('words a transition from its reason code', () => {
    expect(transitionSentence({ fromState: 'ACTIVE', toState: 'PAUSED', reasonCode: 'DR2_MANAGED_FIELD', actorType: 'SYSTEM', operationId: null, occurredAt: 'x' })).toBe('The group was changed outside XamOps.');
    expect(transitionSentence({ fromState: 'ACTIVE', toState: 'FALLBACK', reasonCode: null, actorType: 'SYSTEM', operationId: null, occurredAt: 'x' })).toBe('The group is now on On-Demand for now.');
  });
  it('words drift as what changed and when, in IST (decision D4)', () => {
    expect(driftSentence('DR2_MANAGED_FIELD', '2026-12-24T10:20:00Z')).toBe('Settings XamOps manages were changed outside XamOps on 24 Dec 2026, 3:50:00 pm IST.');
    expect(driftSentence(null, null)).toBe('The group was changed outside XamOps.');
  });
  it('gives a fix for each blocker, and uses the blocker text for an unknown one', () => {
    expect(blockerFix('DESIRED_TOO_SMALL').fix).toMatch(/2 or more/);
    expect(blockerFix('KUBERNETES_NODES').fix).toBe('Kubernetes node groups are managed by nk8.');
    expect(blockerFix('NEW_ONE', 'Some reason.').reason).toBe('Some reason.');
  });
  it('defines every glossary term of the mockup', () => {
    expect(GLOSSARY.map(g => g.term)).toEqual(['Spot', 'On-Demand', 'On Spot now', 'Interruption', 'On-Demand for now', 'Paused', 'Spread', 'Estimate']);
  });
});
describe('mergeTimeline', () => {
  it('merges history and audit newest first, lists a state change once, and keeps codes apart from the sentence', () => {
    const detail = { transitions: [{ fromState: 'ACTIVE', toState: 'PAUSED', reasonCode: 'DR2_MANAGED_FIELD', actorType: 'SYSTEM', operationId: null, occurredAt: '2026-12-24T10:00:00Z' }] };
    const entries = mergeTimeline(detail, [
      audit({ id: 5, occurredAt: '2026-12-24T09:00:00Z' }),
      audit({ id: 6, action: 'GROUP_TRANSITION', occurredAt: '2026-12-24T10:00:00Z' }),
    ]);
    expect(entries.map(e => e.sentence)).toEqual(['The group was changed outside XamOps.', 'Spot was turned on.']);
    expect(entries[0].codes).toContain('DR2_MANAGED_FIELD');
    expect(entries[1].codes.join(' ')).toContain('op-uuid-1');
    expect(entries[0].sentence).not.toMatch(/DR2|op-uuid/);
  });
  it('says who did it', () => {
    expect(actorLabel('USER')).toBe('You');
    expect(actorLabel('SYSTEM')).toBe('System');
    expect(actorLabel('OPERATOR')).toBe('XamOps support');
  });
});
