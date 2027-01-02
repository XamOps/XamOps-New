import { apiFetch, apiFetchJson } from '../../utils/apiClient';
import type { AgentTrace } from './agentTrace';
import type { ProposedAction } from './XamAiConfirmRow';

/**
 * Calls to the XamAI backend. Answers stream over server-sent events from /api/xamai/chat/stream, so each step shows
 * while it runs and Stop (an aborted fetch) ends the answer on the server at its next step. If the stream endpoint
 * is not there (an older backend) the same request falls back to the one-shot /api/xamai/chat.
 */

export interface AgentStep {
  tool: string;
  arguments: string;
  resultPreview: string | null;
  /** The safety screen kept this result from the model. */
  withheld?: boolean;
  /** What was read, in plain words, e.g. "Read the Cost tab for prod, 2026-12". */
  label?: string | null;
  /** The XamOps page that shows the same data. */
  link?: string | null;
}

export interface AgentSource {
  title: string;
  section: string;
  source: string;
}

export interface AgentAnswer {
  answer: string;
  steps: AgentStep[];
  stoppedEarly: boolean;
  blocked?: boolean;
  cancelled?: boolean;
  protection?: string | null;
  sources?: AgentSource[];
  trace?: AgentTrace | null;
  notices?: string[];
  proposedActions?: ProposedAction[];
  conversationId?: string;
  turnId?: number;
}

export interface LiveStep {
  tool: string;
  label: string | null;
  link: string | null;
  status: 'running' | 'done' | 'withheld';
}

export interface ChatBody {
  message: string;
  accountIds?: string[];
  history?: { role: string; content: string; context?: string | null }[];
  context?: string;
  conversationId?: string;
  timeZone?: string;
}

/** A refusal from the server, with how long to wait when it was a use limit. */
export class XamAiError extends Error {
  constructor(message: string, readonly status: number, readonly retryAfterSeconds?: number) {
    super(message);
  }
}

async function errorFrom(response: Response): Promise<XamAiError> {
  const text = await response.text().catch(() => '');
  let message = `XamAI could not answer (HTTP ${response.status}).`;
  let retry: number | undefined;
  try {
    const body = JSON.parse(text) as { error?: string; retryAfterSeconds?: number };
    if (body.error) message = body.error;
    if (typeof body.retryAfterSeconds === 'number') retry = body.retryAfterSeconds;
  } catch {
    // not JSON: keep the generic message rather than showing an HTML error page
  }
  return new XamAiError(message, response.status, retry);
}

/** Splits a server-sent event stream into named events. Exported for tests. */
export function parseSse(buffer: string): { events: { event: string; data: string }[]; rest: string } {
  const events: { event: string; data: string }[] = [];
  const normalised = buffer.replace(/\r\n/g, '\n');
  const parts = normalised.split('\n\n');
  const rest = parts.pop() ?? '';
  for (const part of parts) {
    let event = 'message';
    const data: string[] = [];
    for (const line of part.split('\n')) {
      if (line.startsWith('event:')) event = line.slice(6).trim();
      else if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, ''));
    }
    if (data.length) events.push({ event, data: data.join('\n') });
  }
  return { events, rest };
}

/**
 * Asks one question. {@code onStep} gets each step as it starts and ends. Rejects with an AbortError when
 * {@code signal} aborts, and with {@link XamAiError} when the server refuses.
 */
export async function askXamAi(
  body: ChatBody,
  opts: { signal: AbortSignal; onStep?: (step: LiveStep) => void },
): Promise<AgentAnswer> {
  const response = await apiFetch('/api/xamai/chat/stream', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Accept: 'text/event-stream, application/json' },
    body: JSON.stringify(body),
    signal: opts.signal,
    timeoutMs: 0,
  });
  if (response.status === 404 || response.status === 405) {
    // Older backend without streaming: same question, one response.
    return apiFetchJson<AgentAnswer>('/api/xamai/chat', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      signal: opts.signal,
      timeoutMs: 0,
    });
  }
  if (!response.ok) throw await errorFrom(response);
  const type = response.headers.get('content-type') ?? '';
  if (!type.includes('text/event-stream') || !response.body) {
    return (await response.json()) as AgentAnswer;
  }
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    const { events, rest } = parseSse(buffer);
    buffer = rest;
    for (const ev of events) {
      if (ev.event === 'step') opts.onStep?.(JSON.parse(ev.data) as LiveStep);
      else if (ev.event === 'answer') return JSON.parse(ev.data) as AgentAnswer;
      else if (ev.event === 'error') throw new XamAiError((JSON.parse(ev.data) as { error: string }).error, 500);
    }
  }
  throw new XamAiError('The answer stopped before it finished. Try again.', 0);
}

export interface ChatSummary {
  id: string;
  title: string;
  updatedAt: string;
}

export interface SavedTurn {
  id: number;
  question: string;
  context: string | null;
  answer: string | null;
  outcome: string;
  details: { steps?: AgentStep[]; sources?: AgentSource[]; notices?: string[]; protection?: string | null };
  feedback: 'up' | 'down' | null;
  createdAt: string;
}

export const listChats = () => apiFetchJson<ChatSummary[]>('/api/xamai/conversations');

export const openChat = (id: string) =>
  apiFetchJson<{ id: string; title: string; turns: SavedTurn[] }>(`/api/xamai/conversations/${encodeURIComponent(id)}`);

export async function deleteChat(id: string): Promise<void> {
  const r = await apiFetch(`/api/xamai/conversations/${encodeURIComponent(id)}`, { method: 'DELETE' });
  if (!r.ok && r.status !== 404) throw await errorFrom(r);
}

export async function sendFeedback(turnId: number, rating: 'up' | 'down' | 'none', note?: string): Promise<void> {
  const r = await apiFetch(`/api/xamai/turns/${turnId}/feedback`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ rating, note }),
  });
  if (!r.ok) throw await errorFrom(r);
}

/** The browser's IANA time zone, e.g. "Asia/Kolkata", or undefined. */
export function browserTimeZone(): string | undefined {
  try {
    return Intl.DateTimeFormat().resolvedOptions().timeZone || undefined;
  } catch {
    return undefined;
  }
}
