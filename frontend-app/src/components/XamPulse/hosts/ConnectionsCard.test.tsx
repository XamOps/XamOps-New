import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { UseQueryResult } from '@tanstack/react-query';
import { CONNECTIONS_SHOWN, ConnectionsCard, peerLinks } from './ConnectionsCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpConnectionLink, XpConnections } from '../../../types/xampulse';

vi.mock('../../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ link: (p: string) => p }) }));

const link = (over: Partial<XpConnectionLink> = {}): XpConnectionLink => ({
  process: 'java', container: 'shop', peerLabel: 'api-01', peerKey: '7:EC2_INSTANCE:i-api', peerType: 'EC2_INSTANCE', peerResourceId: 'i-api', peerAccountId: 7,
  peerProcess: 'java', peerContainer: 'api', sameHost: false, port: 8080, count: 2, lastSeen: '2026-12-10T09:59:00Z', active: true,
  evidence: 'Seen by the agent on web-01: shop/java has 2 connections to api/java@api-01 on port 8080.', ...over,
});
const conns = (over: Partial<XpConnections> = {}): XpConnections => ({ instanceId: 'i-web', reported: true, asOf: '2026-12-10T10:00:00Z', talksTo: [], calledBy: [], ...over });
const q = (data: XpConnections): UseQueryResult<XpConnections, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpConnections, XpApiError>;
const show = (c: XpConnections, container?: string) => render(<MemoryRouter><ConnectionsCard q={q(c)} instanceId="i-web" accountId={7} container={container} /></MemoryRouter>);

describe('ConnectionsCard', () => {
  it('links the other end only to what can be opened: a container here, a monitored host and its container', () => {
    expect(peerLinks(link({ sameHost: true, peerContainer: 'cache', peerType: 'EC2_INSTANCE', peerResourceId: 'i-web' }), 'i-web', 7))
      .toEqual({ host: null, container: '/xampulse/containers/i-web/cache?xpAccount=7' });
    expect(peerLinks(link(), 'i-web', 7)).toEqual({ host: '/xampulse/hosts/i-api?xpAccount=7', container: '/xampulse/containers/i-api/api?xpAccount=7' });
    expect(peerLinks(link({ peerType: 'RDS_INSTANCE', peerResourceId: 'orders-db', peerContainer: null }), 'i-web', 7)).toEqual({ host: null, container: null });
    expect(peerLinks(link({ peerType: null, peerResourceId: null, peerAccountId: null, peerLabel: 'Internet', peerContainer: null }), 'i-web', 7)).toEqual({ host: null, container: null });
  });

  it('lists what the host talks to and what calls it, with the container on this side and the evidence on hover', () => {
    show(conns({
      talksTo: [link(), link({ sameHost: true, peerLabel: 'web-01', peerKey: '7:EC2_INSTANCE:i-web', peerResourceId: 'i-web', peerContainer: 'cache', peerProcess: 'redis-server', port: 6379, count: 4 })],
      calledBy: [link({ process: 'nginx', container: 'edge', peerLabel: 'Internet', peerKey: null, peerType: null, peerResourceId: null, peerAccountId: null, peerProcess: null, peerContainer: null, port: 443, active: false, lastSeen: new Date(Date.now() - 3 * 3_600_000).toISOString() })],
    }));
    const talks = screen.getByRole('table', { name: 'Talks to' });
    const [, api, cache] = within(talks).getAllByRole('row');
    expect(within(api).getByRole('link', { name: 'shop' })).toHaveAttribute('href', '/xampulse/containers/i-web/shop?xpAccount=7');
    expect(within(api).getByRole('link', { name: 'api' })).toHaveAttribute('href', '/xampulse/containers/i-api/api?xpAccount=7');
    expect(within(api).getByRole('link', { name: 'api-01' })).toHaveAttribute('href', '/xampulse/hosts/i-api?xpAccount=7');
    expect(api).toHaveAttribute('title', expect.stringContaining('Seen by the agent on web-01'));
    expect(api).toHaveTextContent('Now');
    expect(cache).toHaveTextContent('cache on this host');
    expect(cache).toHaveTextContent('redis-server');
    const called = screen.getByRole('table', { name: 'Called by' });
    const edge = within(called).getAllByRole('row')[1];
    expect(edge).toHaveTextContent('Internet');
    expect(within(edge).queryByRole('link', { name: 'Internet' })).toBeNull();
    expect(edge).toHaveTextContent('3h ago');
    expect(within(called).getByRole('columnheader', { name: 'From' })).toBeInTheDocument();
    expect(within(called).getByRole('columnheader', { name: 'To' })).toBeInTheDocument();
  });

  it('on a container page shows its processes, and long lists open on request', () => {
    const many = Array.from({ length: CONNECTIONS_SHOWN + 3 }, (_, i) => link({ container: null, peerLabel: `10.0.0.${i}`, peerType: null, peerResourceId: null, peerContainer: null, peerProcess: null, port: 5000 + i }));
    show(conns({ container: 'shop', talksTo: many }), 'shop');
    const talks = screen.getByRole('table', { name: 'Talks to' });
    expect(within(talks).getByRole('columnheader', { name: 'Process' })).toBeInTheDocument();
    expect(within(talks).getAllByRole('row')).toHaveLength(CONNECTIONS_SHOWN + 1);
    fireEvent.click(screen.getByRole('button', { name: `Show all ${CONNECTIONS_SHOWN + 3}` }));
    expect(within(talks).getAllByRole('row')).toHaveLength(CONNECTIONS_SHOWN + 4);
    expect(screen.getByText('Nothing connected to this container in the last 72 hours.')).toBeInTheDocument();
  });

  it('says when the host does not report connections, and still shows what other agents saw to it', () => {
    const { unmount } = show(conns({ reported: false }));
    expect(screen.getByText(/sent no connections in the last 72 hours: they come with XamPulse agent 1.4.0/)).toHaveTextContent('No other agent saw a connection to it either.');
    unmount();
    show(conns({ reported: false, calledBy: [link({ container: null, process: 'postgres' })] }));
    expect(screen.getByText('Not measured: only this host\'s own agent sees where it connects.')).toBeInTheDocument();
    expect(screen.getByText(/Below is what other agents saw/)).toBeInTheDocument();
    expect(screen.getByRole('table', { name: 'Called by' })).toHaveTextContent('postgres');
  });
});
