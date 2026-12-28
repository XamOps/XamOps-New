import { describe, it, expect } from 'vitest';
import { normaliseKnowledgeList, normaliseKnowledgeResponse, SeenBeforeMatch } from '../knowledgeApi';
import { knowledgeDate, seenBeforeSentence, sourceHref, statusLabel } from '../knowledgeModel';
const match: SeenBeforeMatch = {
  entryId: 3, sourceType: 'INCIDENT', sourceId: 41, occurredAt: '2026-11-02T09:30:00Z', where: 'web-1',
  title: 'CPU usage above 90%', cause: 'A cron job saturated CPU', fix: 'Moved the job to off-peak hours',
  minutesToResolve: 42, why: 'Same alert (pre:cpu_high) on the same host (web-1)', matchedOn: ['alert:pre:cpu_high', 'host:i-0abc'],
};
describe('knowledgeModel', () => {
  it('builds the seen-before sentence', () => {
    expect(seenBeforeSentence(match)).toBe(
      `This also happened on ${knowledgeDate('2026-11-02T09:30:00Z')} on web-1; cause: A cron job saturated CPU; `
      + 'fixed by: Moved the job to off-peak hours; took 42m',
    );
  });
  it('names a ticket by number when it has no service', () => {
    const s = seenBeforeSentence({ ...match, sourceType: 'TICKET', where: null, minutesToResolve: 185 });
    expect(s).toContain(' on ticket #41; ');
    expect(s.endsWith('took 3h 5m')).toBe(true);
  });
  it('labels statuses and links to the source', () => {
    expect(statusLabel('DRAFT')).toBe('Draft, needs review');
    expect(statusLabel('APPROVED')).toBe('Approved');
    expect(statusLabel('nope')).toBe('Unknown');
    expect(sourceHref({ sourceType: 'INCIDENT', sourceId: 7, category: null })).toBe('/sre/incidents/7');
    expect(sourceHref({ sourceType: 'TICKET', sourceId: 9, category: 'Account and Billing' })).toBe('/billops-ticket-detail?id=9');
    expect(sourceHref({ sourceType: 'TICKET', sourceId: 9, category: 'Technical' })).toBe('/ticket-detail?id=9');
  });
  it('tolerates malformed responses', () => {
    const empty = { entry: null, seenBefore: [] };
    expect(normaliseKnowledgeResponse(undefined)).toEqual(empty);
    expect(normaliseKnowledgeResponse('x')).toEqual(empty);
    expect(normaliseKnowledgeResponse([])).toEqual(empty);
    expect(normaliseKnowledgeResponse({ incident: { id: 7 }, investigation: null })).toEqual(empty);
    expect(normaliseKnowledgeResponse({ entry: { id: 'x' }, seenBefore: 'no' })).toEqual(empty);
    expect(normaliseKnowledgeResponse({ entry: null, seenBefore: [match, { entryId: 'bad' }] })).toEqual({ entry: null, seenBefore: [match] });
    expect(normaliseKnowledgeList({ incident: {} }, 2)).toEqual({ items: [], page: 2, size: 25, total: 0 });
  });
});
