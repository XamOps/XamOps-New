import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import type { UseQueryResult } from '@tanstack/react-query';
import { ContainerDiskCard, diskGrowth, diskSize, growthPoints } from './ContainerDiskCard';
import type { XpApiError } from '../../../api/xampulseApi';
import type { XpContainerDisk } from '../../../types/xampulse';

const MIB = 1024 ** 2;
const TO = Date.parse('2026-12-10T10:00:00Z');
const FROM = TO - 3_600_000;
const disk = (over: Partial<XpContainerDisk> = {}): XpContainerDisk => ({
  instanceId: 'i-1', container: 'shop', scanned: true, at: '2026-12-10T09:51:00Z', writableBytes: 48 * MIB, logBytes: 900 * MIB,
  writableBytesAtStart: 48 * MIB, logBytesAtStart: 700 * MIB, stepSec: 900,
  series: { writable: [[FROM, 48 * MIB], [TO, 48 * MIB]], logs: [[FROM, 700 * MIB], [TO, 900 * MIB]] }, ...over,
});
const q = (data: XpContainerDisk): UseQueryResult<XpContainerDisk, XpApiError> =>
  ({ data, isLoading: false, error: null, refetch: async () => ({}) }) as unknown as UseQueryResult<XpContainerDisk, XpApiError>;
const tile = (label: string): HTMLElement => screen.getByText(label, { selector: '.xp-depth-tile__label' }).closest('.xp-depth-tile') as HTMLElement;

describe('ContainerDiskCard', () => {
  it('shows its writable layer and log file now, how they grew, and how to stop a log from filling the disk', () => {
    render(<ContainerDiskCard q={q(disk())} fromMs={FROM} toMs={TO} />);
    expect(tile('Writable layer')).toHaveTextContent('48.0 MB');
    expect(tile('Writable layer')).toHaveTextContent('Unchanged in this range');
    expect(tile('Log file')).toHaveTextContent('900 MB');
    expect(tile('Log file')).toHaveTextContent('+200 MB in this range');
    expect(screen.getByText(/Its log grew 200 MB in this range/)).toBeInTheDocument();
    expect(screen.getByText('max-size')).toBeInTheDocument();
    expect(screen.queryByText(/Its writable layer grew/)).toBeNull();
    expect(screen.getByRole('img', { name: /Growth of its writable layer and log file in this range\. Writable layer: min 0 B, max 0 B.*Log file: min 0 B, max 200 MB/ })).toBeInTheDocument();
  });

  it('says a size the scan did not list is under the smallest it did, never 0', () => {
    expect(diskSize(null, 76 * MIB)).toBe('under 76.0 MB');
    expect(diskSize(null, null)).toBe('—');
    expect(diskSize(0, 76 * MIB)).toBe('0 B');
    render(<ContainerDiskCard q={q(disk({ writableBytes: null, writableBytesAtStart: null, underBytes: 76 * MIB }))} fromMs={FROM} toMs={TO} />);
    expect(tile('Writable layer')).toHaveTextContent('under 76.0 MB');
    expect(tile('Writable layer')).toHaveTextContent('Not measured at the start of the range');
    expect(screen.getByText(/lists only the host's 25 biggest Docker items/)).toBeInTheDocument();
  });

  it('tells growth only when both ends were measured, and flags a writable layer that grew a lot', () => {
    expect(diskGrowth(900, 700)).toBe(200);
    expect(diskGrowth(900, null)).toBeNull();
    expect(growthPoints([[1, 700], [2, 650], [3, 900]])).toEqual([[1, 0], [2, -50], [3, 200]]);
    expect(growthPoints(undefined)).toEqual([]);
    render(<ContainerDiskCard q={q(disk({ writableBytes: 2048 * MIB, writableBytesAtStart: 512 * MIB, logBytesAtStart: 900 * MIB }))} fromMs={FROM} toMs={TO} />);
    expect(screen.getByText(/Its writable layer grew 1.50 GB/)).toBeInTheDocument();
    expect(screen.queryByText(/Its log grew/)).toBeNull();
  });

  it('leaves the growth chart out when nothing grew in the range', () => {
    render(<ContainerDiskCard q={q(disk({ logBytesAtStart: 900 * MIB, series: { writable: [[FROM, 48 * MIB], [TO, 48 * MIB]], logs: [[FROM, 900 * MIB], [TO, 900 * MIB]] } }))} fromMs={FROM} toMs={TO} />);
    expect(tile('Log file')).toHaveTextContent('Unchanged in this range');
    expect(screen.queryByText('Growth in this range')).toBeNull();
  });

  it('says when the host sent no Docker disk scan instead of showing empty sizes', () => {
    render(<ContainerDiskCard q={q({ instanceId: 'i-1', container: 'shop', scanned: false, stepSec: 900 })} fromMs={FROM} toMs={TO} />);
    expect(screen.getByText(/No Docker disk scan from this host/)).toBeInTheDocument();
    expect(screen.getByText(/agent 1.8.0 and later/)).toBeInTheDocument();
    expect(screen.queryByText('Writable layer')).toBeNull();
  });
});
