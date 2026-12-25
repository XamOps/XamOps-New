/** What answering cost and where the model ran (XamAiService.Trace on the backend). */
export interface AgentTrace {
  runtime?: string | null;
  modelCalls?: number;
  inputTokens?: number;
  outputTokens?: number;
  latencyMs?: number;
  responseIds?: string[];
}

/** One line, e.g. "Foundry Agent Service (xamai-1a2b3c4d5e) · 3 model calls · 4,210 tokens · 6.2 s". Null if nothing ran. */
export function formatTrace(trace?: AgentTrace | null): string | null {
  if (!trace || !trace.modelCalls) return null;
  const parts: string[] = [];
  if (trace.runtime) parts.push(trace.runtime);
  parts.push(`${trace.modelCalls} model ${trace.modelCalls === 1 ? 'call' : 'calls'}`);
  const tokens = (trace.inputTokens ?? 0) + (trace.outputTokens ?? 0);
  if (tokens > 0) parts.push(`${tokens.toLocaleString('en-US')} tokens`);
  if (typeof trace.latencyMs === 'number') parts.push(`${(trace.latencyMs / 1000).toFixed(1)} s`);
  return parts.join(' · ');
}

/**
 * Only the service the model ran on, e.g. "Foundry Agent Service" or "Azure OpenAI": the agent id, call count,
 * tokens and timings are left out of the UI. Null when no model ran.
 */
export function serviceName(trace?: AgentTrace | null): string | null {
  if (!trace || !trace.modelCalls || !trace.runtime) return null;
  return trace.runtime.split(',')[0].replace(/\s*\(.*\)\s*$/, '').trim() || null;
}
