import type { XpAlertRule, XpChannel, XpEmailRecipients, XpRecipientCandidate } from '../../../types/xampulse';

/**
 * The simple rule form: what to watch, picked from a list, turned into the condition the server evaluates.
 *
 * The server compares raw values (TenantScopedQueryBuilder.alertMetric): utilisations are fractions (0..1), and CPU
 * arrives as one series per state, so "CPU above 90%" is "idle below 0.10", the same reading as the Hosts pages
 * (HostQueryService CPU_BUSY, MEMORY_USED, DISK_FULLEST). Every choice here maps one way to a condition and back, so a
 * rule made with the form opens in the form again; anything else opens as a custom rule.
 */
export type WatchId = 'cpu' | 'memory' | 'disk' | 'load' | 'heartbeat' | 'errors' | 'disk_forecast' | 'cpu_unusual' | 'memory_unusual'
  | 'svc_errors' | 'svc_latency' | 'outside_errors';
export type Direction = 'above' | 'below';

export interface Watch {
  id: WatchId;
  label: string;
  /** One line under the choice: what exactly is measured. */
  help: string;
  /** What the user sets: a percentage, a plain number, a count of lines, a number of days, milliseconds, or nothing. */
  input: 'percent' | 'number' | 'count' | 'days' | 'ms' | 'none';
  /** Where it sits in the list. */
  group: 'Servers' | 'Logs' | 'Applications (APM)';
  /** APM choices watch every service (or outside service) or one picked by name. */
  target?: 'service' | 'outside';
  directions: Direction[];
  defaultValue?: number;
  defaultWindow: string;
  defaultFor: string;
  /** Whether "averaged over" and "for at least" apply to it. */
  hasWindow: boolean;
  hasFor: boolean;
  severity: XpAlertRule['severity'];
}

export const WATCHES: Watch[] = [
  { id: 'cpu', label: 'CPU busy', help: 'Share of CPU time not idle, across all cores (as Hosts shows it).', input: 'percent', group: 'Servers', directions: ['above', 'below'], defaultValue: 90, defaultWindow: '5m', defaultFor: '10m', hasWindow: true, hasFor: true, severity: 'HIGH' },
  { id: 'memory', label: 'Memory used', help: 'Share of memory in use (as Hosts shows it).', input: 'percent', group: 'Servers', directions: ['above', 'below'], defaultValue: 90, defaultWindow: '5m', defaultFor: '10m', hasWindow: true, hasFor: true, severity: 'HIGH' },
  { id: 'disk', label: 'Disk space used', help: 'The fullest disk on the server (as Hosts shows it).', input: 'percent', group: 'Servers', directions: ['above'], defaultValue: 85, defaultWindow: '5m', defaultFor: '10m', hasWindow: true, hasFor: true, severity: 'HIGH' },
  { id: 'load', label: 'Load average (5 minutes)', help: 'Processes running or waiting for CPU. Compare it with the number of cores.', input: 'number', group: 'Servers', directions: ['above'], defaultValue: 4, defaultWindow: '5m', defaultFor: '10m', hasWindow: true, hasFor: true, severity: 'MEDIUM' },
  { id: 'heartbeat', label: 'Server stops reporting', help: 'The agent sent nothing (server down, stopped, or cut off).', input: 'none', group: 'Servers', directions: [], defaultWindow: '5m', defaultFor: '0m', hasWindow: true, hasFor: false, severity: 'CRITICAL' },
  { id: 'disk_forecast', label: 'Disk will fill up', help: 'Forecast from the last 14 days of disk use.', input: 'days', group: 'Servers', directions: [], defaultValue: 7, defaultWindow: '1h', defaultFor: '0m', hasWindow: false, hasFor: false, severity: 'MEDIUM' },
  { id: 'cpu_unusual', label: 'Unusual CPU', help: 'CPU outside the range XamPulse learned for this server at this hour of the week.', input: 'none', group: 'Servers', directions: [], defaultWindow: '15m', defaultFor: '15m', hasWindow: true, hasFor: true, severity: 'MEDIUM' },
  { id: 'memory_unusual', label: 'Unusual memory', help: 'Memory outside the range XamPulse learned for this server at this hour of the week.', input: 'none', group: 'Servers', directions: [], defaultWindow: '15m', defaultFor: '15m', hasWindow: true, hasFor: true, severity: 'MEDIUM' },
  { id: 'errors', label: 'Error log lines', help: 'Log lines with severity error or worse.', input: 'count', group: 'Logs', directions: ['above'], defaultValue: 10, defaultWindow: '5m', defaultFor: '0m', hasWindow: true, hasFor: false, severity: 'HIGH' },
  { id: 'svc_errors', label: 'Service error rate', help: 'Share of a service\'s requests that failed, as APM shows it. Judged once the service had 20 requests in the window.', input: 'percent', group: 'Applications (APM)', target: 'service', directions: ['above'], defaultValue: 5, defaultWindow: '5m', defaultFor: '5m', hasWindow: true, hasFor: true, severity: 'HIGH' },
  { id: 'svc_latency', label: 'Service response time (p95)', help: 'The time 95% of a service\'s requests finish within, as APM shows it. Judged once the service had 5 requests in the window.', input: 'ms', group: 'Applications (APM)', target: 'service', directions: ['above'], defaultValue: 1000, defaultWindow: '5m', defaultFor: '10m', hasWindow: true, hasFor: true, severity: 'MEDIUM' },
  { id: 'outside_errors', label: 'Outside service failing', help: 'Share of calls your services make to an outside API or host that failed (databases and your own services are left out). Judged once there were 20 calls in the window.', input: 'percent', group: 'Applications (APM)', target: 'outside', directions: ['above'], defaultValue: 20, defaultWindow: '10m', defaultFor: '5m', hasWindow: true, hasFor: true, severity: 'MEDIUM' },
];

