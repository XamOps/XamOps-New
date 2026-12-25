import { describe, it, expect, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import AttentionList, { attentionRows } from '../AttentionList';
import { row } from '../../__tests__/helpers';
import type { GroupStateView } from '../../../../api/autospottingApi';
const drift: GroupStateView = { state: 'PAUSED', configMode: 'MANAGED', inFallback: false, pausedFromState: 'ACTIVE', pauseReason: 'DRIFT', lastOperationId: null };
describe('AttentionList', () => {
  it('lists a paused, an on-fallback and a failed group, one sentence and one button each, and not a saving or unmanaged group', () => {
    const rows = [
      row({ id: 'g-1', name: 'a-paused', state: 'PAUSED', managed: true, stateView: drift }),
      row({ id: 'g-2', name: 'b-fallback', state: 'FALLBACK', managed: true }),
      row({ id: 'g-3', name: 'c-failed', state: 'FAILED', managed: true }),
      row({ id: 'g-4', name: 'd-saving', state: 'ACTIVE', managed: true }),
      row({ id: 'g-5', name: 'e-unmanaged', state: 'UNMANAGED' }),
    ];
    expect(attentionRows(rows).map(r => r.name)).toEqual(['a-paused', 'b-fallback', 'c-failed']);
    render(<AttentionList rows={rows} onAction={() => undefined} onOpen={() => undefined} />);
    const items = screen.getAllByTestId('attention-item');
    expect(items).toHaveLength(3);
    for (const i of items) expect(within(i).getAllByRole('button').filter(b => !b.getAttribute('aria-label')?.startsWith('Copy') && b.textContent !== within(i).getAllByRole('button')[0].textContent)).toHaveLength(1);
    expect(items[0]).toHaveTextContent('Paused. Edited outside XamOps');
    expect(within(items[0]).getByRole('button', { name: 'Review and resume' })).toBeInTheDocument();
    expect(items[1]).toHaveTextContent('Waiting for Spot capacity. XamOps retries on its own');
  });
  it('hands a button press to the page, which opens the drawer or the plan flow', async () => {
    const onAction = vi.fn();
    render(<AttentionList rows={[row({ id: 'g-1', name: 'p', state: 'PAUSED', managed: true, stateView: drift })]} onAction={onAction} onOpen={() => undefined} />);
    await userEvent.click(screen.getByRole('button', { name: 'Review and resume' }));
    expect(onAction).toHaveBeenCalledWith(expect.objectContaining({ id: 'g-1' }), expect.objectContaining({ kind: 'view' }));
  });
  it('says nothing needs you only when every managed group is saving', () => {
    const { rerender } = render(<AttentionList rows={[row({ id: 'g-1', state: 'ACTIVE', managed: true })]} onAction={() => undefined} onOpen={() => undefined} />);
    expect(screen.getByTestId('attention-empty')).toHaveTextContent('Nothing needs you. Every managed group is saving.');
    rerender(<AttentionList rows={[row({ id: 'g-1', state: 'APPLYING', managed: true })]} onAction={() => undefined} onOpen={() => undefined} />);
    expect(screen.getByTestId('attention-empty')).not.toHaveTextContent('Every managed group is saving');
  });
});
