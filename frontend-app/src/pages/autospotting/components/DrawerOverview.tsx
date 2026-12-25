import React from 'react';
import type { CostView, GroupDetail, GroupRow } from '../../../api/autospottingApi';
import type { ProviderAdapter } from '../adapters/types';
import { useAnalytics } from '../../../hooks/autospotting/useAnalytics';
import { useGroupInstances } from '../../../hooks/autospotting/useGroupInstances';
import { lastDays } from '../views/dateRange';
import { formatMoney, NOT_PRICED } from '../../../utils/formatMoney';
import { expectedBackOnSpot, isManagedRow, pauseLabelOfRow } from './savingsPause';
import { FALLBACK_WAIT_TEXT, NK8_TEXT, plainStateOf } from './plainState';
import { blockerFix, driftSentence } from './plainWords';
import { StateDot } from './StateBadge';
import { EntryLine, useTimeline } from './TimelineTab';
import { MoneyLabel } from './MoneyLabel';
import { BTN_PRIMARY, BTN_SECONDARY, CARD_TITLE, MUTED } from './theme';
import type { PanelAction } from './DetailPanel';
const NOT_TRACKED = 'Not tracked';
const HEADLINE: Record<string, string> = {
  saving: 'Saving on Spot',
  starting: 'Changing now',
  notManaged: 'Not managed by XamOps',
  notSupported: 'XamOps cannot manage this group yet',
  removed: 'Removed from AWS',
};
/** The paragraph under the headline: why the group is in this state, in words. */
function reasonParagraph(row: GroupRow, detail: GroupDetail, drift: boolean): string {
  const state = row.stateView?.state ?? row.state;
  const plain = plainStateOf(row);
  if (state === 'FALLBACK') return `The group is running On-Demand because Spot capacity was not available. ${FALLBACK_WAIT_TEXT}`;
  if (state === 'PAUSED') {
    const reason = row.stateView?.pauseReason;
    if (drift || reason === 'DRIFT') {
      const t = detail.transitions.find(x => x.toState === 'PAUSED') ?? null;
      return `${driftSentence(t?.reasonCode ?? detail.lastErrorCode, t?.occurredAt)} XamOps paused the group so it does not overwrite your edit. Choose what to do with the changes.`;
    }
    if (reason === 'OPERATOR') return 'Paused by XamOps support. Contact support to resume.';
    if (reason === 'ACCOUNT_SWITCH' || reason === 'FREEZE') return 'Paused while the account is frozen. Resumes automatically.';
    return 'XamOps has paused this group.';
  }
  if (state === 'ACTIVE') return 'The group runs on Spot as planned and XamOps replaces any instance AWS takes back.';
  if (state === 'DEGRADED') return 'Spot is short right now, so part of the group runs On-Demand. XamOps keeps trying to get Spot.';
  if (state === 'FAILED') return detail.lastErrorCode ? 'The last change did not finish. The Timeline says what happened.' : 'The last change did not finish.';
  if (state === 'LEGACY_UNCONFIRMED') return 'This group was converted before XamOps tracked it. Confirm it to manage it here.';
  if (plain.bucket === 'starting') return plain.reason;
  if (plain.bucket === 'notSupported') return 'XamOps can manage this group once the reasons below are fixed.';
  if (plain.bucket === 'notManaged') return `${plain.reason} Review a plan to see what would change and what it could save before anything is done.`;
  return plain.reason;
}
interface Props {
  row: GroupRow;
  detail: GroupDetail;
  adapter: ProviderAdapter;
  accountId: number | null;
  cost?: CostView | null;
  actions: PanelAction[];
  actionReason: (a: PanelAction) => string | null;
  onAction: (a: PanelAction) => void;
  drift: boolean;
  /** A line for a state that has no button (support pause, frozen account, fallback). */
  note: string | null;
  providerReady: boolean;
  onOpenTimeline: () => void;
}
const Fact: React.FC<{ label: string; children: React.ReactNode; sub?: React.ReactNode; tone?: string }> = ({ label, children, sub, tone = 'text-neutral-900' }) => (
  <div className="rounded-lg border border-neutral-200 p-3">
    <dt className="text-[12px] font-medium text-neutral-600">{label}</dt>
    <dd className={`mt-1 font-['Barlow_Condensed',sans-serif] text-[24px] font-semibold leading-none tabular-nums ${tone}`}>{children}</dd>
    {sub && <p className={`mt-1 text-[12px] ${MUTED}`}>{sub}</p>}
  </div>
);
/**
 * The drawer's first tab: the state in words, why, the next step as a button, a Spot or On-Demand bar, four facts
 * and the latest three timeline entries. For a group XamOps cannot manage it shows the fix for each reason.
 * Every button here is one of the drawer's actions, so it ends in the existing plan or revert dialog.
 */