export const watchById = (id: WatchId): Watch => WATCHES.find((w) => w.id === id) as Watch;

/** Durations offered in the form, with words for them. */
export const WINDOWS: [string, string][] = [['1m', '1 minute'], ['5m', '5 minutes'], ['10m', '10 minutes'], ['15m', '15 minutes'], ['30m', '30 minutes'], ['1h', '1 hour']];
export const HOLDS: [string, string][] = [['0m', 'immediately'], ['1m', '1 minute'], ['5m', '5 minutes'], ['10m', '10 minutes'], ['15m', '15 minutes'], ['30m', '30 minutes'], ['1h', '1 hour']];
export const durationWords = (d: string): string => [...WINDOWS, ...HOLDS].find(([v]) => v === d)?.[1] ?? d;

/** target: the one service or outside service an APM choice watches; absent means all of them. */
export interface Simple { watch: WatchId; direction: Direction; value: number; window: string; hold: string; target?: string }

const CPU = 'system.cpu.utilization';
const MEMORY = 'system.memory.utilization';
const DISK = 'system.filesystem.utilization';
const LOAD = 'system.cpu.load_average.5m';
const ERRORS = 'severity:>=error';

/** 0.1 + 0.2 style noise would make a 90% rule read 89.99999%: fractions are kept to four places. */
const frac = (pct: number): number => Math.round(pct * 100) / 10_000;
const pct = (f: number): number => Math.round(f * 10_000) / 100;

export function toCondition(s: Simple): XpAlertRule['condition'] {
  const base = { window: s.window, for: s.hold, noData: 'KEEP' as const };
  const op = (d: Direction): '>' | '<' => (d === 'above' ? '>' : '<');
  switch (s.watch) {
    case 'cpu': // busy above X% is idle below (100 - X)%
      return { ...base, type: 'METRIC_THRESHOLD', metric: CPU, filters: [{ k: 'state', op: '=', v: 'idle' }], agg: 'avg', op: s.direction === 'above' ? '<' : '>', value: frac(100 - s.value) };
    case 'memory':
      return { ...base, type: 'METRIC_THRESHOLD', metric: MEMORY, filters: [{ k: 'state', op: '=', v: 'used' }], agg: 'avg', op: op(s.direction), value: frac(s.value) };
    case 'disk':
      return { ...base, type: 'METRIC_THRESHOLD', metric: DISK, filters: [], agg: 'max', op: op(s.direction), value: frac(s.value) };
    case 'load':
      return { ...base, type: 'METRIC_THRESHOLD', metric: LOAD, filters: [], agg: 'avg', op: op(s.direction), value: s.value };
    case 'heartbeat':
      return { ...base, type: 'HEARTBEAT_MISSING', op: '>', for: '0m', noData: 'ALERT' };
    case 'errors':
      return { ...base, type: 'LOG_COUNT', query: ERRORS, agg: 'count', op: '>', value: s.value, for: '0m' };
    case 'disk_forecast':
      return { ...base, type: 'FORECAST', metric: DISK, op: '>', forecastDays: s.value, window: '1h', for: '0m' };
    case 'cpu_unusual':
      return { ...base, type: 'METRIC_ANOMALY', metric: CPU, op: '>' };
    case 'memory_unusual':
      return { ...base, type: 'METRIC_ANOMALY', metric: MEMORY, op: '>' };
    // APM: a percentage (not a fraction) or milliseconds, as the APM page shows them. No traffic means nothing failing.
    case 'svc_errors':
      return { ...base, type: 'APM_ERROR_RATE', op: '>', value: s.value, filters: s.target ? [{ k: 'service', op: '=', v: s.target }] : [], noData: 'OK' };
    case 'svc_latency':
      return { ...base, type: 'APM_LATENCY', op: '>', value: s.value, filters: s.target ? [{ k: 'service', op: '=', v: s.target }] : [], noData: 'OK' };
    case 'outside_errors':
      return { ...base, type: 'APM_OUTSIDE_ERRORS', op: '>', value: s.value, filters: s.target ? [{ k: 'peer', op: '=', v: s.target }] : [], noData: 'OK' };
  }
}

