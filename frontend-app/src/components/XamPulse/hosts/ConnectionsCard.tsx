import React, { useState } from 'react';
import { Link } from 'react-router-dom';
import type { UseQueryResult } from '@tanstack/react-query';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpConnectionLink, XpConnections } from '../../../types/xampulse';
import { Card, ErrorState, SkeletonBlock } from '../ui/ui';
import { useViewContext } from '../../../hooks/xampulse/useViewContext';
import { xamPulseContainerPath, xamPulseHostPath } from '../../../constants/xampulseTabs';
import { formatAgo } from '../../../utils/xampulse/format';

/** Rows shown per list before "Show all". */
export const CONNECTIONS_SHOWN = 8;

export interface PeerLinks { host: string | null; container: string | null }

/**
 * Where the other end of a flow can be opened: a container on this host, or a monitored EC2 host (and its container)
 * in the same account. Anything else (an address, the Internet, an AWS service) is named but not linked.
 */
export function peerLinks(l: XpConnectionLink, instanceId: string, accountId: number): PeerLinks {
  if (l.sameHost) return { host: null, container: l.peerContainer ? xamPulseContainerPath(instanceId, l.peerContainer, accountId) : null };
  if (l.peerType === 'EC2_INSTANCE' && l.peerResourceId && l.peerAccountId != null) {
    return { host: xamPulseHostPath(l.peerResourceId, l.peerAccountId),
      container: l.peerContainer ? xamPulseContainerPath(l.peerResourceId, l.peerContainer, l.peerAccountId) : null };
  }
  return { host: null, container: null };
}

const Peer: React.FC<{ l: XpConnectionLink; instanceId: string; accountId: number }> = ({ l, instanceId, accountId }) => {
  const ctx = useViewContext();
  const to = peerLinks(l, instanceId, accountId);
  const where = l.sameHost ? 'this host' : l.peerLabel;
  const what = l.peerContainer ?? l.peerProcess ?? null;
  return (
    <span className="xp-flows__peer">
      {what && (to.container && l.peerContainer
        ? <Link className="xp-flows__what" to={ctx.link(to.container)}>{l.peerContainer}</Link>
        : <span className="xp-flows__what">{what}</span>)}
      {what && <span className="xp-muted"> on </span>}
      {to.host ? <Link to={ctx.link(to.host)}>{where}</Link> : <span className={what ? 'xp-muted' : 'xp-flows__what'}>{where}</span>}
      {l.peerContainer && l.peerProcess && <span className="xp-flows__sub xp-mono">{l.peerProcess}</span>}
    </span>
  );
};

/** This side of the flow: the process, and on the host view the container it runs in. */
const Own: React.FC<{ l: XpConnectionLink; instanceId: string; accountId: number }> = ({ l, instanceId, accountId }) => {
  const ctx = useViewContext();
  if (l.container) {
    return (
      <span className="xp-flows__peer">
        <Link className="xp-flows__what" to={ctx.link(xamPulseContainerPath(instanceId, l.container, accountId))}>{l.container}</Link>
        {l.process && <span className="xp-flows__sub xp-mono">{l.process}</span>}
      </span>
    );
  }
  return <span className="xp-mono">{l.process || '—'}</span>;
};

const Seen: React.FC<{ l: XpConnectionLink }> = ({ l }) => (
  l.active ? <span className="xp-flows__live"><span className="xp-dot" aria-hidden="true" />Now</span> : <span className="xp-muted">{formatAgo(l.lastSeen)}</span>
);

