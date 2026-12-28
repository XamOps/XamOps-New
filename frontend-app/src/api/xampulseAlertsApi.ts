import { fromCondition, simpleSentence } from '../components/XamPulse/alerts/watches';
import { xpGet, xpPost, xpRequest } from './xampulseApi';
import type {
  XpAlertPreview, XpAlertRule, XpChannel, XpChannelInput, XpIncident, XpIncidentAction, XpPage, XpPredefinedAlert, XpPredefinedAlertUpdate,
  XpRecipientCandidate, XpSilence,
} from '../types/xampulse';

export type IncidentVerb = 'ack' | 'unack' | 'snooze' | 'resolve' | 'comment';
export interface IncidentListParams { state?: string; from?: string; to?: string; page?: number; size?: number }

export const xampulseAlertsApi = {
  rules: (accountIds: number[]) => xpGet<XpAlertRule[]>('/alerts/rules', { accountIds }),
  createRule: (r: XpAlertRule) => xpPost<XpAlertRule>('/alerts/rules', r),
  updateRule: (r: XpAlertRule) => xpRequest<XpAlertRule>('PUT', `/alerts/rules/${r.id}`, { body: r }),
  deleteRule: (id: number) => xpRequest<Record<string, never>>('DELETE', `/alerts/rules/${id}`),
  preview: (r: XpAlertRule) => xpPost<XpAlertPreview>('/alerts/rules/preview', r),
  /** The built-in alerts each account runs, with its own on/off, threshold and email. */
  predefined: (accountIds: number[]) => xpGet<XpPredefinedAlert[]>('/alerts/predefined', { accountIds }),
  /** The application (app-down) alerts: port, service, requests and logs, with each account's settings and the default. */
  applicationAlerts: (accountIds: number[]) => xpGet<XpPredefinedAlert[]>('/alerts/predefined/application', { accountIds }),
  /** The security alerts (possible crypto mining), with each account's settings and the default. */
  securityAlerts: (accountIds: number[]) => xpGet<XpPredefinedAlert[]>('/alerts/predefined/security', { accountIds }),
  updatePredefined: (accountId: number, key: string, change: XpPredefinedAlertUpdate) =>
    xpRequest<XpPredefinedAlert>('PUT', `/alerts/predefined/${encodeURIComponent(key)}`, { query: { accountId }, body: change }),
  resetPredefined: (accountId: number, key: string) =>
    xpRequest<XpPredefinedAlert>('DELETE', `/alerts/predefined/${encodeURIComponent(key)}`, { query: { accountId } }),
  /** The team members who can be picked to receive this account's alert emails. */
  recipients: (accountId: number) => xpGet<XpRecipientCandidate[]>('/alerts/recipients', { accountId }),
  incidents: (accountIds: number[], params: IncidentListParams = {}) => xpGet<XpPage<XpIncident>>('/alerts/incidents', { accountIds, ...params }),
  incident: (id: number) => xpGet<XpIncident>(`/alerts/incidents/${id}`),
  incidentAction: (id: number, verb: IncidentVerb, a: XpIncidentAction) => xpPost<XpIncident>(`/alerts/incidents/${id}/${verb}`, a),
  silences: (accountIds: number[]) => xpGet<XpSilence[]>('/alerts/silences', { accountIds }),
  createSilence: (s: XpSilence) => xpPost<XpSilence>('/alerts/silences', s),
  deleteSilence: (id: number) => xpRequest<Record<string, never>>('DELETE', `/alerts/silences/${id}`),
  channels: (accountId: number) => xpGet<XpChannel[]>('/alerts/channels', { accountId }),
  createChannel: (c: XpChannelInput) => xpPost<XpChannel>('/alerts/channels', c),
  deleteChannel: (id: number) => xpRequest<Record<string, never>>('DELETE', `/alerts/channels/${id}`),
  testChannel: (id: number) => xpPost<Record<string, never>>(`/alerts/channels/${id}/test`, {}),
};

/** Plain-language sentence for a rule, e.g. "Alert HIGH when average cpu > 90% for 10m on 2 accounts". */
export function describeRule(r: XpAlertRule): string {
  const c = r.condition;
  const scope = r.scope.tag ? `hosts tagged ${r.scope.tag}` : r.scope.instanceIds?.length ? `${r.scope.instanceIds.length} selected host(s)` : 'all hosts';
  // A rule made with the simple form reads as the form put it: "CPU busy is above 90%", not "idle < 0.1".
  const simple = fromCondition(c);
  if (simple) return `Alert ${r.severity} when ${simpleSentence(simple)} on ${scope}`;
  const dur = c.for && c.for !== '0m' ? ` for ${c.for}` : '';
  switch (c.type) {
    case 'METRIC_THRESHOLD':
      return `Alert ${r.severity} when ${c.agg ?? 'avg'} ${c.metric ?? 'metric'} is ${c.op} ${c.value ?? '?'} over ${c.window}${dur} on ${scope}`;
    case 'LOG_COUNT':
      return `Alert ${r.severity} when matching logs${c.query ? ` (${c.query})` : ''} number ${c.op} ${c.value ?? '?'} in ${c.window}${dur} on ${scope}`;
    case 'HEARTBEAT_MISSING':
      return `Alert ${r.severity} when ${scope} stop reporting for ${c.window}`;
    case 'METRIC_ANOMALY':
      return `Alert ${r.severity} when ${c.metric ?? 'metric'} leaves its normal band over ${c.window}${dur} on ${scope}`;
    case 'FORECAST':
      return `Alert ${r.severity} when ${c.metric ?? 'a filesystem'} is forecast to be full within ${c.forecastDays ?? 7} days on ${scope}`;
    case 'APM_ERROR_RATE':
      return `Alert ${r.severity} when the error rate of ${c.filters?.[0]?.v ?? 'any service'} is ${c.op} ${c.value ?? '?'}% over ${c.window}${dur}`;
    case 'APM_LATENCY':
      return `Alert ${r.severity} when the p95 response time of ${c.filters?.[0]?.v ?? 'any service'} is ${c.op} ${c.value ?? '?'} ms over ${c.window}${dur}`;
    case 'APM_OUTSIDE_ERRORS':
      return `Alert ${r.severity} when calls to ${c.filters?.[0]?.v ?? 'any outside service'} fail ${c.op} ${c.value ?? '?'}% over ${c.window}${dur}`;
  }
}