/** The one name an APM condition watches, undefined for all of them, or null when its filters are not a single name. */
function apmTarget(c: XpAlertRule['condition'], key: 'service' | 'peer'): string | undefined | null {
  if (!c.filters || c.filters.length === 0) return undefined;
  const f = c.filters[0];
  return c.filters.length === 1 && f.k === key && f.op === '=' && f.v ? f.v : null;
}

const onlyFilter = (c: XpAlertRule['condition'], k: string, v: string): boolean =>
  c.filters?.length === 1 && c.filters[0].k === k && c.filters[0].op === '=' && c.filters[0].v === v;
const noFilters = (c: XpAlertRule['condition']): boolean => !c.filters || c.filters.length === 0;
const simpleOp = (c: XpAlertRule['condition']): boolean => c.op === '>' || c.op === '<';

/** The form's reading of a condition, or null when it is a custom rule the form cannot show. */
export function fromCondition(c: XpAlertRule['condition']): Simple | null {
  const t = { window: c.window, hold: c.for || '0m' };
  if (c.type === 'METRIC_THRESHOLD' && c.value !== undefined && simpleOp(c)) {
    if (c.metric === CPU && c.agg === 'avg' && onlyFilter(c, 'state', 'idle')) {
      return { ...t, watch: 'cpu', direction: c.op === '<' ? 'above' : 'below', value: pct(1 - c.value) };
    }
    if (c.metric === MEMORY && c.agg === 'avg' && onlyFilter(c, 'state', 'used')) {
      return { ...t, watch: 'memory', direction: c.op === '>' ? 'above' : 'below', value: pct(c.value) };
    }
    if (c.metric === DISK && c.agg === 'max' && noFilters(c) && c.op === '>') {
      return { ...t, watch: 'disk', direction: 'above', value: pct(c.value) };
    }
    if (c.metric === LOAD && c.agg === 'avg' && noFilters(c) && c.op === '>') {
      return { ...t, watch: 'load', direction: 'above', value: c.value };
    }
    return null;
  }
  if (c.type === 'HEARTBEAT_MISSING') return { ...t, watch: 'heartbeat', direction: 'above', value: 0 };
  if (c.type === 'LOG_COUNT' && c.query === ERRORS && c.op === '>' && c.value !== undefined) return { ...t, watch: 'errors', direction: 'above', value: c.value };
  if (c.type === 'FORECAST' && (c.metric ?? DISK) === DISK) return { ...t, watch: 'disk_forecast', direction: 'above', value: c.forecastDays ?? 7 };
  if ((c.type === 'APM_ERROR_RATE' || c.type === 'APM_LATENCY' || c.type === 'APM_OUTSIDE_ERRORS') && c.op === '>' && c.value !== undefined) {
    const target = apmTarget(c, c.type === 'APM_OUTSIDE_ERRORS' ? 'peer' : 'service');
    if (target === null) return null;
    const watch: WatchId = c.type === 'APM_ERROR_RATE' ? 'svc_errors' : c.type === 'APM_LATENCY' ? 'svc_latency' : 'outside_errors';
    return { ...t, watch, direction: 'above', value: c.value, ...(target ? { target } : {}) };
  }
  if (c.type === 'METRIC_ANOMALY' && noFilters(c)) {
    if (c.metric === CPU) return { ...t, watch: 'cpu_unusual', direction: 'above', value: 0 };
    if (c.metric === MEMORY) return { ...t, watch: 'memory_unusual', direction: 'above', value: 0 };
  }
  return null;
}

export const defaults = (id: WatchId): Simple => {
  const w = watchById(id);
  return { watch: id, direction: w.directions[0] ?? 'above', value: w.defaultValue ?? 0, window: w.defaultWindow, hold: w.defaultFor };
};

const amount = (s: Simple, w: Watch): string =>
  w.input === 'percent' ? `${s.value}%` : w.input === 'count' ? `${s.value} lines` : w.input === 'ms' ? `${s.value} ms` : String(s.value);

/** A short name for the rule, e.g. "CPU busy above 90%". */
export function simpleName(s: Simple): string {
  const w = watchById(s.watch);
  switch (w.id) {
    case 'svc_errors': return `${s.target ?? 'Any service'}: errors above ${amount(s, w)}`;
    case 'svc_latency': return `${s.target ?? 'Any service'}: p95 above ${amount(s, w)}`;
    case 'outside_errors': return `${s.target ?? 'An outside service'}: failing above ${amount(s, w)}`;
    default: break;
  }
  switch (w.input) {
    case 'percent': case 'number': return `${w.label} ${s.direction} ${amount(s, w)}`;
    case 'count': return `${w.label} above ${s.value} in ${durationWords(s.window)}`;
    case 'days': return `Disk will fill within ${s.value} days`;
    default: return w.label;
  }
}

