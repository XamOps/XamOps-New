import type { KnowledgeStatus } from './knowledgeApi';
/**
 * The status chip colour for a knowledge entry, in the shared XamPulse meanings: green approved, amber a draft that
 * needs review, red drafting failed, grey everything with no verdict to act on (drafting, not drafted, rejected).
 */
const TONES: Record<KnowledgeStatus, 'ok' | 'warn' | 'crit' | 'nodata'> = {
  APPROVED: 'ok',
  DRAFT: 'warn',
  FAILED: 'crit',
  PENDING: 'nodata',
  SKIPPED: 'nodata',
  REJECTED: 'nodata',
};
export const knowledgeTone = (status: string | null | undefined): 'ok' | 'warn' | 'crit' | 'nodata' =>
  TONES[(status || '') as KnowledgeStatus] ?? 'nodata';
