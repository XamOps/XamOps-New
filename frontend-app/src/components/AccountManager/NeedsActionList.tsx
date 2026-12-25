import React from 'react';
import { BTN_SECONDARY, FAINT, FONT_BODY, INK, MUTED, SIZE_SM, TONE_STRIPE, ToneIcon } from '../Accounts/kit';

export interface ActionItem {
  key: string;
  name: string;
  provider: string;
  title: string;
  detail: string;
  /** The one button that fixes it. Without one, the button opens the details. */
  fixLabel?: string;
  onFix?: () => void;
  onOpen: () => void;
}

/** Each connection that needs action, what broke in plain words, and one button to fix it. */
const NeedsActionList: React.FC<{ items: ActionItem[] }> = ({ items }) => {
  if (items.length === 0) return null;
  return (
    <section aria-labelledby="needs-action-title" className="rounded border border-[#e4e4e4]">
      <h2
        id="needs-action-title"
        className={`m-0 flex items-center gap-2 border-b border-[#e4e4e4] px-3.5 py-2.5 text-[13px] font-semibold ${INK} ${FONT_BODY}`}
      >
        <ToneIcon tone="warn" />
        {items.length === 1 ? '1 connection needs action' : `${items.length} connections need action`}
      </h2>
      <ul className="m-0 list-none p-0">
        {items.map((it) => (
          <li
            key={it.key}
            className="grid grid-cols-[4px_minmax(0,1fr)] items-center gap-x-3 border-b border-[#e4e4e4] last:border-b-0 sm:grid-cols-[4px_minmax(0,1fr)_auto]"
          >
            <span aria-hidden="true" className={`row-span-2 self-stretch sm:row-span-1 ${TONE_STRIPE.bad}`} />
            <div className="min-w-0 pr-3.5 pt-2.5 sm:py-2.5 sm:pr-0">
              <button
                type="button"
                onClick={it.onOpen}
                className={`rounded-sm text-left text-[13.5px] font-semibold ${INK} hover:underline hover:!transform-none hover:!shadow-none focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[#1f4fd1]`}
              >
                {it.name}
              </button>{' '}
              <span className={`text-[12.5px] ${FAINT}`}>{it.provider}</span>
              <p className={`m-0 mt-0.5 text-[13px] ${MUTED}`}>
                <span className={INK}>{it.title}.</span> {it.detail}
              </p>
            </div>
            <div className="pb-2.5 pt-2 sm:mr-3.5 sm:p-0">
              <button type="button" onClick={it.onFix ?? it.onOpen} className={`${BTN_SECONDARY} ${SIZE_SM}`}>
                {it.fixLabel ?? 'View details'}
              </button>
            </div>
          </li>
        ))}
      </ul>
    </section>
  );
};

export default NeedsActionList;
