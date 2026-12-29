import React, { useEffect, useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { useLocation, useSearchParams } from 'react-router-dom';
import { inPageState } from '../../utils/inPageNavigation';
import { isXpDemo } from '../../api/xampulseApi';
import { xampulseSetupApi } from '../../api/xampulseSetupApi';
import { useViewContext } from '../../hooks/xampulse/useViewContext';
import { useAudit, useInstanceCandidates, useSetupOverview, useSources, useUsage, useXpAccounts, useXpStatus } from '../../hooks/xampulse/useXamPulseQueries';
import { QueryBoundary } from '../../components/XamPulse/ui/QueryBoundary';
import { Card, EmptyState, ErrorState, KpiTile, SkeletonBlock, StatusPill, friendlyError, PageHead } from '../../components/XamPulse/ui/ui';
import { OnboardingWizard, SnippetBlock } from '../../components/XamPulse/setup/OnboardingWizard';
import { AddEc2Flow } from '../../components/XamPulse/setup/AddEc2Flow';
import { ManageExistingEc2 } from '../../components/XamPulse/setup/ManageExistingEc2';
import { TrustPanel } from '../../components/XamPulse/setup/TrustPanel';
import { DisconnectDialog } from '../../components/XamPulse/setup/DisconnectDialog';
import { useIsXpAdmin } from '../../components/XamPulse/shell/useXamTabAccess';
import { UsagePanel } from './InsightsTab';
import { formatAgo, formatDateTime, formatPct } from '../../utils/xampulse/format';
import { TRACING } from '../../components/XamPulse/setup/tracing';
import type { XpCollectionLevel, XpInstanceCandidate, XpLogSource, XpSetupOverview, XpSetupPlanResponse } from '../../types/xampulse';
import { TraceSetupHelp } from '../../components/XamPulse/apm/TraceSetupHelp';
import { AzureSetup } from '../../components/XamPulse/setup/AzureSetup';
import { ChangeEventsCard } from '../../components/XamPulse/changes/ChangeEventsCard';
import { HostSecurityCard } from '../../components/XamPulse/setup/HostSecurityCard';
import { isAzureAccount, isAzureHost } from '../../utils/xampulse/hostIds';

type Sub = 'connect' | 'sources' | 'agents' | 'storage' | 'trust' | 'usage' | 'audit';
type ConnectAction = 'summary' | 'add' | 'manage' | 'reconnect';
const SUBS: [Sub, string][] = [['connect', 'Connect'], ['sources', 'Sources'], ['agents', 'Agents'], ['storage', 'Storage'], ['trust', 'Trust'], ['usage', 'Usage'], ['audit', 'Audit']];
/** Storage (the S3 archive) and Trust (the AWS role and stacks) are AWS-only: an Azure connection has neither yet. */
const AZURE_SUBS = SUBS.filter(([id]) => id !== 'storage' && id !== 'trust');
const AGENT_PILL = { ACTIVE: 'ok', PENDING: 'info', STALE: 'warn', REVOKED: 'crit', NONE: 'nodata' } as const;
const cloudFormationConsoleUrl = (region: string): string | undefined => /^[a-z]{2}(?:-gov)?-[a-z]+-\d$/.test(region)
  ? `https://${region}.console.aws.amazon.com/cloudformation/home?region=${encodeURIComponent(region)}#/stacks` : undefined;

const ConnectSummary: React.FC<{
  o: XpSetupOverview; onAdd: () => void; onManage: () => void; onReconnect: () => void; onDisconnect: () => void; admin: boolean;
}> = ({ o, onAdd, onManage, onReconnect, onDisconnect, admin }) => {
  const disconnected = o.state === 'DISCONNECTED';
  const blockedRegion = o.regions.find((region) => region.pendingTargetChange)
    ?? o.regions.find((region) => region.stackState === 'DEPLOYING')
    ?? o.regions.find((region) => region.stackState === 'FAILED');
  const addReason = disconnected ? 'Reconnect the account before adding EC2 instances.'
    : o.state === 'DEPLOYING' ? 'Wait for the account stack deployment to finish before adding EC2 instances.'
      : blockedRegion?.pendingTargetChange ? `Apply or restore the pending Manage change in ${blockedRegion.region} before adding EC2 instances.`
        : blockedRegion?.stackState === 'DEPLOYING' ? `Wait for the stack deployment in ${blockedRegion.region} to finish before adding EC2 instances.`
          : blockedRegion?.stackState === 'FAILED' ? `Repair or delete the failed existing stack in ${blockedRegion.region} before adding EC2 instances.` : undefined;
  const manageReason = disconnected ? 'Reconnect the account before managing targets.'
    : o.state === 'DEPLOYING' ? 'Wait for the account stack deployment to finish before managing targets.' : undefined;
  return <>
    <div className="xp-grid xp-grid--kpi">
      <KpiTile label="Account state" value={<StatusPill health={o.state === 'CONNECTED' ? 'OK' : o.state === 'DEGRADED' ? 'WARN' : 'NO_DATA'} label={o.state.replaceAll('_', ' ').toLowerCase()} />} hint={`${o.homeRegion ? `Home ${o.homeRegion} · ` : ''}last data ${formatAgo(o.lastDataAt)}`} />
      <KpiTile label="Discovered" value={o.instances.total} hint="EC2 instances" />
      <KpiTile label="SSM managed" value={o.instances.ssmManaged} hint="Eligible for managed setup" />
      <KpiTile label="In scope" value={o.instances.inScope} hint="Selected by targeting" />
      <KpiTile label="Enrolled" value={o.instances.enrolled} hint="Agent installed" />
      <KpiTile label="Reporting" status={o.instances.inScope === 0 ? 'NO_DATA' : o.instances.reporting < o.instances.inScope ? 'WARN' : 'OK'} value={o.instances.reporting} hint={o.instances.inScope === 0 ? 'No in-scope instances to measure' : `${formatPct(o.coveragePct)} coverage · ${o.instances.notCovered} not covered`} />
    </div>
    <Card title="Regions" id="xp-regions">
      <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">Regions</caption>
        <thead><tr><th scope="col">Region</th><th scope="col">Stack</th><th scope="col">Targeting</th><th scope="col" className="xp-num">Covered</th><th scope="col" className="xp-num">Reporting</th></tr></thead>
        <tbody>{o.regions.map((r) => <tr key={r.region}><td>{r.region}</td><td><StatusPill health={r.stackState === 'OK' ? 'OK' : r.stackState === 'FAILED' ? 'CRIT' : r.stackState === 'DEPLOYING' ? 'WARN' : 'NO_DATA'} label={r.stackState.toLowerCase()} />{r.pendingTargetChange && <span className="xp-cell-sub">Manage change pending</span>}</td><td>{r.targetMode.replace('_', ' ').toLowerCase()}{r.targetMode === 'TAG' && (r.targetInstanceIds?.length ?? 0) > 0 && <span className="xp-cell-sub">+ {r.targetInstanceIds!.length} by instance ID</span>}</td><td className="xp-num">{r.covered} / {r.candidateInstances}</td><td className="xp-num">{r.reporting}</td></tr>)}</tbody>
      </table></div>
    </Card>
    <div className="xp-row">
      {disconnected ? <button type="button" className="xp-btn xp-btn--primary" disabled={!admin} onClick={onReconnect} title={admin ? undefined : 'Only administrators can reconnect'}>Reconnect</button> : <>
        <button type="button" className="xp-btn xp-btn--primary" disabled={!admin || !!addReason} onClick={onAdd} title={!admin ? 'Only administrators can add EC2 instances' : addReason}>Add EC2</button>
        <button type="button" className="xp-btn" disabled={!admin || !!manageReason} onClick={onManage} title={!admin ? 'Only administrators can manage existing targets' : manageReason}>Manage existing</button>
      </>}
      <button type="button" className="xp-btn xp-btn--danger" disabled={!admin} onClick={onDisconnect} title={admin ? undefined : 'Only administrators can disconnect'}>Disconnect</button>
    </div>
    {addReason && <p className="xp-muted" role="note">{addReason}{blockedRegion?.stackState === 'FAILED' && cloudFormationConsoleUrl(blockedRegion.region) && <> <a href={cloudFormationConsoleUrl(blockedRegion.region)} target="_blank" rel="noopener noreferrer">Open the existing stack list.</a></>}</p>}
  </>;
};

/** Account switch for the eBPF tracer the install document adds to each covered Linux server. */
const AppTracingSwitch: React.FC<{ accountId: number; o: XpSetupOverview | undefined; admin: boolean }> = ({ accountId, o, admin }) => {
  const client = useQueryClient();
  const save = useMutation({
    mutationFn: (enabled: boolean) => xampulseSetupApi.setAppTracing(accountId, enabled),
    onSuccess: () => { void client.invalidateQueries({ queryKey: ['xp'] }); },
  });
  const connected = o !== undefined && o.state !== 'NOT_SET_UP' && o.state !== 'DISCONNECTED';
  const on = save.isPending ? save.variables : o?.appTracing !== false;
  return (
    <div className="xp-apm-auto" style={{ marginBottom: 12 }}>
      <label className="xp-row" style={{ gap: 8, alignItems: 'center' }}>
        <input type="checkbox" checked={on} disabled={!admin || !connected || save.isPending} onChange={(e) => save.mutate(e.target.checked)} />
        <strong>Trace apps automatically (eBPF)</strong>
        {connected && <StatusPill health={on ? 'OK' : 'NO_DATA'} label={on ? 'on' : 'off'} />}
      </label>
      <p className="xp-muted" style={{ margin: '6px 0 0' }}>
        Every Linux server XamPulse watches, picked by ID or by tag (Auto Scaling groups included), gets a tracer with the agent:
        requests between its programs, with method, route, status code, duration and SQL statement text. Request and response
        bodies are never read into XamPulse, and the redaction rules apply to every span. A change reaches each server within 30 minutes.
      </p>
      {!connected && <p className="xp-muted">Connect the account first.</p>}
      {connected && !admin && <p className="xp-muted">Only administrators can change this.</p>}
      {save.error && <p className="xp-err" role="alert">{friendlyError(save.error)}</p>}
    </div>
  );
};

/**
 * Connected traces: the tracer adds a W3C traceparent header to the plain-HTTP requests the account's services send, so
 * one request is followed from service to service. Off by default because it changes outgoing traffic; only where the
 * tracer runs and the server's kernel can do it (5.17 or later, Setup, Agents says when one cannot).
 */
const TraceHeadersSwitch: React.FC<{ accountId: number; o: XpSetupOverview | undefined; admin: boolean }> = ({ accountId, o, admin }) => {
  const client = useQueryClient();
  const save = useMutation({
    mutationFn: (enabled: boolean) => xampulseSetupApi.setTraceHeaders(accountId, enabled),
    onSuccess: () => { void client.invalidateQueries({ queryKey: ['xp'] }); },
  });
  const connected = o !== undefined && o.state !== 'NOT_SET_UP' && o.state !== 'DISCONNECTED';
  const tracing = o?.appTracing !== false;
  const on = save.isPending ? save.variables : o?.traceHeaders === true;
  return (
    <div className="xp-apm-auto" style={{ marginBottom: 12 }}>
      <label className="xp-row" style={{ gap: 8, alignItems: 'center' }}>
        <input type="checkbox" checked={on && tracing} disabled={!admin || !connected || !tracing || save.isPending} onChange={(e) => save.mutate(e.target.checked)} />
        <strong>Connect traces across services</strong>
        {connected && <StatusPill health={on && tracing ? 'OK' : 'NO_DATA'} label={on && tracing ? 'on' : 'off'} />}
      </label>
      <p className="xp-muted" style={{ margin: '6px 0 0' }}>
        Follows one request from service to service (for example api-gateway, then xamops-service, then its SQL) as a single trace.
        To do that the tracer adds a standard W3C <span className="xp-mono">traceparent</span> header to the plain-HTTP requests your
        services send to each other; HTTPS is left as it is. Needs Linux 5.17 or later on the server; Setup, Agents says where a
        server cannot. A change reaches each server within 30 minutes and restarts only the tracer.
      </p>
      {connected && !tracing && <p className="xp-muted">Turn on application tracing first.</p>}
      {connected && !admin && <p className="xp-muted">Only administrators can change this.</p>}
      {save.error && <p className="xp-err" role="alert">{friendlyError(save.error)}</p>}
    </div>
  );
};

/** What a source collects, for the kinds that have no paths of their own to show. */
const KIND_HINT: Partial<Record<XpLogSource['kind'], string>> = {
  SYSTEM: 'System logs and journald',
  DOCKER: 'Docker container logs and container metrics',
};

/**
 * The sources as the agent applies them: with nothing saved it collects SYSTEM (AgentConfigService), and the Docker
 * row is always offered. Only the EC2 wizard saves a Docker row (ticked or not); an Azure subscription, or an EC2
 * account planned without the wizard's sources, has none, and nothing else here could add one.
 */
function withOfferedSources(saved: XpLogSource[]): XpLogSource[] {
  const list = saved.length === 0 ? [{ kind: 'SYSTEM' as const, paths: [], enabled: true, redaction: [] }] : saved;
  return list.some((s) => s.kind === 'DOCKER') ? list : [...list, { kind: 'DOCKER', paths: [], enabled: false, redaction: [] }];
}

const SourcesView: React.FC<{ accountId: number; admin: boolean }> = ({ accountId, admin }) => {
  const q = useSources(accountId, admin);
  const client = useQueryClient();
  const [draft, setDraft] = useState<XpLogSource[] | null>(null);
  const [path, setPath] = useState('');
  const save = useMutation({ mutationFn: (s: XpLogSource[]) => xampulseSetupApi.saveSources(accountId, s), onSuccess: () => { setDraft(null); void client.invalidateQueries({ queryKey: ['xp'] }); } });
  if (!admin) return <Card><EmptyState title="Log source configuration is administrator-only" body="Only administrators can read or change source paths and redaction rules." /></Card>;
  return (
    <QueryBoundary query={q} skeleton={<SkeletonBlock height={200} />}>
      {(sources) => {
        const list = draft ?? withOfferedSources(sources);
        return (
          <Card title="Log sources" id="xp-src" actions={draft && <button type="button" className="xp-btn xp-btn--primary" disabled={save.isPending} onClick={() => save.mutate(draft)}>Save changes</button>}>
            <p className="xp-muted" style={{ marginTop: 0 }}>Only these paths are read. Sensitive values such as tokens and card numbers are masked before storage.</p>
            <ul style={{ listStyle: 'none', margin: 0, padding: 0, display: 'grid', gap: 8 }}>
              {list.map((s, i) => (
                <li key={`${s.kind}-${i}`} className="xp-lane xp-row">
                  <input type="checkbox" aria-label={`Enable ${s.kind} source${s.paths.length ? ` ${s.paths.join(', ')}` : ''}`} checked={s.enabled} disabled={!admin} onChange={(e) => setDraft(list.map((x, j) => (j === i ? { ...x, enabled: e.target.checked } : x)))} />
                  <strong>{s.kind}</strong>{s.paths.length ? <span className="xp-mono">{s.paths.join(', ')}</span> : KIND_HINT[s.kind] && <span className="xp-muted">{KIND_HINT[s.kind]}</span>}{s.parser && <span className="xp-pill xp-pill--info">{s.parser}</span>}{s.redaction && <span className="xp-status-line">{s.redaction.length} redaction rule{s.redaction.length === 1 ? '' : 's'}</span>}
                </li>
              ))}
            </ul>
            {admin && (
              <div className="xp-row" style={{ marginTop: 12 }}>
                <label className="xp-sr" htmlFor="src-path">Log path</label>
                <input id="src-path" className="xp-input xp-input--mono" placeholder="/var/log/myapp/*.log" value={path} onChange={(e) => setPath(e.target.value)} style={{ minWidth: 280 }} />
                <button type="button" className="xp-btn" disabled={!/^\/[\w./*-]+$/.test(path)} onClick={() => { setDraft([...list, { kind: 'CUSTOM', paths: [path], enabled: true }]); setPath(''); }}>Add path</button>
              </div>
            )}
            {!admin && <p className="xp-muted">Only administrators can change sources.</p>}
            {save.error && <p className="xp-err" role="alert">{friendlyError(save.error)}</p>}
          </Card>
        );
      }}
    </QueryBoundary>
  );
};

/**
 * What each collection level collects, as the agent's collector config does it (xamops-agent config_render.go: T0
 * host metrics every 60 s; T1 every 30 s with per-CPU, containers, logs and the trace receiver, processes above 0.5%
 * CPU or 1% memory; T2 the same with every process).
 */
const LEVELS: { id: XpCollectionLevel; label: string; short: string; collects: string; use: string }[] = [
  { id: 'T0', label: 'T0 · health only', short: 'Health every 60 s. No logs, containers or APM.',
    collects: 'Server health every 60 seconds: CPU, load, memory, swap, disk space, disk reads and writes, network, number of processes, and EC2 details.',
    use: 'Servers where knowing they are up and healthy is enough, at the lowest cost. No logs, container figures or application tracing.' },
  { id: 'T1', label: 'T1 · metrics and logs', short: 'Health every 30 s, logs, containers and APM.',
    collects: 'Everything in T0 every 30 seconds, plus per-CPU figures, Docker containers, logs (system logs, journald, Docker containers and your own paths from Sources), application tracing (APM), and the processes using at least 0.5% CPU or 1% memory.',
    use: 'Most servers. This is the default.' },
  { id: 'T2', label: 'T2 · adds processes', short: 'Everything in T1, plus every process.',
    collects: 'Everything in T1, with every process on the server, idle ones included.',
    use: 'Looking into one server where you need the full process list. It sends more data, so it costs more.' },
];

/** A level can be set only for a server with an agent: the server refuses it otherwise (no agent, or disconnected). */
const hasAgent = (i: XpInstanceCandidate): boolean =>
  i.agent.status !== 'REVOKED' && (i.agent.status !== 'NONE' || i.agent.lastSeenAt != null);

const LevelsHelp: React.FC = () => (
  <details className="xp-levels-help">
    <summary>What each collection level collects</summary>
    <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">Collection levels</caption>
      <thead><tr><th scope="col">Level</th><th scope="col">What it collects</th><th scope="col">Use it for</th></tr></thead>
      <tbody>{LEVELS.map((l) => <tr key={l.id}><th scope="row">{l.label}</th><td>{l.collects}</td><td>{l.use}</td></tr>)}</tbody>
    </table></div>
    <p className="xp-muted">A change reaches the server within 30 seconds; nothing is installed or restarted by hand. Choosing T0 also removes
      application tracing from that server within 30 minutes, and choosing T1 or T2 again brings it back.</p>
  </details>
);

const AgentsView: React.FC<{ accountId: number; admin: boolean }> = ({ accountId, admin }) => {
  const q = useInstanceCandidates(accountId);
  const client = useQueryClient();
  const [term, setTerm] = useState('');
  // T0 stops logs and application tracing on that server: asked once, in the row, before it is sent.
  const [confirmT0, setConfirmT0] = useState<string | null>(null);
  const level = useMutation({
    mutationFn: ({ id, lvl }: { id: string; lvl: XpCollectionLevel }) => xampulseSetupApi.setCollection(accountId, id, { enabled: true, level: lvl }),
    onSuccess: () => { void client.invalidateQueries({ queryKey: ['xp'] }); },
  });
  const choose = (i: XpInstanceCandidate, lvl: XpCollectionLevel) => {
    if (lvl === 'T0' && i.collectionLevel !== 'T0') {
      setConfirmT0(i.instanceId);
    } else {
      level.mutate({ id: i.instanceId, lvl });
    }
  };
  return (
    <QueryBoundary query={q} skeleton={<SkeletonBlock height={240} />}>
      {(page) => {
        const items = page.items.filter((item) => !term || `${item.name} ${item.instanceId} ${item.region} ${item.platform ?? ''}`.toLowerCase().includes(term.toLowerCase()));
        return <><div className="xp-row" style={{ marginBottom: 10 }}><label className="xp-sr" htmlFor="xp-agent-search">Search agents</label><input id="xp-agent-search" className="xp-input" value={term} onChange={(event) => setTerm(event.target.value)} placeholder="Search instance, region or platform" /><span className="xp-status-line">{items.length} of {page.total} shown</span></div>
        <LevelsHelp />
        {level.error && <p className="xp-err" role="alert">{friendlyError(level.error)}</p>}
        <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">Agents by instance</caption>
          <thead><tr><th scope="col">Instance</th><th scope="col">Scope and eligibility</th><th scope="col">Agent</th><th scope="col">Version</th><th scope="col">Last seen</th><th scope="col">Tracing</th><th scope="col">Collection level</th></tr></thead>
          <tbody>{items.map((i) => {
            const current = LEVELS.find((l) => l.id === i.collectionLevel);
            const justSaved = level.isSuccess && level.variables?.id === i.instanceId;
            return (
              <tr key={i.instanceId}>
                <td><span className="xp-cell-name">{i.name}</span><span className="xp-cell-sub">{i.instanceId} · {i.region} · {i.platform ?? 'platform unknown'}</span></td>
                <td>{i.inScope ? 'In scope' : 'Out of scope'}<span className="xp-cell-sub">{isAzureHost(i.instanceId) ? 'Azure VM' : i.ssmManaged === true ? 'SSM managed' : i.ssmManaged === false ? 'Not SSM managed' : 'SSM status unknown'}</span></td>
                <td><span className={`xp-pill xp-pill--${AGENT_PILL[i.agent.status]}`}>{i.agent.status.toLowerCase()}</span></td>
                <td>{i.agent.version ?? '—'}{i.agent.install?.result === 'failed' && <span className="xp-cell-sub xp-install-failed">Last install failed: {i.agent.install.detail ?? (isAzureHost(i.instanceId) ? 'see the installer\'s output on the VM' : 'see the install document\'s output')}</span>}</td>
                <td>{formatAgo(i.agent.lastSeenAt)}</td>
                <td>{i.agent.tracing ? (
                  <><span className={`xp-pill xp-pill--${TRACING[i.agent.tracing.state]?.tone ?? 'nodata'}`}>{TRACING[i.agent.tracing.state]?.label ?? i.agent.tracing.state}</span>
                    {i.agent.tracing.reason && <span className="xp-cell-sub xp-level-note">{i.agent.tracing.reason}</span>}</>
                ) : hasAgent(i) ? <span className="xp-muted">{'—'}<span className="xp-cell-sub">Not reported yet</span></span> : <span className="xp-muted">{'—'}</span>}</td>
                <td>
                  {!hasAgent(i) ? (
                    <span className="xp-muted">{'—'}<span className="xp-cell-sub">Set once an agent reports</span></span>
                  ) : confirmT0 === i.instanceId ? (
                    <div className="xp-level-confirm" role="group" aria-label={`Switch ${i.name} to health only`}>
                      <span>Health only stops logs and application tracing on this server.</span>
                      <span className="xp-row">
                        <button type="button" className="xp-btn xp-btn--sm" onClick={() => { setConfirmT0(null); level.mutate({ id: i.instanceId, lvl: 'T0' }); }}>Switch to T0</button>
                        <button type="button" className="xp-btn xp-btn--sm xp-btn--ghost" onClick={() => setConfirmT0(null)}>Cancel</button>
                      </span>
                    </div>
                  ) : (
                    <>
                      <label className="xp-sr" htmlFor={`lvl-${i.instanceId}`}>Collection level for {i.name}</label>
                      <select id={`lvl-${i.instanceId}`} className="xp-select" value={i.collectionLevel} disabled={!admin || level.isPending}
                        title={admin ? current?.collects : 'Only administrators can change the collection level.'}
                        onChange={(e) => choose(i, e.target.value as XpCollectionLevel)}>
                        {LEVELS.map((l) => <option key={l.id} value={l.id}>{l.label}</option>)}
                      </select>
                      <span className="xp-cell-sub xp-level-note xp-cell-clip" title={justSaved ? 'Saved. The server applies it within 30 seconds.' : current?.short}>{justSaved ? 'Saved. The server applies it within 30 seconds.' : current?.short}</span>
                    </>
                  )}
                </td>
              </tr>
            );
          })}</tbody>
        </table></div></>;
      }}
    </QueryBoundary>
  );
};

const StorageView: React.FC<{ o: XpSetupOverview; plan: XpSetupPlanResponse | null }> = ({ o, plan }) => (
  <>
    <Card title="Where your logs live" id="xp-store">
      <div className="xp-grid xp-grid--2">
        <div className="xp-lane"><strong>Recent (fast search)</strong><p className="xp-muted" style={{ margin: '6px 0 0' }}>Stored by XamPulse so searches are quick. The window is set in your retention choice and shown on the Trust tab.</p></div>
        <div className="xp-lane"><strong>Archive (your S3 bucket)</strong><p className="xp-muted" style={{ margin: '6px 0 0' }}>{o.bucket ? <>Older logs are written to <span className="xp-mono">{o.bucket.name}</span> in {o.bucket.region}. You own the data and the AWS bill for it.</> : 'No archive bucket is configured yet. Finish setup on the Connect tab.'}</p></div>
      </div>
      <div className={`xp-banner xp-banner--${o.archive?.state === 'OK' ? 'ok' : o.archive?.state === 'FAILING' ? 'crit' : 'info'}`} style={{ marginTop: 12 }}>
        <strong>Archive writer: {o.archive?.state?.toLowerCase() ?? 'status unavailable'}.</strong>{' '}
        {o.archive?.state === 'OK' ? `Last successful watermark ${formatAgo(o.archive.watermark)}.` : o.archive?.state === 'FAILING' ? `${o.archive.failures} failure${o.archive.failures === 1 ? '' : 's'}${o.archive.lastError ? ` · ${o.archive.lastError}` : ''}${o.archive.watermark ? ` · last success ${formatAgo(o.archive.watermark)}` : ''}.` : 'Archive storage is off or not configured.'}
      </div>
    </Card>
    {o.bucket?.mode === 'EXISTING' && (
      <Card title="Managed by you" id="xp-managed">
        <p className="xp-muted" style={{ marginTop: 0 }}>Because this is your own bucket, XamPulse does not change its policy or lifecycle. Keep these in place:</p>
        {plan?.preview.customerSnippets ? <SnippetBlock title="Lifecycle rules" text={plan.preview.customerSnippets.lifecycleJson} /> : <p className="xp-muted">Run the Connect step again to see the lifecycle JSON for your retention choice.</p>}
      </Card>
    )}
  </>
);

const AuditView: React.FC<{ accountId: number; admin: boolean }> = ({ accountId, admin }) => {
  const [pageNumber, setPageNumber] = useState(0);
  const q = useAudit(accountId, admin, pageNumber);
  if (!admin) return <Card><p className="xp-muted" style={{ margin: 0 }}>The audit log is visible to administrators.</p></Card>;
  return (
    <QueryBoundary query={q} skeleton={<SkeletonBlock height={200} />}>
      {(page) => page.items.length === 0 ? <Card><EmptyState title="No audit entries yet" body="Changes to sources, agents and alert rules are recorded here." /></Card> : <>
        <div className="xp-table-wrap"><table className="xp-table"><caption className="xp-sr">Audit log</caption>
          <thead><tr><th scope="col">When</th><th scope="col">Action</th><th scope="col">Target</th><th scope="col">User</th><th scope="col">Account</th><th scope="col">IP</th></tr></thead>
          <tbody>{page.items.map((a) => <tr key={`${a.ts}-${a.action}`}><td>{formatDateTime(a.ts)}</td><td>{a.action}</td><td>{a.target ?? '—'}</td><td>{a.userId}</td><td>{a.accountId ?? '—'}</td><td className="xp-mono">{a.ip ?? '—'}</td></tr>)}</tbody>
        </table></div>
        <nav className="xp-pagination" aria-label="Audit pages"><button type="button" className="xp-btn" disabled={page.page === 0} onClick={() => setPageNumber(page.page - 1)}>Previous</button><span>Page {page.page + 1} of {Math.max(1, Math.ceil(page.total / page.size))} · {page.total} entries</span><button type="button" className="xp-btn" disabled={(page.page + 1) * page.size >= page.total} onClick={() => setPageNumber(page.page + 1)}>Next</button></nav>
      </>}
    </QueryBoundary>
  );
};

const SetupTab: React.FC = () => {
  const ctx = useViewContext();
  const admin = useIsXpAdmin();
  const accounts = useXpAccounts();
  const account = accounts.data?.find((a) => a.cloudAccountId === ctx.effectiveAccountIds[0]);
  const setup = useSetupOverview(account?.cloudAccountId);
  const client = useQueryClient();
  const [params, setParams] = useSearchParams();
  const location = useLocation();
  const requested = params.get('view');
  const azure = isAzureAccount(account);
  const subs = azure ? AZURE_SUBS : SUBS;
  const sub: Sub = subs.some(([id]) => id === requested) ? requested as Sub : 'connect';
  const selectSub = (next: Sub) => setParams((current) => {
    const copy = new URLSearchParams(current);
    copy.set('view', next);
    return copy;
  }, { replace: true, state: inPageState(location) }); // stays mounted: see utils/inPageNavigation
  // Infrastructure "Enable deep monitoring" links here with ?enable=i-1,i-2. Existing setups use the additive flow;
  // first-time setup still passes the same IDs into the full onboarding wizard.
  const enableParam = params.get('enable') ?? '';
  const enableIds = useMemo(() => Array.from(new Set(enableParam.split(',').map((v) => v.trim()).filter((v) => /^i-[0-9a-f]{8,17}$/.test(v)))), [enableParam]);
  const enableKey = enableIds.join(',');
  const [connectAction, setConnectAction] = useState<ConnectAction>(enableIds.length > 0 ? 'add' : 'summary');
  useEffect(() => { if (enableKey) setConnectAction('add'); }, [enableKey]);
  const [disconnecting, setDisconnecting] = useState(false);
  const [plan, setPlan] = useState<XpSetupPlanResponse | null>(null);
  const status = useXpStatus();
  const seed = useMutation({ mutationFn: (id: number) => xampulseSetupApi.seedDemo(id), onSuccess: () => { void client.invalidateQueries({ queryKey: ['xp'] }); } });
  const usage = useUsage(sub === 'usage' ? account?.cloudAccountId : undefined);
  if (!account) return <EmptyState title="Pick an account" body={`Choose ${status.data?.azure ? 'an AWS account or Azure subscription' : 'an AWS account'} in the bar above.`} />;
  const firstTimeSetup = setup.data !== undefined && (setup.data.state === 'NOT_SET_UP' || setup.data.state === 'PLANNED');
  const disconnected = setup.data?.state === 'DISCONNECTED';
  const additiveState = setup.data !== undefined && (setup.data.state === 'CONNECTED' || setup.data.state === 'DEGRADED' || setup.data.state === 'VERIFYING');
  const addBlockedByRegion = setup.data?.regions.some((region) => region.pendingTargetChange
    || region.stackState === 'DEPLOYING' || region.stackState === 'FAILED') === true;
  const addAllowed = additiveState && !addBlockedByRegion;
  const visibleAction: ConnectAction = !admin ? 'summary'
    : connectAction === 'add' && addAllowed ? 'add'
      : connectAction === 'manage' && additiveState ? 'manage'
        : connectAction === 'reconnect' && disconnected ? 'reconnect' : 'summary';
  const closeTargetFlow = () => {
    setConnectAction('summary');
    setParams((current) => {
      const copy = new URLSearchParams(current);
      copy.delete('enable');
      return copy;
    }, { replace: true, state: inPageState(location) });
    void client.invalidateQueries({ queryKey: ['xp'] });
  };

  return (
    <>
      <PageHead sub={azure ? 'Choose the Azure VMs XamPulse watches, install the agent, and choose what is collected.'
        : 'Connect AWS accounts, choose what is collected, and decide where logs live and for how long.'}
        extra={<div className="xp-seg" role="group" aria-label="Setup sections">{subs.map(([id, label]) => <button key={id} type="button" aria-pressed={sub === id} onClick={() => selectSub(id)}>{label}</button>)}</div>} />
      {isXpDemo() && <div className="xp-banner" role="note">DEMO: this account shows generated sample data. Deploy links do not create anything.</div>}
      {sub === 'connect' && !azure && firstTimeSetup && admin && status.data?.demoAvailable && !isXpDemo() && (
        <div className="xp-banner" role="note">
          <strong>Just exploring?</strong> Load clearly labelled sample data into this account to see XamPulse with six demo hosts. Remove it any time.{' '}
          <button type="button" className="xp-btn" disabled={seed.isPending} onClick={() => seed.mutate(account.cloudAccountId)}>{seed.isPending ? 'Loading' : 'Load demo data'}</button>
          {seed.error && <span className="xp-err" role="alert"> {friendlyError(seed.error)}</span>}
        </div>
      )}
      {sub === 'connect' && azure && <AzureSetup key={account.cloudAccountId} account={account} admin={admin} onDisconnect={() => setDisconnecting(true)} />}
      {sub === 'connect' && !azure && (setup.isLoading ? <SkeletonBlock height={300} /> : setup.error ? <ErrorState error={setup.error} onRetry={() => { void setup.refetch(); }} /> : firstTimeSetup || visibleAction === 'reconnect'
        ? <OnboardingWizard account={account} onPlanned={setPlan} preselect={enableIds} onConnected={() => { void client.invalidateQueries({ queryKey: ['xp'] }); }} />
        : setup.data && visibleAction === 'add'
          ? <AddEc2Flow key={account.cloudAccountId} accountId={account.cloudAccountId} overview={setup.data} preselect={enableIds} onClose={closeTargetFlow} />
          : setup.data && visibleAction === 'manage'
            ? <ManageExistingEc2 key={account.cloudAccountId} accountId={account.cloudAccountId} overview={setup.data} onClose={closeTargetFlow} />
            : setup.data && <ConnectSummary o={setup.data} admin={admin} onAdd={() => setConnectAction('add')} onManage={() => setConnectAction('manage')} onReconnect={() => setConnectAction('reconnect')} onDisconnect={() => setDisconnecting(true)} />)}
      {sub === 'sources' && (
        <>
          <SourcesView accountId={account.cloudAccountId} admin={admin} />
          <Card title="Application traces (APM)" id="xp-traces">
            <AppTracingSwitch accountId={account.cloudAccountId} o={setup.data} admin={admin} />
            <TraceHeadersSwitch accountId={account.cloudAccountId} o={setup.data} admin={admin} />
            <TraceSetupHelp />
          </Card>
          <ChangeEventsCard accountId={account.cloudAccountId} admin={admin} />
          <HostSecurityCard accountId={account.cloudAccountId} admin={admin} />
        </>
      )}
      {sub === 'agents' && <AgentsView accountId={account.cloudAccountId} admin={admin} />}
      {sub === 'storage' && (setup.data ? <StorageView o={setup.data} plan={plan} /> : <SkeletonBlock height={200} />)}
      {sub === 'trust' && <TrustPanel accountId={account.cloudAccountId} />}
      {sub === 'usage' && <Card title="Usage" id="xp-use"><QueryBoundary query={usage} skeleton={<SkeletonBlock height={200} />}>{(u) => <UsagePanel u={u} />}</QueryBoundary></Card>}
      {sub === 'audit' && <AuditView accountId={account.cloudAccountId} admin={admin} />}
      {disconnecting && <DisconnectDialog accountId={account.cloudAccountId} onClose={() => setDisconnecting(false)} onDone={() => { void client.invalidateQueries({ queryKey: ['xp'] }); }} />}
    </>
  );
};

export default SetupTab;