const List: React.FC<{ title: string; rows: XpConnectionLink[]; inbound: boolean; instanceId: string; accountId: number; ownLabel: string; empty: string }> = ({ title, rows, inbound, instanceId, accountId, ownLabel, empty }) => {
  const [all, setAll] = useState(false);
  const shown = all ? rows : rows.slice(0, CONNECTIONS_SHOWN);
  return (
    <div className="xp-flows__list">
      <h3 className="xp-depth-chart__title">{title} <span className="xp-muted" style={{ fontWeight: 400 }}>{rows.length > 0 ? rows.length.toLocaleString() : ''}</span></h3>
      {rows.length === 0 ? <p className="xp-muted" style={{ margin: '6px 0 0', fontSize: 12.5 }}>{empty}</p> : (
        <>
          <div className="xp-table-wrap">
            <table className="xp-table xp-table--compact xp-flows">
              <caption className="xp-sr">{title}</caption>
              <thead>
                <tr>
                  {inbound ? <th scope="col">From</th> : <th scope="col">{ownLabel}</th>}
                  {inbound ? <th scope="col">{ownLabel}</th> : <th scope="col">To</th>}
                  <th scope="col" className="xp-num">Port</th>
                  <th scope="col" className="xp-num" title="Connections open when the flow was last seen">Open</th>
                  <th scope="col" title="Now: seen in the last 15 minutes">Seen</th>
                </tr>
              </thead>
              <tbody>
                {shown.map((l) => (
                  <tr key={`${l.peerKey ?? l.peerLabel}|${l.peerProcess ?? ''}|${l.peerContainer ?? ''}|${l.process ?? ''}|${l.container ?? ''}|${l.port}`} title={l.evidence}>
                    <td>{inbound ? <Peer l={l} instanceId={instanceId} accountId={accountId} /> : <Own l={l} instanceId={instanceId} accountId={accountId} />}</td>
                    <td>{inbound ? <Own l={l} instanceId={instanceId} accountId={accountId} /> : <Peer l={l} instanceId={instanceId} accountId={accountId} />}</td>
                    <td className="xp-num xp-mono">{l.port}</td>
                    <td className="xp-num xp-mono">{l.count.toLocaleString()}</td>
                    <td><Seen l={l} /></td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {rows.length > CONNECTIONS_SHOWN && (
            <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" style={{ marginTop: 6 }} onClick={() => setAll((v) => !v)}>
              {all ? 'Show fewer' : `Show all ${rows.length.toLocaleString()}`}
            </button>
          )}
        </>
      )}
    </div>
  );
};

/**
 * "What does it depend on, and what depends on it?" Connections the agents saw in the last 72 hours, named the way the
 * Infrastructure page names them: what this host or container talks to, and what calls it. A host whose agent sends
 * no connections says so instead of showing empty lists.
 */
export const ConnectionsCard: React.FC<{ q: UseQueryResult<XpConnections, XpApiError>; instanceId: string; accountId: number; container?: string }> = ({ q, instanceId, accountId, container }) => {
  const ctx = useViewContext();
  const title = 'Talks to and called by';
  if (q.isLoading) return <SkeletonBlock height={120} label="Loading connections" />;
  if (q.error) return <Card title={title} id="xp-conns"><ErrorState compact error={q.error} onRetry={() => { void q.refetch(); }} /></Card>;
  const c = q.data;
  if (!c) return null;
  const infra = <Link className="xp-btn xp-btn--sm" to={ctx.link('/xampulse/infrastructure')}>Open the map</Link>;
  const silent = 'This host\'s agent sent no connections in the last 72 hours: they come with XamPulse agent 1.4.0 and later (container names with 1.4.1).';
  if (!c.reported && c.talksTo.length === 0 && c.calledBy.length === 0) {
    return (
      <Card title={title} id="xp-conns" actions={infra}>
        <p className="xp-muted" style={{ margin: 0, fontSize: 12.5 }}>{silent} No other agent saw a connection to it either.</p>
      </Card>
    );
  }
  const who = container ? 'this container' : 'this host';
  return (
    <Card title={title} id="xp-conns" actions={infra}>
      <p className="xp-muted" style={{ margin: '0 0 10px', fontSize: 12.5 }}>
        {c.reported ? 'Connections the agents saw in the last 72 hours.' : `${silent} Below is what other agents saw.`} Hover a row for what was seen and by which agent.
      </p>
      <div className="xp-flows__grid">
        <List title="Talks to" rows={c.talksTo} inbound={false} instanceId={instanceId} accountId={accountId} ownLabel={container ? 'Process' : 'From'}
          empty={c.reported ? `No connections from ${who} in the last 72 hours.` : 'Not measured: only this host\'s own agent sees where it connects.'} />
        <List title="Called by" rows={c.calledBy} inbound instanceId={instanceId} accountId={accountId} ownLabel={container ? 'Process' : 'To'}
          empty={c.reported ? `Nothing connected to ${who} in the last 72 hours.` : `No other agent saw a connection to ${who}.`} />
      </div>
    </Card>
  );
};

export default ConnectionsCard;
