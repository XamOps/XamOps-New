import React, { useState } from 'react';
import { AutoSpottingApiError, type AsQuickCreate } from '../../../api/autospottingApi';
import { useEnableAsOnly } from '../../../hooks/autospotting/useAsConnection';
import AsDialog from './AsDialog';
import IstTime from './IstTime';
import { AS_BTN_PRIMARY, AS_BTN_SECONDARY, AS_LINK, AS_MONO, AS_TEXT, AS_TEXT_MUTED, AS_TEXT_SECONDARY } from './asOnlyStyles';
import { reasonForError } from './reasons';

/**
 * Every string of the Rotate ExternalId screen, in one place so the wording can be signed off and changed without
 * touching the logic (open question OPEN-1 in the flag-on blockers plan: placement and copy need product approval
 * before the flag goes on).
 */
export const ROTATE_AS_COPY = {
  menuItem: 'Rotate ExternalId',
  title: 'Rotate the ExternalId',
  summary: 'Issue a new ExternalId for the XamOps AutoSpotting role in this account.',
  intro:
    'XamOps creates a new ExternalId. Nothing changes in your account until you update the AutoSpotting stack in the AWS console with it.',
  start: 'Create a new ExternalId',
  cancel: 'Cancel',
  close: 'Close',
  stepsHeading: 'Update the stack',
  step1: 'Open the stack update page in the AWS console.',
  step2: 'Keep the current template and replace the ExternalId parameter with the value below. Leave the other parameters as they are.',
  openStack: 'Open the stack update page',
  viewTemplate: 'View template',
  externalIdLabel: 'New ExternalId',
  copy: 'Copy',
  copied: 'Copied',
  copyFailed: 'Copy failed. Select the value and copy it.',
  expiresLabel: 'Use it before',
  secretNote: 'This value is a secret and is shown once. Do not share this page. Closing this screen removes it from the page.',
  oldStops:
    'The current ExternalId stops working as soon as the stack is updated. XamOps then switches to the new one on its own, so changes to groups keep working. The next check makes the switch permanent. Use Check now to do it sooner.',
  failed: 'Request failed. Try again.',
  notAvailable: 'There is no AutoSpotting connection to rotate for this account.',
} as const;

/** Plain sentence for a Rotate failure; never a raw provider message. */
export function rotateErrorText(e: unknown): string {
  if (e instanceof AutoSpottingApiError) {
    if (e.code === 'AS_ONLY_NOT_CONNECTED') return ROTATE_AS_COPY.notAvailable;
    return reasonForError(e);
  }
  return ROTATE_AS_COPY.failed;
}

interface Props {
  accountId: number;
  onClose: () => void;
}

/**
 * Owner action "Rotate ExternalId" (OQ-47). Step 1 confirms; step 2 shows the stack update link and the new
 * ExternalId. The new ExternalId lives in this component's state only (never in the query cache) and is gone when the
 * dialog closes.
 */
const RotateAsDialog: React.FC<Props> = ({ accountId, onClose }) => {
  const rotate = useEnableAsOnly(accountId);
  const [issued, setIssued] = useState<AsQuickCreate | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [copy, setCopy] = useState<'idle' | 'done' | 'failed'>('idle');

  const submit = () => {
    setError(null);
    rotate.mutate(
      { rotate: true },
      {
        onSuccess: q => setIssued(q),
        onError: e => setError(rotateErrorText(e)),
      },
    );
  };

  const copyId = async () => {
    const value = issued?.newExternalId;
    if (!value) return;
    try {
      await navigator.clipboard.writeText(value);
      setCopy('done');
    } catch {
      setCopy('failed');
    }
  };

  return (
    <AsDialog
      title={ROTATE_AS_COPY.title}
      summary={ROTATE_AS_COPY.summary}
      onClose={onClose}
      busy={rotate.isPending}
      footer={
        issued ? (
          <button type="button" className={AS_BTN_PRIMARY} onClick={onClose}>{ROTATE_AS_COPY.close}</button>
        ) : (
          <>
            <button type="button" className={AS_BTN_SECONDARY} onClick={onClose} disabled={rotate.isPending}>{ROTATE_AS_COPY.cancel}</button>
            <button type="button" className={AS_BTN_PRIMARY} onClick={submit} disabled={rotate.isPending}>{ROTATE_AS_COPY.start}</button>
          </>
        )
      }
    >
      {!issued && <p className={`text-[13px] ${AS_TEXT_SECONDARY}`}>{ROTATE_AS_COPY.intro}</p>}
      {error && <p role="alert" className="mt-3 text-[13px] font-semibold text-red-700">{error}</p>}
      {issued && (
        <div className="space-y-4">
          <section aria-label={ROTATE_AS_COPY.stepsHeading}>
            <h3 className={`text-[13px] font-semibold ${AS_TEXT}`}>{ROTATE_AS_COPY.stepsHeading}</h3>
            <ol className={`mt-1 list-decimal pl-5 text-[13px] ${AS_TEXT_SECONDARY}`}>
              <li>
                {ROTATE_AS_COPY.step1}{' '}
                <a href={issued.url} target="_blank" rel="noopener noreferrer" className={AS_LINK}>{ROTATE_AS_COPY.openStack}</a>
                {issued.stackName && <span className={AS_MONO}>{` ${issued.stackName}`}</span>}
              </li>
              <li>{ROTATE_AS_COPY.step2}</li>
            </ol>
            {issued.templateUrl && (
              <p className="mt-2">
                <a href={issued.templateUrl} target="_blank" rel="noopener noreferrer" className={`${AS_LINK} text-[13px]`}>{ROTATE_AS_COPY.viewTemplate}</a>
              </p>
            )}
          </section>
          {issued.newExternalId && (
            <section aria-label={ROTATE_AS_COPY.externalIdLabel}>
              <h3 className={`text-[12px] font-semibold uppercase tracking-wide ${AS_TEXT_MUTED}`}>{ROTATE_AS_COPY.externalIdLabel}</h3>
              <div className="mt-1 flex flex-wrap items-center gap-3">
                <code data-testid="new-external-id" className={`${AS_MONO} rounded border border-neutral-200 bg-neutral-50 px-2 py-1 ${AS_TEXT}`}>
                  {issued.newExternalId}
                </code>
                <button type="button" className={AS_BTN_SECONDARY} onClick={copyId}>{ROTATE_AS_COPY.copy}</button>
                {copy === 'done' && <span role="status" className={`text-[12px] ${AS_TEXT_MUTED}`}>{ROTATE_AS_COPY.copied}</span>}
                {copy === 'failed' && <span role="status" className={`text-[12px] ${AS_TEXT_MUTED}`}>{ROTATE_AS_COPY.copyFailed}</span>}
              </div>
              <p className={`mt-2 text-[12px] ${AS_TEXT_MUTED}`}>
                {ROTATE_AS_COPY.expiresLabel}: <IstTime value={issued.expiresAt} />
              </p>
            </section>
          )}
          <p className={`text-[12px] ${AS_TEXT_MUTED}`}>{ROTATE_AS_COPY.secretNote}</p>
          <p className={`text-[13px] ${AS_TEXT_SECONDARY}`}>{ROTATE_AS_COPY.oldStops}</p>
        </div>
      )}
    </AsDialog>
  );
};

export default RotateAsDialog;
