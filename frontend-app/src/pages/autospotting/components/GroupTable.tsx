import React, { useMemo, useState } from 'react';
import { Icon } from '@iconify/react';
import type { CostPeriod, CostView, GroupRow } from '../../../api/autospottingApi';
import type { ProviderAdapter } from '../adapters/types';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
import StateBadge from './StateBadge';
import { CopyOnly, ShortNameText } from './ShortName';
import { expectedBackOnSpot, isManagedRow, pauseLabelOfRow } from './savingsPause';
import { plainStateOf, type RowAction } from './plainState';
import { previewView } from './readOnlyPreview';
import { READ_ONLY_PREVIEW_CAPTION } from './reasons';
import { BTN_PRIMARY, BTN_SECONDARY, CARD, MUTED, TABLE, TD as TD_BASE, TH as TH_BASE, THEAD_ROW } from './theme';
/** Tighter horizontal padding than the page tables (the detail drawer overlays the page). */
const TH = TH_BASE.replace('px-5', 'px-3 first:pl-4 last:pr-4');
const TD = TD_BASE.replace('px-5', 'px-3 first:pl-4 last:pr-4').replace('whitespace-nowrap ', '');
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
/** Live capacity per group id (AWS), from the insights read. */
export type SpotCounts = Map<string, { spotNow: number | null; onDemandNow: number | null }>;
interface GroupTableProps {
  rows: GroupRow[];
  adapter: ProviderAdapter;
  selectedKey: string | null;
  onSelect: (row: GroupRow) => void;
  onRowAction?: RowAction;
  /** AWS only: the cost estimate. undefined hides Saved MTD; null shows "--" while loading. */
  cost?: CostView | null;
  period?: CostPeriod;
  spotCounts?: SpotCounts;
  /** Interruptions in the last 7 days per group id; a missing id is "Not tracked". undefined hides the column. */
  interruptions?: Map<string, number | null>;
  /** A read-only account that can enable AutoSpotting only: each row's own reason, no read-only wording, no action. */
  preview?: boolean;
}
/** The Saved MTD cell: the amount, "Not priced" with its reason as a tooltip, or "--". */
function savedCell(cost: CostView | null | undefined, r: GroupRow, period: CostPeriod): React.ReactNode {
  if (!r.id || !isManagedRow(r) || !cost) return '--';
  const fig = cost.groups.find(g => g.groupId === r.id)?.periods[period];
  if (!fig) return '--';
  if (fig.status !== 'PRICED') return <span title={fig.reason ?? undefined}>{NOT_PRICED}</span>;
  if (!fig.saved) return '--';
  return formatMoney(Number(fig.saved.amount), cost.currency);
}
/**
 * The group table of the redesign: Group (short mono name with a copy button), State (dot, label, reason), On Spot
 * bar, Interr. 7d, Saved MTD, Saves/mo (estimate) and one next-step Action. The name cell and the action button are
 * the keyboard routes to the drawer; the Saves/mo header sorts. Every number is read from the account's own data.
 */
