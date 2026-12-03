/**
 * The Containers list's "Add filter" dimensions: status, host, image, container name and, across accounts, account.
 * They filter the rows of the loaded page, as the All / Needs attention / Healthy switch does.
 */
import type { XpContainerRow } from '../../types/xampulse';
import type { ContainerRowHealth, ContainerRowState } from './containerHealth';
import { countOptions, type FilterDimension, type FilterOption, type FilterState } from './listFilters';

export interface ContainerFilterRow { c: XpContainerRow; h: Pick<ContainerRowHealth, 'state'> }

/** Worst first, the order the status pills rank in; labels as the pills show them. */
const STATUS: [ContainerRowState, string][] = [['CRIT', 'Critical'], ['WARN', 'Warning'], ['STALE', 'Not reporting'], ['NO_DATA', 'No data'], ['OK', 'Healthy']];
const STATUS_LABEL = new Map(STATUS);
const STATUS_RANK = new Map(STATUS.map(([state], i) => [state as string, i]));
const byStatusRank = (a: FilterOption, b: FilterOption): number => (STATUS_RANK.get(a.value) ?? 99) - (STATUS_RANK.get(b.value) ?? 99);

export const IMAGE_NOT_REPORTED = 'Not reported';

/** The row's value for one dimension. A row with no image has the value ''. */
export function containerFilterValue(row: ContainerFilterRow, key: string): string {
  switch (key) {
    case 'status': return row.h.state;
    case 'host': return row.c.instanceId;
    case 'image': return row.c.image ?? '';
    case 'name': return row.c.name;
    case 'account': return String(row.c.accountId);
    default: return '';
  }
}

/**
 * The dimensions with their options from the given rows. Account is listed when `accountName` is given (more than one
 * account in view) or when it still holds a selection, so a filter never applies without being shown.
 */
export function containerFilterDimensions(rows: readonly ContainerFilterRow[], filters: FilterState, accountName?: (id: number) => string): FilterDimension[] {
  const options = (key: string, labelOf: (value: string) => string, compare?: (a: FilterOption, b: FilterOption) => number) =>
    countOptions(rows.map((row) => containerFilterValue(row, key)), filters[key]?.values ?? [], labelOf, compare);
  const dimensions: FilterDimension[] = [
    { key: 'status', label: 'Status', options: options('status', (v) => STATUS_LABEL.get(v as ContainerRowState) ?? v, byStatusRank) },
    { key: 'host', label: 'Host', mono: true, options: options('host', (v) => v) },
    { key: 'image', label: 'Image', mono: true, options: options('image', (v) => v || IMAGE_NOT_REPORTED) },
    { key: 'name', label: 'Container', options: options('name', (v) => v) },
  ];
  if (accountName || (filters.account?.values.length ?? 0) > 0) {
    dimensions.push({ key: 'account', label: 'Account', options: options('account', (v) => (accountName ? accountName(Number(v)) : `Account ${v}`)) });
  }
  return dimensions;
}
