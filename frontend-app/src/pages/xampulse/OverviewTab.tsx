import React, { useCallback, useState } from 'react';
import { Link } from 'react-router-dom';
import { Activity, AlertTriangle, ArrowUpRight, Bell, Cpu, Database, FileWarning, Flag, KeyRound, Layers, Network, OctagonAlert, Package, Play, Power, RefreshCw, Rocket, RotateCcw, RotateCw, Scaling, Server, Settings2, Square, WifiOff, type LucideIcon } from 'lucide-react';
import { useViewContext } from '../../hooks/xampulse/useViewContext';
import { useChangeFeed, useOverview, useXpAccounts } from '../../hooks/xampulse/useXamPulseQueries';
import { QueryBoundary } from '../../components/XamPulse/ui/QueryBoundary';
import { Card, Drawer, EmptyState, KpiTile, LoadingGrid, PageHead, SkeletonBlock, StatusPill, TonePill } from '../../components/XamPulse/ui/ui';
import { formatAgo, formatBytes, formatCount, formatDateTime, formatPct } from '../../utils/xampulse/format';
import { XP_ACCOUNT_PARAM, xamPulseHostPath, xamPulsePath } from '../../constants/xampulseTabs';
import type { XpAttentionItem, XpChangeFeedItem, XpHealth, XpOverview } from '../../types/xampulse';
import { isAzureHost } from '../../utils/xampulse/hostIds';

const SEV_TONE: Record<XpAttentionItem['severity'], 'crit' | 'warn' | 'info'> = { CRITICAL: 'crit', HIGH: 'crit', MEDIUM: 'warn', LOW: 'info' };
const HEALTH_ORDER: XpHealth[] = ['CRIT', 'WARN', 'NO_DATA', 'OK'];
function scopedEvidencePath(path: string, accountId: number): string {
  const url = new URL(path, 'https://xampulse.local');
  if (/^\/xampulse\/hosts\/[^/]+$/.test(url.pathname)) { url.searchParams.delete('accountId'); url.searchParams.set(XP_ACCOUNT_PARAM, String(accountId)); }
  if (url.pathname === '/xampulse/alerts' && !url.searchParams.has('view')) url.searchParams.set('view', 'incidents');
  return `${url.pathname}${url.search}${url.hash}`;
}
const accountStateHealth = (state: XpOverview['state']): XpHealth => state === 'CONNECTED' ? 'OK' : state === 'DEGRADED' || state === 'VERIFYING' || state === 'DEPLOYING' ? 'WARN' : 'NO_DATA';
const scoreHealth = (score: number | null): XpHealth => score == null ? 'NO_DATA' : score >= 80 ? 'OK' : score >= 60 ? 'WARN' : 'CRIT';

/** A tile's state: the colour (`health`) and, where the plain health word would mislead, the word to show. */
export interface TileState { health: XpHealth; label?: string }
const plural = (n: number, one: string) => `${n} ${one}${n === 1 ? '' : 's'}`;
/**
 * The states the Overview shows, from data the overview already returns. Open incidents feed the host and estate
 * states too, so no tile says Healthy while an incident is open (and none says better than Critical while a
 * critical incident is open). Red = open/critical, amber = needs attention, green = healthy, grey = no data.
 */
