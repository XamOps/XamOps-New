import React, { Suspense, lazy, useEffect, useMemo, useRef, useState } from 'react';
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { inPageState } from '../../utils/inPageNavigation';
import { Boxes, Eye, Radar, Server, ServerOff, Waypoints } from 'lucide-react';
import { useViewContext } from '../../hooks/xampulse/useViewContext';
import { useInfrastructure, useXpAccounts } from '../../hooks/xampulse/useXamPulseQueries';
import { QueryBoundary } from '../../components/XamPulse/ui/QueryBoundary';
import { Card, EmptyState, KpiTile, PageHead, SkeletonBlock, StatusPill, VisibilityBadge } from '../../components/XamPulse/ui/ui';
import { InfraDetail } from '../../components/XamPulse/infra/InfraDetail';
import { InfraLayers, type LayersCanvas } from '../../components/XamPulse/infra/InfraLayers';
import { AGENT_LABEL, ALL, enableable, filterResources, formatPct1, statusCounts, typeLabel, typeOptionLabel, type InfraFilter, type InfraQuery } from '../../utils/xampulse/infra';
import { isAzureHost } from '../../utils/xampulse/hostIds';
import { formatAgo, formatPct } from '../../utils/xampulse/format';
import { TIER_IDS, type Tier } from '../../utils/xampulse/layers';
import type { XpInfraResource, XpInfrastructure } from '../../types/xampulse';

const InfraTopology = lazy(() => import('../../components/XamPulse/infra/InfraTopology'));

const STATUS_FILTERS: [InfraFilter, string][] = [['all', 'All'], ['MONITORED', 'Monitored'], ['OBSERVED', 'Observed'], ['DISCOVERED', 'Discovered'], ['AGENT_OFFLINE', 'Agent offline'], ['OFFLINE', 'Offline']];
const TYPE_RANK = ['EC2_INSTANCE', 'RDS_INSTANCE', 'ELASTICACHE', 'DYNAMODB_TABLE', 'LOAD_BALANCER', 'CONTAINER', 'SERVICE', 'EKS_CLUSTER', 'ECS_CLUSTER', 'ECS_SERVICE', 'LAMBDA_FUNCTION', 'TARGET_GROUP', 'EBS_VOLUME', 'VPC', 'SUBNET', 'NAT_GATEWAY', 'INTERNET_GATEWAY'];
const PAGE = 15;

/** Page numbers to show: always the first and last, and two either side of the current one; null is a gap. */
export function pageWindow(page: number, pages: number): (number | null)[] {
  const keep = new Set([0, pages - 1, ...[-2, -1, 0, 1, 2].map((d) => page + d)].filter((p) => p >= 0 && p < pages));
  const sorted = Array.from(keep).sort((a, b) => a - b);
  return sorted.flatMap((p, i) => (i > 0 && p - sorted[i - 1] > 1 ? [null, p] : [p]));
}

/** Bring an element's top into view if it is above the viewport (or always, with force); smooth unless motion is reduced. */
function scrollToTop(el: HTMLElement | null, force = false) {
  if (!el?.scrollIntoView) return;
  if (!force && el.getBoundingClientRect().top >= 0) return;
  const reduce = typeof window.matchMedia === 'function' && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
  el.scrollIntoView({ behavior: reduce ? 'auto' : 'smooth', block: 'start' });
}

/** EC2 first, then the rest by kind; within a kind, what needs attention (stale, offline) first, then by name. */
export function sortResources(rs: XpInfraResource[]): XpInfraResource[] {
  const rank = (t: string) => { const i = TYPE_RANK.indexOf(t); return i < 0 ? 99 : i; };
  const attention: Record<string, number> = { STALE: 0, OFFLINE: 1, MONITORED: 2, OBSERVED: 3, DISCOVERED: 4, UNKNOWN: 5 };
  return rs.slice().sort((a, b) => rank(a.resourceType) - rank(b.resourceType) || attention[a.visibility] - attention[b.visibility] || a.name.localeCompare(b.name));
}

