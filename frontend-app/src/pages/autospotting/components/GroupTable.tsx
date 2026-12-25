import React, { useMemo, useState } from 'react';
import type { CostFigure, CostPeriod, CostView, GroupRow } from '../../../api/autospottingApi';
import type { ProviderAdapter } from '../adapters/types';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
import { Icon } from '@iconify/react';
import StateBadge from './StateBadge';
import { expectedBackOnSpot, isManagedRow, isManagedState, pauseLabelOfRow } from './savingsPause';
import { CARD, MUTED, TABLE, TD as TD_BASE, TH as TH_BASE, THEAD_ROW } from './theme';
/** Tighter horizontal padding than the page tables, (the detail drawer overlays the page). */
const TH = TH_BASE.replace('px-5', 'px-2 first:pl-4 last:pr-4');
const TD = TD_BASE.replace('px-5', 'px-2 first:pl-4 last:pr-4');

/** The Est./mo column stays in view when the table scrolls sideways; the shadow shows there is more to the left. */
const STICKY = 'sticky right-0 bg-white shadow-[-8px_0_8px_-8px_rgba(0,0,0,0.18)]';
export const rowKey = (r: GroupRow): string => r.id ?? `${r.location}/${r.groupKey}`;

/** Estimated savings descending; unpriced and empty rows last. A paused group (fallback, reverted) saves 0 now. */
export function sortRows(rows: GroupRow[], dir: 'desc' | 'asc' = 'desc'): GroupRow[] {
  const val = (r: GroupRow) =>
    !isManagedRow(r) ? null : pauseLabelOfRow(r) ? 0 : r.monthlySavings === null || r.monthlySavings === undefined ? null : r.monthlySavings;
  return [...rows].sort((a, b) => {
    const av = val(a);
    const bv = val(b);
    if (av === null && bv === null) return a.name.localeCompare(b.name);
    if (av === null) return 1;
    if (bv === null) return -1;
    return dir === 'desc' ? bv - av : av - bv;
  });
}

interface GroupTableProps {
  rows: GroupRow[];
  adapter: ProviderAdapter;
  selectedKey: string | null;
  onSelect: (row: GroupRow) => void;
  /** AWS only: the cost estimate for the month so far (three columns). undefined hides them; null shows "--" while loading. */
  cost?: CostView | null;
  /** The cost period of the three cost columns; the savings summary above owns the one toggle. */
  period?: CostPeriod;
}

const COST_PERIODS: { id: CostPeriod; label: string; short: string }[] = [
  { id: 'TODAY', label: 'Today', short: 'today' },
  { id: 'MONTH_TO_DATE', label: 'Month to date', short: 'MTD' },
  { id: 'PROJECTED_MONTH', label: 'Projected month', short: 'projected' },
];
/** One cost cell of the month so far: the amount, "Not priced" with its reason as a tooltip, or "--". */
function costCell(fig: CostFigure | undefined, pick: 'onDemandCost' | 'youPay' | 'saved', currency: string): React.ReactNode {
  if (!fig) return '--';
  if (fig.status !== 'PRICED') return <span title={fig.reason ?? undefined}>{NOT_PRICED}</span>;
  const m = fig[pick];
  if (!m) return '--';
  const text = formatMoney(Number(m.amount), currency);
  if (pick !== 'saved') return text;
  return (
    <>
      {text}
      {fig.savedPercent !== null && fig.savedPercent !== undefined && (
        <span className="ml-1 text-[11px] font-normal">({fig.savedPercent.toFixed(1)}%)</span>
      )}
    </>
  );
}

/**
 * The group table (design-ux-ops.md §2.2, §2.7). No action buttons in rows. The name cell is the
 * keyboard route to the detail panel, and the Est./mo header is a sort button with aria-sort.
 */
