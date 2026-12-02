import React, { useMemo, useState } from 'react';
import { ArrowLeft, ChevronDown, ChevronRight, Network, Radar } from 'lucide-react';
import { StatusPill, VisibilityBadge } from '../ui/ui';
import { AGENT_LABEL, TYPE_LABEL, enableable, formatPct1, networkModel, networkSummaries, type HostCard, type NetworkSummary } from '../../../utils/xampulse/infra';
import { formatPct } from '../../../utils/xampulse/format';
import type { XpInfraResource, XpInfrastructure } from '../../../types/xampulse';

/** One network card: how much is in it and how much of it XamPulse monitors. */
const NetworkCard: React.FC<{ n: NetworkSummary; accountName: (id: number) => string; multiAccount: boolean; onOpen: () => void }> = ({ n, accountName, multiAccount, onOpen }) => {
  const parts = [
    n.databases ? `${n.databases} database${n.databases === 1 ? '' : 's'}` : '',
    n.loadBalancers ? `${n.loadBalancers} load balancer${n.loadBalancers === 1 ? '' : 's'}` : '',
    n.containers ? `${n.containers} container${n.containers === 1 ? '' : 's'}` : '',
    n.serverless ? `${n.serverless} serverless` : '',
    n.plumbing ? `${n.plumbing} subnets, gateways and target groups` : '',
  ].filter(Boolean);
  const pct = n.coveragePct ?? 0;
  return (
    <li className="xp-net-card">
      <button type="button" className="xp-net-card__btn" onClick={onOpen} aria-label={`Open ${n.label}`}>
        <span className="xp-net-card__head">
          <Network size={14} aria-hidden="true" />
          <strong>{n.label}</strong>
          <span className="xp-spacer" />
          <span className="xp-muted">{n.region}{multiAccount ? ` · ${accountName(n.accountId)}` : ''}</span>
        </span>
        {n.vpc && n.vpc.name !== n.vpc.resourceId && <span className="xp-net-card__id xp-mono">{n.vpc.resourceId}</span>}
        {n.ec2 > 0 ? (
          <>
            <span className="xp-net-card__big"><b>{n.monitored}</b> of {n.ec2} instance{n.ec2 === 1 ? '' : 's'} monitored</span>
            <span className="xp-net-bar" role="img" aria-label={`${formatPct1(n.coveragePct)} of instances monitored`}>
              <span className="xp-net-bar__ok" style={{ width: `${pct}%` }} />
              <span className="xp-net-bar__stale" style={{ width: `${(100 * n.stale) / n.ec2}%` }} />
            </span>
            <span className="xp-net-card__states">
              {n.discovered > 0 && <span>{n.discovered} not monitored</span>}
              {n.stale > 0 && <span className="xp-warn-text">{n.stale} stale</span>}
              {n.offline > 0 && <span>{n.offline} stopped</span>}
            </span>
          </>
        ) : <span className="xp-net-card__big xp-muted">No EC2 instances</span>}
        {parts.length > 0 && <span className="xp-net-card__more">{parts.join(' · ')}</span>}
      </button>
    </li>
  );
};

/** A small pill for a container or a piece of software; opens its details. */
const Chip: React.FC<{ r: XpInfraResource; suffix?: string; onSelect: (key: string) => void }> = ({ r, suffix, onSelect }) => (
  <li>
    <button type="button" className={`xp-chip xp-chip--${r.visibility.toLowerCase()}`} onClick={() => onSelect(r.key)} title={r.why}>
      <span className={`xp-dot xp-vis-dot--${r.visibility.toLowerCase()}`} aria-hidden="true" />
      {r.name}{suffix && <span className="xp-chip__sw">{suffix}</span>}
    </button>
  </li>
);

