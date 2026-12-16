import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { QueryBar } from './QueryBar';

afterEach(cleanup);

describe('QueryBar plain-English mode', () => {
  it('shows the query it will run before running it, then runs it and sets the range', () => {
    const onSubmit = vi.fn();
    const onRange = vi.fn();
    render(<QueryBar value="" onSubmit={onSubmit} onRange={onRange} />);
    fireEvent.click(screen.getByRole('button', { name: /Plain English/ }));
    const input = screen.getByLabelText('Describe the logs you want');
    fireEvent.change(input, { target: { value: 'errors from api in the last 2 hours containing timeout' } });
    expect(screen.getByText('severity:>=error service:api "timeout"')).toBeInTheDocument();
    expect(screen.getByText(/read as: errors and worse, service api, last 2 hours \(shown: 6h\)/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Search' }));
    expect(onRange).toHaveBeenCalledWith('6h');
    expect(onSubmit).toHaveBeenCalledWith('severity:>=error service:api "timeout"');
  });

  it('can hand the built query over for editing in the query language', () => {
    render(<QueryBar value="" onSubmit={() => undefined} />);
    fireEvent.click(screen.getByRole('button', { name: /Plain English/ }));
    fireEvent.change(screen.getByLabelText('Describe the logs you want'), { target: { value: 'warnings on i-0abc12345' } });
    fireEvent.click(screen.getByRole('button', { name: 'Edit as query' }));
    expect(screen.getByLabelText('Log query')).toHaveValue('severity:>=warn instance:i-0abc12345');
    expect(screen.getByRole('button', { name: /Plain English/ })).toHaveAttribute('aria-pressed', 'false');
  });
});

describe('QueryBar filter hints', () => {
  it('says from the start that filters are separated by a space, and keeps saying it while typing', () => {
    render(<QueryBar value="" onSubmit={() => undefined} />);
    const input = screen.getByLabelText('Log query');
    expect(screen.getByText(/^Separate filters with a space, e\.g\./)).toBeInTheDocument();
    expect(input).toHaveAccessibleDescription(/Separate filters with a space, e\.g\. service:nginx severity:>=warn\. Each one narrows the results/);
    expect(screen.queryByText(/to add a filter/)).not.toBeInTheDocument();
    expect(input).toHaveAttribute('placeholder', expect.stringMatching(/^Search logs, e\.g\./));
    fireEvent.change(input, { target: { value: 'service:api' } });
    expect(screen.getByText(/^Separate filters with a space/)).toBeInTheDocument();
  });

  it('leaves the hint out in plain-English mode, which explains itself', () => {
    render(<QueryBar value="" onSubmit={() => undefined} />);
    fireEvent.click(screen.getByRole('button', { name: /Plain English/ }));
    expect(screen.queryByText(/Separate filters with a space/)).not.toBeInTheDocument();
  });

  it('explains how to add a filter, and warns once the box is cleared', () => {
    render(<QueryBar value='service:api severity:ERROR "timeout"' onSubmit={() => undefined} />);
    expect(screen.getByText(/to add a filter, type a space at the end/)).toBeInTheDocument();
    expect(screen.queryByText(/Separate filters with a space/)).not.toBeInTheDocument();
    const input = screen.getByLabelText('Log query');
    fireEvent.change(input, { target: { value: '' } });
    expect(screen.getByText(/Searching now will clear all 3 filters/)).toBeInTheDocument();
    expect(input).toHaveAttribute('placeholder', expect.stringMatching(/will replace your current filters/));
  });
});
