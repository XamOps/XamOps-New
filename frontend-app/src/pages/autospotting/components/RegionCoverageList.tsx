import React, { useState } from 'react';
import type { RegionCoverage } from '../../../api/autospottingApi';
import { Icon } from '@iconify/react';
import { IstTime } from './IstTime';
import { BTN_SMALL, CARD, CARD_TITLE, MUTED } from './theme';
const LABEL: Record<string, string> = { COVERED: 'Rules installed', MISSING: 'Missing', SKIPPED: 'Skipped', UNKNOWN: 'Unknown' };
/**
 * Event coverage per region on the AWS account view (design-aws.md §9.4, FR-EVT-02, PO-22). One summary row
 * ("17 of 17 regions: Rules installed", the newest last event) with a Details disclosure for the per-region
 * list; the list is collapsed by default; a gap still shows in the summary pill and the note below. Only a region with its rules installed
 * lets a group convert; any other status shows "Update stack" as the fix. "Rules installed" says the
 * EventBridge rules exist, not that events arrived: each region also shows its last event time or "No events
 * yet", and a quiet region is not a gap. Hidden for a read-only connection and before the first check.
 */
const RegionCoverageList: React.FC<{ coverage: RegionCoverage | undefined }> = ({ coverage }) => {
  const [open, setOpen] = useState<boolean | null>(null);
  if (!coverage || !coverage.applicable || coverage.regions.length === 0) return null;
  const total = coverage.regions.length;
  const gaps = coverage.regions.filter(r => r.status !== 'COVERED').length;
  const covered = total - gaps;
  const expanded = open ?? false;
  const newest = coverage.regions.reduce<string | null>(
    (best, r) => (r.lastEventAt && (!best || Date.parse(r.lastEventAt) > Date.parse(best)) ? r.lastEventAt : best),
    null,
  );
  return (
    <section aria-label="Event coverage" className={`${CARD} px-5 py-3 text-[13px]`}>
      <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
        <p className={CARD_TITLE}>Event coverage</p>
        <span
          className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-semibold ${
            gaps === 0 ? 'border-green-200 bg-green-50 text-green-700' : 'border-amber-200 bg-amber-50 text-amber-800'
          }`}
        >
          <Icon icon={gaps === 0 ? 'mdi:check-circle' : 'mdi:alert-outline'} width={12} aria-hidden="true" />
          {`${covered} of ${total} regions: Rules installed${gaps > 0 ? `, ${gaps} need attention` : ''}`}
        </span>
        <span className={`text-[12px] ${MUTED}`}>
          {newest ? (
            <>
              Last event <IstTime value={newest} />
            </>
          ) : (
            'No events yet'
          )}
        </span>
        <button
          type="button"
          aria-expanded={expanded}
          aria-controls="event-coverage-details"
          onClick={() => setOpen(!expanded)}
          className={`${BTN_SMALL} ml-auto`}
        >
          <Icon icon={expanded ? 'mdi:chevron-up' : 'mdi:chevron-down'} width={14} aria-hidden="true" />
          Details
        </button>
      </div>
      {expanded && (
        <div id="event-coverage-details">
          <ul className="mt-2 flex flex-wrap gap-2">
            {coverage.regions.map(r => (
              <li
                key={r.region}
                className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-semibold ${
                  r.status === 'COVERED'
                    ? 'border-green-200 bg-green-50 text-green-700'
                    : 'border-amber-200 bg-amber-50 text-amber-800'
                }`}
              >
                <Icon icon={r.status === 'COVERED' ? 'mdi:check-circle' : 'mdi:alert-outline'} width={12} aria-hidden="true" />
                {`${r.region}: ${LABEL[r.status] ?? r.status}`}
                <span className="font-normal">
                  {' · '}
                  {r.lastEventAt ? (
                    <>
                      Last event: <IstTime value={r.lastEventAt} />
                    </>
                  ) : (
                    'No events yet'
                  )}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}
      {gaps > 0 && (
        <p className={`mt-2 ${MUTED}`}>Groups in an uncovered region can't convert. Update stack to cover them.</p>
      )}
    </section>
  );
};
export default RegionCoverageList;
