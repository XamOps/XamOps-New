/**
 * Support Chat Widget Component
 *
 * A floating chat widget for live support, visible on all authenticated pages.
 * Converted from: _support-chat-widget.html
 *
 * What changed:
 * - Migrated from Alpine.js to React with TypeScript
 * - Enhanced UI with smoother animations and better styling
 * - Used React hooks and contexts for state management
 * - Added proper accessibility attributes
 * - Professional modern design with glassmorphism effects
 *
 * What stayed the same:
 * - All API endpoints remain identical
 * - Same role-based visibility (ROLE_XAMOPS only)
 * - Same chat functionality and message flow
 * - Same auto-refresh behavior
 */

import React, { useCallback, useEffect, useRef, useState, KeyboardEvent } from 'react';
import useSupportChat from '../../hooks/useSupportChat';
import './SupportChatWidget.css';

/*
 * The launcher can be dragged out of the way of what it covers in the bottom-right corner of a page
 * (often a table's next-page button), but only a short distance up or left, so it stays a corner
 * launcher. Offsets are a translate from the corner position, so both values are zero or negative.
 * The spot is kept in localStorage.
 */
const FAB_MAX_LEFT = 120;
const FAB_MAX_UP = 200;
/** Pointer travel, in px, before a press becomes a drag instead of a click. */
const FAB_DRAG_THRESHOLD = 5;
const FAB_OFFSET_KEY = 'supportChatFabOffset';

interface FabOffset { x: number; y: number }
const FAB_HOME: FabOffset = { x: 0, y: 0 };

const clampFabOffset = ({ x, y }: FabOffset): FabOffset => ({
  x: Math.min(0, Math.max(-FAB_MAX_LEFT, x)),
  y: Math.min(0, Math.max(-FAB_MAX_UP, y)),
});

const readFabOffset = (): FabOffset => {
  const num = (v: unknown) => (typeof v === 'number' && Number.isFinite(v) ? v : 0);
  try {
    const stored = JSON.parse(localStorage.getItem(FAB_OFFSET_KEY) ?? 'null');
    return clampFabOffset({ x: num(stored?.x), y: num(stored?.y) });
  } catch {
    return FAB_HOME;
  }
};

