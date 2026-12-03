import { describe, expect, it } from 'vitest';
import { isSlidWindow, keepWhileSliding } from './slidingWindow';

const t = (min: number): string => new Date(Date.UTC(2025, 0, 1, 10, min)).toISOString();

describe('isSlidWindow', () => {
  it('is a slide when from and to move by the same amount', () => {
    expect(isSlidWindow(['xp', 'live', 'host', 69, 'i-1', t(0), t(60), null], ['xp', 'live', 'host', 69, 'i-1', t(1), t(61), null])).toBe(true);
  });

  it('finds timestamps nested in a scope object', () => {
    const prev = ['xp', 'live', 'hist', { accountIds: [69], from: t(0), to: t(60) }, 'severity:error'];
    const next = ['xp', 'live', 'hist', { accountIds: [69], from: t(1), to: t(61) }, 'severity:error'];
    expect(isSlidWindow(prev, next)).toBe(true);
  });

  it('accepts a refresh that moves the window by less than a minute', () => {
    const at = (min: number, sec: number) => new Date(Date.UTC(2025, 0, 1, 10, min, sec, 123)).toISOString();
    expect(isSlidWindow(['xp', 'live', 'insights', [69], t(0), t(60)], ['xp', 'live', 'insights', [69], at(0, 37), at(60, 37)])).toBe(true);
  });

  it('is not a slide for another host, account or query', () => {
    expect(isSlidWindow(['xp', 'live', 'host', 69, 'i-1', t(0), t(60)], ['xp', 'live', 'host', 69, 'i-2', t(1), t(61)])).toBe(false);
    expect(isSlidWindow(['xp', 'live', 'host', 69, 'i-1', t(0), t(60)], ['xp', 'live', 'host', 70, 'i-1', t(1), t(61)])).toBe(false);
    expect(isSlidWindow(['xp', 'live', 'hist', { from: t(0), to: t(60) }, 'a'], ['xp', 'live', 'hist', { from: t(1), to: t(61) }, 'b'])).toBe(false);
  });

  it('is not a slide when the range length changes', () => {
    expect(isSlidWindow(['xp', 'live', 'overview', [69], t(0), t(60)], ['xp', 'live', 'overview', [69], t(45), t(60)])).toBe(false);
  });

  it('is not a slide when a fixed point stays while the window moves', () => {
    expect(isSlidWindow(['xp', 'live', 'explain', 69, 'i-1', t(0), t(60), 'CPU', t(30)], ['xp', 'live', 'explain', 69, 'i-1', t(1), t(61), 'CPU', t(30)])).toBe(false);
  });

  it('needs a window: keys without timestamps or with a single point are not slides', () => {
    expect(isSlidWindow(['xp', 'live', 'hosts', [69], { page: 0 }], ['xp', 'live', 'hosts', [69], { page: 1 }])).toBe(false);
    expect(isSlidWindow(['xp', 'live', 'procs', 69, 'i-1', t(0)], ['xp', 'live', 'procs', 69, 'i-1', t(5)])).toBe(false);
    expect(isSlidWindow(undefined, ['xp', 'live', 'overview', [69], t(1), t(61)])).toBe(false);
  });
});

describe('keepWhileSliding', () => {
  it('keeps the previous data only for a slide', () => {
    const next = ['xp', 'live', 'overview', [69], t(1), t(61)];
    const keep = keepWhileSliding<string>(next);
    expect(keep('old', { queryKey: ['xp', 'live', 'overview', [69], t(0), t(60)] })).toBe('old');
    expect(keep('old', { queryKey: ['xp', 'live', 'overview', [70], t(0), t(60)] })).toBeUndefined();
  });
});
