import React, { useState, useRef, useEffect, KeyboardEvent } from 'react';
import { apiFetchJson } from '../../utils/apiClient';
import { useAccounts } from '../../contexts/AccountContext';
import './AgentChatWidget.css';
import { AgentTrace, formatTrace } from './agentTrace';

interface AgentStep {
  tool: string;
  arguments: string;
  resultPreview: string;
  /** The safety screen kept this result from the model. */
  withheld?: boolean;
}

interface AgentSource {
  title: string;
  section: string;
  source: string;
}

interface AgentAnswer {
  answer: string;
  steps: AgentStep[];
  stoppedEarly: boolean;
  /** The user's message itself was refused by the safety screen. */
  blocked?: boolean;
  /** Name of the safety screen that checked the request, e.g. "Azure AI Prompt Shields". */
  protection?: string | null;
  /** Playbook passages the answer drew on. */
  sources?: AgentSource[];
  /** Where the model ran and what the answer cost. */
  trace?: AgentTrace | null;
}

interface Message {
  id: number;
  role: 'user' | 'assistant' | 'error' | 'blocked';
  text: string;
  steps?: AgentStep[];
  protection?: string | null;
  sources?: AgentSource[];
  trace?: AgentTrace | null;
}

const MAX_CHARS = 2000;

/** Log searches the answer ran, read from the steps, so the exact query is always on screen. */
const LOG_TOOLS = new Set(['search_logs', 'get_log_patterns']);
function logQueries(steps?: AgentStep[]): { query: string; minutes?: number }[] {
  const out: { query: string; minutes?: number }[] = [];
  for (const s of steps ?? []) {
    if (!LOG_TOOLS.has(s.tool)) continue;
    try {
      const a = JSON.parse(s.arguments || '{}') as { query?: string; minutes?: number };
      out.push({ query: a.query?.trim() || '(all lines)', minutes: typeof a.minutes === 'number' ? a.minutes : undefined });
    } catch {
      // arguments that are not JSON are shown in the steps list only
    }
  }
  return out;
}
/** Earlier turns sent with each question so follow-ups ("what should we do about it?") have context. */
const HISTORY_TURNS = 8;
// The backend allows up to six model turns, each with a 120s read timeout; keep the client above that.
const AGENT_TIMEOUT_MS = 150_000;