export function overviewStates(overview: XpOverview) {
  const k = overview.kpis;
  const open = k.openIncidents;
  const openCritical = overview.scoreCoverage?.openCriticalIncidents ?? 0;
  const critical = overview.tiles.filter((tile) => tile.health === 'CRIT').length;
  const warning = overview.tiles.filter((tile) => tile.health === 'WARN').length;
  const hasFleetHealth = overview.tiles.length > 0;
  const attention: TileState = { health: 'WARN', label: 'Needs attention' };
  const score = scoreHealth(overview.healthScore);
  const estate: XpHealth = openCritical > 0 ? 'CRIT' : open > 0 && (score === 'OK' || score === 'NO_DATA') ? 'WARN' : score;
  return {
    critical, warning, hasFleetHealth, open, openCritical,
    estate,
    reporting: (k.hostsTotal <= 0 ? { health: 'NO_DATA' } : k.hostsReporting < k.hostsTotal ? { health: 'WARN', label: 'Partial' } : { health: 'OK', label: 'All reporting' }) as TileState,
    criticalHosts: (!hasFleetHealth ? { health: 'NO_DATA' } : critical ? { health: 'CRIT' } : open ? attention : { health: 'OK' }) as TileState,
    warningHosts: (!hasFleetHealth ? { health: 'NO_DATA' } : warning ? { health: 'WARN' } : open ? attention : { health: 'OK' }) as TileState,
    incidents: (open ? { health: 'CRIT', label: openCritical ? 'Critical' : 'Open' } : { health: 'OK', label: 'None open' }) as TileState,
  };
}
export const EstateStatus: React.FC<{ overview: XpOverview; accountLabel: string }> = ({ overview, accountLabel }) => {
  const health = overviewStates(overview).estate;
  const coverage = overview.scoreCoverage;
  const reasons = overview.scoreReasons ?? [];
  const narrative = overview.narrative.length ? overview.narrative : [overview.lastDataAt ? 'No active narrative is available for this range.' : 'Health appears after telemetry starts reporting.'];
  return (
    <section className="xp-estate" aria-labelledby="xp-estate-title">
      <div className="xp-estate__status">
        <span className="xp-eyebrow">Estate health</span>
        <div className="xp-row" style={{ gap: 10 }}>
          <StatusPill health={health} />
          <strong id="xp-estate-title" className="xp-estate__score">{overview.healthScore == null ? 'No score' : `${overview.healthScore} / 100`}</strong>
          {coverage?.partial && <TonePill tone="warn">Partial view</TonePill>}
        </div>
        {coverage && coverage.hostsTotal > 0 && (
          <span className="xp-muted" style={{ fontSize: 12 }} data-testid="xp-score-coverage">
            {coverage.hostsScored} of {coverage.hostsTotal} {coverage.hostsTotal === 1 ? 'host' : 'hosts'} in the score
            {coverage.hostsNoData > 0 && <> · {coverage.hostsNoData} unknown (no data)</>}
            {coverage.openCriticalIncidents > 0 && <> · {coverage.openCriticalIncidents} open critical {coverage.openCriticalIncidents === 1 ? 'incident' : 'incidents'}</>}
          </span>
        )}
        {reasons.length > 0 && (
          <ul className="xp-muted xp-t-sm" style={{ margin: '4px 0 0', paddingLeft: 16 }} aria-label="Why this score">
            {reasons.map((r) => <li key={r}>{r}</li>)}
          </ul>
        )}
      </div>
      <div className="xp-estate__body">
        <strong>{narrative[0]}</strong>
        {narrative.slice(1).map((line) => <p key={line}>{line}</p>)}
        <div className="xp-estate__meta">
          <span>{accountLabel}</span>
          <StatusPill health={accountStateHealth(overview.state)} label={overview.state.replaceAll('_', ' ').toLowerCase()} />
          <span>Telemetry {overview.lastDataAt ? `${formatAgo(overview.lastDataAt)} · ${formatDateTime(overview.lastDataAt)}` : 'has not arrived'}</span>
        </div>
      </div>
    </section>
  );
};

