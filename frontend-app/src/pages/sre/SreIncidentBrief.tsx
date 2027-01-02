import React, { useState } from 'react';
import type { SreIncident, SreInvestigation } from './sreApi';
import { fixSteps, hasCause, parseEvidence, reportLine, reportSteps, SrePlaybook } from './sreModel';

/** The newest line the alert itself wrote (what fired, with its value and host), for before XamAI has written a summary. */
const latestSignal = (incident: SreIncident): string | null => {
  const entries = incident.timeline ?? [];
  for (let i = entries.length - 1; i >= 0; i -= 1) {
    const e = entries[i];
    if ((e.kind === 'FIRING' || e.kind === 'OPENED') && e.text && e.text.trim()) return e.text.trim();
  }
  return null;
};

/** A copy button for one command. Copies only; nothing runs. */
const CopyButton: React.FC<{ text: string }> = ({ text }) => {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard?.writeText(text);
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    } catch {
      // clipboard blocked: the command is still visible to select by hand
    }
  };
  return (
    <button type="button" className="xp-sre-brief__copy" onClick={() => void copy()} aria-label={`Copy command ${text}`}>
      {copied ? 'Copied' : 'Copy'}
    </button>
  );
};

/** One step's text with `commands` shown as code, each with a copy button. */
export const StepText: React.FC<{ text: string }> = ({ text }) => {
  const parts = text.split(/(`[^`]+`)/g).filter((p) => p !== '');
  return (
    <>
      {parts.map((p, i) => {
        if (p.startsWith('`') && p.endsWith('`') && p.length > 2) {
          const cmd = p.slice(1, -1);
          return (
            <span key={i} className="xp-sre-brief__cmd">
              <code>{cmd}</code>
              <CopyButton text={cmd} />
            </span>
          );
        }
        return <React.Fragment key={i}>{p}</React.Fragment>;
      })}
    </>
  );
};

const StepList: React.FC<{ steps: string[]; label: string; ordered?: boolean }> = ({ steps, label, ordered = true }) => {
  const Tag = ordered ? 'ol' : 'ul';
  return (
    <Tag className={`${ordered ? 'list-decimal' : 'list-disc'} pl-5 space-y-1.5 mt-1`} aria-label={label}>
      {steps.map((s, i) => <li key={i}><StepText text={s} /></li>)}
    </Tag>
  );
};

/**
 * What is going on and how to fix it, at the top of the incident: XamAI's summary, impact, cause and fix steps once it
 * has run, and XamOps' standard guidance for the alert type at once (and as a fallback). Show only: nothing here runs.
 */
export const SreIncidentBrief: React.FC<{
  incident: SreIncident;
  inv: SreInvestigation | null | undefined;
  playbook: SrePlaybook[] | null | undefined;
}> = ({ incident, inv, playbook }) => {
  const guides = playbook ?? [];
  const report = inv?.status === 'DONE' ? inv.report : null;
  const summary = reportLine(report, 'Summary');
  const impact = reportLine(report, 'Impact');
  const aiSteps = fixSteps(report);
  const aiVerify = reportSteps(report, 'Check it worked');
  const evidence = parseEvidence(report);
  const signal = latestSignal(incident);
  const cause = hasCause(inv) ? inv?.probableCause : null;
  const standardSteps = guides.flatMap((g) => g.steps);
  const standardVerify = Array.from(new Set(guides.flatMap((g) => g.verify)));
  const standardTitle = guides.map((g) => g.title).join(', ');
  const hasAnything = summary || signal || guides.length > 0 || cause || aiSteps.length > 0;
  if (!hasAnything) return null;

  return (
    <section className="xp-card xp-sre-brief" aria-label="What is going on">
      <div className="xp-sre-brief__grid">
        <div className="min-w-0">
          <div className="xp-eyebrow">What is happening</div>
          {summary ? <p className="xp-sre-brief__lead">{summary}</p>
            : guides[0] ? <p className="xp-sre-brief__lead">{guides[0].meaning}</p> : null}
          {signal && (
            <p className="xp-t-sm xp-muted mt-1" data-testid="sre-brief-signal">
              <span className="font-medium">Latest alert:</span> {signal}
            </p>
          )}
          {impact && (
            <div className="xp-sre__block">
              <div className="xp-muted xp-t-sm">Impact</div>
              <p className="xp-t-md">{impact}</p>
            </div>
          )}

          <div className="xp-sre__block">
            <div className="xp-muted xp-t-sm">{cause ? 'Probable cause' : 'Usual causes'}</div>
            {cause ? (
              <>
                <div className="xp-sre__cause">{cause}</div>
                {inv?.confidence && <div className="xp-muted xp-t-sm">Confidence: {inv.confidence.toLowerCase()}</div>}
                {evidence.length > 0 && (
                  <ul className="mt-1 list-disc pl-5 space-y-1 xp-t-md" aria-label="Why XamAI thinks so">
                    {evidence.slice(0, 3).map((e, i) => <li key={i}>{e}</li>)}
                  </ul>
                )}
              </>
            ) : guides.length > 0 ? (
              <>
                <p className="xp-t-sm xp-muted">XamAI has not confirmed a cause yet. For this kind of alert it is usually one of these:</p>
                <StepList steps={Array.from(new Set(guides.flatMap((g) => g.causes)))} label="Usual causes" ordered={false} />
              </>
            ) : (
              <p className="xp-t-sm xp-muted">XamAI has not confirmed a cause yet.</p>
            )}
          </div>
        </div>

        <div className="min-w-0">
          <div className="xp-eyebrow">How to fix</div>
          {aiSteps.length > 0 ? (
            <>
              <div className="xp-muted xp-t-sm">From XamAI, for this incident</div>
              <StepList steps={aiSteps} label="Fix steps" />
              {standardSteps.length > 0 && (
                <details className="mt-2">
                  <summary className="cursor-pointer xp-link xp-t-sm">Standard steps for {standardTitle}</summary>
                  <StepList steps={standardSteps} label="Standard steps" />
                </details>
              )}
            </>
          ) : standardSteps.length > 0 ? (
            <>
              <div className="xp-muted xp-t-sm">Standard steps for {standardTitle}</div>
              <StepList steps={standardSteps} label="Fix steps" />
            </>
          ) : (
            <p className="xp-t-sm xp-muted">No fix steps yet. XamAI writes them once it has investigated.</p>
          )}

          {(aiVerify.length > 0 || standardVerify.length > 0) && (
            <div className="xp-sre__block">
              <div className="xp-muted xp-t-sm">Check it worked</div>
              <StepList steps={aiVerify.length > 0 ? aiVerify : standardVerify} label="Check it worked" ordered={false} />
            </div>
          )}
          <p className="mt-2 xp-t-xs xp-muted">Suggestions only. Nothing here is run by XamAI or XamOps.</p>
        </div>
      </div>
    </section>
  );
};
