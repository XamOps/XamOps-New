import React, { KeyboardEvent, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { ArrowRight, ArrowUp, Maximize2, Minimize2, Plus, X } from 'lucide-react';
import { formatTrace } from './agentTrace';
import { XamAiAnswer } from './XamAiAnswer';
import { XamAiConfirmRow } from './XamAiConfirmRow';
import { AgentStep, DRAWER_MAX, DRAWER_MIN, MAX_CHARS, useXamAi, XamAiMessage } from './XamAiContext';
import { useOptionalTheme } from '../../contexts/ThemeContext';
import './XamAiDrawer.css';

/** Below this width the drawer is a full-height overlay sheet instead of a docked panel. */
export const SHEET_BREAKPOINT = 1024;

export function useIsNarrow(breakpoint = SHEET_BREAKPOINT): boolean {
  const query = `(max-width: ${breakpoint - 1}px)`;
  const get = () => typeof window !== 'undefined' && typeof window.matchMedia === 'function' && window.matchMedia(query).matches;
  const [narrow, setNarrow] = useState(get);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const mq = window.matchMedia(query);
    const on = () => setNarrow(mq.matches);
    on();
    mq.addEventListener?.('change', on);
    return () => mq.removeEventListener?.('change', on);
  }, [query]);
  return narrow;
}

