import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import ServiceFlowMap from './ServiceFlowMap';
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

describe('ServiceFlowMap', () => {
  afterEach(cleanup);

  it('shows each node as a card with its own numbers, and lights up what a hovered card talks to', () => {
    const onSelect = vi.fn();
    const onSelectEdge = vi.fn();
    const { container } = render(<ServiceFlowMap overview={o} minutes={60} focus={null} onSelect={onSelect} onSelectEdge={onSelectEdge} />);
    expect(screen.getByText('Ingress / entry points')).toBeInTheDocument();
    expect(screen.getByText('Databases and queues')).toBeInTheDocument();
    const svc = screen.getByRole('button', { name: /^xamops-service: 14\/min · 0\.2% err · p95 159 ms$/ });
    expect(within(svc).getByText('java')).toBeInTheDocument();
    const aws = screen.getByRole('button', { name: /^AWS APIs \(31 services\): 1 service · 38\/min · 4\.0% failed$/ });
    expect(within(aws).getByText('AWS APIs')).toBeInTheDocument(); // the count is on the second line, not repeated
    expect(container.querySelectorAll('.xp-smap__line')).toHaveLength(3);
    expect(container.querySelectorAll('.xp-smap__hit')).toHaveLength(3);
    expect(container.querySelectorAll('.xp-smap__line--err')).toHaveLength(1); // 4% of the AWS calls failed
    expect(container.querySelector('.xp-smap__tag')).toBeNull(); // labels only for what is lit up

    const connection = screen.getByRole('button', { name: /^api-gateway calls xamops-service:/ });
    fireEvent.click(connection);
    expect(onSelectEdge).toHaveBeenCalledWith(expect.objectContaining({ from: 'svc:1:api-gateway', to: 'svc:1:xamops-service' }));
    fireEvent.keyDown(connection, { key: 'Enter' });
    expect(onSelectEdge).toHaveBeenCalledTimes(2);

    fireEvent.mouseEnter(screen.getByRole('button', { name: /^api-gateway: / }));
    expect(container.querySelectorAll('.xp-smap__tag')).toHaveLength(1);
    expect(container.querySelector('.xp-smap__tag text')?.textContent).toBe('15/min · 0.1% err');
    expect(container.querySelector('.xp-smap__tag title')?.textContent).toBe('15/min · 0.1% err · p95 140 ms'); // the whole of it on hover
    expect(screen.getByRole('button', { name: /^postgres: / }).className).toContain('xp-smap__dim');

    fireEvent.click(svc);
    expect(onSelect).toHaveBeenCalledWith(expect.objectContaining({ id: 'svc:1:xamops-service' }));
    expect(within(screen.getByRole('list', { name: 'Calls seen between services' })).getAllByRole('listitem')).toHaveLength(3);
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
    render(<ServiceFlowMap overview={named} minutes={60} focus={null} onSelect={vi.fn()} />);
    expect(screen.getByRole('button', { name: /^management\.azure\.com: 4\.150\.240\.10 · 0\.6\/min · 18% failed$/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^api\.upwind\.io: 2 addresses · 3\.4\/min · 98% failed$/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^9 other hosts: 2 hosts · / })).toBeInTheDocument();
  });
});
