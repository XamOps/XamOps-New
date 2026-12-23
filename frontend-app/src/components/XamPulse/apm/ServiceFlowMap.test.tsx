import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import ServiceFlowMap, { fitParts, statsRoom } from './ServiceFlowMap';
import type { XpApmOverview } from '../../../types/xampulse';

const o: XpApmOverview = {
  services: [{ accountId: 1, service: 'xamops-service', calls: 840, errors: 2, errorPct: 0.24, perMinute: 14, p95Ms: 159, hosts: 1, sdk: 'beyla', language: 'java' },
    { accountId: 1, service: 'api-gateway', calls: 600, errors: 1, errorPct: 0.17, perMinute: 10, p95Ms: 140, hosts: 1, sdk: 'beyla' }],
  nodes: [
    { id: 'svc:1:api-gateway', label: 'api-gateway', kind: 'SERVICE', accountId: 1, service: 'api-gateway' },
    { id: 'svc:1:xamops-service', label: 'xamops-service', kind: 'SERVICE', accountId: 1, service: 'xamops-service' },
    { id: 'svc:1:postgres', label: 'postgres', kind: 'SERVICE', accountId: 1, service: 'postgres' },
    { id: 'aws:1', label: 'AWS APIs (31 services)', kind: 'EXTERNAL', accountId: 1, members: [{ label: 'ec2 · 18 regions', calls: 536, errors: 0 }] },
  ],
  edges: [
    { from: 'svc:1:api-gateway', to: 'svc:1:xamops-service', calls: 900, errors: 1, p95Ms: 140, measured: true },
    { from: 'svc:1:xamops-service', to: 'svc:1:postgres', calls: 7473, errors: 0, p95Ms: 38, measured: true },
    { from: 'svc:1:xamops-service', to: 'aws:1', calls: 2252, errors: 90, p95Ms: 300, measured: true },
  ],
  mapSampled: false, notes: [],
};
const pills = (c: HTMLElement) => Array.from(c.querySelectorAll('.xp-smap__pill text'), (t) => t.textContent);

