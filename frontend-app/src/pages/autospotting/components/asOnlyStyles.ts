/**
 * Style tokens of the AutoSpotting-only (read-only plus AutoSpotting) surfaces. They map onto the page's own tokens in
 * theme.tsx (black, white and grey, indigo for actions, tinted state colours), so these surfaces look like the rest of
 * the AutoSpotting page and follow it when the tokens change.
 */
import { BTN_DANGER, BTN_PRIMARY, BTN_SECONDARY, CARD, FOCUS, LINK } from './theme';
export const AS_FOCUS = FOCUS;
export const AS_BTN_PRIMARY = BTN_PRIMARY;
export const AS_BTN_SECONDARY = BTN_SECONDARY;
export const AS_BTN_DANGER = BTN_DANGER;
export const AS_PANEL = CARD;
export const AS_TEXT = 'text-neutral-900';
export const AS_TEXT_SECONDARY = 'text-neutral-700';
export const AS_TEXT_MUTED = 'text-neutral-600';
export const AS_LINK = LINK;
export const AS_MONO = 'font-mono text-[12px]';
/** A neutral chip: white, grey border. */
export const AS_CHIP = 'inline-flex items-center gap-1.5 rounded border border-neutral-200 bg-white px-2 py-0.5 text-[12px] font-medium text-neutral-700';
export type AsDot = 'connected' | 'probing' | 'attention' | 'failure' | 'waiting';
const DOT_COLOR: Record<AsDot, string> = {
  connected: 'bg-green-600',
  probing: 'bg-blue-600',
  attention: 'bg-amber-600',
  failure: 'bg-red-700',
  waiting: 'bg-neutral-400',
};
/** The 8 px square state dot (radius 2). */
export const asDotClass = (d: AsDot): string => `inline-block h-2 w-2 shrink-0 rounded-sm ${DOT_COLOR[d]}`;
