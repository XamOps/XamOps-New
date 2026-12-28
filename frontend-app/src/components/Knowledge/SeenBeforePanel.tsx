import React from 'react';
import { Link } from 'react-router-dom';
import type { SeenBeforeMatch } from './knowledgeApi';
import { seenBeforeSentence, sourceHref } from './knowledgeModel';
import { knowledgeClasses } from './knowledgeStyles';
/** Approved causes and fixes from earlier incidents or tickets that match this one. Renders nothing without matches. */
export const SeenBeforePanel: React.FC<{ matches: SeenBeforeMatch[] | null | undefined; dark: boolean }> = ({ matches, dark }) => {
  if (!matches || matches.length === 0) return null;
  const { ink, muted, rule } = knowledgeClasses(dark);
  return (
    <ul className="space-y-3" aria-label="Seen before matches">
      {matches.map((m, i) => (
        <li key={m.entryId} className={i > 0 ? `pt-3 border-t ${rule}` : ''}>
          <p className={`text-[13px] leading-relaxed ${ink}`}>{seenBeforeSentence(m)}</p>
          <p className={`mt-1 text-[12px] ${muted}`}>Why it matched: {m.why}</p>
          <Link
            to={sourceHref({ sourceType: m.sourceType, sourceId: m.sourceId, category: m.category })}
            className={`mt-1 inline-block text-[12px] underline ${muted}`}
          >
            Open the earlier {m.sourceType === 'TICKET' ? 'ticket' : 'incident'}{m.title ? `: ${m.title}` : ''}
          </Link>
        </li>
      ))}
    </ul>
  );
};
export default SeenBeforePanel;