export const GroupTable: React.FC<GroupTableProps> = ({ rows, adapter, selectedKey, onSelect, onRowAction, cost, period = 'MONTH_TO_DATE', spotCounts, interruptions, preview = false }) => {
  const [dir, setDir] = useState<'desc' | 'asc'>('desc');
  const sorted = useMemo(() => sortRows(rows, dir), [rows, dir]);
  const short = period === 'TODAY' ? 'today' : period === 'PROJECTED_MONTH' ? 'projected' : 'MTD';
  return (
    <div className={`${CARD} overflow-x-auto`}>
      <table className={TABLE}>
        <caption className="sr-only">
          {preview ? READ_ONLY_PREVIEW_CAPTION : `${adapter.groupNoun}s`}
        </caption>
        <thead>
          <tr className={THEAD_ROW}>
            <th scope="col" className={TH}>Group</th>
            <th scope="col" className={TH}>State</th>
            <th scope="col" className={TH}>On Spot</th>
            {interruptions !== undefined && <th scope="col" className={`${TH} text-right`}>Interr. 7d</th>}
            {cost !== undefined && <th scope="col" className={`${TH} text-right`}>{`Saved ${short}`}</th>}
            <th scope="col" aria-sort={dir === 'desc' ? 'descending' : 'ascending'} className={`${TH} text-right`}>
              <button
                type="button"
                onClick={() => setDir(d => (d === 'desc' ? 'asc' : 'desc'))}
                className="inline-flex items-center gap-0.5 rounded font-semibold uppercase tracking-wide hover:text-neutral-900 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-600"
              >
                Saves/mo est.
                <Icon icon={dir === 'desc' ? 'mdi:arrow-down' : 'mdi:arrow-up'} width={12} aria-hidden="true" />
              </button>
            </th>
            <th scope="col" className={`${TH} text-right`}><span className="sr-only">Next step</span></th>
          </tr>
        </thead>
        <tbody>
          {sorted.map(r => {
            const key = rowKey(r);
            const selected = key === selectedKey;
            const view = preview ? previewView(r) : null;
            const shown = view?.row ?? r;
            const plain = view?.plain ?? plainStateOf(r);
            const counts = r.id ? spotCounts?.get(r.id) : undefined;
            const managed = isManagedRow(r);
            const tracked = counts && counts.spotNow !== null && counts.onDemandNow !== null;
            const total = tracked ? (counts.spotNow as number) + (counts.onDemandNow as number) : 0;
            const pct = tracked && total > 0 ? Math.round(((counts.spotNow as number) / total) * 100) : null;
            const next = plain.next;
            return (
              <tr
                key={key}
                aria-selected={selected}
                onClick={() => onSelect(r)}
                className={`cursor-pointer border-t border-neutral-100 align-top transition-colors ${selected ? 'bg-neutral-100' : 'hover:bg-neutral-50'}`}
              >
                <td className={TD}>
                  <div className="flex min-w-0 items-center gap-1">
                    <button
                      type="button"
                      data-row-key={key}
                      title={r.name}
                      className="min-w-0 truncate rounded text-left font-mono text-[12px] font-semibold text-indigo-700 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-600"
                      onClick={e => {
                        e.stopPropagation();
                        onSelect(r);
                      }}
                    >
                      <ShortNameText name={r.name} />
                    </button>
                    <CopyOnly name={r.name} />
                  </div>
                  <span className={`block text-[12px] ${MUTED}`}>{`${r.location}${r.desired !== null && r.desired !== undefined ? ` · ${r.desired} inst.` : ''}`}</span>
                </td>
                <td className={TD}>
                  <StateBadge row={shown} />
                  <span className={`mt-0.5 block max-w-[240px] whitespace-normal text-[12px] ${MUTED}`} data-testid={r.state === 'UNMANAGED' && !shown.enableAllowed ? 'ineligible-reason' : 'state-reason'} title={shown.blockers.map(b => b.text).join('\n') || undefined}>
                    {plain.reason}
                  </span>
                </td>
                <td className={`${TD} min-w-[120px]`} data-testid="on-spot">
                  {!managed ? (
                    <span className={MUTED}>--</span>
                  ) : pct === null ? (
                    <span className={MUTED}>Not tracked</span>
                  ) : (
                    <>
                      <div className="h-1 w-24 rounded-sm bg-neutral-200" role="img" aria-label={`${pct} percent on Spot`}>
                        <div className="h-1 rounded-sm bg-green-600" style={{ width: `${pct}%` }} />
                      </div>
                      <span className="mt-1 block text-[12px] tabular-nums">{`${counts?.spotNow}/${r.desired ?? total}`}</span>
                    </>
                  )}
                </td>
                {interruptions !== undefined && (
                  <td className={`${TD} text-right tabular-nums`} data-testid="interr-7d">
                    {!managed || !r.id ? '--' : interruptions.get(r.id) ?? <span className={MUTED}>Not tracked</span>}
                  </td>
                )}
                {cost !== undefined && (
                  <td className={`${TD} text-right tabular-nums text-green-700`} data-testid="cost-save">
                    {savedCell(cost, r, period)}
                  </td>
                )}
                {r.removedFromAws ? (
                  <td className={`${TD} text-right ${MUTED}`} data-testid="est-removed">Removed from AWS</td>
                ) : pauseLabelOfRow(r) ? (
                  <td className={`${TD} text-right tabular-nums`} data-testid="est-paused">
                    <span className={`font-semibold ${MUTED}`}>{formatMoney(0, 'USD')}</span>
                    <span className="block whitespace-normal text-[12px] font-semibold text-amber-700">{pauseLabelOfRow(r)}</span>
                    {!r.savingsUnknown && r.monthlySavings !== null && r.monthlySavings !== undefined && (
                      <span className={`block max-w-[150px] whitespace-normal text-[12px] font-normal ${MUTED}`}>{expectedBackOnSpot(formatMoney(r.monthlySavings, 'USD'))}</span>
                    )}
                  </td>
                ) : !managed ? (
                  <td className={`${TD} text-right ${MUTED}`} data-testid="est-unmanaged">Not managed</td>
                ) : (
                  <td className={`${TD} text-right font-semibold tabular-nums ${!r.savingsUnknown && r.monthlySavings ? 'text-green-700' : MUTED}`}>
                    {r.savingsUnknown ? NOT_PRICED : r.monthlySavings === null || r.monthlySavings === undefined ? '--' : formatMoney(r.monthlySavings, 'USD')}
                  </td>
                )}
                <td className={`${TD} text-right`}>
                  {next && (
                    <button
                      type="button"
                      onClick={e => {
                        e.stopPropagation();
                        if (onRowAction) onRowAction(r, next);
                        else onSelect(r);
                      }}
                      className={next.primary ? BTN_PRIMARY : BTN_SECONDARY}
                    >
                      {next.label}
                    </button>
                  )}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
};
export default GroupTable;
