import React from 'react';
import AsTabs from './AsTabs';
export type ViewId = 'overview' | 'groups' | 'insights' | 'activity' | 'commitments';
/** The page tabs; the selected one lives in `?view=`. Overview is the default. */
export const VIEWS: Array<{ id: ViewId; label: string }> = [
  { id: 'overview', label: 'Overview' },
  { id: 'groups', label: 'Groups' },
  { id: 'insights', label: 'Insights' },
  { id: 'activity', label: 'Activity' },
  { id: 'commitments', label: 'Commitments' },
];
export const DEFAULT_VIEW: ViewId = 'overview';
/** `?view=analytics` was the old name of Insights; it still opens it. */
export function parseView(raw: string | null): ViewId {
  if (raw === 'analytics') return 'insights';
  return VIEWS.some(v => v.id === raw) ? (raw as ViewId) : DEFAULT_VIEW;
}
export const ViewSwitch: React.FC<{
  view: ViewId;
  onChange: (v: ViewId) => void;
  /** Groups needing attention (amber count on Overview) and the managed or listed group count (on Groups). */
  attentionCount?: number;
  groupCount?: number;
}> = ({ view, onChange, attentionCount = 0, groupCount }) => (
  <AsTabs
    label="AutoSpotting views"
    selectedKey={view}
    onSelectionChange={k => onChange(k as ViewId)}
    className="mb-5"
    tabs={VIEWS.map(v => ({
      id: v.id,
      ariaLabel: v.id === 'overview' && attentionCount > 0 ? `Overview, ${attentionCount} need attention` : v.id === 'groups' && groupCount !== undefined ? `Groups, ${groupCount}` : v.label,
      label: (
        <>
          {v.label}
          {v.id === 'overview' && attentionCount > 0 && (
            <span className="rounded bg-amber-600 px-1.5 text-[11px] font-semibold leading-5 text-white" aria-hidden="true">{attentionCount}</span>
          )}
          {v.id === 'groups' && groupCount !== undefined && (
            <span className="rounded bg-neutral-100 px-1.5 text-[11px] font-semibold leading-5 text-neutral-600" aria-hidden="true">{groupCount}</span>
          )}
        </>
      ),
    }))}
  />
);
export default ViewSwitch;
