import { createContext, useContext } from 'react';
import type { KytteIssue, KytteTrace } from '../../../../hooks/useKytte';
import type { TimeWindow } from '../kytteMetrics';

export interface KytteData {
  traces: KytteTrace[];
  totalTraces: number;
  issues: KytteIssue[];
  loadedAt: Date | null;
  loading: boolean;
  reload: () => void;
}

export const KytteDataContext = createContext<KytteData | null>(null);

/** The traces and issues every console page shares, loaded once by KytteConsole. */
export const useKytteData = (): KytteData => {
  const v = useContext(KytteDataContext);
  if (!v) throw new Error('useKytteData outside KytteConsole');
  return v;
};

/** Kytte's own windows in hours, as its API takes them ("all time" asks for 90 days). */
export const HOURS: Record<TimeWindow, number> = { '24h': 24, '7d': 168, '30d': 720, '60d': 1440, all: 2160 };

/** Kytte's clusters endpoint names its windows; "all time" maps to its longest. */
export const CLUSTER_WINDOW: Record<TimeWindow, '24h' | '7d' | '30d' | '60d'> = { '24h': '24h', '7d': '7d', '30d': '30d', '60d': '60d', all: '60d' };

/** Reads an array out of a Kytte list response whatever key it uses. */
export const listOf = <T,>(body: unknown, ...keys: string[]): T[] | null => {
  if (Array.isArray(body)) return body as T[];
  if (body && typeof body === 'object') {
    for (const k of keys) {
      const v = (body as Record<string, unknown>)[k];
      if (Array.isArray(v)) return v as T[];
    }
  }
  return null;
};
