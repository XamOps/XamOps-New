/**
 * The Logs page's "Add filter" panel, kept in the query: a dimension's selection is the query's top-level
 * `field:value`, `field:(a OR b)` or `-field:...` terms for that field, and changing it rewrites only those terms.
 * Terms inside parentheses, next to OR or NOT, with a comparison (`severity:>=warn`), or a field holding both
 * included and excluded values are left alone: the panel does not show them and never rewrites them.
 */
import type { XpLogFacetsResponse } from '../../types/xampulse';
import { quoteIfNeeded } from './filterDsl';
import type { FilterDimension, FilterMode, FilterOption, FilterSelection, FilterState } from './listFilters';

/** The facet fields the panel offers, in its order. */
const DIMENSIONS: { key: string; label: string; mono?: boolean }[] = [
  { key: 'severity', label: 'Severity' },
  { key: 'service', label: 'Service' },
  { key: 'container', label: 'Container' },
  { key: 'instance_id', label: 'Host', mono: true },
  { key: 'region', label: 'Region' },
  { key: 'source', label: 'Source' },
];

/** Query field names (with the DSL's aliases) to the facet field they filter. */
const FIELD_KEY: Record<string, string> = {
  severity: 'severity', level: 'severity', service: 'service', container: 'container',
  instance: 'instance_id', instance_id: 'instance_id', host: 'instance_id', region: 'region', source: 'source',
};

const SEVERITY_RANK = ['FATAL', 'ERROR', 'WARN', 'INFO', 'DEBUG', 'TRACE'];
const SEVERITY_ALIAS: Record<string, string> = { WARNING: 'WARN', ERR: 'ERROR', CRITICAL: 'FATAL' };

