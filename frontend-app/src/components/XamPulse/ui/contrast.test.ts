import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { contrastRatio } from '../../../utils/xampulse/contrast';
import { XP_CHART, XP_LINES, XP_PALETTE, XP_SMAP, XP_VIS, type XpChartPalette, type XpPalette, type XpSmapPalette, type XpTheme, type XpVisPalette } from './tokens';

const TEXT_ON_BG: (keyof XpPalette)[] = ['text', 'textMuted', 'accentText', 'ok', 'warn', 'crit', 'info', 'noData', 'link'];
const BACKGROUNDS: (keyof XpPalette)[] = ['bg', 'surface', 'surface2'];

describe.each(['dark', 'light'] as XpTheme[])('XamPulse %s theme contrast', (theme) => {
  const p = XP_PALETTE[theme];
  it.each(TEXT_ON_BG.flatMap((fg) => BACKGROUNDS.map((bg) => [fg, bg] as const)))('%s on %s is at least 4.5:1', (fg, bg) => {
    expect(contrastRatio(p[fg], p[bg])).toBeGreaterThanOrEqual(4.5);
  });
  it('button text on the accent is at least 4.5:1', () => {
    expect(contrastRatio(p.onAccent, p.accent)).toBeGreaterThanOrEqual(4.5);
  });
  it('primary button text on the primary fill is at least 4.5:1', () => {
    expect(contrastRatio(p.onPrimary, p.primary)).toBeGreaterThanOrEqual(4.5);
  });
  it.each(BACKGROUNDS)('the focus ring is at least 3:1 on %s', (bg) => {
    expect(contrastRatio(p.focus, p[bg])).toBeGreaterThanOrEqual(3);
  });
  it('borders are at least 3:1 against the page and card surfaces', () => {
    expect(contrastRatio(p.border, p.bg)).toBeGreaterThanOrEqual(3);
    expect(contrastRatio(p.border, p.surface)).toBeGreaterThanOrEqual(3);
  });
});

// The CSS custom properties must match the JS palette, otherwise the test above proves nothing about the UI.
describe('css token parity', () => {
  const css = readFileSync(resolve(__dirname, '../../../styles/xampulse.css'), 'utf8');
  const map: Record<string, keyof XpPalette> = {
    '--xp-bg': 'bg', '--xp-surface': 'surface', '--xp-surface2': 'surface2', '--xp-border': 'border', '--xp-text': 'text', '--xp-muted': 'textMuted',
    '--xp-accent': 'accent', '--xp-accent-text': 'accentText', '--xp-on-accent': 'onAccent', '--xp-ok': 'ok', '--xp-warn': 'warn', '--xp-crit': 'crit', '--xp-info': 'info', '--xp-nodata': 'noData',
    '--xp-primary': 'primary', '--xp-on-primary': 'onPrimary', '--xp-focus': 'focus', '--xp-link': 'link',
  };
  it.each(['dark', 'light'] as XpTheme[])('%s block matches XP_PALETTE', (theme) => {
    const block = new RegExp(`\\.xp-root\\[data-theme='${theme}'\\] \\{([^}]*)\\}`).exec(css)?.[1] ?? '';
    Object.keys(map).forEach((v) => {
      const m = new RegExp(`${v}:\\s*(#[0-9a-fA-F]{6})`).exec(block);
      expect(m?.[1]?.toLowerCase(), `${theme} ${v}`).toBe(XP_PALETTE[theme][map[v]].toLowerCase());
    });
  });

  const chartMap: Record<string, keyof XpChartPalette> = {
    '--xp-series-1': 'series1', '--xp-series-2': 'series2', '--xp-fill-warn': 'fillWarn', '--xp-fill-crit': 'fillCrit', '--xp-fill-volume': 'fillVolume', '--xp-fill-volume-quiet': 'fillVolumeQuiet',
  };
  it.each(['dark', 'light'] as XpTheme[])('%s chart tokens match XP_CHART', (theme) => {
    const blocks = Array.from(css.matchAll(new RegExp(`\\.xp-root\\[data-theme='${theme}'\\] \\{([^}]*)\\}`, 'g')), (m) => m[1]).join(';');
    Object.keys(chartMap).forEach((v) => {
      const m = new RegExp(`${v}:\\s*(#[0-9a-fA-F]{6})`).exec(blocks);
      expect(m?.[1]?.toLowerCase(), `${theme} ${v}`).toBe(XP_CHART[theme][chartMap[v]].toLowerCase());
    });
  });

  it.each(['dark', 'light'] as XpTheme[])('%s line tokens match XP_LINES', (theme) => {
    const blocks = Array.from(css.matchAll(new RegExp(`\\.xp-root\\[data-theme='${theme}'\\] \\{([^}]*)\\}`, 'g')), (m) => m[1]).join(';');
    const read = (v: string): string | undefined => new RegExp(`${v}:\\s*(#[0-9a-fA-F]{6})`).exec(blocks)?.[1]?.toLowerCase();
    XP_LINES[theme].lines.forEach((hex, i) => expect(read(`--xp-line-${i + 1}`), `${theme} --xp-line-${i + 1}`).toBe(hex));
    expect(read('--xp-line-other'), `${theme} --xp-line-other`).toBe(XP_LINES[theme].other);
  });

  const smapMap: Record<string, keyof XpSmapPalette> = {
    '--xp-smap-line': 'line', '--xp-smap-lit': 'lit', '--xp-smap-warn': 'warn', '--xp-smap-crit': 'crit', '--xp-smap-pass': 'pass', '--xp-smap-pass-ring': 'passRing', '--xp-smap-fail': 'fail',
  };
  it.each(['dark', 'light'] as XpTheme[])('%s service map tokens match XP_SMAP', (theme) => {
    const blocks = Array.from(css.matchAll(new RegExp(`\\.xp-root\\[data-theme='${theme}'\\] \\{([^}]*)\\}`, 'g')), (m) => m[1]).join(';');
    Object.keys(smapMap).forEach((v) => {
      const m = new RegExp(`${v}:\\s*(#[0-9a-fA-F]{6})`).exec(blocks);
      expect(m?.[1]?.toLowerCase(), `${theme} ${v}`).toBe(XP_SMAP[theme][smapMap[v]].toLowerCase());
    });
  });

  const visMap: Record<string, keyof XpVisPalette> = {
    '--xp-vis-monitored': 'monitored', '--xp-vis-observed': 'observed', '--xp-vis-stale': 'stale', '--xp-vis-offline': 'offline', '--xp-vis-discovered': 'discovered',
  };
  it.each(['dark', 'light'] as XpTheme[])('%s visibility state tokens match XP_VIS', (theme) => {
    const blocks = Array.from(css.matchAll(new RegExp(`\\.xp-root\\[data-theme='${theme}'\\] \\{([^}]*)\\}`, 'g')), (m) => m[1]).join(';');
    Object.keys(visMap).forEach((v) => {
      const m = new RegExp(`${v}:\\s*(#[0-9a-fA-F]{6})`).exec(blocks);
      expect(m?.[1]?.toLowerCase(), `${theme} ${v}`).toBe(XP_VIS[theme][visMap[v]].toLowerCase());
    });
  });
});

