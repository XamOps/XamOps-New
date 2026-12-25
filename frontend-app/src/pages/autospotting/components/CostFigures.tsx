import React, { useState } from 'react';
import type { CostFigure, CostLedger, CostPeriod } from '../../../api/autospottingApi';
import { MoneyFigure } from './MoneyLabel';
import { NOT_PRICED } from '../../../utils/formatMoney';
import { MUTED } from './theme';
import { CoverageNote, hasNoHours, NO_HOURS_TEXT } from './CoverageNote';

export const PERIODS: { id: CostPeriod; label: string }[] = [
  { id: 'TODAY', label: 'Today' },
  { id: 'MONTH_TO_DATE', label: 'This month so far' },
  { id: 'PROJECTED_MONTH', label: 'Projected month' },
];

export const COST_EXPLANATION =
  'Estimate from the instance-hours XamOps recorded at current AWS list and Spot prices. Your AWS bill is the final figure.';

const COST_TOOLTIP =
  'On-Demand = hours each instance ran x the On-Demand price of its type. You pay now = Spot hours x the latest Spot price of that type and zone, plus On-Demand hours x the On-Demand price. You save = the difference. Months are UTC; the projected month keeps running instances going to month end. Hours before XamOps managed the group are not counted.';

const amountOf = (m: { amount: string } | null | undefined): number | null =>
  m === null || m === undefined ? null : Number(m.amount);

interface CostFiguresProps {
  /** The three periods of one group or of the account; undefined while loading or when unavailable. */
  periods: Record<CostPeriod, CostFigure> | undefined;
  currency?: string;
  /** Account level only: the ledger's own figure, shown only when the writer is on. */
  ledger?: CostLedger | null;
  loading?: boolean;
  title?: string;
  /** Groups in fallback or reverted (F9): they save 0 now; named under the figures. */
  paused?: string[];
}

/** The F9 note: these groups run no Spot now, so they add nothing to savings from now on. */
export const PausedSavingsNote: React.FC<{ names: string[] }> = ({ names }) =>
  names.length === 0 ? null : (
    <p className="mt-2 text-[12px] font-semibold text-amber-800" data-testid="paused-savings">
      {`Paused: in fallback or reverted: ${names.join(', ')}. ${names.length === 1 ? 'This group saves' : 'These groups save'} USD 0 now; the figures count only hours already run on Spot.`}
    </p>
  );

const Cell: React.FC<{ label: string; children: React.ReactNode; sub?: React.ReactNode }> = ({ label, children, sub }) => (
  <div className="min-w-0">
    <dt className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[rgba(0,0,0,0.6)]">{label}</dt>
    <dd className="mt-1 text-[18px] font-semibold tabular-nums text-[rgba(0,0,0,0.88)]">{children}</dd>
    {sub && <dd className="mt-0.5 text-[11px] text-[rgba(0,0,0,0.55)]">{sub}</dd>}
  </div>
);

/**
 * What you would pay on On-Demand, what you pay now and what you save, for a period you pick. Always an
 * Estimate; an unknown price shows "Not priced" with the reason, never 0. The ledger figure (billing) is shown
 * apart with its own label.
 */
export const CostFigures: React.FC<CostFiguresProps> = ({ periods, currency = 'USD', ledger, loading, title, paused = [] }) => {
  const [period, setPeriod] = useState<CostPeriod>('MONTH_TO_DATE');
  const fig = periods?.[period];
  const priced = fig?.status === 'PRICED';
  const reason = fig?.reason ?? null;
  return (
    <section aria-label={title ?? 'Cost and savings'} data-testid="cost-figures" title={COST_TOOLTIP} className="text-[13px]">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        {title && <h3 className="text-[13px] font-semibold text-[rgba(0,0,0,0.88)]">{title}</h3>}
        <div role="group" aria-label="Period" className="inline-flex overflow-hidden rounded-lg border border-[rgba(0,0,0,0.12)]">
          {PERIODS.map(p => (
            <button
              key={p.id}
              type="button"
              aria-pressed={period === p.id}
              onClick={() => setPeriod(p.id)}
              className={`px-3 py-1 text-[12px] font-semibold focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300 ${
                period === p.id ? 'bg-indigo-50 text-indigo-700' : 'bg-white text-[rgba(0,0,0,0.6)] hover:bg-[rgba(0,0,0,0.03)]'
              }`}
            >
              {p.label}
            </button>
          ))}
        </div>
      </div>
      {loading && !fig ? (
        <p className={MUTED}>Working out your cost...</p>
      ) : !fig ? (
        <p className={MUTED}>{NOT_PRICED}. The cost estimate could not be loaded.</p>
      ) : (
        <dl className="grid grid-cols-1 gap-4 sm:grid-cols-3">
          <Cell label="What you'd pay on On-Demand" sub={!priced ? reason : undefined}>
            {priced ? <MoneyFigure amount={amountOf(fig.onDemandCost)} currency={currency} label="Estimate" /> : NOT_PRICED}
          </Cell>
          <Cell label="What you pay now">
            {priced ? <MoneyFigure amount={amountOf(fig.youPay)} currency={currency} label="Estimate" /> : NOT_PRICED}
          </Cell>
          <Cell
            label="You save"
            sub={
              priced ? (
                <>
                  {fig.savedPercent === null
                    ? hasNoHours(fig) ? NO_HOURS_TEXT : 'No usage in this period'
                    : `${fig.savedPercent.toFixed(1)}% less than On-Demand`}
                  <CoverageNote fig={fig} />
                </>
              ) : undefined
            }
          >
            {priced ? (
              <span className="text-emerald-700">
                <MoneyFigure amount={amountOf(fig.saved)} currency={currency} label="Estimate" />
              </span>
            ) : (
              NOT_PRICED
            )}
          </Cell>
        </dl>
      )}
      {priced && reason && reason !== NO_HOURS_TEXT && <p className={`mt-2 ${MUTED}`}>{reason}</p>}
      <PausedSavingsNote names={paused} />
      <p className={`mt-3 ${MUTED}`}>{COST_EXPLANATION}</p>
      {ledger?.enabled && (
        <p className="mt-2 text-[12px] text-[rgba(0,0,0,0.7)]" data-testid="cost-ledger">
          Billing ledger, month so far:{' '}
          {ledger.mtd && ledger.label ? (
            <MoneyFigure amount={amountOf(ledger.mtd)} currency={ledger.mtd.currency} label={ledger.label} />
          ) : (
            'Not tracked'
          )}
        </p>
      )}
    </section>
  );
};

export default CostFigures;
