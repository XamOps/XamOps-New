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

describe('XamAiAnswer extras', () => {
  it('keeps line breaks, numbered lists and multi-line code', () => {
    const blocks = parseAnswer('Line one\nLine two\n\n1. first\n2. second\n\n```\nselect 1;\nselect 2;\n```');
    expect(blocks[0]).toEqual({ kind: 'p', text: 'Line one\nLine two' });
    expect(blocks[1]).toEqual({ kind: 'ol', items: ['first', 'second'], start: 1 });
    expect(blocks[2]).toEqual({ kind: 'code', text: 'select 1;\nselect 2;' });
  });

  it('says how many table rows are not shown', () => {
    const rows = Array.from({ length: 23 }, (_, i) => `| r${i} | ${i} |`).join('\n');
    render(<XamAiAnswer onNavigate={vi.fn()} text={`| A | B |\n|---|---|\n${rows}`} />);
    expect(screen.getByText('and 3 more rows')).toBeTruthy();
  });

  it('draws a bar chart with the figures readable to screen readers', () => {
    render(<XamAiAnswer onNavigate={vi.fn()} text={'```chart\ntype: bar\ntitle: Spend by service, Dec 2026\nunit: USD\nEC2: 120\nS3: 30\n```'} />);
    expect(screen.getByRole('img').getAttribute('aria-label')).toContain('EC2 120 USD');
    expect(screen.getByText('Spend by service, Dec 2026')).toBeTruthy();
  });

  it('shows the account and period line', () => {
    render(<XamAiAnswer onNavigate={vi.fn()} text={'```context\nAccount: prod\nPeriod: December 2026 to date\n```\nSpend was 10 USD.'} />);
    expect(screen.getByLabelText('What these figures cover').textContent).toContain('December 2026 to date');
  });

  it('opens item cards in the app, and drops cards that point outside the allowed pages', () => {
    const onNavigate = vi.fn();
    render(<XamAiAnswer onNavigate={onNavigate} text={'```cards\nincident | Host down on web-1 | OPEN | /sre/incidents/42\nhost | evil | OK | //evil.example\nresource | admin | OK | /billops/admin\n```'} />);
    const cards = screen.getAllByRole('link');
    expect(cards).toHaveLength(1);
    fireEvent.click(cards[0]);
    expect(onNavigate).toHaveBeenCalledWith('/sre/incidents/42');
  });

  it('shows follow-ups only when the answer can ask them', () => {
    const text = 'Done.\n\n```followups\nWhat next?\n```';
    const { rerender } = render(<XamAiAnswer onNavigate={vi.fn()} text={text} />);
    expect(screen.queryByRole('button', { name: 'What next?' })).toBeNull();
    const onAsk = vi.fn();
    rerender(<XamAiAnswer onNavigate={vi.fn()} text={text} onAsk={onAsk} />);
    fireEvent.click(screen.getByRole('button', { name: 'What next?' }));
    expect(onAsk).toHaveBeenCalledWith('What next?');
  });
});
