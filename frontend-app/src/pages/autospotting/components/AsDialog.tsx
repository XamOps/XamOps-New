import React, { createContext, useContext, useEffect, useId, useRef } from 'react';
import { Icon } from '@iconify/react';
import { DialogRoot } from '../../../components/ui';
import { EscapeStackContext } from '../../../components/Dspm/datastores/ui/escapeStackContext';
const FOCUSABLE =
  'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

/**
 * Set by the group drawer: a plan or revert dialog inside it renders as a drawer view (title, Back, scrolling body,
 * footer) instead of a centred modal. `titleId` names the drawer while the view is shown.
 */
export interface DrawerViewValue {
  titleId: string;
  backLabel?: string;
}
export const DrawerViewContext = createContext<DrawerViewValue | null>(null);
export const BACK_TO_DETAILS = 'Back to group details';

interface AsDialogProps {
  title: string;
  /** Short summary, wired to aria-describedby. */
  summary?: string;
  onClose: () => void;
  /** While a confirm request is in flight Esc does not close the dialog. */
  busy?: boolean;
  children: React.ReactNode;
  footer?: React.ReactNode;
  /** Modal width (a full Tailwind literal). The plan dialog is wider than the default. */
  maxWidth?: string;
}

/** Initial focus on the first control; focus back to the trigger on close while it is still in the page. */
function useDialogFocus(ref: React.RefObject<HTMLElement | null>) {
  const trigger = useRef<Element | null>(null);
  useEffect(() => {
    trigger.current = document.activeElement;
    const first = ref.current?.querySelector<HTMLElement>(FOCUSABLE);
    (first ?? ref.current)?.focus();
    return () => {
      if (trigger.current instanceof HTMLElement && trigger.current.isConnected) trigger.current.focus();
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);
}

/**
 * The drawer view. Escape goes back to the group details through the drawer's Escape stack (not out of the
 * drawer), and does nothing while a request is in flight.
 */
const DrawerView: React.FC<AsDialogProps & { view: DrawerViewValue }> = ({ title, summary, onClose, busy, children, footer, view }) => {
  const descId = useId();
  const ref = useRef<HTMLElement>(null);
  const stack = useContext(EscapeStackContext);
  const busyRef = useRef(busy);
  busyRef.current = busy;
  const closeRef = useRef(onClose);
  closeRef.current = onClose;
  useDialogFocus(ref);
  useEffect(() => {
    if (!stack) return undefined;
    let unregister: () => void = () => {};
    const register = () => {
      unregister = stack.register({
        // The stack removes the entry before calling close; while busy it is put back so Escape stays held.
        close: () => (busyRef.current ? register() : closeRef.current()),
        returnFocus: null,
      });
    };
    register();
    return () => unregister();
  }, [stack]);
  return (
    <section
      ref={ref}
      aria-labelledby={view.titleId}
      aria-describedby={summary ? descId : undefined}
      tabIndex={-1}
      data-testid="as-drawer-view"
      className="flex min-h-0 flex-1 flex-col text-[rgba(0,0,0,0.88)] outline-none"
    >
      <div className="flex-shrink-0 border-b border-[rgba(0,0,0,0.06)] px-6 py-4">
        <button
          type="button"
          onClick={onClose}
          disabled={busy}
          className="-ml-1 mb-2 inline-flex items-center gap-1 rounded-lg px-1 py-0.5 text-[12px] font-semibold text-indigo-700 hover:bg-indigo-50 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300 disabled:opacity-50"
        >
          <Icon icon="mdi:arrow-left" width={14} aria-hidden="true" />
          {view.backLabel ?? BACK_TO_DETAILS}
        </button>
        <h2 id={view.titleId} className="break-words text-[16px] font-bold">
          {title}
        </h2>
        {summary && (
          <p id={descId} className="mt-1 text-[13px] text-[rgba(0,0,0,0.55)]">
            {summary}
          </p>
        )}
      </div>
      <div className="min-h-0 flex-1 overflow-y-auto overflow-x-hidden px-6 py-5 text-[13px] [overflow-wrap:anywhere]">{children}</div>
      {footer && (
        <div className="flex flex-shrink-0 flex-wrap items-center justify-end gap-3 border-t border-[rgba(0,0,0,0.06)] bg-[rgba(0,0,0,0.015)] px-6 py-4">
          {footer}
        </div>
      )}
    </section>
  );
};

/**
 * The one dialog for the shell (design-ux-ops.md §2.7). Inside the group drawer ({@link DrawerViewContext}) it is a
 * drawer view; elsewhere (account-level dialogs) it is the app's `DialogRoot` modal: scrim offset past the sidebar,
 * focus contained, focus returned to the trigger on close, role=dialog, aria-modal, labelled and described, initial
 * focus on the first control, and Esc closes unless a request is in flight.
 */
export const AsDialog: React.FC<AsDialogProps> = props => {
  const view = useContext(DrawerViewContext);
  if (view) return <DrawerView {...props} view={view} />;
  return <ModalDialog {...props} />;
};

const ModalDialog: React.FC<AsDialogProps> = ({ title, summary, onClose, busy, children, footer, maxWidth = 'max-w-2xl' }) => {
  const titleId = useId();
  const descId = useId();
  const ref = useRef<HTMLDivElement>(null);
  useDialogFocus(ref);
  // react-aria contains focus in the modal layer; this keeps Tab cycling inside the dialog box itself.
  const onKeyDown = (e: React.KeyboardEvent) => {
    if (e.key !== 'Tab' || !ref.current) return;
    const items = Array.from(ref.current.querySelectorAll<HTMLElement>(FOCUSABLE));
    if (items.length === 0) {
      e.preventDefault();
      return;
    }
    const firstEl = items[0];
    const lastEl = items[items.length - 1];
    const active = document.activeElement;
    if (e.shiftKey && (active === firstEl || !ref.current.contains(active))) {
      e.preventDefault();
      lastEl.focus();
    } else if (!e.shiftKey && (active === lastEl || !ref.current.contains(active))) {
      e.preventDefault();
      firstEl.focus();
    }
  };
  return (
    <DialogRoot isOpen onClose={onClose} maxWidth={maxWidth} isKeyboardDismissDisabled={busy} layerClass="z-[90]">
      <div
        ref={ref}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={summary ? descId : undefined}
        tabIndex={-1}
        onKeyDown={onKeyDown}
        className="flex max-h-[90vh] flex-col rounded-2xl bg-white text-[rgba(0,0,0,0.88)] shadow-2xl outline-none"
      >
        <div className="flex-shrink-0 border-b border-[rgba(0,0,0,0.06)] px-6 py-5">
          <h2 id={titleId} className="text-[16px] font-bold">
            {title}
          </h2>
          {summary && (
            <p id={descId} className="mt-1 text-[13px] text-[rgba(0,0,0,0.55)]">
              {summary}
            </p>
          )}
        </div>
        <div className="flex-1 overflow-y-auto px-6 py-5 text-[13px]">{children}</div>
        {footer && (
          <div className="flex flex-shrink-0 items-center justify-end gap-3 border-t border-[rgba(0,0,0,0.06)] bg-[rgba(0,0,0,0.015)] px-6 py-4">
            {footer}
          </div>
        )}
      </div>
    </DialogRoot>
  );
};
export default AsDialog;