const Coverage: React.FC<{ x: XpInfrastructure }> = ({ x }) => {
  const ec2 = x.coverage.find((c) => c.category === 'EC2');
  const discoveredEc2 = x.resources.filter((r) => r.resourceType === 'EC2_INSTANCE' && r.visibility === 'DISCOVERED');
  const ready = discoveredEc2.filter(enableable).length;
  const agentsDown = x.agents.stale + x.agents.removed;
  const hosts = x.resources.filter((r) => r.resourceType === 'EC2_INSTANCE');
  const azureOnly = hosts.length > 0 && hosts.every((r) => isAzureHost(r.resourceId));
  return (
    <>
      <div className="xp-grid xp-grid--kpi" aria-label="Monitoring coverage">
        <KpiTile icon={Radar} tone="green" label="EC2 monitoring coverage" status={!ec2 || ec2.total === 0 ? 'NO_DATA' : ec2.monitored === ec2.total ? 'OK' : 'WARN'}
          value={formatPct1(ec2?.coveragePct)} hint={ec2 && ec2.total ? `${ec2.monitored} of ${ec2.total} discovered instances${ec2.runningCoveragePct != null ? ` · ${formatPct1(ec2.runningCoveragePct)} of ${ec2.running} running` : ''}` : 'No EC2 instances discovered'} />
        <KpiTile icon={Server} tone="green" label="Monitored instances" value={ec2?.monitored ?? 0} hint="An agent is reporting now" />
        <KpiTile icon={ServerOff} tone="amber" label="Discovered, not monitored" status={discoveredEc2.length ? 'WARN' : 'OK'} value={discoveredEc2.length}
          hint={discoveredEc2.length ? `${ready} can be enabled now (Systems Manager online)` : 'Every running instance has an agent'} />
        <KpiTile icon={Waypoints} tone="violet" label="Observed dependencies" value={x.observation.available ? x.relations.filter((r) => r.source === 'OBSERVED_TRAFFIC').length : '—'}
          hint={x.observation.available ? 'Connections seen by agents' : 'Not observed yet: needs agents that report connections'} />
        <KpiTile icon={Eye} tone="indigo" label="Agents reporting" value={x.agents.reporting} hint={x.agents.pending ? `${x.agents.pending} enrolling` : 'Telemetry in the last 15 minutes'} />
        <KpiTile icon={ServerOff} tone="red" label="Agents stale or removed" status={agentsDown ? 'WARN' : 'OK'} value={agentsDown}
          hint={agentsDown ? `${x.agents.stale} stopped reporting · ${x.agents.removed} removed` : 'None'} />
      </div>
      <Card title="Coverage by category" id="xp-infra-cov" actions={<span className="xp-hint" style={{ margin: 0 }}>Each category is counted on its own; nothing shares a denominator</span>}>
        <div className="xp-table-wrap"><table className="xp-table">
          <caption className="xp-sr">Resources per category by visibility, with monitoring coverage where XamPulse can monitor the category</caption>
          <thead><tr><th scope="col">Category</th><th scope="col" className="xp-num">Total</th><th scope="col" className="xp-num">Monitored</th><th scope="col" className="xp-num">Stale</th><th scope="col" className="xp-num">Discovered</th><th scope="col" className="xp-num">Offline</th><th scope="col" className="xp-num">Coverage</th><th scope="col">Note</th></tr></thead>
          <tbody>{x.coverage.filter((c) => c.total > 0 || c.category === 'EC2').map((c) => (
            <tr key={c.category}>
              <td>{c.label}</td><td className="xp-num xp-mono">{c.total}</td><td className="xp-num xp-mono">{c.monitored}</td><td className="xp-num xp-mono">{c.stale || ''}</td>
              <td className="xp-num xp-mono">{c.discovered || ''}</td><td className="xp-num xp-mono">{c.offline || ''}</td>
              <td className="xp-num xp-mono">{c.coveragePct != null ? formatPct1(c.coveragePct) : <span className="xp-muted">n/a</span>}</td>
              <td className="xp-cell-sub--wrap xp-muted" style={{ fontSize: 12 }}>{c.category === 'EC2' && c.running != null ? `${c.running} running; ${azureOnly ? 'stopped and deallocated VMs' : 'stopped instances'} cannot report.` : c.note}</td>
            </tr>
          ))}</tbody>
        </table></div>
      </Card>
    </>
  );
};

