import React, { useState } from 'react';
import { TonePill } from '../../components/XamPulse/ui/ui';
import type { SreSecurityFinding } from './sreApi';
import { severityTone } from './SreBits';
import { citedCloudTrailEvents, containNowSteps } from './sreModel';

const cell = (value: string | undefined) => (value ? value : <span className="xp-muted">—</span>);

/** The findings linked to a SECURITY incident, as the server returned them (newest first). */
export const SecurityFindingsCard: React.FC<{ findings: SreSecurityFinding[] }> = ({ findings }) => (
  <section className="xp-card min-w-0" aria-label="Findings">
    <h2>Findings</h2>
    {findings.length === 0 ? (
      <p className="xp-muted xp-t-sm">No linked findings could be read for this incident.</p>
    ) : (
      <div className="xp-table-wrap mt-2">
        <table className="xp-table">
          <thead>
            <tr>
              <th>Source</th>
              <th>Severity</th>
              <th>Title</th>
              <th>Resource</th>
              <th>Principal</th>
              <th>Source IP</th>
              <th>Region</th>
              <th>Status</th>
            </tr>
          </thead>
          <tbody>
            {findings.map((f, i) => (
              <tr key={`${f.source}|${f.title}|${f.resource}|${i}`}>
                <td>{cell(f.source)}</td>
                <td>{f.severity ? <TonePill tone={severityTone(f.severity)}>{f.severity}</TonePill> : cell(undefined)}</td>
                <td><span className="xp-cell-clip" title={f.title}>{cell(f.title)}</span></td>
                <td><span className="xp-cell-clip" title={f.resource}>{cell(f.resource)}</span></td>
                <td><span className="xp-cell-clip" title={f.principal}>{cell(f.principal)}</span></td>
                <td>{cell(f.sourceIp)}</td>
                <td>{cell(f.region)}</td>
                <td>{cell(f.status)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    )}
  </section>
);

/** The CloudTrail lines XamAI cited in its Evidence. */
export const CitedCloudTrailEvents: React.FC<{ report: string | null | undefined }> = ({ report }) => {
  const events = citedCloudTrailEvents(report);
  return (
    <section className="xp-card min-w-0" aria-label="CloudTrail events XamAI cited">
      <h2>CloudTrail events XamAI cited</h2>
      {events.length === 0 ? (
        <p className="xp-muted xp-t-sm">XamAI has not cited any CloudTrail event for this incident.</p>
      ) : (
        <ul className="mt-2 list-disc pl-5 space-y-1 xp-t-md">
          {events.map((e, i) => <li key={i}>{e}</li>)}
        </ul>
      )}
    </section>
  );
};

/** XamAI's "Contain now" steps as a checklist for a person: ticks are local to this page and nothing runs. */
export const ContainNowChecklist: React.FC<{ report: string | null | undefined }> = ({ report }) => {
  const steps = containNowSteps(report);
  const [done, setDone] = useState<Set<number>>(() => new Set());
  const toggle = (i: number) => setDone((prev) => {
    const next = new Set(prev);
    if (next.has(i)) next.delete(i);
    else next.add(i);
    return next;
  });
  return (
    <section className="xp-card min-w-0" aria-label="Contain now">
      <h2>Contain now</h2>
      <p className="xp-muted xp-t-sm">Steps for a person. XamAI never runs them.</p>
      {steps.length === 0 ? (
        <p className="mt-2 xp-t-md xp-muted">XamAI has not suggested containment steps yet.</p>
      ) : (
        <ul className="mt-2 space-y-1 xp-t-md">
          {steps.map((step, i) => (
            <li key={`${i}|${step}`}>
              <label className="inline-flex items-start gap-2">
                <input type="checkbox" className="mt-1" checked={done.has(i)} onChange={() => toggle(i)} />
                <span>{step}</span>
              </label>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
};

/** The security sections of a SECURITY incident's page: findings, cited CloudTrail events and Contain now. */
export const SreIncidentSecurity: React.FC<{ findings: SreSecurityFinding[]; report: string | null | undefined }> = ({ findings, report }) => (
  <div className="grid grid-cols-1 lg:grid-cols-2 gap-4 items-start" data-testid="sre-security">
    <div className="lg:col-span-2 min-w-0"><SecurityFindingsCard findings={findings} /></div>
    <CitedCloudTrailEvents report={report} />
    {/* Keyed by the report so a new investigation starts with nothing ticked. */}
    <ContainNowChecklist key={report ?? ''} report={report} />
  </div>
);
