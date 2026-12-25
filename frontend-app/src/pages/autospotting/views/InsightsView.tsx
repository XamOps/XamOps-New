/**
 * Insights view (design-ux-ops.md section 2.2, plan-phase-14 task 14.2, PD-08; the old Analytics tab): Spot launches, failures
 * with their classified cause, interruptions, rebalance recommendations and success rate, per group and
 * instance type. A metric with no source for the account reads "Not tracked", never 0.
 */
import React, { useState } from 'react';
import { useAnalytics } from '../../../hooks/autospotting/useAnalytics';
import { useAnalyticsInsights } from '../../../hooks/autospotting/useAnalyticsInsights';
import AnalyticsInsightsPanel from '../components/AnalyticsInsightsPanel';
import AnalyticsEventsTable from '../components/AnalyticsEventsTable';
import type { AnalyticsFigures } from '../../../api/autospottingApi';
import { AutoSpottingApiError } from '../../../api/autospottingApi';
import { RANGE_OPTIONS, lastDays } from './dateRange';
import { failureReasonText } from '../components/failureReasons';
import { BTN_PRIMARY, CARD, CARD_TITLE, EmptyState, MUTED, Notice, TABLE, TD, TH, THEAD_ROW, TR, rangeButtonClass } from '../components/theme';

const NOT_TRACKED = 'Not tracked';
/** Groups listed in the launch table before "Show all". */
const TOP_GROUPS = 5;

const METRIC_LABELS: Record<string, string> = {
  spotLaunches: 'Spot launches',
  launchFailures: 'Launch failures',
  interruptions: 'Interruptions',
  rebalanceRecommendations: 'Rebalance recommendations',
  successRate: 'Success rate',
};

function count(v: number | null | undefined): string {
  return v === null || v === undefined ? NOT_TRACKED : String(v);
}

function rate(f: AnalyticsFigures): string {
  if (f.successRate === null || f.successRate === undefined) return NOT_TRACKED;
  const split = f.setupSuccessRate === null || f.setupSuccessRate === undefined ? '' : `, ${f.setupSuccessRate}% without AWS capacity`;
  return `${f.successRate}%${split}`;
}

function causes(f: AnalyticsFigures): string {
  const entries = Object.entries(f.failuresByCause ?? {});
  return entries.length === 0 ? '' : entries.map(([k, v]) => `${failureReasonText(k)} ${v}`).join(', ');
}

const Row: React.FC<{ name: string; sub?: string; f: AnalyticsFigures; indent?: boolean; rateTracked: boolean }> = ({
  name,
  sub,
  f,
  indent,
  rateTracked,
}) => (
  <tr className={TR}>
    <td className={`${TD} ${indent ? `pl-10 ${MUTED}` : 'font-semibold'}`}>
      {name}
      {sub && <span className={`ml-2 text-[11px] font-normal ${MUTED}`}>{sub}</span>}
    </td>
    <td className={`${TD} tabular-nums`}>{count(f.spotLaunches)}</td>
    <td className={`${TD} tabular-nums`}>
      {count(f.launchFailures)}
      {causes(f) && <span className={`ml-2 text-[11px] ${MUTED}`}>{causes(f)}</span>}
    </td>
    <td className={`${TD} tabular-nums`}>{count(f.interruptions)}</td>
    <td className={`${TD} tabular-nums`}>{count(f.rebalanceRecommendations)}</td>
    <td className={`${TD} tabular-nums`}>{rateTracked ? (f.successRate === null ? 'No launches' : rate(f)) : NOT_TRACKED}</td>
  </tr>
);

