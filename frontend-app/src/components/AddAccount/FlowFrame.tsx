/**
 * The frame every Add account flow shares: a vertical stepper on the left, one step's form on the
 * right with Back and Continue under it, and a success screen at the end.
 */
import React, { useEffect, useRef } from 'react';
import {
  BTN_PRIMARY, BTN_SECONDARY, Banner, FONT_TITLE, INK, KeyValueList, MUTED, SIZE_MD, Spinner, Stepper,
  type KeyValueRow, type StepItem,
} from '../Accounts/kit';

export const FlowFrame: React.FC<{ steps: StepItem[]; current: number; children: React.ReactNode }> = ({ steps, current, children }) => (
  <div className="grid items-start gap-6 lg:grid-cols-[220px_minmax(0,1fr)] lg:gap-7">
    <Stepper steps={steps} current={current} label="Setup steps" />
    <div className="min-w-0 max-w-[680px]">{children}</div>
  </div>
);

interface StepFormProps {
  title: string;
  lead?: React.ReactNode;
  onSubmit: () => void;
  onBack?: () => void;
  submitLabel: string;
  submitting?: boolean;
  submitDisabled?: boolean;
  /** Between Back and the main button. */
  secondary?: React.ReactNode;
  children?: React.ReactNode;
}

/**
 * One step. Enter submits it, and its heading takes focus when the step appears, so keyboard and
 * screen reader users start each step at its top.
 */
export const StepForm: React.FC<StepFormProps> = ({
  title, lead, onSubmit, onBack, submitLabel, submitting, submitDisabled, secondary, children,
}) => {
  const heading = useRef<HTMLHeadingElement>(null);
  const form = useRef<HTMLFormElement>(null);
  useEffect(() => { heading.current?.focus(); }, []);
  return (
    <form
      ref={form}
      noValidate
      onSubmit={(e) => {
        e.preventDefault();
        if (submitting || submitDisabled) return;
        onSubmit();
        // Still on this step after a submit means a field was refused: start the fixing there.
        requestAnimationFrame(() => {
          if (form.current?.isConnected) form.current.querySelector<HTMLElement>('[aria-invalid="true"]')?.focus();
        });
      }}
    >
      <h2 ref={heading} tabIndex={-1} className={`m-0 text-[26px] font-semibold leading-[1.1] outline-none ${INK} ${FONT_TITLE}`}>
        {title}
      </h2>
      {lead && <div className={`mb-5 mt-1 text-[13.5px] ${MUTED}`}>{lead}</div>}
      {!lead && <div className="mb-5" />}
      {children}
      <div className="mt-6 flex flex-wrap items-center gap-2 border-t border-[#e4e4e4] pt-4">
        {onBack && (
          <button type="button" onClick={onBack} disabled={submitting} className={`${BTN_SECONDARY} ${SIZE_MD}`}>
            Back
          </button>
        )}
        {secondary}
        <button type="submit" disabled={submitting || submitDisabled} className={`${BTN_PRIMARY} ${SIZE_MD} ml-auto`}>
          {submitting && <Spinner className="border-white/40 border-t-white" />}
          {submitLabel}
        </button>
      </div>
    </form>
  );
};

interface FlowSuccessProps {
  title: string;
  message: React.ReactNode;
  /** Connected, but something still needs doing. */
  warning?: React.ReactNode;
  summary: KeyValueRow[];
  onAddAnother: () => void;
  /** Where "Go to accounts" leads; a tab of the Accounts page. */
  accountsHref: string;
}

export const FlowSuccess: React.FC<FlowSuccessProps> = ({ title, message, warning, summary, onAddAnother, accountsHref }) => {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, []);
  return (
    <div className="max-w-[680px] rounded border border-[#e4e4e4] p-6">
      <h2 ref={heading} tabIndex={-1} className={`m-0 mb-3 text-[28px] font-semibold leading-[1.1] outline-none ${INK} ${FONT_TITLE}`}>
        {title}
      </h2>
      <Banner tone="ok" live>{message}</Banner>
      {warning && <Banner tone="warn" className="mt-2.5">{warning}</Banner>}
      <KeyValueList rows={summary} className="my-4" />
      <div className="flex flex-wrap gap-2">
        <button type="button" onClick={onAddAnother} className={`${BTN_SECONDARY} ${SIZE_MD}`}>Add another</button>
        {/* A full page load, so the account switcher picks up the new connection. */}
        <a href={accountsHref} className={`${BTN_PRIMARY} ${SIZE_MD} ml-auto`}>Go to accounts</a>
      </div>
    </div>
  );
};
