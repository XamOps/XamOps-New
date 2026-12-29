import React from 'react';
import { parseRemediation } from './sreModel';
/** The report's "Suggested remediation" bullets, shown as plain text. Nothing here runs anything. */
export const SreRemediation: React.FC<{ report: string | null | undefined }> = ({ report }) => {
  const steps = parseRemediation(report);
  if (steps.length === 0) return null;
  return (
    <div className="mt-3 xp-t-md">
      <div className="xp-muted xp-t-sm">Suggested remediation</div>
      <div className="xp-muted xp-t-sm">Suggestions only. XamAI does not run anything.</div>
      <ul className="mt-1 list-disc pl-5 space-y-1" aria-label="Suggested remediation">
        {steps.map((s, i) => <li key={i}>{s}</li>)}
      </ul>
    </div>
  );
};