const Explorer: React.FC<{ x: XpInfrastructure; rows: XpInfraResource[]; filterKey: string; selected: Set<string>; onToggle: (r: XpInfraResource) => void; onOpen: (key: string) => void; accountName: (id: number) => string }> = ({ x, rows, filterKey, selected, onToggle, onOpen, accountName }) => {
  const [page, setPage] = useState(0);
  const top = useRef<HTMLDivElement>(null);
  // Back to page 1 when the filters change; `rows` is rebuilt on every render, so it cannot be the trigger.
  useEffect(() => setPage(0), [filterKey]);
  const pages = Math.max(1, Math.ceil(rows.length / PAGE));
  if (page > pages - 1) setPage(pages - 1); // a refetch shrank the list
  const shown = rows.slice(page * PAGE, page * PAGE + PAGE);
  const multiAccount = new Set(x.resources.map((r) => r.accountId)).size > 1;
  const go = (p: number) => { setPage(p); scrollToTop(top.current); };
  if (!rows.length) return <EmptyState title="No resources match these filters" body="Clear a filter or search for another name, ID or tag." />;
  return (
    <>
      <div className="xp-table-wrap" ref={top} style={{ scrollMarginTop: 12 }}><table className="xp-table">
        <caption className="xp-sr">Discovered and monitored resources with visibility, agent, health, location and telemetry</caption>
        <thead><tr><th scope="col"><span className="xp-sr">Select</span></th><th scope="col">Resource</th><th scope="col">Visibility</th><th scope="col">Agent</th><th scope="col">Health</th><th scope="col">Location</th><th scope="col">Telemetry</th><th scope="col">Last telemetry</th></tr></thead>
        <tbody>{shown.map((r) => (
          <tr key={r.key} className="xp-infra-row" onClick={() => onOpen(r.key)}>
            <td onClick={(e) => e.stopPropagation()}>
              {enableable(r) && <input type="checkbox" aria-label={`Select ${r.name} for deep monitoring`} checked={selected.has(r.key)} onChange={() => onToggle(r)} />}
            </td>
            <td><button type="button" className="xp-cell-name xp-linkbtn" onClick={(e) => { e.stopPropagation(); onOpen(r.key); }}>{r.name}</button>
              <span className="xp-cell-sub">{typeLabel(r)}{r.name !== r.resourceId && r.resourceType !== 'SERVICE' ? ` · ${r.resourceId}` : ''}{r.instanceType ? ` · ${r.instanceType}` : ''}</span></td>
            <td><VisibilityBadge v={r.visibility} />{r.awsState && r.visibility !== 'MONITORED' && <span className="xp-cell-sub">AWS: {r.awsState}</span>}</td>
            <td>{r.agentStatus ? AGENT_LABEL[r.agentStatus] ?? r.agentStatus : <span className="xp-muted">n/a</span>}</td>
            <td>{r.visibility === 'MONITORED' && r.health
              ? <><StatusPill health={r.health} />{r.cpuPct != null && <span className="xp-cell-sub xp-mono">CPU {formatPct(r.cpuPct)}{r.memPct != null ? ` · mem ${formatPct(r.memPct)}` : ''}</span>}</>
              : <span className="xp-muted" title="No telemetry, so no health is shown">Not known</span>}</td>
            <td>{r.region ?? '—'}<span className="xp-cell-sub">{multiAccount ? `${accountName(r.accountId)} · ` : ''}{r.vpcId ?? ''}</span></td>
            <td><span title={[...r.telemetry, ...r.missing.map((m) => `Missing: ${m}`)].join('\n')}>{r.telemetryAvailable ? `${r.telemetry.length} sources` : 'Metadata only'}</span></td>
            <td className="xp-mono">{r.lastSeen ? formatAgo(r.lastSeen) : '—'}</td>
          </tr>
        ))}</tbody>
      </table></div>
      {pages > 1 && (
        <nav className="xp-pagination" aria-label="Resource pages">
          <span className="xp-pagination__range">{page * PAGE + 1}–{Math.min(rows.length, (page + 1) * PAGE)} of {rows.length}</span>
          <button type="button" className="xp-btn xp-btn--sm" disabled={page === 0} onClick={() => go(page - 1)}>Previous</button>
          {pageWindow(page, pages).map((p, i) => p === null
            ? <span key={`gap-${i}`} className="xp-pagination__gap" aria-hidden="true">…</span>
            : <button key={p} type="button" className="xp-btn xp-btn--sm xp-pagination__page" aria-current={p === page ? 'page' : undefined}
                aria-label={`Page ${p + 1}`} onClick={() => go(p)}>{p + 1}</button>)}
          <button type="button" className="xp-btn xp-btn--sm" disabled={page >= pages - 1} onClick={() => go(page + 1)}>Next</button>
        </nav>
      )}
    </>
  );
};

