import React from 'react';
import { DialogShell } from '../Accounts/overlays';
import { BTN_SECONDARY, Banner, CopyButton, ExternalIcon, FONT_MONO, INK, MUTED, SIZE_MD, SIZE_SM } from '../Accounts/kit';

/** What the customer has to do to bring their stack onto the current template. */
export interface StackUpdateGuide {
  accountName: string;
  templateUrl: string;
  consoleUrl: string;
  /** Derived the way onboarding derives it; the real stack may have been renamed. */
  likelyStackName: string;
  roleName: string;
  /** The parameters that must be set by hand, with the reason each matters. */
  parameters: { name: string; value: string; why: string }[];
  /**
   * Present only when this account needs two update passes rather than one. Following the steps
   * as written would fail for it, so it is shown above them, not as a footnote.
   */
  twoPassWarning?: string;
  /**
   * The CUR stack (us-east-1) beside the connection stack. Only acted on when
   * `applicable === 'true'` (OWN_CUR accounts). It has no one-click update either.
   */
  cur?: {
    templateUrl: string;
    consoleUrl: string;
    likelyStackName: string;
    region: string;
    applicable: string;
    parameters: { name: string; value: string; why: string }[];
  };
}

const Step: React.FC<{ n: number; children: React.ReactNode }> = ({ n, children }) => (
  <li className="grid grid-cols-[22px_minmax(0,1fr)] gap-3">
    <span aria-hidden="true" className={`grid h-[22px] w-[22px] place-items-center rounded-full border border-[#d4d4d4] text-[11px] ${MUTED} ${FONT_MONO}`}>
      {n}
    </span>
    <div className="min-w-0 text-[13px]">{children}</div>
  </li>
);

/**
 * Instructions rather than a button: AWS has no one-click link that updates an existing stack.
 * Updating the real connection stack is what brings the whole role onto the current template; a
 * second stack beside it could only patch what it was told to, and the two definitions would drift.
 */
const StackUpdateGuideDialog: React.FC<{ guide: StackUpdateGuide | null; onClose: () => void }> = ({ guide, onClose }) => (
  <DialogShell
    isOpen={!!guide}
    onClose={onClose}
    width="max-w-[640px]"
    title={guide ? `Update the stack for ${guide.accountName}` : ''}
    footer={<button type="button" onClick={onClose} className={`${BTN_SECONDARY} ${SIZE_MD}`}>Done</button>}
  >
    {guide && (
      <>
        <p className="mb-4">This updates the stack the account already has. Nothing is deleted or recreated.</p>

        {/* Above the steps: for these accounts, following them as written fails and rolls back. */}
        {guide.twoPassWarning && (
          <Banner tone="warn" title="This account may need two passes" className="mb-4">
            {guide.twoPassWarning}
          </Banner>
        )}

        <ol className={`m-0 list-none space-y-4 p-0 ${INK}`}>
          <Step n={1}>
            <p className="mb-1.5">Sign in to the AWS account and open CloudFormation.</p>
            <a href={guide.consoleUrl} target="_blank" rel="noopener noreferrer" className={`${BTN_SECONDARY} ${SIZE_SM}`}>
              Open CloudFormation <ExternalIcon />
            </a>
          </Step>
          <Step n={2}>
            <p>
              Select the XamOps connection stack, then <strong>Update</strong> → <strong>Replace existing template</strong>.
            </p>
            {/* A guess, not a fact: the stack may have been renamed since. */}
            <p className={`mt-1 text-[12px] ${MUTED}`}>
              Usually named <span className={FONT_MONO}>{guide.likelyStackName}</span>. It is the stack that created{' '}
              <span className={FONT_MONO}>{guide.roleName}</span>.
            </p>
          </Step>
          <Step n={3}>
            <p className="mb-1.5">Choose <strong>Amazon S3 URL</strong> and paste this template:</p>
            <div className="flex items-center gap-2">
              <code className={`min-w-0 flex-1 truncate rounded border border-[#e4e4e4] bg-[#fafafa] px-2.5 py-1.5 text-[11.5px] ${FONT_MONO}`}>
                {guide.templateUrl}
              </code>
              <CopyButton value={guide.templateUrl} what="template URL" />
            </div>
          </Step>
          <Step n={4}>
            <p className="mb-2">On the parameters page, leave everything as it is except these:</p>
            <div className="space-y-2">
              {guide.parameters.map((p) => (
                <div key={p.name} className="rounded border border-[#ecd5ab] bg-[#fdf5e8] px-3 py-2">
                  <p className={`text-[12px] font-semibold ${FONT_MONO}`}>{p.name} = {p.value}</p>
                  <p className={`mt-0.5 text-[12px] ${MUTED}`}>{p.why}</p>
                </div>
              ))}
            </div>
            <p className={`mt-2 text-[12px] ${MUTED}`}>
              Leave <span className={FONT_MONO}>ExternalId</span> on its existing value. Changing it rewrites the role’s trust
              policy and disconnects the account.
            </p>
          </Step>
          <Step n={5}>
            <p>Submit the update. The role is brought onto the current template and the Cost and Usage Report is created in the same operation.</p>
            <p className={`mt-1 text-[12px] ${MUTED}`}>
              AWS delivers the first report within 24 hours. It does not backfill, so earlier months stay unavailable at resource level.
            </p>
          </Step>
        </ol>

        {/* A second, separate stack in its own region. Rarely needed: only when the CUR template changes. */}
        {guide.cur && guide.cur.applicable === 'true' && (
          <div className="mt-5 border-t border-[#e4e4e4] pt-4">
            <p className={`text-[13px] font-semibold ${INK}`}>Cost and Usage Report stack ({guide.cur.region})</p>
            <p className={`mb-2.5 mt-1 text-[12px] ${MUTED}`}>
              Only needed when the report template itself changes. Then update the stack usually named{' '}
              <span className={FONT_MONO}>{guide.cur.likelyStackName}</span> in {guide.cur.region}.
            </p>
            <a href={guide.cur.consoleUrl} target="_blank" rel="noopener noreferrer" className={`${BTN_SECONDARY} ${SIZE_SM}`}>
              Open CloudFormation in {guide.cur.region} <ExternalIcon />
            </a>
          </div>
        )}
      </>
    )}
  </DialogShell>
);

export default StackUpdateGuideDialog;