// Chart lines and the error fill are graphics: WCAG 1.4.11 asks 3:1 against what they sit on. (The amber warn fill is a
// status colour below 3:1 on white by design; it always ships with a word, so it is not in this list.)
describe.each(['dark', 'light'] as XpTheme[])('XamPulse %s chart graphics contrast', (theme) => {
  const p = XP_PALETTE[theme];
  const c = XP_CHART[theme];
  it.each([['series1', c.series1], ['series2', c.series2], ['fillCrit', c.fillCrit]] as const)('%s is at least 3:1 on the page and card', (_name, colour) => {
    expect(contrastRatio(colour, p.bg)).toBeGreaterThanOrEqual(3);
    expect(contrastRatio(colour, p.surface)).toBeGreaterThanOrEqual(3);
  });
});

// Every line colour, the grey for series 7 on included, is a graphic: 3:1 on each surface a chart can sit on. Six distinct
// colours, none of them a status red.
describe.each(['dark', 'light'] as XpTheme[])('XamPulse %s line series', (theme) => {
  const p = XP_PALETTE[theme];
  const { lines, other } = XP_LINES[theme];
  it.each([...lines, other].map((c) => [c]))('%s is at least 3:1 on the page, card and inset surfaces', (colour) => {
    BACKGROUNDS.forEach((bg) => expect(contrastRatio(colour, p[bg]), `${colour} on ${bg}`).toBeGreaterThanOrEqual(3));
  });
  it('has six distinct colours and none is a status red', () => {
    expect(new Set(lines).size).toBe(6);
    [p.crit, XP_CHART[theme].fillCrit].forEach((red) => expect(lines).not.toContain(red));
  });
});

// The service map's lines and dots sit on the card. Every line colour, and whatever outlines a dot (the ring of the pale
// green one, the red one itself), is 3:1 on it; failure colours are not the grey of a healthy line.
describe.each(['dark', 'light'] as XpTheme[])('XamPulse %s service map', (theme) => {
  const p = XP_PALETTE[theme];
  const m = XP_SMAP[theme];
  it.each([['line', m.line], ['lit', m.lit], ['warn', m.warn], ['crit', m.crit], ['passRing', m.passRing], ['fail', m.fail]] as const)('%s is at least 3:1 on the page and card', (_name, colour) => {
    expect(contrastRatio(colour, p.bg)).toBeGreaterThanOrEqual(3);
    expect(contrastRatio(colour, p.surface)).toBeGreaterThanOrEqual(3);
  });
  it('a passed and a failed call are different colours, and failing lines are not grey', () => {
    expect(m.pass).not.toBe(m.fail);
    expect(new Set([m.line, m.warn, m.crit]).size).toBe(3);
  });
});

// The coverage bars' segments sit on the card. Monitored, seen in traffic and offline are graphics, 3:1 on the page and
// card. The stale amber is a status colour under 3:1 on white by design, like --xp-fill-warn: its count is always written
// under the bar. The grey of "inventory only" is the quiet remainder, lighter than every state against the card.
// Colour-blind separation is checked with dataviz validate_palette (see xampulse.css).
describe.each(['dark', 'light'] as XpTheme[])('XamPulse %s visibility state fills', (theme) => {
  const p = XP_PALETTE[theme];
  const v = XP_VIS[theme];
  const hues = [['monitored', v.monitored], ['observed', v.observed], ['stale', v.stale], ['offline', v.offline]] as const;
  it.each(hues.filter(([name]) => name !== 'stale'))('%s is at least 3:1 on the page and card', (_name, colour) => {
    expect(contrastRatio(colour, p.bg)).toBeGreaterThanOrEqual(3);
    expect(contrastRatio(colour, p.surface)).toBeGreaterThanOrEqual(3);
  });
  it('has four distinct hues, and the inventory grey is quieter than each', () => {
    expect(new Set(hues.map(([, c]) => c)).size).toBe(4);
    hues.forEach(([name, c]) => expect(contrastRatio(v.discovered, p.surface), name).toBeLessThan(contrastRatio(c, p.surface)));
  });
});
