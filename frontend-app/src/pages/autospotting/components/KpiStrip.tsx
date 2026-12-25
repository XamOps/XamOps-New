import React, { useState } from 'react';
import type { CostPeriod, CostView, GroupRow } from '../../../api/autospottingApi';
import { MoneyFigure, MoneyLabel } from './MoneyLabel';
import { COST_EXPLANATION, PERIODS } from './CostFigures';
import { MUTED } from './theme';
import { CoverageNote, hasNoHours, NO_HOURS_TEXT } from './CoverageNote';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
import { expectedBackOnSpot, isManagedRow, pauseLabelOfRow } from './savingsPause';

export interface SavingsSummary {
  total: number | null;
  unpriced: number;
  /** Groups in fallback or reverted: counted as 0 in {@link total}. */
  paused: number;
  /** The forecast of the paused groups once back on Spot; never part of {@link total}. Null when none is priced. */
  expectedPaused: number | null;
}

/**
 * Sum of the table's Est./mo column: priced rows only. Unpriced rows are counted, never added as 0. A group in
 * fallback or reverted saves 0 now (F9): it adds 0 to the total and its forecast is returned apart.
 */
export function summarizeSavings(rows: GroupRow[]): SavingsSummary {
  let total = 0;
  let priced = 0;
  let unpriced = 0;
  let paused = 0;
  let expected = 0;
  let expectedPriced = 0;
  for (const r of rows) {
    // A group AutoSpotting does not manage (eligible, not enabled) saves nothing: not in the total, not counted.
    if (!isManagedRow(r)) continue;
    const has = !r.savingsUnknown && r.monthlySavings !== null && r.monthlySavings !== undefined;
    if (pauseLabelOfRow(r)) {
      paused += 1;
      priced += 1;
      if (has) {
        expected += r.monthlySavings as number;
        expectedPriced += 1;
      }
    } else if (r.savingsUnknown) unpriced += 1;
    else if (has) {
      total += r.monthlySavings as number;
      priced += 1;
    }
  }
  return { total: priced > 0 ? total : null, unpriced, paused, expectedPaused: expectedPriced > 0 ? expected : null };
}

interface KpiStripProps {
  rows: GroupRow[];
  partial: boolean;
  /** `accruingNotFinal` of the open month from the ledger read service; "Not tracked" while it cannot be read. */
  accruingNotFinal?: number | null;
  /** The account's cost estimate (AWS). Without it (GCP) the forecast is the headline figure. */
  cost?: { data?: CostView; isLoading?: boolean } | null;
  /** The period shown, shared with the group table. Without it the strip keeps its own. */
  period?: CostPeriod;
  onPeriodChange?: (p: CostPeriod) => void;
}
const amountOf = (m: { amount: string } | null | undefined): number | null => (m === null || m === undefined ? null : Number(m.amount));
const BIG = 'text-[32px] font-semibold leading-none tabular-nums';
/**
 * One consolidated savings summary (replaces the three KPI cards and the cost block). Headline: what you save in
 * the period you pick, with what you pay now against what On-Demand would cost as one bar. Below it, one forecast
 * line (potential per month for the groups listed), and the honest edges: groups not priced, groups paused in
 * fallback (counted as USD 0, F9) and the billing ledger. Every money figure is an Estimate (PD-21).
 */
