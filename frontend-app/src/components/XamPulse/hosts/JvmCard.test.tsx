import { describe, expect, it } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { JvmCard, jvmSeries, jvmVerdict } from './JvmCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpHostJvms, XpJvm } from '../../../types/xampulse';

const TO = Date.parse('2026-12-10T10:00:00Z');
const GIB = 1024 ** 3;

const q = (jvms: XpJvm[]): UseQueryResult<XpHostJvms, XpApiError> =>
  ({ data: { instanceId: 'i-1', from: '', to: '', stepSec: 60, jvms }, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpHostJvms, XpApiError>;

const jvm = (over: Partial<XpJvm>): XpJvm => ({
  name: 'app', container: null, pid: '100', version: '25.0.1', vm: 'OpenJDK 64-Bit Server VM', main: 'app.jar',
  heapUsedBytes: 0.5 * GIB, heapCommittedBytes: GIB, heapMaxBytes: 2 * GIB, heapUsedPct: 25, heapFloorPct: 20, metaspaceBytes: 120 * 1024 ** 2,
  threadsLive: 40, threadsDaemon: 30, uptimeSec: 7200, gcSharePct: 0.4, lastSeen: new Date(TO - 30_000).toISOString(),
  series: [{ t: TO / 1000 - 120, heapUsedBytes: GIB, heapMaxBytes: 2 * GIB, gcSharePct: 1 }, { t: TO / 1000 - 60, heapUsedBytes: null, heapMaxBytes: 2 * GIB, gcSharePct: null }],
  ...over,
});

describe('JvmCard', () => {
  it('judges a JVM by its heap after collection and its time collecting, as the alerts do', () => {
    expect(jvmVerdict(jvm({}), TO).health).toBe('OK');
    expect(jvmVerdict(jvm({ heapFloorPct: 93 }), TO)).toMatchObject({ health: 'CRIT', label: 'Heap full' });
    expect(jvmVerdict(jvm({ gcSharePct: 24 }), TO)).toMatchObject({ health: 'CRIT', label: 'Stuck in GC' });
    expect(jvmVerdict(jvm({ heapFloorPct: 80 }), TO).health).toBe('WARN');
    expect(jvmVerdict(jvm({ heapFloorPct: null, gcSharePct: null }), TO).label).toBe('Not judged');
    expect(jvmVerdict(jvm({ lastSeen: new Date(TO - 10 * 60_000).toISOString() }), TO)).toMatchObject({ health: 'NO_DATA', label: 'Stopped' });
  });

  it('charts heap as a share of its maximum and leaves gaps where nothing was measured', () => {
    const [heap, gc] = jvmSeries(jvm({}));
    expect(heap.points).toEqual([[TO - 120_000, 50], [TO - 60_000, null]]);
    expect(gc.points).toEqual([[TO - 120_000, 1], [TO - 60_000, null]]);
  });

  it('lists every JVM worst first and opens the worst one', () => {
    render(<JvmCard q={q([jvm({ name: 'billops' }), jvm({ name: 'xamops-service', container: 'xamops-service', heapFloorPct: 95, heapUsedBytes: 1.9 * GIB })])} fromMs={TO - 3_600_000} toMs={TO} />);
    const rows = screen.getAllByRole('row').slice(1);
    expect(within(rows[0]).getByRole('button', { name: 'xamops-service' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(rows[0]).getByText('Heap full')).toBeInTheDocument();
    expect(within(rows[1]).getByText('Healthy')).toBeInTheDocument();
    expect(screen.getByText(/never went below 95% of its maximum/)).toBeInTheDocument();
    expect(screen.getAllByText('1.90 GB of 2.00 GB').length).toBeGreaterThan(0);

    fireEvent.click(screen.getByRole('button', { name: 'billops' }));
    expect(screen.getByRole('button', { name: 'billops' })).toHaveAttribute('aria-pressed', 'true');
    expect(screen.getByText(/Garbage collection frees memory/)).toBeInTheDocument();
  });

  it('says why there is nothing instead of showing zeros when no JVM reports', () => {
    render(<JvmCard q={q([])} fromMs={TO - 3_600_000} toMs={TO} />);
    expect(screen.getByText(/No Java process reported in this range/)).toBeInTheDocument();
    expect(screen.queryByRole('table')).toBeNull();
  });
});
