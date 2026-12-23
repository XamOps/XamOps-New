import React, { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { CircleHelp, Clock, Cloud, Cog, Database, Globe, Inbox, Layers, Monitor, Network, Pause, Play, Search, Server, Split, type LucideIcon } from 'lucide-react';
import { ARROW, layoutServiceMap, neighbourhood, sampleCurve, type Curve, type Icon, type MapBox, type MapCard, type MapLayout, type MapLine, type MapTip, type Place } from '../../../utils/xampulse/serviceMapLayout';
import { edgeLabel, formatMs, formatPerMin, hostOfNode, namedAddresses } from '../../../utils/xampulse/apm';
import { usePrefersReducedMotion } from '../ui/tokens';
import type { XpApmMapEdge, XpApmMapNode, XpApmOverview } from '../../../types/xampulse';

const ICONS: Record<Icon, LucideIcon> = { service: Server, database: Database, queue: Inbox, aws: Cloud, globe: Globe, system: Cog, folded: Layers,
  balancer: Split, network: Network, host: Monitor, job: Clock, unknown: CircleHelp };
/** What an entry point is, first on its card's second line, when the name alone does not say. */
const ENTRY_TAG: Partial<Record<Place, string>> = { LOAD_BALANCER: 'load balancer', NETWORK: 'your network', SAME_HOST: 'same host' };

export const mapEdgeKey = (e: Pick<XpApmMapEdge, 'from' | 'to'>): string => `${e.from}>${e.to}`;
/** A loopback card is selected by this key, not a node id: it stands for the ports in it. */
export const isLoopbackKey = (id: string | null | undefined): boolean => !!id && id.startsWith('lo:');

type Tone = 'warn' | 'crit' | 'quiet';
/** A piece of a card's second line. give: the order it gives way in when the line is too long for the card (1 first); none never does. */
interface Part { text: string; tone?: Tone; give?: number }
type Lit = { nodes: Set<string>; lines: Set<number> };
type Hover = { t: 'n'; id: string } | { t: 'e'; key: string };

const pct = (v: number) => (v > 0 && v < 0.1 ? '<0.1%' : `${v < 10 ? v.toFixed(1) : Math.round(v)}%`);
const toneOf = (errPct: number): Tone => (errPct >= 5 ? 'crit' : errPct >= 1 ? 'warn' : 'quiet');
const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;
// A failed share under 1% gives way first: the card is not marked for it, and the list and the details still show it.
const failedPart = (errPct: number, any: boolean): Part | null => (any ? { text: `${pct(errPct)} failed`, tone: toneOf(errPct), give: errPct < 1 ? 1 : undefined } : null);
/** Characters of the 11 px monospaced second line that fit in a card this wide (its icon and padding take 60 px). */
const MONO_CH = 6.7;
export const statsRoom = (w: number): number => Math.floor((w - 60) / MONO_CH);
const partsLength = (parts: Part[]) => parts.reduce((n, p) => n + p.text.length, 0) + 3 * Math.max(0, parts.length - 1);
/** The parts that fit in room characters: whole parts give way, in their order, so none is cut off part way. */
export function fitParts(parts: Part[], room: number): Part[] {
  let p = parts;
  while (partsLength(p) > room && p.some((x) => x.give)) {
    const first = Math.min(...p.filter((x) => x.give).map((x) => x.give!));
    const i = p.findIndex((x) => x.give === first);
    p = [...p.slice(0, i), ...p.slice(i + 1)];
  }
  return p;
}
/** Whether a tag fits beside a name on a card this wide (the name 12.5 px semibold, the tag 10.5 px monospaced in a pill). */
const tagFits = (name: string, tag: string, w: number) => name.length * 7 + 6 + tag.length * 6.3 + 12 <= w - 60;
const isPart = (p: Part | null): p is Part => p != null;
const plain = (parts: Part[]) => parts.map((p) => p.text).join(' · ');

/** The card's title: a database by its type (its address goes on the second line), AWS without the count. */
function title(n: XpApmMapNode): string {
  if (n.kind === 'DATABASE') return n.label.split(' on ')[0];
  if (n.kind === 'EXTERNAL' && n.label.includes(' · ')) return n.label.split(' · ')[0]; // an API recognised behind an IP
  return n.label.replace(/ \(\d+ services?\)$/, '');
}

/**
 * The card's second line: a service's own requests (rate, p95, the share that failed), or for anything else the calls made
 * to it. A failure share shows whenever there were failures, coloured from 1%.
 */
function cardParts(c: MapCard, callsOut: Set<string>): Part[] {
  // A host outside the hosts in view: the service it stands for (or how many), then the calls to or from it.
  if (hostOfNode(c.node)) {
    const m = c.node.members ?? [];
    const what = m.length === 1 ? { text: m[0].label, give: 2 } : m.length > 1 ? { text: plural(m.length, 'service', 'services'), give: 2 } : null;
    const entry = c.role === 'entry';
    const rate = entry ? c.outPerMinute : c.inPerMinute;
    const err = (entry ? c.outErrorPct : c.inErrorPct) ?? 0;
    return [what, rate ? { text: formatPerMin(rate) } : null, failedPart(err, err > 0)].filter(isPart);
  }
  if (c.role === 'entry') {
    const folded = c.node.id.startsWith('in-more:');
    const tag = c.place && !folded ? ENTRY_TAG[c.place] : undefined;
    const many = c.node.members && c.node.members.length > 1 && !folded ? { text: plural(c.node.members.length, 'address', 'addresses'), give: 2 } : null;
    return [tag ? { text: tag, give: 3 } : null, many, { text: formatPerMin(c.outPerMinute ?? 0) },
      failedPart(c.outErrorPct ?? 0, (c.outErrorPct ?? 0) > 0)].filter(isPart);
  }
  const s = c.service;
  if (s) {
    if (!s.calls) return [{ text: callsOut.has(c.node.id) ? 'no requests in, calls out only' : 'no requests', tone: 'quiet' }];
    // Too long for the card: a failed share under 1% gives way first, then p95, so a failing service keeps its share.
    return [{ text: formatPerMin(s.perMinute) }, s.p95Ms != null ? { text: `p95 ${formatMs(s.p95Ms)}`, give: 2 } : null, failedPart(s.errorPct, s.errors > 0)].filter(isPart);
  }
  // A named API shows the address it was reached at, or how many.
  const ips = namedAddresses(c.node).filter((a) => /^[\d.]+$|:/.test(a));
  const where = c.node.kind === 'DATABASE' && c.node.label.includes(' on ') ? `on ${c.node.label.split(' on ')[1]}`
    : c.node.kind === 'EXTERNAL' && c.node.label.includes(' · ') ? c.node.label.split(' · ')[1]
    : ips.length === 1 ? ips[0] : ips.length > 1 ? plural(ips.length, 'address', 'addresses') : null;
  const many = !c.node.members?.length || namedAddresses(c.node).length ? null
    : c.icon === 'aws' ? plural(c.node.members.length, 'service', 'services') : plural(c.node.members.length, 'host', 'hosts');
  const parts = [where ? { text: where } : null, many ? { text: many } : null, c.inPerMinute ? { text: formatPerMin(c.inPerMinute) } : null,
    failedPart(c.inErrorPct ?? 0, (c.inErrorPct ?? 0) > 0)].filter(isPart);
  if (parts.length) return parts;
  return [{ text: c.node.system ? 'system process' : callsOut.has(c.node.id) ? 'calls out only' : 'no calls seen', tone: 'quiet' }];
}
/** Where an entry point's requests came from, in words for the list: "from the internet", "from alb-1 (load balancer)". */
function fromWords(c: MapCard | undefined): string {
  if (!c) return 'from a caller';
  switch (c.place) {
    case 'INTERNET': return 'from the internet';
    case 'JOB': return 'from jobs and timers';
    case 'UNRECORDED': return "from callers the tracer didn't record";
    case 'QUEUE': return c.node.label.charAt(0).toLowerCase() + c.node.label.slice(1); // "messages from kafka"
    case 'LOAD_BALANCER': return `from ${c.node.label} (load balancer)`;
    default: return `from ${c.node.label}`;
  }
}
function boxParts(b: MapBox): Part[] {
  return [{ text: formatPerMin(b.perMinute) }, failedPart(b.errorPct, b.errorPct > 0)].filter(isPart);
}
function rowParts(c: MapCard): Part[] {
  return [{ text: formatPerMin(c.inPerMinute ?? 0) }, failedPart(c.inErrorPct ?? 0, (c.inErrorPct ?? 0) > 0)].filter(isPart);
}
const Parts: React.FC<{ parts: Part[] }> = ({ parts }) => (
  <>{parts.map((p, i) => <React.Fragment key={i}>{i > 0 && ' · '}{p.tone ? <span className={`xp-smap__${p.tone}`}>{p.text}</span> : p.text}</React.Fragment>)}</>
);

function edgeSet(layout: MapLayout, key: string): Lit | null {
  const i = layout.lines.findIndex((l) => mapEdgeKey(l.edge) === key);
  if (i < 0) return null;
  const e = layout.lines[i].edge;
  const nodes = new Set([e.from, e.to]);
  layout.boxes.forEach((b) => { if (b.ids.includes(e.from) || b.ids.includes(e.to)) nodes.add(b.key); });
  return { nodes, lines: new Set([i]) };
}
/** What the find box matches: a card by its name or by a host folded into it, the loopback card by its address. */
function findSet(layout: MapLayout, q: string): Lit & { hits: string[] } {
  const s = q.toLowerCase();
  const hits = layout.cards.filter((c) => c.node.label.toLowerCase().includes(s) || (c.node.members ?? []).some((m) => m.label.toLowerCase().includes(s))).map((c) => c.node.id);
  if (['127.0.0.1', 'loopback', 'localhost'].some((w) => w.includes(s))) layout.boxes.forEach((b) => hits.push(b.key));
  const nodes = new Set<string>();
  const lines = new Set<number>();
  hits.forEach((id) => {
    const n = neighbourhood(layout, id);
    n?.nodes.forEach((x) => nodes.add(x));
    n?.lines.forEach((x) => lines.add(x));
  });
  return { nodes, lines, hits };
}

/** A line's label: its rate and, when some failed, the share. Shorter in the narrow gutter of calls between services. */
interface Pill { key: string; x: number; y: number; w: number; rate: string; failed: string; tone: Tone; column: string }
function pillsFor(layout: MapLayout, set: Lit | null): Pill[] {
  const out = layout.lines.flatMap((l, i): Pill[] => {
    if (set ? !set.lines.has(i) : l.errorPct < 1) return [];
    const rate = `${l.edge.measured ? '' : '≈'}${formatPerMin(l.perMinute)}`;
    const failed = l.edge.errors > 0 ? ` · ${pct(l.errorPct)}${l.kind === 'between' ? '' : ' failed'}` : '';
    const w = (rate.length + failed.length) * 6.6 + 16;
    return [{ key: mapEdgeKey(l.edge), x: l.label.anchor === 'end' ? l.label.x - w : l.label.x, y: l.label.y, w, rate, failed, tone: toneOf(l.errorPct),
      column: `${l.label.anchor}${Math.round(l.label.x)}` }];
  });
  // Labels in the same column stack, never overlap.
  const columns = new Map<string, Pill[]>();
  out.forEach((p) => columns.set(p.column, [...(columns.get(p.column) ?? []), p]));
  columns.forEach((g) => {
    g.sort((a, b) => a.y - b.y);
    for (let i = 1; i < g.length; i++) g[i].y = Math.max(g[i].y, g[i - 1].y + 21);
  });
  return out;
}

const arrow = (t: MapTip, w: number) => {
  const h = 3 + w * 0.55;
  return `${t.x - t.dir * ARROW},${t.y - h} ${t.x},${t.y} ${t.x - t.dir * ARROW},${t.y + h}`;
};

// ---- the moving dots ----

/** Dots travel caller to callee at one speed; how often they leave grows with the log of the rate, like line width. */
const SPEED = 120; // px a second
const dps = (perMinute: number) => (perMinute > 0 ? 0.08 + 0.36 * Math.log10(1 + perMinute) : 0);
const jitter = (mean: number) => mean * (0.55 + Math.random() * 0.9);
interface Flow { line: number | null; stub: string | null; pts: Float32Array; n: number; len: number; tip: MapTip; r: number; rate: number; frate: number; next: number; fnext: number; dots: { s: number; bad: boolean }[]; bursts: { t: number }[] }
interface Colours { pass: string; ring: string; fail: string; halo: string }

function buildFlows(layout: MapLayout): Flow[] {
  const make = (path: Curve[], tip: MapTip, width: number, passPm: number, failPm: number, line: number | null, stub: string | null): Flow => {
    const { points, length } = sampleCurve(path);
    const rate = dps(passPm);
    const frate = dps(failPm);
    const dots: Flow['dots'] = [];
    // Start mid-flow, not empty.
    for (let k = Math.round((rate * length) / SPEED); k > 0; k--) dots.push({ s: Math.random() * length, bad: false });
    for (let k = Math.round((frate * length) / SPEED); k > 0; k--) dots.push({ s: Math.random() * length, bad: true });
    return { line, stub, pts: points, n: points.length / 2 - 1, len: length, tip, r: 1.8 + width * 0.4, rate, frate, dots, bursts: [],
      next: rate ? jitter(1 / rate) : Infinity, fnext: frate ? Math.random() * (1.5 / frate) : Infinity };
  };
  // Calls that did not fail are green; calls that failed are red, only on lines where 1% or more failed (below that a red
  // dot would be a rare flicker that says nothing the label does not).
  return [
    ...layout.lines.map((l, i) => {
      const failedPm = l.errorPct >= 1 ? (l.perMinute * l.errorPct) / 100 : 0;
      return make(l.path, l.tip, l.width, l.perMinute * (1 - l.errorPct / 100), failedPm, i, null);
    }),
    ...layout.stubs.map((s) => make(s.path, s.tip, s.width, s.perMinute, 0, null, s.id)),
  ];
}
function at(f: Flow, s: number): [number, number] {
  const u = Math.max(0, Math.min(1, s / f.len)) * f.n;
  const i = Math.min(f.n - 1, Math.floor(u));
  const t = u - i;
  const a = f.pts;
  return [a[2 * i] + (a[2 * i + 2] - a[2 * i]) * t, a[2 * i + 1] + (a[2 * i + 3] - a[2 * i + 1]) * t];
}
function drawFlows(ctx: CanvasRenderingContext2D, flows: Flow[], dt: number, lit: Lit | null, c: Colours, w: number, h: number, dpr: number) {
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, w, h);
  for (const f of flows) {
    if (dt) {
      f.next -= dt;
      while (f.next <= 0) { f.dots.push({ s: 0, bad: false }); f.next += jitter(1 / f.rate); }
      f.fnext -= dt;
      while (f.fnext <= 0) { f.dots.push({ s: 0, bad: true }); f.fnext += jitter(1 / f.frate); }
    }
    const on = !lit || (f.line != null ? lit.lines.has(f.line) : lit.nodes.has(f.stub ?? ''));
    const alpha = on ? 1 : 0.12;
    for (let k = f.dots.length - 1; k >= 0; k--) {
      const d = f.dots[k];
      d.s += SPEED * dt;
      if (d.s >= f.len) {
        if (d.bad) f.bursts.push({ t: 0 });
        f.dots.splice(k, 1);
        continue;
      }
      const [x, y] = at(f, d.s);
      ctx.globalAlpha = alpha;
      ctx.beginPath();
      ctx.arc(x, y, d.bad ? f.r + 1.8 : f.r, 0, Math.PI * 2);
      ctx.lineWidth = 2.5;
      ctx.strokeStyle = c.halo;
      ctx.stroke();
      ctx.fillStyle = d.bad ? c.fail : c.pass;
      ctx.fill();
      if (!d.bad) { ctx.lineWidth = 1; ctx.strokeStyle = c.ring; ctx.stroke(); }
    }
    // A failed call flashes a ring where it lands.
    for (let k = f.bursts.length - 1; k >= 0; k--) {
      const b = f.bursts[k];
      b.t += dt;
      if (b.t > 0.7) { f.bursts.splice(k, 1); continue; }
      const q = b.t / 0.7;
      ctx.globalAlpha = alpha * (1 - q);
      ctx.beginPath();
      ctx.arc(f.tip.x, f.tip.y, 3 + q * 11, 0, Math.PI * 2);
      ctx.lineWidth = 2;
      ctx.strokeStyle = c.fail;
      ctx.stroke();
    }
  }
  ctx.globalAlpha = 1;
}
function readColours(el: Element): Colours {
  const cs = getComputedStyle(el);
  const v = (name: string, fallback: string) => cs.getPropertyValue(name).trim() || fallback;
  return { pass: v('--xp-smap-pass', '#4ade80'), ring: v('--xp-smap-pass-ring', '#16a34a'), fail: v('--xp-smap-fail', '#d11f2f'), halo: v('--xp-surface', '#ffffff') };
}

