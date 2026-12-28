import { useEffect, useState } from 'react';

/**
 * JS mirror of the --xp-* colour tokens in styles/xampulse.css. Charts draw SVG with CSS variables, so this
 * map exists for the contrast test and for places that need a literal colour. Keep both in sync.
 */
export type XpTheme = 'light' | 'dark';

export interface XpPalette {
  bg: string; surface: string; surface2: string; border: string;
  text: string; textMuted: string; accent: string; accentText: string; onAccent: string;
  ok: string; warn: string; crit: string; info: string; noData: string;
  /** UI tokens: the one primary action (ink fill), its text, the focus ring and inline links. */
  primary: string; onPrimary: string; focus: string; link: string;
}

export const XP_PALETTE: Record<XpTheme, XpPalette> = {
  dark: {
    bg: '#0a1020', surface: '#111a2e', surface2: '#18243d', border: '#5d709a',
    text: '#e8eefc', textMuted: '#a3b1cf', accent: '#1be68b', accentText: '#1be68b', onAccent: '#04231a',
    ok: '#4ade80', warn: '#fbbf24', crit: '#ff7b7b', info: '#7cb7ff', noData: '#94a3b8',
    primary: '#e8eefc', onPrimary: '#0a1020', focus: '#e8eefc', link: '#e8eefc',
  },
  light: {
    bg: '#ffffff', surface: '#ffffff', surface2: '#f1f5f9', border: '#6b7280',
    text: '#172033', textMuted: '#566176', accent: '#1be68b', accentText: '#087a4c', onAccent: '#04231a',
    ok: '#15803d', warn: '#b45309', crit: '#d11f2f', info: '#2563eb', noData: '#586274',
    primary: '#172033', onPrimary: '#ffffff', focus: '#172033', link: '#172033',
  },
};

/** JS mirror of the chart-graphic tokens (--xp-series-*, --xp-fill-*): marks only, never text. */
export interface XpChartPalette { series1: string; series2: string; fillWarn: string; fillCrit: string; fillVolume: string; fillVolumeQuiet: string }
export const XP_CHART: Record<XpTheme, XpChartPalette> = {
  light: { series1: '#3b82f6', series2: '#ec4899', fillWarn: '#f59e0b', fillCrit: '#e11d48', fillVolume: '#cbd5e1', fillVolumeQuiet: '#e2e8f0' },
  dark: { series1: '#3b82f6', series2: '#ec4899', fillWarn: '#f59e0b', fillCrit: '#f43f5e', fillVolume: '#475569', fillVolumeQuiet: '#334155' },
};

/** JS mirror of the line-series tokens (--xp-line-1..6, then --xp-line-other for series 7 on): marks only, never text. */
export interface XpLinePalette { lines: string[]; other: string }
export const XP_LINES: Record<XpTheme, XpLinePalette> = {
  light: { lines: ['#16a34a', '#2563eb', '#ea580c', '#a21caf', '#db2777', '#0891b2'], other: '#7f8898' },
  dark: { lines: ['#22a352', '#3b82f6', '#ea6a1c', '#c026d3', '#e0508f', '#04a9bf'], other: '#74819a' },
};

/** JS mirror of the service map's tokens (--xp-smap-*): its lines and the dots along them. Marks only, never text. */
export interface XpSmapPalette { line: string; lit: string; warn: string; crit: string; pass: string; passRing: string; fail: string }
export const XP_SMAP: Record<XpTheme, XpSmapPalette> = {
  light: { line: '#868c99', lit: '#3f3f46', warn: '#d97706', crit: '#d11f2f', pass: '#4ade80', passRing: '#16a34a', fail: '#d11f2f' },
  dark: { line: '#6b7896', lit: '#d5ddef', warn: '#fbbf24', crit: '#ff7b7b', pass: '#4ade80', passRing: '#4ade80', fail: '#ef4444' },
};

/** JS mirror of the visibility-state fills (--xp-vis-*): the coverage bars' segments and their key. Marks only, never text. */
export interface XpVisPalette { monitored: string; observed: string; stale: string; offline: string; discovered: string }
export const XP_VIS: Record<XpTheme, XpVisPalette> = {
  light: { monitored: '#16a34a', observed: '#2563eb', stale: '#f59e0b', offline: '#dc2626', discovered: '#d4d4d8' },
  dark: { monitored: '#22c55e', observed: '#3b82f6', stale: '#f59e0b', offline: '#ef4444', discovered: '#52525b' },
};

export function usePrefersReducedMotion(): boolean {
  const [reduced, setReduced] = useState<boolean>(() =>
    typeof window !== 'undefined' && typeof window.matchMedia === 'function'
      ? window.matchMedia('(prefers-reduced-motion: reduce)').matches
      : false);
  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return undefined;
    const mq = window.matchMedia('(prefers-reduced-motion: reduce)');
    const on = () => setReduced(mq.matches);
    mq.addEventListener('change', on);
    return () => mq.removeEventListener('change', on);
  }, []);
  return reduced;
}
