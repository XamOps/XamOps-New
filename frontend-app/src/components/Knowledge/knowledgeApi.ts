import { apiFetchJson } from '../../utils/apiClient';
/** Where a knowledge entry is in its life: drafted by XamAI, then approved or rejected by a person. */
export type KnowledgeStatus = 'PENDING' | 'DRAFT' | 'APPROVED' | 'REJECTED' | 'SKIPPED' | 'FAILED';
export type KnowledgeSourceType = 'INCIDENT' | 'TICKET';
/** One cause-and-fix entry for a resolved incident or a closed ticket, as returned by /api/xamai/knowledge. */
export interface KnowledgeEntry {
  id: number;
  sourceType: KnowledgeSourceType;
  sourceId: number;
  accountId?: number | null;
  category?: string | null;
  sourceTitle?: string | null;
  title?: string | null;
  cause?: string | null;
  fix?: string | null;
  status: KnowledgeStatus;
  error?: string | null;
  draftedBy?: string | null;
  draftedAt?: string | null;
  edited?: boolean;
  draftedCause?: string | null;
  draftedFix?: string | null;
  reviewedBy?: string | null;
  reviewedAt?: string | null;
  reviewNote?: string | null;
  startedAt?: string | null;
  resolvedAt?: string | null;
  minutesToResolve?: number | null;
  where?: string | null;
  canReview: boolean;
}
/** An approved entry from an earlier incident or ticket that matches this one, with why it matched. */
export interface SeenBeforeMatch {
  entryId: number;
  sourceType: KnowledgeSourceType;
  sourceId: number;
  category?: string | null;
  occurredAt?: string | null;
  where?: string | null;
  title?: string | null;
  cause?: string | null;
  fix?: string | null;
  minutesToResolve?: number | null;
  why: string;
  matchedOn?: string[];
}
export interface SourceKnowledge {
  entry: KnowledgeEntry | null;
  seenBefore: SeenBeforeMatch[];
}
export interface KnowledgeEntryList {
  items: KnowledgeEntry[];
  page: number;
  size: number;
  total: number;
}
/** The text a reviewer may change. Absent fields are left as they are. */
export interface KnowledgeEdit {
  title?: string;
  cause?: string;
  fix?: string;
}
/** Server limits on the editable text, shown as counters in the editor. */
export const KNOWLEDGE_LIMITS = { title: 200, cause: 2000, fix: 4000, note: 500 } as const;
const isObject = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);
const isEntry = (v: unknown): v is KnowledgeEntry =>
  isObject(v) && typeof v.id === 'number' && typeof v.status === 'string' && typeof v.sourceType === 'string';
const isMatch = (v: unknown): v is SeenBeforeMatch =>
  isObject(v) && typeof v.entryId === 'number' && typeof v.sourceType === 'string' && typeof v.why === 'string';
/** The incident or ticket view, or `{entry: null, seenBefore: []}` for anything malformed. */
export const normaliseKnowledgeResponse = (raw: unknown): SourceKnowledge => {
  if (!isObject(raw)) return { entry: null, seenBefore: [] };
  return {
    entry: isEntry(raw.entry) ? raw.entry : null,
    seenBefore: Array.isArray(raw.seenBefore) ? raw.seenBefore.filter(isMatch) : [],
  };
};
/** A page of entries, or an empty page for anything malformed. */
export const normaliseKnowledgeList = (raw: unknown, page = 0): KnowledgeEntryList => {
  if (!isObject(raw) || !Array.isArray(raw.items)) return { items: [], page, size: 25, total: 0 };
  return {
    items: raw.items.filter(isEntry),
    page: typeof raw.page === 'number' ? raw.page : page,
    size: typeof raw.size === 'number' ? raw.size : 25,
    total: typeof raw.total === 'number' ? raw.total : 0,
  };
};
const BASE = '/api/xamai/knowledge';
const json = (method: string, body: unknown) => ({
  method,
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify(body ?? {}),
});
export const fetchIncidentKnowledge = async (id: number | string): Promise<SourceKnowledge> =>
  normaliseKnowledgeResponse(await apiFetchJson<unknown>(`${BASE}/incidents/${encodeURIComponent(String(id))}`));
export const fetchTicketKnowledge = async (id: number | string): Promise<SourceKnowledge> =>
  normaliseKnowledgeResponse(await apiFetchJson<unknown>(`${BASE}/tickets/${encodeURIComponent(String(id))}`));
export const fetchKnowledgeEntries = async (
  { status, type, page = 0 }: { status?: string | null; type?: string | null; page?: number } = {},
): Promise<KnowledgeEntryList> => {
  const q = new URLSearchParams();
  if (status) q.set('status', status);
  if (type) q.set('type', type);
  q.set('page', String(page));
  return normaliseKnowledgeList(await apiFetchJson<unknown>(`${BASE}/entries?${q}`), page);
};
const entryUrl = (id: number, action = '') => `${BASE}/entries/${encodeURIComponent(String(id))}${action}`;
export const saveKnowledgeEntry = (id: number, edit: KnowledgeEdit) =>
  apiFetchJson<KnowledgeEntry>(entryUrl(id), json('PUT', edit));
export const approveKnowledgeEntry = (id: number, edit: KnowledgeEdit = {}) =>
  apiFetchJson<KnowledgeEntry>(entryUrl(id, '/approve'), json('POST', edit));
export const rejectKnowledgeEntry = (id: number, note?: string) =>
  apiFetchJson<KnowledgeEntry>(entryUrl(id, '/reject'), json('POST', note ? { note } : {}));
