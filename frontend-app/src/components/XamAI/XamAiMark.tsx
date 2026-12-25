import React, { useEffect, useRef, useState } from 'react';

export type XamAiMarkState = 'idle' | 'thinking' | 'done';

/** How long the done ring stays before the mark returns to idle. */
export const XAMAI_DONE_MS = 1500;

const css = `
.xai-cv{--a:var(--xai-accent,#2F6BFF);overflow:visible}
.xai-cv .d{fill:var(--a);stroke:none}
.xai-cv .p{stroke:var(--a);opacity:0}
.xai-cv .l,.xai-cv .r,.xai-cv .d,.xai-cv .p{transform-box:fill-box;transform-origin:center}
.xai-cv[data-state=thinking] .l{animation:xcv-l 1.2s ease-in-out infinite}
.xai-cv[data-state=thinking] .r{animation:xcv-r 1.2s ease-in-out infinite}
.xai-cv[data-state=thinking] .d{animation:xcv-d 1.2s ease-in-out infinite}
.xai-cv[data-state=done] .p{animation:xcv-p .7s ease-out}
@keyframes xcv-l{50%{transform:translateX(-1.5px)}}
@keyframes xcv-r{50%{transform:translateX(1.5px)}}
@keyframes xcv-d{50%{transform:scale(1.55)}}
@keyframes xcv-p{from{opacity:.9;transform:scale(.45)}to{opacity:0;transform:scale(1.7)}}
.xai-cv[data-ambient][data-state=idle] .l{animation:xcv-al 5s ease-in-out infinite}
.xai-cv[data-ambient][data-state=idle] .r{animation:xcv-ar 5s ease-in-out infinite}
.xai-cv[data-ambient][data-state=idle] .d{animation:xcv-ad 5s ease-in-out infinite}
.xai-cv-host:hover .xai-cv[data-state=idle] .l,.xai-cv-host:focus-visible .xai-cv[data-state=idle] .l{animation:xcv-l 1.2s ease-in-out infinite}
.xai-cv-host:hover .xai-cv[data-state=idle] .r,.xai-cv-host:focus-visible .xai-cv[data-state=idle] .r{animation:xcv-r 1.2s ease-in-out infinite}
.xai-cv-host:hover .xai-cv[data-state=idle] .d,.xai-cv-host:focus-visible .xai-cv[data-state=idle] .d{animation:xcv-d 1.2s ease-in-out infinite}
@keyframes xcv-al{0%,76%,100%{transform:none}84%{transform:translateX(-1.5px)}}
@keyframes xcv-ar{0%,76%,100%{transform:none}84%{transform:translateX(1.5px)}}
@keyframes xcv-ad{0%,76%,100%{transform:none}84%{transform:scale(1.55)}}
@media(prefers-reduced-motion:reduce){.xai-cv *{animation:none!important}.xai-cv[data-state=thinking] .d{transform:scale(1.55)}}
`;

interface XamAiMarkProps {
  state?: XamAiMarkState;
  /** Pixel size. 15 in the header button, 56 in the drawer's empty state. */
  size?: number;
  /** 1.75 matches the header's lucide icons; about 1.35 reads better at 56px. */
  strokeWidth?: number;
  className?: string;
  /** Give a title when the mark stands alone; leave it out when a visible label sits next to it. */
  title?: string;
  /**
   * Idle only: the chevrons open and the dot pulses once every 5 seconds, so the entry point reads as live.
   * Separately, any parent with the class `xai-cv-host` plays the thinking motion on hover and keyboard focus.
   */
  ambient?: boolean;
}

/** XamAI "Converge" mark. Draws in currentColor; set --xai-accent on a parent to change the highlight. */
const XamAiMark: React.FC<XamAiMarkProps> = ({
  state = 'idle',
  size = 15,
  strokeWidth = 1.75,
  className,
  title,
  ambient = false,
}) => (
  <svg
    className={className ? `xai-cv ${className}` : 'xai-cv'}
    data-state={state}
    data-ambient={ambient ? '' : undefined}
    viewBox="0 0 24 24"
    width={size}
    height={size}
    fill="none"
    stroke="currentColor"
    strokeWidth={strokeWidth}
    strokeLinecap="round"
    strokeLinejoin="round"
    role={title ? 'img' : undefined}
    aria-label={title}
    aria-hidden={title ? undefined : true}
    focusable="false"
  >
    <style>{css}</style>
    <path className="l" d="M3.5 5.5 9 12 3.5 18.5" />
    <path className="r" d="M20.5 5.5 15 12 20.5 18.5" />
    <circle className="p" cx="12" cy="12" r="4" />
    <circle className="d" cx="12" cy="12" r="1.6" />
  </svg>
);

/** Thinking while busy, done for XAMAI_DONE_MS once busy ends, then idle. */
export function useXamAiMarkState(busy: boolean): XamAiMarkState {
  const [state, setState] = useState<XamAiMarkState>(busy ? 'thinking' : 'idle');
  const wasBusy = useRef(busy);
  useEffect(() => {
    if (busy) {
      wasBusy.current = true;
      setState('thinking');
      return undefined;
    }
    if (!wasBusy.current) return undefined;
    wasBusy.current = false;
    setState('done');
    const t = window.setTimeout(() => setState('idle'), XAMAI_DONE_MS);
    return () => window.clearTimeout(t);
  }, [busy]);
  return state;
}

export default XamAiMark;
