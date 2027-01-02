import React, { useEffect, useRef, useState } from 'react';

/**
 * idle: at rest. listening: the user is typing a question. thinking: an answer is on its way.
 * done: an answer just arrived. error: the answer failed or was stopped.
 */
export type XamAiMarkState = 'idle' | 'listening' | 'thinking' | 'done' | 'error';

/** How long the done or error state stays before the mark returns to idle. */
export const XAMAI_DONE_MS = 1500;

/*
 * The "Converge" mark with more life, still black/white/grey with the one accent:
 * - idle, ambient: the dot breathes slowly, and every 5 s the chevrons draw in once and a soft ring opens;
 * - hover or focus on a parent .xai-cv-host: the thinking motion plays;
 * - listening: the dot beats a little faster, as if paying attention;
 * - thinking: the chevrons close in turn, the dot pulses and an accent arc orbits it;
 * - done: the chevrons snap in, the dot pops and a ring bursts out;
 * - error: the dot turns red and the mark gives one small shake.
 * Every motion stops under prefers-reduced-motion, leaving a still frame per state.
 */
const css = `
.xai-cv{--a:var(--xai-accent,#2F6BFF);--bad:var(--xai-bad,#b91c1c);overflow:visible}
.xai-cv .d{fill:var(--a);stroke:none}
.xai-cv .p{stroke:var(--a);opacity:0}
.xai-cv .o{stroke:var(--a);opacity:0;stroke-dasharray:9 40;stroke-width:1.5}
.xai-cv .l,.xai-cv .r,.xai-cv .d,.xai-cv .p,.xai-cv .g{transform-box:fill-box;transform-origin:center}
.xai-cv .o{transform-origin:12px 12px}
.xai-cv[data-state=thinking] .l{animation:xcv-l 1.1s cubic-bezier(.45,0,.55,1) infinite}
.xai-cv[data-state=thinking] .r{animation:xcv-r 1.1s cubic-bezier(.45,0,.55,1) .18s infinite}
.xai-cv[data-state=thinking] .d{animation:xcv-d 1.1s ease-in-out infinite}
.xai-cv[data-state=thinking] .o{opacity:1;animation:xcv-o .9s linear infinite}
.xai-cv[data-state=listening] .d{animation:xcv-beat .8s ease-in-out infinite}
.xai-cv[data-state=done] .l{animation:xcv-snapl .45s cubic-bezier(.2,1.6,.4,1)}
.xai-cv[data-state=done] .r{animation:xcv-snapr .45s cubic-bezier(.2,1.6,.4,1)}
.xai-cv[data-state=done] .d{animation:xcv-pop .5s cubic-bezier(.2,1.6,.4,1)}
.xai-cv[data-state=done] .p{animation:xcv-p .7s ease-out}
.xai-cv[data-state=error] .d{fill:var(--bad)}
.xai-cv[data-state=error] .g{animation:xcv-shake .4s ease-in-out}
@keyframes xcv-l{50%{transform:translateX(-1.6px)}}
@keyframes xcv-r{50%{transform:translateX(1.6px)}}
@keyframes xcv-d{50%{transform:scale(1.6)}}
@keyframes xcv-o{to{transform:rotate(360deg)}}
@keyframes xcv-beat{0%,100%{transform:scale(1)}40%{transform:scale(1.35)}}
@keyframes xcv-snapl{40%{transform:translateX(1.2px)}}
@keyframes xcv-snapr{40%{transform:translateX(-1.2px)}}
@keyframes xcv-pop{40%{transform:scale(1.9)}}
@keyframes xcv-p{from{opacity:.9;transform:scale(.45)}to{opacity:0;transform:scale(1.8)}}
@keyframes xcv-shake{20%{transform:translateX(-1.2px)}40%{transform:translateX(1.2px)}60%{transform:translateX(-.8px)}80%{transform:translateX(.6px)}}
.xai-cv[data-ambient][data-state=idle] .l{animation:xcv-al 5s ease-in-out infinite}
.xai-cv[data-ambient][data-state=idle] .r{animation:xcv-ar 5s ease-in-out infinite}
.xai-cv[data-ambient][data-state=idle] .d{animation:xcv-breathe 5s ease-in-out infinite}
.xai-cv[data-ambient][data-state=idle] .p{animation:xcv-ap 5s ease-out infinite}
.xai-cv-host:hover .xai-cv[data-state=idle] .l,.xai-cv-host:focus-visible .xai-cv[data-state=idle] .l{animation:xcv-l 1.1s ease-in-out infinite}
.xai-cv-host:hover .xai-cv[data-state=idle] .r,.xai-cv-host:focus-visible .xai-cv[data-state=idle] .r{animation:xcv-r 1.1s ease-in-out .18s infinite}
.xai-cv-host:hover .xai-cv[data-state=idle] .d,.xai-cv-host:focus-visible .xai-cv[data-state=idle] .d{animation:xcv-d 1.1s ease-in-out infinite}
.xai-cv-host:hover .xai-cv[data-state=idle] .o,.xai-cv-host:focus-visible .xai-cv[data-state=idle] .o{opacity:1;animation:xcv-o .9s linear infinite}
@keyframes xcv-al{0%,74%,100%{transform:none}82%{transform:translateX(-1.6px)}88%{transform:translateX(.4px)}}
@keyframes xcv-ar{0%,74%,100%{transform:none}82%{transform:translateX(1.6px)}88%{transform:translateX(-.4px)}}
@keyframes xcv-breathe{0%,100%{transform:scale(1)}30%{transform:scale(1.18)}60%{transform:scale(1)}82%{transform:scale(1.55)}}
@keyframes xcv-ap{0%,80%{opacity:0;transform:scale(.45)}84%{opacity:.7}100%{opacity:0;transform:scale(1.7)}}
@media(prefers-reduced-motion:reduce){.xai-cv *{animation:none!important}.xai-cv[data-state=thinking] .d{transform:scale(1.55)}.xai-cv[data-state=thinking] .o{opacity:1}}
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
   * Idle only: the dot breathes, and every 5 seconds the chevrons draw in and a ring opens, so the entry point reads
   * as live. Separately, any parent with the class `xai-cv-host` plays the thinking motion on hover and keyboard focus.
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
    <g className="g">
      <path className="l" d="M3.5 5.5 9 12 3.5 18.5" />
      <path className="r" d="M20.5 5.5 15 12 20.5 18.5" />
      <circle className="o" cx="12" cy="12" r="6.5" />
      <circle className="p" cx="12" cy="12" r="4" />
      <circle className="d" cx="12" cy="12" r="1.6" />
    </g>
  </svg>
);

/**
 * Thinking while busy; done (or error) for XAMAI_DONE_MS once busy ends, then idle. Listening while the user types,
 * when {@code typing} is passed.
 */
export function useXamAiMarkState(busy: boolean, opts: { failed?: boolean; typing?: boolean } = {}): XamAiMarkState {
  const [state, setState] = useState<XamAiMarkState>(busy ? 'thinking' : 'idle');
  const wasBusy = useRef(busy);
  const failed = useRef(opts.failed);
  failed.current = opts.failed;
  useEffect(() => {
    if (busy) {
      wasBusy.current = true;
      setState('thinking');
      return undefined;
    }
    if (!wasBusy.current) return undefined;
    wasBusy.current = false;
    setState(failed.current ? 'error' : 'done');
    const t = window.setTimeout(() => setState('idle'), XAMAI_DONE_MS);
    return () => window.clearTimeout(t);
  }, [busy]);
  if (state === 'idle' && opts.typing) return 'listening';
  return state;
}

export default XamAiMark;