/** One instance and what its agent sees running on it. Nothing is drawn that the agent or AWS did not report. */
const HostCardView: React.FC<{ c: HostCard; showVolumes: boolean; onSelect: (key: string) => void; onEnable: (ids: string[]) => void }> = ({ c, showVolumes, onSelect, onEnable }) => {
  const h = c.host;
  const monitored = h.visibility === 'MONITORED';
  return (
    <li className={`xp-host-card xp-host-card--${h.visibility.toLowerCase()}`}>
      <div className="xp-host-card__head">
        <button type="button" className="xp-host-card__name" onClick={() => onSelect(h.key)}>{h.name}</button>
        <VisibilityBadge v={h.visibility} />
      </div>
      <div className="xp-host-card__meta">
        {[h.instanceType, h.name !== h.resourceId ? h.resourceId : null, h.agentStatus ? `Agent: ${AGENT_LABEL[h.agentStatus] ?? h.agentStatus}` : null].filter(Boolean).join(' · ')}
      </div>
      {monitored && h.health && (
        <div className="xp-host-card__health">
          <StatusPill health={h.health} />
          {h.cpuPct != null && <span>CPU {formatPct(h.cpuPct)}</span>}
          {h.memPct != null && <span>Memory {formatPct(h.memPct)}</span>}
        </div>
      )}
      {c.containers.length > 0 && (
        <>
          <div className="xp-host-card__label">{c.containers.length} container{c.containers.length === 1 ? '' : 's'}</div>
          <ul className="xp-chip-list" aria-label={`Containers on ${h.name}`}>
            {c.containers.map(({ container, services }) => (
              <Chip key={container.key} r={container} onSelect={onSelect} suffix={services.length ? ` · ${services.map((s) => s.name).join(', ')}` : undefined} />
            ))}
          </ul>
        </>
      )}
      {c.services.length > 0 && (
        <>
          <div className="xp-host-card__label">Also running on the host</div>
          <ul className="xp-chip-list" aria-label={`Software on ${h.name}`}>{c.services.map((s) => <Chip key={s.key} r={s} onSelect={onSelect} />)}</ul>
        </>
      )}
      {showVolumes && c.volumes.length > 0 && (
        <div className="xp-host-card__vols">Volumes: {c.volumes.map((v) => `${v.resourceId}${v.details?.Size ? ` (${v.details.Size})` : ''}`).join(', ')}</div>
      )}
      {!monitored && (
        <div className="xp-host-card__none">
          <span>{h.visibility === 'OFFLINE' ? 'Stopped: nothing to collect.' : h.visibility === 'STALE' ? 'The agent stopped sending telemetry.' : 'AWS metadata only: no agent.'}</span>
          {enableable(h) && <button type="button" className="xp-btn xp-btn--sm" onClick={() => onEnable([h.resourceId])}><Radar size={12} aria-hidden="true" /> Enable deep monitoring</button>}
        </div>
      )}
    </li>
  );
};