describe('ServiceFlowMap', () => {
  afterEach(cleanup);

  it('shows services on the left and what they call on the right, each card with its own numbers', () => {
    const onSelect = vi.fn();
    const onSelectEdge = vi.fn();
    const { container } = render(<ServiceFlowMap overview={o} minutes={60} focus={null} onSelect={onSelect} onSelectEdge={onSelectEdge} />);
    expect(Array.from(container.querySelectorAll('.xp-smap__gl'), (g) => g.firstChild?.textContent)).toEqual(['Services', 'Databases and queues', 'AWS']);
    const svc = screen.getByRole('button', { name: /^xamops-service: 14\/min · p95 159 ms · 0\.2% failed$/ });
    expect(within(svc).getByText('java')).toBeInTheDocument();
    const aws = screen.getByRole('button', { name: /^AWS APIs \(31 services\): 1 service · 38\/min · 4\.0% failed$/ });
    expect(within(aws).getByText('AWS APIs')).toBeInTheDocument(); // the count is on the second line, not repeated
    expect(within(aws).getByText('4.0% failed').className).toBe('xp-smap__warn');
    expect(aws.className).toContain('xp-smap__card--warn');
    expect(container.querySelectorAll('.xp-smap__line:not(.xp-smap__line--stub)')).toHaveLength(3);
    // api-gateway takes requests that no traced caller sent: a dashed stub brings them in.
    expect(container.querySelectorAll('.xp-smap__line--stub')).toHaveLength(1);
    expect(container.querySelector('.xp-smap__line--stub title')?.textContent).toBe("api-gateway: 10/min from callers that aren't traced");
    expect(container.querySelectorAll('.xp-smap__hit')).toHaveLength(3);
    expect(container.querySelectorAll('.xp-smap__line--warn')).toHaveLength(1); // 4% of the AWS calls failed
    expect(container.querySelectorAll('.xp-smap__line--crit')).toHaveLength(0);
    expect(pills(container)).toEqual(['38/min · 4.0% failed']); // a failing line is labelled without hovering
    expect(container.querySelector('canvas.xp-smap__flow')).toBeInTheDocument();
    expect(within(screen.getByRole('list', { name: 'Calls seen between services' })).getAllByRole('listitem')).toHaveLength(3);

    fireEvent.click(svc);
    expect(onSelect).toHaveBeenCalledWith(expect.objectContaining({ id: 'svc:1:xamops-service' }));
  });

  it('names the worst failing connection above the map, and Show selects it', () => {
    const onSelectEdge = vi.fn();
    const { rerender } = render(<ServiceFlowMap overview={o} minutes={60} focus={null} onSelect={vi.fn()} onSelectEdge={onSelectEdge} />);
    expect(screen.getByText('1 connection has 1% or more of calls failing:')).toBeInTheDocument();
    expect(screen.getByText(/^xamops-service → AWS APIs \(31 services\),/)).toBeInTheDocument();
    expect(screen.getByText('4.0% of 38/min failed')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Show' }));
    expect(onSelectEdge).toHaveBeenCalledWith(expect.objectContaining({ from: 'svc:1:xamops-service', to: 'aws:1' }));
    // Already selected: Show does not toggle it off.
    rerender(<ServiceFlowMap overview={o} minutes={60} focus={null} edgeFocus="svc:1:xamops-service>aws:1" onSelect={vi.fn()} onSelectEdge={onSelectEdge} />);
    fireEvent.click(screen.getByRole('button', { name: 'Show' }));
    expect(onSelectEdge).toHaveBeenCalledTimes(1);

    const healthy: XpApmOverview = { ...o, edges: o.edges.map((e) => ({ ...e, errors: 0 })) };
    rerender(<ServiceFlowMap overview={healthy} minutes={60} focus={null} onSelect={vi.fn()} onSelectEdge={onSelectEdge} />);
    expect(screen.getByText('No connection has 1% or more of its calls failing.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Show' })).toBeNull();
  });

  it('lights up what a hovered card or line talks to, with labels on the lit lines', () => {
    const onSelectEdge = vi.fn();
    const { container } = render(<ServiceFlowMap overview={o} minutes={60} focus={null} onSelect={vi.fn()} onSelectEdge={onSelectEdge} />);
    fireEvent.mouseEnter(screen.getByRole('button', { name: /^api-gateway: / }));
    expect(pills(container)).toEqual(['15/min · 0.1%']); // a call between services: in the narrow gutter, the share alone
    expect(screen.getByRole('button', { name: /^postgres: / }).className).toContain('xp-smap__dim');
    expect(container.querySelectorAll('.xp-smap__line.xp-smap__dim')).toHaveLength(2);
    expect(container.querySelectorAll('.xp-smap__line--lit')).toHaveLength(1);
    fireEvent.mouseLeave(screen.getByRole('button', { name: /^api-gateway: / }));
    expect(container.querySelector('.xp-smap__dim')).toBeNull();

    const connection = screen.getByRole('button', { name: /^xamops-service calls postgres: 125\/min · p95 38 ms\. Open connected operations\.$/ });
    fireEvent.pointerEnter(connection);
    expect(pills(container)).toEqual(['125/min']);
    expect(screen.getByRole('button', { name: /^api-gateway: / }).className).toContain('xp-smap__dim');
    fireEvent.click(connection);
    expect(onSelectEdge).toHaveBeenCalledWith(expect.objectContaining({ from: 'svc:1:xamops-service', to: 'svc:1:postgres' }));
    fireEvent.keyDown(connection, { key: 'Enter' });
    expect(onSelectEdge).toHaveBeenCalledTimes(2);
  });

  it('names an API reached by IP after the DNS lookups, with the address it was reached at or how many', () => {
    const named: XpApmOverview = { ...o,
      nodes: [o.nodes[1],
        { id: 'ext:1:management.azure.com', label: 'management.azure.com', kind: 'EXTERNAL', accountId: 1, members: [{ label: '4.150.240.10', calls: 34, errors: 6 }] },
        { id: 'ext:1:api.upwind.io', label: 'api.upwind.io', kind: 'EXTERNAL', accountId: 1,
          members: [{ label: '3.213.224.246', calls: 120, errors: 120 }, { label: '2600:1f18::5', calls: 80, errors: 80 }, { label: 'api.upwind.io', calls: 5, errors: 0 }] },
        { id: 'ext-more:1', label: '9 other hosts', kind: 'EXTERNAL', accountId: 1, members: [{ label: 'a.example.com', calls: 1, errors: 0 }, { label: 'b.example.com', calls: 1, errors: 0 }] }],
      edges: [
        { from: 'svc:1:xamops-service', to: 'ext:1:management.azure.com', calls: 34, errors: 6, measured: true },
        { from: 'svc:1:xamops-service', to: 'ext:1:api.upwind.io', calls: 205, errors: 200, measured: true },
        { from: 'svc:1:xamops-service', to: 'ext-more:1', calls: 2, errors: 0, measured: true }] };
    const { container } = render(<ServiceFlowMap overview={named} minutes={60} focus={null} onSelect={vi.fn()} />);
    expect(screen.getByRole('button', { name: /^management\.azure\.com: 4\.150\.240\.10 · 0\.6\/min · 18% failed$/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^api\.upwind\.io: 2 addresses · 3\.4\/min · 98% failed$/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^9 other hosts: 2 hosts · / })).toBeInTheDocument();
    expect(container.querySelector('.xp-smap__gl em')?.textContent).toBe('1'); // services
    expect(Array.from(container.querySelectorAll('.xp-smap__gl'), (g) => g.textContent)).toContain('Remote hosts4 hosts');
    expect(container.querySelectorAll('.xp-smap__line--crit')).toHaveLength(2);
    expect(container.querySelector('.xp-smap__hit')).toBeNull(); // no connections to select without onSelectEdge
  });

  it('draws the loopback ports as rows of one card', () => {
    const onSelect = vi.fn();
    const lo: XpApmOverview = { ...o,
      nodes: [o.nodes[1], { id: 'ext:1:127.0.0.1:3000', label: '127.0.0.1:3000', kind: 'EXTERNAL', accountId: 1 },
        { id: 'ext:1:127.0.0.1:9090', label: '127.0.0.1:9090', kind: 'EXTERNAL', accountId: 1 }, o.nodes[2]],
      edges: [{ from: 'svc:1:xamops-service', to: 'ext:1:127.0.0.1:3000', calls: 120, errors: 12, measured: true },
        { from: 'svc:1:xamops-service', to: 'ext:1:127.0.0.1:9090', calls: 60, errors: 0, measured: true },
        { from: 'svc:1:xamops-service', to: 'svc:1:postgres', calls: 600, errors: 0, measured: true }] };
    const { container, rerender } = render(<ServiceFlowMap overview={lo} minutes={60} focus={null} onSelect={onSelect} />);
    expect(container.querySelectorAll('.xp-smap__box')).toHaveLength(1);
    const head = screen.getByRole('button', { name: /^Loopback, 2 ports on the caller's own host: 3\.0\/min · 6\.7% failed$/ });
    const row = screen.getByRole('button', { name: /^127\.0\.0\.1:3000: 2\.0\/min · 10% failed$/ });
    expect(within(row).getByText(':3000')).toBeInTheDocument();
    expect(row.className).toContain('xp-smap__row--crit');
    fireEvent.click(head);
    expect(onSelect).toHaveBeenCalledWith(expect.objectContaining({ id: 'lo:1' }));
    fireEvent.click(row);
    expect(onSelect).toHaveBeenLastCalledWith(expect.objectContaining({ id: 'ext:1:127.0.0.1:3000' }));
    // Selected, the loopback card lights its ports and their caller, and dims the rest.
    rerender(<ServiceFlowMap overview={lo} minutes={60} focus="lo:1" onSelect={onSelect} />);
    expect(screen.getByRole('button', { name: /^Loopback, / }).getAttribute('aria-pressed')).toBe('true');
    expect(row.className).not.toContain('xp-smap__dim');
    expect(screen.getByRole('button', { name: /^xamops-service: / }).className).not.toContain('xp-smap__dim');
    expect(screen.getByRole('button', { name: /^postgres: / }).className).toContain('xp-smap__dim');
  });

  it('finds a card by name, and Enter selects it', () => {
    const onSelect = vi.fn();
    render(<ServiceFlowMap overview={o} minutes={60} focus={null} onSelect={onSelect} />);
    const find = screen.getByRole('searchbox', { name: 'Find a service or host' });
    fireEvent.change(find, { target: { value: 'post' } });
    expect(screen.getByText('1 found')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^postgres: / }).className).toContain('xp-smap__card--found');
    expect(screen.getByRole('button', { name: /^api-gateway: / }).className).toContain('xp-smap__dim');
    fireEvent.keyDown(find, { key: 'Enter' });
    expect(onSelect).toHaveBeenCalledWith(expect.objectContaining({ id: 'svc:1:postgres' }));
    fireEvent.change(find, { target: { value: 'ec2' } }); // a member of the AWS card
    expect(screen.getByRole('button', { name: /^AWS APIs/ }).className).toContain('xp-smap__card--found');
    fireEvent.change(find, { target: { value: 'nothing-like-it' } });
    expect(screen.getByText('none')).toBeInTheDocument();
  });

  it('lists the same calls, caller by caller, and pauses the dots', () => {
    const onSelectEdge = vi.fn();
    const { container } = render(<ServiceFlowMap overview={o} minutes={60} focus={null} onSelect={vi.fn()} onSelectEdge={onSelectEdge} />);
    fireEvent.click(screen.getByRole('button', { name: 'Pause the moving dots' }));
    expect(screen.getByRole('button', { name: 'Play the moving dots' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'List' }));
    expect(container.querySelector('.xp-smap__canvas')).toBeNull();
    expect(screen.queryByRole('button', { name: /moving dots/ })).toBeNull();
    expect(screen.getByText("← 10/min from callers that aren't traced")).toBeInTheDocument();
    // 1 of the 900 calls failed: the caller's line says so, as the call rows do.
    const inLines = [...container.querySelectorAll('.xp-smap__lu')].map((el) => el.textContent);
    expect(inLines).toContain('← called by api-gateway, 15/min, 0.1% failed');
    const rows = screen.getAllByRole('button', { name: /^xamops-service calls / });
    expect(rows.map((r) => r.getAttribute('aria-label')?.split(':')[0])).toEqual(['xamops-service calls AWS APIs (31 services)', 'xamops-service calls postgres']); // failing first
    fireEvent.click(rows[0]);
    expect(onSelectEdge).toHaveBeenCalledWith(expect.objectContaining({ to: 'aws:1' }));
    fireEvent.change(screen.getByRole('searchbox', { name: 'Find a service or host' }), { target: { value: 'postgres' } });
    expect(screen.getAllByRole('button', { name: /^xamops-service calls / })).toHaveLength(1);
  });

  it('drops whole parts of a card\'s second line, the least useful first, rather than cutting one off part way', () => {
    expect(statsRoom(236)).toBe(26);
    const quiet = (room: number) => fitParts([{ text: '1,200/min' }, { text: 'p95 1.2 s', give: 2 }, { text: '0.4% failed', tone: 'quiet', give: 1 }], room).map((p) => p.text);
    expect(quiet(40)).toEqual(['1,200/min', 'p95 1.2 s', '0.4% failed']);
    expect(quiet(26)).toEqual(['1,200/min', 'p95 1.2 s']); // under 1% failed gives way first
    expect(quiet(10)).toEqual(['1,200/min']);
    const failing = (room: number) => fitParts([{ text: '1,200/min' }, { text: 'p95 1.2 s', give: 2 }, { text: '12% failed', tone: 'crit' }], room).map((p) => p.text);
    expect(failing(26)).toEqual(['1,200/min', '12% failed']); // a failing service keeps its share; p95 gives way
    expect(failing(5)).toEqual(['1,200/min', '12% failed']); // what never gives way stays
  });

  it('says what an entry point is on its card, and in words in the list', () => {
    const entry: XpApmOverview = { mapSampled: false, notes: [],
      services: [{ accountId: 1, service: 'billops-service', calls: 600, errors: 0, errorPct: 0, perMinute: 10, p95Ms: 90, hosts: 1 },
        { accountId: 1, service: 'media-ops-service', calls: 60, errors: 0, errorPct: 0, perMinute: 1, p95Ms: 90, hosts: 1 }],
      nodes: [
        { id: 'in:1:own:xamops-prod-alb', label: 'xamops-prod-alb', kind: 'ENTRY', accountId: 1, place: 'LOAD_BALANCER' },
        { id: 'in:1:unrecorded', label: 'Caller not recorded', kind: 'ENTRY', accountId: 1, place: 'UNRECORDED' },
        { id: 'in:1:queue:kafka', label: 'Messages from kafka', kind: 'ENTRY', accountId: 1, place: 'QUEUE' },
        { id: 'svc:1:billops-service', label: 'billops-service', kind: 'SERVICE', accountId: 1, service: 'billops-service' },
        { id: 'svc:1:media-ops-service', label: 'media-ops-service', kind: 'SERVICE', accountId: 1, service: 'media-ops-service' }],
      edges: [{ from: 'in:1:own:xamops-prod-alb', to: 'svc:1:billops-service', calls: 600, errors: 0, p95Ms: 90, measured: true },
        { from: 'in:1:unrecorded', to: 'svc:1:media-ops-service', calls: 30, errors: 0, p95Ms: 90, measured: true },
        { from: 'in:1:queue:kafka', to: 'svc:1:media-ops-service', calls: 30, errors: 0, p95Ms: 90, measured: true }],
    };
    const { container } = render(<ServiceFlowMap overview={entry} minutes={60} focus={null} onSelect={vi.fn()} />);
    const alb = screen.getByRole('button', { name: /^xamops-prod-alb: / });
    expect(alb.querySelector('.xp-smap__nm')?.textContent).toBe('xamops-prod-alb'); // the whole name: the kind is on the line below
    expect(alb.querySelector('.xp-smap__stats')?.textContent).toBe('load balancer · 10/min');
    fireEvent.click(screen.getByRole('button', { name: 'List' }));
    const inLines = [...container.querySelectorAll('.xp-smap__lu')].map((el) => el.textContent);
    expect(inLines).toEqual(expect.arrayContaining(['← from xamops-prod-alb (load balancer), 10/min', "← from callers the tracer didn't record, 0.5/min",
      '← messages from kafka, 0.5/min']));
  });
});

