import { describe, expect, it } from 'vitest';
import { pageInfo } from '../xamaiPages';

describe('pageInfo', () => {
  it('names an Autospotting group in the context', () => {
    const p = pageInfo('/autospotting/groups/e2e-as-asg-sf');
    expect(p.area).toBe('autospotting');
    expect(p.context).toBe('Autospotting > e2e-as-asg-sf');
  });

  it('maps cloud variants to the same area', () => {
    expect(pageInfo('/azure-cost').area).toBe('cost');
    expect(pageInfo('/gcp-waste').area).toBe('waste');
    expect(pageInfo('/azure-dashboard').area).toBe('overview');
  });

  it('labels XamPulse tabs, hosts and SRE incidents', () => {
    expect(pageInfo('/xampulse/logs').context).toBe('XamPulse > Logs');
    expect(pageInfo('/xampulse/hosts/i-0abc').context).toBe('XamPulse > i-0abc');
    expect(pageInfo('/sre/incidents/16557').context).toBe('SRE > Incident 16557');
  });

  it('gives every area five suggestions, and unknown pages the overview set with no chip', () => {
    for (const path of ['/dashboard', '/cost', '/waste', '/xampulse', '/sre', '/autospotting', '/security', '/reservation',
      '/cloudlist', '/cloudk8s', '/complianceops', '/tickets']) {
      expect(pageInfo(path).suggestions).toHaveLength(5);
    }
    const unknown = pageInfo('/my-profile');
    expect(unknown.context).toBeNull();
    expect(unknown.suggestions).toEqual(pageInfo('/dashboard').suggestions);
  });

  it('gives the other tabs with tools their own chip, and names tabs XamAI cannot read', () => {
    expect(pageInfo('/azure-security').context).toBe('Security');
    expect(pageInfo('/complianceops').area).toBe('compliance');
    expect(pageInfo('/dataops').unsupported).toBe('DBOps');
    expect(pageInfo('/aiops/agent-observability/traces').unsupported).toBe('Agent Observability');
    expect(pageInfo('/sre/incidents/knowledge').context).toBe('SRE');
  });
});
