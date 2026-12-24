import { describe, expect, it } from 'vitest';
import { formatTrace } from '../agentTrace';

describe('formatTrace', () => {
  it('is null when no model ran', () => {
    expect(formatTrace(null)).toBeNull();
    expect(formatTrace({ modelCalls: 0 })).toBeNull();
  });

  it('names one call in the singular and skips zero tokens', () => {
    expect(formatTrace({ runtime: 'Azure OpenAI (xamai-chat)', modelCalls: 1, inputTokens: 0, outputTokens: 0, latencyMs: 950 }))
      .toBe('Azure OpenAI (xamai-chat) · 1 model call · 0.9 s');
  });
});
