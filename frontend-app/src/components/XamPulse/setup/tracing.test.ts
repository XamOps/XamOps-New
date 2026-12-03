import { describe, expect, it } from 'vitest';
import { tracingCoverage } from './tracing';
import type { XpInstanceCandidate } from '../../../types/xampulse';

const server = (id: string, status: XpInstanceCandidate['agent']['status'], tracing?: { state: string; reason?: string }): XpInstanceCandidate => ({
  instanceId: id, name: `web-${id}`, region: 'ap-south-1', state: 'running', tags: {}, ssmManaged: true, inScope: true, collectionLevel: 'T1',
  agent: { status, tracing },
});

describe('tracing coverage', () => {
  it('counts the servers that report, and says why the others are not traced', () => {
    const c = tracingCoverage([
      server('i-1', 'ACTIVE', { state: 'running' }),
      server('i-2', 'ACTIVE', { state: 'unsupported', reason: 'kernel 4.14 has no BTF' }),
      server('i-3', 'STALE', { state: 'running' }),
      server('i-4', 'ACTIVE'),          // its install document has not reported yet
      server('i-5', 'NONE'),            // no agent: not a server that reports
    ]);
    expect(c).toEqual({ servers: 4, traced: 2, unreported: 1, notTraced: [{ name: 'web-i-2', instanceId: 'i-2', state: 'unsupported', reason: 'kernel 4.14 has no BTF' }] });
  });
});
