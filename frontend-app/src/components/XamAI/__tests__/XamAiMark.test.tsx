import { act, render, renderHook } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import XamAiMark, { useXamAiMarkState, XAMAI_DONE_MS } from '../XamAiMark';

describe('XamAiMark', () => {
  afterEach(() => vi.useRealTimers());

  it('is decorative unless it has a title', () => {
    const { container, rerender } = render(<XamAiMark />);
    expect(container.querySelector('svg')!.getAttribute('aria-hidden')).toBe('true');
    rerender(<XamAiMark title="XamAI" />);
    expect(container.querySelector('svg')!.getAttribute('role')).toBe('img');
  });

  it('marks itself ambient only when asked', () => {
    const { container, rerender } = render(<XamAiMark />);
    expect(container.querySelector('svg')!.hasAttribute('data-ambient')).toBe(false);
    rerender(<XamAiMark ambient />);
    expect(container.querySelector('svg')!.hasAttribute('data-ambient')).toBe(true);
  });

  it('thinks while busy, shows done, then returns to idle', () => {
    vi.useFakeTimers();
    const { result, rerender } = renderHook(({ busy }) => useXamAiMarkState(busy), { initialProps: { busy: false } });
    expect(result.current).toBe('idle');
    rerender({ busy: true });
    expect(result.current).toBe('thinking');
    rerender({ busy: false });
    expect(result.current).toBe('done');
    act(() => vi.advanceTimersByTime(XAMAI_DONE_MS));
    expect(result.current).toBe('idle');
  });

  it('shows an error after a failed answer and listens while the user types', () => {
    vi.useFakeTimers();
    const { result, rerender } = renderHook(({ busy, failed, typing }) => useXamAiMarkState(busy, { failed, typing }),
      { initialProps: { busy: false, failed: false, typing: true } });
    expect(result.current).toBe('listening');
    rerender({ busy: true, failed: false, typing: false });
    expect(result.current).toBe('thinking');
    rerender({ busy: false, failed: true, typing: false });
    expect(result.current).toBe('error');
    act(() => vi.advanceTimersByTime(XAMAI_DONE_MS));
    expect(result.current).toBe('idle');
  });

  it('draws the orbit arc used while thinking', () => {
    const { container } = render(<XamAiMark state="thinking" />);
    expect(container.querySelector('circle.o')).toBeTruthy();
    expect(container.querySelector('svg')!.getAttribute('data-state')).toBe('thinking');
  });
});
