import { describe, it, expect } from 'vitest';
import { row } from '../../__tests__/helpers';
import { ALL_STATES, plainStateOf, FALLBACK_WAIT_TEXT } from '../plainState';
import type { GroupStateView } from '../../../../api/autospottingApi';
const view = (over: Partial<GroupStateView>): GroupStateView => ({ state: 'PAUSED', configMode: 'MANAGED', inFallback: false, pausedFromState: 'ACTIVE', pauseReason: null, lastOperationId: null, ...over });
describe('plainStateOf (decision D7)', () => {
  it('maps every technical state to one of the plain buckets, with a reason', () => {
    for (const state of ALL_STATES) {
      const p = plainStateOf(row({ state, enableAllowed: true }));
      expect(['saving', 'attention', 'starting', 'notManaged', 'notSupported', 'removed']).toContain(p.bucket);
      expect(p.reason.length).toBeGreaterThan(5);
    }
  });
  it.each([
    ['PLANNED', 'Not managed', 'notManaged'],
    ['REVERTED', 'Not managed', 'notManaged'],
    ['REVERTING', 'Switching back', 'starting'],
    ['APPLYING', 'Starting', 'starting'],
    ['LEGACY_UNCONFIRMED', 'Needs attention', 'attention'],
    ['FAILED', 'Needs attention', 'attention'],
    ['DEGRADED', 'Needs attention', 'attention'],
    ['FALLBACK', 'On-Demand for now', 'attention'],
    ['PAUSED', 'Paused', 'attention'],
    ['ACTIVE', 'Saving', 'saving'],
  ])('%s is %s', (state, label, bucket) => {
    const p = plainStateOf(row({ state }));
    expect(p.label).toBe(label);
    expect(p.bucket).toBe(bucket);
  });
  it('EXTERNAL_SPOT is Not managed, labelled "Spot, not managed by XamOps"', () => {
    const p = plainStateOf(row({ externalSpot: true }));
    expect(p.label).toBe('Spot, not managed by XamOps');
    expect(p.bucket).toBe('notManaged');
  });
  it('an unmanaged group is Not managed when it can be enabled, Not supported when it cannot, and never shows a savings figure', () => {
    const ok = plainStateOf(row({ monthlySavings: 820 }));
    expect(ok.bucket).toBe('notManaged');
    expect(ok.reason).not.toMatch(/820|USD/);
    expect(ok.next).toEqual({ label: 'Review plan', kind: 'plan', planKind: 'ENABLE', primary: true });
    const no = plainStateOf(row({ enableAllowed: false, blockers: [{ id: 'b', code: 'DESIRED_TOO_SMALL', text: 'x' }] }));
    expect(no.bucket).toBe('notSupported');
    expect(no.reason).toBe('Needs 2 or more instances');
    expect(no.next?.label).toBe('How to fix');
  });
  it('the spine state view wins over a stale state string (Part A)', () => {
    expect(plainStateOf(row({ state: 'PAUSED', stateView: view({ state: 'ACTIVE', pauseReason: null }) })).label).toBe('Saving');
  });
  it('says why a group is paused in words', () => {
    expect(plainStateOf(row({ state: 'PAUSED', stateView: view({ pauseReason: 'DRIFT' }) })).reason).toBe('Edited outside XamOps');
    expect(plainStateOf(row({ state: 'PAUSED', stateView: view({ pauseReason: 'OPERATOR' }) })).reason).toBe('Paused by XamOps support');
    expect(plainStateOf(row({ state: 'PAUSED', stateView: view({ pauseReason: 'FREEZE' }) })).reason).toBe('Account is frozen');
    expect(plainStateOf(row({ state: 'PAUSED', stateView: view({ pauseReason: 'DRIFT' }) })).next?.label).toBe('Review and resume');
  });
  it('a removed group is its own bucket with no next step', () => {
    const p = plainStateOf(row({ state: 'GONE', removedFromAws: true }));
    expect(p.bucket).toBe('removed');
    expect(p.next).toBeNull();
  });
  it('the fallback text names the retry honestly (about an hour, not a made-up 15 minutes)', () => {
    expect(FALLBACK_WAIT_TEXT).toMatch(/Waiting for Spot capacity/);
    expect(FALLBACK_WAIT_TEXT).not.toMatch(/15 min/);
  });
});
