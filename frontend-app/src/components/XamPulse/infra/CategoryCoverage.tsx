import React from 'react';
import { Card } from '../ui/ui';
import { formatPct1 } from '../../../utils/xampulse/infra';
import type { XpInfraCategory, XpVisibility } from '../../../types/xampulse';

/** Bar order: what XamPulse hears from, then what went quiet, then what it only knows from the cloud. */
export const SPLIT_ORDER: XpVisibility[] = ['MONITORED', 'OBSERVED', 'STALE', 'OFFLINE', 'DISCOVERED', 'UNKNOWN'];

const COUNT: Record<XpVisibility, keyof XpInfraCategory> = {
  MONITORED: 'monitored', OBSERVED: 'observed', STALE: 'stale', OFFLINE: 'offline', DISCOVERED: 'discovered', UNKNOWN: 'unknown',
};

/** Each state in this table's own words: what a reader sees of the resource, not the API's state name. */
export const STATE_LABEL: Record<XpVisibility, string> = {
  MONITORED: 'Monitored', OBSERVED: 'Seen in traffic', STALE: 'Stale', OFFLINE: 'Offline', DISCOVERED: 'Inventory only', UNKNOWN: 'State not known',
};

const n = (v: number) => v.toLocaleString('en-US');

/** The states a category's resources are in, in bar order, without the empty ones. Every resource has one state, so they add up to the total. */
export function categoryParts(c: XpInfraCategory): { v: XpVisibility; count: number; words: string }[] {
  return SPLIT_ORDER.map((v) => ({ v, count: c[COUNT[v]] as number })).filter((p) => p.count > 0)
    .map((p) => ({ ...p, words: `${n(p.count)} ${STATE_LABEL[p.v].toLowerCase()}` }));
}

/**
 * What a category's coverage comes to, in words, where it has no percentage: a percentage only means something where an
 * agent can be installed (EC2). Null for an empty category.
 */
export function coverageWords(c: XpInfraCategory): { text: string; quiet: boolean } | null {
  if (c.total === 0) return null;
  const all = (what: string) => (c.total === 1 ? what[0].toUpperCase() + what.slice(1) : c.total === 2 ? `Both ${what}` : `All ${n(c.total)} ${what}`);
  const of = (k: number, what: string) => ({ text: k === c.total ? all(what) : `${n(k)} of ${n(c.total)} ${what}`, quiet: false });
  if (c.observed && !c.monitored) return of(c.observed, 'seen in traffic');
  if (c.monitored || c.observed) return of(c.monitored + c.observed, 'seen');
  return c.stale ? { text: 'None reporting now', quiet: false } : { text: 'Inventory only', quiet: true };
}

/** The line under the title: how much of EC2 XamPulse monitors, what stopped reporting, and what can be enabled now. Null without hosts. */
export function coverageFinding(ec2: XpInfraCategory | undefined, ready: number): { lead: string; rest: string } | null {
  if (!ec2 || ec2.total === 0) return null;
  const noun = ec2.label.startsWith('Servers') ? 'servers' : ec2.label;
  const running = ec2.runningCoveragePct != null && ec2.running != null ? `, ${formatPct1(ec2.runningCoveragePct)} of the ${n(ec2.running)} that ${ec2.running === 1 ? 'is' : 'are'} running` : '';
  // A count keeps its next word on its line (no "145" alone at a line's end).
  const stale = ec2.stale ? ` ${n(ec2.stale)}\u00a0${ec2.stale === 1 ? 'has' : 'have'} stopped reporting.` : '';
  const more = ready ? ` ${n(ready)}\u00a0more can be enabled now.` : '';
  return { lead: `${n(ec2.monitored)} of ${n(ec2.total)} ${noun}`, rest: `${running}.${stale}${more}` };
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
    OFFLINE: 'stopped or removed', DISCOVERED: `known from ${cloud}, no telemetry`, UNKNOWN: '',
  };
  const present = SPLIT_ORDER.filter((v) => rows.some((c) => (c[COUNT[v]] as number) > 0));
  const finding = coverageFinding(rows.find((c) => c.category === 'EC2'), ready);
  return (
    <Card title="What XamPulse sees, by category" id="xp-infra-cov" className="xp-vis-card">
      {finding && <p className="xp-vis-find">XamPulse monitors <b>{finding.lead}</b>{finding.rest}</p>}
      {present.length > 0 && (
        <ul className="xp-vis-key" aria-label="What the colours mean">
          {present.map((v) => <li key={v}><i className="xp-vis-sw" data-vis={v} aria-hidden="true" /><b>{STATE_LABEL[v]}</b>{meaning[v] && ` ${meaning[v]}`}</li>)}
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
                  <button type="button" className="xp-btn xp-vis-btn" title={readyAction.title} onClick={readyAction.onClick}>{readyAction.label}</button>
                )}
              </td>
            </tr>
          );
        })}</tbody>
      </table></div>
    </Card>
  );
};