export const KpiStrip: React.FC<KpiStripProps> = ({ rows: allRows, partial, accruingNotFinal, cost, period: periodProp, onPeriodChange }) => {
  const [ownPeriod, setOwnPeriod] = useState<CostPeriod>('MONTH_TO_DATE');
  const period = periodProp ?? ownPeriod;
  const setPeriod = onPeriodChange ?? setOwnPeriod;
  const rows = allRows.filter(isManagedRow);
  const { total, unpriced, paused, expectedPaused } = summarizeSavings(rows);
  const pausedRows = rows.filter(r => pauseLabelOfRow(r));
  const pausedNames = pausedRows.map(r => r.name);
  // What the paused groups saved on Spot earlier in the period: it is inside "What you save", as the table shows.
  const pausedIds = new Set(pausedRows.map(r => r.id));
  const pausedFigs = (cost?.data?.groups ?? []).filter(g => pausedIds.has(g.groupId)).map(g => g.periods[period]);
  const pausedAccrued = pausedFigs.length > 0 && pausedFigs.every(f => f?.status === 'PRICED' && f.saved)
    ? pausedFigs.reduce((sum, f) => sum + (amountOf(f.saved) ?? 0), 0)
    : null;
  const suffix = partial ? ' (partial)' : '';
  const fig = cost?.data?.account?.[period];
  const currency = cost?.data?.currency ?? 'USD';
  const priced = fig?.status === 'PRICED';
  const od = priced ? amountOf(fig.onDemandCost) : null;
  const pay = priced ? amountOf(fig.youPay) : null;
  const saved = priced ? amountOf(fig.saved) : null;
  const payPct = od && pay !== null ? Math.min(100, Math.max(0, (pay / od) * 100)) : null;
  const groupsWord = `${rows.length} ${rows.length === 1 ? 'group' : 'groups'}${suffix}`;
  return (
    <section aria-label="Savings summary" data-testid="savings-summary" className="min-w-0 text-[13px]">
      <div className="flex flex-wrap items-center gap-2">
        <p className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">{cost ? 'What you save' : `Potential monthly savings${suffix}`}</p>
        <span className={`text-[12px] ${MUTED}`}>{groupsWord}</span>
      </div>
      {cost && (
        <div role="group" aria-label="Period" className="mt-2 inline-flex overflow-hidden rounded-lg border border-[rgba(0,0,0,0.12)]">
          {PERIODS.map(p => (
            <button
              key={p.id}
              type="button"
              aria-pressed={period === p.id}
              onClick={() => setPeriod(p.id)}
              className={`px-3 py-1 text-[12px] font-semibold focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300 ${
                period === p.id ? 'bg-indigo-50 text-indigo-700' : 'bg-white text-[rgba(0,0,0,0.65)] hover:bg-[rgba(0,0,0,0.03)]'
              }`}
            >
              {p.label}
            </button>
          ))}
        </div>
      )}
      {cost ? (
        <div data-testid="cost-figures" title="You pay = Spot hours x the latest Spot price plus On-Demand hours x the On-Demand price. Months are UTC. Hours before XamOps managed a group are not counted.">
          {cost.isLoading && !fig ? (
            <p className={`mt-4 ${MUTED}`}>Working out your cost...</p>
          ) : !fig ? (
            <p className={`mt-4 ${MUTED}`}>{NOT_PRICED}. The cost estimate could not be loaded.</p>
          ) : (
            <>
              <p className={`mt-4 text-emerald-800 ${BIG}`}>
                {priced ? <MoneyFigure amount={saved} currency={currency} label="Estimate" /> : NOT_PRICED}
              </p>
              <p className={`mt-1.5 text-[12px] ${MUTED}`}>
                {!priced
                  ? fig.reason
                  : fig.savedPercent === null
                    ? hasNoHours(fig) ? NO_HOURS_TEXT : 'No usage in this period'
                    : `${fig.savedPercent.toFixed(1)}% less than On-Demand`}
              </p>
              <CoverageNote fig={fig} className="mt-0.5" />
              {priced && payPct !== null && (
                <div className="mt-4">
                  <div
                    role="img"
                    aria-label={`You pay ${formatMoney(pay, currency)} of ${formatMoney(od, currency)} On-Demand, ${payPct.toFixed(0)} percent. The rest is your saving.`}
                    className="flex h-3 overflow-hidden rounded-full bg-emerald-100"
                  >
                    <div className="h-full bg-indigo-600" style={{ width: `${payPct}%` }} />
                  </div>
                  <dl className="mt-2 grid grid-cols-2 gap-3">
                    <div>
                      <dt className="flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-wide text-[rgba(0,0,0,0.6)]">
                        <span aria-hidden="true" className="inline-block h-2 w-2 rounded-sm bg-indigo-600" />You pay now
                      </dt>
                      <dd className="mt-0.5 text-[15px] font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">{formatMoney(pay, currency)}</dd>
                    </div>
                    <div>
                      <dt className="flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-wide text-[rgba(0,0,0,0.6)]">
                        <span aria-hidden="true" className="inline-block h-2 w-2 rounded-sm bg-emerald-200" />On-Demand would be
                      </dt>
                      <dd className="mt-0.5 text-[15px] font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">{formatMoney(od, currency)}</dd>
                    </div>
                  </dl>
                </div>
              )}
              {priced && fig.reason && fig.reason !== NO_HOURS_TEXT && <p className={`mt-2 text-[11px] ${MUTED}`}>{fig.reason}</p>}
            </>
          )}
        </div>
      ) : (
        <p className={`mt-4 text-emerald-800 ${BIG}`}>
          <MoneyFigure amount={total} label="Estimate" />
        </p>
      )}
      <dl className="mt-4 space-y-1.5 border-t border-[rgba(0,0,0,0.08)] pt-3 text-[12px]">
        {cost && (
          <div className="flex flex-wrap items-baseline justify-between gap-x-3">
            <dt className={MUTED}>{`Forecast for the groups listed${suffix}`}</dt>
            <dd className="font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">
              {formatMoney(total, 'USD', { perMonth: true })}
              {total !== null && <MoneyLabel label="Estimate" />}
            </dd>
          </div>
        )}
        {unpriced > 0 && (
          <div className="flex justify-between gap-3" data-testid="kpi-unpriced">
            <dt className={MUTED}>Not priced</dt>
            <dd className="font-semibold text-[rgba(0,0,0,0.88)]">{`${unpriced} ${unpriced === 1 ? 'group' : 'groups'}`}</dd>
          </div>
        )}
        {cost && accruingNotFinal !== null && accruingNotFinal !== undefined && (
          <div className="flex justify-between gap-3" data-testid="kpi-ledger">
            <dt className={MUTED}>Billing ledger, month so far</dt>
            <dd className="font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">
              <MoneyFigure amount={accruingNotFinal} label="Accruing (not final)" />
            </dd>
          </div>
        )}
      </dl>
      {paused > 0 && (
        <p className="mt-2 text-[12px] font-semibold text-amber-800" data-testid="kpi-paused">
          {`Paused: ${paused} ${paused === 1 ? 'group' : 'groups'} in fallback or reverted (${pausedNames.join(', ')}), saving USD 0 now.`}
          {cost
            ? pausedAccrued === null
              ? ' What you save counts only hours already run on Spot.'
              : pausedAccrued > 0
                ? ` What you save includes ${formatMoney(pausedAccrued, currency)} they saved on Spot earlier in this period. The forecast counts them as USD 0.`
                : ' What you save includes nothing from them. The forecast counts them as USD 0.'
            : ' The forecast counts them as USD 0.'}
          {expectedPaused !== null && ` ${expectedBackOnSpot(formatMoney(expectedPaused, 'USD'))} (not included).`}
        </p>
      )}
      {cost && (cost.data?.groups ?? []).some(g => g.removed) && (
        <p className={`mt-3 text-[11px] ${MUTED}`} data-testid="removed-note">
          What you save includes Spot hours of groups since removed from AWS. The forecast and the group count leave them out.
        </p>
      )}
      <p className={`mt-3 text-[11px] ${MUTED}`} data-testid="cost-explanation">
        {cost ? COST_EXPLANATION : 'A forecast of what the groups listed could save each month on Spot. It is not what you saved so far.'}
      </p>
    </section>
  );
};
export default KpiStrip;
