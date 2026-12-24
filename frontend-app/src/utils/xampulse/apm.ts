/**
 * APM helpers: a trace's spans as a tree for the waterfall, the time each span spent itself (not waiting on its
 * children), where a trace's time went, and the wording the APM pages share. Pure functions, unit-tested.
 */
import type { XpAlertRule, XpApmMapEdge, XpApmMapNode, XpApmOperation, XpApmOverview, XpApmService, XpApmSpan, XpApmTracedHost } from '../../types/xampulse';
import type { FilterDimension, FilterOption } from './listFilters';

export interface WaterfallRow { span: XpApmSpan; depth: number; children: number; selfMs: number }

/**
 * The spans in tree order (each span followed by its children, earliest first). A span whose parent was not received
 * starts its own branch at the top level. Collapsed spans keep their row and hide everything under them.
 */
export function waterfall(spans: XpApmSpan[], collapsed: ReadonlySet<string> = new Set()): WaterfallRow[] {
  const byId = new Map(spans.map((s) => [s.spanId, s]));
  const kids = new Map<string, XpApmSpan[]>();
  const roots: XpApmSpan[] = [];
  for (const s of spans) {
    if (s.parentSpanId && byId.has(s.parentSpanId) && s.parentSpanId !== s.spanId) {
      const list = kids.get(s.parentSpanId) ?? [];
      list.push(s);
      kids.set(s.parentSpanId, list);
    } else {
      roots.push(s);
    }
  }
  const byStart = (a: XpApmSpan, b: XpApmSpan) => a.startMs - b.startMs || a.spanId.localeCompare(b.spanId);
  roots.sort(byStart);
  kids.forEach((list) => list.sort(byStart));
  const out: WaterfallRow[] = [];
  const seen = new Set<string>();
  const walk = (s: XpApmSpan, depth: number) => {
    if (seen.has(s.spanId)) return; // a malformed trace with a parent cycle
    seen.add(s.spanId);
    const children = kids.get(s.spanId) ?? [];
    out.push({ span: s, depth, children: children.length, selfMs: selfTime(s, children) });
    if (collapsed.has(s.spanId)) return;
    children.forEach((c) => walk(c, depth + 1));
  };
  roots.forEach((r) => walk(r, 0));
  return out;
}

/** A span's own time: its duration minus the part covered by its children (overlapping children counted once). */
export function selfTime(span: XpApmSpan, children: XpApmSpan[]): number {
  const start = span.startMs;
  const end = span.startMs + span.durationMs;
  const parts = children
    .map((c) => [Math.max(start, c.startMs), Math.min(end, c.startMs + c.durationMs)] as const)
    .filter(([a, b]) => b > a)
    .sort((x, y) => x[0] - y[0]);
  let covered = 0;
  let curA = -Infinity;
  let curB = -Infinity;
  for (const [a, b] of parts) {
    if (a > curB) {
      if (curB > curA) covered += curB - curA;
      curA = a;
      curB = b;
    } else if (b > curB) {
      curB = b;
    }
  }
  if (curB > curA) covered += curB - curA;
  return Math.max(0, span.durationMs - covered);
}

export interface TimeShare { key: string; service: string; name: string; selfMs: number; pct: number; count: number }

/** Where a trace's time went: own time by service and operation, largest first. */
export function timeShares(spans: XpApmSpan[], durationMs: number): TimeShare[] {
  const rows = waterfall(spans);
  const by = new Map<string, TimeShare>();
  for (const r of rows) {
    const key = `${r.span.service}\u0000${r.span.name}`;
    const t = by.get(key) ?? { key, service: r.span.service, name: r.span.name, selfMs: 0, pct: 0, count: 0 };
    t.selfMs += r.selfMs;
    t.count += 1;
    by.set(key, t);
  }
  const total = durationMs > 0 ? durationMs : 1;
  return [...by.values()].map((t) => ({ ...t, pct: Math.min(100, (t.selfMs * 100) / total) })).sort((a, b) => b.selfMs - a.selfMs);
}

/** Milliseconds as people read them: 0.4 ms, 12 ms, 1.24 s, 2 min 5 s. */
export function formatMs(ms: number | null | undefined): string {
  if (ms == null || !Number.isFinite(ms)) return '—';
  if (ms < 1) return `${ms.toFixed(2)} ms`;
  if (ms < 10) return `${ms.toFixed(1)} ms`;
  if (ms < 1000) return `${Math.round(ms)} ms`;
  if (ms < 60_000) return `${(ms / 1000).toFixed(ms < 10_000 ? 2 : 1)} s`;
  const m = Math.floor(ms / 60_000);
  return `${m} min ${Math.round((ms % 60_000) / 1000)} s`;
}

