import { afterEach, describe, expect, it, vi } from 'vitest';
import cytoscape from 'cytoscape';
import { GRAPH_LAYOUT, graphElements, graphStyle, palette } from './InfraGraph';
import { layerModel, tierGraph, TIER_IDS } from '../../../utils/xampulse/layers';
import { demoRequest } from '../../../demo/xampulseDemo';
import type { XpInfrastructure } from '../../../types/xampulse';

const demo = () => demoRequest<XpInfrastructure>('GET', '/infrastructure');

afterEach(() => vi.restoreAllMocks());

describe('tier map (headless cytoscape)', () => {
  it('lays out every tier of the demo estate with a stylesheet cytoscape accepts', async () => {
    const warn = vi.spyOn(console, 'warn');
    const err = vi.spyOn(console, 'error');
    const x = await demo();
    const m = layerModel(x, x.resources);
    for (const tier of TIER_IDS) {
      const g = tierGraph(m, x, tier);
      for (const hide of [false, true]) {
        const cy = cytoscape({ headless: true, styleEnabled: true, elements: graphElements(g, hide, null), style: graphStyle(palette()) });
        cy.layout(GRAPH_LAYOUT).run();
        cy.nodes().forEach((n) => {
          expect(Number.isFinite(n.position('x')) && Number.isFinite(n.position('y'))).toBe(true);
        });
        expect(cy.edges().length).toBe(g.edges.filter((e) => cy.getElementById(e.source).nonempty() && cy.getElementById(e.target).nonempty()).length);
        cy.destroy();
      }
    }
    expect(warn).not.toHaveBeenCalled();
    expect(err).not.toHaveBeenCalled();
  });

  it('shows the web tier talking to the api tier and the api tier to the database', async () => {
    const x = await demo();
    const g = tierGraph(layerModel(x, x.resources), x, 'hosts');
    const name = (id: string) => g.nodes.find((n) => n.id === id)?.label;
    expect(g.edges.map((e) => `${name(e.source)} > ${name(e.target)} :${e.ports.join(',')}`).sort()).toEqual([
      'demo-api-1 > Internet :443', 'demo-api-1 > demo-orders-db :5432', 'demo-api-2 > 10.20.0.15 :22', 'demo-api-2 > demo-orders-db :5432',
      'demo-web-1 > demo-api-1 :8080', 'demo-web-2 > demo-api-2 :8080', 'demo-web-alb > demo-web-1 :80', 'demo-web-alb > demo-web-2 :80']);
    const hidden = graphElements(g, true, null).filter((e) => e.group === 'nodes').map((e) => e.data.label);
    expect(hidden).not.toContain('demo-etl-1'); // no connection: hidden when asked
  });
});
