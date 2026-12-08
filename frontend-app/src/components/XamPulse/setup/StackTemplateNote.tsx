import React, { useState } from 'react';
import type { XpStackLink } from '../../../types/xampulse';

/**
 * For an AWS stack update: replace the stack's template with the current one. A stack created from an older
 * template keeps running it on "Use current template" and can ignore parameters it did not use yet (instances added
 * by ID next to a tag rule), so the update would not do what it says.
 */
export const StackTemplateNote: React.FC<{ link: XpStackLink }> = ({ link }) => {
  const [copied, setCopied] = useState(false);
  if (link.action !== 'UPDATE' || !link.templateUrl || !link.templateUrl.startsWith('https://')) return null;
  const copy = () => {
    void navigator.clipboard?.writeText(link.templateUrl!).then(() => {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    }).catch(() => setCopied(false));
  };
  return (
    <div className="xp-banner" role="note" style={{ marginTop: 10 }}>
      <strong>On the AWS page, choose “Replace existing template”, then “Amazon S3 URL”, and use:</strong>
      <div className="xp-row" style={{ margin: '6px 0' }}>
        <code className="xp-mono" style={{ wordBreak: 'break-all' }}>{link.templateUrl}</code>
        <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" aria-label="Copy the template URL" onClick={copy}>{copied ? 'Copied' : 'Copy'}</button>
      </div>
      <p className="xp-muted" style={{ margin: 0 }}>This is the template XamPulse deploys now. “Use current template” can keep an older one that ignores these parameters.</p>
    </div>
  );
};

export default StackTemplateNote;
