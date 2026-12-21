import React from 'react';
import { Link } from 'react-router-dom';
import { ArrowUpRight, Radar } from 'lucide-react';
import { Drawer, StatusPill, VisibilityBadge } from '../ui/ui';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulseContainerPath, xamPulseHostPath } from '../../../constants/xampulseTabs';
import { AGENT_LABEL, enableable, relationsOf, typeLabel } from '../../../utils/xampulse/infra';
import { isAzureHost } from '../../../utils/xampulse/hostIds';
import { formatAgo, formatDateTime, formatPct } from '../../../utils/xampulse/format';
import type { XpInfraResource, XpInfrastructure } from '../../../types/xampulse';

const SOURCE_LABEL = { AWS_METADATA: 'AWS metadata', AGENT: 'Agent telemetry', OBSERVED_TRAFFIC: 'Observed traffic' } as const;

/**
 * One resource: who it is, how XamPulse knows it and why, what telemetry exists and what is missing, what it is
 * related to (each relation with its evidence), and the next step to monitor it.
 */
export const InfraDetail: React.FC<{ x: XpInfrastructure; r: XpInfraResource; accountName: (id: number) => string;
  onSelect: (key: string) => void; onEnable: (ids: string[]) => void; onClose: () => void }> = ({ x, r, accountName, onSelect, onEnable, onClose }) => {
  const ctx = useViewContext();
  const related = relationsOf(x, r.key);
  const conns = (x.connections ?? []).filter((c) => c.clientKey === r.key || c.serverKey === r.key)
    .sort((a, b) => Number(b.active) - Number(a.active) || b.count - a.count);
  const host = r.parentKey ? x.resources.find((p) => p.key === r.parentKey && p.resourceType === 'EC2_INSTANCE') : undefined;
  const identity: [string, React.ReactNode][] = [
    ['Resource ID', <span className="xp-mono">{r.resourceId}</span>],
    ['Type', typeLabel(r)],
    ['Account', `${accountName(r.accountId)}${r.awsAccountId ? ` · ${r.awsAccountId}` : ''}`],
    ...(r.region ? [['Region', r.region] as [string, React.ReactNode]] : []),
    ...(r.availabilityZone ? [['Zone', r.availabilityZone] as [string, React.ReactNode]] : []),
    ...(r.vpcId ? [['VPC', <span className="xp-mono">{r.vpcId}</span>] as [string, React.ReactNode]] : []),
    ...(r.instanceType ? [['Size', r.instanceType] as [string, React.ReactNode]] : []),
    ...(r.awsState ? [[isAzureHost(r.resourceId) ? 'State (Azure)' : 'State (AWS)', r.awsState] as [string, React.ReactNode]] : []),
    ...(r.agentStatus ? [['Agent', AGENT_LABEL[r.agentStatus] ?? r.agentStatus] as [string, React.ReactNode]] : []),
    ...(r.lastSeen ? [['Last telemetry', `${formatAgo(r.lastSeen)} · ${formatDateTime(r.lastSeen)}`] as [string, React.ReactNode]] : []),
    ...(r.discoveredAt ? [['First discovered', formatDateTime(r.discoveredAt)] as [string, React.ReactNode]] : []),
    ['Known from', r.source === 'AGENT' ? 'XamPulse agent' : 'AWS inventory'],
    ...Object.entries(r.details ?? {}).map(([k, v]) => [k, v] as [string, React.ReactNode]),
  ];
  const tags = Object.entries(r.tags ?? {});
  return (
    <Drawer label={`${r.name} details`} onClose={onClose} title={<span className="xp-row" style={{ gap: 8, flexWrap: 'wrap' }}>{r.name}<VisibilityBadge v={r.visibility} /></span>}>
      <div className="xp-infra-detail">
        <p className="xp-infra-why">{r.why}</p>

        {r.visibility === 'MONITORED' && r.health
          ? <section aria-label="Health"><h3>Health</h3><div className="xp-row" style={{ gap: 10 }}><StatusPill health={r.health} />
              {r.cpuPct != null && <span>CPU {formatPct(r.cpuPct)}</span>}{r.memPct != null && <span>Memory {formatPct(r.memPct)}</span>}</div></section>
          : <section aria-label="Health"><h3>Health</h3><p className="xp-muted">Not known: XamPulse has no telemetry from this resource, so it is not shown as healthy or unhealthy.</p></section>}

        <section aria-label="Available telemetry">
          <h3>Available telemetry</h3>
          <ul className="xp-infra-list">{r.telemetry.map((t) => <li key={t} className="xp-infra-yes">{t}</li>)}</ul>
        </section>
        {r.missing.length > 0 && (
          <section aria-label="Missing telemetry">
            <h3>Missing telemetry</h3>
            <ul className="xp-infra-list">{r.missing.map((t) => <li key={t} className="xp-infra-no">{t}</li>)}</ul>
          </section>
        )}

        <section aria-label="Next step">
          {r.resourceType === 'EC2_INSTANCE' && r.visibility !== 'DISCOVERED' && r.visibility !== 'UNKNOWN' && r.agentStatus !== 'NOT_INSTALLED'
            && <Link className="xp-btn xp-btn--primary" to={ctx.link(xamPulseHostPath(r.resourceId, r.accountId))}>Open Host 360 <ArrowUpRight size={13} aria-hidden="true" /></Link>}
          {r.resourceType === 'CONTAINER' && host
            && <Link className="xp-btn xp-btn--primary" to={ctx.link(xamPulseContainerPath(host.resourceId, r.name, r.accountId))}>Open Container 360 <ArrowUpRight size={13} aria-hidden="true" /></Link>}
          {enableable(r) && <button type="button" className="xp-btn xp-btn--primary" onClick={() => onEnable([r.resourceId])}><Radar size={13} aria-hidden="true" /> Enable deep monitoring</button>}
          {r.resourceType === 'EC2_INSTANCE' && r.agentStatus === 'NOT_INSTALLED' && !enableable(r) && (
            <p className="xp-muted" style={{ margin: 0 }}>
              {r.awsState !== 'running' ? 'Start the instance to monitor it.'
                : 'Deep monitoring installs the agent through AWS Systems Manager, which does not report this instance online. Give it an instance profile with AmazonSSMManagedInstanceCore and a running SSM agent.'}
            </p>
          )}
        </section>

        <section aria-label="Related resources">
          <h3>Related resources</h3>
          {related.length === 0 ? <p className="xp-muted">No relationship is recorded for this resource in the AWS metadata or agent telemetry.</p> : (
            <ul className="xp-infra-rel">
              {related.map(({ rel, other, outgoing }) => (
                <li key={`${rel.from}-${rel.to}-${rel.kind}`}>
                  <button type="button" className="xp-linkbtn" onClick={() => onSelect(other.key)}>{other.name}</button>
                  <span className="xp-muted"> · {outgoing ? rel.kind : `${rel.kind} (from)`} · {typeLabel(other)}</span>
                  <VisibilityBadge v={other.visibility} />
                  <span className="xp-infra-src" title={rel.evidence}>{SOURCE_LABEL[rel.source]}</span>
                </li>
              ))}
            </ul>
          )}
        </section>

        <section aria-label="Dependencies">
          <h3>Dependencies</h3>
          {!x.observation.available ? <p className="xp-muted">{x.observation.note}</p>
            : !conns.length ? <p className="xp-muted">No connection to or from this resource was seen in the last 72 hours.</p> : (
              <ul className="xp-conn-list">
                {conns.map((c, i) => {
                  const outgoing = c.clientKey === r.key;
                  const otherKey = outgoing ? c.serverKey : c.clientKey;
                  const other = otherKey && otherKey !== r.key ? x.resources.find((e) => e.key === otherKey) : undefined;
                  const otherProcess = outgoing ? c.serverProcess : c.clientProcess;
                  const name = `${otherProcess ? `${otherProcess} on ` : ''}${otherKey === r.key ? 'this host' : outgoing ? c.serverLabel : c.clientLabel}`;
                  const mine = outgoing ? c.clientProcess : c.serverProcess;
                  return (
                    <li key={i} className={c.active ? 'xp-conn' : 'xp-conn xp-conn--idle'} title={c.evidence}>
                      <span className="xp-conn__arrow" aria-hidden="true">{outgoing ? '→' : '←'}</span>
                      <span className="xp-conn__body">
                        {other ? <button type="button" className="xp-linkbtn" onClick={() => onSelect(other.key)}>{name}</button> : <span>{name}</span>}
                        <span className="xp-mono"> :{c.port}</span>
                        <span className="xp-conn__meta">{[mine ? (outgoing ? `from ${mine}` : `to ${mine}`) : null, `${c.count} connection${c.count === 1 ? '' : 's'}`,
                          c.active ? 'now' : `idle, last seen ${formatAgo(c.lastSeen)}`].filter(Boolean).join(' · ')}</span>
                      </span>
                    </li>
                  );
                })}
              </ul>
            )}
        </section>

        <section aria-label="Identity">
          <h3>Identity</h3>
          <dl className="xp-infra-dl">{identity.map(([k, v]) => <React.Fragment key={k}><dt>{k}</dt><dd>{v}</dd></React.Fragment>)}</dl>
        </section>
        {tags.length > 0 && (
          <section aria-label="Tags">
            <h3>Tags</h3>
            <dl className="xp-infra-dl">{tags.map(([k, v]) => <React.Fragment key={k}><dt className="xp-mono">{k}</dt><dd className="xp-mono">{v}</dd></React.Fragment>)}</dl>
          </section>
        )}
      </div>
    </Drawer>
  );
};
