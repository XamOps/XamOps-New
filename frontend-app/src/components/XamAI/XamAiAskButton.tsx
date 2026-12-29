import React from 'react';
import XamAiMark from './XamAiMark';
import { useOptionalXamAi } from './XamAiContext';

/**
 * "Explain" on an item inside a tab (an incident, an alert, a finding): opens the XamAI drawer and asks about that item,
 * with the item as the question's context. Renders nothing outside the XamAI provider.
 */
const XamAiAskButton: React.FC<{
  /** The question to ask, e.g. "Explain incident 42: Host down on prod-web-1. What caused it and what should I do?" */
  question: string;
  /** The context chip, e.g. "SRE > Incident 42". */
  context: string;
  label?: string;
  className?: string;
}> = ({ question, context, label = 'Explain', className }) => {
  const xamai = useOptionalXamAi();
  if (!xamai) return null;
  return (
    <button
      type="button"
      className={`xai-cv-host inline-flex items-center gap-1.5 h-7 px-2 rounded-md border text-[12px] font-semibold
        border-[rgba(0,0,0,0.16)] text-[rgba(0,0,0,0.8)] hover:bg-[rgba(0,0,0,0.04)]
        dark:border-[rgba(255,255,255,0.2)] dark:text-[rgba(255,255,255,0.85)] dark:hover:bg-[rgba(255,255,255,0.06)]
        disabled:opacity-50 ${className ?? ''}`}
      onClick={(e) => {
        e.stopPropagation();
        xamai.askAbout(question, context);
      }}
      disabled={xamai.busy}
      title={`Ask XamAI: ${question}`}
      aria-label={`${label} with XamAI`}
    >
      <XamAiMark size={14} strokeWidth={1.75} />
      {label}
    </button>
  );
};

export default XamAiAskButton;