export const KpiStrip: React.FC<{ overview: XpOverview }> = ({ overview }) => {
  const k = overview.kpis;
  const st = overviewStates(overview);
  const fleetHint = (count: number, state: TileState) => !st.hasFleetHealth ? 'No host health measurements in this range'
    : count === 0 && state.health === 'WARN' ? `None by host health · ${plural(st.open, 'open incident')}` : 'Derived from complete fleet health tiles';
  return (
    <div className="xp-grid xp-grid--kpi" aria-label="Operational summary">
      <KpiTile icon={Server} tone="neutral" label="Reporting hosts" status={st.reporting.health} statusLabel={st.reporting.label} tintValue value={`${k.hostsReporting} / ${k.hostsTotal}`} hint={`${formatPct(k.coveragePct)} coverage · selected range`} />
      <KpiTile icon={OctagonAlert} tone="neutral" label="Critical hosts" status={st.criticalHosts.health} statusLabel={st.criticalHosts.label} tintValue value={st.hasFleetHealth ? st.critical : '—'} hint={fleetHint(st.critical, st.criticalHosts)} />
      <KpiTile icon={AlertTriangle} tone="neutral" label="Warning hosts" status={st.warningHosts.health} statusLabel={st.warningHosts.label} tintValue value={st.hasFleetHealth ? st.warning : '—'} hint={fleetHint(st.warning, st.warningHosts)} />
      <KpiTile icon={Bell} tone="neutral" label="Open incidents" status={st.incidents.health} statusLabel={st.incidents.label} tintValue value={k.openIncidents} hint={k.openIncidents ? (st.openCritical ? `${st.openCritical} critical · needs triage` : 'Needs triage') : 'None open'} />
      <KpiTile icon={FileWarning} tone="neutral" label="Log errors" value={`${formatCount(k.errorsPerMin)} / min`} hint="Rate in selected range · no severity threshold configured" />
      <KpiTile icon={Database} tone="neutral" label="Telemetry ingested" value={formatBytes(k.ingestBytes24h)} hint="Last 24 hours" />
    </div>
  );
};
/** How many findings the Overview card shows before "View all". */
export const ATTENTION_PREVIEW = 3;

const AttentionList: React.FC<{ items: XpAttentionItem[]; accountName: (id: number) => string }> = ({ items, accountName }) => {
  const ctx = useViewContext();
  return (
    <ol className="xp-list xp-priority-list">
      {items.map((item, index) => (
        <li key={item.id} className="xp-item">
          <div className="xp-item__head">
            <span className="xp-rank" aria-label={`Priority ${index + 1}`}>{index + 1}</span>
            <TonePill tone={SEV_TONE[item.severity]}>{item.severity}</TonePill>
            <span className="xp-item__title">{item.title}</span>
            <span className="xp-spacer" />
            <span className="xp-item__meta">since {formatAgo(item.since)} · {item.confidence.toLowerCase()} confidence</span>
          </div>
          <p className="xp-item__body">{item.detail}</p>
          <div className="xp-location"><strong>Impact:</strong> {accountName(item.accountId)}{item.instanceId ? ` · ${item.instanceId}` : ' · account-wide'}</div>
          <div className="xp-item__actions">
            {item.instanceId && <Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulseHostPath(item.instanceId, item.accountId))}>Investigate host <ArrowUpRight size={12} aria-hidden="true" /></Link>}
            {item.evidence.map((evidence) => <Link key={`${evidence.kind}-${evidence.label}`} className="xp-btn xp-btn--sm" to={ctx.link(scopedEvidencePath(evidence.deepLink, item.accountId))}>{evidence.label}</Link>)}
          </div>
        </li>
      ))}
    </ol>
  );
};

/** The worst few findings, worst first; "View all" opens a side panel with every finding in the same order. */
export const AttentionFeed: React.FC<{ items: XpAttentionItem[]; accountName: (id: number) => string }> = ({ items, accountName }) => {
  const [panel, setPanel] = useState(false);
  // Stable, so the drawer's focus trap does not re-run (and move focus) each time the overview refetches.
  const close = useCallback(() => setPanel(false), []);
  const ctx = useViewContext();
  if (!items.length) return <EmptyState title="Nothing needs attention" body="No returned finding is currently prioritized for this selection." action={<Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulsePath('alerts', '?view=rules'))}>Review alert rules</Link>} />;
  const shown = items.slice(0, ATTENTION_PREVIEW);
  return (
    <>
      <AttentionList items={shown} accountName={accountName} />
      {items.length > shown.length && (
        <div className="xp-row" style={{ marginTop: 10, gap: 10 }}>
          <button type="button" className="xp-btn xp-btn--sm" onClick={() => setPanel(true)}>View all {items.length}</button>
          <span className="xp-muted xp-t-sm">Showing the worst {shown.length} of {items.length}</span>
        </div>
      )}
      {panel && (
        <Drawer title={<strong>Needs attention now <span className="xp-muted" style={{ fontWeight: 400 }}>({items.length})</span></strong>} label="Needs attention now" onClose={close}>
          <AttentionList items={items} accountName={accountName} />
        </Drawer>
      )}
    </>
  );
};

