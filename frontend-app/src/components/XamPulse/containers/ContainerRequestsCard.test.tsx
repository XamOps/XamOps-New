import { describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { UseQueryResult } from '@tanstack/react-query';
import { ContainerRequestsCard, formatTotalTime, notTracedText } from './ContainerRequestsCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerRequests } from '../../../types/xampulse';

vi.mock('../../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ link: (p: string) => p }) }));

const TO = Date.parse('2026-12-10T10:00:00Z');
const FROM = TO - 3_600_000;
const req = (over: Partial<XpContainerRequests> = {}): XpContainerRequests => ({
  instanceId: 'i-1', container: 'shop', traced: true, hostTagged: 1200, hostUntagged: 0, requests: 1200, errors: 30, p50Ms: 42, p95Ms: 310, p99Ms: 1900,
  services: [{ name: 'shop-api', requests: 1000, errors: 30, p95Ms: 320 }, { name: 'shop-worker', requests: 200, errors: 0, p95Ms: 40 }],
  operations: [{ service: 'shop-api', name: 'POST /cart', requests: 400, errors: 28, timeMs: 96_000, p95Ms: 900 }, { service: 'shop-worker', name: 'send mail', requests: 200, errors: 0, timeMs: 4_000, p95Ms: 40 }],
  stepSec: 60, series: { rate: [[FROM, 0.3], [TO, 0.4]], error_pct: [[FROM, 2], [TO, 3]], p95_ms: [[FROM, 280], [TO, 310]] },
  ...over,
});
const q = (data: XpContainerRequests): UseQueryResult<XpContainerRequests, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpContainerRequests, XpApiError>;
const show = (r: XpContainerRequests) => render(<MemoryRouter><ContainerRequestsCard q={q(r)} accountId={7} instanceId="i-1" fromMs={FROM} toMs={TO} /></MemoryRouter>);
const tile = (label: string): HTMLElement => screen.getByText(label, { selector: '.xp-depth-tile__label' }).closest('.xp-depth-tile') as HTMLElement;

describe('ContainerRequestsCard', () => {
  it('counts its requests, the share that failed and how slow they were, judged as the APM pages judge them', () => {
    show(req());
    expect(tile('Requests')).toHaveTextContent('1.2k');
    expect(tile('Requests')).toHaveTextContent('20/min over the range');
    expect(tile('Failed')).toHaveTextContent('2.5%');
    expect(tile('Failed')).toHaveAttribute('data-tone', 'warn');
    expect(tile('Failed')).toHaveTextContent('30 of 1.2k');
    expect(tile('p95 latency')).toHaveTextContent('310 ms');
    expect(tile('p95 latency')).toHaveTextContent('p50 42 ms · p99 1.90 s');
  });

  it('names its services with links to their APM pages on this host, and lists its busiest operations', () => {
    show(req());
    expect(screen.getByRole('link', { name: 'shop-api' })).toHaveAttribute('href', '/xampulse/apm?service=shop-api&serviceAccount=7&host=i-1');
    const rows = within(screen.getByRole('table', { name: 'Its busiest operations by total time' })).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('POST /cart · shop-api4007.0%900 ms1.6 min');
    expect(within(rows[1]).getByText('7.0%')).toHaveAttribute('data-status', 'critical');
    expect(within(rows[1]).getByRole('link', { name: 'POST /cart' })).toHaveAttribute('href', '/xampulse/apm?service=shop-api&serviceAccount=7&host=i-1');
    expect(rows[2]).toHaveTextContent('send mail · shop-worker2000%40 ms4.00 s');
  });

  it('tells a tracer that names no container apart from a quiet container and an untraced host', () => {
    expect(notTracedText({ hostTagged: 0, hostUntagged: 5000 }).title).toMatch(/does not say which container/);
    expect(notTracedText({ hostTagged: 0, hostUntagged: 5000 }).apm).toBe(true);
    expect(notTracedText({ hostTagged: 900, hostUntagged: 0 }).body).toMatch(/Other containers on this host served 900 traced requests/);
    expect(notTracedText({ hostTagged: 0, hostUntagged: 0 }).title).toBe('No traced requests on this host in this range.');

    const { unmount } = show(req({ traced: false, requests: 0, errors: 0, hostTagged: 0, hostUntagged: 5000, p50Ms: null, p95Ms: null, p99Ms: null, services: [], operations: [], series: {} }));
    expect(screen.getByRole('link', { name: 'Open APM' })).toHaveAttribute('href', '/xampulse/apm');
    expect(screen.queryByText('Requests', { selector: '.xp-depth-tile__label' })).toBeNull();
    unmount();
    show(req({ traced: false, requests: 0, errors: 0, hostTagged: 0, hostUntagged: 0, p50Ms: null, p95Ms: null, p99Ms: null, services: [], operations: [], series: {} }));
    expect(screen.getByRole('link', { name: 'Open Setup' })).toHaveAttribute('href', '/xampulse/setup');
  });

  it('says how many of the host\'s requests it could not place, and shows a missing latency as unknown, never 0', () => {
    show(req({ hostUntagged: 340, p50Ms: null, p95Ms: null, p99Ms: null }));
    expect(screen.getByText(/Another 340 requests on this host have spans that name no container/)).toBeInTheDocument();
    expect(tile('p95 latency')).toHaveTextContent('—');
    expect(tile('p95 latency')).not.toHaveTextContent('0 ms');
  });

  it('writes time summed over many requests in the unit people read', () => {
    expect(formatTotalTime(850)).toBe('850 ms');
    expect(formatTotalTime(12_400)).toBe('12.4 s');
    expect(formatTotalTime(18 * 60_000)).toBe('18 min');
    expect(formatTotalTime(7.5 * 3_600_000)).toBe('7.5 h');
    expect(formatTotalTime(1204 * 3_600_000)).toBe('1,204 h');
  });
});
