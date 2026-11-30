import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Database, Globe, Maximize2, Minus, Network, Plus, Server, type LucideIcon } from 'lucide-react';
import type { GraphEdge, GraphNode, TierGraph } from '../../../utils/xampulse/layers';

export const TRAFFIC_CARD_W = 230;
export const TRAFFIC_CARD_H = 58;
const GAP_X = 72;
const GAP_Y = 16;
const HEAD = 34;
const PAD = 16;

type FlowRole = 'ingress' | 'selected' | 'internal' | 'external';

export interface TrafficCard {
  id: string; node: GraphNode; role: FlowRole; col: number; x: number; y: number; edges: GraphEdge[];
}
export interface TrafficLine {
  id: string; edge: GraphEdge; source: string; target: string; d: string; width: number; active: boolean;
  mid: { x: number; y: number };
}
export interface TrafficFlowLayout {
  cards: TrafficCard[]; lines: TrafficLine[]; columns: { role: FlowRole; title: string; x: number }[];
  width: number; height: number;
}

const ROLE_ORDER: FlowRole[] = ['ingress', 'selected', 'internal', 'external'];
const externalNode = (n: GraphNode): boolean => n.kind === 'internet' || n.sub.toLowerCase().includes('unknown peer');

/**
 * A columnar traffic layout. With a focus it shows only that item's immediate ingress and egress, duplicating a peer
 * that appears on both sides so direction remains unambiguous. Without a focus, tier items share the centre column.
 */
export function trafficFlowLayout(graph: TierGraph, focus: string | null, hideIsolated: boolean, tierLabel = 'Selected tier', tierOne = 'item'): TrafficFlowLayout {
  const byId = new Map(graph.nodes.map((n) => [n.id, n]));
  const connected = new Set(graph.edges.flatMap((e) => [e.source, e.target]));
  const cards: Omit<TrafficCard, 'col' | 'x' | 'y'>[] = [];
  const refs = new Map<string, string>();
  const lineDefs: { id: string; edge: GraphEdge; source: string; target: string }[] = [];

  if (focus && byId.has(focus)) {
    const selected = byId.get(focus)!;
    const incident = graph.edges.filter((e) => e.source === focus || e.target === focus);
    const selectedId = `selected:${focus}`;
    cards.push({ id: selectedId, node: selected, role: 'selected', edges: incident });
    incident.forEach((edge) => {
      if (edge.target === focus) {
        const node = byId.get(edge.source);
        if (!node) return;
        const id = `ingress:${edge.id}`;
        cards.push({ id, node, role: 'ingress', edges: [edge] });
        lineDefs.push({ id: edge.id, edge, source: id, target: selectedId });
      } else {
        const node = byId.get(edge.target);
        if (!node) return;
        const role: FlowRole = externalNode(node) ? 'external' : 'internal';
        const id = `${role}:${edge.id}`;
        cards.push({ id, node, role, edges: [edge] });
        lineDefs.push({ id: edge.id, edge, source: selectedId, target: id });
      }
    });
  } else {
    graph.nodes.filter((n) => !hideIsolated || connected.has(n.id)).forEach((node) => {
      const incident = graph.edges.filter((e) => e.source === node.id || e.target === node.id);
      let role: FlowRole;
      if (node.kind === 'item') role = 'selected';
      else if (graph.edges.some((e) => e.source === node.id && byId.get(e.target)?.kind === 'item')) role = 'ingress';
      else role = externalNode(node) ? 'external' : 'internal';
      const id = `node:${node.id}`;
      refs.set(node.id, id);
      cards.push({ id, node, role, edges: incident });
    });
    graph.edges.forEach((edge) => {
      const source = refs.get(edge.source);
      const target = refs.get(edge.target);
      if (source && target) lineDefs.push({ id: edge.id, edge, source, target });
    });
  }

  const groups = new Map<FlowRole, typeof cards>();
  ROLE_ORDER.forEach((r) => groups.set(r, []));
  cards.forEach((c) => groups.get(c.role)!.push(c));
  groups.forEach((list) => list.sort((a, b) => Number(b.edges.some((e) => e.active)) - Number(a.edges.some((e) => e.active))
    || b.edges.reduce((s, e) => s + e.count, 0) - a.edges.reduce((s, e) => s + e.count, 0) || a.node.label.localeCompare(b.node.label)));
  const used = ROLE_ORDER.filter((r) => groups.get(r)!.length > 0);
  const titles: Record<FlowRole, string> = {
    ingress: 'Ingress sources', selected: focus ? `Selected ${tierOne.toLowerCase()}` : tierLabel,
    internal: 'Internal egress', external: 'External egress',
  };
  const colIndex = new Map(used.map((r, i) => [r, i]));
  const tallest = Math.max(1, ...used.map((r) => groups.get(r)!.length));
  const colHeight = (n: number) => n * TRAFFIC_CARD_H + Math.max(0, n - 1) * GAP_Y;
  const height = PAD * 2 + HEAD + colHeight(tallest);
  const positioned: TrafficCard[] = [];
  used.forEach((role) => {
    const list = groups.get(role)!;
    const col = colIndex.get(role)!;
    const top = PAD + HEAD + (colHeight(tallest) - colHeight(list.length)) / 2;
    list.forEach((card, i) => positioned.push({ ...card, col, x: PAD + col * (TRAFFIC_CARD_W + GAP_X), y: top + i * (TRAFFIC_CARD_H + GAP_Y) }));
  });
  const at = new Map(positioned.map((c) => [c.id, c]));
  const lines: TrafficLine[] = lineDefs.flatMap((line) => {
    const a = at.get(line.source);
    const b = at.get(line.target);
    if (!a || !b) return [];
    const y1 = a.y + TRAFFIC_CARD_H / 2;
    const y2 = b.y + TRAFFIC_CARD_H / 2;
    let x1: number; let x2: number; let c1x: number; let c2x: number;
    if (b.col > a.col) {
      x1 = a.x + TRAFFIC_CARD_W; x2 = b.x;
      const dx = Math.max(36, (x2 - x1) / 2);
      c1x = x1 + dx; c2x = x2 - dx;
    } else if (b.col === a.col) {
      x1 = a.x + TRAFFIC_CARD_W; x2 = b.x + TRAFFIC_CARD_W;
      const bulge = 42 + Math.min(50, Math.abs(y2 - y1) / 3);
      c1x = x1 + bulge; c2x = x2 + bulge;
    } else {
      x1 = a.x; x2 = b.x + TRAFFIC_CARD_W;
      c1x = x1 - 54; c2x = x2 + 54;
    }
    const d = `M ${x1} ${y1} C ${c1x} ${y1}, ${c2x} ${y2}, ${x2} ${y2}`;
    return [{ id: line.id, edge: line.edge, source: line.source, target: line.target, d,
      width: 1.5 + Math.min(4.5, Math.log10(1 + line.edge.count) * 1.5), active: line.edge.active,
      mid: { x: (x1 + x2) / 2, y: (y1 + y2) / 2 } }];
  });
  const width = PAD * 2 + used.length * TRAFFIC_CARD_W + Math.max(0, used.length - 1) * GAP_X;
  return { cards: positioned, lines, columns: used.map((role, i) => ({ role, title: titles[role], x: PAD + i * (TRAFFIC_CARD_W + GAP_X) })), width, height };
}

