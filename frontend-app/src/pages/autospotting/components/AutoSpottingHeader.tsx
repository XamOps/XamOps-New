import React from 'react';
import { Icon } from '@iconify/react';
import type { RegionCoverage } from '../../../api/autospottingApi';
import { IstTime } from './IstTime';
import { BTN_SECONDARY, MUTED } from './theme';
interface AutoSpottingHeaderProps {
  accountName?: string | null;
  refreshDisabled: boolean;
  onRefresh: () => void;
  coverage?: RegionCoverage;
  glossaryOpen: boolean;
  onToggleGlossary: () => void;
  /** Opens the per-region list; the page shows it on its own when a region has a gap. */
  regionsOpen?: boolean;
  onToggleRegions?: () => void;
}
/**
 * The page header of the redesign: title, one-line subtitle, the event-coverage line (PD-23 wording: rules installed,
 * not "connected"), the Glossary and Refresh. The mockup's demo-only Reset is not part of the product.
 */
const AutoSpottingHeader: React.FC<AutoSpottingHeaderProps> = ({ accountName, refreshDisabled, onRefresh, coverage, glossaryOpen, onToggleGlossary, regionsOpen, onToggleRegions }) => {
  const regions = coverage && coverage.applicable && coverage.regions.length > 0 ? coverage.regions : null;
  const covered = regions ? regions.filter(r => r.status === 'COVERED').length : 0;
  const newest = regions
    ? regions.reduce<string | null>((best, r) => (r.lastEventAt && (!best || Date.parse(r.lastEventAt) > Date.parse(best)) ? r.lastEventAt : best), null)
    : null;
  const allCovered = regions !== null && covered === regions.length;
  return (
    <header className="mb-4 flex flex-wrap items-end justify-between gap-x-6 gap-y-2">
      <div className="min-w-0">
        <h1 className="font-['Barlow_Condensed',sans-serif] text-[28px] font-semibold leading-none text-neutral-900">Autospotting</h1>
        <p className={`mt-1.5 text-[13px] ${MUTED}`}>
          {accountName && <span className="font-semibold text-neutral-900">{accountName}</span>}
          {accountName ? ': ' : ''}Run your Auto Scaling groups on Spot and see what it saves.
        </p>
      </div>
      <div className="flex flex-wrap items-center gap-3">
        {regions && (
          <p className="flex items-center gap-1.5 text-[12px] font-medium text-neutral-600" data-testid="region-line">
            <span aria-hidden="true" className={`inline-block h-2 w-2 rounded-sm ${allCovered ? 'bg-green-600' : 'bg-amber-600'}`} />
            {`${covered} of ${regions.length} regions have rules installed`}
            <span aria-hidden="true">·</span>
            {newest ? (
              <span>
                last event <IstTime value={newest} />
              </span>
            ) : (
              <span>no events yet</span>
            )}
            {onToggleRegions && (
              <button type="button" aria-expanded={regionsOpen} onClick={onToggleRegions} className="ml-1 rounded font-semibold text-neutral-900 underline-offset-2 hover:underline focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-neutral-900">
                Details
              </button>
            )}
          </p>
        )}
        <button type="button" aria-expanded={glossaryOpen} aria-controls="as-glossary" onClick={onToggleGlossary} className={BTN_SECONDARY}>
          <Icon icon="mdi:book-open-variant" width={14} aria-hidden="true" />
          Glossary
        </button>
        <button type="button" onClick={onRefresh} disabled={refreshDisabled} className={BTN_SECONDARY}>
          <Icon icon="mdi:refresh" width={14} aria-hidden="true" />
          Refresh
        </button>
      </div>
    </header>
  );
};
export default AutoSpottingHeader;