const InsightsView: React.FC<{ accountId: number | null }> = ({ accountId }) => {
  const [days, setDays] = useState<number>(30);
  const [sub, setSub] = useState<'overview' | 'events'>('overview');
  const [showAll, setShowAll] = useState(false);
  const [eventsTotal, setEventsTotal] = useState<number | null>(null);
  const { from, to } = lastDays(days);
  const q = useAnalytics(accountId, from, to);
  const insights = useAnalyticsInsights(accountId, from, to);

  if (accountId === null) {
    return <EmptyState icon="mdi:account-search-outline" title="Select an AWS account to see its analytics." />;
  }

  let body: React.ReactNode;
  if (sub === 'events') {
    body = <AnalyticsEventsTable accountId={accountId} from={from} to={to} onTotal={setEventsTotal} />;
  } else if (q.isLoading) {
    body = (
      <div role="status" aria-label="Loading analytics" className={`${CARD} space-y-3 p-5`}>
        {[0, 1, 2].map(i => (
          <div key={i} className="h-4 animate-pulse rounded bg-neutral-100" />
        ))}
      </div>
    );
  } else if (q.isError || !q.data) {
    const requestId = q.error instanceof AutoSpottingApiError ? q.error.requestId : null;
    body = (
      <Notice tone="danger" role="alert" className="py-4">
        <p className="font-semibold">Couldn't load analytics.</p>
        {requestId && <p className="mt-1">{`Request id ${requestId}`}</p>}
        <button type="button" onClick={() => void q.refetch()} className={`mt-3 ${BTN_PRIMARY}`}>
          Retry
        </button>
      </Notice>
    );
  } else {
    const data = q.data;
    const missing = data.notTracked;
    const allMissing = missing.length >= Object.keys(METRIC_LABELS).length;
    const rateTracked = !missing.includes('successRate');
    body = (
      <>
        {missing.length > 0 && (
          <Notice tone="warning" role="status">
            {allMissing
              ? 'No Spot events are recorded for this account yet, so none of these figures is tracked.'
              : `Not tracked for this account: ${missing.map(m => METRIC_LABELS[m] ?? m).join(', ')}.`}
          </Notice>
        )}
        {insights.isLoading && (
          <div role="status" aria-label="Loading analytics charts" className={`${CARD} space-y-3 p-5`}>
            {[0, 1].map(i => (
              <div key={i} className="h-4 animate-pulse rounded bg-neutral-100" />
            ))}
          </div>
        )}
        {insights.isError && (
          <Notice tone="danger" role="alert" className="py-4">
            <p className="font-semibold">Couldn't load the charts and cost figures. The launch table below is complete.</p>
            <button type="button" onClick={() => void insights.refetch()} className={`mt-3 ${BTN_PRIMARY}`}>
              Retry
            </button>
          </Notice>
        )}
        {insights.data && <AnalyticsInsightsPanel data={insights.data} />}
        <details className={`${CARD} group`} data-testid="launch-table">
          <summary className="cursor-pointer px-4 py-3 text-[13px] font-semibold text-neutral-900 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900">
            {`Launches per group (${data.groups.length} ${data.groups.length === 1 ? 'group' : 'groups'})`}
          </summary>
          <div className="overflow-x-auto border-t border-neutral-100">
          <table className={TABLE}>
            <thead>
              <tr className={THEAD_ROW}>
                <th scope="col" className={TH}>Group</th>
                <th scope="col" className={TH}>Spot launches</th>
                <th scope="col" className={TH}>Launch failures</th>
                <th scope="col" className={TH}>Interruptions</th>
                <th scope="col" className={TH}>Rebalance</th>
                <th scope="col" className={TH}>Success rate</th>
              </tr>
            </thead>
            <tbody>
              <Row name="All groups" f={data.totals} rateTracked={rateTracked} />
              {(showAll ? data.groups : data.groups.slice(0, TOP_GROUPS)).map(g => (
                <React.Fragment key={g.groupId}>
                  <Row name={g.name} sub={g.location ?? undefined} f={g.figures} rateTracked={rateTracked} />
                  {g.byType.map(t => (
                    <Row key={`${g.groupId}-${t.instanceType}`} name={t.instanceType} f={t.figures} indent rateTracked={rateTracked} />
                  ))}
                </React.Fragment>
              ))}
            </tbody>
          </table>
          {data.groups.length > TOP_GROUPS && (
            <div className="border-t border-neutral-100 px-4 py-2">
              <button type="button" aria-expanded={showAll} onClick={() => setShowAll(v => !v)} className="text-[12px] font-semibold text-neutral-900 underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900">
                {showAll ? `Show top ${TOP_GROUPS}` : `Show all ${data.groups.length} groups`}
              </button>
            </div>
          )}
        </div>
        </details>
        {!allMissing && data.groups.length === 0 && (
          <EmptyState icon="mdi:chart-line" title="No Spot events in this range." />
        )}
      </>
    );
  }

  return (
    <section aria-label="Insights" className="space-y-4">
      <div role="tablist" aria-label="Insights sections" className="flex gap-1 border-b border-neutral-200">
        {([['overview', 'Summary'], ['events', eventsTotal === null ? 'Events' : `Events (${eventsTotal})`]] as const).map(([id, label]) => (
          <button
            key={id}
            type="button"
            role="tab"
            id={`analytics-tab-${id}`}
            aria-selected={sub === id}
            aria-controls="analytics-panel"
            onClick={() => setSub(id)}
            className={`-mb-px border-b-2 px-4 py-2 text-[13px] font-semibold focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900 ${
              sub === id ? 'border-neutral-900 text-neutral-900' : 'border-transparent text-neutral-600 hover:text-neutral-900'
            }`}
          >
            {label}
          </button>
        ))}
      </div>
      <div className={`${CARD} flex items-center gap-2 px-4 py-3`}>
        <span className={`mr-1 ${CARD_TITLE}`}>Range (IST day)</span>
        {RANGE_OPTIONS.map(o => (
          <button
            key={o.days}
            type="button"
            aria-pressed={days === o.days}
            onClick={() => setDays(o.days)}
            className={rangeButtonClass(days === o.days)}
          >
            {o.label}
          </button>
        ))}
      </div>
      <div id="analytics-panel" role="tabpanel" aria-labelledby={`analytics-tab-${sub}`} className="space-y-4">
        {body}
      </div>
    </section>
  );
};

export default InsightsView;
