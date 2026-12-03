import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ATTENTION_PREVIEW, AttentionFeed } from './OverviewTab';
import type { XpAttentionItem } from '../../types/xampulse';

vi.mock('../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ link: (path: string) => path }) }));
afterEach(cleanup);

const item = (i: number): XpAttentionItem => ({
  id: `a${i}`, severity: 'MEDIUM', title: `i-${i} needs attention`, detail: `${i} errors per minute`,
  accountId: 1, instanceId: `i-${i}`, since: '2026-12-02T18:10:57Z', confidence: 'HIGH', evidence: [],
});
const renderFeed = (items: XpAttentionItem[]) => render(<MemoryRouter><AttentionFeed items={items} accountName={() => 'XAMMER-UAT'} /></MemoryRouter>);

describe('AttentionFeed', () => {
  it('shows only the worst few and every finding in the side panel, worst first', () => {
    renderFeed(Array.from({ length: 8 }, (_, i) => item(i + 1)));
    expect(screen.getAllByRole('listitem')).toHaveLength(ATTENTION_PREVIEW);
    expect(screen.getByText(`Showing the worst ${ATTENTION_PREVIEW} of 8`)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'View all 8' }));
    const panel = screen.getByRole('dialog', { name: 'Needs attention now' });
    const rows = within(panel).getAllByRole('listitem');
    expect(rows).toHaveLength(8);
    expect(within(rows[0]).getByText('i-1 needs attention')).toBeInTheDocument();
    expect(within(rows[7]).getByLabelText('Priority 8')).toBeInTheDocument();
    fireEvent.click(within(panel).getByRole('button', { name: 'Close panel' }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });
  it('has no View all when everything fits', () => {
    renderFeed([item(1), item(2)]);
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(screen.queryByRole('button', { name: /View all/ })).toBeNull();
  });
  it('says so when nothing needs attention', () => {
    renderFeed([]);
    expect(screen.getByText('Nothing needs attention')).toBeInTheDocument();
  });
});