/** The rule in a sentence, e.g. "CPU busy is above 90% (averaged over 5 minutes) for 10 minutes". */
export function simpleSentence(s: Simple): string {
  const w = watchById(s.watch);
  const hold = w.hasFor && s.hold !== '0m' ? ` for ${durationWords(s.hold)}` : '';
  switch (w.id) {
    case 'heartbeat': return `a server stops reporting for ${durationWords(s.window)}`;
    case 'errors': return `more than ${s.value} error log lines arrive in ${durationWords(s.window)}`;
    case 'disk_forecast': return `a disk is forecast to fill within ${s.value} days`;
    case 'svc_errors': return `more than ${amount(s, w)} of ${s.target ? `${s.target}'s` : 'a service\'s'} requests fail (over ${durationWords(s.window)})${hold}`;
    case 'svc_latency': return `${s.target ? `${s.target}'s` : 'a service\'s'} p95 response time is above ${amount(s, w)} (over ${durationWords(s.window)})${hold}`;
    case 'outside_errors': return `more than ${amount(s, w)} of calls to ${s.target ?? 'an outside service'} fail (over ${durationWords(s.window)})${hold}`;
    case 'cpu_unusual': case 'memory_unusual': return `${w.label.replace('Unusual ', '').toLowerCase()} leaves its normal range (over ${durationWords(s.window)})${hold}`;
    default: return `${w.label.toLowerCase()} is ${s.direction} ${amount(s, w)} (averaged over ${durationWords(s.window)})${hold}`;
  }
}

// ---- email -------------------------------------------------------------------------------------------------------

export const emailChannelIds = (channels: XpChannel[]): number[] => channels.filter((c) => c.kind === 'EMAIL').map((c) => c.id);

/** How many people and addresses a recipient list holds (0 for none). */
export const recipientCount = (r?: XpEmailRecipients | null): number => (r ? r.userIds.length + r.emails.length : 0);

/** "2 people and 1 other address", for a recipient list. */
export function recipientSummary(r: XpEmailRecipients): string {
  const people = r.userIds.length;
  const other = r.emails.length;
  const parts = [people ? `${people} ${people === 1 ? 'person' : 'people'}` : '', other ? `${other} other ${other === 1 ? 'address' : 'addresses'}` : ''].filter(Boolean);
  return parts.join(' and ');
}

/** "uat.admin (admin@company.com)", or the address alone when it is also the name. */
export const personLabel = (p: XpRecipientCandidate): string => (p.email && p.email !== p.name ? `${p.name} (${p.email})` : p.name);

/**
 * Who an alert's email goes to while nobody is chosen for it, for a sentence. The server sends it to the account's
 * primary user, or to the account's alert email when there is no primary user with an address; undefined when there is
 * neither. Until the team has loaded: "the primary user".
 */
export function defaultRecipients(team: XpRecipientCandidate[] | undefined, alertEmail?: string): string | undefined {
  if (!team) return 'the primary user';
  const primary = team.filter((p) => p.primary);
  if (primary.length > 0) return `the primary user${primary.length > 1 ? 's' : ''}, ${primary.map(personLabel).join(' and ')}`;
  return alertEmail || undefined;
}

/** Whether the rule sends email: it has its own recipients, or one of its channels is an email channel. */
export const sendsEmail = (r: XpAlertRule, channels: XpChannel[]): boolean => {
  if (recipientCount(r.routing.emailRecipients) > 0) return true;
  const ids = new Set(emailChannelIds(channels));
  return r.routing.channelIds.some((id) => ids.has(id));
};

/**
 * The rule's routing with email switched on or off. On: the rule's own recipients when it has them, else one email
 * channel added. Off: every email channel and the rule's own recipients removed.
 */
export function withEmail(r: XpAlertRule, channels: XpChannel[], on: boolean, emailChannelId?: number): XpAlertRule['routing'] {
  const { emailRecipients, ...routing } = r.routing;
  const email = new Set(emailChannelIds(channels));
  const rest = routing.channelIds.filter((id) => !email.has(id) && id !== emailChannelId);
  if (on && emailRecipients && recipientCount(emailRecipients) > 0) return { ...routing, channelIds: rest, emailRecipients };
  const add = on ? (emailChannelId ?? emailChannelIds(channels)[0]) : undefined;
  return { ...routing, channelIds: add === undefined ? rest : [...rest, add] };
}

export const EMAIL_PATTERN = /^[^@\s,;]{1,64}@[^@\s,;]{1,255}\.[^@\s,;]{2,}$/;
