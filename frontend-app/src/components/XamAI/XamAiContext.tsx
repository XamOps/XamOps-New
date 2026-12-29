import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { useAccounts } from '../../contexts/AccountContext';
import useSupportChat from '../../hooks/useSupportChat';
import type { AgentTrace } from './agentTrace';
import type { ProposedAction } from './XamAiConfirmRow';
import { pageInfo, PageInfo } from './xamaiPages';
import {
  AgentSource,
  AgentStep,
  askXamAi,
  browserTimeZone,
  ChatSummary,
  deleteChat as apiDeleteChat,
  listChats,
  LiveStep,
  openChat as apiOpenChat,
  sendFeedback,
  XamAiError,
} from './xamaiApi';

export type { AgentStep, AgentSource } from './xamaiApi';

/**
 * XamAI drawer state for the whole signed-in app: open/closed, width and the conversation. The provider sits in the
 * app shell, above the routes, so the drawer and its conversation survive page navigation. Open state and width are
 * kept in localStorage; the open conversation in sessionStorage (this tab only). Every answered question is also
 * saved on the server, private to the user, so Recent chats can reopen it later.
 */

export interface XamAiMessage {
  id: number;
  role: 'user' | 'assistant' | 'error' | 'blocked';
  text: string;
  /** The page context sent with a user message, shown under it. */
  context?: string | null;
  steps?: AgentStep[];
  protection?: string | null;
  sources?: AgentSource[];
  trace?: AgentTrace | null;
  notices?: string[];
  proposedActions?: ProposedAction[];
  /** The saved turn, for thumbs up or down. */
  turnId?: number;
  feedback?: 'up' | 'down' | null;
  /** An answer cut short by the step cap, the deadline or Stop. */
  stoppedEarly?: boolean;
  /** For an error: the question to ask again with Retry. */
  retryText?: string;
}

/** An account the user picked in the sidebar, for the chip and the request. */
export interface SelectedAccount {
  id: string;
  name: string;
}

export const DRAWER_MIN = 360;
export const DRAWER_MAX = 640;
export const DRAWER_DEFAULT = 420;
export const MAX_CHARS = 2000;
/** Earlier messages sent with each question so follow-ups have context (the server's own copy wins for saved chats). */
const HISTORY_TURNS = 8;
/** The server ends an answer at 90 s; the browser gives it a little longer before it gives up. */
export const AGENT_TIMEOUT_MS = 120_000;
const OPEN_KEY = 'xamai.drawer.open';
const WIDTH_KEY = 'xamai.drawer.width';
const CHAT_KEY = 'xamai.drawer.chat';
const CONVERSATION_KEY = 'xamai.drawer.conversation';

export const clampWidth = (w: number) => Math.min(DRAWER_MAX, Math.max(DRAWER_MIN, Math.round(w)));

function readStorage<T>(store: Storage | undefined, key: string, fallback: T): T {
  try {
    const raw = store?.getItem(key);
    return raw == null ? fallback : (JSON.parse(raw) as T);
  } catch {
    return fallback;
  }
}

function writeStorage(store: Storage | undefined, key: string, value: unknown) {
  try {
    store?.setItem(key, JSON.stringify(value));
  } catch {
    // Storage full or blocked: the drawer still works, it just does not persist.
  }
}

const local = typeof window !== 'undefined' ? window.localStorage : undefined;
const session = typeof window !== 'undefined' ? window.sessionStorage : undefined;

/** The drawer shows XamAI or the live chat with the XamOps support team (ROLE_XAMOPS users only). */
export type DrawerView = 'ai' | 'support';

type SupportChat = ReturnType<typeof useSupportChat>;

