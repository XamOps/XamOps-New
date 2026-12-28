import React, { useCallback, useEffect, useRef, useState } from 'react';
import { fetchIncidentKnowledge, KnowledgeEntry, SourceKnowledge } from '../../components/Knowledge/knowledgeApi';
import { KnowledgeEntryEditor } from '../../components/Knowledge/KnowledgeEntryEditor';
import { SeenBeforePanel } from '../../components/Knowledge/SeenBeforePanel';
import { knowledgeClasses } from '../../components/Knowledge/knowledgeStyles';
const POLL_MS = 30_000;
const MAX_POLLS = 20;
export interface IncidentKnowledge {
  data: SourceKnowledge | null;
  entry: KnowledgeEntry | null;
  setEntry: (entry: KnowledgeEntry) => void;
}
/**
 * The incident's knowledge entry and its "seen before" matches. Loads once the incident's state is known and again
 * when it changes; while a resolved incident has no entry yet (or XamAI is drafting it) it checks every 30 s, 20 times.
 */
export const useIncidentKnowledge = (id: string, incidentState: string | null | undefined): IncidentKnowledge => {
  const [data, setData] = useState<SourceKnowledge | null>(null);
  const polls = useRef(0);
  const load = useCallback(async () => {
    try {
      setData(await fetchIncidentKnowledge(id));
    } catch {
      setData(null);
    }
  }, [id]);
  useEffect(() => {
    if (!id || !incidentState) return;
    polls.current = 0;
    void load();
  }, [id, incidentState, load]);
  const waiting = incidentState === 'RESOLVED' && data != null && (!data.entry || data.entry.status === 'PENDING');
  useEffect(() => {
    if (!waiting) return undefined;
    const t = setInterval(() => {
      if (polls.current >= MAX_POLLS) {
        clearInterval(t);
        return;
      }
      polls.current += 1;
      void load();
    }, POLL_MS);
    return () => clearInterval(t);
  }, [waiting, load]);
  const setEntry = useCallback((entry: KnowledgeEntry) => setData((d) => ({ seenBefore: d?.seenBefore ?? [], entry })), []);
  return { data, entry: data?.entry ?? null, setEntry };
};
/** "Seen before" for any incident and, once it is resolved, its "Cause and fix". Renders nothing without data. */
export const SreIncidentKnowledge: React.FC<{ knowledge: IncidentKnowledge; resolved: boolean; dark: boolean }> = ({ knowledge, resolved, dark }) => {
  const { data, entry, setEntry } = knowledge;
  const seenBefore = data?.seenBefore ?? [];
  const showEntry = resolved && entry != null;
  if (!data || (seenBefore.length === 0 && !showEntry)) return null;
  const { card, ink, muted } = knowledgeClasses(dark);
  return (
    <div className={`grid grid-cols-1 gap-4 items-start ${seenBefore.length > 0 && showEntry ? 'lg:grid-cols-2' : ''}`}>
      {seenBefore.length > 0 && (
        <section aria-label="Seen before" className={`min-w-0 rounded-xl border p-5 ${card}`}>
          <h2 className={`text-[14px] font-semibold ${ink}`}>Seen before</h2>
          <p className={`text-[12px] ${muted}`}>Approved causes and fixes from earlier incidents on your accounts that match this one.</p>
          <div className="mt-3">
            <SeenBeforePanel matches={seenBefore} dark={dark} />
          </div>
        </section>
      )}
      {showEntry && entry && (
        <section aria-label="Cause and fix" className={`min-w-0 rounded-xl border p-5 ${card}`}>
          <h2 className={`text-[14px] font-semibold ${ink}`}>Cause and fix</h2>
          <p className={`text-[12px] ${muted}`}>XamAI drafts the cause and fix a few minutes after an incident resolves.</p>
          <div className="mt-3">
            <KnowledgeEntryEditor entry={entry} dark={dark} onChange={setEntry} />
          </div>
        </section>
      )}
    </div>
  );
};
export default SreIncidentKnowledge;
