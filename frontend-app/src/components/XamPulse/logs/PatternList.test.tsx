import { describe, expect, it } from 'vitest';
import { render, screen } from '@testing-library/react';
import { PatternList, formatChange } from './PatternList';
import type { XpLogPattern } from '../../../types/xampulse';

describe('Patterns table', () => {
  it('rounds the change for reading', () => {
    expect(formatChange(79.02197023387669)).toBe('+79%');
    expect(formatChange(370)).toBe('+370%');
    expect(formatChange(4.349)).toBe('+4.3%');
    expect(formatChange(-12.6)).toBe('-13%');
    expect(formatChange(0)).toBe('0%');
  });

  it('keeps a long template in its own cell, with the full text on hover', () => {
    const tpl = 'Hibernate: select sm#_#.id,sm#_#.account_id,sm#_#.account_name,sm#_#.attachment_name,sm#_#.attachment_size,sm#_#.attachment_type,sm#_#.auto_ping_channels';
    const p: XpLogPattern = { patternId: '1', template: tpl, count: 564, deltaPct: 79.02197023387669, isNew: false, trend: [1, 2, 3], firstSeen: '2026-11-25T10:00:00Z', sampleId: 's', sampleAccountId: 1, severity: 'INFO' };
    render(<PatternList patterns={[p]} onPick={() => undefined} />);
    const cell = screen.getByTitle(tpl);
    expect(cell).toHaveClass('xp-pattern-cell__tpl');
    expect(cell.closest('td')).toHaveClass('xp-pattern-cell');
    expect(screen.getByText('+79%')).toBeInTheDocument();
  });
});