const cardIcon = (n: GraphNode): LucideIcon => n.kind === 'internet' ? Globe : n.kind === 'item' ? Server
  : /database|rds|redis|postgres/i.test(`${n.label} ${n.sub}`) ? Database : Network;
const cardTone = (n: GraphNode): string => n.problems > 0 || n.visibility === 'OFFLINE' ? 'crit'
  : n.visibility === 'STALE' ? 'warn' : n.visibility === 'MONITORED' || n.visibility === 'OBSERVED' ? 'ok' : 'unknown';
const edgeText = (e: GraphEdge): string => `TCP ${e.ports.map((p) => `:${p}`).join(', ')} · ${e.count} connection${e.count === 1 ? '' : 's'} · ${e.active ? 'active' : 'idle'}`;

/** APM-style card flow for network traffic, with direction fixed by columns instead of a radial force layout. */
const InfraGraph: React.FC<{ graph: TierGraph; focus: string | null; onSelect: (n: GraphNode) => void; hideIsolated: boolean; tierLabel?: string; tierOne?: string }> = ({ graph, focus, onSelect, hideIsolated, tierLabel, tierOne }) => {
  const layout = useMemo(() => trafficFlowLayout(graph, focus, hideIsolated, tierLabel, tierOne), [graph, focus, hideIsolated, tierLabel, tierOne]);
  const [hover, setHover] = useState<string | null>(null);
  const box = useRef<HTMLDivElement | null>(null);
  const [fit, setFit] = useState(1);
  const [zoom, setZoom] = useState<number | null>(null);
  useEffect(() => {
    const el = box.current;
    if (!el || typeof ResizeObserver === 'undefined') return undefined;
    const ro = new ResizeObserver(() => {
      setFit(Math.min(1.15, Math.max(0.35, (el.clientWidth - 8) / Math.max(1, layout.width))));
    });
    ro.observe(el);
    return () => ro.disconnect();
  }, [layout.width]);
  const scale = zoom ?? fit;
  const near = useMemo(() => {
    if (!hover) return null;
    const lines = new Set(layout.lines.filter((l) => l.source === hover || l.target === hover).map((l) => l.id));
    const cards = new Set([hover]);
    layout.lines.forEach((l) => { if (lines.has(l.id)) { cards.add(l.source); cards.add(l.target); } });
    return { lines, cards };
  }, [hover, layout.lines]);
  const visible = (id: string) => !near || near.cards.has(id);
  return (
    <div className="xp-tmap">
      <div className="xp-tmap__ctl" role="group" aria-label="Zoom">
        <button type="button" className="xp-icon-btn" aria-label="Zoom in" onClick={() => setZoom(Math.min(2, scale * 1.2))}><Plus size={14} /></button>
        <button type="button" className="xp-icon-btn" aria-label="Zoom out" onClick={() => setZoom(Math.max(0.3, scale / 1.2))}><Minus size={14} /></button>
        <button type="button" className="xp-icon-btn" aria-label="Fit" onClick={() => setZoom(null)}><Maximize2 size={14} /></button>
      </div>
      <div ref={box} className="xp-tmap__view">
        <div className="xp-tmap__stage" style={{ width: layout.width * scale, height: layout.height * scale }}>
          <div className="xp-tmap__canvas" style={{ width: layout.width, height: layout.height, transform: `scale(${scale})` }}>
            {layout.columns.map((c) => <div key={c.role} className="xp-tmap__col" style={{ left: c.x, width: TRAFFIC_CARD_W }}>{c.title}</div>)}
            <svg className="xp-tmap__lines" width={layout.width} height={layout.height} aria-hidden="true">
              <defs>
                <marker id="xp-tmap-arrow-active" markerWidth="7" markerHeight="7" refX="6" refY="3.5" orient="auto" markerUnits="strokeWidth"><path d="M0,0 L7,3.5 L0,7 z" /></marker>
                <marker id="xp-tmap-arrow-idle" markerWidth="7" markerHeight="7" refX="6" refY="3.5" orient="auto" markerUnits="strokeWidth"><path d="M0,0 L7,3.5 L0,7 z" /></marker>
              </defs>
              {layout.lines.map((line) => <g key={line.id} className={`${line.active ? 'xp-tmap__line' : 'xp-tmap__line xp-tmap__line--idle'}${near && !near.lines.has(line.id) ? ' xp-tmap__dim' : ''}`}>
                <path className="xp-tmap__base" d={line.d} style={{ strokeWidth: line.width }} markerEnd={`url(#${line.active ? 'xp-tmap-arrow-active' : 'xp-tmap-arrow-idle'})`} />
                {line.active && <path className="xp-tmap__flow" d={line.d} style={{ strokeWidth: Math.max(1.5, line.width * 0.55) }} />}
              </g>)}
            </svg>
            {near && <svg className="xp-tmap__lines xp-tmap__labels" width={layout.width} height={layout.height} aria-hidden="true">
              {layout.lines.filter((line) => near.lines.has(line.id)).map((line) => {
                const text = edgeText(line.edge);
                const width = text.length * 5.8 + 14;
                return <g key={line.id} className="xp-tmap__tag" transform={`translate(${line.mid.x - width / 2}, ${line.mid.y - 13})`}>
                  <rect width={width} height={18} rx={9} /><text x={width / 2} y={9} textAnchor="middle" dy="0.35em">{text}</text>
                </g>;
              })}
            </svg>}
            {layout.cards.map((card) => {
              const Icon = cardIcon(card.node);
              const calls = card.edges.reduce((sum, e) => sum + e.count, 0);
              const ports = [...new Set(card.edges.flatMap((e) => e.ports))].sort((a, b) => a - b);
              const active = card.edges.some((e) => e.active);
              const stats = card.edges.length ? `${calls} conn · TCP ${ports.slice(0, 4).map((p) => `:${p}`).join(', ')}${ports.length > 4 ? ` +${ports.length - 4}` : ''} · ${active ? 'active' : 'idle'}` : card.node.sub || 'No observed connection';
              return <button key={card.id} type="button" className={`xp-tmap__card xp-tmap__card--${cardTone(card.node)}${card.id.startsWith('selected:') ? ' xp-tmap__card--selected' : ''}${visible(card.id) ? '' : ' xp-tmap__dim'}`}
                style={{ left: card.x, top: card.y, width: TRAFFIC_CARD_W, height: TRAFFIC_CARD_H }} title={`${card.node.label}${card.node.sub ? ` · ${card.node.sub}` : ''}`}
                aria-label={`${card.node.label}: ${stats}`} onClick={() => onSelect(card.node)} onMouseEnter={() => setHover(card.id)} onMouseLeave={() => setHover(null)}
                onFocus={() => setHover(card.id)} onBlur={() => setHover(null)}>
                <span className="xp-tmap__icon" aria-hidden="true"><Icon size={16} strokeWidth={1.8} /></span>
                <span className="xp-tmap__text"><span className="xp-tmap__name">{card.node.label}</span><span className="xp-tmap__stats">{stats}</span></span>
              </button>;
            })}
          </div>
        </div>
      </div>
      <div className="xp-tmap__legend" aria-hidden="true"><span><i className="xp-tmap__key xp-tmap__key--active" />active TCP</span><span><i className="xp-tmap__key xp-tmap__key--idle" />idle, last seen within 72 h</span><span>arrows run ingress → selected item → egress</span></div>
      <ul className="xp-sr" aria-label="Observed network connections">{layout.lines.map((line) => <li key={line.id}>{edgeText(line.edge)}</li>)}</ul>
    </div>
  );
};

export default InfraGraph;
