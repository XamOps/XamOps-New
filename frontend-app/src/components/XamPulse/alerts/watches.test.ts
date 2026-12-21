import { describe, expect, it } from 'vitest';
import { WATCHES, defaultRecipients, defaults, fromCondition, sendsEmail, simpleName, simpleSentence, toCondition, withEmail } from './watches';
import type { XpAlertRule, XpChannel, XpRecipientCandidate } from '../../../types/xampulse';

describe('the simple rule form says what the server will compare', () => {
  it('reads CPU busy above 90% as idle below 0.10, the way the Hosts page computes CPU', () => {
    const c = toCondition({ watch: 'cpu', direction: 'above', value: 90, window: '5m', hold: '10m' });
    expect(c).toMatchObject({ type: 'METRIC_THRESHOLD', metric: 'system.cpu.utilization', agg: 'avg', op: '<', value: 0.1, window: '5m', for: '10m' });
    expect(c.filters).toEqual([{ k: 'state', op: '=', v: 'idle' }]);
    expect(toCondition({ watch: 'cpu', direction: 'below', value: 20, window: '5m', hold: '10m' })).toMatchObject({ op: '>', value: 0.8 });
  });

  it('uses fractions for memory and the fullest disk, as the agent reports them', () => {
    expect(toCondition({ watch: 'memory', direction: 'above', value: 85, window: '5m', hold: '5m' }))
      .toMatchObject({ metric: 'system.memory.utilization', filters: [{ k: 'state', op: '=', v: 'used' }], agg: 'avg', op: '>', value: 0.85 });
    expect(toCondition({ watch: 'disk', direction: 'above', value: 85, window: '5m', hold: '10m' }))
      .toMatchObject({ metric: 'system.filesystem.utilization', filters: [], agg: 'max', op: '>', value: 0.85 });
    expect(toCondition({ watch: 'errors', direction: 'above', value: 10, window: '5m', hold: '0m' }))
      .toMatchObject({ type: 'LOG_COUNT', query: 'severity:>=error', op: '>', value: 10 });
  });

  it('opens every rule it made in the form again, unchanged', () => {
    for (const w of WATCHES) {
      const s = defaults(w.id);
      expect(fromCondition(toCondition(s)), w.id).toEqual(s);
    }
    const odd = { watch: 'cpu' as const, direction: 'above' as const, value: 87.5, window: '15m', hold: '30m' };
    expect(fromCondition(toCondition(odd))).toEqual(odd);
  });

  it('treats a rule it cannot show as custom, including the old CPU rule that compared all states with 90', () => {
    const old: XpAlertRule['condition'] = { type: 'METRIC_THRESHOLD', metric: 'system.cpu.utilization', agg: 'avg', window: '5m', op: '>', value: 90, for: '10m', noData: 'KEEP' };
    expect(fromCondition(old)).toBeNull();
    expect(fromCondition({ ...old, metric: 'system.network.io', agg: 'max' })).toBeNull();
    expect(fromCondition({ type: 'LOG_COUNT', query: 'service:api', op: '>', value: 1, window: '5m', for: '0m', noData: 'KEEP' })).toBeNull();
  });

  it('names and describes a rule the way a person would', () => {
    const s = { watch: 'cpu' as const, direction: 'above' as const, value: 90, window: '5m', hold: '10m' };
    expect(simpleName(s)).toBe('CPU busy above 90%');
    expect(simpleSentence(s)).toBe('cpu busy is above 90% (averaged over 5 minutes) for 10 minutes');
    expect(simpleSentence(defaults('heartbeat'))).toBe('a server stops reporting for 5 minutes');
    expect(simpleName(defaults('errors'))).toBe('Error log lines above 10 in 5 minutes');
  });
});

