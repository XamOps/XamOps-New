import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Cloud, Cog, Database, Globe, Inbox, Maximize2, Minus, Plus, Server, type LucideIcon } from 'lucide-react';
import { CARD_H, CARD_W, layoutServiceMap, neighbourhood, type Icon, type MapCard } from '../../../utils/xampulse/serviceMapLayout';
import { edgeLabel, formatMs, formatPerMin, namedAddresses } from '../../../utils/xampulse/apm';
import type { MapLine } from '../../../utils/xampulse/serviceMapLayout';
import type { XpApmMapEdge, XpApmMapNode, XpApmOverview } from '../../../types/xampulse';

const ICONS: Record<Icon, LucideIcon> = { service: Server, database: Database, queue: Inbox, aws: Cloud, globe: Globe, system: Cog };

const pct = (v: number) => `${v < 10 ? v.toFixed(1) : Math.round(v)}%`;
const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;
export const mapEdgeKey = (e: Pick<XpApmMapEdge, 'from' | 'to'>): string => `${e.from}>${e.to}`;

/** A lit line's label: its rate, and its error share when there is one (the panel under the map has the rest). */
function shortLabel(l: MapLine, minutes: number): string {
  const err = l.edge.calls ? (l.edge.errors * 100) / l.edge.calls : 0;
  return `${l.edge.measured ? '' : '≈'}${formatPerMin(l.edge.calls / Math.max(1, minutes))}${err >= 0.1 ? ` · ${pct(err)} err` : ''}`;
}

/**
 * Where a lit line's label goes: at the end away from the lit card, beside the other card, so the labels of a card's
 * lines each sit on their own row instead of piling up where the lines leave it.
 */
function labelSpot(l: MapLine, lit: string | null): { x: number; y: number; anchor: 'start' | 'end' } {
  if (l.edge.from === lit) { // outgoing: beside the callee
    return l.dir === 'forward' ? { x: l.end.x - 8, y: l.end.y, anchor: 'end' } : { x: l.end.x + 8, y: l.end.y, anchor: 'start' };
  }
  // incoming: beside the caller
  return l.dir === 'back' ? { x: l.start.x - 8, y: l.start.y, anchor: 'end' } : { x: l.start.x + 8, y: l.start.y, anchor: 'start' };
}

/** The card's title: a database by its type (its address goes on the second line), AWS without the count. */
function title(c: MapCard): string {
  if (c.node.kind === 'DATABASE') return c.node.label.split(' on ')[0];
  if (c.node.kind === 'EXTERNAL' && c.node.label.includes(' · ')) return c.node.label.split(' · ')[0]; // an API recognised behind an IP
  return c.node.label.replace(/ \(\d+ services?\)$/, '');
}

/** The card's second line: its own numbers if it sends traces, else the calls made to it. Errors only when there are some. */
function stats(c: MapCard): string {
  if (c.service) {
    return [formatPerMin(c.service.perMinute), c.service.errors ? `${pct(c.service.errorPct)} err` : null,
      c.service.p95Ms != null ? `p95 ${formatMs(c.service.p95Ms)}` : null].filter(Boolean).join(' · ');
  }
  // A named API shows the address it was reached at, or how many.
  const ips = namedAddresses(c.node).filter((a) => /^[\d.]+$|:/.test(a));
  const where = c.node.kind === 'DATABASE' && c.node.label.includes(' on ') ? `on ${c.node.label.split(' on ')[1]}`
    : c.node.kind === 'EXTERNAL' && c.node.label.includes(' · ') ? c.node.label.split(' · ')[1]
    : ips.length === 1 ? ips[0] : ips.length > 1 ? plural(ips.length, 'address', 'addresses') : null;
  const many = !c.node.members?.length || namedAddresses(c.node).length ? null
    : c.icon === 'aws' ? plural(c.node.members.length, 'service', 'services') : plural(c.node.members.length, 'host', 'hosts');
  const rate = c.inPerMinute ? formatPerMin(c.inPerMinute) : null;
  const failed = c.inErrorPct ? `${pct(c.inErrorPct)} failed` : null;
  const parts = [where, many, rate, failed].filter(Boolean);
  return parts.length ? parts.join(' · ') : c.node.system ? 'System process' : 'Calls out only';
}

