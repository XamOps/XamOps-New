import { describe, expect, it } from 'vitest';
import { formatTrace, serviceName } from '../agentTrace';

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

describe('serviceName', () => {
  it('keeps only the service', () => {
    expect(serviceName({ runtime: 'Foundry Agent Service (xamai-783e171a1a)', modelCalls: 2 })).toBe('Foundry Agent Service');
    expect(serviceName({ runtime: 'Azure OpenAI (xamai-chat), Foundry unavailable', modelCalls: 1 })).toBe('Azure OpenAI');
    expect(serviceName({ runtime: 'x', modelCalls: 0 })).toBeNull();
  });
});
