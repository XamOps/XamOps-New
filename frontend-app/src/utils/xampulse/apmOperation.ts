/**
 * The endpoint and call-out drawer's words and queries, pure: which row it is, the one-line summary, how a failure
 * group reads, and the log searches its "Related logs" run (by the example requests' trace ids, and by where it ran).
 */
import type { XpApmCaller, XpApmErrorGroup, XpApmOperation, XpApmOperationDetail, XpApmOperationKey, XpApmPlace } from '../../types/xampulse';
import { endpointDelta, formatMs } from './apm';
import { formatAgo, formatCount } from './format';
import { quoteIfNeeded } from './filterDsl';

/** A failure group last seen this close to the end of the range is still failing (the Noise view's "still going"). */
export const STILL_FAILING_MS = 10 * 60_000;
/** Trace ids searched in the logs at most (the log query has a length limit). */
export const MAX_LOG_TRACE_IDS = 20;
/** Containers or hosts searched in the logs at most. */
export const MAX_LOG_PLACES = 10;

const pct = (v: number) => `${v < 10 && v > 0 ? v.toFixed(1) : Math.round(v)}%`;

/** A call out (a client or producer span), not one of the service's endpoints or jobs. */
export const isCallOut = (kind: string): boolean => kind === 'CLIENT' || kind === 'PRODUCER';

/**
 * The drawer's key for a row of the Endpoints and jobs or the Calls out table. A call out is keyed by its destination
 * as the tracer recorded it: the address, not the name it was looked up as, and '' when it recorded none.
 */
export function operationKeyOf(o: Pick<XpApmOperation, 'kind' | 'name' | 'held' | 'fromItself' | 'dbSystem' | 'peer' | 'address'>): XpApmOperationKey {
  const key = { kind: o.kind, name: o.name, held: o.fromItself ? 2 : o.held ? 1 : 0 };
  return isCallOut(o.kind) ? { ...key, dbSystem: o.dbSystem ?? '', peer: o.address ?? o.peer ?? '' } : key;
}

/** What an operation is, in words. */
export function operationKindLabel(kind: string): string {
  if (kind === 'CLIENT') return 'Call';
  if (kind === 'PRODUCER') return 'Message sent';
  return kind === 'SERVER' ? 'Endpoint' : kind === 'CONSUMER' ? 'Message handler' : 'Job';
}

/** Where a call out went, as the Calls out table writes it: "postgresql on demo-orders-db". */
export function destinationText(dbSystem: string | null | undefined, peer: string | null | undefined): string {
  return [dbSystem, peer].filter(Boolean).join(' on ') || 'no destination recorded';
}

/** An endpoint a call was made in, or what it means when there was none. */
export const callerLabel = (c: Pick<XpApmCaller, 'name'>): string => c.name ?? 'No request around it (background work)';

/** A Java-style class name's last part: com.stripe.exception.ApiConnectionException → ApiConnectionException. */
export const shortType = (t: string | undefined): string | undefined => t?.split('.').pop() || undefined;

/** A failure group in a few words: "502 ApiConnectionException", its message, or its status. */
export function errorGroupLabel(g: XpApmErrorGroup): string {
  const type = shortType(g.exceptionType);
  const head = [g.httpStatus, type].filter(Boolean).join(' ');
  if (head) return head;
  if (g.message) return g.message.length > 60 ? `${g.message.slice(0, 59)}…` : g.message;
  return 'failures with no message';
}

/** Whether a group still fails at the end of the range, and how to say when it last did. */
export function failureState(g: XpApmErrorGroup, toMs: number): { still: boolean; text: string } {
  if (!g.lastSeen) return { still: false, text: 'last time unknown' };
  const still = toMs - Date.parse(g.lastSeen) <= STILL_FAILING_MS;
  return { still, text: still ? 'still failing' : `stopped ${formatAgo(g.lastSeen, toMs)}` };
}

