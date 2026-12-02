/**
 * APM helpers: a trace's spans as a tree for the waterfall, the time each span spent itself (not waiting on its
 * children), where a trace's time went, and the wording the APM pages share. Pure functions, unit-tested.
 */
import type { XpApmMapEdge, XpApmMapNode, XpApmOverview, XpApmService, XpApmSpan } from '../../types/xampulse';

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
export function namedAddresses(n: XpApmMapNode): string[] {
  return n.id.startsWith('ext:') || n.id.startsWith('queue:') ? (n.members ?? []).map((m) => m.label) : [];
}

export function edgeLabel(e: XpApmMapEdge, minutes: number): string {
  const rate = formatPerMin(e.calls / Math.max(1, minutes));
  const err = e.calls ? (e.errors * 100) / e.calls : 0;
  return `${e.measured ? '' : '≈'}${rate}${err >= 0.1 ? ` · ${err.toFixed(err < 10 ? 1 : 0)}% err` : ''}${e.p95Ms != null ? ` · p95 ${formatMs(e.p95Ms)}` : ''}`;
}