/** Requests per minute, readable at any rate. */
export function formatPerMin(v: number | null | undefined): string {
  if (v == null || !Number.isFinite(v)) return '—';
  if (v === 0) return '0/min';
  if (v < 0.1) return `${(v * 60).toFixed(1)}/h`;
  if (v < 10) return `${v.toFixed(1)}/min`;
  return `${Math.round(v).toLocaleString()}/min`;
}

/** What a span is, in words, for the waterfall and the span panel. */
export function spanWhat(s: XpApmSpan): string {
  if (s.dbSystem) return `${s.dbSystem}${s.dbName ? ` ${s.dbName}` : ''} query`;
  if (s.messagingSystem) return `${s.messagingSystem} message`;
  if (s.kind === 'SERVER') return s.httpMethod ? 'HTTP request in' : 'Request in';
  if (s.kind === 'CLIENT') return s.httpMethod ? `HTTP call${s.peer ? ` to ${s.peer}` : ''}` : `Call${s.peer ? ` to ${s.peer}` : ''}`;
  if (s.kind === 'PRODUCER') return 'Message sent';
  if (s.kind === 'CONSUMER') return 'Message received';
  return 'Work in the service';
}

/** The health of a service or call from its error rate, for colouring: under 1% OK, under 5% WARN, else CRIT. */
export function errorHealth(errorPct: number, calls: number): 'OK' | 'WARN' | 'CRIT' | 'UNKNOWN' {
  if (!calls) return 'UNKNOWN';
  if (errorPct >= 5) return 'CRIT';
  if (errorPct >= 1) return 'WARN';
  return 'OK';
}

/**
 * The map as shown: without system processes (host daemons and agents an eBPF tracer also traces) unless asked, and
 * without the databases and remote hosts that only they called.
 */
export function visibleMap(o: XpApmOverview, showSystem: boolean): XpApmOverview {
  if (showSystem) return o;
  const hidden = new Set(o.nodes.filter((n) => n.system).map((n) => n.id));
  const edges = o.edges.filter((e) => !hidden.has(e.from) && !hidden.has(e.to));
  const linked = new Set(edges.flatMap((e) => [e.from, e.to]));
  const nodes = o.nodes.filter((n) => !hidden.has(n.id) && (n.kind === 'SERVICE' || linked.has(n.id)));
  return { ...o, services: o.services.filter((s) => !s.system), nodes, edges };
}

/** Counts map service nodes, including callers with no inbound request spans and every hidden system process. */
export function mapServiceCounts(o: XpApmOverview): { nonSystem: number; receivingRequests: number; outgoingOnly: number; system: number } {
  const serviceNodes = o.nodes.filter((n) => n.kind === 'SERVICE');
  const nonSystemNodes = serviceNodes.filter((n) => !n.system);
  const receiving = new Set(o.services.filter((s) => !s.system).map((s) => `svc:${s.accountId}:${s.service}`));
  const receivingRequests = nonSystemNodes.filter((n) => receiving.has(n.id)).length;
  return { nonSystem: nonSystemNodes.length, receivingRequests, outgoingOnly: Math.max(0, nonSystemNodes.length - receivingRequests),
    system: serviceNodes.filter((n) => n.system).length };
}

/** What traced a service, in words. */
export function tracedBy(s: Pick<XpApmService, 'sdk' | 'language'>): string {
  const lang = s.language && s.language !== 'generic' ? s.language : undefined;
  if (s.sdk === 'beyla') return `eBPF (Beyla)${lang ? ` · ${lang}` : ''}`;
  if (s.sdk) return `OpenTelemetry${lang ? ` ${lang}` : ''}`;
  return '—';
}

/** A map line in words: its rate, error share and p95; sampled counts are marked approximate. */
/**
 * An outside API named from DNS answers: the agent saw its callers' hosts look the name up, so calls an eBPF tracer
 * recorded only by IP are drawn under the name, with the addresses (and the name, for calls made by name) as members.
 */
/**
 * The host a card stands for when the page is narrowed to some hosts: a host outside them whose services answered calls
 * out of the view ("host:7:i-0abc") or called into it ("in:7:host:i-0abc"). Undefined for any other card.
 */
export function hostOfNode(n: XpApmMapNode): string | undefined {
  const m = /^(?:host:\d+:|in:\d+:host:)(.+)$/.exec(n.id);
  return m ? m[1] : undefined;
}

/** The hosts in the URL's list: real instance ids only, each once, at most 100 (what the server takes). */
export function parseHosts(v: string | null | undefined): string[] {
  if (!v) return [];
  return [...new Set(v.split(',').map((h) => h.trim()).filter((h) => /^[A-Za-z0-9._-]{1,64}$/.test(h)))].slice(0, 100);
}

