import React, { useEffect, useState } from 'react';
import { useTheme } from '../../contexts/ThemeContext';
import { fetchTicketKnowledge, SourceKnowledge } from './knowledgeApi';
import { KnowledgeEntryEditor } from './KnowledgeEntryEditor';
import { SeenBeforePanel } from './SeenBeforePanel';
import { knowledgeClasses } from './knowledgeStyles';
/**
 * The ticket's own cause-and-fix entry and approved fixes from earlier tickets that match it.
 * Hidden when the ticket has neither, or when the knowledge base cannot be read.
 */
export const TicketKnowledgePanel: React.FC<{ ticketId: string | number | null | undefined }> = ({ ticketId }) => {
  const { theme } = useTheme();
  const dark = theme === 'dark';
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
  const { card, ink, muted } = knowledgeClasses(dark);
  return (
    <section aria-label="Ticket knowledge" className={`rounded-xl border p-5 space-y-4 ${card}`}>
      {data.entry && (
        <div>
          <h2 className={`text-[14px] font-semibold ${ink}`}>Cause and fix</h2>
          <p className={`text-[12px] ${muted}`}>XamAI drafts the cause and fix a few minutes after a ticket closes. A billing admin approves it.</p>
          <div className="mt-2">
            <KnowledgeEntryEditor entry={data.entry} dark={dark} onChange={(entry) => setData((d) => (d ? { ...d, entry } : d))} />
          </div>
        </div>
      )}
      {data.seenBefore.length > 0 && (
        <div>
          <h2 className={`text-[14px] font-semibold ${ink}`}>Seen before</h2>
          <div className="mt-2">
            <SeenBeforePanel matches={data.seenBefore} dark={dark} />
          </div>
        </div>
      )}
    </section>
  );
};
export default TicketKnowledgePanel;