/**
 * Draws the dots on a canvas over the lines. Paused off screen, in a hidden tab, and when asked; reduced motion starts
 * paused. A paused map keeps its dots where they are, so it still shows which lines are busy and which fail.
 */
function useFlow(canvas: React.RefObject<HTMLCanvasElement | null>, layout: MapLayout, live: boolean, lit: Lit | null) {
  const liveRef = useRef(live);
  const litRef = useRef(lit);
  const redraw = useRef<(() => void) | null>(null);
  liveRef.current = live;
  litRef.current = lit;
  useEffect(() => {
    const cv = canvas.current;
    const ctx = cv?.getContext?.('2d') ?? null;
    if (!cv || !ctx) return undefined;
    const dpr = Math.min(2, window.devicePixelRatio || 1);
    cv.width = Math.round(layout.width * dpr);
    cv.height = Math.round(layout.height * dpr);
    cv.style.width = `${layout.width}px`;
    cv.style.height = `${layout.height}px`;
    const flows = buildFlows(layout);
    let colours = readColours(cv);
    let raf = 0;
    let last = 0;
    let inView = true;
    const frame = (dt: number) => drawFlows(ctx, flows, dt, litRef.current, colours, layout.width, layout.height, dpr);
    const running = () => liveRef.current && inView && !document.hidden;
    const loop = (t: number) => {
      raf = 0;
      if (!running()) return;
      const dt = last ? Math.min(0.05, (t - last) / 1000) : 0;
      last = t;
      frame(dt);
      raf = requestAnimationFrame(loop);
    };
    const kick = () => { if (running() && !raf) { last = 0; raf = requestAnimationFrame(loop); } };
    redraw.current = () => { if (!running()) frame(0); kick(); };
    frame(0);
    kick();
    const io = typeof IntersectionObserver !== 'undefined' ? new IntersectionObserver((es) => { inView = es.some((e) => e.isIntersecting); kick(); }) : null;
    io?.observe(cv);
    document.addEventListener('visibilitychange', kick);
    // The theme switch changes the colours under a running map.
    const root = cv.closest('.xp-root');
    const mo = root && typeof MutationObserver !== 'undefined' ? new MutationObserver(() => { colours = readColours(cv); if (!running()) frame(0); }) : null;
    if (root) mo?.observe(root, { attributes: true, attributeFilter: ['data-theme'] });
    return () => {
      if (raf) cancelAnimationFrame(raf);
      io?.disconnect();
      mo?.disconnect();
      document.removeEventListener('visibilitychange', kick);
      redraw.current = null;
    };
  }, [canvas, layout]);
  useEffect(() => { redraw.current?.(); }, [live, lit]);
}

