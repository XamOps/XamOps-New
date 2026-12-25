import React from 'react';
import type { AnalyticsInsights, CostView, GroupRow } from '../../../api/autospottingApi';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
import { MoneyFigure, MoneyLabel } from './MoneyLabel';
import { COST_EXPLANATION } from './CostFigures';
import { CoverageNote, hasNoHours, NO_HOURS_TEXT } from './CoverageNote';
import { expectedBackOnSpot, isManagedRow, pauseLabelOfRow, summarizeSavings } from './savingsPause';
import { plainStateOf } from './plainState';
import { CARD } from './theme';
const NOT_TRACKED = 'Not tracked';
const amountOf = (m: { amount: string } | null | undefined): number | null => (m === null || m === undefined ? null : Number(m.amount));
const VALUE = "font-['Barlow_Condensed',sans-serif] text-[30px] font-semibold leading-none tabular-nums";
const LABEL = 'text-[12px] font-medium text-neutral-600';
const SUB = 'mt-1.5 text-[12px] text-neutral-600';
export interface KpiRowProps {
  rows: GroupRow[];
  /** The month-so-far cost estimate (AWS). null: this cloud has none (the forecast is the headline). undefined: still loading. */
  cost?: CostView | null;
  /** `accruingNotFinal` of the open month from the ledger read service; shown apart from the estimate. */
  accruingNotFinal?: number | null;
  /** The month so far, for "vs USD X at On-Demand, 1 to 25 Dec". */
  month: { monthName: string; day: number };
  /** Live Spot and On-Demand counts per group (AWS). */
  insights?: AnalyticsInsights | null;
  /** Interruptions in the last 7 days; null when not tracked, undefined while loading. */
  interruptions7d?: number | null;
  partial?: boolean;
  /** The cost estimate could not be read (not the same as still loading). */
  costError?: boolean;
}
/**
 * The five KPIs of the Overview in one panel: Saved this month, Saves per month, On Spot now, Needs attention,
 * Interruptions (7 days). Every money figure is an estimate (PD-21), kept apart from the billing ledger. A group
 * in fallback saves USD 0 now and is left out of the totals (F9); a group not managed is left out of everything.
 */
