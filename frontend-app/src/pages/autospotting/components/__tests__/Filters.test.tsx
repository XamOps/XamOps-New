import { describe, it, expect, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import Filters, { EMPTY_FILTERS, parseStateFilter } from '../Filters';
const counts = { all: 6, saving: 2, attention: 1, starting: 1, notManaged: 1, notSupported: 1, removed: 0 };
describe('Filters', () => {
  it('shows the five plain states with counts, and Removed from AWS only when there are such groups', () => {
    const { rerender } = render(<Filters values={EMPTY_FILTERS} locations={['us-east-1']} locationLabel="Region" onChange={() => undefined} counts={counts} />);
    const group = screen.getByRole('group', { name: 'State' });
    expect(Array.from(group.querySelectorAll('button')).map(b => b.textContent)).toEqual(['All 6', 'Saving 2', 'Needs attention 1', 'Starting 1', 'Not managed 1', 'Not supported 1']);
    expect(screen.getByRole('button', { name: /^All/ })).toHaveAttribute('aria-pressed', 'true');
    rerender(<Filters values={EMPTY_FILTERS} locations={[]} locationLabel="Region" onChange={() => undefined} counts={{ ...counts, removed: 2 }} />);
    expect(screen.getByRole('button', { name: /Removed from AWS 2/ })).toBeInTheDocument();
  });
  it('sets the state, region and search; no raw state and no Eligibility select', async () => {
    const onChange = vi.fn();
    render(<Filters values={EMPTY_FILTERS} locations={['eu-west-1']} locationLabel="Region" onChange={onChange} counts={counts} />);
    await userEvent.click(screen.getByRole('button', { name: /^Saving/ }));
    expect(onChange).toHaveBeenLastCalledWith({ ...EMPTY_FILTERS, state: 'saving' });
    await userEvent.selectOptions(screen.getByLabelText('Region'), 'eu-west-1');
    expect(onChange).toHaveBeenLastCalledWith({ ...EMPTY_FILTERS, region: 'eu-west-1' });
    await userEvent.type(screen.getByRole('searchbox'), 'w');
    expect(onChange).toHaveBeenLastCalledWith({ ...EMPTY_FILTERS, q: 'w' });
    expect(screen.queryByLabelText('Eligibility')).toBeNull();
    expect(screen.queryByText('LEGACY_UNCONFIRMED')).toBeNull();
  });
  it('the state URL value accepts bucket ids and ignores unknown values', () => {
    expect(parseStateFilter('saving')).toBe('saving');
    expect(parseStateFilter('removed')).toBe('removed');
    expect(parseStateFilter('FALLBACK')).toBe('');
    expect(parseStateFilter('nope')).toBe('');
    expect(parseStateFilter(null)).toBe('');
  });
});