/** Log searches an answer ran, read from its steps, so the exact query is always on screen. */
const LOG_TOOLS = new Set(['search_logs', 'get_log_patterns']);
export function logQueries(steps?: AgentStep[]): { query: string; minutes?: number }[] {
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

const minutesLabel = (m: number) => (m >= 60 && m % 60 === 0 ? `${m / 60} h` : `${m} min`);

const Meta: React.FC<{ m: XamAiMessage }> = ({ m }) => {
  const withheld = (m.steps ?? []).filter((s) => s.withheld).length;
  const trace = m.role === 'assistant' ? formatTrace(m.trace) : null;
  return (
    <div className="xai-meta">
      {m.role === 'blocked' && <div className="xai-status xai-status--bad">Blocked</div>}
      {withheld > 0 && (
        <div className="xai-status xai-status--warn">
          {withheld === 1 ? '1 result withheld for safety' : `${withheld} results withheld for safety`}
        </div>
      )}
      {logQueries(m.steps).map((q, i) => (
        <div key={`q${i}`} className="xai-meta__line">
          Log query <code className="xai-code">{q.query}</code>
          {q.minutes ? <span> · last {minutesLabel(q.minutes)}</span> : null}
        </div>
      ))}
      {m.sources && m.sources.length > 0 && (
        <div className="xai-sources">
          <div className="xai-label">Sources</div>
          <ul>
            {m.sources.map((src) => (
              <li key={src.source || `${src.title}#${src.section}`} title={src.source}>
                {src.title} <span className="xai-muted">&rsaquo; {src.section}</span>
              </li>
            ))}
          </ul>
        </div>
      )}
      {m.steps && m.steps.length > 0 && (
        <details className="xai-steps">
          <summary>Checked {m.steps.length} {m.steps.length === 1 ? 'source' : 'sources'}</summary>
          <ol>
            {m.steps.map((s, i) => (
              <li key={i}>
                <code className="xai-code">{s.tool}</code>
                {s.arguments && s.arguments !== '{}' && <span className="xai-mono"> {s.arguments}</span>}
                {s.withheld && <span className="xai-status--warn"> withheld</span>}
              </li>
            ))}
          </ol>
        </details>
      )}
      {(m.protection || trace) && (
        <div className="xai-meta__line xai-muted" data-testid="agent-trace-line">
          {m.protection && <span>Screened by {m.protection}</span>}
          {m.protection && trace && <span> · </span>}
          {trace && <span data-testid="agent-trace">{trace}</span>}
        </div>
      )}
    </div>
  );
};

const XamAiDrawer: React.FC = () => {
  const {
    open, expanded, width, messages, busy, page, context,
    setOpen, setExpanded, setWidth, newChat, removeContext, send, confirmAction,
  } = useXamAi();
  const navigate = useNavigate();
  const narrow = useIsNarrow();
  const dark = useOptionalTheme()?.theme === 'dark';
  const [input, setInput] = useState('');
  const listRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);
  const drag = useRef<{ x: number; w: number } | null>(null);

  useEffect(() => {
    listRef.current?.scrollTo?.({ top: listRef.current.scrollHeight });
  }, [messages, busy]);

  useEffect(() => {
    if (open) inputRef.current?.focus();
  }, [open]);

  // Grow the input with its text, up to the CSS max-height.
  useLayoutEffect(() => {
    const el = inputRef.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${el.scrollHeight}px`;
  }, [input, open]);

  if (!open) return null;

  const submit = (text: string) => {
    if (!text.trim() || busy) return;
    setInput('');
    void send(text);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault();
      submit(input);
    }
  };

  const onNavigate = (path: string) => {
    if (narrow) setOpen(false); // the sheet covers the page; get out of the way
    else if (expanded) setExpanded(false);
    navigate(path);
  };

  const startResize = (e: React.PointerEvent) => {
    e.preventDefault();
    drag.current = { x: e.clientX, w: width };
    const move = (ev: PointerEvent) => {
      if (drag.current) setWidth(drag.current.w + (drag.current.x - ev.clientX));
    };
    const up = () => {
      drag.current = null;
      document.body.classList.remove('xai-resizing');
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', up);
    };
    document.body.classList.add('xai-resizing');
    window.addEventListener('pointermove', move);
    window.addEventListener('pointerup', up);
  };

  const onResizeKey = (e: KeyboardEvent<HTMLDivElement>) => {
    if (e.key === 'ArrowLeft') { e.preventDefault(); setWidth(width + 16); }
    if (e.key === 'ArrowRight') { e.preventDefault(); setWidth(width - 16); }
  };

  const mode = narrow ? 'sheet' : expanded ? 'expanded' : 'docked';
  const empty = messages.length === 0;

  return (
    <aside
      data-xamai-drawer
      // Opts out of the legacy `.dark` overrides in style.css; the drawer brings its own light/dark tokens.
      data-k8s-kit
      className={`xai-drawer xai-drawer--${mode}${dark ? ' xai-drawer--dark' : ''}`}
      style={mode === 'docked' ? { width } : undefined}
      aria-label="XamAI assistant"
      role={narrow ? 'dialog' : 'complementary'}
      aria-modal={narrow ? true : undefined}
    >
      {mode === 'docked' && (
        <div
          className="xai-resize"
          role="separator"
          aria-orientation="vertical"
          aria-label="Resize XamAI"
          aria-valuemin={DRAWER_MIN}
          aria-valuemax={DRAWER_MAX}
          aria-valuenow={width}
          tabIndex={0}
          onPointerDown={startResize}
          onKeyDown={onResizeKey}
        />
      )}

      <div className="xai-head">
        <div className="xai-head__actions">
          <button type="button" className="xai-icon" onClick={newChat} aria-label="New chat" title="New chat">
            <Plus size={16} strokeWidth={1.75} />
          </button>
          {!narrow && (
            <button
              type="button"
              className="xai-icon"
              onClick={() => setExpanded(!expanded)}
              aria-label={expanded ? 'Collapse' : 'Expand'}
              title={expanded ? 'Collapse' : 'Expand'}
            >
              {expanded ? <Minimize2 size={15} strokeWidth={1.75} /> : <Maximize2 size={15} strokeWidth={1.75} />}
            </button>
          )}
          <button type="button" className="xai-icon" onClick={() => setOpen(false)} aria-label="Close XamAI" title="Close (Esc)">
            <X size={16} strokeWidth={1.75} />
          </button>
        </div>
      </div>

      <div className="xai-body" ref={listRef}>
        <div className="xai-column">
          {empty ? (
            <div className="xai-empty">
              <h2 className="xai-empty__title">Hi, how can I help?</h2>
              <p className="xai-empty__lead">
                Ask about your cloud accounts, costs, servers, alerts or Spot groups. I&apos;ll look at your setup and
                show what affects performance and spend.
              </p>
              <ul className="xai-suggestions" aria-label="Suggested questions">
                {page.suggestions.map((s) => (
                  <li key={s.title}>
                    <button type="button" className="xai-suggestion" onClick={() => submit(s.title)} disabled={busy}>
                      <span className="xai-suggestion__text">
                        <span className="xai-suggestion__title">{s.title}</span>
                        <span className="xai-suggestion__desc">{s.description}</span>
                      </span>
                      <ArrowRight size={15} strokeWidth={1.75} className="xai-suggestion__arrow" aria-hidden />
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          ) : (
            <div className="xai-thread" aria-live="polite">
              {messages.map((m) => (
                <div key={m.id} className={`xai-msg xai-msg--${m.role}`}>
                  {m.role === 'user' ? (
                    <div className="xai-user">
                      <div className="xai-user__text">{m.text}</div>
                      {m.context && <div className="xai-user__context">{m.context}</div>}
                    </div>
                  ) : m.role === 'error' ? (
                    <div className="xai-status xai-status--bad">{m.text}</div>
                  ) : (
                    <>
                      <XamAiAnswer text={m.text} onNavigate={onNavigate} />
                      {(m.proposedActions ?? []).map((a) => (
                        <XamAiConfirmRow key={a.id} action={a} onConfirm={confirmAction} />
                      ))}
                      <Meta m={m} />
                    </>
                  )}
                </div>
              ))}
              {busy && (
                <div className="xai-working" role="status">
                  <span className="xai-working__bar" aria-hidden />
                  Checking your data
                </div>
              )}
            </div>
          )}
        </div>
      </div>

      <div className="xai-foot">
        <div className="xai-column">
          {context && (
            <div className="xai-chip" data-testid="xamai-context">
              <span className="xai-chip__label">Context:</span>
              <span className="xai-chip__value">{context}</span>
              <button type="button" className="xai-chip__remove" onClick={removeContext} aria-label="Remove context">
                <X size={12} strokeWidth={2} />
              </button>
            </div>
          )}
          <div className="xai-input">
            <textarea
              ref={inputRef}
              value={input}
              onChange={(e) => setInput(e.target.value.slice(0, MAX_CHARS))}
              onKeyDown={onKeyDown}
              placeholder="Ask your question"
              rows={1}
              aria-label="Message"
            />
            <button
              type="button"
              className="xai-send"
              onClick={() => submit(input)}
              disabled={!input.trim() || busy}
              aria-label="Send"
            >
              <ArrowUp size={16} strokeWidth={2} />
            </button>
          </div>
          <p className="xai-disclaimer">XamAI can make mistakes. Check important information.</p>
        </div>
      </div>
    </aside>
  );
};

export default XamAiDrawer;
