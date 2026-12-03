import type { XpInstanceCandidate } from '../../../types/xampulse';

/** The tracer states the install document reports (AgentSessionService.TRACER_STATES), in words and a tone. */
export const TRACING: Record<string, { label: string; tone: 'ok' | 'warn' | 'crit' | 'info' | 'nodata' }> = {
  running: { label: 'running', tone: 'ok' },
  off: { label: 'off', tone: 'nodata' },
  unsupported: { label: 'not supported', tone: 'warn' },
  skipped: { label: 'another tracer', tone: 'info' },
  failed: { label: 'failed', tone: 'crit' },
  unavailable: { label: 'not in this release', tone: 'warn' },
  unknown: { label: 'unknown', tone: 'nodata' },
};

export interface Coverage {
  servers: number;
  traced: number;
  /** Servers with an agent whose tracer is not running, with the reason the server gave. */
  notTraced: { name: string; instanceId: string; state: string; reason?: string }[];
  /** Servers whose install document has not reported yet (a stack not updated, or the first run still to come). */
  unreported: number;
}

/** How many of the account's reporting servers run the application tracer, and why the others do not. */
export function tracingCoverage(items: XpInstanceCandidate[]): Coverage {
  const withAgent = items.filter((i) => i.agent.status === 'ACTIVE' || i.agent.status === 'STALE');
  const out: Coverage = { servers: withAgent.length, traced: 0, notTraced: [], unreported: 0 };
  for (const i of withAgent) {
    const t = i.agent.tracing;
    if (!t) out.unreported += 1;
    else if (t.state === 'running') out.traced += 1;
    else out.notTraced.push({ name: i.name, instanceId: i.instanceId, state: t.state, reason: t.reason });
  }
  return out;
}