describe('APM alerts in the same form', () => {
  it('watches every service, or one by name, in percent and milliseconds as APM shows them', () => {
    expect(toCondition({ watch: 'svc_errors', direction: 'above', value: 5, window: '5m', hold: '5m' }))
      .toMatchObject({ type: 'APM_ERROR_RATE', op: '>', value: 5, filters: [], noData: 'OK' });
    expect(toCondition({ watch: 'svc_latency', direction: 'above', value: 800, window: '5m', hold: '10m', target: 'billops-service' }))
      .toMatchObject({ type: 'APM_LATENCY', value: 800, filters: [{ k: 'service', op: '=', v: 'billops-service' }] });
    expect(toCondition({ watch: 'outside_errors', direction: 'above', value: 20, window: '10m', hold: '5m', target: 'chat.googleapis.com' }))
      .toMatchObject({ type: 'APM_OUTSIDE_ERRORS', filters: [{ k: 'peer', op: '=', v: 'chat.googleapis.com' }] });
  });

  it('reopens APM rules in the form with their target', () => {
    for (const s of [
      { watch: 'svc_errors' as const, direction: 'above' as const, value: 5, window: '5m', hold: '5m', target: 'xamops-service' },
      { watch: 'svc_latency' as const, direction: 'above' as const, value: 1200, window: '15m', hold: '10m' },
      { watch: 'outside_errors' as const, direction: 'above' as const, value: 20, window: '10m', hold: '5m', target: 'AWS sts' },
    ]) {
      expect(fromCondition(toCondition(s))).toEqual(s);
    }
    expect(fromCondition({ type: 'APM_ERROR_RATE', op: '>', value: 5, window: '5m', for: '0m', noData: 'OK', filters: [{ k: 'peer', op: '=', v: 'x' }] })).toBeNull();
  });

  it('names APM rules by what they watch', () => {
    expect(simpleName({ watch: 'svc_errors', direction: 'above', value: 5, window: '5m', hold: '5m', target: 'api-gateway' })).toBe('api-gateway: errors above 5%');
    expect(simpleName(defaults('svc_latency'))).toBe('Any service: p95 above 1000 ms');
    expect(simpleSentence({ watch: 'outside_errors', direction: 'above', value: 20, window: '10m', hold: '5m', target: 'chat.googleapis.com' }))
      .toBe('more than 20% of calls to chat.googleapis.com fail (over 10 minutes) for 5 minutes');
  });
});

describe('email on a rule', () => {
  const channels: XpChannel[] = [
    { id: 1, accountId: 1, kind: 'SLACK', name: '#ops', configured: true, summary: 'hooks' },
    { id: 2, accountId: 1, kind: 'EMAIL', name: 'Alert emails', configured: true, summary: 'o***@x.com' },
  ];
  const rule = (ids: number[]): XpAlertRule => ({ name: 'r', enabled: true, severity: 'HIGH', scope: { accountIds: [1] }, condition: toCondition(defaults('cpu')), grouping: { by: [], dedupeWindow: '30m' }, routing: { channelIds: ids, createTicket: false } });

  it('turns email on and off without touching the other channels', () => {
    expect(sendsEmail(rule([1]), channels)).toBe(false);
    expect(withEmail(rule([1]), channels, true).channelIds).toEqual([1, 2]);
    expect(sendsEmail(rule([1, 2]), channels)).toBe(true);
    expect(withEmail(rule([1, 2]), channels, false).channelIds).toEqual([1]);
    expect(withEmail(rule([]), [], true, 7).channelIds).toEqual([7]);
  });

  it('names the primary user as who gets an alert nobody chose recipients for, else the alert email', () => {
    const me: XpRecipientCandidate = { userId: 2, name: 'me', email: 'me@x.com', you: true, primary: false };
    const boss: XpRecipientCandidate = { userId: 1, name: 'boss', email: 'boss@x.com', you: false, primary: true };
    expect(defaultRecipients([me, boss], 'o***@x.com')).toBe('the primary user, boss (boss@x.com)');
    expect(defaultRecipients([{ ...boss, name: 'boss@x.com' }])).toBe('the primary user, boss@x.com');
    expect(defaultRecipients([boss, { ...boss, userId: 3, name: 'ceo', email: 'ceo@x.com' }])).toBe('the primary users, boss (boss@x.com) and ceo (ceo@x.com)');
    expect(defaultRecipients([me], 'o***@x.com')).toBe('o***@x.com');
    expect(defaultRecipients([me])).toBeUndefined();
    expect(defaultRecipients(undefined, 'o***@x.com')).toBe('the primary user');
  });
});
