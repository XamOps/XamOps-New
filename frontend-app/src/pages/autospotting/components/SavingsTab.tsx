import React from 'react';
import type { GroupRow } from '../../../api/autospottingApi';
import { useGroupSavings } from '../../../hooks/autospotting/useLedgerSavings';
import { useCostView } from '../../../hooks/autospotting/useCostView';
import CostFigures from './CostFigures';
import { MoneyFigure } from './MoneyLabel';
import { isManagedState } from './savingsPause';
import { plainStateOf } from './plainState';
import { NOT_PRICED } from '../../../utils/formatMoney';
import { MUTED, TABLE, TD_SM, TH_SM, THEAD_ROW, TR } from './theme';
import { useStateful } from '../../../hooks/autospotting/useStateful';

/** The hours new instances were held for a data move: that time is paid but earns no savings, so it is deducted (PD-09). */
export function overlapLine(hours: number): string {
  return `New instances were held for a data move for ${hours.toFixed(2)} hours in the last 30 days. That time is deducted from the savings shown and billed. Data volume storage is your normal cost and is not part of the savings.`;
}

/**
 * Estimate vs the ledger's measured figure per month (plan-phase-17.md 17.4). The estimate is the plan's;
 * each month's figure is the ledger accrual, labelled "Accruing (not final)" for the open month and "Not
 * invoiced" for a closed shadow month. Invoiced amounts appear on the Statements screen, not here.
 */
export const SavingsTab: React.FC<{ row: GroupRow; accountId?: number | null }> = ({ row, accountId = null }) => {
  const managed = isManagedState(row.state);
  const months = useGroupSavings(managed ? accountId : null, accountId === null || !managed ? null : row.id);
  const cost = useCostView(row.provider === 'GCP' || !managed ? null : accountId);
  const groupCost = cost.data?.groups.find(g => g.groupId === row.id);
  const stateful = useStateful(accountId, row.provider === 'AWS' ? row.id : null, row.provider === 'AWS' && !!row.id);
  const held = stateful.status?.featureEnabled && stateful.status.state === 'ACTIVE' ? stateful.status.heldHours30d : null;
  if (!managed) {
    const plain = plainStateOf(row);
    const canEnable = plain.bucket === 'notManaged' && !row.externalSpot && row.enableAllowed;
    return (
      <div className="space-y-3 text-[13px]" data-testid="savings-estimate">
        <p className="text-[13px] font-semibold text-neutral-900">Estimated savings if enabled</p>
        {!canEnable ? (
          <p className={MUTED}>{plain.bucket === 'removed' ? 'This group is gone from AWS, so there is nothing to estimate.' : 'XamOps cannot manage this group yet, so it has no estimate. The Overview says what to fix.'}</p>
        ) : row.savingsUnknown || row.monthlySavings === null ? (
          <p className={MUTED}>{`${NOT_PRICED}. XamOps could not price this group yet. Review a plan to get an estimate.`}</p>
        ) : (
          <>
            <p className="text-[20px] font-semibold text-green-700"><MoneyFigure amount={row.monthlySavings} label="Estimate" perMonth /></p>
            <p className={MUTED}>This is an estimate of what the group could save each month if you turn Spot on. Nothing is saved until you do. Review a plan for the exact change.</p>
          </>
        )}
      </div>
    );
  }
  return (
    <div className="space-y-3 text-[13px]">
      {row.provider !== 'GCP' && (
        <CostFigures
          title="Your cost and savings"
          periods={groupCost?.periods}
          currency={cost.data?.currency}
          loading={cost.isLoading}
        />
      )}
      {held !== null && <p className={MUTED}>{overlapLine(held)}</p>}
      <p className={MUTED}>Estimated monthly savings at the current profile or the preselected one.</p>
      <p className="text-[20px] font-semibold text-green-700">
        {row.savingsUnknown ? NOT_PRICED : <MoneyFigure amount={row.monthlySavings} label="Estimate" perMonth />}
      </p>
      {months.data && months.data.length > 0 ? (
        <div className="overflow-hidden rounded-lg border border-neutral-100">
        <table className={TABLE} data-testid="ledger-months">
          <thead>
            <tr className={THEAD_ROW}>
              <th className={TH_SM}>Billing month (UTC)</th>
              <th className={TH_SM}>Estimate</th>
              <th className={TH_SM}>Measured</th>
            </tr>
          </thead>
          <tbody>
            {months.data.map(m => (
              <tr key={m.month} className={TR}>
                <td className={TD_SM}>{m.month}</td>
                <td className={TD_SM}>
                  {row.savingsUnknown ? NOT_PRICED : <MoneyFigure amount={row.monthlySavings} label="Estimate" />}
                </td>
                <td className={TD_SM}>
                  <MoneyFigure amount={Number(m.amount.amount)} currency={m.amount.currency} label={m.label} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        </div>
      ) : (
        <p className={MUTED}>No measured savings for this group yet.</p>
      )}
    </div>
  );
};

export default SavingsTab;
