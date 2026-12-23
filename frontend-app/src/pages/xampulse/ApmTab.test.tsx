import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import XamPulsePage from '../XamPulsePage';
import { xampulseApi } from '../../api/xampulseApi';
import { XpApiError } from '../../api/xampulseErrors';
import { OPERATIONS_PER_PAGE, OperationTable } from './ApmTab';
import type { XpApmOperation } from '../../types/xampulse';

vi.mock('../../contexts/AuthContext', () => ({ useAuth: () => ({ hasAnyRole: () => true }) }));

afterEach(() => { cleanup(); vi.restoreAllMocks(); window.localStorage?.clear?.(); });

// Page-level demo tests get 5 s waits: they flake under a loaded full-suite run otherwise.
const WAIT = { timeout: 5000 };

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes><Route path="/xampulse/:tab" element={<XamPulsePage />} /></Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

function demoSession() {
  const map = new Map<string, string>();
  Object.defineProperty(window, 'localStorage', {
    configurable: true,
    value: {
      get length() { return map.size; }, clear: () => map.clear(), getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
      key: (i: number) => Array.from(map.keys())[i] ?? null, removeItem: (k: string) => void map.delete(k), setItem: (k: string, v: string) => void map.set(k, String(v)),
    } as Storage,
  });
  window.localStorage.setItem('xp:demo', '1');
}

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

describe('APM narrowed to some hosts (demo)', () => {
  it('shows only the services on the host picked, draws the other hosts as hosts, and says so', async () => {
    demoSession();
    renderAt('/xampulse/apm?hosts=i-demo0004');
    expect(await screen.findByText(/^Showing 1 of 4 hosts with traces: demo-api-1\./, undefined, WAIT)).toBeInTheDocument();
    const list = await screen.findByRole('table', { name: /Services with requests/ }, WAIT);
    expect(within(list).getAllByRole('row').slice(1).map((r) => within(r).getAllByRole('cell')[0].textContent)).toEqual(['orders-api', 'payments']);
    // storefront runs on the web hosts: its requests come in from them, by name; inventory-worker answers on demo-api-2.
    expect(screen.getAllByRole('button', { name: /^demo-web-1: storefront/ }).length).toBeGreaterThan(0);
    expect(screen.getAllByRole('button', { name: /^demo-api-2: / }).length).toBeGreaterThan(0);
    expect(screen.queryByRole('button', { name: /^storefront: / })).toBeNull();
    expect(screen.getByRole('button', { name: /Remove Host/ })).toBeInTheDocument();
  });

  it('shows every host by default, with the host filter offered when more than one sent traces', async () => {
    demoSession();
    renderAt('/xampulse/apm');
    const list = await screen.findByRole('table', { name: /Services with requests/ }, WAIT);
    expect(within(list).getAllByRole('row')).toHaveLength(5);
    expect(screen.queryByText(/^Showing \d+ of/)).toBeNull();
    expect(screen.getByRole('button', { name: /Add filter/ })).toBeInTheDocument();
  });

  it('on a server from before the host filter, shows every host and says so rather than numbers it did not narrow', async () => {
    demoSession();
    vi.spyOn(xampulseApi, 'apmHosts').mockRejectedValue(new XpApiError('XP_UNKNOWN', 'Not found', 404));
    const services = vi.spyOn(xampulseApi, 'apmServices');
    renderAt('/xampulse/apm?hosts=i-demo0004');
    expect(await screen.findByText(/cannot narrow APM to some hosts yet, so every host is shown/, undefined, WAIT)).toBeInTheDocument();
    const list = await screen.findByRole('table', { name: /Services with requests/ }, WAIT);
    expect(within(list).getAllByRole('row')).toHaveLength(5);
    expect(services.mock.calls[services.mock.calls.length - 1]?.[3]).toEqual([]);
    expect(screen.queryByText(/^Showing \d+ of/)).toBeNull();
  });
});
