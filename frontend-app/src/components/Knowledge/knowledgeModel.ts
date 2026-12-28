import { formatDuration } from '../../pages/sre/sreModel';
import type { KnowledgeEntry, KnowledgeStatus, SeenBeforeMatch } from './knowledgeApi';
/** A date in the viewer's locale, or the raw text when it does not parse. */
export const knowledgeDate = (iso?: string | null): string => {
  if (!iso) return 'an earlier date';
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
};
const whereOf = (m: Pick<SeenBeforeMatch, 'where' | 'sourceType' | 'sourceId'>): string => {
  if (m.where && m.where.trim()) return m.where.trim();
  return m.sourceType === 'TICKET' ? `ticket #${m.sourceId}` : `incident #${m.sourceId}`;
};
/** "This also happened on <date> on <where>; cause: <cause>; fixed by: <fix>; took <duration>". */
export const seenBeforeSentence = (m: SeenBeforeMatch): string => {
  const parts = [`This also happened on ${knowledgeDate(m.occurredAt)} on ${whereOf(m)}`];
  if (m.cause) parts.push(`cause: ${m.cause}`);
  if (m.fix) parts.push(`fixed by: ${m.fix}`);
  if (typeof m.minutesToResolve === 'number') parts.push(`took ${formatDuration(m.minutesToResolve * 60_000)}`);
  return parts.join('; ');
};
const LABELS: Record<KnowledgeStatus, string> = {
  PENDING: 'Drafting',
  DRAFT: 'Draft, needs review',
  APPROVED: 'Approved',
  REJECTED: 'Rejected',
  SKIPPED: 'Not drafted',
  FAILED: 'Drafting failed',
};
export const statusLabel = (status: string | null | undefined): string => LABELS[(status || '') as KnowledgeStatus] ?? 'Unknown';
/** Where the entry's incident or ticket is shown. Billing tickets open on the BillOps view. */
export const sourceHref = (e: Pick<KnowledgeEntry, 'sourceType' | 'sourceId' | 'category'>): string => {
  if (e.sourceType === 'INCIDENT') return `/sre/incidents/${e.sourceId}`;
  if (e.category === 'Account and Billing') return `/billops-ticket-detail?id=${e.sourceId}`;
  return `/ticket-detail?id=${e.sourceId}`;
};
