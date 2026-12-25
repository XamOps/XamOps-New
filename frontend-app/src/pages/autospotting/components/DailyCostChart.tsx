import React from 'react';
import type { InsightsCost, InsightsDay } from '../../../api/autospottingApi';
import { formatMoney } from '../../../utils/formatMoney';
import { PALETTE } from './asTokens';
import { coverageText } from './CoverageNote';
import { CARD, CARD_TITLE, MUTED } from './theme';

const W = 760;
const H = 220;
const L = 44;
const R = 8;
const T = 10;
const B = 26;

/** "2026-12-05" to "5". */
const dayOfMonth = (day: string): string => String(Number(day.slice(8, 10)));

/**
 * Daily cost: paired bars per IST day, what On-Demand would have cost against what you paid (an estimate), with the
 * days that ran on fallback shaded. The shading reads `fallbackHours` of the insights day; a day without it is not
 * shaded. Colours are the mockup's: On-Demand light grey, you paid black.
 */
const DailyCostChart: React.FC<{ title: string; cost: InsightsCost | null | undefined; days: InsightsDay[] | undefined }> = ({ title, cost, days }) => {
  const list = cost?.status === 'PRICED' ? cost.days : [];
  const fallbackDays = new Set((days ?? []).filter(d => (d.fallbackHours ?? 0) > 0).map(d => d.day));
  const caption = cost?.status === 'PRICED' ? coverageText({ status: 'PRICED', coveragePercent: cost.coveragePercent }) : null;
  const max = Math.max(0, ...list.map(d => Number(d.onDemandCost.amount)), ...list.map(d => Number(d.youPay.amount)));
  const top = max > 0 ? max : 1;
  const plotW = W - L - R;
  const plotH = H - T - B;
  const slot = list.length > 0 ? plotW / list.length : plotW;
  const barW = Math.max(2, Math.min(14, slot * 0.36));
  const y = (v: number): number => T + plotH - (v / top) * plotH;
  const currency = list[0]?.onDemandCost.currency ?? 'USD';
  return (
    <section aria-label={title} className={`${CARD} h-full p-5`} data-testid="daily-cost">
      <div className="flex flex-wrap items-center gap-3">
        <p className={CARD_TITLE}>{title}</p>
        <ul className={`ml-auto flex items-center gap-4 text-[12px] ${MUTED}`} aria-label="Legend">
          <li className="inline-flex items-center gap-1.5"><span aria-hidden="true" className="inline-block h-2 w-2 rounded-sm bg-slate-300" />On-Demand price</li>
          <li className="inline-flex items-center gap-1.5"><span aria-hidden="true" className="inline-block h-2 w-2 rounded-sm bg-indigo-600" />You paid</li>
          <li className="inline-flex items-center gap-1.5"><span aria-hidden="true" className="inline-block h-2 w-2 rounded-sm border border-dashed border-orange-300 bg-orange-50" />On-Demand for now</li>
        </ul>
      </div>
      {list.length === 0 ? (
        <p className={`py-10 text-center text-[13px] ${MUTED}`}>
          {cost?.status === 'NOT_PRICED' ? cost.reason ?? 'Not priced' : cost === null ? 'No cost estimate for this account yet.' : 'No instance-hours recorded in this range yet.'}
        </p>
      ) : (
        <svg role="img" aria-label={`${title}: On-Demand price against what you paid for each day`} viewBox={`0 0 ${W} ${H}`} className="mt-3 w-full" preserveAspectRatio="xMidYMid meet">
          {[0, 0.5, 1].map(f => (
            <g key={f}>
              <line x1={L} x2={W - R} y1={y(top * f)} y2={y(top * f)} stroke={PALETTE.rowDivider} />
              <text x={L - 6} y={y(top * f) + 3} textAnchor="end" fontSize={10} fill={PALETTE.textSecondary}>{Math.round(top * f)}</text>
            </g>
          ))}
          {list.map((d, i) => {
            const x0 = L + i * slot;
            const od = Number(d.onDemandCost.amount);
            const pay = Number(d.youPay.amount);
            const shaded = fallbackDays.has(d.day);
            return (
              <g key={d.day} data-testid={shaded ? 'fallback-day' : undefined}>
                <title>{`${d.day}: On-Demand ${formatMoney(od, currency)}, you paid ${formatMoney(pay, currency)}`}</title>
                {shaded && (
                  <>
                    <rect x={x0} y={T} width={slot} height={plotH} fill={PALETTE.fallbackShade} />
                    <line x1={x0} x2={x0 + slot} y1={T} y2={T} stroke={PALETTE.fallbackLine} strokeWidth={2} strokeDasharray="4 3" />
                  </>
                )}
                <rect x={x0 + slot / 2 - barW - 1} y={y(od)} width={barW} height={Math.max(0, y(0) - y(od))} fill={PALETTE.onDemandBar} />
                <rect x={x0 + slot / 2 + 1} y={y(pay)} width={barW} height={Math.max(0, y(0) - y(pay))} fill={PALETTE.youPaidBar} />
                {(list.length <= 16 || i % Math.ceil(list.length / 16) === 0) && (
                  <text x={x0 + slot / 2} y={H - 8} textAnchor="middle" fontSize={10} fill={PALETTE.textSecondary}>{dayOfMonth(d.day)}</text>
                )}
              </g>
            );
          })}
        </svg>
      )}
      <p className={`mt-2 text-[12px] ${MUTED}`}>
        Estimate from recorded instance-hours at AWS list and Spot prices. {caption ? `${caption.replace('Based on ', '')} priced. ` : ''}Your AWS bill is final. Days are IST.
      </p>
    </section>
  );
};

export default DailyCostChart;
