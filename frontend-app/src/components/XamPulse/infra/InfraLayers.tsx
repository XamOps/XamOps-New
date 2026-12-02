import React, { Suspense, lazy, useMemo, useState } from 'react';
import { Link } from 'react-router-dom';
import { AlertTriangle, ChevronDown } from 'lucide-react';
import { StatusPill, VisibilityBadge } from '../ui/ui';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulsePath } from '../../../constants/xampulseTabs';
import { formatAgo } from '../../../utils/xampulse/format';
import { TIERS, ancestors, connectionsOf, descendants, filterTrafficRows, findTrafficFocus, groupsOf, layerAccountId, layerModel, nothingBelow, tierDef, tierGraph, tierSummary, type ConnRow, type GraphNode, type LayerModel, type LayerNode, type Tier, type TrafficFilters } from '../../../utils/xampulse/layers';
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
          <li key={c.id} className={`xp-conn xp-conn--${outgoing ? 'egress' : 'ingress'}${c.active ? '' : ' xp-conn--idle'}`} title={c.evidence}>
            <span className="xp-conn__arrow" aria-hidden="true">{outgoing ? '→' : '←'}</span>
            <span className="xp-conn__body">
              {target ? <button type="button" className="xp-linkbtn" onClick={() => onFocus(target)}>{name}</button>
                : c.details ? <button type="button" className="xp-linkbtn" onClick={() => onDetails(c.details!)}>{name}</button>
                : <span>{name}</span>}
              <span className="xp-mono"> TCP :{c.port}</span>
              <span className="xp-conn__meta">
                {[c.process ? (outgoing ? `from ${c.process}` : `to ${c.process}`) : null, c.scope,
                  `${c.count} connection${c.count === 1 ? '' : 's'}`, c.active ? 'active now' : `idle, last seen ${formatAgo(c.lastSeen)}`].filter(Boolean).join(' · ')}
              </span>
            </span>
          </li>
        );
      })}
      {rows.length > shown.length && <li><button type="button" className="xp-linkbtn" onClick={() => setAll(true)}>{rows.length - shown.length} more</button></li>}
    </ul>
  );
};

/** Network traffic crossing the selected boundary, split into egress and ingress and filtered locally. */
const Connections: React.FC<{ m: LayerModel; x: XpInfrastructure; n: LayerNode; initialPeer?: string;
  onFocus: (n: LayerNode) => void; onDetails: (key: string) => void }> = ({ m, x, n, initialPeer, onFocus, onDetails }) => {
  const [direction, setDirection] = useState<'all' | 'egress' | 'ingress'>('all');
  const [filters, setFilters] = useState<TrafficFilters>({ activity: 'all', scope: 'all', port: '', peer: initialPeer ?? '' });
  const c = connectionsOf(m, x, n);
  const out = filterTrafficRows(c.out, filters);
  const incoming = filterTrafficRows(c.in, filters);
  const changed = direction !== 'all' || filters.activity !== 'all' || filters.scope !== 'all' || !!filters.port || !!filters.peer;
  if (!x.observation.available) {
    return <section className="xp-stack__sec" aria-label="Network traffic"><h4>Network traffic</h4><p className="xp-muted">{x.observation.note}</p></section>;
  }
  if (n.tier === 'hosts' && n.visibility !== 'MONITORED' && !c.out.length && !c.in.length) {
    return <section className="xp-stack__sec" aria-label="Network traffic"><h4>Network traffic</h4><p className="xp-muted">No agent here, and no monitored host was seen connecting to it.</p></section>;
  }
  const set = <K extends keyof TrafficFilters>(key: K, value: TrafficFilters[K]) => setFilters((f) => ({ ...f, [key]: value }));
  return (
    <>
      <section className="xp-stack__sec xp-traffic-filter" aria-label="Traffic filters">
        <h4>Traffic relative to {n.name}</h4>
        <div className="xp-traffic-filter__grid">
          <label>Direction<select className="xp-select" value={direction} onChange={(e) => setDirection(e.target.value as typeof direction)}>
            <option value="all">Ingress and egress</option><option value="ingress">Ingress only</option><option value="egress">Egress only</option>
          </select></label>
          <label>State<select className="xp-select" value={filters.activity} onChange={(e) => set('activity', e.target.value as TrafficFilters['activity'])}>
            <option value="all">Active and idle</option><option value="active">Active now</option><option value="idle">Idle</option>
          </select></label>
          <label>Boundary<select className="xp-select" value={filters.scope} onChange={(e) => set('scope', e.target.value as TrafficFilters['scope'])}>
            <option value="all">Internal and external</option><option value="internal">Internal only</option><option value="external">External only</option>
          </select></label>
          <label>Port<input className="xp-input" inputMode="numeric" placeholder="Any" value={filters.port} onChange={(e) => set('port', e.target.value.replace(/[^0-9]/g, ''))} /></label>
          <label className="xp-traffic-filter__peer">Peer<input className="xp-input" placeholder="Name, process or container" value={filters.peer} onChange={(e) => set('peer', e.target.value)} /></label>
          {changed && <button type="button" className="xp-btn xp-btn--sm" onClick={() => { setDirection('all'); setFilters({ activity: 'all', scope: 'all', port: '', peer: '' }); }}>Clear filters</button>}
        </div>
        <p className="xp-muted" style={{ margin: '6px 0 0' }}>Established TCP connections reported by agents. “Active” means seen in the last 15 minutes; idle connections remain for 72 hours.</p>
      </section>
      {direction !== 'ingress' && <section className="xp-stack__sec" aria-label={`Egress from ${n.name}`}>
        <h4>Egress from {n.name} <span className="xp-muted">{out.length}</span></h4>
        {out.length ? <ConnList rows={out} outgoing m={m} onFocus={onFocus} onDetails={onDetails} />
          : <p className="xp-muted">{changed ? 'No egress matches these filters.' : 'No outgoing connections crossed this boundary in the last 72 hours.'}</p>}
      </section>}
      {direction !== 'egress' && <section className="xp-stack__sec" aria-label={`Ingress to ${n.name}`}>
        <h4>Ingress to {n.name} <span className="xp-muted">{incoming.length}</span></h4>
        {incoming.length ? <ConnList rows={incoming} outgoing={false} m={m} onFocus={onFocus} onDetails={onDetails} />
          : <p className="xp-muted">{changed ? 'No ingress matches these filters.' : 'No incoming connections crossed this boundary in the last 72 hours.'}</p>}
      </section>}
    </>
  );
};

