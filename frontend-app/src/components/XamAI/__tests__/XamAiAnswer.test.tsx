import { render, screen, fireEvent } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { isAppPath, parseAnswer, XamAiAnswer } from '../XamAiAnswer';

describe('XamAiAnswer', () => {
  it('renders a small table with numeric cells marked', () => {
    const { container } = render(
      <XamAiAnswer onNavigate={vi.fn()} text={'Top services:\n\n| Service | Cost |\n|---|---:|\n| EC2 | 120.50 USD |\n| S3 | 8 USD |'} />,
    );
    expect(screen.getByRole('table')).toBeTruthy();
    expect(screen.getAllByRole('row')).toHaveLength(3);
    expect(container.querySelectorAll('td.xai-num')).toHaveLength(2);
  });

  it('renders one metric strip', () => {
    render(<XamAiAnswer onNavigate={vi.fn()} text={'```metrics\nMonth to date: 0.28 INR\nForecast: 0.31 INR\n```'} />);
    const strip = screen.getByRole('group', { name: 'Key figures' });
    expect(strip.textContent).toContain('Month to date');
    expect(strip.textContent).toContain('0.31 INR');
  });

  it('opens XamOps links in the app and drops other links to text', () => {
    const onNavigate = vi.fn();
    render(<XamAiAnswer onNavigate={onNavigate} text={'See [Waste](/waste) or [evil](javascript:alert(1)) or [site](https://x.example).'} />);
    fireEvent.click(screen.getByRole('link', { name: 'Waste' }));
    expect(onNavigate).toHaveBeenCalledWith('/waste');
    expect(screen.getAllByRole('link')).toHaveLength(1);
    expect(screen.getByText(/evil/)).toBeTruthy();
  });

  it('never renders model text as HTML', () => {
    const { container } = render(<XamAiAnswer onNavigate={vi.fn()} text={'<img src=x onerror=alert(1)> **bold**'} />);
    expect(container.querySelector('img')).toBeNull();
    expect(container.textContent).toContain('<img src=x onerror=alert(1)>');
    expect(container.querySelector('strong')?.textContent).toBe('bold');
  });

  it('accepts only single-slash app paths', () => {
    expect(isAppPath('/cost')).toBe(true);
    expect(isAppPath('//evil.example')).toBe(false);
    expect(isAppPath('https://evil.example')).toBe(false);
  });

  it('parses bullet lists', () => {
    expect(parseAnswer('- one\n- two')).toEqual([{ kind: 'ul', items: ['one', 'two'] }]);
  });
});