export const GroupTable: React.FC<GroupTableProps> = ({ rows, adapter, selectedKey, onSelect, cost, period = 'MONTH_TO_DATE' }) => {
  const [dir, setDir] = useState<'desc' | 'asc'>('desc');
  const short = COST_PERIODS.find(p => p.id === period)?.short ?? 'MTD';
  const costById = useMemo(() => new Map((cost?.groups ?? []).map(g => [g.groupId, g])), [cost]);
  const sorted = useMemo(() => sortRows(rows, dir), [rows, dir]);
  return (
    <div className={`${CARD} overflow-x-auto`}>
    <table className={TABLE}>
      <caption className="sr-only">{`${adapter.groupNoun}s`}</caption>
      <thead>
        <tr className={THEAD_ROW}>
          <th scope="col" className={TH}>
            Group
          </th>
          <th scope="col" className={TH}>
            {adapter.locationLabel}
          </th>
          <th scope="col" className={TH}>
            State
          </th>
          <th scope="col" className={TH}>
            Desired
          </th>
          {adapter.columns.map(c => (
            <th key={c.id} scope="col" className={TH}>
              {c.header}
            </th>
          ))}
          {cost !== undefined && (
            <>
              <th scope="col" className={`${TH} text-right`}>
                {`On-Demand ${short}`}
              </th>
              <th scope="col" className={`${TH} text-right`}>
                {`You pay ${short}`}
              </th>
              <th scope="col" className={`${TH} text-right`}>
                {`You save ${short}`}
              </th>
            </>
          )}
          <th scope="col" aria-sort={dir === 'desc' ? 'descending' : 'ascending'} className={`${TH} text-right ${STICKY}`}>
            <button
              type="button"
              onClick={() => setDir(d => (d === 'desc' ? 'asc' : 'desc'))}
              className="inline-flex items-center gap-0.5 rounded font-semibold uppercase tracking-wide hover:text-[rgba(0,0,0,0.88)] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300"
            >
              Est./mo
              <Icon icon={dir === 'desc' ? 'mdi:arrow-down' : 'mdi:arrow-up'} width={12} aria-hidden="true" />
            </button>
          </th>
        </tr>
      </thead>
      <tbody>
        {sorted.map(r => {
          const key = rowKey(r);
          const selected = key === selectedKey;
          return (
            <tr
              key={key}
              aria-selected={selected}
              onClick={() => onSelect(r)}
              className={`cursor-pointer border-t border-[rgba(0,0,0,0.04)] transition-colors ${
                selected ? 'bg-indigo-50/60' : 'hover:bg-[rgba(0,0,0,0.015)]'
              }`}
            >
              <td className={TD}>
                <button
                  type="button"
                  data-row-key={key}
                  className={`rounded text-left font-semibold hover:text-indigo-700 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300 ${
                    selected ? 'text-indigo-700' : 'text-[rgba(0,0,0,0.88)]'
                  }`}
                  onClick={e => {
                    e.stopPropagation();
                    onSelect(r);
                  }}
                >
                  {r.name}
                </button>
              </td>
              <td className={`${TD} ${MUTED}`}>{r.location}</td>
              <td className={TD}>
                <StateBadge row={r} />
                {r.state === 'UNMANAGED' && !r.enableAllowed && r.blockers.length > 0 && (
                  <span
                    data-testid="ineligible-reason"
                    title={r.blockers.map(b => b.text).join('\n')}
                    className={`mt-0.5 block max-w-[220px] truncate text-[11px] font-normal ${MUTED}`}
                  >
                    {r.blockers[0].text}
                  </span>
                )}
              </td>
              <td className={`${TD} tabular-nums`}>{r.desired ?? '--'}</td>
              {adapter.columns.map(c => (
                <td key={c.id} className={TD}>
                  {c.render(r)}
                </td>
              ))}
              {cost !== undefined && (
                <>
                  <td className={`${TD} text-right tabular-nums`} data-testid="cost-od">
                    {costCell(r.id && isManagedState(r.state) ? costById.get(r.id)?.periods[period] : undefined, 'onDemandCost', cost?.currency ?? 'USD')}
                  </td>
                  <td className={`${TD} text-right tabular-nums`} data-testid="cost-pay">
                    {costCell(r.id && isManagedState(r.state) ? costById.get(r.id)?.periods[period] : undefined, 'youPay', cost?.currency ?? 'USD')}
                  </td>
                  <td className={`${TD} text-right tabular-nums text-emerald-700`} data-testid="cost-save">
                    {costCell(r.id && isManagedState(r.state) ? costById.get(r.id)?.periods[period] : undefined, 'saved', cost?.currency ?? 'USD')}
                  </td>
                </>
              )}
              {r.removedFromAws ? (
                <td className={`${TD} text-right ${MUTED} ${STICKY}`} data-testid="est-removed">
                  Removed from AWS
                </td>
              ) : pauseLabelOfRow(r) ? (
                <td className={`${TD} text-right tabular-nums ${STICKY}`} data-testid="est-paused">
                  <span className={`font-semibold ${MUTED}`}>{formatMoney(0, 'USD')}</span>
                  <span className="block whitespace-normal text-[11px] font-semibold text-amber-800">{pauseLabelOfRow(r)}</span>
                  {!r.savingsUnknown && r.monthlySavings !== null && r.monthlySavings !== undefined && (
                    <span className={`block max-w-[140px] whitespace-normal text-[11px] ${MUTED}`}>{expectedBackOnSpot(formatMoney(r.monthlySavings, 'USD'))}</span>
                  )}
                </td>
              ) : !isManagedState(r.state) ? (
                <td className={`${TD} text-right ${MUTED} ${STICKY}`} data-testid="est-unmanaged">
                  Not managed
                </td>
              ) : (
              <td className={`${TD} text-right font-semibold tabular-nums ${STICKY} ${!r.savingsUnknown && r.monthlySavings ? 'text-emerald-700' : MUTED}`}>
                {r.savingsUnknown
                  ? NOT_PRICED
                  : r.monthlySavings === null || r.monthlySavings === undefined
                    ? '--'
                    : formatMoney(r.monthlySavings, 'USD')}
              </td>
              )}
            </tr>
          );
        })}
      </tbody>
    </table>
    </div>
  );
};

export default GroupTable;