interface XamAiState {
  open: boolean;
  view: DrawerView;
  setView: (view: DrawerView) => void;
  /** Live support chat. Its polling runs only while the Support view is on screen. */
  support: SupportChat;
  /** Opens the Support view with this text ready to send (e.g. the question XamAI could not answer). */
  askSupport: (text: string) => void;
  expanded: boolean;
  width: number;
  messages: XamAiMessage[];
  busy: boolean;
  /** Steps of the answer being worked on, as they run. */
  liveSteps: LiveStep[];
  page: PageInfo;
  /** The context chip for this page, or null when there is none or the user removed it. */
  context: string | null;
  /** Accounts selected in the sidebar, main one first. */
  accounts: SelectedAccount[];
  /** The saved chat this conversation continues, if any. */
  conversationId: string | null;
  setOpen: (open: boolean) => void;
  toggle: () => void;
  setExpanded: (expanded: boolean) => void;
  setWidth: (width: number) => void;
  newChat: () => void;
  removeContext: () => void;
  send: (text: string, contextOverride?: string | null) => Promise<void>;
  /** Opens the drawer and asks about one item, e.g. "Explain this incident" with "SRE > Incident 42". */
  askAbout: (question: string, context: string) => void;
  /** Stops the answer being worked on. */
  stop: () => void;
  /** Asks the question of a failed answer again. */
  retry: (messageId: number) => void;
  rate: (messageId: number, rating: 'up' | 'down') => Promise<void>;
  confirmAction: (action: ProposedAction) => Promise<string>;
  recent: ChatSummary[] | null;
  loadRecent: () => Promise<void>;
  openSaved: (id: string) => Promise<void>;
  deleteSaved: (id: string) => Promise<void>;
}

const XamAiCtx = createContext<XamAiState | null>(null);