/**
 * The Host dimension of the APM page's filter: each host that sent spans in the range, busiest first, by name with its
 * instance id under it, counted by requests; then any host picked that sent none (count 0), so it can still be cleared.
 */
export function apmHostDimension(traced: readonly XpApmTracedHost[], picked: readonly string[], names: Readonly<Record<string, string>>): FilterDimension {
  const seen = new Set<string>();
  const options: FilterOption[] = [];
  const add = (id: string, count: number) => {
    if (seen.has(id)) return;
    seen.add(id);
    const name = names[id];
    options.push(name && name !== id ? { value: id, label: name, detail: id, count } : { value: id, label: id, count });
  };
  traced.forEach((h) => add(h.instanceId, h.calls));
  picked.forEach((id) => add(id, 0));
  return { key: 'host', label: 'Host', options, includeOnly: true };
}

/** What the APM page is narrowed to, in words: "Showing 1 of 2 hosts: app-1." Null when it shows every host. */
export function hostsLine(picked: readonly string[], traced: readonly XpApmTracedHost[], names: Readonly<Record<string, string>>): string | null {
  if (!picked.length) return null;
  const all = new Set([...traced.map((h) => h.instanceId), ...picked]).size;
  const shown = picked.slice(0, 3).map((id) => names[id] ?? id);
  const more = picked.length > shown.length ? ` and ${picked.length - shown.length} more` : '';
  return `Showing ${picked.length} of ${all} host${all === 1 ? '' : 's'} with traces: ${shown.join(', ')}${more}.`;
}

export function namedAddresses(n: XpApmMapNode): string[] {
  return n.id.startsWith('ext:') || n.id.startsWith('queue:') ? (n.members ?? []).map((m) => m.label) : [];
}

export function edgeLabel(e: XpApmMapEdge, minutes: number): string {
  const rate = formatPerMin(e.calls / Math.max(1, minutes));
  const err = e.calls ? (e.errors * 100) / e.calls : 0;
  return `${e.measured ? '' : '≈'}${rate}${err >= 0.1 ? ` · ${err.toFixed(err < 10 ? 1 : 0)}% err` : ''}${e.p95Ms != null ? ` · p95 ${formatMs(e.p95Ms)}` : ''}`;
}

// ---- comparing with the same window earlier (yesterday, last week) ----

/** Both windows need this many requests before a change is judged: a handful of requests proves nothing. */
export const COMPARE_MIN_CALLS = 20;
/** p95 must move this much, relatively and in milliseconds, to count as slower or faster. */
export const COMPARE_MIN_PCT = 25;
export const COMPARE_MIN_MS = 10;
/** The error rate must move this many points, and at least double or halve, to count. */
export const COMPARE_MIN_ERR_POINTS = 2;

/** An endpoint's identity across the two windows. */
export const opKey = (o: XpApmOperation): string => `${o.kind}:${o.name}`;

export type EndpointDelta =
  | { kind: 'skip' }
  | { kind: 'new' }
  | { kind: 'thin'; callsBefore: number }
  | { kind: 'delta'; p95Pct?: number; p95Before?: number; slower: boolean; faster: boolean; errBefore: number; moreErrors: boolean; fewerErrors: boolean };

/**
 * How an endpoint moved against the same window earlier. Folded rows, requests held open by design and endpoints with
 * fewer than {@link COMPARE_MIN_CALLS} requests now are not judged (skip); one with no requests then is new; one with
 * too few then is thin. Otherwise its p95 change and whether that, or its error rate, moved enough to say so.
 */
export function endpointDelta(now: XpApmOperation, before: XpApmOperation | undefined): EndpointDelta {
  if (now.folded || now.held || now.calls < COMPARE_MIN_CALLS) return { kind: 'skip' };
  if (!before || before.calls === 0) return { kind: 'new' };
  if (before.calls < COMPARE_MIN_CALLS) return { kind: 'thin', callsBefore: before.calls };
  let p95Pct: number | undefined;
  let slower = false;
  let faster = false;
  if (now.p95Ms != null && before.p95Ms != null && before.p95Ms > 0) {
    p95Pct = Math.round(((now.p95Ms - before.p95Ms) * 100) / before.p95Ms);
    const ms = Math.abs(now.p95Ms - before.p95Ms);
    slower = p95Pct >= COMPARE_MIN_PCT && ms >= COMPARE_MIN_MS;
    faster = p95Pct <= -COMPARE_MIN_PCT && ms >= COMPARE_MIN_MS;
  }
  const errNow = now.errorPct;
  const errBefore = before.errorPct;
  const moreErrors = errNow - errBefore >= COMPARE_MIN_ERR_POINTS && errNow >= 2 * errBefore;
  const fewerErrors = errBefore - errNow >= COMPARE_MIN_ERR_POINTS && errBefore >= 2 * errNow;
  return { kind: 'delta', p95Pct, p95Before: before.p95Ms, slower, faster, errBefore, moreErrors, fewerErrors };
}

