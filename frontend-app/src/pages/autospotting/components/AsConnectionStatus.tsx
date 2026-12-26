import React, { useState } from 'react';
import type { AsConnection, AsUpdateGuide } from '../../../api/autospottingApi';
import { AS_BTN_SECONDARY, AS_CHIP, AS_LINK, AS_TEXT_MUTED, asDotClass, type AsDot } from './asOnlyStyles';

const DOT: Record<string, { dot: AsDot; label: string }> = {
  CONNECTED: { dot: 'connected', label: 'AutoSpotting only' },
  STACK_UNREADABLE: { dot: 'attention', label: 'AutoSpotting only, blocked' },
  ROLE_MISSING: { dot: 'failure', label: 'AutoSpotting access removed' },
  PENDING: { dot: 'probing', label: 'AutoSpotting setup in progress' },
};

interface Props {
  connection: AsConnection | undefined;
  updateGuide?: AsUpdateGuide;
  onDisconnect: () => void;
}

/** One-line header chip: dot, label, version, "Update" link and "Disconnect AutoSpotting" (owners only). */
const AsConnectionStatus: React.FC<Props> = ({ connection: c, updateGuide, onDisconnect }) => {
  const [open, setOpen] = useState(false);
  if (!c || !c.available || c.state === null || c.state === 'DISCONNECTED') return null;
  const look = DOT[c.state];
  if (!look) return null;
  const canDisconnect = c.canManage && (c.state === 'CONNECTED' || c.state === 'STACK_UNREADABLE' || c.state === 'ROLE_MISSING');
  return (
    <div className="relative inline-flex items-center gap-3" data-testid="as-connection-status">
      <span className={AS_CHIP}>
        <span aria-hidden="true" className={asDotClass(look.dot)} />
        <span>{look.label}</span>
        {c.templateVersion && <span className="font-mono text-[11px]">{c.templateVersion}</span>}
      </span>
      {c.updateRequired && updateGuide?.consoleUrl && (
        <a href={updateGuide.consoleUrl} target="_blank" rel="noopener noreferrer" className={`${AS_LINK} text-[12px]`}>
          Update
        </a>
      )}
      {c.updateRequired && !updateGuide?.consoleUrl && <span className={`text-[12px] ${AS_TEXT_MUTED}`}>Update available</span>}
      {canDisconnect && (
        <>
          <button type="button" aria-haspopup="menu" aria-expanded={open} aria-label="AutoSpotting menu" onClick={() => setOpen(o => !o)} className={`${AS_BTN_SECONDARY} !px-2`}>
            …
          </button>
          {open && (
            <div role="menu" className="absolute right-0 top-10 z-10 rounded-md border border-neutral-200 bg-white p-1 shadow-sm">
              <button
                type="button"
                role="menuitem"
                className="block w-full whitespace-nowrap rounded px-3 py-2 text-left text-[13px] font-semibold text-red-700 hover:bg-neutral-100"
                onClick={() => {
                  setOpen(false);
                  onDisconnect();
                }}
              >
                Disconnect AutoSpotting
              </button>
            </div>
          )}
        </>
      )}
    </div>
  );
};

export default AsConnectionStatus;
