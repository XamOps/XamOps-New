import React, { useEffect } from 'react';
import { Icon } from '@iconify/react';
import type { RegionCoverage } from '../../../api/autospottingApi';
import { useOptionalTopbarDispatch } from '../../../contexts/TopbarContext';
import RegionCoverageList from './RegionCoverageList';
import { FOCUS } from './theme';
interface AutoSpottingHeaderProps {
  refreshDisabled: boolean;
  onRefresh: () => void;
  coverage?: RegionCoverage;
  glossaryOpen: boolean;
  onToggleGlossary: () => void;
}
const BTN_TOPBAR = `inline-flex h-8 items-center gap-1.5 rounded-md border border-neutral-300 bg-white px-2.5 text-[12px] font-semibold text-neutral-900 transition-colors hover:bg-neutral-100 disabled:cursor-not-allowed disabled:opacity-40 ${FOCUS}`;
const Actions: React.FC<Omit<AutoSpottingHeaderProps, 'coverage'>> = ({ refreshDisabled, onRefresh, glossaryOpen, onToggleGlossary }) => (
  <div className="flex items-center gap-2 font-['Plus_Jakarta_Sans',Inter,system-ui,sans-serif]">
    <button type="button" aria-expanded={glossaryOpen} aria-controls="as-glossary" onClick={onToggleGlossary} className={BTN_TOPBAR}>
      <Icon icon="mdi:book-open-variant" width={14} aria-hidden="true" />
      Glossary
    </button>
    <button type="button" onClick={onRefresh} disabled={refreshDisabled} className={BTN_TOPBAR}>
      <Icon icon="mdi:refresh" width={14} aria-hidden="true" />
      Refresh
    </button>
  </div>
);
/**
 * The page's header controls live in the app top bar (addendum "merge header into topbar"): the event-coverage chip
 * next to the "Autospotting" title (PD-23 wording: rules installed, not "connected"), and Glossary and Refresh in the
 * bar's page-actions slot. The page renders no title block of its own. Outside a TopbarProvider (the page rendered on
 * its own) the same controls show inline at the top of the page.
 */
const AutoSpottingHeader: React.FC<AutoSpottingHeaderProps> = ({ refreshDisabled, onRefresh, coverage, glossaryOpen, onToggleGlossary }) => {
  const topbar = useOptionalTopbarDispatch();
  useEffect(() => {
    if (!topbar) return;
    topbar.setTitleAdornment(<RegionCoverageList coverage={coverage} />);
  }, [topbar, coverage]);
  useEffect(() => {
    if (!topbar) return;
    topbar.setActions(
      <Actions refreshDisabled={refreshDisabled} onRefresh={onRefresh} glossaryOpen={glossaryOpen} onToggleGlossary={onToggleGlossary} />,
    );
  }, [topbar, refreshDisabled, onRefresh, glossaryOpen, onToggleGlossary]);
  useEffect(
    () => () => {
      topbar?.setTitleAdornment(null);
      topbar?.clearActions();
    },
    [topbar],
  );
  if (topbar) return null;
  return (
    <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
      <RegionCoverageList coverage={coverage} />
      <Actions refreshDisabled={refreshDisabled} onRefresh={onRefresh} glossaryOpen={glossaryOpen} onToggleGlossary={onToggleGlossary} />
    </div>
  );
};
export default AutoSpottingHeader;
