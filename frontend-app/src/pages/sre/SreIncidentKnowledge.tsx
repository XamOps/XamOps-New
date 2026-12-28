import React, { useCallback, useEffect, useRef, useState } from 'react';
import { fetchIncidentKnowledge, KnowledgeEntry, SourceKnowledge } from '../../components/Knowledge/knowledgeApi';
import { KnowledgeEntryEditor } from '../../components/Knowledge/KnowledgeEntryEditor';
import { SeenBeforePanel } from '../../components/Knowledge/SeenBeforePanel';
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
/**
 * "Seen before" for any incident and, once it is resolved, its "Cause and fix". Renders nothing without data.
 * Sits inside the incident page's .xp-root, so the theme comes from there.
 */
export const SreIncidentKnowledge: React.FC<{ knowledge: IncidentKnowledge; resolved: boolean }> = ({ knowledge, resolved }) => {
  const { data, entry, setEntry } = knowledge;
  const seenBefore = data?.seenBefore ?? [];
  const showEntry = resolved && entry != null;
  if (!data || (seenBefore.length === 0 && !showEntry)) return null;
  return (
    <div className={`grid grid-cols-1 gap-4 items-start${seenBefore.length > 0 && showEntry ? ' lg:grid-cols-2' : ''}`}>
      {seenBefore.length > 0 && (
        <section className="xp-card min-w-0" aria-label="Seen before">
          <h2>Seen before</h2>
          <p className="xp-muted xp-t-sm">Approved causes and fixes from earlier incidents on your accounts that match this one.</p>
          <div className="mt-2">
            <SeenBeforePanel matches={seenBefore} />
          </div>
        </section>
      )}
      {showEntry && entry && (
        <section className="xp-card min-w-0" aria-label="Cause and fix">
          <h2>Cause and fix</h2>
          <p className="xp-muted xp-t-sm">XamAI drafts the cause and fix a few minutes after an incident resolves.</p>
          <div className="mt-3">
            <KnowledgeEntryEditor entry={entry} onChange={setEntry} />
          </div>
        </section>
      )}
    </div>
  );
};
export default SreIncidentKnowledge;
