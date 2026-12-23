import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { AddFilter } from './AddFilter';
import type { FilterDimension, FilterState } from '../../../utils/xampulse/listFilters';

afterEach(cleanup);

const host: FilterDimension = { key: 'host', label: 'Host', options: [{ value: 'i-a', label: 'app-1', detail: 'i-a', count: 40 }] };

describe('AddFilter', () => {
  it('offers Include or Exclude for a dimension, and only the values for one that is include-only', () => {
    const seen: FilterState[] = [];
    const { rerender } = render(<AddFilter dimensions={[host]} filters={{}} onChange={(f) => seen.push(f)} />);
    fireEvent.click(screen.getByRole('button', { name: /Add filter/ }));
    fireEvent.click(screen.getByRole('button', { name: /^Host/ }));
    expect(screen.getByRole('combobox', { name: 'Include or exclude' })).toBeInTheDocument();

    rerender(<AddFilter dimensions={[{ ...host, includeOnly: true }]} filters={{}} onChange={(f) => seen.push(f)} />);
    expect(screen.queryByRole('combobox', { name: 'Include or exclude' })).toBeNull();
    fireEvent.click(screen.getByRole('checkbox', { name: /app-1/ }));
    expect(seen[seen.length - 1]).toEqual({ host: { mode: 'include', values: ['i-a'] } });
  });
});
