import React, { Suspense, lazy, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { AlertTriangle, ChevronDown } from 'lucide-react';
import { StatusPill, VisibilityBadge } from '../ui/ui';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulsePath } from '../../../constants/xampulseTabs';
import { formatAgo } from '../../../utils/xampulse/format';
import { TIERS, ancestors, connectionsOf, descendants, groupsOf, layerModel, nothingBelow, tierDef, tierGraph, tierSummary, type ConnRow, type GraphNode, type LayerModel, type LayerNode, type Tier } from '../../../utils/xampulse/layers';
import { InfraStack } from './InfraStack';

const InfraGraph = lazy(() => import('./InfraGraph'));

export type LayersCanvas = 'map' | 'list' | 'stack';
import type { XpInfraResource, XpInfrastructure } from '../../../types/xampulse';

const SHOWN = 12;

const NodeButton: React.FC<{ n: LayerNode; selected: boolean; onClick: () => void }> = ({ n, selected, onClick }) => (
  <button type="button" className={`xp-layer-node xp-layer-node--${(n.visibility ?? 'none').toLowerCase()}${n.problems.length ? ' xp-layer-node--problem' : ''}`}
    aria-pressed={selected} onClick={onClick}>
    <span className="xp-layer-node__top">
      {n.visibility && <span className="xp-dot" aria-hidden="true" />}
      <span className="xp-layer-node__name">{n.name}</span>
      {n.health && <StatusPill health={n.health} />}
      {n.problems.length > 0 && <span className="xp-layer-node__bad"><AlertTriangle size={11} aria-hidden="true" /> {n.problems.length} open</span>}
    </span>
    {n.sub && <span className="xp-layer-node__sub">{n.sub}</span>}
  </button>
);

const ConnList: React.FC<{ rows: ConnRow[]; outgoing: boolean; m: LayerModel; onFocus: (n: LayerNode) => void; onDetails: (key: string) => void }> = ({ rows, outgoing, m, onFocus, onDetails }) => {
  const [all, setAll] = useState(false);
  const shown = all ? rows : rows.slice(0, 8);
  return (
    <ul className="xp-conn-list">
      {shown.map((c) => {
        const target = c.focus ? m.byKey.get(c.focus) : undefined;
        const name = `${c.otherProcess ? `${c.otherProcess} on ` : ''}${c.label}`;
        return (
          <li key={c.id} className={c.active ? 'xp-conn' : 'xp-conn xp-conn--idle'} title={c.evidence}>
            <span className="xp-conn__arrow" aria-hidden="true">{outgoing ? '→' : '←'}</span>
            <span className="xp-conn__body">
              {target ? <button type="button" className="xp-linkbtn" onClick={() => onFocus(target)}>{name}</button>
                : c.details ? <button type="button" className="xp-linkbtn" onClick={() => onDetails(c.details!)}>{name}</button>
                : <span>{name}</span>}
              <span className="xp-mono"> :{c.port}</span>
              <span className="xp-conn__meta">
                {[c.process ? (outgoing ? `from ${c.process}` : `to ${c.process}`) : null, `${c.count} connection${c.count === 1 ? '' : 's'}`,
                  c.active ? 'now' : `idle, last seen ${formatAgo(c.lastSeen)}`].filter(Boolean).join(' · ')}
              </span>
            </span>
          </li>
        );
      })}
      {rows.length > shown.length && <li><button type="button" className="xp-linkbtn" onClick={() => setAll(true)}>{rows.length - shown.length} more</button></li>}
    </ul>
  );
};

