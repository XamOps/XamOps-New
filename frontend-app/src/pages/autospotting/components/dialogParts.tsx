/** Pieces the plan, revert and batch dialogs share, in the app's table-card and notice styles. */
import React from 'react';
import type { ConfirmOutcome } from './reasons';
import { diffFieldLabel, diffValue } from './diffText';
import { BTN_SECONDARY, MUTED, Notice, TABLE, TD_SM, TH_SM, THEAD_ROW, TR, type Tone } from './theme';

/** Fields whose value is a comma-joined list; shown as wrapping chips, one per item. */
const LIST_FIELDS = new Set(['overrides']);

/** A list of names as chips that wrap onto as many lines as they need (never cut off). */
export const ValueChips: React.FC<{ items: string[]; tone?: 'muted' | 'accent' }> = ({ items, tone = 'muted' }) => (
  <ul className="flex flex-wrap gap-1">
    {items.map(t => (
      <li
        key={t}
        className={`rounded border px-1.5 py-0.5 text-[12px] ${
          tone === 'accent' ? 'border-indigo-200 bg-indigo-50 text-indigo-700' : 'border-[rgba(0,0,0,0.12)] bg-white'
        }`}
      >
        {t}
      </li>
    ))}
  </ul>
);

function DiffCell({ field, value, side }: { field: string; value: string | null; side: 'from' | 'to' }) {
  if (LIST_FIELDS.has(field) && value) {
    const items = value.split(',').map(x => x.trim()).filter(Boolean);
    if (items.length > 1) return <ValueChips items={items} tone={side === 'to' ? 'accent' : 'muted'} />;
  }
  return <>{diffValue(field, value, side)}</>;
}

export const BuildingPlan: React.FC<{ text?: string }> = ({ text = 'Building the plan' }) => (
  <p role="status" className={`mb-4 flex items-center gap-2 text-[13px] ${MUTED}`}>
    <span aria-hidden="true" className="h-2 w-2 animate-pulse rounded-full bg-indigo-500" />
    {text}
  </p>
);

export const DiffTable: React.FC<{
  caption: string;
  targetHeader: string;
  diff: Array<{ field: string; from: string | null; to: string | null }>;
  className?: string;
}> = ({ caption, targetHeader, diff, className = '' }) => (
  <div className={`rounded-xl border border-[rgba(0,0,0,0.12)] ${className}`}>
    <table className={`${TABLE} table-fixed`}>
      <caption className="sr-only">{caption}</caption>
      <thead>
        <tr className={THEAD_ROW}>
          <th scope="col" className={`${TH_SM} w-[28%]`}>
            Field
          </th>
          <th scope="col" className={`${TH_SM} w-[36%]`}>
            Current
          </th>
          <th scope="col" className={`${TH_SM} w-[36%]`}>
            {targetHeader}
          </th>
        </tr>
      </thead>
      <tbody>
        {diff.map(d => (
          <tr key={d.field} className={TR}>
            <td className={`${TD_SM} break-words align-top font-medium [overflow-wrap:anywhere]`}>{diffFieldLabel(d.field)}</td>
            <td className={`${TD_SM} break-words align-top ${MUTED} [overflow-wrap:anywhere]`}>
              <DiffCell field={d.field} value={d.from} side="from" />
            </td>
            <td className={`${TD_SM} break-words align-top font-medium text-indigo-700 [overflow-wrap:anywhere]`}>
              <DiffCell field={d.field} value={d.to} side="to" />
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  </div>
);

const OUTCOME_TONE: Record<ConfirmOutcome['kind'], Tone> = {
  stale: 'warning',
  ack: 'warning',
  busy: 'info',
  forbidden: 'danger',
  message: 'danger',
};

/** A confirm that did not start (design-ux-ops.md §3.3). */
export const Outcome: React.FC<{ outcome: ConfirmOutcome; onViewProgress?: () => void }> = ({ outcome, onViewProgress }) => (
  <Notice tone={OUTCOME_TONE[outcome.kind]} role="alert" className="mb-4">
    {outcome.kind === 'stale' && <p className="font-bold">{outcome.title}</p>}
    <p>{outcome.message}</p>
    {outcome.kind === 'busy' && onViewProgress && (
      <button type="button" onClick={onViewProgress} className={`mt-2 ${BTN_SECONDARY}`}>
        Open Progress
      </button>
    )}
  </Notice>
);