const DrawerOverview: React.FC<Props> = ({ row, detail, adapter, accountId, cost, actions, actionReason, onAction, drift, note, onOpenTimeline }) => {
  const plain = plainStateOf(row);
  const managed = isManagedRow(row) && plain.bucket !== 'notManaged' && plain.bucket !== 'notSupported';
  const week = lastDays(7);
  const aws = adapter.provider === 'AWS';
  const analytics = useAnalytics(aws && managed ? accountId : null, week.from, week.to);
  const instances = useGroupInstances(accountId, row.groupKey, aws && adapter.supportsInstances && managed);
  const { entries } = useTimeline(accountId, row.id, detail);
  const latest = entries.slice(0, 3);
  const [primary] = actions;
  const revert = actions.find(a => a.kind === 'revert');
  const primaryAction = primary && primary.kind !== 'revert' ? primary : null;
  const secondary = actions.filter(a => a !== primaryAction && a.kind !== 'revert');
  const fig = cost?.groups.find(g => g.groupId === row.id)?.periods.MONTH_TO_DATE;
  const saved = fig && fig.status === 'PRICED' && fig.saved ? Number(fig.saved.amount) : null;
  const g7 = analytics.data?.groups.find(g => g.groupId === row.id);
  const interruptions =
    adapter.provider === 'GCP'
      ? detail.preemptions7d ?? null
      : analytics.data && !analytics.data.notTracked.includes('interruptions') && g7
        ? g7.figures.interruptions ?? null
        : analytics.data && !g7
          ? 0
          : null;
  const types = Array.isArray((detail.currentConfig as Record<string, unknown> | null | undefined)?.overrides)
    ? ((detail.currentConfig as Record<string, unknown>).overrides as unknown[]).length
    : null;
  const zones = instances.data ? new Set(instances.data.items.map(i => i.availabilityZone).filter(Boolean)).size : null;
  const summary = instances.data?.summary;
  const pausedZero = pauseLabelOfRow(row) !== null;
  const spotPct = summary && summary.total > 0 ? Math.round((summary.spot / summary.total) * 100) : null;
  const eks = row.blockers.some(b => b.code === 'KUBERNETES_NODES');
  return (
    <div className="space-y-5" data-testid="drawer-overview">
      <div>
        <p className="flex items-center gap-2 text-[16px] font-semibold text-neutral-900" data-testid="overview-headline">
          <StateDot dot={plain.dot} pulse={plain.bucket === 'starting'} />
          {plain.bucket === 'attention' ? plain.label : (HEADLINE[plain.bucket] ?? plain.label)}
        </p>
        {plain.bucket === 'notManaged' && plain.label !== 'Not managed' && <p className="mt-1 text-[13px] font-semibold text-neutral-900">{plain.label}</p>}
        <p className={`mt-1.5 text-[13px] ${MUTED}`} data-testid="overview-reason">{reasonParagraph(row, detail, drift)}</p>
      </div>
      {plain.bucket === 'notSupported' && (
        <section aria-label="How to fix" data-testid="fix-list">
          <p className={CARD_TITLE}>Why it cannot be managed, and what to do</p>
          <ul className="mt-2 divide-y divide-neutral-100 rounded-lg border border-neutral-200">
            {row.blockers.map(b => {
              const f = blockerFix(b.code, b.text);
              return (
                <li key={b.id} className="px-3 py-2.5" data-testid="fix-item">
                  <p className="text-[13px] font-semibold text-neutral-900">{f.reason}</p>
                  <p className={`mt-0.5 text-[13px] ${MUTED}`}>{f.fix}</p>
                </li>
              );
            })}
            {row.blockers.length === 0 && (
              <li className={`px-3 py-2.5 text-[13px] ${MUTED}`}>{row.enableBlockedBy ?? 'XamOps could not say why. Check again in a minute.'}</li>
            )}
          </ul>
          {eks && <p className={`mt-2 text-[12px] ${MUTED}`}>{NK8_TEXT}</p>}
        </section>
      )}
      {(primaryAction || secondary.length > 0 || revert) && (
        <div className="flex flex-wrap items-start gap-2" data-testid="overview-actions">
          {primaryAction && (
            <ActionButton a={primaryAction} reason={actionReason(primaryAction)} className={BTN_PRIMARY} onAction={onAction} />
          )}
          {secondary.map(a => (
            <ActionButton key={a.label} a={a} reason={actionReason(a)} className={BTN_SECONDARY} onAction={onAction} />
          ))}
          {revert && <ActionButton a={revert} reason={actionReason(revert)} className={BTN_SECONDARY} onAction={onAction} />}
        </div>
      )}
      {note && <p className={`text-[13px] ${MUTED}`} data-testid="overview-note">{note}</p>}
      {managed && aws && adapter.supportsInstances && (
        <section aria-label="Running now">
          <p className={CARD_TITLE}>Running now</p>
          {summary && summary.total > 0 ? (
            <>
              <div className="mt-2 flex h-2 overflow-hidden rounded-sm bg-neutral-200" role="img" aria-label={`${summary.spot} Spot, ${summary.onDemand} On-Demand`}>
                <div className="h-2 bg-green-600" style={{ width: `${(summary.spot / summary.total) * 100}%` }} />
                <div className="h-2 bg-neutral-400" style={{ width: `${(summary.onDemand / summary.total) * 100}%` }} />
              </div>
              <p className={`mt-1.5 text-[12px] ${MUTED}`}>{`${summary.spot} Spot · ${summary.onDemand} On-Demand${summary.unknown > 0 ? ` · ${summary.unknown} unknown` : ''}${spotPct !== null ? ` · ${spotPct}% on Spot` : ''}`}</p>
            </>
          ) : (
            <p className={`mt-1.5 text-[13px] ${MUTED}`}>{instances.isLoading ? 'Reading the instances...' : summary ? 'No instances running.' : 'Instances could not be read right now.'}</p>
          )}
        </section>
      )}
      {managed && (
        <dl className="grid grid-cols-2 gap-3" data-testid="facts">
          <Fact label="Saved this month" tone="text-green-700" sub={saved !== null ? <MoneyLabel label="Estimate" /> : fig?.reason ?? undefined}>
            {adapter.provider === 'GCP' ? NOT_TRACKED : saved !== null ? formatMoney(saved, cost?.currency ?? 'USD') : cost ? NOT_PRICED : '--'}
          </Fact>
          <Fact label="Saves per month" sub={pausedZero && !row.savingsUnknown && row.monthlySavings != null ? expectedBackOnSpot(formatMoney(row.monthlySavings, 'USD')) : <MoneyLabel label="Estimate" />}>
            {pausedZero ? formatMoney(0, 'USD') : row.savingsUnknown ? NOT_PRICED : row.monthlySavings == null ? '--' : formatMoney(row.monthlySavings, 'USD')}
          </Fact>
          <Fact label="Interruptions, 7 days">{interruptions === null ? NOT_TRACKED : interruptions}</Fact>
          <Fact label="Spread">{types !== null && zones !== null ? `${types} types · ${zones} zones` : types !== null ? `${types} types` : NOT_TRACKED}</Fact>
        </dl>
      )}
      <section aria-label="Latest">
        <div className="flex items-center justify-between">
          <p className={CARD_TITLE}>Latest</p>
          <button type="button" onClick={onOpenTimeline} className="rounded text-[12px] font-semibold text-neutral-900 underline-offset-2 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900">
            See the whole timeline
          </button>
        </div>
        {latest.length === 0 ? (
          <p className={`mt-1.5 text-[13px] ${MUTED}`}>Nothing has happened to this group yet.</p>
        ) : (
          <ul className="divide-y divide-neutral-100">
            {latest.map(e => <EntryLine key={e.key} e={e} showCodes={false} />)}
          </ul>
        )}
      </section>
    </div>
  );
};
const ActionButton: React.FC<{ a: PanelAction; reason: string | null; className: string; onAction: (a: PanelAction) => void }> = ({ a, reason, className, onAction }) => {
  const reasonId = `as-action-${a.label.replace(/\s+/g, '-').toLowerCase()}-reason`;
  return (
    <div className="flex max-w-xs flex-col">
      <button
        type="button"
        disabled={reason !== null}
        aria-describedby={reason ? reasonId : a.help ? `${reasonId}-help` : undefined}
        title={reason ?? undefined}
        data-as-action={a.label}
        onClick={() => onAction(a)}
        className={className}
      >
        {a.label}
      </button>
      {reason ? (
        <span id={reasonId} className={`mt-1.5 text-[12px] ${MUTED}`}>{reason}</span>
      ) : (
        a.help && <span id={`${reasonId}-help`} className={`mt-1.5 text-[12px] ${MUTED}`}>{a.help}</span>
      )}
    </div>
  );
};
export default DrawerOverview;
