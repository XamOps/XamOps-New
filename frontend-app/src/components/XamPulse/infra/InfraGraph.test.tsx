import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, render, screen } from '@testing-library/react';
import InfraGraph, { trafficFlowLayout } from './InfraGraph';
import { layerModel, tierGraph, TIER_IDS } from '../../../utils/xampulse/layers';
import { demoRequest } from '../../../demo/xampulseDemo';
import type { XpInfrastructure } from '../../../types/xampulse';

const demo = () => demoRequest<XpInfrastructure>('GET', '/infrastructure');
afterEach(cleanup);

describe('infrastructure traffic flow layout', () => {
  it('lays out every tier as finite cards and directional curves', async () => {
    const x = await demo();
    const m = layerModel(x, x.resources);
    for (const tier of TIER_IDS) {
      const graph = tierGraph(m, x, tier);
      for (const hide of [false, true]) {
        const layout = trafficFlowLayout(graph, null, hide);
        expect(layout.cards.every((c) => Number.isFinite(c.x) && Number.isFinite(c.y))).toBe(true);
        expect(layout.lines.every((line) => line.d.startsWith('M ') && Number.isFinite(line.width))).toBe(true);
        const ids = new Set(layout.cards.map((c) => c.id));
        expect(layout.lines.every((line) => ids.has(line.source) && ids.has(line.target))).toBe(true);
      }
    }
  });

  it('shows a selected host as ingress, selected item, internal egress and external egress columns', async () => {
    const x = await demo();
    const graph = tierGraph(layerModel(x, x.resources), x, 'hosts');
    const focus = graph.nodes.find((n) => n.label === 'demo-api-1')!.id;
    const layout = trafficFlowLayout(graph, focus, true);
    expect(layout.columns.map((c) => c.title)).toEqual(['Ingress sources', 'Selected item', 'Internal egress', 'External egress']);
    expect(layout.cards.map((c) => `${c.role}:${c.node.label}`).sort()).toEqual([
      'external:Internet', 'ingress:demo-web-1', 'internal:demo-orders-db', 'selected:demo-api-1',
    ]);
    expect(layout.lines).toHaveLength(3);
    expect(layout.lines.every((line) => line.active)).toBe(true);
  });

  it('renders the focused flow as readable cards and selects a card', async () => {
    const x = await demo();
    const graph = tierGraph(layerModel(x, x.resources), x, 'hosts');
    const focus = graph.nodes.find((n) => n.label === 'demo-api-1')!.id;
    const select = vi.fn();
    render(<InfraGraph graph={graph} focus={focus} hideIsolated onSelect={select} tierLabel="Hosts" tierOne="Host" />);
    expect(screen.getByText('Ingress sources')).toBeInTheDocument();
    expect(screen.getByText('Selected host')).toBeInTheDocument();
    expect(screen.getByText('Internal egress')).toBeInTheDocument();
    expect(screen.getByText('External egress')).toBeInTheDocument();
    const selected = screen.getByRole('button', { name: /^demo-api-1:/ });
    selected.click();
    expect(select).toHaveBeenCalledWith(expect.objectContaining({ label: 'demo-api-1' }));
    expect(screen.getByRole('button', { name: /^Internet:/ })).toHaveAccessibleName(/TCP :443/);
  });

  it('hides disconnected tier items when requested', async () => {
    const x = await demo();
    const graph = tierGraph(layerModel(x, x.resources), x, 'hosts');
    const hidden = trafficFlowLayout(graph, null, true).cards.map((c) => c.node.label);
    expect(hidden).not.toContain('demo-etl-1');
    expect(hidden).toContain('demo-api-1');
  });
});
