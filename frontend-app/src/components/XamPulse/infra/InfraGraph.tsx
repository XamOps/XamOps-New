import React, { useEffect, useMemo, useRef, useState } from 'react';
import cytoscape from 'cytoscape';
// @ts-ignore — cytoscape-fcose ships no types (repo convention, see pages/CloudMapPage.tsx)
import fcose from 'cytoscape-fcose';
import { Maximize2, Minus, Plus } from 'lucide-react';
import type { GraphNode, TierGraph } from '../../../utils/xampulse/layers';

cytoscape.use(fcose);

/** Theme colours from the XamPulse tokens, so the graph follows light and dark mode. */
export function palette() {
  const css = getComputedStyle(document.documentElement);
  const v = (name: string, fallback: string) => css.getPropertyValue(name).trim() || fallback;
  return {
    text: v('--xp-text', '#1f2937'), muted: v('--xp-muted', '#6b7280'), edge: v('--xp-edge', '#d1d5db'),
    surface: v('--xp-surface', '#ffffff'), surface2: v('--xp-surface2', '#f3f4f6'), accent: v('--xp-accent', '#6366f1'),
    ok: v('--xp-ok', '#16a34a'), warn: v('--xp-warn', '#d97706'), crit: v('--xp-crit', '#dc2626'), nodata: v('--xp-nodata', '#9ca3af'),
  };
}

export function graphStyle(c: ReturnType<typeof palette>): cytoscape.StylesheetJson {
  return [
    { selector: 'node', style: {
      width: 30, height: 30, 'background-color': c.surface, 'border-width': 2, 'border-color': c.nodata,
      label: 'data(label)', 'font-size': 10, color: c.text, 'text-valign': 'bottom', 'text-margin-y': 5,
      'text-max-width': '110px', 'text-wrap': 'ellipsis', 'min-zoomed-font-size': 7,
    } },
    { selector: 'node.vis-monitored', style: { 'border-color': c.ok } },
    { selector: 'node.vis-stale', style: { 'border-color': c.warn } },
    { selector: 'node.vis-offline', style: { 'border-color': c.crit } },
    { selector: 'node.vis-discovered, node.vis-unknown', style: { 'border-style': 'dashed' } },
    { selector: 'node.vis-observed', style: { 'border-style': 'dotted', 'border-color': c.accent } },
    { selector: 'node.problem', style: { 'background-color': c.crit, 'border-color': c.crit, color: c.crit, 'font-weight': 'bold' } },
    { selector: 'node.endpoint', style: { width: 20, height: 20, 'background-color': c.surface2, 'border-color': c.edge, color: c.muted, 'font-size': 9 } },
    { selector: 'node.internet', style: { width: 24, height: 24, shape: 'round-rectangle', 'background-color': c.surface2, 'border-color': c.muted, color: c.muted } },
    { selector: 'node.focus', style: { width: 40, height: 40, 'border-width': 4, 'border-color': c.accent, 'font-size': 12, 'font-weight': 'bold', 'z-index': 10 } },
    { selector: 'edge', style: {
      width: 1.5, 'line-color': c.edge, 'curve-style': 'bezier', 'target-arrow-shape': 'triangle', 'target-arrow-color': c.edge, 'arrow-scale': 0.8,
    } },
    { selector: 'edge.idle', style: { 'line-style': 'dashed', 'line-dash-pattern': [4, 4] } },
    { selector: 'edge.hl', style: { width: 2.5, 'line-color': c.accent, 'target-arrow-color': c.accent, label: 'data(label)', 'font-size': 9, color: c.text,
      'text-background-color': c.surface, 'text-background-opacity': 0.9, 'text-background-padding': '2px', 'z-index': 9 } },
    { selector: '.faded', style: { opacity: 0.15 } },
  ] as unknown as cytoscape.StylesheetJson;
}

export const GRAPH_LAYOUT = { name: 'fcose', quality: 'default', randomize: true, animate: false, nodeRepulsion: 6500, idealEdgeLength: 90,
  packComponents: true, nodeSeparation: 60 } as unknown as cytoscape.LayoutOptions;

