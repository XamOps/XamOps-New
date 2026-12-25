import React, { KeyboardEvent, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { ArrowUp } from 'lucide-react';
import { useXamAi } from './XamAiContext';

/**
 * Live chat with the XamOps support team, inside the XamAI drawer (it replaces the old floating headset button).
 * Same endpoints and rules as before: messages go to /api/ai/chat, own messages can be edited for 15 minutes and
 * deleted for 60, and the read state comes from support.
 */

const EDIT_WINDOW_MS = 15 * 60 * 1000;
const DELETE_WINDOW_MS = 60 * 60 * 1000;
const within = (timestamp: string | undefined, ms: number) =>
  !!timestamp && Date.now() - new Date(timestamp).getTime() < ms;

function formatTime(timestamp?: string): string {
  if (!timestamp) return '';
  const d = new Date(timestamp);
  if (Number.isNaN(d.getTime())) return '';
  return d.toLocaleString('en-GB', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' });
}

function readState(status?: string): string | null {
  if (status === 'READ') return 'Seen by support';
  if (status === 'UNREAD') return 'Delivered';
  return null;
}

const XamAiSupportView: React.FC = () => {
  const { support, open } = useXamAi();
  const { messages, newMessage, setNewMessage, isLoading, sendMessage, editMessage, deleteMessage } = support;
  const [editingId, setEditingId] = useState<number | null>(null);
  const [editText, setEditText] = useState('');
  const listRef = useRef<HTMLDivElement>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);

  useEffect(() => {
    listRef.current?.scrollTo?.({ top: listRef.current.scrollHeight });
  }, [messages.length]);

  useEffect(() => {
    if (open) inputRef.current?.focus();
  }, [open]);

  useLayoutEffect(() => {
    const el = inputRef.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${el.scrollHeight}px`;
  }, [newMessage]);

  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing) {
      e.preventDefault();
      if (newMessage.trim() && !isLoading) void sendMessage();
    }
  };

  const saveEdit = async (id: number) => {
    if (!editText.trim()) return;
    await editMessage(id, editText);
    setEditingId(null);
  };

  return (
    <>
      <div className="xai-body" ref={listRef}>
        <div className="xai-column">
          {messages.length === 0 ? (
            <div className="xai-empty">
              <h2 className="xai-empty__title">Talk to XamOps support</h2>
              <p className="xai-empty__lead">
                Messages go to the XamOps support team. They reply here, usually within business hours.
              </p>
            </div>
          ) : (
            <div className="xai-thread" aria-live="polite">
              {messages.map((m, i) => (
                <div key={m.id ?? `${m.timestamp}-${i}`} className={`xai-msg ${m.isUser ? 'xai-msg--user' : 'xai-msg--support'}`}>
                  {m.isUser ? (
                    <div className="xai-user">
                      {m.isDeleted ? (
                        <div className="xai-muted">Message deleted</div>
                      ) : editingId === m.id ? (
                        <div className="xai-edit">
                          <textarea
                            value={editText}
                            onChange={(e) => setEditText(e.target.value)}
                            aria-label="Edit message"
                            rows={2}
                          />
                          <div className="xai-edit__buttons">
                            <button type="button" className="xai-btn" onClick={() => setEditingId(null)}>Cancel</button>
                            <button type="button" className="xai-btn xai-btn--primary" onClick={() => m.id && saveEdit(m.id)}>Save</button>
                          </div>
                        </div>
                      ) : (
                        <div className="xai-user__text">{m.text}</div>
                      )}
                      {!m.isDeleted && editingId !== m.id && (
                        <div className="xai-user__context">
                          {formatTime(m.timestamp)}
                          {m.isEdited && ' · Edited'}
                          {readState(m.status) && ` · ${readState(m.status)}`}
                          {m.id && within(m.timestamp, EDIT_WINDOW_MS) && (
                            <button type="button" className="xai-textbtn" onClick={() => { setEditingId(m.id!); setEditText(m.text); }}>
                              Edit
                            </button>
                          )}
                          {m.id && within(m.timestamp, DELETE_WINDOW_MS) && (
                            <button type="button" className="xai-textbtn" onClick={() => m.id && deleteMessage(m.id)}>
                              Delete
                            </button>
                          )}
                        </div>
                      )}
                    </div>
                  ) : (
                    <div className="xai-support">
                      <div className="xai-label">Support</div>
                      <div className="xai-support__text">{m.isDeleted ? 'Message deleted' : m.text}</div>
                      <div className="xai-user__context">{formatTime(m.timestamp)}</div>
                    </div>
                  )}
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
      <div className="xai-foot">
        <div className="xai-column">
          <div className="xai-input">
            <textarea
              ref={inputRef}
              value={newMessage}
              onChange={(e) => setNewMessage(e.target.value.slice(0, 2000))}
              onKeyDown={onKeyDown}
              placeholder="Message the support team"
              rows={1}
              aria-label="Message to support"
            />
            <button
              type="button"
              className="xai-send"
              onClick={() => void sendMessage()}
              disabled={!newMessage.trim() || isLoading}
              aria-label="Send to support"
            >
              <ArrowUp size={16} strokeWidth={2} />
            </button>
          </div>
          <p className="xai-disclaimer">A person on the XamOps support team reads these messages.</p>
        </div>
      </div>
    </>
  );
};

export default XamAiSupportView;