export const KpiRow: React.FC<KpiRowProps> = ({ rows: allRows, cost, accruingNotFinal, month, insights, interruptions7d, partial, costError }) => {
  const rows = allRows.filter(isManagedRow);
  const { total, unpriced, paused, expectedPaused } = summarizeSavings(rows);
  const currency = cost?.currency ?? 'USD';
  const fig = cost?.account?.MONTH_TO_DATE;
  const priced = fig?.status === 'PRICED';
  const saved = priced ? amountOf(fig.saved) : null;
  const od = priced ? amountOf(fig.onDemandCost) : null;
  const range = `1 to ${month.day} ${month.monthName.slice(0, 3)}`;
  const managedIds = new Set(rows.map(r => r.id).filter((x): x is string => !!x));
  const live = (insights?.groups ?? []).filter(g => managedIds.has(g.groupId) && g.spotNow !== null && g.spotNow !== undefined && g.onDemandNow !== null && g.onDemandNow !== undefined);
  const spot = live.reduce((s, g) => s + (g.spotNow ?? 0), 0);
  const running = live.reduce((s, g) => s + (g.spotNow ?? 0) + (g.onDemandNow ?? 0), 0);
  const attention = rows.filter(r => plainStateOf(r).bucket === 'attention');
  const names = attention.map(r => r.name);
  const pausedRows = rows.filter(r => pauseLabelOfRow(r));
  const pausedIds = new Set(pausedRows.map(r => r.id));
  const pausedFigs = (cost?.groups ?? []).filter(g => pausedIds.has(g.groupId)).map(g => g.periods.MONTH_TO_DATE);
  const pausedAccrued =
    pausedFigs.length > 0 && pausedFigs.every(f => f?.status === 'PRICED' && f.saved) ? pausedFigs.reduce((s, f) => s + (amountOf(f.saved) ?? 0), 0) : null;
  const suffix = partial ? ' (partial)' : '';
  return (
    <section aria-label="Key figures" data-testid="kpi-row" className={`${CARD} overflow-hidden`}>
      <div className="grid divide-neutral-100 sm:grid-cols-2 sm:divide-x lg:grid-cols-5">
        <div className="min-w-0 border-t-4 border-green-600 px-5 py-4" data-testid="kpi-saved">
          <p className={LABEL}>Saved this month</p>
          <p className={`mt-2 text-green-700 ${VALUE}`}>
            {cost === null ? (
              NOT_TRACKED
            ) : cost === undefined ? (
              costError ? NOT_PRICED : '--'
            ) : priced ? (
              <MoneyFigure amount={saved} currency={currency} label="Estimate" />
            ) : (
              NOT_PRICED
            )}
          </p>
          <p className={SUB}>
            {cost === null
              ? 'This cloud has no cost estimate yet.'
              : cost === undefined
                ? costError
                  ? 'The cost estimate could not be loaded.'
                  : 'Working out your cost...'
                : !priced
                  ? fig?.reason ?? 'The cost estimate could not be loaded.'
                  : hasNoHours(fig)
                    ? NO_HOURS_TEXT
                    : od !== null
                      ? `vs ${formatMoney(od, currency)} at On-Demand, ${range}`
                      : 'No usage in this period'}
          </p>
          <CoverageNote fig={fig} />
        </div>
        <div className="min-w-0 border-t-4 border-indigo-600 px-5 py-4" data-testid="kpi-forecast">
          <p className={LABEL}>{cost === null ? `Potential savings per month${suffix}` : `Saves per month${suffix}`}</p>
          <p className={`mt-2 text-green-700 ${VALUE}`}>
            {total === null ? (
              NOT_PRICED
            ) : (
              <>
                {formatMoney(total, 'USD')}
                <MoneyLabel label="Estimate" />
              </>
            )}
          </p>
          <p className={SUB} data-testid="kpi-groups">{`${rows.length} ${rows.length === 1 ? 'group' : 'groups'}${suffix}`}</p>
          {unpriced > 0 && (
            <p className={SUB} data-testid="kpi-unpriced">{`Not priced: ${unpriced} ${unpriced === 1 ? 'group' : 'groups'}`}</p>
          )}
        </div>
        <div className="min-w-0 border-t-4 border-blue-600 px-5 py-4" data-testid="kpi-spot">
          <p className={LABEL}>On Spot now</p>
          <p className={`mt-2 text-blue-700 ${VALUE}`}>{running > 0 ? `${Math.round((spot / running) * 100)}%` : NOT_TRACKED}</p>
          <p className={SUB}>{running > 0 ? `${spot} of ${running} instances in managed groups` : 'No live instance counts for managed groups'}</p>
        </div>
        <div className="min-w-0 border-t-4 border-amber-500 px-5 py-4" data-testid="kpi-attention">
          <p className={LABEL}>Need attention</p>
          <p className={`mt-2 ${VALUE} ${attention.length > 0 ? 'text-amber-700' : 'text-neutral-900'}`}>{attention.length}</p>
          <p className={`${SUB} break-words`}>{attention.length === 0 ? 'Every managed group is fine' : names.slice(0, 3).join(', ') + (names.length > 3 ? ` and ${names.length - 3} more` : '')}</p>
        </div>
        <div className="min-w-0 border-t-4 border-slate-400 px-5 py-4" data-testid="kpi-interruptions">
          <p className={LABEL}>Interruptions, 7 days</p>
          <p className={`mt-2 text-neutral-900 ${VALUE}`}>{interruptions7d === undefined ? '--' : interruptions7d === null ? NOT_TRACKED : interruptions7d}</p>
          <p className={SUB}>AWS took back a Spot instance. IST days.</p>
        </div>
      </div>
      <div className="space-y-1.5 border-t border-neutral-100 bg-neutral-50 px-5 py-3 text-[12px] text-neutral-600">
        {cost && accruingNotFinal !== null && accruingNotFinal !== undefined && (
          <p data-testid="kpi-ledger">
            Billing ledger, month so far: <span className="font-semibold text-neutral-900">{formatMoney(accruingNotFinal, currency)}</span>
            <MoneyLabel label="Accruing (not final)" />
          </p>
        )}
        {paused > 0 && (
          <details className="group" data-testid="kpi-paused">
            <summary className="cursor-pointer list-none font-semibold text-amber-700 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-600 [&::-webkit-details-marker]:hidden">
              {`${paused} ${paused === 1 ? 'group' : 'groups'} paused or on fallback ${paused === 1 ? 'saves' : 'save'} USD 0 now`}
              <span className="font-normal text-neutral-600"> · </span>
              <span className="underline">
                <span className="group-open:hidden">details</span>
                <span className="hidden group-open:inline">hide details</span>
              </span>
            </summary>
            <p className="mt-1 text-amber-700" data-testid="kpi-paused-detail">
              {`Paused: ${paused} ${paused === 1 ? 'group' : 'groups'} in fallback or reverted (${pausedRows.map(r => r.name).join(', ')}), saving USD 0 now.`}
              {cost
                ? pausedAccrued === null
                  ? ' Saved this month counts only hours already run on Spot.'
                  : pausedAccrued > 0
                    ? ` Saved this month includes ${formatMoney(pausedAccrued, currency)} they saved on Spot earlier. Saves per month counts them as USD 0.`
                    : ' Saved this month includes nothing from them. Saves per month counts them as USD 0.'
                : ' Saves per month counts them as USD 0.'}
              {expectedPaused !== null && ` ${expectedBackOnSpot(formatMoney(expectedPaused, 'USD'))} (not included).`}
            </p>
          </details>
        )}
        {cost && (cost.groups ?? []).some(g => g.removed) && (
          <p data-testid="removed-note">
            Saved this month includes Spot hours of groups since removed from AWS. Saves per month and the group count leave them out.
          </p>
        )}
        <p data-testid="cost-explanation">
          {cost ? COST_EXPLANATION : 'A forecast of what the groups listed could save each month on Spot. It is not what you saved so far.'}
        </p>
      </div>
    </section>
  );
};
export default KpiRow;
