/**
 * Design-system scan for the AutoSpotting pages (design-ux-ops.md §2.4, AC-UI-05, revised 2026-12-25): the
 * mockup's black/white/grey look (mockup-spec.md), colour only for state. Allowed class scales: neutral (and
 * white/black), green (saving), amber (attention), blue (starting), red (danger), orange (the fallback shade).
 * The old indigo house style is banned here. No gradients, no raw hex except in components/asTokens.ts and then only
 * the mockup's palette, no rgb() except translucent black, no emoji, no Font Awesome, no currency symbols on USD
 * figures. Scans every non-test source file under pages/autospotting and components/RispCoverage.
 */
import { describe, it, expect } from 'vitest';
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';

const ROOT = join(__dirname, '..');
const RISP = join(__dirname, '..', '..', '..', 'components', 'RispCoverage');
const TOKENS = join('components', 'asTokens.ts');
const MOCKUP_HEX = new Set(
  ['F5F5F5', 'FFFFFF', 'E5E5E5', 'F0F0F0', 'FAFAFA', '171717', '525252', '737373', 'A3A3A3', '404040', '16A34A', '15803D', 'D97706', 'B45309', '2563EB', 'B91C1C', 'D4D4D4', 'FFF7ED', 'FDBA74', 'CBD5E1', '4F46E5', '4338CA', '3730A3'],
);

function sourceFiles(dir: string): string[] {
  const out: string[] = [];
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) {
      if (name === '__tests__') continue;
      out.push(...sourceFiles(full));
    } else if (/\.(ts|tsx|css)$/.test(name)) {
      out.push(full);
    }
  }
  return out;
}

/** Mockup palette: neutral greys plus state colours (green, amber, blue, red, orange for the fallback shade). */
const OFF_PALETTE_CLASS =
  /(?:^|[^a-z])(?:emerald|yellow|lime|teal|cyan|sky|violet|purple|fuchsia|pink|rose|zinc|stone|gray)-\d/;
const GRADIENT = /\bbg-gradient-|\b(?:from|via|to)-(?:[a-z]+-\d|\[)/;
const HEX = /#[0-9a-fA-F]{3,8}\b/;
const HEX_G = /#([0-9a-fA-F]{3,8})\b/g;
/** Only translucent black (`rgba(0,0,0,x)`) is allowed as a raw colour; anything else comes from the palette. */
const RAW_RGB = /\brgba?\((?!\s*0\s*,\s*0\s*,\s*0\s*,)/;
const EMOJI = /[\p{Extended_Pictographic}\u2190-\u21FF\u2300-\u23FF\u25A0-\u25FF\u2600-\u27BF\u2B00-\u2BFF\uFE0F\u20E3]/u;
const FONT_AWESOME = /\bfa[srlb]?\s+fa-|\bfa-[a-z]/;
const CURRENCY_SYMBOL = /[\u20B9\u20AC\u00A3\u00A5]/;
export function violations(text: string, file = ''): string[] {
  const found: string[] = [];
  if (OFF_PALETTE_CLASS.test(text)) found.push('colour class outside the palette');
  if (GRADIENT.test(text)) found.push('gradient');
  if (HEX.test(text)) {
    if (!file.endsWith(TOKENS)) found.push('hex colour');
    else if ([...text.matchAll(HEX_G)].some(m => !MOCKUP_HEX.has(m[1].toUpperCase()))) found.push('hex colour outside the mockup palette');
  }
  if (RAW_RGB.test(text)) found.push('raw rgb colour');
  if (EMOJI.test(text)) found.push('emoji code point');
  if (FONT_AWESOME.test(text)) found.push('Font Awesome icon');
  if (CURRENCY_SYMBOL.test(text)) found.push('currency symbol');
  return found;
}
describe('design rules (AC-UI-05, mockup colours)', () => {
  const files = [...sourceFiles(ROOT), ...sourceFiles(RISP)];

  it('scans the shell sources', () => {
    expect(files.length).toBeGreaterThan(15);
    expect(files.some(f => f.includes('RispCoverage'))).toBe(true);
  });

  it.each(files.map(f => [f.startsWith(ROOT) ? f.slice(ROOT.length + 1) : `RispCoverage/${f.slice(RISP.length + 1)}`, f]))('%s has no design-rule violations', (_name, file) => {
    expect(violations(readFileSync(file, 'utf8'), file.startsWith(ROOT) ? file.slice(ROOT.length + 1) : file)).toEqual([]);
  });

  describe('the scanner itself', () => {
    it('rejects off-palette colours, gradients, raw colours, emoji, Font Awesome and currency symbols', () => {
      expect(violations('class="text-violet-600"')).not.toEqual([]);
      expect(violations('class="bg-emerald-100"')).not.toEqual([]);
      expect(violations('class="border-purple-400"')).not.toEqual([]);
      expect(violations('class="text-zinc-500"')).not.toEqual([]);
      expect(violations('class="text-gray-500"')).not.toEqual([]);
      expect(violations('class="bg-gradient-to-r from-violet-500 to-emerald-500"')).not.toEqual([]);
      expect(violations("color: '#4f46e5'")).not.toEqual([]);
      expect(violations("color: '#171717'", 'components/Other.tsx')).not.toEqual([]);
      expect(violations("color: '#123456'", TOKENS)).not.toEqual([]);
      expect(violations('class="bg-[#111111]"')).not.toEqual([]);
      expect(violations("color: 'rgb(79, 70, 229)'")).not.toEqual([]);
      expect(violations('class="text-[rgba(255,255,255,0.7)]"')).not.toEqual([]);
      expect(violations('<i className="fa fa-magic" />')).not.toEqual([]);
      expect(violations('Save \u{1F680}')).not.toEqual([]);
      expect(violations('Done \u2705')).not.toEqual([]);
      expect(violations('\u20B9 820')).not.toEqual([]);
    });
    it('accepts the mockup palette and translucent black', () => {
      expect(violations('class="bg-neutral-900 text-white hover:bg-neutral-700"')).toEqual([]);
      expect(violations('class="bg-indigo-700 text-indigo-700 bg-slate-100 text-slate-700"')).toEqual([]);
      expect(violations('class="border-green-200 bg-green-50 text-green-700 bg-blue-600"')).toEqual([]);
      expect(violations('class="bg-amber-50 text-amber-900 bg-red-50 text-red-700 bg-orange-50"')).toEqual([]);
      expect(violations('class="text-[rgba(0,0,0,0.88)] border-neutral-200 top-2"')).toEqual([]);
      expect(violations("fill: '#D4D4D4'", TOKENS)).toEqual([]);
    });
  });
});