const AgentChatWidget: React.FC = () => {
  const { selectedAccountIds } = useAccounts();
  // The account picked in the sidebar dropdown; the server only honours it if the caller owns it.
  const selectedAccountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : undefined;
  const [open, setOpen] = useState(false);
  const [input, setInput] = useState('');
  const [messages, setMessages] = useState<Message[]>([]);
  const [busy, setBusy] = useState(false);
  const nextId = useRef(1);
  const listRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    listRef.current?.scrollTo?.({ top: listRef.current.scrollHeight });
  }, [messages, busy]);

  const append = (msg: Omit<Message, 'id'>) => {
    const id = nextId.current++;
    setMessages((prev) => [...prev, { ...msg, id }]);
  };

  const send = async () => {
    const text = input.trim();
    if (!text || busy) return;
    // Only real questions and answers; errors and blocked messages are not conversation.
    const history = messages
      .filter((m) => m.role === 'user' || m.role === 'assistant')
      .slice(-HISTORY_TURNS)
      .map((m) => ({ role: m.role, content: m.text }));
    setInput('');
    append({ role: 'user', text });
    setBusy(true);
    try {
      const data = await apiFetchJson<AgentAnswer>('/api/xamai/chat', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ message: text, accountId: selectedAccountId, history }),
        timeoutMs: AGENT_TIMEOUT_MS,
      });
      append({
        role: data.blocked ? 'blocked' : 'assistant',
        text: data.answer || 'No answer returned.',
        steps: data.steps,
        protection: data.protection,
        sources: data.sources,
        trace: data.trace,
      });
    } catch (err) {
      const reason = err instanceof Error ? err.message : 'Request failed';
      append({ role: 'error', text: `The assistant could not answer: ${reason}` });
    } finally {
      setBusy(false);
    }
  };

  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      void send();
    }
  };

  return (
    <div className="agent-chat">
      {open && (
        <section className="agent-chat__panel" aria-label="XamOps assistant">
          <header className="agent-chat__header">
            <span className="agent-chat__title">Assistant</span>
            <button
              type="button"
              className="agent-chat__close"
              onClick={() => setOpen(false)}
              aria-label="Close assistant"
            >
              Close
            </button>
          </header>

          <div className="agent-chat__list" ref={listRef}>
            {messages.length === 0 && (
              <p className="agent-chat__empty">
                Ask about cloud spend, cost anomalies or wasted resources. XamAI reads your data and cannot
                change resources.
              </p>
            )}
            {messages.map((m) => (
              <div key={m.id} className={`agent-chat__msg agent-chat__msg--${m.role}`}>
                <div className="agent-chat__text">{m.text}</div>
                {m.role === 'blocked' && <div className="agent-chat__flag">Blocked</div>}
                {m.steps && m.steps.some((s) => s.withheld) && (
                  <div className="agent-chat__flag">
                    {m.steps.filter((s) => s.withheld).length === 1
                      ? '1 result withheld for safety'
                      : `${m.steps.filter((s) => s.withheld).length} results withheld for safety`}
                  </div>
                )}
                {m.steps && m.steps.length > 0 && (
                  <details className="agent-chat__steps">
                    <summary>
                      Checked {m.steps.length} {m.steps.length === 1 ? 'source' : 'sources'}
                    </summary>
                    <ol>
                      {m.steps.map((s, i) => (
                        <li key={i}>
                          <code>{s.tool}</code>
                          {s.arguments && s.arguments !== '{}' && <span> {s.arguments}</span>}
                          {s.withheld && <span className="agent-chat__withheld"> withheld</span>}
                        </li>
                      ))}
                    </ol>
                  </details>
                )}
                {logQueries(m.steps).map((q, i) => (
                  <div key={`q${i}`} className="agent-chat__logquery">
                    Log query <code>{q.query}</code>
                    {q.minutes ? <span> · last {q.minutes >= 60 && q.minutes % 60 === 0 ? `${q.minutes / 60} h` : `${q.minutes} min`}</span> : null}
                  </div>
                ))}
                {m.sources && m.sources.length > 0 && (
                  <div className="agent-chat__sources">
                    <div className="agent-chat__sources-label">Sources</div>
                    <ul>
                      {m.sources.map((src) => (
                        <li key={src.source || `${src.title}#${src.section}`} title={src.source}>
                          {src.title} <span className="agent-chat__sources-section">&rsaquo; {src.section}</span>
                        </li>
                      ))}
                    </ul>
                  </div>
                )}
                {(m.role === 'assistant' || m.role === 'blocked') && m.protection && (
                  <div className="agent-chat__protection">Screened by {m.protection}</div>
                )}
                {m.role === 'assistant' && formatTrace(m.trace) && (
                  <div className="agent-chat__trace" data-testid="agent-trace">
                    {formatTrace(m.trace)}
                  </div>
                )}
              </div>
            ))}
            {busy && <div className="agent-chat__msg agent-chat__msg--pending">Working…</div>}
          </div>

          <div className="agent-chat__composer">
            <textarea
              value={input}
              onChange={(e) => setInput(e.target.value.slice(0, MAX_CHARS))}
              onKeyDown={onKeyDown}
              placeholder="Ask a question"
              rows={2}
              disabled={busy}
              aria-label="Message"
            />
            <button type="button" onClick={() => void send()} disabled={busy || !input.trim()}>
              Send
            </button>
          </div>
        </section>
      )}

      <button
        type="button"
        className="agent-chat__launcher"
        onClick={() => setOpen((o) => !o)}
        aria-expanded={open}
        aria-label={open ? 'Hide assistant' : 'Open assistant'}
      >
        <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8"
          strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
          <path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z" />
        </svg>
        <span>Assistant</span>
      </button>
    </div>
  );
};

export default AgentChatWidget;