/** The selected item: what it runs on (down to its zone), what runs on it, what it talks to, and its open incidents. */
const Stack: React.FC<{ m: LayerModel; x: XpInfrastructure; n: LayerNode; trafficService?: string; trafficPeer?: string;
  onFocus: (n: LayerNode) => void; onDetails: (key: string) => void }> = ({ m, x, n, trafficService, trafficPeer, onFocus, onDetails }) => {
  const ctx = useViewContext();
  const [all, setAll] = useState<Tier | null>(null);
  const up = ancestors(m, n.key);
  const below = descendants(m, n.key);
  const none = nothingBelow(n, below);
  const parent = n.parent ? m.byKey.get(n.parent) : undefined;
  const rawApmService = trafficService ?? (n.tier === 'containers' ? n.name
    : n.tier === 'services' ? (parent?.tier === 'containers' ? parent.name : n.name)
    : n.tier === 'processes' ? (n.process?.container ?? n.name) : undefined);
  const aliases: Record<string, string> = { postgresql: 'postgres' };
  const apmService = rawApmService ? (aliases[rawApmService.toLowerCase()] ?? rawApmService) : undefined;
  const accountId = layerAccountId(m, n);
  const host = n.tier === 'hosts' ? n : up.find((a) => a.tier === 'hosts');
  const apmBase = accountId && apmService ? ctx.link(xamPulsePath('apm'), { accountIds: [accountId] }) : null;
  const apmHref = apmBase ? `${apmBase}${apmBase.includes('?') ? '&' : '?'}service=${encodeURIComponent(apmService!)}&serviceAccount=${accountId}${host?.resource?.resourceId ? `&host=${encodeURIComponent(host.resource.resourceId)}` : ''}` : null;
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

      <Connections key={`${n.key}|${trafficPeer ?? ''}`} m={m} x={x} n={n} initialPeer={trafficPeer} onFocus={onFocus} onDetails={onDetails} />

      {(n.resource || apmHref) && (
        <div className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>
          {n.resource && <button type="button" className="xp-btn xp-btn--sm" onClick={() => onDetails(n.resource!.key)}>Details</button>}
          {apmHref && <Link className="xp-btn xp-btn--sm" to={apmHref}>Open in APM</Link>}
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
  traffic?: string | null; trafficAccount?: number; trafficPeer?: string | null;
  onCanvas: (c: LayersCanvas) => void; onTier: (t: Tier) => void; onFocus: (n: LayerNode) => void; onDetails: (key: string) => void }> = ({ x, resources, tier, focus, canvas, traffic, trafficAccount, trafficPeer, onCanvas, onTier, onFocus, onDetails }) => {
  const m = useMemo(() => layerModel(x, resources), [x, resources]);
  const linkedFocus = !focus && traffic ? findTrafficFocus(m, traffic, trafficAccount) : undefined;
  const focused = focus ? m.byKey.get(focus) : linkedFocus;
  const shownTier = linkedFocus ? linkedFocus.tier : tier;
  const graph = useMemo(() => tierGraph(m, x, shownTier), [m, x, shownTier]);
  const [q, setQ] = useState('');
  const [hideIsolated, setHideIsolated] = useState<boolean | null>(null);
  const def = tierDef(shownTier);
  const groups = groupsOf(m, shownTier, q);
  const view: LayersCanvas = canvas;
  // Stack needs one item; until one is picked it shows the list to pick from.
  const listing = view === 'list' || (view === 'stack' && !focused);
  const isolatedHidden = hideIsolated ?? m.tiers[shownTier].length > 30;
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
            <button key={t.id} type="button" className="xp-layers__tier" aria-pressed={t.id === shownTier} onClick={() => onTier(t.id)}>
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
            <h3 className="xp-net-h" style={{ margin: 0 }}>{view === 'stack' && focused ? `Stack of ${focused.name}` : def.label} {!(view === 'stack' && focused) && <span className="xp-muted">{m.tiers[shownTier].length}</span>}</h3>
            <p className="xp-hint" style={{ margin: '2px 0 0' }}>{view === 'map'
              ? `${def.means} This Traffic view shows established TCP connections agents observed; arrows point from client to server.`
              : view === 'stack' ? (focused ? 'What it runs on, down to its zone, and everything running on it. Select any item to centre on it.' : `Select one of these ${def.many} to draw its stack: what it runs on, down to its zone, and everything running on it.`) : def.means}</p>
          </div>
          <div className="xp-seg" role="group" aria-label="Layers view">
            <button type="button" aria-pressed={view === 'stack'} onClick={() => onCanvas('stack')}>Stack</button>
            <button type="button" aria-pressed={view === 'map'} onClick={() => onCanvas('map')}>Traffic</button>
            <button type="button" aria-pressed={view === 'list'} onClick={() => onCanvas('list')}>List</button>
          </div>
        </div>
        {view === 'stack' && focused && <InfraStack m={m} focus={focused} onFocus={onFocus} />}
        {view === 'map' && (
          <>
            <div className="xp-row" style={{ gap: 12, flexWrap: 'wrap', fontSize: 12.5 }}>
              {!x.observation.available && <span className="xp-muted">{x.observation.note}</span>}
              {x.observation.available && <span className="xp-muted">{graph.edges.length} observed TCP connection path{graph.edges.length === 1 ? '' : 's'}. At the arrow’s start it is egress; at its destination it is ingress.</span>}
              <span className="xp-spacer" />
              <label className="xp-row" style={{ gap: 6 }}><input type="checkbox" checked={isolatedHidden} onChange={(e) => setHideIsolated(e.target.checked)} />Hide {def.many} with no connections</label>
            </div>
            {m.tiers[shownTier].length ? (
              <Suspense fallback={<div className="xp-graph xp-graph--loading" aria-busy="true">Drawing traffic</div>}>
                <InfraGraph graph={graph} focus={focused && focused.tier === shownTier ? focused.key : null} onSelect={pickGraph} hideIsolated={isolatedHidden} tierLabel={def.label} tierOne={def.one} />
              </Suspense>
            ) : <p className="xp-muted" style={{ margin: 0 }}>{emptyTier(shownTier, m)}</p>}
          </>
        )}
        {listing && m.tiers[shownTier].length > 8 && (
          <div>
            <label className="xp-sr" htmlFor="xp-layers-q">Search {def.many}</label>
            <input id="xp-layers-q" className="xp-input" placeholder={`Search ${def.many}`} value={q} onChange={(e) => setQ(e.target.value)} />
          </div>
        )}
        {listing && !m.tiers[shownTier].length && <p className="xp-muted" style={{ margin: 0 }}>{emptyTier(shownTier, m)}</p>}
        {listing && m.tiers[shownTier].length > 0 && !groups.length && <p className="xp-muted" style={{ margin: 0 }}>Nothing matches “{q}”.</p>}
        {listing && groups.map((g) => (
          <div key={g.name} className="xp-layers__group">
            <div className="xp-layers__group-h">{g.name} <span className="xp-muted">{g.nodes.length}</span></div>
            <ul className="xp-layers__nodes">
              {g.nodes.map((n) => <li key={n.key}><NodeButton n={n} selected={n.key === focused?.key} onClick={() => onFocus(n)} /></li>)}
            </ul>
          </div>
        ))}
      </section>

      <aside className="xp-layers__stack" aria-label="Selected item">
        {focused ? <Stack m={m} x={x} n={focused} trafficService={traffic ?? undefined} trafficPeer={trafficPeer ?? undefined} onFocus={onFocus} onDetails={onDetails} />
          : traffic ? <p className="xp-muted" style={{ margin: 0 }}>No service, process or container named “{traffic}” was found in the current infrastructure filters. Select an item to inspect its traffic.</p>
            : <p className="xp-muted" style={{ margin: 0 }}>Select an item to see what it runs on, what runs on it, and its ingress and egress.</p>}
      </aside>
    </div>
  );
};

export default InfraLayers;
