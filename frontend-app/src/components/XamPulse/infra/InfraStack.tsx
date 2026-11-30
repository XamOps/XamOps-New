import React from 'react';
import { TIERS, stackOf, tierDef, type LayerModel, type LayerNode } from '../../../utils/xampulse/layers';

const W = 1000;
const LABEL_W = 150;
const BAND_H = 104;
const R = 15;
const MAX_PER_BAND = 10;

const short = (s: string, n = 18) => (s.length > n ? `${s.slice(0, n - 1)}…` : s);

/**
 * One item's stack, like a cross-section: a band per tier (services at the top, zones at the bottom) with the item,
 * what it runs on and what runs on it, each joined to what it runs on. Red is an open incident; a dashed ring is an
 * item without an agent. Select any item to make it the centre.
 */
export const InfraStack: React.FC<{ m: LayerModel; focus: LayerNode; onFocus: (n: LayerNode) => void }> = ({ m, focus, onFocus }) => {
  const stack = stackOf(m, focus.key);
  const pos = new Map<string, { x: number; y: number }>();
  const bands = TIERS.map((t, i) => {
    const all = stack[t.id];
    const shown = all.length > MAX_PER_BAND ? all.slice(0, MAX_PER_BAND - 1) : all;
    const more = all.length - shown.length;
    const slots = shown.length + (more ? 1 : 0);
    const top = i * BAND_H;
    const y = top + BAND_H / 2 - 8;
    const span = W - LABEL_W - 60;
    const xAt = (k: number) => LABEL_W + 30 + ((k + 0.5) * span) / Math.max(slots, 1);
    shown.forEach((n, k) => pos.set(n.key, { x: xAt(k), y }));
    // Labels are cut to the room their slot has (about 7 px a character at 12 px), so neighbours never overlap.
    const chars = Math.max(5, Math.floor(span / Math.max(slots, 1) / 7) - 1);
    return { t, top, y, shown, more, moreX: xAt(shown.length), total: m.tiers[t.id].length, chars };
  });
  const lines = bands.flatMap((b) => b.shown.flatMap((n) => {
    const a = pos.get(n.key);
    const p = n.parent ? pos.get(n.parent) : undefined;
    if (!a || !p) return [];
    const mid = (a.y + R + p.y - R) / 2;
    const onPath = n.key === focus.key || n.parent === focus.key || stack.hosts.length === 1;
    return [{ key: `${n.key}>${n.parent}`, d: `M ${a.x} ${a.y + R} C ${a.x} ${mid}, ${p.x} ${mid}, ${p.x} ${p.y - R}`, strong: onPath }];
  }));
  const pick = (n: LayerNode) => (e: React.KeyboardEvent) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onFocus(n); } };
  return (
    <svg className="xp-stk" viewBox={`0 0 ${W} ${BAND_H * TIERS.length}`} role="group" aria-label={`Stack of ${focus.name}`}>
      {bands.map((b, i) => (
        <g key={b.t.id}>
          <rect className={i % 2 ? 'xp-stk__band xp-stk__band--alt' : 'xp-stk__band'} x={0} y={b.top} width={W} height={BAND_H} />
          <text className="xp-stk__tier" x={16} y={b.top + 30}>{b.t.label}</text>
          <text className="xp-stk__count" x={16} y={b.top + 50}>{b.shown.length + b.more} of {b.total}</text>
          {!b.shown.length && <text className="xp-stk__none" x={LABEL_W + 30} y={b.y + 4}>{b.t.id === 'zones' || focus.tier === 'zones' ? '' : 'None seen'}</text>}
        </g>
      ))}
      {lines.map((l) => <path key={l.key} className={l.strong ? 'xp-stk__line xp-stk__line--strong' : 'xp-stk__line'} d={l.d} />)}
      {bands.map((b) => (
        <g key={`${b.t.id}-nodes`}>
          {b.shown.map((n) => {
            const p = pos.get(n.key)!;
            const isFocus = n.key === focus.key;
            const cls = ['xp-stk__node', `xp-stk__node--${(n.visibility ?? 'none').toLowerCase()}`, n.problems.length ? 'xp-stk__node--problem' : '', isFocus ? 'xp-stk__node--focus' : ''].filter(Boolean).join(' ');
            return (
              <g key={n.key} className={cls} role="button" tabIndex={0} aria-label={`${tierDef(n.tier).one}: ${n.name}${n.problems.length ? `, ${n.problems.length} open incident${n.problems.length === 1 ? '' : 's'}` : ''}`}
                aria-pressed={isFocus} onClick={() => onFocus(n)} onKeyDown={pick(n)}>
                <title>{[n.name, n.sub].filter(Boolean).join('\n')}</title>
                <circle cx={p.x} cy={p.y} r={isFocus ? R + 5 : R} />
                {n.problems.length > 0 && <text className="xp-stk__bang" x={p.x} y={p.y + 4}>!</text>}
                <text className="xp-stk__label" x={p.x} y={p.y + R + 16}>{short(n.name, Math.min(isFocus ? 28 : 22, b.chars))}</text>
              </g>
            );
          })}
          {b.more > 0 && (
            <g className="xp-stk__more">
              <title>{b.more} more: select the item and use the list for all of them</title>
              <circle cx={b.moreX} cy={b.y} r={R} />
              <text x={b.moreX} y={b.y + 4}>+{b.more}</text>
            </g>
          )}
        </g>
      ))}
    </svg>
  );
};

export default InfraStack;