/**
 * Infrastructure Visibility and Monitoring Coverage: every AWS resource in the selected accounts, whether XamPulse
 * monitors it (agent telemetry), only discovered it (AWS inventory) or lost it (stale, offline), with coverage per
 * category, an explorer, a topology map and the step that turns discovered instances into monitored ones.
 */
const InfrastructureTab: React.FC = () => {
  const ctx = useViewContext();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const location = useLocation();
  const accounts = useXpAccounts();
  const query = useInfrastructure(ctx.effectiveAccountIds);
  // AWS resources by default: counts never mix instances with the containers and software running on them.
  const [filter, setFilter] = useState<InfraQuery>({ ...ALL, entity: 'INFRASTRUCTURE' });
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const view = params.get('view') === 'topology' ? 'topology' : params.get('view') === 'layers' ? 'layers' : 'explorer';
  const openKey = params.get('resource');
  const network = params.get('net');
  const tier: Tier = (TIER_IDS as string[]).includes(params.get('tier') ?? '') ? params.get('tier') as Tier : 'hosts';
  const focus = params.get('focus');
  const traffic = params.get('traffic');
  const trafficAccountRaw = Number(params.get('trafficAccount'));
  const trafficAccount = Number.isInteger(trafficAccountRaw) && trafficAccountRaw > 0 ? trafficAccountRaw : undefined;
  const trafficPeer = params.get('peer');
  const canvas: LayersCanvas = params.get('canvas') === 'list' ? 'list' : params.get('canvas') === 'stack' ? 'stack' : 'map';
  const accountName = useMemo(() => (id: number) => accounts.data?.find((a) => a.cloudAccountId === id)?.name ?? `Account ${id}`, [accounts.data]);
  const setParam = (k: string, v: string | null) => setParamsTo({ [k]: v });
  const setParamsTo = (kv: Record<string, string | null>) => setParams((cur) => {
    const c = new URLSearchParams(cur);
    Object.entries(kv).forEach(([k, v]) => { if (v) c.set(k, v); else c.delete(k); });
    return c;
  }, { replace: true, state: inPageState(location) }); // stays mounted: see utils/inPageNavigation

  // Switching view changes the content below the coverage table, out of sight; bring it into view so the change shows.
  const resourcesRef = useRef<HTMLElement>(null);
  const scrollOnSwitch = useRef(false);
  const switchView = (v: 'explorer' | 'topology' | 'layers') => {
    scrollOnSwitch.current = v !== view;
    setParam('view', v === 'explorer' ? null : v);
  };
  useEffect(() => {
    if (!scrollOnSwitch.current) return;
    scrollOnSwitch.current = false;
    scrollToTop(resourcesRef.current, true);
  }, [view]);

  const enable = (x: XpInfrastructure, ids: string[]) => {
    const picked = x.resources.filter((r) => r.resourceType === 'EC2_INSTANCE' && ids.includes(r.resourceId));
    const account = picked[0]?.accountId;
    if (account === undefined) return;
    const forAccount = picked.filter((r) => r.accountId === account).map((r) => r.resourceId);
    const base = ctx.link('/xampulse/setup', { accountIds: [account] });
    navigate(`${base}${base.includes('?') ? '&' : '?'}view=connect&enable=${encodeURIComponent(forAccount.join(','))}`);
  };

  return (
    <>
      <PageHead sub="Everything XamPulse can see in your AWS accounts: what an agent monitors, what is only discovered, and how it connects."
        extra={<div className="xp-seg" role="group" aria-label="Infrastructure view">
          <button type="button" aria-pressed={view === 'explorer'} onClick={() => switchView('explorer')}>Explorer</button>
          <button type="button" aria-pressed={view === 'topology'} onClick={() => switchView('topology')}>Map</button>
          <button type="button" aria-pressed={view === 'layers'} onClick={() => switchView('layers')} title="What runs on what, tier by tier">Layers</button>
        </div>} />
      <QueryBoundary query={query} skeleton={<><SkeletonBlock height={96} label="Loading infrastructure" /><SkeletonBlock height={320} /></>}>
        {(x) => {
          if (!x.resources.length) {
            return <Card><EmptyState icon={Boxes} title="No infrastructure found yet" body="XamOps reads your AWS resources from AWS Resource Explorer; they appear here after the first inventory sync. Hosts with the XamPulse agent appear as soon as they report." /></Card>;
          }
          const oldest = Object.values(x.inventoryAsOf).map((t) => Date.parse(t)).sort()[0];
          const staleInventory = oldest !== undefined && Date.now() - oldest > 24 * 3_600_000;
          const regions = Array.from(new Set(x.resources.map((r) => r.region).filter(Boolean))).sort() as string[];
          const types = Array.from(new Set(x.resources.filter((r) => !filter.entity || r.entity === filter.entity).map((r) => r.resourceType))).sort((a, b) => typeOptionLabel(a, x.resources).localeCompare(typeOptionLabel(b, x.resources)));
          const accountIds = Array.from(new Set(x.resources.map((r) => r.accountId)));
          const rows = sortResources(filterResources(x.resources, filter));
          const counts = statusCounts(filterResources(x.resources, { ...filter, status: 'all' }));
          const open = openKey ? x.resources.find((r) => r.key === openKey) : undefined;
          const chosen = x.resources.filter((r) => selected.has(r.key));
          return (
            <>
              <div className="xp-status-line" role="status">
                {oldest !== undefined ? `AWS inventory read ${formatAgo(new Date(oldest).toISOString())}` : 'AWS inventory not read yet'} · agent telemetry from the last 15 minutes
              </div>
              {staleInventory && <div className="xp-banner xp-banner--warn" role="note">The AWS inventory was last read more than a day ago: resources created or removed since then may be missing or still listed.</div>}
              <Coverage x={x} />
              <section className="xp-card" aria-label="Resources" ref={resourcesRef} style={{ scrollMarginTop: 12 }}>
                <div className="xp-infra-toolbar">
                  {view === 'explorer' && <div className="xp-seg" role="group" aria-label="Show resources">
                    {STATUS_FILTERS.map(([id, label]) => (
                      <button key={id} type="button" aria-pressed={filter.status === id} onClick={() => setFilter({ ...filter, status: id })}>
                        {label}<span className="xp-seg__count"> {counts[id]}</span>
                      </button>
                    ))}
                  </div>}
                  {view === 'explorer' && <>
                    <label className="xp-sr" htmlFor="xp-infra-entity">Show</label>
                    <select id="xp-infra-entity" className="xp-select" value={filter.entity} onChange={(e) => setFilter({ ...filter, entity: e.target.value as InfraQuery['entity'], type: '' })}>
                      <option value="INFRASTRUCTURE">AWS resources</option><option value="CONTAINER">Containers</option><option value="SERVICE">Detected services</option><option value="DEPENDENCY">Unknown peers</option><option value="">Everything</option>
                    </select>
                  </>}
                  <label className="xp-sr" htmlFor="xp-infra-region">Region</label>
                  <select id="xp-infra-region" className="xp-select" value={filter.region} onChange={(e) => setFilter({ ...filter, region: e.target.value })}>
                    <option value="">All regions</option>{regions.map((r) => <option key={r} value={r}>{r}</option>)}
                  </select>
                  {view === 'explorer' && <>
                    <label className="xp-sr" htmlFor="xp-infra-type">Resource type</label>
                    <select id="xp-infra-type" className="xp-select" value={filter.type} onChange={(e) => setFilter({ ...filter, type: e.target.value })}>
                      <option value="">All types</option>{types.map((t) => <option key={t} value={t}>{typeOptionLabel(t, x.resources)}</option>)}
                    </select>
                  </>}
                  {accountIds.length > 1 && <>
                    <label className="xp-sr" htmlFor="xp-infra-acct">AWS account</label>
                    <select id="xp-infra-acct" className="xp-select" value={filter.account} onChange={(e) => setFilter({ ...filter, account: e.target.value })}>
                      <option value="">All accounts</option>{accountIds.map((id) => <option key={id} value={String(id)}>{accountName(id)}</option>)}
                    </select>
                  </>}
                  {view === 'explorer' && <>
                    <label className="xp-sr" htmlFor="xp-infra-q">Search resources</label>
                    <input id="xp-infra-q" className="xp-input" placeholder="Name, ID or tag" value={filter.q} onChange={(e) => setFilter({ ...filter, q: e.target.value })} />
                  </>}
                </div>
                {chosen.length > 0 && (
                  <div className="xp-infra-bulk" role="region" aria-label="Selected instances">
                    <strong>{chosen.length} instance{chosen.length === 1 ? '' : 's'} selected</strong>
                    <span className="xp-muted">The agent is installed through AWS Systems Manager; you approve the change in your AWS account.</span>
                    <span className="xp-spacer" />
                    <button type="button" className="xp-btn" onClick={() => setSelected(new Set())}>Clear</button>
                    <button type="button" className="xp-btn xp-btn--primary" onClick={() => enable(x, chosen.map((r) => r.resourceId))}><Radar size={13} aria-hidden="true" /> Enable deep monitoring</button>
                  </div>
                )}
                {view === 'layers'
                  ? <InfraLayers x={x} resources={filterResources(x.resources, { ...ALL, region: filter.region, account: filter.account })}
                      tier={tier} focus={focus} canvas={canvas} traffic={traffic} trafficAccount={trafficAccount} trafficPeer={trafficPeer}
                      onCanvas={(c) => setParam('canvas', c === 'map' ? null : c)}
                      onTier={(t) => setParamsTo({ tier: t, focus: null, traffic: null, trafficAccount: null, peer: null })}
                      onFocus={(n) => setParamsTo({ tier: n.tier, focus: n.key, traffic: null, trafficAccount: null, peer: null })}
                      onDetails={(k) => setParam('resource', k)} />
                  : view === 'explorer'
                  ? <Explorer x={x} rows={rows} filterKey={JSON.stringify(filter)} selected={selected} accountName={accountName} onOpen={(k) => setParam('resource', k)}
                      onToggle={(r) => setSelected((s) => { const n = new Set(s); if (n.has(r.key)) n.delete(r.key); else n.add(r.key); return n; })} />
                  : <Suspense fallback={<SkeletonBlock height={520} label="Drawing the map" />}>
                      <InfraTopology x={x} accountName={accountName} network={network} onNetwork={(k) => setParam('net', k)}
                        resources={filterResources(x.resources, { ...ALL, region: filter.region, account: filter.account })}
                        onSelect={(k) => setParam('resource', k)} onEnable={(ids) => enable(x, ids)} />
                    </Suspense>}
              </section>
              {open && <InfraDetail x={x} r={open} accountName={accountName} onSelect={(k) => setParam('resource', k)}
                onEnable={(ids) => enable(x, ids)} onClose={() => setParam('resource', null)} />}
            </>
          );
        }}
      </QueryBoundary>
    </>
  );
};

export default InfrastructureTab;