describe('a host outside the hosts in view', () => {
  it('shows the service it stands for, or how many, where other cards show their addresses', () => {
    const narrowed: XpApmOverview = {
      services: [{ accountId: 1, service: 'api', calls: 600, errors: 0, errorPct: 0, perMinute: 10, p95Ms: 90, hosts: 1 }],
      nodes: [
        { id: 'svc:1:api', label: 'api', kind: 'SERVICE', accountId: 1, service: 'api' },
        { id: 'in:1:host:i-b', label: 'web-box', kind: 'ENTRY', accountId: 1, place: 'NETWORK',
          members: [{ label: 'web', calls: 300, errors: 0 }, { label: 'cron', calls: 60, errors: 0 }] },
        { id: 'host:1:i-b', label: 'web-box', kind: 'EXTERNAL', accountId: 1, place: 'NETWORK', members: [{ label: 'billing', calls: 120, errors: 0 }] },
      ],
      edges: [
        { from: 'in:1:host:i-b', to: 'svc:1:api', calls: 360, errors: 0, p95Ms: 80, measured: true },
        { from: 'svc:1:api', to: 'host:1:i-b', calls: 120, errors: 0, p95Ms: 40, measured: true },
      ],
      mapSampled: false, notes: [],
    };
    render(<ServiceFlowMap overview={narrowed} minutes={60} focus={null} onSelect={() => undefined} />);
    expect(screen.getByRole('button', { name: 'web-box: 2 services · 6.0/min' })).toBeInTheDocument(); // called in: web and cron
    expect(screen.getByRole('button', { name: 'web-box: billing · 2.0/min' })).toBeInTheDocument(); // answered: billing
    expect(screen.queryByText(/addresses/)).toBeNull();
  });
});

