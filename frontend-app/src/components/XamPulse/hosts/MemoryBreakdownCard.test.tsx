import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { MemoryBreakdownCard, memorySplit, ownerSeries } from './MemoryBreakdownCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpHostMemory } from '../../../types/xampulse';

const GIB = 1024 ** 3;
const TO = Date.parse('2026-12-10T10:00:00Z');

const mem = (over: Partial<XpHostMemory> = {}): XpHostMemory => ({
  instanceId: 'i-1', from: '', to: '', stepSec: 60, at: new Date(TO).toISOString(), totalBytes: 16 * GIB,
  kinds: [
    { kind: 'apps', bytes: 8 * GIB }, { kind: 'shared', bytes: 0.5 * GIB }, { kind: 'file_cache', bytes: 4 * GIB },
    { kind: 'kernel_cache', bytes: 0.5 * GIB }, { kind: 'kernel', bytes: 1 * GIB }, { kind: 'other', bytes: 0 }, { kind: 'free', bytes: 2 * GIB },
  ],
  swapUsedBytes: null, swapTotalBytes: null,
  owners: [
    { name: 'billops', type: 'container', residentBytes: 5 * GIB, swapBytes: 0 },
    { name: 'postgres', type: 'process', residentBytes: 2 * GIB, swapBytes: 0 },
    { name: 'other', type: 'other', residentBytes: 1 * GIB, swapBytes: 0 },
  ],
  history: [{ name: 'billops', type: 'container', points: [{ t: TO / 1000 - 60, residentBytes: 4.8 * GIB, swapBytes: 0 }, { t: TO / 1000, residentBytes: 5 * GIB, swapBytes: 0 }] }],
  ...over,
});

const q = (data: XpHostMemory | undefined): UseQueryResult<XpHostMemory, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpHostMemory, XpApiError>;

describe('MemoryBreakdownCard', () => {
  it('splits the RAM into what apps and the kernel hold, cache handed back on demand, and free', () => {
    const s = memorySplit(mem());
    expect(s?.parts.map((p) => p.kind)).toEqual(['apps', 'shared', 'kernel', 'other', 'file_cache', 'kernel_cache', 'free']);
    expect(s?.held).toBe(9.5 * GIB);
    expect(s?.cache).toBe(4.5 * GIB);
    expect(s?.free).toBe(2 * GIB);
    expect(memorySplit(mem({ kinds: [], totalBytes: null }))).toBeNull();
  });

  it('shows the split, the containers and programs holding memory, and says the host has no swap', () => {
    render(<MemoryBreakdownCard q={q(mem())} fromMs={TO - 3_600_000} toMs={TO} />);
    expect(screen.getByText(/Apps and the kernel hold/)).toHaveTextContent('9.50 GB of 16.0 GB (59%)');
    expect(screen.getByRole('img', { name: /Apps 8.00 GB, Shared 512 MB/ })).toBeInTheDocument();
    const table = screen.getByRole('table', { name: /Containers and programs/ });
    const rows = within(table).getAllByRole('row');
    expect(rows[1]).toHaveTextContent('billopscontainer5.00 GB31.3%');
    expect(rows[3]).toHaveTextContent('Everything else');
    expect(screen.getByText(/This host has no swap/)).toBeInTheDocument();
    expect(screen.getByText('The biggest over the range')).toBeInTheDocument();
  });

  it('warns when swap is nearly full and names what is in it', () => {
    const m = mem({
      swapUsedBytes: 1.9 * GIB, swapTotalBytes: 2 * GIB,
      owners: [{ name: 'orders-api', type: 'container', residentBytes: 11 * GIB, swapBytes: 1.5 * GIB }, { name: 'other', type: 'other', residentBytes: GIB, swapBytes: 0.4 * GIB }],
    });
    render(<MemoryBreakdownCard q={q(m)} fromMs={TO - 3_600_000} toMs={TO} />);
    expect(screen.getByText('Nearly full')).toBeInTheDocument();
    expect(screen.getByText(/In swap: orders-api 1.50 GB, Everything else 410 MB\./)).toBeInTheDocument();
    expect(screen.getByText(/the next memory spike has no swap left/)).toBeInTheDocument();
  });

  it('says a host needs the newer agent instead of drawing zeros', () => {
    render(<MemoryBreakdownCard q={q(mem({ kinds: [], totalBytes: null, owners: [], history: [] }))} fromMs={TO - 3_600_000} toMs={TO} />);
    expect(screen.getByText(/Needs XamPulse agent 1.8.0 or later/)).toBeInTheDocument();
  });

  it('draws the biggest owners over the range, the rest dashed', () => {
    const s = ownerSeries(mem({ history: [...mem().history, { name: 'other', type: 'other', points: [{ t: 1, residentBytes: 1, swapBytes: null }] }] }));
    expect(s.map((x) => x.name)).toEqual(['billops', 'Everything else']);
    expect(s[1].dashed).toBe(true);
    expect(s[0].points[1]).toEqual([TO, 5 * GIB]);
  });
});