/** Overview shows the latest few changes; Previous / Next pages through the rest of the range. */
export const CHANGES_PER_PAGE = 5;
const CHANGE_ICON: Record<string, LucideIcon> = {
  DEPLOY: Rocket, CONFIG: Settings2, NETWORK: Network, IAM: KeyRound, DATABASE: Database, SCALING: Scaling, INFRA: Layers, FEATURE_FLAG: Flag,
  RECREATE: RefreshCw, RESTART: RotateCcw, REBOOT: RotateCw, CONTAINER_START: Play, CONTAINER_STOP: Square, DATA_GAP: WifiOff, PACKAGE: Package,
  EC2_STATE: Power, AGENT: Cpu,
};
const isHostId = (id?: string): id is string => !!id && (id.startsWith('i-') || isAzureHost(id));
const isHttpsUrl = (url?: string): url is string => { try { return !!url && new URL(url).protocol === 'https:'; } catch { return false; } };
/** The "What changed" rows: deploys, configuration changes and host changes, newest first, five per page. */
export const ChangedList: React.FC<{ items: XpChangeFeedItem[]; accountName: (id: number) => string }> = ({ items, accountName }) => {
  const ctx = useViewContext();
  const [page, setPage] = useState(0);
  if (!items.length) return <EmptyState title="No recorded changes" body="No deploys, configuration changes or host changes were recorded in this range. Send deploy events from CI in Setup > Sources, or widen the time range." />;
  const sorted = items.slice().sort((a, b) => Date.parse(b.ts) - Date.parse(a.ts));
  const pages = Math.ceil(sorted.length / CHANGES_PER_PAGE);
  const current = Math.min(page, pages - 1);
  const start = current * CHANGES_PER_PAGE;
  const shown = sorted.slice(start, start + CHANGES_PER_PAGE);
  return (
    <>
      <ul className="xp-timeline">
        {shown.map((change, index) => {
          const Icon = CHANGE_ICON[change.kind] ?? Activity;
          // The title usually names the instance already; repeat the id below only when it does not.
          const showInstance = isHostId(change.instanceId) && !change.title.includes(change.instanceId);
          const serviceVersion = [change.service, change.version].filter(Boolean).join(' ');
          const meta = [serviceVersion, change.actor, formatAgo(change.ts)].filter(Boolean).join(' · ');
          const content = (
            <>
              <span className="xp-timeline__title">{change.title}</span>
              <span className="xp-timeline__meta">
                {accountName(change.accountId)}{showInstance && <> · <span className="xp-mono">{change.instanceId}</span></>} · {meta}
              </span>
            </>
          );
          return (
            <li key={change.changeId ?? `${change.ts}-${change.title}-${start + index}`}>
              <span className="xp-timeline__ic" aria-hidden="true"><Icon size={12} /></span>
              {isHostId(change.instanceId) ? <Link to={ctx.link(xamPulseHostPath(change.instanceId, change.accountId))}>{content}</Link> : <span>{content}</span>}
              {change.origin === 'EXTERNAL' && isHttpsUrl(change.url) && (
                <a className="xp-btn xp-btn--ghost xp-btn--sm" href={change.url} target="_blank" rel="noopener noreferrer">View run <ArrowUpRight size={12} aria-hidden="true" /></a>
              )}
            </li>
          );
        })}
      </ul>
      {pages > 1 && (
        <nav className="xp-pagination" aria-label="Change pages">
          <button type="button" className="xp-btn" disabled={current === 0} onClick={() => setPage(current - 1)}>Previous</button>
          <span>{start + 1}–{start + shown.length} of {sorted.length}</span>
          <button type="button" className="xp-btn" disabled={current >= pages - 1} onClick={() => setPage(current + 1)}>Next</button>
        </nav>
      )}
    </>
  );
};
const Changed: React.FC<{ accountName: (id: number) => string }> = ({ accountName }) => {
  const ctx = useViewContext();
  const feed = useChangeFeed(ctx.effectiveAccountIds, ctx.from, ctx.to);
  // A new scope starts again at the first page.
  const scopeKey = `${ctx.effectiveAccountIds.join(',')}|${ctx.from}|${ctx.to}`;
  return (
    <Card title="What changed" id="xp-changed" actions={<span className="xp-eyebrow">Selected range</span>}>
      <QueryBoundary query={feed} skeleton={<SkeletonBlock height={180} label="Loading recent changes" />}>
        {(list) => <ChangedList key={scopeKey} items={list} accountName={accountName} />}
      </QueryBoundary>
    </Card>
  );
};
const FleetWhere: React.FC<{ overview: XpOverview; accountName: (id: number) => string }> = ({ overview, accountName }) => {
  const ctx = useViewContext();
  const counts = Object.fromEntries(HEALTH_ORDER.map((health) => [health, overview.tiles.filter((tile) => tile.health === health).length])) as Record<XpHealth, number>;
  const ranked = overview.tiles.slice().sort((a, b) => HEALTH_ORDER.indexOf(a.health) - HEALTH_ORDER.indexOf(b.health) || (a.score ?? 101) - (b.score ?? 101));
  if (!ranked.length) return <Card title="Where"><EmptyState title="No hosts yet" body="Hosts appear after telemetry starts reporting." action={<Link className="xp-btn xp-btn--sm" to={ctx.link(xamPulsePath('setup'))}>Connect hosts in Setup</Link>} /></Card>;
  return (
    <Card title="Where to look" id="xp-where" actions={<Link className="xp-btn xp-btn--sm" to={ctx.link('/xampulse/hosts')}>Open all hosts</Link>}>
      <div className="xp-health-distribution" aria-label="Fleet health distribution">
        {HEALTH_ORDER.map((health) => <div key={health}><StatusPill health={health} /><strong>{counts[health]}</strong></div>)}
      </div>
      <ol className="xp-fleet-list">
        {ranked.slice(0, 8).map((host) => <li key={`${host.accountId}-${host.instanceId}`}>
          <StatusPill health={host.health} />
          <span><Link className="xp-cell-name" to={ctx.link(xamPulseHostPath(host.instanceId, host.accountId))}>{host.name}</Link><span className="xp-cell-sub">{accountName(host.accountId)} · {host.instanceId}</span></span>
          <span className="xp-spacer" />
          <span className="xp-mono">CPU {host.cpuPct == null ? '—' : `${host.cpuPct.toFixed(0)}%`} · memory {host.memPct == null ? '—' : `${host.memPct.toFixed(0)}%`}</span>
          <Link className="xp-btn xp-btn--ghost xp-btn--sm" to={ctx.link(xamPulseHostPath(host.instanceId, host.accountId))}>Open <ArrowUpRight size={12} aria-hidden="true" /></Link>
        </li>)}
      </ol>
    </Card>
  );
};

