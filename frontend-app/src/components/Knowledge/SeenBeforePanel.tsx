import React from 'react';
import { Link } from 'react-router-dom';
import type { SeenBeforeMatch } from './knowledgeApi';
import { seenBeforeSentence, sourceHref } from './knowledgeModel';
/**
 * Approved causes and fixes from earlier incidents or tickets that match this one. Renders nothing without matches.
 * Styled with the XamPulse tokens, so it sits inside an .xp-root.
 */
export const SeenBeforePanel: React.FC<{ matches: SeenBeforeMatch[] | null | undefined }> = ({ matches }) => {
  if (!matches || matches.length === 0) return null;
  return (
    <ul className="xp-list" aria-label="Seen before matches">
      {matches.map((m) => (
        <li key={m.entryId} className="xp-item">
          <p className="leading-relaxed break-words">{seenBeforeSentence(m)}</p>
          <p className="mt-1 xp-t-sm xp-muted break-words">Why it matched: {m.why}</p>
          <Link
            to={sourceHref({ sourceType: m.sourceType, sourceId: m.sourceId, category: m.category })}
            className="mt-1 inline-block xp-link xp-t-sm break-words"
          >
            Open the earlier {m.sourceType === 'TICKET' ? 'ticket' : 'incident'}{m.title ? `: ${m.title}` : ''}
          </Link>
        </li>
      ))}
    </ul>
  );
};
export default SeenBeforePanel;