/** What the item talks to and what talks to it, from the connections agents saw; never inferred. */
const Connections: React.FC<{ m: LayerModel; x: XpInfrastructure; n: LayerNode; onFocus: (n: LayerNode) => void; onDetails: (key: string) => void }> = ({ m, x, n, onFocus, onDetails }) => {
  const c = connectionsOf(m, x, n);
  if (!x.observation.available) {
    return <section className="xp-stack__sec" aria-label="Talks to"><h4>Talks to</h4><p className="xp-muted">{x.observation.note}</p></section>;
  }
  if (!c) {
    return <section className="xp-stack__sec" aria-label="Talks to"><h4>Talks to</h4><p className="xp-muted">Connections are shown on hosts and their process groups.</p></section>;
  }
  const what = n.tier === 'hosts' ? 'host' : 'process group';
  if (n.tier === 'hosts' && n.visibility !== 'MONITORED' && !c.out.length && !c.in.length) {
    return <section className="xp-stack__sec" aria-label="Talks to"><h4>Talks to</h4><p className="xp-muted">No agent here, and no monitored host was seen talking to it.</p></section>;
  }
  return (
    <>
      <section className="xp-stack__sec" aria-label="Talks to">
        <h4>Talks to</h4>
        {c.out.length ? <ConnList rows={c.out} outgoing m={m} onFocus={onFocus} onDetails={onDetails} />
          : <p className="xp-muted">No outgoing connections seen for this {what} in the last 72 hours.</p>}
      </section>
      <section className="xp-stack__sec" aria-label="Used by">
        <h4>Used by</h4>
        {c.in.length ? <ConnList rows={c.in} outgoing={false} m={m} onFocus={onFocus} onDetails={onDetails} />
          : <p className="xp-muted">Nothing seen connecting to this {what} in the last 72 hours.</p>}
      </section>
    </>
  );
};

/** The selected item: what it runs on (down to its zone), what runs on it, what it talks to, and its open incidents. */
const Stack: React.FC<{ m: LayerModel; x: XpInfrastructure; n: LayerNode; onFocus: (n: LayerNode) => void; onDetails: (key: string) => void }> = ({ m, x, n, onFocus, onDetails }) => {
  const ctx = useViewContext();
  const [all, setAll] = useState<Tier | null>(null);
  const up = ancestors(m, n.key);
  const below = descendants(m, n.key);
  const none = nothingBelow(n, below);
  return (
    <div className="xp-stack">
      <div className="xp-stack__head">
        <span className="xp-stack__kind">{tierDef(n.tier).one}</span>
        <h3 className="xp-stack__name">{n.name}</h3>
        <div className="xp-row" style={{ gap: 6, flexWrap: 'wrap' }}>
          {n.visibility && <VisibilityBadge v={n.visibility} />}
          {n.health && <StatusPill health={n.health} />}
        </div>
        {n.sub && <p className="xp-stack__sub">{n.sub}</p>}
      </div>

      {n.problems.length > 0 && (
        <section className="xp-stack__sec xp-stack__sec--bad" aria-label="Open incidents">
          <h4>Open incidents</h4>
          <ul className="xp-stack__list">
            {n.problems.map((p) => (
              <li key={`${p.incidentId}:${p.resourceKey}`}>
                <Link to={ctx.link(xamPulsePath('alerts', `?view=incidents&incident=${p.incidentId}`))}>{p.title}</Link>
                <span className="xp-muted"> · {p.severity.toLowerCase()} · {p.state.toLowerCase()} · opened {formatAgo(p.openedAt)}</span>
                {n.tier === 'zones' && <span className="xp-muted"> · on {m.byKey.get(p.resourceKey)?.name ?? p.resourceKey}</span>}
              </li>
            ))}
          </ul>
        </section>
      )}

      <section className="xp-stack__sec" aria-label="Runs on">
        <h4>Runs on</h4>
        {up.length ? (
          <ol className="xp-stack__chain">
            {up.map((a) => (
              <li key={a.key}>
                <button type="button" className="xp-linkbtn" onClick={() => onFocus(a)}>{a.name}</button>
                <span className="xp-muted"> {tierDef(a.tier).one.toLowerCase()}{a.problems.length ? ` · ${a.problems.length} open incident${a.problems.length === 1 ? '' : 's'}` : ''}</span>
              </li>
            ))}
          </ol>
        ) : <p className="xp-muted">{n.tier === 'zones' ? 'A zone is the bottom layer.' : 'Not known.'}</p>}
      </section>

      <section className="xp-stack__sec" aria-label="Runs here">
        <h4>{n.tier === 'zones' ? 'In this zone' : 'Runs here'}</h4>
        {none ? <p className="xp-muted">{none}</p> : TIERS.filter((t) => below[t.id].length).map((t) => {
          const list = below[t.id];
          const shown = all === t.id ? list : list.slice(0, SHOWN);
          return (
            <div key={t.id} className="xp-stack__tier">
              <div className="xp-stack__tier-h">{list.length} {list.length === 1 ? t.one.toLowerCase() : t.many}</div>
              <ul className="xp-chip-list" aria-label={`${t.label} on ${n.name}`}>
                {shown.map((c) => (
                  <li key={c.key}>
                    <button type="button" className={`xp-chip xp-chip--${(c.visibility ?? 'unknown').toLowerCase()}`} onClick={() => onFocus(c)} title={c.sub}>
                      {c.visibility && <span className="xp-dot" aria-hidden="true" />}{c.name}{c.problems.length > 0 && <AlertTriangle size={11} aria-label="has open incidents" />}
                    </button>
                  </li>
                ))}
                {list.length > shown.length && (
                  <li><button type="button" className="xp-chip" onClick={() => setAll(t.id)}><ChevronDown size={12} aria-hidden="true" /> {list.length - shown.length} more</button></li>
                )}
              </ul>
            </div>
          );
        })}
      </section>

      {n.tier !== 'zones' && <Connections m={m} x={x} n={n} onFocus={onFocus} onDetails={onDetails} />}

      {n.resource && (
        <div className="xp-row" style={{ gap: 8 }}>
          <button type="button" className="xp-btn xp-btn--sm" onClick={() => onDetails(n.resource!.key)}>Details</button>
        </div>
      )}
    </div>
  );
};