const OverviewTab: React.FC = () => {
  const ctx = useViewContext();
  const query = useOverview(ctx.scope);
  const accounts = useXpAccounts();
  const accountName = (id: number) => accounts.data?.find((account) => account.cloudAccountId === id)?.name ?? `Account ${id}`;
  const selectedLabel = ctx.effectiveAccountIds.length === 1 ? accountName(ctx.effectiveAccountIds[0]) : `${ctx.effectiveAccountIds.length} accounts`;
  return (
    <>
      <PageHead sub="Current estate health, recent change, active impact, location and the next investigation step." />
      <QueryBoundary query={query} skeleton={<><SkeletonBlock height={128} label="Loading estate health" /><LoadingGrid count={6} height={96} /></>}>
        {(overview) => <>
          <EstateStatus overview={overview} accountLabel={selectedLabel} />
          <KpiStrip overview={overview} />
          <div className="xp-grid xp-grid--main">
            <Card title="Needs attention now" id="xp-attn" actions={<span className="xp-eyebrow">Worst first</span>}><AttentionFeed items={overview.attention} accountName={accountName} /></Card>
            <Changed accountName={accountName} />
          </div>
          <FleetWhere overview={overview} accountName={accountName} />
        </>}
      </QueryBoundary>
    </>
  );
};

export default OverviewTab;
