import { describe, it, expect } from 'vitest';
import { actionsFor, disabledReason, stateNote } from '../DetailPanel';
import { row } from '../../__tests__/helpers';
import type { GroupStateView } from '../../../../api/autospottingApi';
const accept = { label: 'Keep AWS changes', kind: 'plan', planKind: 'ACCEPT_BASELINE', conversion: true } as const;
const config = {
  providers: { GCP: { enabled: true, conversionsEnabled: true }, AWS: { enabled: true, conversionsEnabled: true } },
} as never;
describe('disabledReason (D-23d-05)', () => {
  it('disables Keep AWS changes on GCP, which has no such operation', () => {
    expect(disabledReason(accept as never, config, 'GCP')).toContain('not available for Google Cloud');
  });
  it('keeps Keep AWS changes on AWS', () => {
    expect(disabledReason(accept as never, config, 'AWS')).toBeNull();
  });
});
const paused = (reason: string | null, from = 'ACTIVE'): GroupStateView => ({ state: 'PAUSED', configMode: 'MANAGED', inFallback: from === 'FALLBACK', pausedFromState: from, pauseReason: reason, lastOperationId: null });
const opts = { v2MutationsEnabled: true };
describe('actionsFor: what each state offers (decisions D1 and D2)', () => {
  it('D1: paused by an outside edit offers Re-apply and Keep, both as plans, then Switch back', () => {
    const a = actionsFor(row({ state: 'PAUSED', stateView: paused('DRIFT') }), { ...opts, drift: true });
    expect(a.map(x => [x.label, x.kind, x.planKind])).toEqual([
      ['Re-apply XamOps settings', 'plan', 'CONFIG_APPLY'],
      ['Keep AWS changes', 'plan', 'ACCEPT_BASELINE'],
      ['Switch back to On-Demand', 'revert', undefined],
    ]);
  });
  it('D1: paused by XamOps support has no resume button and says to contact support', () => {
    const r = row({ state: 'PAUSED', stateView: paused('OPERATOR') });
    expect(actionsFor(r, { ...opts, drift: false }).map(x => x.label)).toEqual(['Switch back to On-Demand']);
    expect(stateNote(r, false)).toBe('Paused by XamOps support. Contact support to resume.');
  });
  it.each(['ACCOUNT_SWITCH', 'FREEZE'])('D1: paused by %s has no resume button and says it resumes by itself', reason => {
    const r = row({ state: 'PAUSED', stateView: paused(reason) });
    expect(actionsFor(r, { ...opts, drift: false }).filter(x => x.kind === 'plan')).toEqual([]);
    expect(stateNote(r, false)).toBe('Paused while the account is frozen. Resumes automatically.');
  });
  it('D2: a group on fallback offers no Add types and no change; only Switch back, and the wait text', () => {
    const r = row({ state: 'FALLBACK', managed: true });
    expect(actionsFor(r, { ...opts, drift: false }).map(x => x.label)).toEqual(['Switch back to On-Demand']);
    expect(stateNote(r, false)).toMatch(/^Waiting for Spot capacity\./);
  });
  it('D2: Add types is offered only for an ACTIVE group, as the existing PROFILE_CHANGE plan', () => {
    const a = actionsFor(row({ state: 'ACTIVE', managed: true }), { ...opts, drift: false });
    expect(a.map(x => [x.label, x.planKind])).toEqual([['Add types', 'PROFILE_CHANGE'], ['Switch back to On-Demand', undefined]]);
    for (const state of ['FALLBACK', 'PAUSED', 'DEGRADED', 'FAILED', 'APPLYING', 'UNMANAGED']) {
      expect(actionsFor(row({ state, managed: true }), { ...opts, drift: false }).some(x => x.label === 'Add types')).toBe(false);
    }
  });
  it('Review plan opens the ENABLE plan for an eligible unmanaged, a planned and a reverted group; an ineligible one has none', () => {
    for (const state of ['UNMANAGED', 'PLANNED', 'REVERTED']) {
      const a = actionsFor(row({ state }), { ...opts, drift: false });
      expect(a.map(x => [x.label, x.planKind])).toEqual([['Review plan', 'ENABLE']]);
    }
    expect(actionsFor(row({ enableAllowed: false }), { ...opts, drift: false })).toEqual([]);
  });
  it('every AWS-changing action is a plan or a revert, which the page opens in the plan or revert dialog (never confirm directly)', () => {
    for (const state of ['UNMANAGED', 'PLANNED', 'APPLYING', 'ACTIVE', 'DEGRADED', 'FALLBACK', 'PAUSED', 'REVERTED', 'FAILED']) {
      for (const drift of [true, false]) {
        for (const a of actionsFor(row({ state }), { ...opts, drift })) {
          expect(['plan', 'revert']).toContain(a.kind);
          if (a.kind === 'plan') expect(a.planKind).toBeTruthy();
        }
      }
    }
  });
  it('conversion actions are held while conversions are paused', () => {
    const held = { providers: { AWS: { enabled: true, conversionsEnabled: false } } } as never;
    const [add] = actionsFor(row({ state: 'ACTIVE', managed: true }), { ...opts, drift: false });
    expect(disabledReason(add, held, 'AWS')).toMatch(/paused/);
    const sw = actionsFor(row({ state: 'ACTIVE', managed: true }), { ...opts, drift: false })[1];
    expect(disabledReason(sw, held, 'AWS')).toBeNull();
  });
});