// ---- the tooltip on a line ----

interface TipAt { line: number; x: number; y: number }
const LineTip: React.FC<{ api: React.MutableRefObject<((t: TipAt | null) => void) | null>; layout: MapLayout; label: Map<string, string>; selectable: boolean }> = ({ api, layout, label, selectable }) => {
  const [t, setT] = useState<TipAt | null>(null);
  useEffect(() => { api.current = setT; return () => { api.current = null; }; }, [api]);
  const l = t ? layout.lines[t.line] : undefined;
  if (!t || !l) return null;
  const flip = t.x + 250 > layout.width;
  const tone = toneOf(l.errorPct);
  return (
    <div className="xp-tip xp-smap__tip" role="presentation" style={{ left: flip ? t.x - 14 : t.x + 14, top: t.y + 16, transform: flip ? 'translateX(-100%)' : undefined }}>
      <div className="xp-smap__tip-title">{label.get(l.edge.from) ?? l.edge.from} → {label.get(l.edge.to) ?? l.edge.to}</div>
      <div className="xp-tip__r"><span>calls</span><span className="xp-tip__v">{l.edge.measured ? '' : '≈'}{formatPerMin(l.perMinute)}</span></div>
      <div className="xp-tip__r"><span>p95</span><span className="xp-tip__v">{formatMs(l.edge.p95Ms)}</span></div>
      <div className="xp-tip__r"><span>failed</span><span className={`xp-tip__v${l.edge.errors ? ` xp-smap__${tone}` : ''}`}>{l.edge.errors ? `${pct(l.errorPct)} (${l.edge.errors.toLocaleString()} of ${l.edge.calls.toLocaleString()})` : 'none'}</span></div>
      {!l.edge.measured && <div className="xp-smap__tip-note">≈ counted from sampled traces and scaled up</div>}
      {selectable && <div className="xp-smap__tip-note">Select for its endpoints and operations</div>}
    </div>
  );
};

