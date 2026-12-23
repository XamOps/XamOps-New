/**
 * Client-side list filters, on the model of the XamLens "More filters" panel: per dimension, a set of values and a mode.
 * Include keeps the rows whose value is one of them; Exclude drops those rows. A dimension with no values filters
 * nothing, and dimensions combine with AND.
 */
export type FilterMode = 'include' | 'exclude';
export interface FilterSelection { mode: FilterMode; values: string[] }
export type FilterState = Readonly<Record<string, FilterSelection>>;

export interface FilterOption {
  value: string; label: string; count: number;
  /** A second, smaller line under the label in the mono face (a host's instance id under its name). Searched too. */
  detail?: string;
}
export interface FilterDimension {
  key: string;
  label: string;
  /** The values on the list, then any selected value the list no longer has (count 0), so it can still be cleared. */
  options: FilterOption[];
  /** Values a machine wrote (ids, images): shown in the mono face. */
  mono?: boolean;
  /** Only Include: the page reads the values as the ones to show (the APM page's hosts), so there is no Exclude. */
  includeOnly?: boolean;
}

const EMPTY: FilterSelection = { mode: 'include', values: [] };
const selectionOf = (state: FilterState, key: string): FilterSelection => state[key] ?? EMPTY;

/** Adds the value to the dimension, or removes it when it is already there. */
export function toggleValue(state: FilterState, key: string, value: string): FilterState {
  const { mode, values } = selectionOf(state, key);
  return { ...state, [key]: { mode, values: values.includes(value) ? values.filter((v) => v !== value) : [...values, value] } };
}

/** Replaces the dimension's values, keeping its mode. */
export function setValues(state: FilterState, key: string, values: readonly string[]): FilterState {
  return { ...state, [key]: { mode: selectionOf(state, key).mode, values: Array.from(new Set(values)) } };
}

/** Switches the dimension between Include and Exclude, keeping its values. */
export function setMode(state: FilterState, key: string, mode: FilterMode): FilterState {
  const current = selectionOf(state, key);
  return current.mode === mode ? state : { ...state, [key]: { mode, values: current.values } };
}

/** Drops the dimension's values and mode. */
export function clearDimension(state: FilterState, key: string): FilterState {
  if (!(key in state)) return state;
  const next = { ...state };
  delete next[key];
  return next;
}

/** True when at least one dimension has a value. */
export const hasActiveFilters = (state: FilterState): boolean => Object.values(state).some((s) => s.values.length > 0);

/** Whether a row passes every dimension, given the row's value for each one. */
export function matchesFilters(state: FilterState, valueOf: (key: string) => string): boolean {
  return Object.entries(state).every(([key, { mode, values }]) => {
    if (values.length === 0) return true;
    const hit = values.includes(valueOf(key));
    return mode === 'include' ? hit : !hit;
  });
}

/**
 * One dimension's options: each distinct value with how many rows have it, plus the selected values no row has
 * (count 0). Ordered by `compare`, by default most rows first, then by label.
 */
export function countOptions(
  values: readonly string[],
  selected: readonly string[],
  labelOf: (value: string) => string,
  compare: (a: FilterOption, b: FilterOption) => number = (a, b) => b.count - a.count || a.label.localeCompare(b.label),
): FilterOption[] {
  const counts = new Map<string, number>();
  values.forEach((v) => counts.set(v, (counts.get(v) ?? 0) + 1));
  selected.forEach((v) => { if (!counts.has(v)) counts.set(v, 0); });
  return Array.from(counts, ([value, count]) => ({ value, label: labelOf(value), count })).sort(compare);
}
