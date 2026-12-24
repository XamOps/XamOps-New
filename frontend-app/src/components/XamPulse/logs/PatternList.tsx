import React from 'react';
import type { XpLogPattern } from '../../../types/xampulse';
import { formatAgo, formatCount } from '../../../utils/xampulse/format';
import { parseLogBody } from '../../../utils/xampulse/logLine';
import { EmptyState, SeverityBadge } from '../ui/ui';
import { Sparkline } from '../charts/Visuals';

/**
 * Turns a pattern template into a query that finds its lines: its two longest runs of literal text, each quoted (both
 * must appear). One run alone is often shared by sibling patterns (every line of one logger starts the same way).
 */
export function templateToQuery(template: string): string {
  // The server writes a template's variable parts as '#', the demo as <N>: both are split out. A quote ends a part
  // too: the phrase is searched as written, so it must not contain one.
  const parts = template.split(/<\w+>|\d+|#+|"/).map((s) => s.trim()).filter((s) => s.length > 2);
  if (!parts.length) return `"${template.replace(/"/g, '').trim()}"`;
  const keep = new Set([...parts].sort((a, b) => b.length - a.length).slice(0, 2));
  return parts.filter((p, i) => keep.has(p) && parts.indexOf(p) === i).map((p) => `"${p}"`).join(' ');
}

/**
 * The first literal words of a line, quoted, to filter by "this kind of line". From its message only: the prefix an app
 * writes before it (time, tenant, thread, logger) is shared by unrelated lines, so it would match them too.
 */
export function lineToPatternQuery(body: string): string {
  const first = parseLogBody(body).message.split('\n')[0];
  return templateToQuery(first.replace(/\d+/g, '<N>'));
}

/** A change in percent, rounded for reading: "+79%", "+4.3%", "-12%". */
export function formatChange(pct: number): string {
  const v = Math.abs(pct) < 10 ? Math.round(pct * 10) / 10 : Math.round(pct);
  return `${v > 0 ? '+' : ''}${v}%`;
}

export const PatternList: React.FC<{ patterns: XpLogPattern[]; onPick: (p: XpLogPattern) => void; onSample?: (p: XpLogPattern) => void }> = ({ patterns, onPick, onSample }) => {
  if (!patterns.length) return <EmptyState title="No patterns yet" body="Patterns group similar log lines so a flood becomes a small set of stories." />;
  return <div className="xp-table-wrap"><table className="xp-table">
    <caption className="xp-sr">Log patterns, most frequent first</caption>
    <thead><tr><th scope="col">Pattern</th><th scope="col" className="xp-num">Count</th><th scope="col" className="xp-num">Change</th><th scope="col">Trend</th><th scope="col">First seen</th><th scope="col"><span className="xp-sr">Actions</span></th></tr></thead>
    <tbody>{patterns.map((pattern) => <tr key={pattern.patternId}>
      <td className="xp-pattern-cell">
        <div className="xp-pattern-cell__row">
          <SeverityBadge severity={pattern.severity} />
          <span className="xp-mono xp-pattern-cell__tpl" title={pattern.template}>{pattern.template}</span>
          {pattern.isNew && <span className="xp-pill xp-pill--info">New</span>}
        </div>
      </td>
      <td className="xp-num xp-mono">{formatCount(pattern.count)}</td>
      <td className="xp-num xp-mono" data-status={pattern.isNew || (pattern.deltaPct ?? 0) > 50 ? 'warning' : undefined}>{pattern.isNew ? 'new' : pattern.deltaPct == null ? '—' : formatChange(pattern.deltaPct)}</td>
      <td><Sparkline values={pattern.trend} label={`${pattern.template} occurrence trend`} /></td><td className="xp-mono">{formatAgo(pattern.firstSeen)}</td>
      <td><div className="xp-row"><button type="button" className="xp-btn xp-btn--sm" onClick={() => onPick(pattern)}>Filter lines</button>{onSample && <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={() => onSample(pattern)}>Open sample</button>}</div></td>
    </tr>)}</tbody>
  </table></div>;
};
