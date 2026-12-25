import React from 'react';
import { PanelRight } from 'lucide-react';
import { useOptionalXamAi } from './XamAiContext';

const isMac = typeof navigator !== 'undefined' && /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent);

/** Topbar entry point for the XamAI drawer. Renders nothing outside the XamAI provider. */
const XamAiHeaderButton: React.FC<{ dark: boolean }> = ({ dark }) => {
  const xamai = useOptionalXamAi();
  if (!xamai) return null;
  const { open, toggle } = xamai;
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
      className={`${base} ${open ? active : idle}`}
      aria-label="XamAI assistant"
      aria-pressed={open}
      aria-keyshortcuts={isMac ? 'Meta+J' : 'Control+J'}
      title={`XamAI (${shortcut})`}
    >
      <PanelRight size={15} strokeWidth={1.75} aria-hidden />
      <span>XamAI</span>
    </button>
  );
};

export default XamAiHeaderButton;
