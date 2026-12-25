import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { apiFetchJson } from '../../utils/apiClient';
import { useAccounts } from '../../contexts/AccountContext';
import useSupportChat from '../../hooks/useSupportChat';
import type { AgentTrace } from './agentTrace';
import type { ProposedAction } from './XamAiConfirmRow';
import { pageInfo, PageInfo } from './xamaiPages';

/**
 * XamAI drawer state for the whole signed-in app: open/closed, width and the conversation. The provider sits in the
 * app shell, above the routes, so the drawer and its conversation survive page navigation. Open state and width are
 * kept in localStorage; the conversation in sessionStorage (this tab only, cleared when the tab closes).
 */

export interface AgentStep {
  tool: string;
  arguments: string;
  resultPreview: string;
  /** The safety screen kept this result from the model. */
  withheld?: boolean;
}

export interface AgentSource {
  title: string;
  section: string;
  source: string;
}

interface AgentAnswer {
  answer: string;
  steps: AgentStep[];
  stoppedEarly: boolean;
  blocked?: boolean;
  protection?: string | null;
  sources?: AgentSource[];
  trace?: AgentTrace | null;
  /** Changes the assistant proposes; each needs a click on Confirm. */
  proposedActions?: ProposedAction[];
}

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
  proposedActions?: ProposedAction[];
}

export const DRAWER_MIN = 360;
export const DRAWER_MAX = 640;
export const DRAWER_DEFAULT = 420;
export const MAX_CHARS = 2000;
/** Earlier turns sent with each question so follow-ups have context. */
const HISTORY_TURNS = 8;
/** The backend allows up to six model turns, each with a 120 s read timeout; keep the client above that. */
const AGENT_TIMEOUT_MS = 150_000;
const OPEN_KEY = 'xamai.drawer.open';
const WIDTH_KEY = 'xamai.drawer.width';
const CHAT_KEY = 'xamai.drawer.chat';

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
  page: PageInfo;
  /** The context chip for this page, or null when there is none or the user removed it. */
  context: string | null;
  setOpen: (open: boolean) => void;
  toggle: () => void;
  setExpanded: (expanded: boolean) => void;
  setWidth: (width: number) => void;
  newChat: () => void;
  removeContext: () => void;
  send: (text: string) => Promise<void>;
  confirmAction: (action: ProposedAction) => Promise<string>;
}

const XamAiCtx = createContext<XamAiState | null>(null);

export const XamAiProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const location = useLocation();
  const { selectedAccountIds } = useAccounts();
  // The account picked in the sidebar; the server only honours it if the caller may open it.
  const selectedAccountId = selectedAccountIds.length > 0 ? selectedAccountIds[0] : undefined;

  const [open, setOpenState] = useState<boolean>(() => readStorage(local, OPEN_KEY, false));
  const [expanded, setExpanded] = useState(false);
  const [width, setWidthState] = useState<number>(() => clampWidth(readStorage(local, WIDTH_KEY, DRAWER_DEFAULT)));
  const [messages, setMessages] = useState<XamAiMessage[]>(() => readStorage(session, CHAT_KEY, [] as XamAiMessage[]));
  const [busy, setBusy] = useState(false);
  const [view, setViewState] = useState<DrawerView>('ai');
  const support = useSupportChat();
  const [dismissedFor, setDismissedFor] = useState<string | null>(null);
  const nextId = useRef(messages.reduce((max, m) => Math.max(max, m.id), 0) + 1);
  // Bumped by "New chat", so an answer still in flight for the old conversation is dropped.
  const conversation = useRef(0);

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

  const setOpen = useCallback((o: boolean) => {
    setOpenState(o);
    if (!o) setExpanded(false);
  }, []);
  const toggle = useCallback(() => setOpen(!open), [open, setOpen]);
  const setWidth = useCallback((w: number) => setWidthState(clampWidth(w)), []);
  const removeContext = useCallback(() => setDismissedFor(location.pathname), [location.pathname]);

  const newChat = useCallback(() => {
    conversation.current += 1;
    setMessages([]);
    setBusy(false);
  }, []);

  const append = useCallback((msg: Omit<XamAiMessage, 'id'>) => {
    const id = nextId.current++;
    setMessages((prev) => [...prev, { ...msg, id }]);
  }, []);

  const send = useCallback(async (raw: string) => {
    const text = raw.trim().slice(0, MAX_CHARS);
    if (!text || busy) return;
    // Only real questions and answers; errors and blocked messages are not conversation.
    const history = messages
      .filter((m) => m.role === 'user' || m.role === 'assistant')
      .slice(-HISTORY_TURNS)
      .map((m) => ({ role: m.role, content: m.text }));
    const mine = conversation.current;
    append({ role: 'user', text, context });
    setBusy(true);
    try {
      const data = await apiFetchJson<AgentAnswer>('/api/xamai/chat', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ message: text, accountId: selectedAccountId, history, context: context ?? undefined }),
        timeoutMs: AGENT_TIMEOUT_MS,
      });
      if (mine !== conversation.current) return;
      append({
        role: data.blocked ? 'blocked' : 'assistant',
        text: data.answer || 'No answer returned.',
        steps: data.steps,
        protection: data.protection,
        sources: data.sources,
        trace: data.trace,
        proposedActions: data.proposedActions,
      });
    } catch (err) {
      if (mine !== conversation.current) return;
      const reason = err instanceof Error ? err.message : 'Request failed';
      append({ role: 'error', text: `XamAI could not answer: ${reason}` });
    } finally {
      if (mine === conversation.current) setBusy(false);
    }
  }, [busy, messages, append, context, selectedAccountId]);

  // XamAI is read-only in this release: the backend proposes no actions and nothing can run. If a proposal ever
  // arrives, Confirm reports that instead of pretending to act.
  const confirmAction = useCallback(async (_action: ProposedAction): Promise<string> => {
    throw new Error('Not changed: XamAI is read-only in this release.');
  }, []);

  // Cmd/Ctrl+J toggles from anywhere. Esc closes when focus is in the drawer or on the page body, so it does not
  // also close a dialog the user is working in.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && !e.altKey && !e.shiftKey && e.key.toLowerCase() === 'j') {
        e.preventDefault();
        setOpen(!open);
        return;
      }
      if (e.key === 'Escape' && open && !e.defaultPrevented) {
        const target = e.target as HTMLElement | null;
        const inDrawer = !!target?.closest?.('[data-xamai-drawer]');
        const onBody = !target || target === document.body;
        if (inDrawer || onBody) setOpen(false);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, setOpen]);

  const value = useMemo<XamAiState>(() => ({
    open, view: effectiveView, setView, support, askSupport, expanded, width, messages, busy, page, context,
    setOpen, toggle, setExpanded, setWidth, newChat, removeContext, send, confirmAction,
  }), [open, effectiveView, setView, support, askSupport, expanded, width, messages, busy, page, context,
    setOpen, toggle, setWidth, newChat, removeContext, send, confirmAction]);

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
