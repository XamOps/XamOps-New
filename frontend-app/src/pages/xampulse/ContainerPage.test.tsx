import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import XamPulsePage from '../XamPulsePage';
import { memoryCell } from './ContainersTab';
import type { XpContainerRow } from '../../types/xampulse';

vi.mock('../../contexts/AuthContext', () => ({ useAuth: () => ({ hasAnyRole: () => true }) }));

// Page-level demo tests get 5 s waits: they flake under a loaded full-suite run otherwise.
const WAIT = { timeout: 5000 };

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/xampulse/containers/:instanceId/:name" element={<XamPulsePage />} />
          <Route path="/xampulse/:tab" element={<XamPulsePage />} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

function installStorage() {
  const map = new Map<string, string>();
  Object.defineProperty(window, 'localStorage', {
    configurable: true,
    value: {
      get length() { return map.size; }, clear: () => map.clear(), getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
      key: (i: number) => Array.from(map.keys())[i] ?? null, removeItem: (k: string) => void map.delete(k), setItem: (k: string, v: string) => void map.set(k, String(v)),
    } as Storage,
  });
}
beforeEach(() => { installStorage(); window.localStorage.setItem('xp:demo', '1'); });
afterEach(() => { cleanup(); window.localStorage.clear(); });

describe('Container 360 (demo)', () => {
  it('leads with the verdict, then vitals and charts, then the container\'s own logs', async () => {
    renderAt('/xampulse/containers/i-demo0005/api?xpAccount=1');
    const verdict = await screen.findByRole('region', { name: 'Container verdict' }, WAIT);
    // Each problem once: the OOM headline is the verdict, not repeated in a second finding card.
    expect(within(verdict).getAllByText(/likely an OOM kill/)).toHaveLength(1);
    expect(screen.getAllByText(/likely an OOM kill/)).toHaveLength(1);
    expect(within(verdict).getAllByRole('listitem').length).toBeGreaterThanOrEqual(2);
    expect(within(verdict).getAllByText('Next').length).toBeGreaterThanOrEqual(2);
    expect(within(verdict).getByText(/throttled periods/)).toBeInTheDocument();
    const vitals = screen.getByRole('region', { name: 'Container vitals' });
    expect(within(vitals).getByText('Memory')).toBeInTheDocument();
    expect(within(vitals).getByText('Restarts')).toBeInTheDocument();
    // The image tag keeps its case: it is an identifier, not a label.
    expect(screen.getByTitle('Image').textContent).toBe('demo/api:2.14.0');
    expect(screen.getByRole('button', { name: 'Copy full container id' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Resource usage' })).toBeInTheDocument();

    const logs = screen.getByRole('region', { name: 'Logs' });
    expect(await within(logs).findByRole('grid', { name: 'Container log lines' }, WAIT)).toBeInTheDocument();
    const sev = within(logs).getByRole('group', { name: 'Minimum severity' });
    const errorOnly = within(sev).getByRole('button', { name: /Error\+/ });
    fireEvent.click(errorOnly);
    expect(errorOnly).toHaveAttribute('aria-pressed', 'true');
    expect(within(logs).getByRole('link', { name: 'Open in Logs' }).getAttribute('href')).toContain(encodeURIComponent('severity:>=error'));
    document.querySelectorAll('button').forEach((b) => {
      const name = (b.textContent ?? '').trim() || b.getAttribute('aria-label') || b.getAttribute('title');
      expect(name, 'unnamed button on the container page').toBeTruthy();
    });
  });

  it('shows what is inside it: where its memory goes, its processes, what it talks to, and its top error patterns', async () => {
    renderAt('/xampulse/containers/i-demo0005/api?xpAccount=1');
    const mem = await screen.findByRole('region', { name: 'Where its memory goes' }, WAIT);
    expect(within(mem).getByText(/of its 2.00 GB limit/)).toBeInTheDocument();
    expect(within(mem).getByRole('table', { name: 'Java heaps in the container' })).toHaveTextContent('orders-api');
    // Java allowed a heap as big as the limit joins the diagnosis, after the OOM it explains.
    const verdict = screen.getByRole('region', { name: 'Container verdict' });
    const heap = await within(verdict).findByText(/Java may grow its heap to 100% of the container's memory limit/, {}, WAIT);
    const items = within(verdict).getAllByRole('listitem').filter((li) => li.classList.contains('xp-ct-issue'));
    expect(items[0]).toHaveTextContent(/likely an OOM kill/);
    expect(heap.closest('li')).toHaveTextContent(/limit 2.00 GB/);
    const procs = await screen.findByRole('region', { name: 'Processes inside it' }, WAIT);
    expect(within(procs).getByText('java')).toBeInTheDocument();
    const conns = await screen.findByRole('region', { name: 'Talks to and called by' }, WAIT);
    expect(within(conns).getByRole('table', { name: 'Talks to' })).toHaveTextContent('demo-orders-db');
    expect(within(conns).getByRole('table', { name: 'Called by' })).toHaveTextContent('demo-web-2');
    expect(await screen.findByRole('region', { name: 'Top error and warning patterns' }, WAIT)).toBeInTheDocument();
  }, 20_000);

  it('shows the requests it served, the threads in it and what it keeps on disk', async () => {
    renderAt('/xampulse/containers/i-demo0005/api?xpAccount=1');
    const req = await screen.findByRole('region', { name: 'Requests it served' }, WAIT);
    expect(within(req).getByRole('link', { name: 'orders-api' })).toHaveAttribute('href', expect.stringContaining('service=orders-api'));
    expect(within(req).getByRole('table', { name: 'Its busiest operations by total time' })).toHaveTextContent('POST /api/orders');
    // inventory-worker runs on this host outside any container: its requests are counted, not placed in this one.
    expect(within(req).getByText(/requests on this host have spans that name no container/)).toBeInTheDocument();
    const usage = screen.getByRole('region', { name: 'Resource usage' });
    expect(within(usage).getByRole('img', { name: /^Threads\. Threads: min \d+/ })).toBeInTheDocument();
    const disk = await screen.findByRole('region', { name: 'What it keeps on disk' }, WAIT);
    expect(within(disk).getByText('Log file', { selector: '.xp-depth-tile__label' })).toBeInTheDocument();
    expect(within(disk).getByText(/Its log grew/)).toBeInTheDocument();

    cleanup();
    renderAt('/xampulse/containers/i-demo0001/nginx?xpAccount=1');
    const quiet = await screen.findByRole('region', { name: 'Requests it served' }, WAIT);
    expect(within(quiet).getByText(/does not say which container a request ran in/)).toBeInTheDocument();
    expect(within(quiet).getByRole('link', { name: 'Open APM' })).toBeInTheDocument();
  }, 20_000);

  it('opens with Error+ selected from the containers list errors link', async () => {
    renderAt('/xampulse/containers/i-demo0005/api?xpAccount=1#errors');
    const logs = await screen.findByRole('region', { name: 'Logs' }, WAIT);
    expect(within(logs).getByRole('button', { name: /Error\+/ })).toHaveAttribute('aria-pressed', 'true');
  });
});

describe('Containers list', () => {
  it('shows the errors column and links a non-zero count to the container\'s errors', async () => {
    renderAt('/xampulse/containers');
    expect(await screen.findByRole('columnheader', { name: 'Errors 15m' }, WAIT)).toBeInTheDocument();
    const link = await screen.findByRole('link', { name: '19' }, WAIT);
    expect(link.getAttribute('href')).toMatch(/\/xampulse\/containers\/i-demo0005\/api.*#errors$/);
    expect(link.getAttribute('href')).toContain('xpAccount=1');
    expect(link.getAttribute('href')).not.toContain('accountId=');
  });

  it('leads each row with a status and filters to the containers that need attention', async () => {
    renderAt('/xampulse/containers');
    expect(await screen.findByRole('columnheader', { name: 'Status' }, WAIT)).toBeInTheDocument();
    expect(await screen.findByText('Critical', {}, WAIT)).toBeInTheDocument();
    expect(screen.getAllByText('Healthy').length).toBeGreaterThanOrEqual(2);
    expect(await screen.findByText(/1 needs attention: api on demo-api-2 \(/, undefined, WAIT)).toBeInTheDocument();
    const filter = screen.getByRole('group', { name: 'Show containers' });
    fireEvent.click(within(filter).getByRole('button', { name: /Needs attention/ }));
    const table = screen.getByRole('table');
    expect(within(table).getAllByRole('row')).toHaveLength(2); // header + the one critical container
    expect(screen.getByText('Showing 1 of 3 on this page', { exact: false })).toBeInTheDocument();
    // One page of results: no pagination controls.
    expect(screen.queryByRole('navigation', { name: 'Container pages' })).toBeNull();
  });

  it('adds Include and Exclude filters from the Add filter panel, shows them as chips and clears them', async () => {
    renderAt('/xampulse/containers');
    await screen.findByText('Critical', {}, WAIT);
    const table = screen.getByRole('table');
    const addFilter = screen.getByRole('button', { name: 'Add filter' });
    fireEvent.click(addFilter);
    const panel = screen.getByRole('dialog', { name: 'Add filter' });
    const dims = within(panel).getByRole('list', { name: 'Filter by' });
    expect(within(dims).getAllByRole('button').map((b) => b.textContent)).toEqual(['Status', 'Host', 'Image', 'Container']);
    // Status opens first, worst first, with its count on the page.
    expect(within(panel).getByRole('checkbox', { name: /Critical\s*1/ })).toBeInTheDocument();

    fireEvent.click(within(dims).getByRole('button', { name: 'Host' }));
    expect(within(panel).getByRole('textbox', { name: 'Search host values' })).toHaveFocus();
    // A host shows its name with the instance id under it, as on the Logs page.
    const host = await within(panel).findByRole('checkbox', { name: /demo-api-2\s+i-demo0005/ }, WAIT);
    fireEvent.click(host);
    expect(within(table).getAllByRole('row')).toHaveLength(2); // header + the api container on i-demo0005
    expect(within(dims).getByRole('button', { name: /Host/ })).toHaveTextContent('1');
    expect(screen.getByText('Showing 1 of 3 on this page', { exact: false })).toBeInTheDocument();
    // The status switch counts what the filters leave.
    expect(within(screen.getByRole('group', { name: 'Show containers' })).getByRole('button', { name: /All/ })).toHaveTextContent('1');

    fireEvent.change(within(panel).getByRole('combobox', { name: 'Include or exclude' }), { target: { value: 'exclude' } });
    expect(within(table).getAllByRole('row')).toHaveLength(3);
    expect(within(table).queryByRole('link', { name: 'i-demo0005' })).toBeNull();

    // The search narrows the list; Select all then picks what it shows.
    fireEvent.click(within(dims).getByRole('button', { name: 'Image' }));
    fireEvent.change(within(panel).getByRole('textbox', { name: 'Search image values' }), { target: { value: 'nginx' } });
    expect(within(panel).getAllByRole('checkbox')).toHaveLength(2); // Select all + nginx:1.27
    fireEvent.click(within(panel).getByRole('checkbox', { name: 'Select all' }));
    expect(within(table).getAllByRole('row')).toHaveLength(2); // nginx, the one row not on i-demo0005

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Add filter' })).toBeNull();
    expect(addFilter).toHaveFocus();

    const chips = screen.getByRole('list', { name: 'Active filters' });
    expect(within(chips).getByText('Host is not')).toBeInTheDocument();
    expect(within(chips).getByText('demo-api-2')).toBeInTheDocument();
    fireEvent.click(within(chips).getByRole('button', { name: 'Remove Image filter' }));
    expect(within(table).getAllByRole('row')).toHaveLength(3);
    fireEvent.click(within(chips).getByRole('button', { name: 'Clear filters' }));
    expect(within(table).getAllByRole('row')).toHaveLength(4);
    expect(screen.queryByRole('list', { name: 'Active filters' })).toBeNull();
  });

  it('says when no row on the page matches the filters and offers to clear them', async () => {
    renderAt('/xampulse/containers');
    await screen.findByText('Critical', {}, WAIT);
    fireEvent.click(screen.getByRole('button', { name: 'Add filter' }));
    const panel = screen.getByRole('dialog', { name: 'Add filter' });
    fireEvent.click(within(panel).getByRole('checkbox', { name: 'Select all' }));
    fireEvent.change(within(panel).getByRole('combobox', { name: 'Include or exclude' }), { target: { value: 'exclude' } });
    expect(screen.getByText(/No containers on this page match these filters/)).toBeInTheDocument();
    // An outside click closes the panel; the filters stay.
    fireEvent.mouseDown(document.body);
    expect(screen.queryByRole('dialog', { name: 'Add filter' })).toBeNull();
    fireEvent.click(within(screen.getByRole('table')).getByRole('button', { name: 'Clear filters' }));
    expect(within(screen.getByRole('table')).getAllByRole('row')).toHaveLength(4);
  });

  it('says "No limit" instead of a bar when the limit is the host\'s memory', () => {
    const row: XpContainerRow = { accountId: 1, instanceId: 'i-1', containerId: 'c', name: 'svc', memBytes: 1.2e9, memLimitBytes: 8.15e9, memLimitIsHost: true };
    const { container } = render(<>{memoryCell(row)}</>);
    expect(screen.getByText(/No limit · host/)).toBeInTheDocument();
    expect(container.querySelector('.xp-meter')).toBeNull();
    cleanup();
    const real = render(<>{memoryCell({ ...row, memLimitBytes: 2e9, memLimitIsHost: false })}</>);
    expect(screen.queryByText(/No limit/)).toBeNull();
    expect(real.container.querySelector('.xp-meter')).not.toBeNull();
  });
});