const SupportChatWidget: React.FC = () => {
  const {
    isOpen,
    setIsOpen,
    messages,
    newMessage,
    setNewMessage,
    isLoading,
    isXamopsUser,
    unreadFromAdmin,
    sendMessage,
    fetchHistory,
    editMessage,
    deleteMessage,
    messagesEndRef
  } = useSupportChat();

  const [editingId, setEditingId] = useState<number | null>(null);
  const [editContent, setEditContent] = useState('');

  // Greeting bubble ("Got any questions? I'm happy to help.") shown near the FAB
  // when the chat is closed, until the user dismisses it or opens the chat.
  const [showGreeting, setShowGreeting] = useState(false);

  /**
   * Handle toggle open/close
   */
  const handleToggle = useCallback(() => {
    const newOpenState = !isOpen;
    setIsOpen(newOpenState);
    if (newOpenState) {
      // Mark messages as read by updating last chat open time
      try {
        localStorage.setItem('lastChatOpenTime', Date.now().toString());
      } catch (error) {
        console.error('Failed to update lastChatOpenTime:', error);
      }
      fetchHistory();
    }
  }, [isOpen, setIsOpen, fetchHistory]);

  // Track whether the user has crossed (dismissed) the greeting this session.
  // Kept in memory only — a full page reload resets it, so the bubble shows again.
  const [greetingDismissed, setGreetingDismissed] = useState(false);

  // Reveal the greeting shortly after load, only while the chat is closed and
  // the user hasn't dismissed it during this session.
  useEffect(() => {
    if (isOpen || greetingDismissed) {
      setShowGreeting(false);
      return;
    }
    const showTimer = setTimeout(() => setShowGreeting(true), 1200);
    // Auto-dismiss after ~5s so the bubble never permanently obscures page content
    // (e.g. the last rows of the tickets list).
    const hideTimer = setTimeout(() => setShowGreeting(false), 6200);
    return () => {
      clearTimeout(showTimer);
      clearTimeout(hideTimer);
    };
  }, [isOpen, greetingDismissed]);

  const dismissGreeting = useCallback((e?: React.MouseEvent) => {
    e?.stopPropagation();
    setShowGreeting(false);
    setGreetingDismissed(true);
  }, []);

  const openFromGreeting = useCallback(() => {
    dismissGreeting();
    if (!isOpen) handleToggle();
  }, [dismissGreeting, handleToggle, isOpen]);

  // Dragging the launcher (see FAB_MAX_LEFT / FAB_MAX_UP above).
  const [fabOffset, setFabOffset] = useState<FabOffset>(readFabOffset);
  const [isDraggingFab, setIsDraggingFab] = useState(false);
  const fabDragRef = useRef<{ pointerId: number; startX: number; startY: number; origin: FabOffset; last: FabOffset } | null>(null);
  // Set once the current press moves past the threshold, so the click that ends a drag doesn't toggle the chat.
  const fabDraggedRef = useRef(false);

  const handleFabPointerDown = useCallback((e: React.PointerEvent<HTMLButtonElement>) => {
    fabDraggedRef.current = false;
    // No dragging while open: the open chat sits in the corner (see shownOffset below).
    if (isOpen || !e.isPrimary || e.button !== 0) return;
    fabDragRef.current = { pointerId: e.pointerId, startX: e.clientX, startY: e.clientY, origin: fabOffset, last: fabOffset };
    // Keeps the moves coming when the pointer outruns the button or passes the edge of the range.
    e.currentTarget.setPointerCapture?.(e.pointerId);
  }, [isOpen, fabOffset]);

  const handleFabPointerMove = useCallback((e: React.PointerEvent<HTMLButtonElement>) => {
    const drag = fabDragRef.current;
    if (!drag || drag.pointerId !== e.pointerId) return;
    const dx = e.clientX - drag.startX;
    const dy = e.clientY - drag.startY;
    if (!fabDraggedRef.current) {
      if (Math.hypot(dx, dy) < FAB_DRAG_THRESHOLD) return;
      fabDraggedRef.current = true;
      setIsDraggingFab(true);
    }
    drag.last = clampFabOffset({ x: drag.origin.x + dx, y: drag.origin.y + dy });
    setFabOffset(drag.last);
  }, []);

  // Bound to pointerup, pointercancel and lostpointercapture; the first one to arrive ends the drag.
  const handleFabPointerEnd = useCallback((e: React.PointerEvent<HTMLButtonElement>) => {
    const drag = fabDragRef.current;
    if (!drag || drag.pointerId !== e.pointerId) return;
    fabDragRef.current = null;
    if (!fabDraggedRef.current) return;
    setIsDraggingFab(false);
    try {
      localStorage.setItem(FAB_OFFSET_KEY, JSON.stringify(drag.last));
    } catch {
      /* storage unavailable: the launcher keeps its spot until reload */
    }
  }, []);

  const handleFabClick = useCallback((e: React.MouseEvent<HTMLButtonElement>) => {
    // Swallow the click that ends a drag. Keyboard activation (detail 0) is never the end of a drag.
    if (fabDraggedRef.current && e.detail !== 0) {
      fabDraggedRef.current = false;
      return;
    }
    handleToggle();
  }, [handleToggle]);

  /**
   * Handle send on Enter key
   */
  const handleKeyDown = useCallback((e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key === 'Enter' && !e.shiftKey) {
      e.preventDefault();
      sendMessage();
    }
  }, [sendMessage]);

  /**
   * Format timestamp for display — date + time
   */
  const formatTime = (timestamp?: string): string => {
    if (!timestamp) return '';
    try {
      const d = new Date(timestamp);
      const day = d.getDate().toString().padStart(2, '0');
      const month = d.toLocaleString('default', { month: 'short' });
      const year = d.getFullYear();
      const time = d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
      return `${day} ${month} ${year}, ${time}`;
    } catch {
      return '';
    }
  };

  const canEdit = (timestamp?: string) =>
    !!timestamp && (Date.now() - new Date(timestamp).getTime()) < 15 * 60 * 1000;

  const canDelete = (timestamp?: string) =>
    !!timestamp && (Date.now() - new Date(timestamp).getTime()) < 60 * 60 * 1000;

  const handleEditSave = async (id: number) => {
    if (!editContent.trim()) return;
    await editMessage(id, editContent);
    setEditingId(null);
  };

  // Don't render if user doesn't have ROLE_XAMOPS
  if (!isXamopsUser) {
    return null;
  }

  // While open the widget sits in its corner, so the chat window opens in its usual place and fits on
  // screen. Closing the chat sends the launcher back to where it was dragged.
  const shownOffset = isOpen ? FAB_HOME : fabOffset;

  return (
    <div
      className={`support-chat-widget ${isDraggingFab ? 'support-chat-widget-dragging' : ''}`}
      style={{ transform: `translate(${shownOffset.x}px, ${shownOffset.y}px)` }}
    >
      {/* Floating Action Button */}
      <button
        onClick={handleFabClick}
        onPointerDown={handleFabPointerDown}
        onPointerMove={handleFabPointerMove}
        onPointerUp={handleFabPointerEnd}
        onPointerCancel={handleFabPointerEnd}
        onLostPointerCapture={handleFabPointerEnd}
        className="support-chat-fab"
        title="Live Support (drag to move)"
        aria-label="Open support chat"
        aria-expanded={isOpen}
      >
        <i className={`fas ${isOpen ? 'fa-times' : 'fa-headset'}`} />
        {/* Unread count badge — shown when widget is closed and there are unread admin messages */}
        {!isOpen && unreadFromAdmin > 0 && (
          <span style={{
            position: 'absolute', top: '-6px', right: '-6px',
            background: '#ef4444', color: '#fff',
            borderRadius: '9999px', fontSize: '10px', fontWeight: 700,
            minWidth: '18px', height: '18px', padding: '0 4px',
            display: 'flex', alignItems: 'center', justifyContent: 'center',
            border: '2px solid #fff', zIndex: 10,
          }}>
            {unreadFromAdmin}
          </span>
        )}
        {!isOpen && unreadFromAdmin === 0 && (
          <span className="support-chat-fab-pulse">
            <span className="support-chat-fab-pulse-ring" />
            <span className="support-chat-fab-pulse-dot" />
          </span>
        )}
      </button>

      {/* Greeting bubble — nudges the user to start a chat, dismissable */}
      {!isOpen && showGreeting && (
        <div
          className="support-chat-greeting"
          role="button"
          tabIndex={0}
          onClick={openFromGreeting}
          onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') openFromGreeting(); }}
        >
          <button
            type="button"
            className="support-chat-greeting-close"
            onClick={dismissGreeting}
            aria-label="Dismiss greeting"
          >
            <i className="fas fa-times" />
          </button>
          <p className="support-chat-greeting-text">
            Got any questions? I'm happy to help.
          </p>
        </div>
      )}

      {/* Chat Window */}
      <div className={`support-chat-window ${isOpen ? 'support-chat-window-open' : ''}`}>
        {/* Header */}
        <div className="support-chat-header">
          <div className="support-chat-header-info">
            <div className="support-chat-header-avatar">
              <i className="fas fa-robot" />
            </div>
            <div className="support-chat-header-text">
              <h3 className="support-chat-header-title">XamOps Chat Assistant</h3>
              <p className="support-chat-header-status">
                <span className="support-chat-status-dot" />
                Online - Ready to help
              </p>
            </div>
          </div>
          <button
            onClick={handleToggle}
            className="support-chat-close-btn"
            aria-label="Close chat"
          >
            <i className="fas fa-times" />
          </button>
        </div>

        {/* Messages Container */}
        <div className="support-chat-messages">
          {messages.length === 0 ? (
            <div className="support-chat-empty">
              <div className="support-chat-empty-icon">
                <i className="fas fa-comments" />
              </div>
              <p className="support-chat-empty-text">
                Hi there! How can I help you today?
              </p>
              <p className="support-chat-empty-hint">
                Ask me anything about your cloud resources, billing, or XamOps features.
              </p>
            </div>
          ) : (
            <>
              {messages.map((msg) => (
                <div
                  key={msg.id ?? msg.timestamp}
                  className={`support-chat-message ${msg.isUser ? 'support-chat-message-user' : 'support-chat-message-bot'}`}
                >
                  {!msg.isUser && (
                    <div className="support-chat-message-avatar">
                      <i className="fas fa-robot" />
                    </div>
                  )}
                  <div className={`support-chat-message-bubble ${msg.isUser ? 'support-chat-bubble-user' : 'support-chat-bubble-bot'} support-chat-bubble-group`}
                    style={{ position: 'relative' }}
                  >
                    {msg.isDeleted ? (
                      <p className="support-chat-message-text" style={{ fontStyle: 'italic', opacity: 0.65 }}>
                        🚫 This message was deleted
                      </p>
                    ) : editingId === msg.id ? (
                      <div style={{ display: 'flex', flexDirection: 'column', gap: '6px', minWidth: '180px' }}>
                        <textarea
                          value={editContent}
                          onChange={e => setEditContent(e.target.value)}
                          rows={3}
                          autoFocus
                          style={{ width: '100%', borderRadius: '8px', border: '1px solid #6366f1', padding: '6px 8px', fontSize: '13px', resize: 'none' }}
                        />
                        <div style={{ display: 'flex', gap: '6px', justifyContent: 'flex-end' }}>
                          <button onClick={() => setEditingId(null)} style={{ fontSize: '11px', padding: '3px 10px', borderRadius: '6px', background: '#e5e7eb', border: 'none', cursor: 'pointer' }}>Cancel</button>
                          <button onClick={() => msg.id && handleEditSave(msg.id)} style={{ fontSize: '11px', padding: '3px 10px', borderRadius: '6px', background: '#6366f1', color: '#fff', border: 'none', cursor: 'pointer', fontWeight: 600 }}>Save</button>
                        </div>
                      </div>
                    ) : (
                      <>
                        <p className="support-chat-message-text">{msg.text}</p>
                        {/* Edit / Delete — only for user's own messages, on hover */}
                        {msg.isUser && (
                          <div className="support-chat-msg-actions">
                            {canEdit(msg.timestamp) && (
                              <button
                                onClick={() => { setEditingId(msg.id!); setEditContent(msg.text); }}
                                title="Edit (within 15 min)"
                                className="support-chat-msg-action-btn"
                              >✏️</button>
                            )}
                            {canDelete(msg.timestamp) && (
                              <button
                                onClick={() => msg.id && deleteMessage(msg.id)}
                                title="Delete (within 60 min)"
                                className="support-chat-msg-action-btn"
                              >🗑️</button>
                            )}
                          </div>
                        )}
                      </>
                    )}
                    {!msg.isDeleted && editingId !== msg.id && msg.timestamp && (
                      <span className="support-chat-message-time" style={{ display: 'flex', alignItems: 'center', gap: '2px' }}>
                        {formatTime(msg.timestamp)}
                        {msg.isEdited && <span style={{ marginLeft: '4px', fontStyle: 'italic', fontSize: '10px', opacity: 0.75 }}>· Edited</span>}
                        {/* Read receipt ticks — only on user's own outgoing messages */}
                        {msg.isUser && (
                          <span
                            title={
                              msg.status === 'READ' ? 'Seen by support' :
                              msg.status === 'UNREAD' ? 'Delivered, waiting for support to read' :
                              'Sending...'
                            }
                            style={{
                              letterSpacing: '-1px', fontSize: '12px', marginLeft: '2px',
                              color: msg.status === 'READ' ? '#0ea5e9' : '#9ca3af',
                              fontWeight: msg.status === 'READ' ? 700 : 400,
                            }}
                          >
                            {/* No status = optimistic (still sending) = single tick
                                UNREAD = delivered to server, admin not read = double gray
                                READ   = admin has read = double blue */}
                            {!msg.status ? '✓' : '✓✓'}
                          </span>
                        )}
                      </span>
                    )}
                  </div>
                </div>
              ))}

              {/* Loading indicator */}
              {isLoading && (
                <div className="support-chat-message support-chat-message-bot">
                  <div className="support-chat-message-avatar">
                    <i className="fas fa-robot" />
                  </div>
                  <div className="support-chat-bubble-bot support-chat-typing">
                    <span className="support-chat-typing-dot" />
                    <span className="support-chat-typing-dot" />
                    <span className="support-chat-typing-dot" />
                  </div>
                </div>
              )}

              {/* Scroll anchor */}
              <div ref={messagesEndRef} />
            </>
          )}
        </div>

        {/* Input Area */}
        <div className="support-chat-input-area">
          <div className="support-chat-input-wrapper">
            <input
              type="text"
              value={newMessage}
              onChange={(e) => setNewMessage(e.target.value)}
              onKeyDown={handleKeyDown}
              placeholder="Type your message..."
              className="support-chat-input"
              disabled={isLoading}
              aria-label="Chat message input"
            />
            <button
              onClick={sendMessage}
              disabled={isLoading || newMessage.trim() === ''}
              className="support-chat-send-btn"
              aria-label="Send message"
            >
              <i className="fas fa-paper-plane" />
            </button>
          </div>
          <p className="support-chat-powered-by">
            Powered by XamOps AI
          </p>
        </div>
      </div>
    </div>
  );
};

export default SupportChatWidget;
