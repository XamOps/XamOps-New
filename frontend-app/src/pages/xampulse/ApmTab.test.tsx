import { afterEach, describe, expect, it } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { OPERATIONS_PER_PAGE, OperationTable } from './ApmTab';
import type { XpApmOperation } from '../../types/xampulse';

afterEach(cleanup);

const op = (i: number): XpApmOperation => ({
  name: `GET /item/${i}`, kind: 'SERVER', entry: true, calls: 100 - i, errors: 0, errorPct: 0, timeMs: 1000 - i, timeSharePct: 5,
});
const ops = Array.from({ length: 20 }, (_, i) => op(i + 1));
const bodyRows = () => within(screen.getByRole('table')).getAllByRole('row').slice(1);

describe('OperationTable pages', () => {
  it(`shows ${OPERATIONS_PER_PAGE} rows at a time, with Previous and Next`, () => {
    render(<OperationTable ops={ops} label="Endpoints and jobs" minutes={60} />);
    const pager = screen.getByRole('navigation', { name: 'Endpoint and job pages' });
    expect(bodyRows()).toHaveLength(OPERATIONS_PER_PAGE);
    expect(within(pager).getByRole('status')).toHaveTextContent('1–15 of 20');
    expect(within(pager).getByRole('button', { name: 'Previous' })).toBeDisabled();

    fireEvent.click(within(pager).getByRole('button', { name: 'Next' }));
    expect(bodyRows()).toHaveLength(5);
    expect(bodyRows()[0]).toHaveTextContent('GET /item/16');
    expect(within(pager).getByRole('status')).toHaveTextContent('16–20 of 20');
    expect(within(pager).getByRole('button', { name: 'Next' })).toBeDisabled();

    fireEvent.click(within(pager).getByRole('button', { name: 'Previous' }));
    expect(bodyRows()[0]).toHaveTextContent('GET /item/1');
  });

  it('labels the calls-out pager, and stays on the last page when a refresh shortens the list', () => {
    const { rerender } = render(<OperationTable out ops={ops} label="Calls out" minutes={60} />);
    fireEvent.click(within(screen.getByRole('navigation', { name: 'Calls out pages' })).getByRole('button', { name: 'Next' }));
    rerender(<OperationTable out ops={ops.slice(0, 17)} label="Calls out" minutes={60} />);
    expect(bodyRows()).toHaveLength(2);
    expect(screen.getByRole('status')).toHaveTextContent('16–17 of 17');
  });

  it('opens a call out from its name or its row, but not the folded row of the least busy', () => {
    const opened: string[] = [];
    const calls: XpApmOperation[] = [
      { ...op(1), name: 'SELECT xamops.orders', kind: 'CLIENT', entry: false, dbSystem: 'postgresql', peer: 'demo-orders-db' },
      { ...op(2), name: '448 more calls (fewest by time, together)', kind: 'CLIENT', entry: false, folded: 448 },
    ];
    render(<OperationTable out ops={calls} label="Calls out" minutes={60} onOpen={(o) => opened.push(o.name)} />);
    fireEvent.click(screen.getByRole('button', { name: 'SELECT xamops.orders' }));
    fireEvent.click(within(bodyRows()[0]).getAllByRole('cell')[1]);
    expect(opened).toEqual(['SELECT xamops.orders', 'SELECT xamops.orders']);
    expect(within(bodyRows()[1]).queryByRole('button')).toBeNull();
    fireEvent.click(within(bodyRows()[1]).getAllByRole('cell')[1]);
    expect(opened).toHaveLength(2);
  });

  it(`has no pager with ${OPERATIONS_PER_PAGE} rows or fewer`, () => {
    render(<OperationTable ops={ops.slice(0, OPERATIONS_PER_PAGE)} label="Endpoints and jobs" minutes={60} />);
    expect(bodyRows()).toHaveLength(OPERATIONS_PER_PAGE);
    expect(screen.queryByRole('navigation')).toBeNull();
  });
});