const pctText = (v: number) => `${v < 10 && v > 0 ? v.toFixed(1) : Math.round(v)}%`;

export interface EndpointChange { name: string; what: 'more errors' | 'slower' | 'new' | 'fewer errors' | 'faster'; text: string }

/**
 * The endpoints that changed enough against the same window earlier, the worst first (more errors, slower, new, then
 * the improvements), at most {@code limit}: "GET /api/reports is 40% slower (176 ms → 246 ms)".
 */
export function endpointChanges(now: XpApmOperation[], before: XpApmOperation[], limit = 3): EndpointChange[] {
  const then = new Map(before.filter((o) => !o.folded).map((o) => [opKey(o), o]));
  const out: (EndpointChange & { rank: number; size: number })[] = [];
  for (const o of now) {
    const d = endpointDelta(o, then.get(opKey(o)));
    const b = then.get(opKey(o));
    if (d.kind === 'new') {
      out.push({ name: o.name, what: 'new', text: `${o.name} is new (${formatCount(o.calls)} requests; none then)`, rank: 2, size: o.calls });
    } else if (d.kind === 'delta' && b) {
      if (d.moreErrors) out.push({ name: o.name, what: 'more errors', text: `${o.name} fails more: ${pctText(d.errBefore)} → ${pctText(o.errorPct)} of requests`, rank: 0, size: o.errorPct - d.errBefore });
      if (d.slower) out.push({ name: o.name, what: 'slower', text: `${o.name} is ${d.p95Pct}% slower (p95 ${formatMs(b.p95Ms)} → ${formatMs(o.p95Ms)})`, rank: 1, size: d.p95Pct ?? 0 });
      if (d.fewerErrors) out.push({ name: o.name, what: 'fewer errors', text: `${o.name} fails less: ${pctText(d.errBefore)} → ${pctText(o.errorPct)} of requests`, rank: 3, size: d.errBefore - o.errorPct });
      if (d.faster) out.push({ name: o.name, what: 'faster', text: `${o.name} is ${Math.abs(d.p95Pct ?? 0)}% faster (p95 ${formatMs(b.p95Ms)} → ${formatMs(o.p95Ms)})`, rank: 4, size: Math.abs(d.p95Pct ?? 0) });
    }
  }
  out.sort((a, b) => a.rank - b.rank || b.size - a.size || a.name.localeCompare(b.name));
  return out.slice(0, limit).map(({ name, what, text }) => ({ name, what, text }));
}

/** A whole number with thousands separated ("12,400"). */
function formatCount(n: number): string {
  return Math.round(n).toLocaleString('en-US');
}

/** How a service's p95 or request rate moved against the same window earlier, as "+12%", or undefined when either is missing. */
export function changePct(now: number | null | undefined, before: number | null | undefined): string | undefined {
  if (now == null || before == null || !Number.isFinite(now) || !Number.isFinite(before) || before <= 0) return undefined;
  const p = Math.round(((now - before) * 100) / before);
  return `${p > 0 ? '+' : p < 0 ? '−' : '±'}${Math.abs(p)}%`;
}

/**
 * Link parameters for a window around a moment (a request, a span): the view's range is replaced by
 * [t - before, t + after], so the host's charts or the logs open at that minute rather than at "the last hour".
 */
export function around(t: string | number, beforeMs: number, afterMs: number): { range: null; absFrom: string; absTo: string } {
  const ms = typeof t === 'number' ? t : Date.parse(t);
  return { range: null, absFrom: new Date(ms - beforeMs).toISOString(), absTo: new Date(ms + afterMs).toISOString() };
}

/**
 * The name an outside node stands for in the outside-service alerts: its key, "ext:<account>:<name or address>" (a DNS
 * name, a server of the account, or an address), not its addresses or its label's decorations ("(stopped)", "(or ...)").
 */
export function outsideKey(n: Pick<XpApmMapNode, 'id' | 'label'>): string {
  return n.id.split(':').slice(2).join(':') || n.label;
}

/** A trace waterfall's time axis: from 0 to just past the trace's end, in 3 to 5 even steps of 1, 2, 2.5 or 5 × 10ⁿ. */
export interface WaterfallAxis { maxMs: number; ticks: number[] }