/** Same split as the query chips: quoted phrases and field:(a OR b) lists stay whole. */
const TOKEN = /-?[\w.]+:(?:"[^"]*"|\([^)]*\)|\S+)|"[^"]*"|\S+/g;
const FIELD_TERM = /^(-?)([A-Za-z_][\w.]*):(.+)$/;

function unquote(v: string): string | null {
  if (v.length >= 2 && v.startsWith('"') && v.endsWith('"')) return v.slice(1, -1).replace(/\\(.)/g, '$1');
  return /["()]/.test(v) ? null : v;
}

/** The values of a field term, or null when the panel cannot hold them (a comparison, stray parentheses). */
function valuesOf(key: string, raw: string): string[] | null {
  let values: (string | null)[];
  if (raw.startsWith('(') && raw.endsWith(')')) values = raw.slice(1, -1).trim().split(/\s+OR\s+/).map(unquote);
  else values = [unquote(raw)];
  if (values.some((v) => !v)) return null;
  if (key !== 'severity') return values as string[];
  if (values.some((v) => /^[<>]/.test(v as string))) return null;
  return (values as string[]).map((v) => { const u = v.toUpperCase(); return SEVERITY_ALIAS[u] ?? u; });
}

/** How far a token moves the parenthesis depth, ignoring quoted text and a field's own value list. */
function depthDelta(token: string): number {
  const bare = token.replace(/"[^"]*"/g, '').replace(/:\([^)]*\)/, ':');
  return (bare.match(/\(/g)?.length ?? 0) - (bare.match(/\)/g)?.length ?? 0);
}

interface Term { index: number; key: string; mode: FilterMode; values: string[] }

/** The query's tokens, the panel's terms among them, and whether the query has an OR at its top level. */
function read(query: string): { tokens: string[]; terms: Term[]; topLevelOr: boolean } {
  const tokens = query.match(TOKEN) ?? [];
  const found: Term[] = [];
  let depth = 0;
  let topLevelOr = false;
  tokens.forEach((token, index) => {
    if (depth === 0 && token === 'OR') topLevelOr = true;
    const field = FIELD_TERM.exec(token);
    const key = field ? FIELD_KEY[field[2].toLowerCase()] : undefined;
    const delta = depthDelta(token);
    if (field && key && depth === 0 && delta === 0) {
      const prev = tokens[index - 1];
      const next = tokens[index + 1];
      const values = valuesOf(key, field[3]);
      if (values && prev !== 'OR' && prev !== 'NOT' && next !== 'OR') found.push({ index, key, mode: field[1] ? 'exclude' : 'include', values });
    }
    depth = Math.max(0, depth + delta);
  });
  if (topLevelOr) return { tokens, terms: [], topLevelOr };
  const mixed = new Set(found.filter((t) => found.some((o) => o.key === t.key && o.mode !== t.mode)).map((t) => t.key));
  return { tokens, terms: found.filter((t) => !mixed.has(t.key)), topLevelOr };
}

/** The panel's selections in the query. */
export function logFiltersFromQuery(query: string): FilterState {
  const state: Record<string, FilterSelection> = {};
  read(query).terms.forEach(({ key, mode, values }) => {
    const current = state[key]?.values ?? [];
    state[key] = { mode, values: Array.from(new Set([...current, ...values])) };
  });
  return state;
}

/** The query without any of the panel's terms: the search the panel's values and counts come from. */
export function queryWithoutLogFilters(query: string): string {
  const { tokens, terms } = read(query);
  const drop = new Set(terms.map((t) => t.index));
  return tokens.filter((_, i) => !drop.has(i)).join(' ');
}

const same = (a: FilterSelection | undefined, b: FilterSelection | undefined): boolean => {
  const av = a?.values ?? [];
  const bv = b?.values ?? [];
  if (av.length === 0 && bv.length === 0) return true;
  return a?.mode === b?.mode && av.length === bv.length && av.every((v) => bv.includes(v));
};

function render(key: string, { mode, values }: FilterSelection): string {
  const value = values.length === 1 ? quoteIfNeeded(values[0]) : `(${values.map(quoteIfNeeded).join(' OR ')})`;
  return `${mode === 'exclude' ? '-' : ''}${key}:${value}`;
}

/**
 * The query with the panel's selections applied. Only the fields whose selection changed are rewritten: their terms
 * are removed and, when values remain, one term per field is added at the end. Everything else stays as typed.
 */
export function applyLogFilters(query: string, next: FilterState): string {
  const current = logFiltersFromQuery(query);
  const changed = DIMENSIONS.map((d) => d.key).filter((key) => !same(current[key], next[key]));
  if (changed.length === 0) return query;
  const { tokens, terms, topLevelOr } = read(query);
  const drop = new Set(terms.filter((t) => changed.includes(t.key)).map((t) => t.index));
  const rest = tokens.filter((_, i) => !drop.has(i)).join(' ');
  const added = changed.filter((key) => (next[key]?.values.length ?? 0) > 0).map((key) => render(key, next[key]));
  if (added.length === 0) return rest;
  if (rest === '') return added.join(' ');
  return `${topLevelOr ? `(${rest})` : rest} ${added.join(' ')}`;
}

/**
 * The panel's dimensions, with each field's values and counts from the facets of the search without the panel's own
 * filters, so picking a value never hides its siblings. Selected values the facets lack are listed with count 0.
 * A host with a name in `hostNames` shows the name with its instance id under it; the filter still uses the id.
 */
export function logFilterDimensions(facets: XpLogFacetsResponse | undefined, filters: FilterState, hostNames: Readonly<Record<string, string>> = {}): FilterDimension[] {
  return DIMENSIONS.map(({ key, label, mono }) => {
    const counts = new Map<string, number>();
    facets?.facets.find((f) => f.field === key)?.values.forEach((v) => counts.set(v.value, v.count));
    (filters[key]?.values ?? []).forEach((v) => { if (!counts.has(v)) counts.set(v, 0); });
    const options: FilterOption[] = Array.from(counts, ([value, count]) => {
      const name = key === 'instance_id' ? hostNames[value] : undefined;
      return name ? { value, label: name, detail: value, count } : { value, label: value, count };
    });
    if (key === 'severity') {
      const rank = (v: string) => { const i = SEVERITY_RANK.indexOf(v); return i < 0 ? 99 : i; };
      options.sort((a, b) => rank(a.value) - rank(b.value));
    }
    return { key, label, mono, options };
  });
}
