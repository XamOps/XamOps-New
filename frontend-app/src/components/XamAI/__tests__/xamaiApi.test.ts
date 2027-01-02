import { describe, expect, it } from 'vitest';
import { parseSse } from '../xamaiApi';
import { insertMention, mentionQuery } from '../XamAiMentionPicker';

describe('xamaiApi', () => {
  it('splits server-sent events and keeps a partial event for later', () => {
    const { events, rest } = parseSse('event:step\ndata:{"a":1}\n\nevent:answer\ndata:{"answer":"x"}\n\nevent:st');
    expect(events).toEqual([{ event: 'step', data: '{"a":1}' }, { event: 'answer', data: '{"answer":"x"}' }]);
    expect(rest).toBe('event:st');
  });
});

describe('mention helpers', () => {
  it('finds the @ query being typed at the end only', () => {
    expect(mentionQuery('spend on @pro')).toBe('pro');
    expect(mentionQuery('@')).toBe('');
    expect(mentionQuery('mail me@example.com')).toBeNull();
    expect(mentionQuery('@prod and more')).toBeNull();
  });

  it('replaces the query with the picked item', () => {
    expect(insertMention('errors on @web', { kind: 'host', name: 'prod-web-1', ref: 'host i-0abc' }))
      .toBe('errors on @prod-web-1 (host i-0abc) ');
  });
});
