import React, { useState } from 'react';

/** A change the assistant proposes. Nothing runs until the user clicks Confirm. */
export interface ProposedAction {
  id: string;
  /** Short verb phrase, e.g. "Resume Spot group". */
  title: string;
  /** The exact change, e.g. "Set e2e-as-asg-sf from Paused to Active". */
  change: string;
}

type RowState = 'pending' | 'running' | 'done' | 'cancelled' | 'failed';

/**
 * One proposed change with Confirm / Cancel. {@code onConfirm} runs only on the click; its returned text (or error)
 * replaces the buttons, so the outcome stays visible in the conversation.
 */
export const XamAiConfirmRow: React.FC<{
  action: ProposedAction;
  onConfirm: (action: ProposedAction) => Promise<string>;
}> = ({ action, onConfirm }) => {
  const [state, setState] = useState<RowState>('pending');
  const [note, setNote] = useState<string | null>(null);

  const confirm = async () => {
    setState('running');
    try {
      setNote(await onConfirm(action));
      setState('done');
    } catch (e) {
      setNote(e instanceof Error ? e.message : 'The change failed.');
      setState('failed');
    }
  };

  return (
    <div className="xai-confirm" data-state={state}>
      <div className="xai-confirm__text">
        <div className="xai-confirm__title">{action.title}</div>
        <div className="xai-confirm__change">{action.change}</div>
        {note && <div className={`xai-confirm__note${state === 'failed' ? ' xai-confirm__note--bad' : ''}`}>{note}</div>}
        {state === 'cancelled' && <div className="xai-confirm__note">Cancelled. Nothing was changed.</div>}
      </div>
      {(state === 'pending' || state === 'running') && (
        <div className="xai-confirm__buttons">
          <button type="button" className="xai-btn" onClick={() => setState('cancelled')} disabled={state === 'running'}>
            Cancel
          </button>
          <button type="button" className="xai-btn xai-btn--primary" onClick={confirm} disabled={state === 'running'}>
            {state === 'running' ? 'Working' : 'Confirm'}
          </button>
        </div>
      )}
    </div>
  );
};