/** Cytoscape elements for a tier graph; nodes with no connection are left out when asked (never the selected one). */
export function graphElements(graph: TierGraph, hideIsolated: boolean, focus: string | null): cytoscape.ElementDefinition[] {
  const connected = new Set(graph.edges.flatMap((e) => [e.source, e.target]));
  const nodes = graph.nodes.filter((n) => !hideIsolated || connected.has(n.id) || n.id === focus);
  const ids = new Set(nodes.map((n) => n.id));
  return [
    ...nodes.map((n) => ({ group: 'nodes' as const, data: { id: n.id, label: n.label, node: n },
      classes: [n.kind, n.visibility ? `vis-${n.visibility.toLowerCase()}` : '', n.problems ? 'problem' : ''].filter(Boolean).join(' ') })),
    ...graph.edges.filter((e) => ids.has(e.source) && ids.has(e.target)).map((e) => ({ group: 'edges' as const,
      data: { id: e.id, source: e.source, target: e.target, label: `:${e.ports.join(', :')} · ${e.count}` }, classes: e.active ? '' : 'idle' })),
  ];
}

/**
 * One tier as a graph (Smartscape-style): items of the tier and the other ends of their connections, client to server,
 * solid when active, dashed when idle. Selecting an item highlights it and its direct neighbours and fades the rest,
 * so a large estate is never shown as one tangle. Hover a node for its detail; the side panel says the rest.
 */
const InfraGraph: React.FC<{ graph: TierGraph; focus: string | null; onSelect: (n: GraphNode) => void; hideIsolated: boolean }> = ({ graph, focus, onSelect, hideIsolated }) => {
  const box = useRef<HTMLDivElement | null>(null);
  const cyRef = useRef<cytoscape.Core | null>(null);
  const select = useRef(onSelect);
  select.current = onSelect;
  const [hover, setHover] = useState<{ x: number; y: number; n: GraphNode } | null>(null);

  const elements = useMemo(() => graphElements(graph, hideIsolated, focus), [graph, hideIsolated, focus]);

  useEffect(() => {
    if (!box.current) return undefined;
    const cy = cytoscape({
      container: box.current, elements, style: graphStyle(palette()), minZoom: 0.2, maxZoom: 3, wheelSensitivity: 0.3,
      layout: GRAPH_LAYOUT,
    });
    cy.on('tap', 'node', (ev) => select.current(ev.target.data('node') as GraphNode));
    cy.on('mouseover', 'node', (ev) => {
      const p = ev.target.renderedPosition();
      setHover({ x: p.x, y: p.y, n: ev.target.data('node') as GraphNode });
    });
    cy.on('mouseout', 'node', () => setHover(null));
    cy.on('pan zoom', () => setHover(null));
    cyRef.current = cy;
    return () => { cy.destroy(); cyRef.current = null; };
  }, [elements]);

  useEffect(() => {
    const cy = cyRef.current;
    if (!cy) return;
    cy.elements().removeClass('faded hl focus');
    const n = focus ? cy.getElementById(focus) : null;
    if (n && n.nonempty()) {
      const near = n.closedNeighborhood();
      cy.elements().not(near).addClass('faded');
      near.edges().addClass('hl');
      n.addClass('focus');
      cy.animate({ fit: { eles: near, padding: 60 } }, { duration: 250 });
    } else {
      cy.fit(undefined, 30);
    }
  }, [focus, elements]);

  const zoom = (f: number) => { const cy = cyRef.current; if (cy) cy.zoom({ level: cy.zoom() * f, renderedPosition: { x: cy.width() / 2, y: cy.height() / 2 } }); };
  return (
    <div className="xp-graph">
      <div ref={box} className="xp-graph__canvas" role="img" aria-label="Connections between the items of this tier" />
      <div className="xp-graph__ctl" role="group" aria-label="Zoom">
        <button type="button" className="xp-icon-btn" aria-label="Zoom in" onClick={() => zoom(1.25)}><Plus size={14} /></button>
        <button type="button" className="xp-icon-btn" aria-label="Zoom out" onClick={() => zoom(0.8)}><Minus size={14} /></button>
        <button type="button" className="xp-icon-btn" aria-label="Fit" onClick={() => cyRef.current?.fit(undefined, 30)}><Maximize2 size={14} /></button>
      </div>
      {hover && (
        <div className="xp-graph__tip" style={{ left: hover.x + 14, top: hover.y + 10 }}>
          <strong>{hover.n.label}</strong>
          {hover.n.sub && <span>{hover.n.sub}</span>}
          {hover.n.problems > 0 && <span className="xp-graph__bad">{hover.n.problems} open incident{hover.n.problems === 1 ? '' : 's'}</span>}
        </div>
      )}
    </div>
  );
};

export default InfraGraph;
