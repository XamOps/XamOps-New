import React from 'react';
import type { StackCapabilities } from '../../../api/autospottingApi';
import { BTN_PRIMARY, LINK, Notice } from './theme';
import { AS_BTN_PRIMARY } from './asOnlyStyles';
interface Props {
  capabilities: StackCapabilities | undefined;
  /** Opens the XamOps stack update (a change set through the stack updater role). */
  onUpdate: () => void;
  /** Where the console steps live (new template URL, existing parameter values kept). */
  consoleHref: string;
  /**
   * The AutoSpotting-only stack (a read-only account with the AutoSpotting role): the banner names that stack and the
   * update is the guided console update, so there is no change-set button.
   */
  asOnly?: boolean;
}
/**
 * "Update stack" prompt (design-aws.md §10.3, AC-ONB-01): shown on an AWS account whose stack lacks a
 * capability a conversion needs. Names what is missing and offers the two paths. Listing, status,
 * revert and fallback keep working, so the page below stays usable.
 */
const UpdateStackBanner: React.FC<Props> = ({ capabilities, onUpdate, consoleHref, asOnly = false }) => {
  const stackName = asOnly ? 'the XamOps AutoSpotting stack' : 'the XamOps stack in this account';
  if (!capabilities || !capabilities.applicable) return null;
  if (capabilities.versionStatus === 'UNVERIFIED' && !capabilities.updateRequired) {
    // D-23d-03: a stack whose version isn't recorded yet is being checked; telling the customer to update a current stack was wrong.
    return (
      <Notice tone="info" icon="mdi:layers-outline" role="status" aria-label="Checking stack version">
        <p className="font-semibold">Checking the stack version</p>
        <p className="mt-1">
          The version of {stackName} is not recorded yet, so XamOps is checking it. Nothing needs updating until
          that finishes. Listing, status, revert and fallback keep working.
        </p>
      </Notice>
    );
  }
  if (!capabilities.updateRequired) return null;
  const version = capabilities.templateVersion ?? 'not recorded';
  // The wording follows what is missing: a conversion is only held back by a capability it needs (23b Low 6).
  const blocksConversion = capabilities.missing.some(m => m.requiredForConversion !== false);
  return (
    <Notice tone="warning" icon="mdi:layers-outline" role="status" aria-label="Update stack">
      <p className="font-semibold">Update stack</p>
      <p className="mt-1">
        {`${asOnly ? 'The XamOps AutoSpotting stack' : 'The XamOps stack in this account'} (version ${version}) is missing: ${capabilities.missing.map(m => m.label).join(', ')}. `}
        {blocksConversion
          ? `Update it to ${capabilities.latestVersion} to convert groups. Listing, status, revert and fallback keep working.`
          : `Update it to ${capabilities.latestVersion} to add it. Converting groups, listing, status, revert and fallback keep working.`}
      </p>
      <div className="mt-3 flex items-center gap-4">
        {asOnly ? (
          <a href={consoleHref} target="_blank" rel="noopener noreferrer" className={AS_BTN_PRIMARY}>
            Update in the AWS console
          </a>
        ) : (
          <>
            <button type="button" onClick={onUpdate} className={BTN_PRIMARY}>
              Update stack
            </button>
            <a href={consoleHref} className={LINK}>
              Update in the AWS console
            </a>
          </>
        )}
      </div>
    </Notice>
  );
};
export default UpdateStackBanner;