export function waterfallAxis(totalMs: number): WaterfallAxis {
  const total = Number.isFinite(totalMs) && totalMs > 0 ? totalMs : 1;
  const raw = total / 5;
  const p = Math.pow(10, Math.floor(Math.log10(raw)));
  const n = raw / p;
  const step = (n <= 1 ? 1 : n <= 2 ? 2 : n <= 2.5 ? 2.5 : n <= 5 ? 5 : 10) * p;
  // The small allowance keeps 0.04 / 0.01 (4.000000000000001 in floating point) at 4 steps, not 5.
  const count = Math.max(1, Math.ceil(total / step - 1e-9));
  const ticks = Array.from({ length: count + 1 }, (_, i) => Number((i * step).toPrecision(12)));
  return { maxMs: ticks[ticks.length - 1], ticks };
}

/** An axis label: 0, 0.01 ms, 250 ms, 1 s, 1.5 s, 2 min (no trailing zeros, unlike formatMs's 1.00 s). */
export function formatAxisMs(ms: number): string {
  if (ms === 0) return '0';
  if (ms < 1000) return `${Number(ms.toPrecision(3))} ms`;
  if (ms < 60_000) return `${Number((ms / 1000).toPrecision(3))} s`;
  return `${Number((ms / 60_000).toPrecision(3))} min`;
}

/** One span's timing in words, for the line under the waterfall: "postgres · SELECT x · starts at 92 ms · 610 ms, 63% of the trace". */
export function spanReadout(s: Pick<XpApmSpan, 'service' | 'name' | 'startMs' | 'durationMs'>, traceMs: number): string {
  const share = traceMs > 0 ? (s.durationMs * 100) / traceMs : 100;
  const pctText = share >= 99.5 ? 'all' : share < 1 ? 'under 1%' : `${Math.round(share)}%`;
  const start = s.startMs < 0.005 ? '0 ms' : formatMs(s.startMs);
  return `${s.service} · ${s.name} · starts at ${start} · ${formatMs(s.durationMs)}, ${pctText} of the trace`;
}

/** An endpoint needs this many requests in the range to be ranked by its p95: the floor the p95 alert judges with. */
export const SLOWEST_MIN_CALLS = 5;

/**
 * A service's slowest endpoints by p95, slowest first: requests only (jobs and messages stay in the table), with at
 * least SLOWEST_MIN_CALLS requests, and not held open, a call to itself or the folded row of the least busy, whose
 * durations are not response times.
 */
export function slowestEndpoints(ops: readonly XpApmOperation[], limit = 6): XpApmOperation[] {
  return ops
    .filter((o) => o.kind === 'SERVER' && !o.held && !o.fromItself && !o.folded && o.calls >= SLOWEST_MIN_CALLS
      && o.p95Ms != null && Number.isFinite(o.p95Ms))
    .sort((a, b) => (b.p95Ms ?? 0) - (a.p95Ms ?? 0) || b.calls - a.calls || a.name.localeCompare(b.name))
    .slice(0, limit);
}

/** The p95 alert that covers a service: the lowest threshold of the rules that watch it, and that rule. */
export interface P95Alert { valueMs: number; rule: string; window: string }

/**
 * The "Service response time (p95)" alert that covers this service in this account, or null: an enabled APM_LATENCY
 * rule above a threshold, for this service or every service. A rule kept to some hosts counts only when the page is
 * narrowed to hosts that are all among them; a rule kept to a tag is left out (its hosts are not known here). When
 * several cover it, the lowest threshold (the one that fires first).
 */
export function p95AlertFor(rules: readonly XpAlertRule[] | undefined, accountId: number, service: string, hosts: readonly string[]): P95Alert | null {
  let best: P95Alert | null = null;
  for (const r of rules ?? []) {
    const c = r.condition;
    if (!r.enabled || c.type !== 'APM_LATENCY' || (c.op !== '>' && c.op !== '>=') || c.value == null || !Number.isFinite(c.value) || c.value <= 0) continue;
    if (!r.scope.accountIds.includes(accountId) || r.scope.tag) continue;
    const only = r.scope.instanceIds ?? [];
    if (only.length && (!hosts.length || !hosts.every((h) => only.includes(h)))) continue;
    const filters = c.filters ?? [];
    const forService = filters.length === 0 || (filters.length === 1 && filters[0].k === 'service' && filters[0].op === '=' && filters[0].v === service);
    if (!forService) continue;
    if (!best || c.value < best.valueMs) best = { valueMs: c.value, rule: r.name, window: c.window };
  }
  return best;
}
