import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { NetHealthCard, formatPerSec } from './NetHealthCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpHostNetHealth } from '../../../types/xampulse';

const TO = Date.parse('2026-12-10T10:00:00Z');
const FROM = TO - 3_600_000;
const health = (over: Partial<XpHostNetHealth> = {}): XpHostNetHealth => ({
  instanceId: 'i-1', from: new Date(FROM).toISOString(), to: new Date(TO).toISOString(), stepSec: 60,
  tcp: { segmentsOut: 100_000, retransmitted: 3_000, retransPct: 3, enoughTraffic: true, retransLevel: 'WARNING', listenDrops: 12, listenOverflows: 10, listenLevel: 'WARNING' },
  nic: { errorsIn: 0, errorsOut: 0, droppedIn: 42, droppedOut: null },
  conntrack: { count: 240_000, max: 262_144, peakPct: 95.4, level: 'WARNING' },
  series: { retrans_pct: [[FROM, 3], [TO, 3.1]], conntrack_pct: [[FROM, 80], [TO, 91]] },
  ...over,
});
const q = (data: XpHostNetHealth | undefined): UseQueryResult<XpHostNetHealth, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpHostNetHealth, XpApiError>;
const tile = (label: string): HTMLElement => screen.getByText(label).closest('.xp-depth-tile') as HTMLElement;

describe('NetHealthCard', () => {
  it('formats small rates without rounding them to zero', () => {
    expect(formatPerSec(0.004)).toBe('0.004/s');
    expect(formatPerSec(1.25)).toBe('1.25/s');
    expect(formatPerSec(320.4)).toBe('320/s');
  });

  it('judges retransmissions, refused connections and the connection table as Throttle Radar does, and shows counts beside them', () => {
    render(<NetHealthCard q={q(health())} fromMs={FROM} toMs={TO} />);
    expect(tile('TCP sent again')).toHaveAttribute('data-tone', 'warn');
    expect(tile('TCP sent again')).toHaveTextContent('3.0%');
    expect(tile('TCP sent again')).toHaveTextContent('3.0k of 100k segments');
    expect(tile('Connections refused')).toHaveTextContent('12');
    expect(tile('Connections refused')).toHaveTextContent('10 because the accept queue was full');
    expect(tile('Interface errors')).not.toHaveAttribute('data-tone');
    expect(tile('Interface drops')).toHaveTextContent('in 42 · out —');
    expect(tile('Connection table')).toHaveAttribute('data-tone', 'warn');
    expect(tile('Connection table')).toHaveTextContent('92%');
    expect(tile('Connection table')).toHaveTextContent('240k of 262k now, fullest 95%');
    expect(screen.getByText('TCP segments sent again')).toBeInTheDocument();
    expect(screen.getByText('Connection table in use')).toBeInTheDocument();
    expect(screen.queryByText('Connections refused', { selector: 'h3' })).toBeNull(); // no series: no chart
  });

  it('says what the host does not report instead of showing zeros, and does not judge too little traffic', () => {
    render(<NetHealthCard q={q(health({
      tcp: { segmentsOut: 900, retransmitted: 90, retransPct: null, enoughTraffic: false, retransLevel: null, listenDrops: null, listenOverflows: null, listenLevel: null },
      nic: null, conntrack: null, series: {},
    }))} fromMs={FROM} toMs={TO} />);
    expect(tile('TCP sent again')).toHaveTextContent('Too little traffic');
    expect(tile('TCP sent again')).toHaveTextContent('90 of 900 segments; judged from 10,000');
    expect(tile('TCP sent again')).not.toHaveAttribute('data-tone');
    expect(tile('Connections refused')).toHaveTextContent('Not reported by this host');
    expect(tile('Interface errors')).toHaveTextContent('Not reported by this host');
    expect(tile('Connection table')).toHaveTextContent('Not tracked on this host, or not reported');
    expect(document.querySelector('.xp-depth-charts')).toBeNull();
  });

  it('marks interface errors when there are any', () => {
    render(<NetHealthCard q={q(health({ nic: { errorsIn: 3, errorsOut: 0, droppedIn: 0, droppedOut: 0 } }))} fromMs={FROM} toMs={TO} />);
    expect(tile('Interface errors')).toHaveAttribute('data-tone', 'warn');
    expect(tile('Interface errors')).toHaveTextContent('in 3 · out 0');
  });
});