/**
 * The service map: what calls what, left to right (entry points, services, databases and queues, outside services),
 * as cards with their own numbers and curved lines whose thickness and moving dots follow the traffic; red lines carry
 * errors. Hover or select a card to light up what it talks to. The same map is listed in words for screen readers.
 */
const ServiceFlowMap: React.FC<{
  overview: XpApmOverview; minutes: number; focus: string | null; edgeFocus?: string | null;
  onSelect: (n: XpApmMapNode) => void; onSelectEdge?: (e: XpApmMapEdge) => void;
}> = ({ overview, minutes, focus, edgeFocus = null, onSelect, onSelectEdge }) => {
  const layout = useMemo(() => layoutServiceMap(overview, minutes), [overview, minutes]);
  const [hover, setHover] = useState<string | null>(null);
  const near = useMemo(() => {
    const byNode = neighbourhood(layout, hover ?? focus);
    if (byNode || !edgeFocus) return byNode;
    const line = layout.lines.findIndex((l) => mapEdgeKey(l.edge) === edgeFocus);
    if (line < 0) return null;
    const edge = layout.lines[line].edge;
    return { nodes: new Set([edge.from, edge.to]), lines: new Set([line]) };
  }, [layout, hover, focus, edgeFocus]);
  const box = useRef<HTMLDivElement | null>(null);
  const [fit, setFit] = useState(1);
  const [zoom, setZoom] = useState<number | null>(null); // null: fit the width
  useEffect(() => {
    const el = box.current;
    if (!el || typeof ResizeObserver === 'undefined') return undefined;
    const ro = new ResizeObserver(() => setFit(Math.min(1.15, Math.max(0.35, (el.clientWidth - 8) / layout.width))));
    ro.observe(el);
    return () => ro.disconnect();
  }, [layout.width]);
  const scale = zoom ?? fit;
  const label = useMemo(() => new Map(overview.nodes.map((n) => [n.id, n.label])), [overview.nodes]);
  const lit = (id: string) => !near || near.nodes.has(id);

  return (
    <div className="xp-smap">
      <div className="xp-smap__ctl" role="group" aria-label="Zoom">
        <button type="button" className="xp-icon-btn" aria-label="Zoom in" onClick={() => setZoom(Math.min(2, scale * 1.2))}><Plus size={14} /></button>
        <button type="button" className="xp-icon-btn" aria-label="Zoom out" onClick={() => setZoom(Math.max(0.3, scale / 1.2))}><Minus size={14} /></button>
        <button type="button" className="xp-icon-btn" aria-label="Fit" onClick={() => setZoom(null)}><Maximize2 size={14} /></button>
      </div>
      <div ref={box} className="xp-smap__view">
        <div className="xp-smap__stage" style={{ width: layout.width * scale, height: layout.height * scale }}>
          <div className="xp-smap__canvas" style={{ width: layout.width, height: layout.height, transform: `scale(${scale})` }}>
            {layout.columns.map((c) => <div key={c.title + c.x} className="xp-smap__col" style={{ left: c.x, width: CARD_W }}>{c.title}</div>)}
            <svg className="xp-smap__lines" width={layout.width} height={layout.height} aria-hidden="true">
              {layout.lines.map((l, i) => {
                const on = !near || near.lines.has(i);
                const selected = mapEdgeKey(l.edge) === edgeFocus;
                return (
                  <g key={mapEdgeKey(l.edge)} className={`xp-smap__line${l.err ? ' xp-smap__line--err' : ''}${selected ? ' xp-smap__line--sel' : ''}${on ? '' : ' xp-smap__dim'}`}>
                    <path className="xp-smap__base" d={l.d} style={{ strokeWidth: l.width }} />
                    <path className="xp-smap__flow" d={l.d} style={{ strokeWidth: Math.max(1.5, l.width * 0.55), animationDuration: `${l.flowSec}s` }} />
                  </g>
                );
              })}
            </svg>
            {onSelectEdge && (
              <svg className="xp-smap__lines xp-smap__hits" width={layout.width} height={layout.height} aria-label="Service connections">
                {layout.lines.map((l) => {
                  const from = label.get(l.edge.from) ?? l.edge.from;
                  const to = label.get(l.edge.to) ?? l.edge.to;
                  const selected = mapEdgeKey(l.edge) === edgeFocus;
                  return <path key={mapEdgeKey(l.edge)} d={l.d} className="xp-smap__hit" tabIndex={0} role="button" aria-pressed={selected}
                    aria-label={`${from} calls ${to}: ${edgeLabel(l.edge, minutes)}. Open connected operations.`}
                    onClick={() => onSelectEdge(l.edge)} onKeyDown={(e) => {
                      if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onSelectEdge(l.edge); }
                    }}><title>{from} → {to}: select to see connected operations</title></path>;
                })}
              </svg>
            )}
            {near && (
              // Above the cards, so a label is never hidden behind one; halfway along its line.
              <svg className="xp-smap__lines xp-smap__labels" width={layout.width} height={layout.height} aria-hidden="true">
                {layout.lines.map((l, i) => {
                  if (!near.lines.has(i)) return null;
                  const text = shortLabel(l, minutes);
                  const w = text.length * 6.1 + 14;
                  const at = labelSpot(l, hover ?? focus);
                  const x0 = at.anchor === 'end' ? -w : 0;
                  return (
                    <g key={`${l.edge.from}>${l.edge.to}`} className={`xp-smap__tag${l.err ? ' xp-smap__tag--err' : ''}`} transform={`translate(${at.x}, ${at.y - 15})`}>
                      <title>{edgeLabel(l.edge, minutes)}</title>
                      <rect x={x0} y={-9} width={w} height={18} rx={9} />
                      <text x={x0 + w / 2} textAnchor="middle" dy="0.35em">{text}</text>
                    </g>
                  );
                })}
              </svg>
            )}
            {layout.cards.map((c) => {
              const I = ICONS[c.icon];
              const sel = focus === c.node.id;
              return (
                <button key={c.node.id} type="button"
                  className={`xp-smap__card xp-smap__card--${c.health.toLowerCase()}${c.node.system ? ' xp-smap__card--system' : ''}${sel ? ' xp-smap__card--sel' : ''}${lit(c.node.id) ? '' : ' xp-smap__dim'}`}
                  style={{ left: c.x, top: c.y, width: CARD_W, height: CARD_H }}
                  onClick={() => onSelect(c.node)} onMouseEnter={() => setHover(c.node.id)} onMouseLeave={() => setHover(null)}
                  onFocus={() => setHover(c.node.id)} onBlur={() => setHover(null)} aria-pressed={sel}
                  aria-label={`${c.node.label}: ${stats(c)}`} title={c.node.label}>
                  <span className={`xp-smap__icon xp-smap__icon--${c.icon}`} aria-hidden="true"><I size={16} strokeWidth={1.8} /></span>
                  <span className="xp-smap__text">
                    <span className="xp-smap__name">{title(c)}
                      {c.service?.language && c.service.language !== 'generic' && <span className="xp-smap__lang">{c.service.language}</span>}
                    </span>
                    <span className="xp-smap__stats">{stats(c)}</span>
                  </span>
                </button>
              );
            })}
          </div>
        </div>
      </div>
      <div className="xp-smap__legend" aria-hidden="true">
        <span><i className="xp-smap__key xp-smap__key--flow" /> traffic: thicker and faster is busier</span>
        <span><i className="xp-smap__key xp-smap__key--err" /> 1% or more of calls failed</span>
        <span><i className="xp-smap__dot xp-smap__dot--ok" />healthy <i className="xp-smap__dot xp-smap__dot--warn" />1–5% errors <i className="xp-smap__dot xp-smap__dot--crit" />5%+ errors</span>
        {overview.nodes.some((n) => n.system) && <span><i className="xp-smap__key xp-smap__key--system" /> system process</span>}
      </div>
      <ul className="xp-sr" aria-label="Calls seen between services">
        {overview.edges.map((e) => <li key={`${e.from}>${e.to}`}>{label.get(e.from) ?? e.from} → {label.get(e.to) ?? e.to}: {edgeLabel(e, minutes)}</li>)}
      </ul>
    </div>
  );
};

export default ServiceFlowMap;