// ---- the list, for narrow screens and for reading it line by line ----

const MapList: React.FC<{
  layout: MapLayout; minutes: number; callsOut: Set<string>; query: string; focus: string | null; edgeFocus: string | null;
  onSelect: (n: XpApmMapNode) => void; onSelectEdge?: (e: XpApmMapEdge) => void;
}> = ({ layout, minutes, callsOut, query, focus, edgeFocus, onSelect, onSelectEdge }) => {
  const byId = new Map(layout.cards.map((c) => [c.node.id, c]));
  const q = query.toLowerCase();
  const match = (id: string) => { const n = byId.get(id)?.node; return !q || !!n && (n.label.toLowerCase().includes(q) || (n.members ?? []).some((m) => m.label.toLowerCase().includes(q))); };
  const callers = [...layout.order, ...layout.cards.filter((c) => c.side === 'right' && callsOut.has(c.node.id)).sort((a, b) => a.y - b.y).map((c) => c.node.id)];
  const out = (id: string) => layout.lines.filter((l) => l.edge.from === id);
  const shown = callers.filter((id) => match(id) || out(id).some((l) => match(l.edge.to)));
  const stub = new Map(layout.stubs.map((s) => [s.id, s]));
  return (
    <div className="xp-smap__list">
      <div className="xp-smap__lk" aria-hidden="true"><span>calls to</span><span>calls</span><span>p95</span><span>failed</span></div>
      {!shown.length && <p className="xp-smap__none">Nothing matches “{query}”.</p>}
      {shown.map((id) => {
        const c = byId.get(id)!;
        const parts = cardParts(c, callsOut);
        const rows = out(id).filter((l) => match(id) || match(l.edge.to))
          .sort((a, b) => Number(b.errorPct >= 1) - Number(a.errorPct >= 1) || (a.errorPct >= 1 ? b.errorPct - a.errorPct : 0) || b.perMinute - a.perMinute);
        const ins = layout.lines.filter((l) => l.edge.to === id && byId.get(l.edge.from)?.side !== 'right');
        const u = stub.get(id);
        return (
          <div key={id} className="xp-smap__lg">
            <button type="button" className="xp-smap__lh" aria-pressed={focus === id} aria-label={`${c.node.label}: ${plain(parts)}`} onClick={() => onSelect(c.node)}>
              <b>{c.node.label}</b><span><Parts parts={parts} /></span>
            </button>
            {u && <div className="xp-smap__lu">← {formatPerMin(u.perMinute)} from callers that aren't traced</div>}
            {ins.map((l) => (
              <div key={mapEdgeKey(l.edge)} className="xp-smap__lu">
                ← {l.kind === 'in' ? fromWords(byId.get(l.edge.from)) : `called by ${byId.get(l.edge.from)?.node.label ?? l.edge.from}`}, {l.edge.measured ? '' : '≈'}{formatPerMin(l.perMinute)}
                {l.edge.errors > 0 && <>, <span className={`xp-smap__${toneOf(l.errorPct)}`}>{pct(l.errorPct)} failed</span></>}
              </div>
            ))}
            {rows.length ? rows.map((l) => {
              const to = byId.get(l.edge.to)?.node.label ?? l.edge.to;
              const inner = (
                <>
                  <span>→ {to}</span><span>{l.edge.measured ? '' : '≈'}{formatPerMin(l.perMinute)}</span><span>{formatMs(l.edge.p95Ms)}</span>
                  <span>{l.edge.errors ? <span className={`xp-smap__${toneOf(l.errorPct)}`}>{pct(l.errorPct)}</span> : '—'}</span>
                </>
              );
              return onSelectEdge
                ? <button key={mapEdgeKey(l.edge)} type="button" className="xp-smap__lr" aria-pressed={edgeFocus === mapEdgeKey(l.edge)}
                    aria-label={`${c.node.label} calls ${to}: ${edgeLabel(l.edge, minutes)}`} onClick={() => onSelectEdge(l.edge)}>{inner}</button>
                : <div key={mapEdgeKey(l.edge)} className="xp-smap__lr">{inner}</div>;
            }) : <div className="xp-smap__lu">calls nothing that is traced</div>}
          </div>
        );
      })}
    </div>
  );
};

// ---- the legend ----

const Legend: React.FC<{ layout: MapLayout; system: boolean }> = ({ layout, system }) => {
  const line = (cls: string) => (
    <svg width="34" height="10" className={`xp-smap__key ${cls}`}><path d="M1 5H26" strokeWidth={2.5} /><polygon points="26,1.5 33,5 26,8.5" /></svg>
  );
  return (
    <div className="xp-smap__legend" aria-hidden="true">
      <span>calls a minute {([[1.25, 'under 1'], [1.75, '1+'], [2.5, '10+'], [3.5, '100+'], [4.5, '1,000+']] as const).map(([w, t]) => (
        <React.Fragment key={t}><svg width="20" height="10" className="xp-smap__key"><path d="M1 5H19" strokeWidth={w} /></svg><em>{t}</em></React.Fragment>
      ))}</span>
      <span>{line('')} under 1% failed</span>
      <span>{line('xp-smap__key--warn')} 1–5% failed</span>
      <span>{line('xp-smap__key--crit')} 5% or more failed</span>
      {layout.stubs.length > 0 && <span>{line('xp-smap__key--stub')} requests from callers that aren't traced</span>}
      <span><svg width="16" height="12" className="xp-smap__key"><circle className="halo" cx="8" cy="6" r="4.2" /><circle className="pass" cx="8" cy="6" r="3" /></svg> a call that didn't fail</span>
      <span><svg width="30" height="16" className="xp-smap__key"><circle className="halo" cx="8" cy="8" r="5.8" /><circle className="fail" cx="8" cy="8" r="4.6" /><circle className="ring" cx="22" cy="8" r="6" /></svg> a failed call, ringed where it lands (lines with 1% or more failed)</span>
      {system && <span><i className="xp-smap__key--system" /> system process</span>}
      {layout.lines.some((l) => !l.edge.measured) && <span><em>≈</em> counted from sampled traces</span>}
    </div>
  );
};

/**
 * The service map, left to right in the order a request travels: entry points (what untraced sent the requests), the
 * services, the databases and queues they use, and egress (ports on the same host, the account's network, the internet,
 * AWS), so no line passes behind a card. Each line's width steps with its calls a minute; grey under 1%
 * failed, orange from 1%, red from 5%. Dots run along the lines: green for calls that did not fail, bigger red ones for
 * failed calls. Hover or select a card or a line to light up what it talks to; failing lines are labelled without it.
 * The same map is listed in words for screen readers, and as a list view.
 */
const ServiceFlowMap: React.FC<{
  overview: XpApmOverview; minutes: number; focus: string | null; edgeFocus?: string | null;
  onSelect: (n: XpApmMapNode) => void; onSelectEdge?: (e: XpApmMapEdge) => void;
}> = ({ overview, minutes, focus, edgeFocus = null, onSelect, onSelectEdge }) => {
  const root = useRef<HTMLDivElement | null>(null);
  const stage = useRef<HTMLDivElement | null>(null);
  const canvas = useRef<HTMLCanvasElement | null>(null);
  const tipApi = useRef<((t: TipAt | null) => void) | null>(null);
  const [avail, setAvail] = useState(960);
  useLayoutEffect(() => {
    const el = root.current;
    if (!el) return undefined;
    const measure = () => { const w = el.clientWidth; if (w) setAvail((old) => (Math.abs(old - w) > 2 ? w : old)); };
    measure();
    if (typeof ResizeObserver === 'undefined') return undefined;
    const ro = new ResizeObserver(measure);
    ro.observe(el);
    return () => ro.disconnect();
  }, []);
  const layout = useMemo(() => layoutServiceMap(overview, minutes, avail), [overview, minutes, avail]);
  const label = useMemo(() => new Map(overview.nodes.map((n) => [n.id, n.label])), [overview.nodes]);
  const callsOut = useMemo(() => new Set(overview.edges.map((e) => e.from)), [overview.edges]);
  const reduced = usePrefersReducedMotion();
  const [live, setLive] = useState(!reduced);
  useEffect(() => { if (reduced) setLive(false); }, [reduced]);
  const [view, setView] = useState<'map' | 'list'>(() => (typeof window !== 'undefined' && window.innerWidth < 760 ? 'list' : 'map'));
  const [query, setQuery] = useState('');
  const [hover, setHover] = useState<Hover | null>(null);
  useEffect(() => setHover(null), [overview]);
  const q = query.trim();
  const found = useMemo(() => (q ? findSet(layout, q) : null), [layout, q]);
  const lit = useMemo<Lit | null>(() => {
    if (hover) return hover.t === 'n' ? neighbourhood(layout, hover.id) : edgeSet(layout, hover.key);
    if (found) return found;
    if (focus) return neighbourhood(layout, focus);
    return edgeFocus ? edgeSet(layout, edgeFocus) : null;
  }, [layout, hover, found, focus, edgeFocus]);
  useFlow(canvas, layout, live && view === 'map', lit);

  const dim = (id: string) => (lit && !lit.nodes.has(id) ? ' xp-smap__dim' : '');
  const isFound = (id: string) => (found && !hover && found.hits.includes(id) ? ' xp-smap__card--found' : '');
  const hoverNode = (id: string) => ({ onMouseEnter: () => setHover({ t: 'n', id }), onMouseLeave: () => setHover(null), onFocus: () => setHover({ t: 'n', id }), onBlur: () => setHover(null) });
  const failing = layout.lines.filter((l) => l.errorPct >= 1).sort((a, b) => b.errorPct - a.errorPct || b.perMinute - a.perMinute);
  const worst = failing[0];
  const byHealth = layout.lines.map((_, i) => i).sort((a, b) => rank(layout.lines[a]) - rank(layout.lines[b]));
  const pills = pillsFor(layout, lit);
  const pickFirst = () => {
    const id = found?.hits[0];
    if (!id || id === focus) return;
    const node = overview.nodes.find((n) => n.id === id);
    const box = layout.boxes.find((b) => b.key === id);
    if (node) onSelect(node);
    else if (box) onSelect(loopbackNode(box));
  };

  return (
    <div className="xp-smap" ref={root}>
      <div className="xp-smap__bar">
        <p className="xp-smap__head">
          {worst ? (
            <>
              <span className={`xp-dot xp-smap__${toneOf(worst.errorPct)}`} aria-hidden="true" />
              <b>{failing.length === 1 ? '1 connection has 1% or more of calls failing:' : `${failing.length} connections have 1% or more of calls failing. Worst:`}</b>
              <span onMouseEnter={() => setHover({ t: 'e', key: mapEdgeKey(worst.edge) })} onMouseLeave={() => setHover(null)}>
                {label.get(worst.edge.from) ?? worst.edge.from} → {label.get(worst.edge.to) ?? worst.edge.to},{' '}
                <span className={`xp-smap__${toneOf(worst.errorPct)}`}>{pct(worst.errorPct)} of {worst.edge.measured ? '' : '≈'}{formatPerMin(worst.perMinute)} failed</span>
              </span>
              {onSelectEdge && (
                <button type="button" className="xp-btn xp-btn--sm" onClick={() => { if (edgeFocus !== mapEdgeKey(worst.edge)) onSelectEdge(worst.edge); }}
                  onMouseEnter={() => setHover({ t: 'e', key: mapEdgeKey(worst.edge) })} onMouseLeave={() => setHover(null)}>Show</button>
              )}
            </>
          ) : layout.lines.length ? (
            <><span className="xp-dot xp-smap__ok" aria-hidden="true" /><b>No connection has 1% or more of its calls failing.</b></>
          ) : <span className="xp-smap__quiet">No calls between services, or from them to anything else, in this range.</span>}
        </p>
        <div className="xp-smap__ctl">
          <label className="xp-smap__find">
            <Search size={14} aria-hidden="true" />
            <input className="xp-input" type="search" value={query} placeholder="Find a service or host" aria-label="Find a service or host" autoComplete="off" spellCheck={false}
              onChange={(e) => setQuery(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter') { e.preventDefault(); pickFirst(); }
                if (e.key === 'Escape' && query) { e.stopPropagation(); setQuery(''); }
              }} />
            <span className="xp-smap__find-n" aria-live="polite">{found ? (found.hits.length ? `${found.hits.length} found` : 'none') : ''}</span>
          </label>
          <div className="xp-seg" role="group" aria-label="View">
            <button type="button" aria-pressed={view === 'map'} onClick={() => setView('map')}>Map</button>
            <button type="button" aria-pressed={view === 'list'} onClick={() => { setView('list'); tipApi.current?.(null); }}>List</button>
          </div>
          {view === 'map' && (
            <button type="button" className="xp-btn xp-btn--sm xp-smap__play" onClick={() => setLive((v) => !v)} aria-label={live ? 'Pause the moving dots' : 'Play the moving dots'}
              title="The dots show each line's rate and the share that failed, not individual calls">
              {live ? <Pause size={13} aria-hidden="true" /> : <Play size={13} aria-hidden="true" />}{live ? 'Pause' : 'Play'}
            </button>
          )}
        </div>
      </div>

      {view === 'map' ? (
        <>
          <div className="xp-smap__view">
            <div ref={stage} className="xp-smap__canvas" style={{ width: layout.width, height: layout.height }} role="group"
              aria-label="Service map: entry points, services, databases and queues, and egress">
              {layout.labels.map((g) => (
                <div key={`${g.title}${g.x}`} className={`xp-smap__gl${g.head ? ' xp-smap__gl--head' : ''}`} style={{ left: g.x, top: g.y + 4 }}>{g.title}{g.count && <em>{g.count}</em>}</div>
              ))}
              <svg className="xp-smap__lines" width={layout.width} height={layout.height} aria-hidden="true">
                {layout.stubs.map((s) => (
                  <g key={`u${s.id}`} className={`xp-smap__line xp-smap__line--stub${lit && !lit.nodes.has(s.id) ? ' xp-smap__dim' : ''}`}>
                    <path d={s.d} style={{ strokeWidth: s.width }} /><polygon points={arrow(s.tip, s.width)} />
                    <title>{label.get(s.id) ?? s.id}: {formatPerMin(s.perMinute)} from callers that aren't traced</title>
                  </g>
                ))}
                {byHealth.map((i) => {
                  const l = layout.lines[i];
                  const on = !!lit && lit.lines.has(i);
                  const h = l.health === 'CRIT' ? ' xp-smap__line--crit' : l.health === 'WARN' ? ' xp-smap__line--warn' : on ? ' xp-smap__line--lit' : '';
                  return (
                    <g key={mapEdgeKey(l.edge)} className={`xp-smap__line${h}${lit && !on ? ' xp-smap__dim' : ''}`}>
                      <path d={l.d} style={{ strokeWidth: l.width }} /><polygon points={arrow(l.tip, l.width)} />
                    </g>
                  );
                })}
              </svg>
              <canvas ref={canvas} className="xp-smap__flow" aria-hidden="true" />
              {onSelectEdge && (
                <svg className="xp-smap__hits" width={layout.width} height={layout.height} aria-label="Service connections">
                  {layout.lines.map((l, i) => {
                    const from = label.get(l.edge.from) ?? l.edge.from;
                    const to = label.get(l.edge.to) ?? l.edge.to;
                    const key = mapEdgeKey(l.edge);
                    const move = (e: React.PointerEvent) => {
                      if (e.pointerType !== 'mouse' || !stage.current) return;
                      const r = stage.current.getBoundingClientRect();
                      tipApi.current?.({ line: i, x: e.clientX - r.left, y: e.clientY - r.top });
                    };
                    return <path key={key} d={l.d} className="xp-smap__hit" tabIndex={0} role="button" aria-pressed={key === edgeFocus}
                      aria-label={`${from} calls ${to}: ${edgeLabel(l.edge, minutes)}. Open connected operations.`}
                      onClick={() => onSelectEdge(l.edge)} onKeyDown={(e) => {
                        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onSelectEdge(l.edge); }
                      }}
                      onPointerEnter={(e) => { setHover({ t: 'e', key }); move(e); }} onPointerMove={move}
                      onPointerLeave={() => { setHover(null); tipApi.current?.(null); }}
                      onFocus={() => setHover({ t: 'e', key })} onBlur={() => setHover(null)} />;
                  })}
                </svg>
              )}
              {layout.cards.filter((c) => c.port == null).map((c) => {
                const I = ICONS[c.icon];
                const parts = cardParts(c, callsOut);
                const lang = c.service?.language && c.service.language !== 'generic' ? c.service.language : null;
                const sel = focus === c.node.id;
                const h = c.health === 'CRIT' ? ' xp-smap__card--crit' : c.health === 'WARN' ? ' xp-smap__card--warn' : '';
                return (
                  <button key={c.node.id} type="button"
                    className={`xp-smap__card${h}${c.node.system ? ' xp-smap__card--system' : ''}${sel ? ' xp-smap__card--sel' : ''}${isFound(c.node.id)}${dim(c.node.id)}`}
                    style={{ left: c.x, top: c.y, width: c.w, height: c.h }} onClick={() => onSelect(c.node)} {...hoverNode(c.node.id)}
                    aria-pressed={sel} aria-label={`${c.node.label}: ${plain(parts)}`} title={c.node.label}>
                    <span className="xp-smap__icon" aria-hidden="true"><I size={15} strokeWidth={1.7} /></span>
                    <span className="xp-smap__text">
                      <span className="xp-smap__name"><span className="xp-smap__nm">{title(c.node)}</span>
                        {lang && tagFits(title(c.node), lang, c.w) && <span className="xp-smap__tag">{lang}</span>}
                      </span>
                      <span className="xp-smap__stats"><Parts parts={fitParts(parts, statsRoom(c.w))} /></span>
                    </span>
                  </button>
                );
              })}
              {layout.boxes.map((b) => {
                const rows = b.ids.map((id) => layout.cards.find((c) => c.node.id === id)!).filter(Boolean);
                const parts = boxParts(b);
                const sel = focus === b.key;
                return (
                  <div key={b.key} className={`xp-smap__box${dim(b.key)}`} style={{ left: b.x, top: b.y, width: b.w, height: b.h }}>
                    <button type="button" className={`xp-smap__bhead${sel ? ' xp-smap__bhead--sel' : ''}${isFound(b.key)}`} aria-pressed={sel}
                      aria-label={`Loopback, ${plural(rows.length, 'port', 'ports')} on the caller's own host: ${plain(parts)}`} onClick={() => onSelect(loopbackNode(b))} {...hoverNode(b.key)}>
                      <span className="xp-smap__icon" aria-hidden="true"><Monitor size={15} strokeWidth={1.7} /></span>
                      <span className="xp-smap__text">
                        <span className="xp-smap__name"><span className="xp-smap__nm">127.0.0.1</span><span className="xp-smap__tag">same host</span></span>
                        <span className="xp-smap__stats"><Parts parts={parts} /></span>
                      </span>
                    </button>
                    {rows.map((c) => {
                      const rp = rowParts(c);
                      const rs = focus === c.node.id;
                      const h = c.health === 'CRIT' ? ' xp-smap__row--crit' : c.health === 'WARN' ? ' xp-smap__row--warn' : '';
                      return (
                        <button key={c.node.id} type="button" className={`xp-smap__row${h}${rs ? ' xp-smap__row--sel' : ''}${isFound(c.node.id)}${lit && !lit.nodes.has(c.node.id) ? ' xp-smap__dim' : ''}`}
                          aria-pressed={rs} aria-label={`${c.node.label}: ${plain(rp)}`} title={c.node.label} onClick={() => onSelect(c.node)} {...hoverNode(c.node.id)}>
                          <b>{/^\d+$/.test(c.port ?? '') ? `:${c.port}` : c.port}</b><span><Parts parts={rp} /></span>
                        </button>
                      );
                    })}
                  </div>
                );
              })}
              <svg className="xp-smap__pills" width={layout.width} height={layout.height} aria-hidden="true">
                {pills.map((p) => (
                  <g key={p.key} className="xp-smap__pill">
                    <rect x={p.x} y={p.y - 9} width={p.w} height={18} rx={9} />
                    <text x={p.x + 8} y={p.y + 4}>{p.rate}{p.failed && <tspan className={`xp-smap__${p.tone}`}>{p.failed}</tspan>}</text>
                  </g>
                ))}
              </svg>
              <LineTip api={tipApi} layout={layout} label={label} selectable={!!onSelectEdge} />
            </div>
          </div>
          <Legend layout={layout} system={overview.nodes.some((n) => n.system)} />
        </>
      ) : (
        <MapList layout={layout} minutes={minutes} callsOut={callsOut} query={q} focus={focus} edgeFocus={edgeFocus} onSelect={onSelect} onSelectEdge={onSelectEdge} />
      )}
      <ul className="xp-sr" aria-label="Calls seen between services">
        {overview.edges.map((e) => <li key={mapEdgeKey(e)}>{label.get(e.from) ?? e.from} → {label.get(e.to) ?? e.to}: {edgeLabel(e, minutes)}</li>)}
      </ul>
    </div>
  );
};

const rank = (l: MapLine) => (l.health === 'CRIT' ? 2 : l.health === 'WARN' ? 1 : 0);
/** The loopback card, as a node to select: it has no node of its own on the map. */
const loopbackNode = (b: MapBox): XpApmMapNode => ({ id: b.key, label: 'Loopback (127.0.0.1)', kind: 'EXTERNAL', accountId: b.accountId });

export default ServiceFlowMap;
