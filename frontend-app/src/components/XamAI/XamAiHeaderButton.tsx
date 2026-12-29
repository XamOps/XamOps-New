import React from 'react';
import XamAiMark, { useXamAiMarkState } from './XamAiMark';
import { useOptionalXamAi } from './XamAiContext';

const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent);

/** Topbar entry point for the XamAI drawer. Renders nothing outside the XamAI provider. */
const XamAiHeaderButton: React.FC<{ dark: boolean }> = ({ dark }) => {
  const xamai = useOptionalXamAi();
  // Hooks run before the early return; outside the provider the mark simply stays idle.
  const last = xamai?.messages[xamai.messages.length - 1];
  const markState = useXamAiMarkState(!!xamai?.busy, { failed: last?.role === 'error' });
  if (!xamai) return null;
  const { open, toggle, support } = xamai;
  const unread = support.unreadFromAdmin > 0;
  const shortcut = isMac ? '⌘J' : 'Ctrl+J';
  const base = 'h-8 flex items-center gap-1.5 px-2 rounded-md border text-[12px] font-semibold transition-colors';
  const idle = dark
    ? 'border-transparent text-[rgba(255,255,255,0.55)] hover:bg-[rgba(255,255,255,0.08)] hover:text-[rgba(255,255,255,0.9)]'
    : 'border-transparent text-[rgba(0,0,0,0.5)] hover:bg-[rgba(0,0,0,0.06)] hover:text-[rgba(0,0,0,0.85)]';
  const active = dark
    ? 'border-[rgba(255,255,255,0.24)] bg-[rgba(255,255,255,0.1)] text-white'
    : 'border-[rgba(0,0,0,0.2)] bg-[rgba(0,0,0,0.05)] text-[rgba(0,0,0,0.88)]';
  return (
    <button
      type="button"
      onClick={toggle}
      className={`${base} ${open ? active : idle} relative xai-cv-host`}
      aria-label={unread ? 'XamAI assistant, new support reply' : 'XamAI assistant'}
      aria-pressed={open}
      aria-keyshortcuts={isMac ? 'Meta+J' : 'Control+J'}
      title={`XamAI (${shortcut})`}
    >
      {/* Thinks while an answer is on its way, so progress shows even with the drawer closed.
          While the drawer is closed it also pulses every few seconds, and it moves on hover or focus. */}
      <XamAiMark state={markState} size={15} strokeWidth={1.75} ambient={!open} />
      <span>XamAI</span>
      {unread && (
        <span className={`absolute top-1 right-1 w-1.5 h-1.5 rounded-full bg-rose-500 ${dark ? 'border border-[#1f1f1f]' : 'border border-white'}`} />
      )}
    </button>
  );
};

export default XamAiHeaderButton;
