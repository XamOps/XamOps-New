import { describe, it, expect, beforeEach, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import SupportChatWidget from './SupportChatWidget';

// The real hook polls the chat API; the launcher only needs the open state.
vi.mock('../../hooks/useSupportChat', async () => {
  const { useState } = await import('react');
  return {
    default: () => {
      const [isOpen, setIsOpen] = useState(false);
      return {
        isOpen,
        setIsOpen,
        messages: [],
        newMessage: '',
        setNewMessage: () => {},
        isLoading: false,
        isXamopsUser: true,
        unreadFromAdmin: 0,
        sendMessage: async () => {},
        fetchHistory: async () => {},
        editMessage: async () => {},
        deleteMessage: async () => {},
        messagesEndRef: { current: null },
      };
    },
  };
});

const OFFSET_KEY = 'supportChatFabOffset';
const fab = () => screen.getByRole('button', { name: 'Open support chat' });
const widgetTransform = () => (fab().parentElement as HTMLElement).style.transform;
const isOpen = () => fab().getAttribute('aria-expanded') === 'true';

/** Presses the launcher at (500, 500), moves by (dx, dy) and releases there. */
const press = (dx: number, dy: number) => {
  const el = fab();
  const at = { pointerId: 1, isPrimary: true, button: 0, clientX: 500 + dx, clientY: 500 + dy };
  fireEvent.pointerDown(el, { ...at, clientX: 500, clientY: 500 });
  fireEvent.pointerMove(el, at);
  fireEvent.pointerUp(el, at);
};

/** A press as the browser reports it: released on the launcher, so a click (detail 1) follows. */
const pressAndClick = (dx: number, dy: number) => {
  press(dx, dy);
  fireEvent.click(fab(), { detail: 1 });
};

beforeEach(() => localStorage.clear());

describe('SupportChatWidget launcher drag', () => {
  it('follows the pointer up and left, does not open the chat, and remembers the spot', () => {
    render(<SupportChatWidget />);
    pressAndClick(-40, -90);
    expect(widgetTransform()).toBe('translate(-40px, -90px)');
    expect(isOpen()).toBe(false);
    expect(JSON.parse(localStorage.getItem(OFFSET_KEY) ?? 'null')).toEqual({ x: -40, y: -90 });
  });

  it('stays within 120px left and 200px up of the corner', () => {
    render(<SupportChatWidget />);
    pressAndClick(-1000, -1000);
    expect(widgetTransform()).toBe('translate(-120px, -200px)');
    pressAndClick(1000, 1000);
    expect(widgetTransform()).toBe('translate(0px, 0px)');
  });

  it('opens the chat on a press that barely moves', () => {
    render(<SupportChatWidget />);
    pressAndClick(2, 3);
    expect(isOpen()).toBe(true);
    expect(localStorage.getItem(OFFSET_KEY)).toBeNull();
  });

  it('opens the chat in the corner and returns to the dragged spot on close', () => {
    render(<SupportChatWidget />);
    pressAndClick(-30, -100);
    pressAndClick(0, 0);
    expect(isOpen()).toBe(true);
    expect(widgetTransform()).toBe('translate(0px, 0px)');

    fireEvent.click(screen.getByRole('button', { name: 'Close chat' }));
    expect(isOpen()).toBe(false);
    expect(widgetTransform()).toBe('translate(-30px, -100px)');
  });

  it('does not move while the chat is open', () => {
    render(<SupportChatWidget />);
    pressAndClick(0, 0);
    press(-60, -60);
    expect(widgetTransform()).toBe('translate(0px, 0px)');
    expect(isOpen()).toBe(true);
  });

  it('still toggles from the keyboard after a drag that ended without a click', () => {
    render(<SupportChatWidget />);
    press(-50, -50);
    fireEvent.click(fab()); // detail 0, as for Enter or Space
    expect(isOpen()).toBe(true);
  });

  it('restores the remembered spot, kept inside the range', () => {
    localStorage.setItem(OFFSET_KEY, JSON.stringify({ x: -500, y: -60 }));
    render(<SupportChatWidget />);
    expect(widgetTransform()).toBe('translate(-120px, -60px)');
  });

  it('starts in the corner when the stored spot cannot be read', () => {
    localStorage.setItem(OFFSET_KEY, '{not json');
    render(<SupportChatWidget />);
    expect(widgetTransform()).toBe('translate(0px, 0px)');
  });
});