/** Why a tier is empty, said plainly. */
function emptyTier(t: Tier, m: LayerModel): string {
  const monitored = m.tiers.hosts.filter((h) => h.visibility === 'MONITORED').length;
  if (t === 'zones' || t === 'hosts') return 'No EC2 instances match these filters.';
  if (!monitored) return 'No host is monitored, so XamPulse cannot see what runs on any of them.';
  if (t === 'processes') return 'The monitored hosts send no process data. Processes are collected at level T1 (the busiest) and T2.';
  if (t === 'containers') return 'The agents report no Docker containers on the monitored hosts.';
  return 'No software was recognised on the monitored hosts.';
}

/**
 * Layers: what runs on what, one tier at a time (services, processes, containers, hosts, zones), each with how many
 * items have an open incident. Selecting an item shows its stack: what it runs on, what runs on it, and its incidents.
 */
export const InfraLayers: React.FC<{ x: XpInfrastructure; resources: XpInfraResource[]; tier: Tier; focus: string | null; canvas: LayersCanvas;
  onCanvas: (c: LayersCanvas) => void; onTier: (t: Tier) => void; onFocus: (n: LayerNode) => void; onDetails: (key: string) => void }> = ({ x, resources, tier, focus, canvas, onCanvas, onTier, onFocus, onDetails }) => {
  const m = useMemo(() => layerModel(x, resources), [x, resources]);
  const graph = useMemo(() => tierGraph(m, x, tier), [m, x, tier]);
  const [q, setQ] = useState('');
  const [hideIsolated, setHideIsolated] = useState<boolean | null>(null);
  const def = tierDef(tier);
  const focused = focus ? m.byKey.get(focus) : undefined;
  const groups = groupsOf(m, tier, q);
  const view: LayersCanvas = canvas === 'stack' && !focused ? 'map' : canvas;
  const isolatedHidden = hideIsolated ?? m.tiers[tier].length > 30;
  const pickGraph = (g: GraphNode) => {
    const n = g.layerKey ? m.byKey.get(g.layerKey) : undefined;
    if (n) onFocus(n);
    else if (g.resourceKey) onDetails(g.resourceKey);
  };
  return (
    <div className="xp-layers">
      <nav className="xp-layers__rail" aria-label="Layers">
        {TIERS.map((t) => {
          const s = tierSummary(m, t.id);
          return (
            <button key={t.id} type="button" className="xp-layers__tier" aria-pressed={t.id === tier} onClick={() => onTier(t.id)}>
              <span className="xp-layers__tier-name">{t.label}</span>
              <span className="xp-layers__tier-count">{s.total}</span>
              {s.withProblems > 0
                ? <span className="xp-layers__tier-bad">{s.withProblems} of {s.total} with open incidents</span>
                : t.id === 'hosts' && s.total > 0 ? <span className="xp-layers__tier-note">{s.monitored} monitored</span> : null}
            </button>
          );
        })}
      </nav>

      <section className="xp-layers__list" aria-label={def.label}>
        <div className="xp-layers__head">
          <div>
            <h3 className="xp-net-h" style={{ margin: 0 }}>{view === 'stack' && focused ? `Stack of ${focused.name}` : def.label} {view !== 'stack' && <span className="xp-muted">{m.tiers[tier].length}</span>}</h3>
            <p className="xp-hint" style={{ margin: '2px 0 0' }}>{view === 'map'
              ? `${def.means} Lines are connections agents saw: solid now, dashed idle; arrows point from client to server.`
              : view === 'stack' ? 'What it runs on, down to its zone, and everything running on it. Select any item to centre on it.' : def.means}</p>
          </div>
          <div className="xp-seg" role="group" aria-label="Layers view">
            <button type="button" aria-pressed={view === 'stack'} disabled={!focused} title={focused ? undefined : 'Select an item first'} onClick={() => onCanvas('stack')}>Stack</button>
            <button type="button" aria-pressed={view === 'map'} onClick={() => onCanvas('map')}>Map</button>
            <button type="button" aria-pressed={view === 'list'} onClick={() => onCanvas('list')}>List</button>
          </div>
        </div>
        {view === 'stack' && focused && <InfraStack m={m} focus={focused} onFocus={onFocus} />}
        {view === 'map' && (
          <>
            <div className="xp-row" style={{ gap: 12, flexWrap: 'wrap', fontSize: 12.5 }}>
              {!x.observation.available && <span className="xp-muted">{x.observation.note}</span>}
              {x.observation.available && <span className="xp-muted">{graph.edges.length} connection{graph.edges.length === 1 ? '' : 's'} between {def.many} and what they talk to</span>}
              <span className="xp-spacer" />
              <label className="xp-row" style={{ gap: 6 }}><input type="checkbox" checked={isolatedHidden} onChange={(e) => setHideIsolated(e.target.checked)} />Hide {def.many} with no connections</label>
            </div>
            {m.tiers[tier].length ? (
              <Suspense fallback={<div className="xp-graph xp-graph--loading" aria-busy="true">Drawing the map</div>}>
                <InfraGraph graph={graph} focus={focused && focused.tier === tier ? focused.key : null} onSelect={pickGraph} hideIsolated={isolatedHidden} />
              </Suspense>
            ) : <p className="xp-muted" style={{ margin: 0 }}>{emptyTier(tier, m)}</p>}
          </>
        )}
        {view === 'list' && m.tiers[tier].length > 8 && (
          <div>
            <label className="xp-sr" htmlFor="xp-layers-q">Search {def.many}</label>
            <input id="xp-layers-q" className="xp-input" placeholder={`Search ${def.many}`} value={q} onChange={(e) => setQ(e.target.value)} />
          </div>
        )}
        {view === 'list' && !m.tiers[tier].length && <p className="xp-muted" style={{ margin: 0 }}>{emptyTier(tier, m)}</p>}
        {view === 'list' && m.tiers[tier].length > 0 && !groups.length && <p className="xp-muted" style={{ margin: 0 }}>Nothing matches “{q}”.</p>}
        {view === 'list' && groups.map((g) => (
          <div key={g.name} className="xp-layers__group">
            <div className="xp-layers__group-h">{g.name} <span className="xp-muted">{g.nodes.length}</span></div>
            <ul className="xp-layers__nodes">
              {g.nodes.map((n) => <li key={n.key}><NodeButton n={n} selected={n.key === focus} onClick={() => onFocus(n)} /></li>)}
            </ul>
          </div>
        ))}
      </section>

      <aside className="xp-layers__stack" aria-label="Selected item">
        {focused ? <Stack m={m} x={x} n={focused} onFocus={onFocus} onDetails={onDetails} />
          : <p className="xp-muted" style={{ margin: 0 }}>Select an item to see what it runs on, what runs on it, and its open incidents.</p>}
      </aside>
    </div>
  );
};

export default InfraLayers;
