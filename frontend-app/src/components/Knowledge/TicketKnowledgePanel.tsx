import React, { useEffect, useState } from 'react';
import '../../styles/xampulse.css';
import { fetchTicketKnowledge, SourceKnowledge } from './knowledgeApi';
import { KnowledgeEntryEditor } from './KnowledgeEntryEditor';
import { SeenBeforePanel } from './SeenBeforePanel';
/**
 * The ticket's own cause-and-fix entry and approved fixes from earlier tickets that match it.
 * Hidden when the ticket has neither, or when the knowledge base cannot be read.
 * The ticket pages are light only, so the panel is too: a white card like theirs, with the shared knowledge
 * controls inside a light XamPulse token scope.
 */
export const TicketKnowledgePanel: React.FC<{ ticketId: string | number | null | undefined }> = ({ ticketId }) => {
  const [data, setData] = useState<SourceKnowledge | null>(null);
  useEffect(() => {
    if (ticketId == null || ticketId === '') return undefined;
    let live = true;
    setData(null);
    fetchTicketKnowledge(ticketId)
      .then((d) => { if (live) setData(d); })
      .catch(() => { if (live) setData(null); });
    return () => { live = false; };
  }, [ticketId]);
  if (!data || (!data.entry && data.seenBefore.length === 0)) return null;
  return (
    <section aria-label="Ticket knowledge" className="bg-white border border-[rgba(0,0,0,0.12)] rounded-xl p-5 sm:p-6 min-w-0">
      <div className="xp-root xp-embed flex flex-col gap-5 min-w-0" data-theme="light">
        {data.entry && (
          <div className="min-w-0">
            <h2 className="text-[14px] font-semibold text-[rgba(0,0,0,0.88)]">Cause and fix</h2>
            <p className="mt-0.5 xp-t-sm xp-muted">XamAI drafts the cause and fix a few minutes after a ticket closes. A billing admin approves it.</p>
            <div className="mt-3">
              <KnowledgeEntryEditor entry={data.entry} onChange={(entry) => setData((d) => (d ? { ...d, entry } : d))} />
            </div>
          </div>
        )}
        {data.seenBefore.length > 0 && (
          <div className={`min-w-0${data.entry ? ' pt-5 border-t border-[rgba(0,0,0,0.06)]' : ''}`}>
            <h2 className="text-[14px] font-semibold text-[rgba(0,0,0,0.88)]">Seen before</h2>
            <div className="mt-2">
              <SeenBeforePanel matches={data.seenBefore} />
            </div>
          </div>
        )}
      </div>
    </section>
  );
};
export default TicketKnowledgePanel;
