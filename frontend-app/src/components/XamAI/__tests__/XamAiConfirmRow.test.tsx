import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { XamAiConfirmRow } from '../XamAiConfirmRow';

const action = { id: 'a1', title: 'Resume Spot group', change: 'Set e2e-as-asg-sf from Paused to Active' };

describe('XamAiConfirmRow', () => {
  it('shows the exact change and runs nothing until Confirm', async () => {
    const onConfirm = vi.fn().mockResolvedValue('Resumed.');
    render(<XamAiConfirmRow action={action} onConfirm={onConfirm} />);
    expect(screen.getByText('Set e2e-as-asg-sf from Paused to Active')).toBeTruthy();
    expect(onConfirm).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(screen.getByText('Resumed.')).toBeTruthy());
    expect(onConfirm).toHaveBeenCalledWith(action);
    expect(screen.queryByRole('button', { name: 'Confirm' })).toBeNull();
  });

  it('cancel changes nothing', () => {
    const onConfirm = vi.fn();
    render(<XamAiConfirmRow action={action} onConfirm={onConfirm} />);
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(onConfirm).not.toHaveBeenCalled();
    expect(screen.getByText('Cancelled. Nothing was changed.')).toBeTruthy();
  });

  it('shows a failure', async () => {
    render(<XamAiConfirmRow action={action} onConfirm={() => Promise.reject(new Error('Not changed: read-only.'))} />);
    fireEvent.click(screen.getByRole('button', { name: 'Confirm' }));
    await waitFor(() => expect(screen.getByText('Not changed: read-only.')).toBeTruthy());
  });
});
