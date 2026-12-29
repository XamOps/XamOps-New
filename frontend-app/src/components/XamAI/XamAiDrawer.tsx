import React, { KeyboardEvent, useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import {
  ArrowRight, ArrowUp, Check, ChevronRight, Copy, ExternalLink, History, Maximize2, Minimize2, Plus, RotateCcw,
  Square, ThumbsDown, ThumbsUp, Trash2, X,
} from 'lucide-react';
import { serviceName } from './agentTrace';
import XamAiSupportView from './XamAiSupportView';
import XamAiMark, { useXamAiMarkState } from './XamAiMark';
import { answerAsText, copyText, XamAiAnswer } from './XamAiAnswer';
import { XamAiConfirmRow } from './XamAiConfirmRow';
import { XamAiMentionPicker, insertMention, Mention, mentionQuery } from './XamAiMentionPicker';
import { AgentStep, DRAWER_MAX, DRAWER_MIN, MAX_CHARS, useXamAi, XamAiMessage } from './XamAiContext';
import { isAppPath } from './XamAiAnswer';
import { useOptionalTheme } from '../../contexts/ThemeContext';
import './XamAiDrawer.css';

/** Below this width the drawer is a full-height overlay sheet instead of a docked panel. */
export const SHEET_BREAKPOINT = 1024;

/** The full-page XamAI view. The docked drawer hides there, so there is one conversation on screen. */
export const XAMAI_PAGE_PATH = '/xamai';

/**
 * Whether answers name the Azure services they ran on ("Screened by Azure AI Content Safety · Azure OpenAI"). On for
 * the Microsoft Hack to Build demo; set VITE_XAMAI_SHOW_VENDOR=false to show "Checked for unsafe content" instead.
 */
const SHOW_VENDOR = (import.meta as { env?: Record<string, string | undefined> }).env?.VITE_XAMAI_SHOW_VENDOR !== 'false';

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

/** The user's question just before message {@code id}, to hand to support. */
function lastQuestion(messages: XamAiMessage[], id: number): string {
  const before = messages.filter((x) => x.id < id && x.role === 'user');
  return before.length ? before[before.length - 1].text : '';
}

const minutesLabel = (m: number) => (m >= 60 && m % 60 === 0 ? `${m / 60} h` : `${m} min`);

/** A plain label for a step that came without one (older answers): "get_cost_breakdown" reads "Used get cost breakdown". */
const stepLabel = (s: AgentStep) => s.label || `Used ${s.tool.replace(/_/g, ' ')}`;

const NOTICE_TEXT: Record<string, string> = {
  history_dropped: 'I could not use the earlier messages in this chat, so I answered this question on its own.',
};

/** "How I got this": what each step read, with a link to the tab that shows the same data. */
const HowIGotThis: React.FC<{ steps: AgentStep[]; onNavigate: (path: string) => void }> = ({ steps, onNavigate }) => {
  if (!steps.length) return null;
  return (
    <details className="xai-how">
      <summary>
        <ChevronRight size={13} strokeWidth={2} className="xai-how__chev" aria-hidden />
        How I got this <span className="xai-muted">· {steps.length} {steps.length === 1 ? 'step' : 'steps'}</span>
      </summary>
      <ol className="xai-how__list">
        {steps.map((s, i) => (
          <li key={i} className={s.withheld ? 'xai-how__step xai-how__step--withheld' : 'xai-how__step'}>
            <span>{stepLabel(s)}</span>
            {s.withheld && <span className="xai-muted"> · withheld for safety</span>}
            {s.link && isAppPath(s.link) && (
              <a
                href={s.link}
                className="xai-link xai-how__open"
                onClick={(e) => {
                  if (e.metaKey || e.ctrlKey || e.shiftKey || e.button !== 0) return;
                  e.preventDefault();
                  onNavigate(s.link as string);
                }}
              >
                Open
              </a>
            )}
          </li>
        ))}
      </ol>
    </details>
  );
};

const Meta: React.FC<{ m: XamAiMessage; onNavigate: (path: string) => void }> = ({ m, onNavigate }) => {
  const withheld = (m.steps ?? []).filter((s) => s.withheld).length;
  const runtime = SHOW_VENDOR && m.role === 'assistant' ? serviceName(m.trace) : null;
  return (
    <div className="xai-meta">
      {m.role === 'blocked' && <div className="xai-status xai-status--bad">Blocked</div>}
      {(m.notices ?? []).map((n) => NOTICE_TEXT[n] && (
        <div key={n} className="xai-status xai-status--warn">{NOTICE_TEXT[n]}</div>
      ))}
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
      <HowIGotThis steps={m.steps ?? []} onNavigate={onNavigate} />
      {m.sources && m.sources.length > 0 && (
        <div className="xai-sources">
          <div className="xai-label">Sources</div>
          <ul>
            {m.sources.map((src) => {
              const href = src.source && isAppPath(src.source) ? src.source : null;
              const text = <>{src.title} <span className="xai-muted">&rsaquo; {src.section}</span></>;
              return (
                <li key={src.source || `${src.title}#${src.section}`} title={src.source}>
                  {href ? (
                    <a href={href} className="xai-link" onClick={(e) => { e.preventDefault(); onNavigate(href); }}>{text}</a>
                  ) : text}
                </li>
              );
            })}
          </ul>
        </div>
      )}
      {(m.protection || runtime) && (
        <div className="xai-meta__line xai-muted" data-testid="agent-trace-line">
          {m.protection && <span>{SHOW_VENDOR ? `Screened by ${m.protection}` : 'Checked for unsafe content'}</span>}
          {m.protection && runtime && <span> · </span>}
          {runtime && <span data-testid="agent-trace">{runtime}</span>}
        </div>
      )}
    </div>
  );
};

/** Copy and thumbs under an answer. */
const AnswerActions: React.FC<{ m: XamAiMessage; onRate: (r: 'up' | 'down') => void }> = ({ m, onRate }) => {
  const [copied, setCopied] = useState(false);
  return (
    <div className="xai-actions">
      <button
        type="button"
        className="xai-icon xai-icon--sm"
        aria-label={copied ? 'Copied' : 'Copy answer'}
        title={copied ? 'Copied' : 'Copy answer'}
        onClick={async () => {
          if (await copyText(answerAsText(m.text))) {
            setCopied(true);
            window.setTimeout(() => setCopied(false), 1500);
          }
        }}
      >
        {copied ? <Check size={14} strokeWidth={2} /> : <Copy size={14} strokeWidth={1.75} />}
      </button>
      {m.turnId != null && (
        <>
          <button type="button" className="xai-icon xai-icon--sm" aria-pressed={m.feedback === 'up'}
            aria-label="Good answer" title="Good answer" onClick={() => onRate('up')}>
            <ThumbsUp size={14} strokeWidth={1.75} />
          </button>
          <button type="button" className="xai-icon xai-icon--sm" aria-pressed={m.feedback === 'down'}
            aria-label="Bad answer" title="Bad answer" onClick={() => onRate('down')}>
            <ThumbsDown size={14} strokeWidth={1.75} />
          </button>
          {m.feedback && <span className="xai-muted xai-actions__thanks">Thanks, noted.</span>}
        </>
      )}
    </div>
  );
};

/** Saved chats, newest first. */
const RecentChats: React.FC<{ onOpen: (id: string) => void; onClose?: () => void }> = ({ onOpen, onClose }) => {
  const { recent, loadRecent, deleteSaved, conversationId } = useXamAi();
  const [confirming, setConfirming] = useState<string | null>(null);
  useEffect(() => {
    void loadRecent();
  }, [loadRecent]);
  return (
    <div className="xai-recent" aria-label="Recent chats">
      <div className="xai-recent__head">
        <span className="xai-label">Recent chats</span>
        {onClose && (
          <button type="button" className="xai-icon xai-icon--sm" aria-label="Close recent chats" onClick={onClose}>
            <X size={14} strokeWidth={1.75} />
          </button>
        )}
      </div>
      {recent == null ? (
        <div className="xai-muted xai-recent__empty">Loading</div>
      ) : recent.length === 0 ? (
        <div className="xai-muted xai-recent__empty">Your chats show here after your first question.</div>
      ) : (
        <ul>
          {recent.map((c) => (
            <li key={c.id} className={c.id === conversationId ? 'xai-recent__item xai-recent__item--on' : 'xai-recent__item'}>
              {confirming === c.id ? (
                <div className="xai-recent__confirm">
                  <span>Delete this chat?</span>
                  <button type="button" className="xai-btn" onClick={() => setConfirming(null)}>Cancel</button>
                  <button type="button" className="xai-btn xai-btn--danger" onClick={() => { setConfirming(null); void deleteSaved(c.id); }}>Delete</button>
                </div>
              ) : (
                <>
                  <button type="button" className="xai-recent__open" onClick={() => onOpen(c.id)} title={c.title}>
                    <span className="xai-recent__title">{c.title}</span>
                    <span className="xai-recent__when">{new Date(c.updatedAt).toLocaleDateString(undefined, { day: 'numeric', month: 'short' })}</span>
                  </button>
                  <button type="button" className="xai-icon xai-icon--sm" aria-label={`Delete chat: ${c.title}`} onClick={() => setConfirming(c.id)}>
                    <Trash2 size={13} strokeWidth={1.75} />
                  </button>
                </>
              )}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
};

const XamAiDrawer: React.FC<{ variant?: 'drawer' | 'page' }> = ({ variant = 'drawer' }) => {
  const {
    open, view, setView, support, askSupport, expanded, width, messages, busy, liveSteps, page, context, accounts,
    setOpen, setExpanded, setWidth, newChat, removeContext, send, stop, retry, rate, confirmAction, openSaved,
  } = useXamAi();
  const navigate = useNavigate();
  const location = useLocation();
  const narrow = useIsNarrow();
  const lastMessage = messages[messages.length - 1];
  const [typing, setTyping] = useState(false);
  const markState = useXamAiMarkState(busy, { failed: lastMessage?.role === 'error', typing });
  const dark = useOptionalTheme()?.theme === 'dark';
  const [input, setInputState] = useState('');
  const setInput: React.Dispatch<React.SetStateAction<string>> = useCallback((v) => {
    setInputState((prev) => {
      const next = typeof v === 'function' ? (v as (p: string) => string)(prev) : v;
      setTyping(next.trim().length > 0);
      return next;
    });
  }, []);
  const [showRecent, setShowRecent] = useState(false);
  const [mentionActive, setMentionActive] = useState(0);
  const [mentionCount, setMentionCount] = useState(0);
  const [mentionClosed, setMentionClosed] = useState<string | null>(null);
  const pickMention = useRef<(() => void) | null>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);
  const drag = useRef<{ x: number; w: number } | null>(null);
  const isPage = variant === 'page';
  const shown = isPage || (open && location.pathname !== XAMAI_PAGE_PATH);

  useEffect(() => {
    listRef.current?.scrollTo?.({ top: listRef.current.scrollHeight });
  }, [messages, busy, liveSteps]);

  useEffect(() => {
    if (shown) inputRef.current?.focus();
  }, [shown]);

  // Grow the input with its text, up to the CSS max-height.
  useLayoutEffect(() => {
    const el = inputRef.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${el.scrollHeight}px`;
  }, [input, shown]);

  const query = mentionQuery(input);
  const mentionOpen = query !== null && mentionClosed !== input;
  useEffect(() => setMentionActive(0), [query]);
  const onPick = useCallback((m: Mention) => {
    setInput((t) => insertMention(t, m).slice(0, MAX_CHARS));
    inputRef.current?.focus();
  }, []);

  if (!shown) return null;

  const submit = (text: string) => {
    if (!text.trim() || busy) return;
    setInput('');
    setShowRecent(false);
    void send(text);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (mentionOpen && mentionCount > 0) {
      if (e.key === 'ArrowDown') { e.preventDefault(); setMentionActive((i) => (i + 1) % mentionCount); return; }
      if (e.key === 'ArrowUp') { e.preventDefault(); setMentionActive((i) => (i - 1 + mentionCount) % mentionCount); return; }
      if ((e.key === 'Enter' || e.key === 'Tab') && pickMention.current) { e.preventDefault(); pickMention.current(); return; }
      if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); setMentionClosed(input); return; }
    }
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault();
      submit(input);
    }
  };

  const onNavigate = (path: string) => {
    if (!isPage) {
      if (narrow) setOpen(false); // the sheet covers the page; get out of the way
      else if (expanded) setExpanded(false);
    }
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

  const mode = isPage ? 'page' : narrow ? 'sheet' : expanded ? 'expanded' : 'docked';
  const empty = messages.length === 0;
  const lastAssistant = [...messages].reverse().find((m) => m.role === 'assistant');
  const newest = messages[messages.length - 1];
  const accountChip = accounts.length === 0 ? null
    : accounts.length === 1 ? accounts[0].name : `${accounts[0].name} +${accounts.length - 1} more`;

  const openRecent = async (id: string) => {
    await openSaved(id);
    if (!isPage) setShowRecent(false);
  };

  return (
    <aside
      data-xamai-drawer
      // Opts out of the legacy `.dark` overrides in style.css; the drawer brings its own light/dark tokens.
      data-k8s-kit
      className={`xai-drawer xai-drawer--${mode}${dark ? ' xai-drawer--dark' : ''}`}
      style={mode === 'docked' ? { width } : undefined}
      aria-label="XamAI assistant"
      role={!isPage && narrow ? 'dialog' : 'complementary'}
      aria-modal={!isPage && narrow ? true : undefined}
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
        {support.isXamopsUser && !isPage ? (
          <div className="xai-views" role="tablist" aria-label="Assistant or support">
            <button type="button" role="tab" aria-selected={view === 'ai'} className="xai-view"
              onClick={() => setView('ai')}>
              XamAI
            </button>
            <button type="button" role="tab" aria-selected={view === 'support'} className="xai-view"
              onClick={() => setView('support')}>
              Support
              {support.unreadFromAdmin > 0 && view !== 'support' && (
                <span className="xai-dot" aria-label={`${support.unreadFromAdmin} unread`} />
              )}
            </button>
          </div>
        ) : (
          <div className="xai-head__title">
            <XamAiMark state={markState} size={16} strokeWidth={1.75} />
            <span>XamAI</span>
          </div>
        )}
        <div className="xai-head__actions">
          {(view === 'ai' || isPage) && !isPage && (
            <button type="button" className="xai-icon" onClick={() => setShowRecent((s) => !s)} aria-label="Recent chats"
              aria-pressed={showRecent} title="Recent chats">
              <History size={15} strokeWidth={1.75} />
            </button>
          )}
          {(view === 'ai' || isPage) && (
            <button type="button" className="xai-icon" onClick={() => { newChat(); setShowRecent(false); }} aria-label="New chat" title="New chat">
              <Plus size={16} strokeWidth={1.75} />
            </button>
          )}
          {!isPage && !narrow && (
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
          {!isPage && (
            <button type="button" className="xai-icon" onClick={() => { setOpen(false); navigate(XAMAI_PAGE_PATH); }}
              aria-label="Open XamAI full page" title="Open full page">
              <ExternalLink size={15} strokeWidth={1.75} />
            </button>
          )}
          {!isPage && (
            <button type="button" className="xai-icon" onClick={() => setOpen(false)} aria-label="Close XamAI" title="Close (Esc)">
              <X size={16} strokeWidth={1.75} />
            </button>
          )}
        </div>
      </div>

      {view === 'support' && !isPage ? <XamAiSupportView /> : (
      <div className="xai-main">
      {(isPage || showRecent) && (
        <RecentChats onOpen={(id) => void openRecent(id)} onClose={isPage ? undefined : () => setShowRecent(false)} />
      )}
      <div className="xai-chat">
      <div className="xai-body" ref={listRef}>
        <div className="xai-column">
          {empty ? (
            <div className="xai-empty">
              <XamAiMark size={56} strokeWidth={1.35} className="xai-empty__mark" ambient
                state={markState === 'listening' ? 'listening' : 'idle'} />
              <h2 className="xai-empty__title">Hi, how can I help?</h2>
              <p className="xai-empty__lead">
                Ask about your cloud accounts, costs, servers, incidents, security or Spot groups. I&apos;ll read your
                XamOps data and show you how I got each answer.
              </p>
              {page.unsupported && (
                <p className="xai-status xai-status--warn" data-testid="xamai-unsupported">
                  I can&apos;t read the {page.unsupported} tab yet. I can still answer the questions below.
                </p>
              )}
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
              <p className="xai-tip">Type <kbd>@</kbd> to pick an account, host or Spot group.</p>
            </div>
          ) : (
            <div className="xai-thread">
              {messages.map((m) => (
                <div key={m.id} className={`xai-msg xai-msg--${m.role}`}>
                  {m.role === 'user' ? (
                    <div className="xai-user">
                      <div className="xai-user__text">{m.text}</div>
                      {m.context && <div className="xai-user__context">{m.context}</div>}
                    </div>
                  ) : m.role === 'error' ? (
                    <div>
                      <div className="xai-status xai-status--bad">{m.text}</div>
                      <div className="xai-error-actions">
                        {m.retryText && (
                          <button type="button" className="xai-textbtn" onClick={() => retry(m.id)} disabled={busy}>
                            <RotateCcw size={13} strokeWidth={1.75} aria-hidden /> Try again
                          </button>
                        )}
                        {support.isXamopsUser && (
                          <button type="button" className="xai-textbtn" onClick={() => askSupport(lastQuestion(messages, m.id))}>
                            Ask the support team instead
                          </button>
                        )}
                      </div>
                    </div>
                  ) : (
                    <>
                      <XamAiAnswer
                        text={m.text}
                        onNavigate={onNavigate}
                        onAsk={m === lastAssistant && m === newest && !busy ? (q) => submit(q) : undefined}
                      />
                      {(m.proposedActions ?? []).map((a) => (
                        <XamAiConfirmRow key={a.id} action={a} onConfirm={confirmAction} />
                      ))}
                      <Meta m={m} onNavigate={onNavigate} />
                      {m.role === 'assistant' && <AnswerActions m={m} onRate={(r) => void rate(m.id, r)} />}
                    </>
                  )}
                </div>
              ))}
              {busy && (
                <div className="xai-working" role="status">
                  <div className="xai-working__head">
                    <XamAiMark state={markState} size={16} strokeWidth={1.75} />
                    <span>{liveSteps.length ? 'Working on it' : 'Reading your question'}</span>
                    <button type="button" className="xai-btn xai-working__stop" onClick={stop} aria-label="Stop answering">
                      <Square size={11} strokeWidth={2.25} aria-hidden /> Stop
                    </button>
                  </div>
                  {liveSteps.length > 0 && (
                    <ol className="xai-live">
                      {liveSteps.map((s, i) => (
                        <li key={i} className={`xai-live__step xai-live__step--${s.status}`}>
                          <span className="xai-live__dot" aria-hidden />
                          <span>{s.label || s.tool.replace(/_/g, ' ')}</span>
                          {s.status === 'withheld' && <span className="xai-muted"> · withheld for safety</span>}
                        </li>
                      ))}
                    </ol>
                  )}
                </div>
              )}
            </div>
          )}
          {/* Screen readers hear the newest answer once, not the whole thread again. */}
          <div className="xai-sr-only" aria-live="polite" data-testid="xamai-live">
            {!busy && newest && newest.role !== 'user' ? `XamAI: ${answerAsText(newest.text).slice(0, 300)}` : ''}
          </div>
        </div>
      </div>

      <div className="xai-foot">
        <div className="xai-column">
          {(context || accountChip) && (
            <div className="xai-chips">
              {accountChip && (
                <div className="xai-chip" data-testid="xamai-account" title={accounts.map((a) => a.name).join(', ')}>
                  <span className="xai-chip__label">Account:</span>
                  <span className="xai-chip__value">{accountChip}</span>
                </div>
              )}
              {context && (
                <div className="xai-chip" data-testid="xamai-context">
                  <span className="xai-chip__label">Context:</span>
                  <span className="xai-chip__value">{context}</span>
                  <button type="button" className="xai-chip__remove" onClick={removeContext} aria-label="Remove context">
                    <X size={12} strokeWidth={2} />
                  </button>
                </div>
              )}
            </div>
          )}
          <div className="xai-input">
            {mentionOpen && (
              <XamAiMentionPicker
                query={query ?? ''}
                onPick={onPick}
                onClose={() => setMentionClosed(input)}
                active={mentionActive}
                onCount={setMentionCount}
                pickRef={pickMention}
              />
            )}
            <textarea
              ref={inputRef}
              value={input}
              onChange={(e) => setInput(e.target.value.slice(0, MAX_CHARS))}
              onKeyDown={onKeyDown}
              placeholder="Ask your question, or type @"
              rows={1}
              aria-label="Message"
              aria-autocomplete="list"
              aria-expanded={mentionOpen}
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
          <div className="xai-foot__row">
            <p className="xai-disclaimer">XamAI can make mistakes. Check important figures on their tab.</p>
            {input.length > MAX_CHARS - 200 && (
              <span className="xai-count" aria-live="polite">{input.length}/{MAX_CHARS}</span>
            )}
          </div>
        </div>
      </div>
      </div>
      </div>
      )}
    </aside>
  );
};

export default XamAiDrawer;