export const XamAiProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const location = useLocation();
  const accountCtx = useAccounts() as { selectedAccountIds: string[]; accounts?: { id: string; name: string }[] };
  const { selectedAccountIds } = accountCtx;
  const allAccounts = accountCtx.accounts;
  // The accounts picked in the sidebar; the server only honours those the caller may open.
  const accounts = useMemo<SelectedAccount[]>(
    () => selectedAccountIds.map((id) => ({ id, name: allAccounts?.find((a) => a.id === id)?.name || id })),
    [selectedAccountIds, allAccounts],
  );

  const [open, setOpenState] = useState<boolean>(() => readStorage(local, OPEN_KEY, false));
  const [expanded, setExpanded] = useState(false);
  const [width, setWidthState] = useState<number>(() => clampWidth(readStorage(local, WIDTH_KEY, DRAWER_DEFAULT)));
  const [messages, setMessages] = useState<XamAiMessage[]>(() => readStorage(session, CHAT_KEY, [] as XamAiMessage[]));
  const [conversationId, setConversationId] = useState<string | null>(() => readStorage(session, CONVERSATION_KEY, null));
  const [busy, setBusy] = useState(false);
  const [liveSteps, setLiveSteps] = useState<LiveStep[]>([]);
  const [recent, setRecent] = useState<ChatSummary[] | null>(null);
  const [view, setViewState] = useState<DrawerView>('ai');
  const support = useSupportChat();
  const [dismissedFor, setDismissedFor] = useState<string | null>(null);
  const nextId = useRef(messages.reduce((max, m) => Math.max(max, m.id), 0) + 1);
  // Bumped by "New chat", so an answer still in flight for the old conversation is dropped.
  const conversation = useRef(0);
  const inFlight = useRef<AbortController | null>(null);

  const page = useMemo(() => pageInfo(location.pathname), [location.pathname]);
  const context = page.context && dismissedFor !== location.pathname ? page.context : null;

  useEffect(() => writeStorage(local, OPEN_KEY, open), [open]);

  // The support hook polls and marks messages read only while its chat is actually on screen.
  const { setIsOpen: setSupportOpen, isXamopsUser, setNewMessage: setSupportDraft } = support;
  const effectiveView: DrawerView = view === 'support' && isXamopsUser ? 'support' : 'ai';
  useEffect(() => setSupportOpen(open && effectiveView === 'support'), [open, effectiveView, setSupportOpen]);
  const setView = useCallback((v: DrawerView) => {
    setViewState(v);
    if (v === 'ai') return;
    setOpenState(true);
  }, []);
  const askSupport = useCallback((text: string) => {
    setSupportDraft(text);
    setView('support');
  }, [setSupportDraft, setView]);
  useEffect(() => writeStorage(local, WIDTH_KEY, width), [width]);
  useEffect(() => writeStorage(session, CHAT_KEY, messages), [messages]);
  useEffect(() => writeStorage(session, CONVERSATION_KEY, conversationId), [conversationId]);

  const setOpen = useCallback((o: boolean) => {
    setOpenState(o);
    if (!o) setExpanded(false);
  }, []);
  const toggle = useCallback(() => setOpen(!open), [open, setOpen]);
  const setWidth = useCallback((w: number) => setWidthState(clampWidth(w)), []);
  const removeContext = useCallback(() => setDismissedFor(location.pathname), [location.pathname]);

  const abortInFlight = useCallback(() => {
    inFlight.current?.abort();
    inFlight.current = null;
  }, []);

  const newChat = useCallback(() => {
    conversation.current += 1;
    abortInFlight();
    setMessages([]);
    setConversationId(null);
    setLiveSteps([]);
    setBusy(false);
  }, [abortInFlight]);

  const append = useCallback((msg: Omit<XamAiMessage, 'id'>) => {
    const id = nextId.current++;
    setMessages((prev) => [...prev, { ...msg, id }]);
  }, []);

  const send = useCallback(async (raw: string, contextOverride?: string | null) => {
    const text = raw.trim().slice(0, MAX_CHARS);
    if (!text || busy) return;
    const sentContext = contextOverride === undefined ? context : contextOverride;
    // Only real questions and answers; errors and blocked messages are not conversation.
    const history = messages
      .filter((m) => m.role === 'user' || m.role === 'assistant')
      .slice(-HISTORY_TURNS)
      .map((m) => ({ role: m.role, content: m.text, context: m.role === 'user' ? m.context ?? null : null }));
    const mine = conversation.current;
    append({ role: 'user', text, context: sentContext });
    setBusy(true);
    setLiveSteps([]);
    const controller = new AbortController();
    inFlight.current = controller;
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, AGENT_TIMEOUT_MS);
    try {
      const data = await askXamAi(
        {
          message: text,
          accountIds: accounts.map((a) => a.id),
          history,
          context: sentContext ?? undefined,
          conversationId: conversationId ?? undefined,
          timeZone: browserTimeZone(),
        },
        {
          signal: controller.signal,
          onStep: (step) => {
            if (mine !== conversation.current) return;
            setLiveSteps((prev) => {
              const i = prev.findIndex((p) => p.label === step.label && p.status === 'running');
              if (step.status !== 'running' && i >= 0) {
                const next = [...prev];
                next[i] = step;
                return next;
              }
              return [...prev, step];
            });
          },
        },
      );
      if (mine !== conversation.current) return;
      if (data.conversationId) setConversationId(data.conversationId);
      if (data.cancelled) return;
      append({
        role: data.blocked ? 'blocked' : 'assistant',
        text: data.answer || 'No answer returned.',
        steps: data.steps,
        protection: data.protection,
        sources: data.sources,
        trace: data.trace,
        notices: data.notices,
        proposedActions: data.proposedActions,
        turnId: data.turnId,
        stoppedEarly: data.stoppedEarly,
      });
    } catch (err) {
      if (mine !== conversation.current) return;
      const aborted = err instanceof DOMException && err.name === 'AbortError';
      if (aborted && !timedOut) {
        append({ role: 'error', text: 'Stopped. Nothing was changed.', retryText: text });
        return;
      }
      const reason = timedOut
        ? 'XamAI took too long to answer. Try a narrower question, for example one account or one month.'
        : err instanceof XamAiError
          ? err.message
          : 'XamAI could not answer. Check your connection and try again.';
      append({ role: 'error', text: reason, retryText: text });
    } finally {
      clearTimeout(timer);
      if (inFlight.current === controller) inFlight.current = null;
      if (mine === conversation.current) {
        setBusy(false);
        setLiveSteps([]);
      }
    }
  }, [busy, messages, append, context, accounts, conversationId]);

  const stop = useCallback(() => abortInFlight(), [abortInFlight]);

  const retry = useCallback((messageId: number) => {
    const m = messages.find((x) => x.id === messageId);
    if (!m?.retryText || busy) return;
    const question = messages.filter((x) => x.id < messageId && x.role === 'user').pop();
    setMessages((prev) => prev.filter((x) => x.id !== messageId && x.id !== question?.id));
    void send(m.retryText, question?.context ?? null);
  }, [messages, busy, send]);

  const askAbout = useCallback((question: string, ctx: string) => {
    setOpenState(true);
    setViewState('ai');
    void send(question, ctx);
  }, [send]);

  const rate = useCallback(async (messageId: number, rating: 'up' | 'down') => {
    const m = messages.find((x) => x.id === messageId);
    if (!m?.turnId) return;
    const next = m.feedback === rating ? null : rating;
    setMessages((prev) => prev.map((x) => (x.id === messageId ? { ...x, feedback: next } : x)));
    try {
      await sendFeedback(m.turnId, next ?? 'none');
    } catch {
      setMessages((prev) => prev.map((x) => (x.id === messageId ? { ...x, feedback: m.feedback ?? null } : x)));
    }
  }, [messages]);

  const loadRecent = useCallback(async () => {
    try {
      setRecent(await listChats());
    } catch {
      setRecent([]);
    }
  }, []);

  const openSaved = useCallback(async (id: string) => {
    const chat = await apiOpenChat(id);
    conversation.current += 1;
    abortInFlight();
    const restored: XamAiMessage[] = [];
    let n = 1;
    for (const t of chat.turns) {
      restored.push({ id: n++, role: 'user', text: t.question, context: t.context });
      if (t.answer) {
        restored.push({
          id: n++,
          role: t.outcome === 'BLOCKED' ? 'blocked' : 'assistant',
          text: t.answer,
          steps: t.details?.steps,
          sources: t.details?.sources,
          notices: t.details?.notices,
          protection: t.details?.protection,
          turnId: t.id,
          feedback: t.feedback,
          stoppedEarly: t.outcome !== 'ANSWERED' && t.outcome !== 'BLOCKED',
        });
      }
    }
    nextId.current = n;
    setMessages(restored);
    setConversationId(chat.id);
    setBusy(false);
    setLiveSteps([]);
  }, [abortInFlight]);

  const deleteSaved = useCallback(async (id: string) => {
    await apiDeleteChat(id);
    setRecent((prev) => (prev ?? []).filter((c) => c.id !== id));
    if (id === conversationId) newChat();
  }, [conversationId, newChat]);

  // XamAI is read-only in this release: the backend proposes no actions and nothing can run. If a proposal ever
  // arrives, Confirm reports that instead of pretending to act.
  const confirmAction = useCallback(async (_action: ProposedAction): Promise<string> => {
    throw new Error('Not changed: XamAI is read-only in this release.');
  }, []);

  // Cmd/Ctrl+J toggles from anywhere. Esc closes when focus is in the drawer or on the page body, so it does not
  // also close a dialog the user is working in; with text typed in the message box it only leaves the box.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && !e.altKey && !e.shiftKey && e.key.toLowerCase() === 'j') {
        e.preventDefault();
        setOpen(!open);
        return;
      }
      if (e.key === 'Escape' && open && !e.defaultPrevented) {
        const target = e.target as HTMLElement | null;
        if (target instanceof HTMLTextAreaElement && target.closest('[data-xamai-drawer]') && target.value.trim()) {
          target.blur();
          return;
        }
        const inDrawer = !!target?.closest?.('[data-xamai-drawer]');
        const onBody = !target || target === document.body;
        if (inDrawer || onBody) setOpen(false);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, setOpen]);

  // An answer still running when the app unmounts (sign-out, closed tab) is stopped on the server too.
  useEffect(() => () => inFlight.current?.abort(), []);

  const value = useMemo<XamAiState>(() => ({
    open, view: effectiveView, setView, support, askSupport, expanded, width, messages, busy, liveSteps, page, context,
    accounts, conversationId, setOpen, toggle, setExpanded, setWidth, newChat, removeContext, send, askAbout, stop,
    retry, rate, confirmAction, recent, loadRecent, openSaved, deleteSaved,
  }), [open, effectiveView, setView, support, askSupport, expanded, width, messages, busy, liveSteps, page, context,
    accounts, conversationId, setOpen, toggle, setWidth, newChat, removeContext, send, askAbout, stop, retry, rate,
    confirmAction, recent, loadRecent, openSaved, deleteSaved]);

  return <XamAiCtx.Provider value={value}>{children}</XamAiCtx.Provider>;
};

export function useXamAi(): XamAiState {
  const ctx = useContext(XamAiCtx);
  if (!ctx) throw new Error('useXamAi must be used inside XamAiProvider');
  return ctx;
}

/** For components that may render outside the provider (e.g. the Topbar in isolated tests). */
export function useOptionalXamAi(): XamAiState | null {
  return useContext(XamAiCtx);
}
