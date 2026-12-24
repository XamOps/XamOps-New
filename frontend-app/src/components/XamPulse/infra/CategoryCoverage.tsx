import React from 'react';
import { Radar } from 'lucide-react';
import { Card } from '../ui/ui';
import { VISIBILITY, formatPct1 } from '../../../utils/xampulse/infra';
import type { XpInfraCategory, XpVisibility } from '../../../types/xampulse';

/** Bar order: what XamPulse hears from, then what went quiet, then what it only knows from the cloud. */
export const SPLIT_ORDER: XpVisibility[] = ['MONITORED', 'OBSERVED', 'STALE', 'OFFLINE', 'DISCOVERED', 'UNKNOWN'];

const COUNT: Record<XpVisibility, keyof XpInfraCategory> = {
  MONITORED: 'monitored', OBSERVED: 'observed', STALE: 'stale', OFFLINE: 'offline', DISCOVERED: 'discovered', UNKNOWN: 'unknown',
};

const n = (v: number) => v.toLocaleString('en-US');

/** The states a category's resources are in, in bar order, without the empty ones. Every resource has one state, so they add up to the total. */
export function categoryParts(c: XpInfraCategory): { v: XpVisibility; count: number; words: string }[] {
  return SPLIT_ORDER.map((v) => ({ v, count: c[COUNT[v]] as number })).filter((p) => p.count > 0)
    .map((p) => ({ ...p, words: `${n(p.count)} ${VISIBILITY[p.v].label.toLowerCase()}` }));
}

/**
 * What a category's coverage comes to, in words, where it has no percentage: a percentage only means something where an
 * agent can be installed (EC2). Null for an empty category.
 */
export function coverageWords(c: XpInfraCategory): { text: string; quiet: boolean } | null {
  if (c.total === 0) return null;
  const all = (what: string) => (c.total === 1 ? what[0].toUpperCase() + what.slice(1) : c.total === 2 ? `Both ${what}` : `All ${n(c.total)} ${what}`);
  const of = (k: number, what: string) => ({ text: k === c.total ? all(what) : `${n(k)} of ${n(c.total)} ${what}`, quiet: false });
  if (c.monitored && !c.observed) return of(c.monitored, 'monitored');
  if (c.observed && !c.monitored) return of(c.observed, 'observed');
  if (c.monitored && c.observed) return of(c.monitored + c.observed, 'monitored or observed');
  return c.stale ? { text: 'None reporting now', quiet: false } : { text: 'Inventory only', quiet: true };
}

export interface CategoryCoverageProps {
  coverage: XpInfraCategory[];
  /** Every host is an Azure VM: the notes and key name Azure, not AWS. */
  azureOnly: boolean;
  /** Discovered instances the agent can be installed on now (Systems Manager online), and what the EC2 row's button does with them. */
  ready: number;
  readyAction?: { label: string; title: string; onClick: () => void };
}

/**
 * Infrastructure's "What XamPulse sees, by category": each category's resources split by visibility state in one bar,
 * with the counts in words under it, so a row always adds up to its total. EC2 alone gets a percentage, and the next step.
 */
export const CategoryCoverage: React.FC<CategoryCoverageProps> = ({ coverage, azureOnly, ready, readyAction }) => {
  const rows = coverage.filter((c) => c.total > 0 || c.category === 'EC2');
  const cloud = azureOnly ? 'Azure' : 'AWS';
  const meaning: Record<XpVisibility, string> = {
    MONITORED: 'an agent reports now', OBSERVED: 'agents saw connections to it', STALE: 'its agent stopped reporting',
    OFFLINE: `${cloud} reports it stopped`, DISCOVERED: `known from ${cloud}, no telemetry`, UNKNOWN: 'not enough information to tell',
  };
  const present = SPLIT_ORDER.filter((v) => rows.some((c) => (c[COUNT[v]] as number) > 0));
  return (
    <Card title="What XamPulse sees, by category" id="xp-infra-cov" className="xp-vis-card"
      actions={<span className="xp-hint" style={{ margin: 0 }}>Each category is counted on its own; nothing shares a denominator</span>}>
      {present.length > 0 && (
        <ul className="xp-vis-key" aria-label="What the colours mean">
          {present.map((v) => <li key={v}><i className="xp-vis-sw" data-vis={v} aria-hidden="true" /><b>{VISIBILITY[v].label}</b> {meaning[v]}</li>)}
        </ul>
      )}
      <div className="xp-table-wrap"><table className="xp-table xp-vis-table">
        <caption className="xp-sr">Resources per category, split by what XamPulse sees of them, with coverage where XamPulse can monitor the category</caption>
        <thead><tr>
          <th scope="col">Category</th><th scope="col">What XamPulse sees</th><th scope="col" className="xp-num">Total</th><th scope="col">Coverage</th>
          <th scope="col"><span className="xp-sr">Next step</span></th>
        </tr></thead>
        <tbody>{rows.map((c) => {
          const parts = categoryParts(c);
          const ec2 = c.category === 'EC2';
          const note = ec2 ? (c.running != null ? `${n(c.running)} running; ${azureOnly ? 'stopped and deallocated VMs' : 'stopped instances'} cannot report.` : undefined) : c.note;
          const words = coverageWords(c);
          return (
            <tr key={c.category}>
              <th scope="row" className="xp-vis-cat"><b>{c.label}</b>{note && <small>{note}</small>}</th>
              <td className="xp-vis-split">
                {parts.length ? <>
                  <div className="xp-split" aria-hidden="true">{parts.map((p) => <i key={p.v} data-vis={p.v} style={{ flexGrow: p.count }} />)}</div>
                  <div className="xp-split__words">{parts.map((p) => <span key={p.v}>{p.words}</span>)}</div>
                </> : <span className="xp-muted">None discovered</span>}
              </td>
              <td className="xp-num xp-mono xp-vis-total">{n(c.total)}</td>
              <td className="xp-vis-cov">
                {c.coveragePct != null
                  ? <><b className="xp-mono">{formatPct1(c.coveragePct)}</b><small>{n(c.monitored)} of {n(c.total)}{c.runningCoveragePct != null && c.running != null ? ` · ${formatPct1(c.runningCoveragePct)} of the ${n(c.running)} running` : ''}</small></>
                  : words && !ec2 ? <span className={words.quiet ? 'xp-muted' : undefined}>{words.text}</span> : null}
              </td>
              <td className="xp-vis-next">
                {ec2 && ready > 0 && readyAction && (
                  <button type="button" className="xp-btn xp-btn--sm" title={readyAction.title} onClick={readyAction.onClick}><Radar size={12} aria-hidden="true" /> {readyAction.label}</button>
                )}
              </td>
            </tr>
          );
        })}</tbody>
      </table></div>
    </Card>
  );
};