/** One network: its instances as cards with what runs on them, then its databases and load balancers. */
const NetworkView: React.FC<{ x: XpInfrastructure; resources: XpInfraResource[]; net: NetworkSummary;
  onSelect: (key: string) => void; onEnable: (ids: string[]) => void; onBack: () => void }> = ({ x, resources, net, onSelect, onEnable, onBack }) => {
  const [showVolumes, setShowVolumes] = useState(false);
  const [open, setOpen] = useState<Set<string>>(new Set());
  const m = useMemo(() => networkModel(x, resources, net.key), [x, resources, net.key]);
  const toggle = (name: string) => setOpen((s) => { const n = new Set(s); if (n.has(name)) n.delete(name); else n.add(name); return n; });
  const instances = m.hosts.length + m.groups.reduce((n, g) => n + g.hosts.length, 0);
  return (
    <div className="xp-infra-topo">
      <div className="xp-row xp-infra-topo__bar" role="group" aria-label="Network options">
        <button type="button" className="xp-btn xp-btn--sm" onClick={onBack}><ArrowLeft size={13} aria-hidden="true" /> All networks</button>
        <strong>{net.label}</strong>
        <span className="xp-muted">{net.region} · {net.monitored} of {net.ec2} instance{net.ec2 === 1 ? '' : 's'} monitored</span>
        <span className="xp-spacer" />
        <label className="xp-row" style={{ gap: 6, fontSize: 12.5 }}><input type="checkbox" checked={showVolumes} onChange={(e) => setShowVolumes(e.target.checked)} />Show volumes</label>
      </div>

      {instances > 0 && (
        <section aria-label="Instances">
          <h3 className="xp-net-h">Instances <span className="xp-muted">{instances}</span></h3>
          <ul className="xp-host-grid">
            {m.hosts.map((c) => <HostCardView key={c.host.key} c={c} showVolumes={showVolumes} onSelect={onSelect} onEnable={onEnable} />)}
            {m.groups.map((g) => (
              <li key={g.name} className="xp-host-card xp-host-card--group">
                <button type="button" className="xp-host-card__group" aria-expanded={open.has(g.name)} onClick={() => toggle(g.name)}>
                  {open.has(g.name) ? <ChevronDown size={14} aria-hidden="true" /> : <ChevronRight size={14} aria-hidden="true" />}
                  <span className="xp-host-card__name">{g.name}</span>
                </button>
                <div className="xp-host-card__meta">Auto Scaling group · {g.hosts.length} instances · {g.monitored} monitored</div>
                {open.has(g.name) && (
                  <ul className="xp-host-grid xp-host-grid--nested">
                    {g.hosts.map((c) => <HostCardView key={c.host.key} c={c} showVolumes={showVolumes} onSelect={onSelect} onEnable={onEnable} />)}
                  </ul>
                )}
              </li>
            ))}
          </ul>
        </section>
      )}

      {m.data.length > 0 && (
        <section aria-label="Databases and load balancers">
          <h3 className="xp-net-h">Databases and load balancers <span className="xp-muted">{m.data.length}</span></h3>
          <ul className="xp-host-grid">
            {m.data.map((r) => (
              <li key={r.key} className={`xp-host-card xp-host-card--${r.visibility.toLowerCase()}`}>
                <div className="xp-host-card__head">
                  <button type="button" className="xp-host-card__name" onClick={() => onSelect(r.key)}>{r.name}</button>
                  <VisibilityBadge v={r.visibility} />
                </div>
                <div className="xp-host-card__meta">{[TYPE_LABEL[r.resourceType] ?? r.resourceType, r.details?.Engine, r.instanceType].filter(Boolean).join(' · ')}</div>
                <div className="xp-host-card__none"><span>{r.missing[0] ?? 'AWS metadata only.'}</span></div>
              </li>
            ))}
          </ul>
        </section>
      )}

      {m.other.length > 0 && <p className="xp-hint" style={{ margin: 0 }}>Also in this network: {m.other.length} serverless or orchestration resource{m.other.length === 1 ? '' : 's'} (see the Explorer).</p>}
      {instances === 0 && m.data.length === 0 && <p className="xp-muted" style={{ padding: 16 }}>Nothing in this network matches the filters.</p>}
    </div>
  );
};

/**
 * The map, summary first: one card per network (VPC) with its coverage; open one to see its instances as cards,
 * each with the containers its agent reports and the software they run. Every name opens its details. Only what
 * AWS metadata or agent telemetry shows is drawn.
 */
export const InfraTopology: React.FC<{ x: XpInfrastructure; resources: XpInfraResource[]; accountName: (id: number) => string;
  network: string | null; onNetwork: (key: string | null) => void; onSelect: (key: string) => void; onEnable: (ids: string[]) => void }> = ({ x, resources, accountName, network, onNetwork, onSelect, onEnable }) => {
  const nets = useMemo(() => networkSummaries(x, resources), [x, resources]);
  const open = network ? nets.find((n) => n.key === network) : undefined;
  if (open) return <NetworkView x={x} resources={resources} net={open} onSelect={onSelect} onEnable={onEnable} onBack={() => onNetwork(null)} />;
  if (!nets.length) return <p className="xp-muted" style={{ padding: 16 }}>No resources match these filters.</p>;
  const multiAccount = new Set(nets.map((n) => n.accountId)).size > 1;
  return (
    <div className="xp-infra-topo">
      <p className="xp-hint" style={{ margin: 0 }}>{nets.length} network{nets.length === 1 ? '' : 's'}. Open one to see its instances and what runs on them.</p>
      <ul className="xp-net-grid" aria-label="Networks">
        {nets.map((n) => <NetworkCard key={n.key} n={n} accountName={accountName} multiAccount={multiAccount} onOpen={() => onNetwork(n.key)} />)}
      </ul>
    </div>
  );
};

export default InfraTopology;
