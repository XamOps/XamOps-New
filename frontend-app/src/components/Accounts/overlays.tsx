/**
 * The two overlays of the Accounts pages, in their house style: a details panel on the right and a
 * centred dialog. Both are react-aria modals, so focus is trapped and restored, Escape closes the
 * top-most one only, and a dialog opened from the panel stacks above it.
 *
 * Both keep the sidebar (fixed 220px from lg up) out of the dimmed area, as the app's other dialogs
 * do, so the navigation stays sharp.
 */
import React, { useEffect, useState } from 'react';
import { Dialog, Heading, Modal, ModalOverlay } from 'react-aria-components';
import { BTN_DANGER, BTN_PRIMARY, BTN_SECONDARY, Banner, FONT_MONO, FONT_TITLE, INPUT, INK, MUTED, SIZE_MD, Spinner } from './kit';

/* ── Side panel ────────────────────────────────────────────────────────────────────────── */

interface SidePanelProps {
  isOpen: boolean;
  onClose: () => void;
  /** Left of the title: usually the provider tag. */
  leading?: React.ReactNode;
  title: string;
  /** Under the title: provider and status. */
  subtitle?: React.ReactNode;
  children: React.ReactNode;
  /** Actions, pinned to the bottom. */
  footer?: React.ReactNode;
}

export const SidePanel: React.FC<SidePanelProps> = ({ isOpen, onClose, leading, title, subtitle, children, footer }) => (
  <ModalOverlay
    isOpen={isOpen}
    onOpenChange={(open) => { if (!open) onClose(); }}
    isDismissable
    className="fixed inset-0 z-50 bg-black/[0.18] lg:left-[220px]"
  >
    <Modal className="fixed inset-y-0 right-0 flex w-full flex-col border-l border-[#d4d4d4] bg-white outline-none sm:w-[520px]">
      <Dialog className="flex h-full min-h-0 flex-col outline-none">
        {({ close }) => (
          <>
            <div className="flex items-start gap-3 border-b border-[#e4e4e4] px-5 py-4">
              {leading}
              <div className="min-w-0 flex-1">
                <Heading slot="title" className={`m-0 truncate text-[24px] font-semibold leading-[1.1] ${INK} ${FONT_TITLE}`}>
                  {title}
                </Heading>
                {subtitle && <div className={`mt-0.5 flex flex-wrap items-center gap-x-1.5 text-[13px] ${MUTED}`}>{subtitle}</div>}
              </div>
              <button type="button" onClick={close} className={`${BTN_SECONDARY} h-[30px] px-2.5 text-[12.5px]`}>
                Close
              </button>
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto px-5 pb-6 pt-1">{children}</div>
            {footer && <div className="flex flex-wrap items-center gap-2 border-t border-[#e4e4e4] px-5 py-3">{footer}</div>}
          </>
        )}
      </Dialog>
    </Modal>
  </ModalOverlay>
);

/* ── Dialog ────────────────────────────────────────────────────────────────────────────── */

interface DialogShellProps {
  isOpen: boolean;
  onClose: () => void;
  title: string;
  children: React.ReactNode;
  footer?: React.ReactNode;
  /** Tailwind max-width class. */
  width?: string;
  /** Keep it open while a request runs. */
  busy?: boolean;
}

export const DialogShell: React.FC<DialogShellProps> = ({ isOpen, onClose, title, children, footer, width = 'max-w-[480px]', busy }) => (
  <ModalOverlay
    isOpen={isOpen}
    onOpenChange={(open) => { if (!open && !busy) onClose(); }}
    isDismissable={!busy}
    isKeyboardDismissDisabled={busy}
    className="fixed inset-0 z-[60] flex items-center justify-center overflow-y-auto bg-black/30 p-4 lg:left-[220px]"
  >
    <Modal className={`w-full ${width} outline-none`}>
      <Dialog className="flex max-h-[88vh] flex-col rounded-md border border-[#d4d4d4] bg-white outline-none">
        <div className="min-h-0 overflow-y-auto px-5 pb-1 pt-5">
          <Heading slot="title" className={`m-0 mb-2 text-[22px] font-semibold leading-[1.1] ${INK} ${FONT_TITLE}`}>
            {title}
          </Heading>
          <div className={`text-[13.5px] ${MUTED}`}>{children}</div>
        </div>
        {footer && <div className="flex flex-wrap justify-end gap-2 px-5 pb-5 pt-4">{footer}</div>}
      </Dialog>
    </Modal>
  </ModalOverlay>
);

interface ConfirmDialogProps {
  isOpen: boolean;
  title: string;
  children: React.ReactNode;
  confirmLabel: string;
  onConfirm: () => void;
  onCancel: () => void;
  danger?: boolean;
  /** The confirm button stays disabled until exactly this text is typed. */
  typeToConfirm?: string;
  busy?: boolean;
  error?: string | null;
}

/** In place of window.confirm: says what happens, then asks. */
export const ConfirmDialog: React.FC<ConfirmDialogProps> = ({
  isOpen, title, children, confirmLabel, onConfirm, onCancel, danger, typeToConfirm, busy, error,
}) => {
  const [typed, setTyped] = useState('');
  useEffect(() => { if (isOpen) setTyped(''); }, [isOpen]);
  const ready = !typeToConfirm || typed === typeToConfirm;
  return (
    <DialogShell
      isOpen={isOpen}
      onClose={onCancel}
      title={title}
      busy={busy}
      footer={
        <>
          <button type="button" onClick={onCancel} disabled={busy} className={`${BTN_SECONDARY} ${SIZE_MD}`}>
            Cancel
          </button>
          <button
            type="button"
            onClick={onConfirm}
            disabled={!ready || busy}
            className={`${danger ? BTN_DANGER : BTN_PRIMARY} ${SIZE_MD}`}
          >
            {busy && <Spinner className="border-white/40 border-t-white" />}
            {confirmLabel}
          </button>
        </>
      }
    >
      {children}
      {typeToConfirm && (
        <div className="mt-3">
          <label htmlFor="confirm-text" className={`mb-1.5 block text-[13px] font-semibold ${INK}`}>
            Type <span className={`${FONT_MONO} text-[12.5px]`}>{typeToConfirm}</span> to confirm
          </label>
          <input
            id="confirm-text"
            value={typed}
            onChange={(e) => setTyped(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter' && ready && !busy) onConfirm(); }}
            autoComplete="off"
            spellCheck={false}
            autoFocus
            disabled={busy}
            className={INPUT}
          />
        </div>
      )}
      {error && <Banner tone="bad" live className="mt-3">{error}</Banner>}
    </DialogShell>
  );
};