/** Where most of a group's failures were: "api on i-0abc and 2 more hosts". */
export function whereText(g: Pick<XpApmErrorGroup, 'containerName' | 'instanceId' | 'hosts'>): string {
  const lead = g.containerName && g.instanceId ? `${g.containerName} on ${g.instanceId}` : g.containerName ?? g.instanceId ?? 'an unknown host';
  return g.hosts > 1 ? `${lead} and ${g.hosts - 1} more host${g.hosts === 2 ? '' : 's'}` : lead;
}

/**
 * The drawer's first line: how many failed and mostly why, the p95 and how it moved against the comparison window
 * (by the same rules as the table's "vs" column), and when it last failed.
 */
export function operationSummary(d: XpApmOperationDetail, toMs: number, compare?: { label: string; before?: XpApmOperation }): string {
  const s = d.summary;
  const unit = isCallOut(d.kind) ? 'call' : 'request';
  const parts: string[] = [];
  if (s.errors > 0) {
    const top = d.errors[0];
    const word = top && top.count * 2 >= s.errors ? 'mostly' : 'most often';
    parts.push(`${formatCount(s.errors)} of ${formatCount(s.calls)} failed (${pct(s.errorPct)})${top ? `, ${word} ${errorGroupLabel(top)}` : ''}`);
  } else {
    parts.push(`No failures in ${formatCount(s.calls)} ${unit}${s.calls === 1 ? '' : 's'}`);
  }
  const unknown = d.call?.noResponse ?? 0;
  if (unknown > 0) parts.push(`${formatCount(unknown)} with no response seen`);
  let latency = `p95 ${formatMs(s.p95Ms)}`;
  const delta = compare ? endpointDelta(s, compare.before) : undefined;
  if (compare && delta?.kind === 'delta' && delta.p95Pct != null) {
    const p = delta.p95Pct;
    latency += `, ${p > 0 ? '+' : p < 0 ? '−' : '±'}${Math.abs(p)}% vs ${compare.label}`;
  } else if (compare && delta?.kind === 'new') {
    latency += `, new since ${compare.label}`;
  }
  parts.push(latency);
  const last = d.errors.map((g) => (g.lastSeen ? Date.parse(g.lastSeen) : 0)).reduce((a, b) => Math.max(a, b), 0);
  if (last > 0) parts.push(`last failure ${formatAgo(new Date(last).toISOString(), toMs)}`);
  return `${parts.join('; ')}.`;
}

/** The example requests' trace ids, failed ones first, for the logs written while handling them. */
export function logTraceIds(d: Pick<XpApmOperationDetail, 'failed' | 'errors' | 'slowest'>, max = MAX_LOG_TRACE_IDS): string[] {
  const ids = [...d.failed.map((r) => r.traceId), ...d.errors.map((g) => g.exampleTraceId ?? ''), ...d.slowest.map((r) => r.traceId)]
    .filter((id) => /^[0-9a-f]{32}$/.test(id));
  return Array.from(new Set(ids)).slice(0, max);
}

/** One field with one or more values, as the log search writes it. */
function anyOf(field: string, values: string[]): string {
  const vs = values.map(quoteIfNeeded);
  return vs.length === 1 ? `${field}:${vs[0]}` : `${field}:(${vs.join(' OR ')})`;
}

/** The log lines that carry any of these trace ids, or '' with none. */
export const traceLogQuery = (ids: string[]): string => (ids.length ? anyOf('trace_id', ids) : '');

/**
 * Warnings and errors from where the endpoint ran: by its containers when it ran in any (by name, else by short id),
 * else by its hosts. null when it ran nowhere known.
 */
export function placesLogQuery(places: XpApmPlace[], max = MAX_LOG_PLACES): { query: string; by: 'container' | 'host'; values: string[] } | null {
  const containers = Array.from(new Set(places.map((p) => p.containerName ?? p.containerId?.slice(0, 12) ?? '').filter(Boolean))).slice(0, max);
  if (containers.length) return { query: `${anyOf('container', containers)} severity:>=warn`, by: 'container', values: containers };
  const hosts = Array.from(new Set(places.map((p) => p.instanceId).filter(Boolean))).slice(0, max);
  return hosts.length ? { query: `${anyOf('instance', hosts)} severity:>=warn`, by: 'host', values: hosts } : null;
}
