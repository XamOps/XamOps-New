import React, { useEffect, useId, useRef, useState } from 'react';
import type { RegionCoverage } from '../../../api/autospottingApi';
import { Icon } from '@iconify/react';
import { IstTime } from './IstTime';
import { FOCUS, MUTED } from './theme';
const LABEL: Record<string, string> = { COVERED: 'Rules installed', MISSING: 'Missing', SKIPPED: 'Skipped', UNKNOWN: 'Unknown' };
/** "5 min ago", "2 h ago", "3 d ago" for the compact chip; the popover shows the exact IST time. */
export function agoText(iso: string, now: number = Date.now()): string {
  const mins = Math.max(0, Math.floor((now - Date.parse(iso)) / 60_000));
  if (mins < 1) return 'just now';
  if (mins < 60) return `${mins} min ago`;
  const hours = Math.floor(mins / 60);
  if (hours < 48) return `${hours} h ago`;
  return `${Math.floor(hours / 24)} d ago`;
}
/**
 * Event coverage per region (design-aws.md §9.4, FR-EVT-02, PO-22), as a compact chip in the app top bar
 * ("16 of 17 regions · last event 2 h ago"), green when every region has its rules installed and amber otherwise.
 * The chip opens a popover with each region. Only a region with its rules installed lets a group convert; any other
 * status shows "Update stack" as the fix. "Rules installed" says the EventBridge rules exist, not that events arrived:
 * each region also shows its last event time or "No events yet", and a quiet region is not a gap. Hidden for a
 * read-only connection and before the first check.
 */
const RegionCoverageList: React.FC<{ coverage: RegionCoverage | undefined }> = ({ coverage }) => {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const popId = useId();
  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') setOpen(false);
    };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDown);
      document.removeEventListener('keydown', onKey);
    };
  }, [open]);
  if (!coverage || !coverage.applicable || coverage.regions.length === 0) return null;
  const total = coverage.regions.length;
  const gaps = coverage.regions.filter(r => r.status !== 'COVERED').length;
  const covered = total - gaps;
  const newest = coverage.regions.reduce<string | null>(
    (best, r) => (r.lastEventAt && (!best || Date.parse(r.lastEventAt) > Date.parse(best)) ? r.lastEventAt : best),
    null,
  );
  return (
    <div ref={ref} className="relative self-center font-['Plus_Jakarta_Sans',Inter,system-ui,sans-serif]" data-testid="region-line">
      <button
        type="button"
        aria-expanded={open}
        aria-controls={popId}
        aria-label={`Event coverage: ${covered} of ${total} regions have rules installed${gaps > 0 ? `, ${gaps} need attention` : ''}. Details`}
        onClick={() => setOpen(o => !o)}
        className={`inline-flex items-center gap-1.5 whitespace-nowrap rounded-full border px-2.5 py-1 text-[12px] font-semibold ${FOCUS} ${
          gaps === 0
            ? 'border-green-200 bg-green-50 text-green-800 hover:bg-green-100'
            : 'border-amber-200 bg-amber-50 text-amber-800 hover:bg-amber-100'
        }`}
      >
        <span aria-hidden="true" className={`inline-block h-2 w-2 rounded-full ${gaps === 0 ? 'bg-green-600' : 'bg-amber-600'}`} />
        {`${covered} of ${total} regions`}
        <span aria-hidden="true">·</span>
        <span className="font-medium">{newest ? `last event ${agoText(newest)}` : 'no events yet'}</span>
        <Icon icon={open ? 'mdi:chevron-up' : 'mdi:chevron-down'} width={14} aria-hidden="true" />
      </button>
      {open && (
        <div
          id={popId}
          role="dialog"
          aria-label="Event coverage"
          className="absolute left-0 top-full z-50 mt-2 w-[540px] max-w-[calc(100vw-2rem)] rounded-lg border border-neutral-200 bg-white p-4 text-[13px] text-neutral-900 shadow-lg"
        >
          <p className="font-semibold">Event coverage</p>
          <p className={`mt-0.5 text-[12px] ${MUTED}`}>
            {`${covered} of ${total} regions: Rules installed${gaps > 0 ? `, ${gaps} need attention` : ''}`}
            {' · '}
            {newest ? (
              <>
                Last event <IstTime value={newest} />
              </>
            ) : (
              'No events yet'
            )}
          </p>
          <ul className="mt-3 max-h-[320px] space-y-1 overflow-y-auto">
            {[...coverage.regions].sort((a, b) => Number(a.status === 'COVERED') - Number(b.status === 'COVERED')).map(r => (
              <li key={r.region} className="flex items-center justify-between gap-3 border-b border-neutral-100 py-1 last:border-b-0">
                <span
                  className={`inline-flex items-center gap-1 whitespace-nowrap text-[12px] font-semibold ${r.status === 'COVERED' ? 'text-green-700' : 'text-amber-800'}`}
                >
                  <Icon icon={r.status === 'COVERED' ? 'mdi:check-circle' : 'mdi:alert-outline'} width={12} aria-hidden="true" />
                  {`${r.region}: ${LABEL[r.status] ?? r.status}`}
                </span>
                <span className={`whitespace-nowrap text-[11px] ${MUTED}`}>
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
          {gaps > 0 && <p className="mt-3 text-[12px] text-amber-800">Groups in an uncovered region can't convert. Update stack to cover them.</p>}
        </div>
      )}
    </div>
  );
};
export default RegionCoverageList;
