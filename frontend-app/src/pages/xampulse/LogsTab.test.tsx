import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { pageKeyOf } from '../../utils/inPageNavigation';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import XamPulsePage from '../XamPulsePage';
import { templateToQuery } from '../../components/XamPulse/logs/PatternList';
import { xampulseApi } from '../../api/xampulseApi';

vi.mock('../../contexts/AuthContext', () => ({ useAuth: () => ({ hasAnyRole: () => true }) }));

// Page-level demo tests get 5 s waits: they flake under a loaded full-suite run otherwise.
const WAIT = { timeout: 5000 };

/** As the app layout (App.tsx) does: the page is keyed by its location, so a navigation that is not in-page remounts it. */
function KeyedLikeTheApp() {
  const location = useLocation();
  return <div key={pageKeyOf(location)}><XamPulsePage /></div>;
}

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes><Route path="/xampulse/:tab" element={<KeyedLikeTheApp />} /></Routes>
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

describe('Logs (demo)', () => {
  it('offers the containers of the lines under "Add filter" and filters the search by one', async () => {
    renderAt('/xampulse/logs');
    await screen.findByRole('grid', { name: 'Log lines' }, WAIT);
    const add = await screen.findByRole('button', { name: 'Add filter' }, WAIT);
    await waitFor(() => expect(add).toBeEnabled(), WAIT);
    fireEvent.click(add);
    const panel = screen.getByRole('dialog', { name: 'Add filter' });
    fireEvent.click(within(panel).getByRole('button', { name: 'Container' }));
    fireEvent.click(within(within(panel).getByRole('list', { name: 'Container values' })).getByRole('checkbox', { name: /^api\s*[\d,]+$/ }));
    expect(await screen.findByRole('button', { name: 'Remove filter container:api' }, WAIT)).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Log query' })).toHaveValue('container:api');
  }, 20_000);

  it('names the hosts under "Add filter", with the instance id below, and filters by the id', async () => {
    renderAt('/xampulse/logs');
    await screen.findByRole('grid', { name: 'Log lines' }, WAIT);
    const add = await screen.findByRole('button', { name: 'Add filter' }, WAIT);
    await waitFor(() => expect(add).toBeEnabled(), WAIT);
    fireEvent.click(add);
    const panel = screen.getByRole('dialog', { name: 'Add filter' });
    fireEvent.click(within(panel).getByRole('button', { name: 'Host' }));
    const values = within(panel).getByRole('list', { name: 'Host values' });
    const host = await within(values).findByRole('checkbox', { name: /^demo-web-1 i-demo0001\s*[\d,]+$/ }, WAIT);
    // The search finds a host by its name or its id.
    fireEvent.change(within(panel).getByRole('textbox', { name: 'Search host values' }), { target: { value: 'i-demo0001' } });
    expect(within(values).getAllByRole('checkbox')).toEqual([host]);
    fireEvent.click(host);
    await waitFor(() => expect(screen.getByRole('textbox', { name: 'Log query' })).toHaveValue('instance_id:i-demo0001'), WAIT);
  }, 20_000);

  it('sets an absolute window from the Date pane of "Add filter", and resets it', async () => {
    renderAt('/xampulse/logs');
    const add = await screen.findByRole('button', { name: 'Add filter' }, WAIT);
    await waitFor(() => expect(add).toBeEnabled(), WAIT);
    fireEvent.click(add);
    let panel = screen.getByRole('dialog', { name: 'Add filter' });
    fireEvent.click(within(panel).getByRole('button', { name: 'Date' }));
    fireEvent.change(within(panel).getByLabelText('From'), { target: { value: '2026-03-02T09:00' } });
    fireEvent.change(within(panel).getByLabelText('To'), { target: { value: '2026-03-01T09:00' } });
    fireEvent.click(within(panel).getByRole('button', { name: 'Apply' }));
    expect(within(panel).getByRole('alert')).toHaveTextContent('The end must be after the start.');
    fireEvent.change(within(panel).getByLabelText('To'), { target: { value: '2026-03-02T17:30' } });
    fireEvent.click(within(panel).getByRole('button', { name: 'Apply' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Add filter' })).not.toBeInTheDocument(), WAIT);
    await waitFor(() => expect(screen.getByRole('button', { name: 'Add filter' })).toBeEnabled(), WAIT);
    fireEvent.click(screen.getByRole('button', { name: 'Add filter' }));
    panel = screen.getByRole('dialog', { name: 'Add filter' });
    expect(within(panel).getByRole('button', { name: /Date/ })).toHaveTextContent('1');
    fireEvent.click(within(panel).getByRole('button', { name: /Date/ }));
    expect(within(panel).getByLabelText('From')).toHaveValue('2026-03-02T09:00');
    expect(within(panel).getByLabelText('To')).toHaveValue('2026-03-02T17:30');
    fireEvent.click(within(panel).getByRole('button', { name: 'Reset to last 1h' }));
    await waitFor(() => expect(screen.getByRole('button', { name: 'Add filter' })).toBeEnabled(), WAIT);
    fireEvent.click(screen.getByRole('button', { name: 'Add filter' }));
    panel = screen.getByRole('dialog', { name: 'Add filter' });
    expect(within(panel).getByRole('button', { name: 'Date' })).not.toHaveTextContent('1');
  }, 20_000);

  it('asks for every value in use, and puts "Add filter" before the Fields helpers', async () => {
    const facets = vi.spyOn(xampulseApi, 'logFacets');
    renderAt('/xampulse/logs');
    const add = await screen.findByRole('button', { name: 'Add filter' }, WAIT);
    await waitFor(() => expect(facets).toHaveBeenCalled(), WAIT);
    facets.mock.calls.forEach(([req]) => { expect(req.all).toBe(true); expect(req.topN).toBeUndefined(); });
    const fields = screen.getByText('Fields');
    expect(add.closest('.xp-row')).toBe(fields.parentElement);
    expect(add.compareDocumentPosition(fields) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    facets.mockRestore();
  }, 20_000);

  it('lists loops, failures logged as info and heavy patterns, and opens their lines', async () => {
    renderAt('/xampulse/logs');
    fireEvent.click(await screen.findByRole('button', { name: 'Noise' }, WAIT));
    const list = await screen.findByRole('list', { name: 'Loops and noise' }, WAIT);
    const items = within(list).getAllByRole('listitem');
    expect(items).toHaveLength(3);
    expect(items[0]).toHaveTextContent(/Repeats about every 3 s, still going/);
    expect(items[0]).toHaveTextContent(/% of all lines/);
    expect(within(list).getByText(/Failure logged as info/)).toBeInTheDocument();
    expect(within(list.parentElement as HTMLElement).getByRole('status')).toHaveTextContent(/% of the .* lines in this range are loops or heavy patterns/);
    // Its lines open under it, in the Noise view; the Explorer is one more click away.
    fireEvent.click(within(items[0]).getByRole('button', { name: 'Show lines' }));
    const lines = await within(items[0]).findByRole('grid', { name: 'Lines of this pattern' }, WAIT);
    expect(within(lines).getAllByRole('row').length).toBeGreaterThan(0);
    within(lines).getAllByRole('row').forEach((r) => expect(r).toHaveTextContent(/GET \/healthz/));
    expect(screen.getByRole('button', { name: 'Noise' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(items[0]).getByRole('button', { name: 'Hide lines' })).toHaveAttribute('aria-expanded', 'true');
    fireEvent.click(within(items[0]).getByRole('button', { name: 'Open in Explorer' }));
    expect(await screen.findByRole('grid', { name: 'Log lines' }, WAIT)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Explorer' })).toHaveAttribute('aria-pressed', 'true');
  }, 20_000);
});

describe('Logs views stay put inside the app layout (demo)', () => {
  it('stays on Noise (and Patterns, Archive) instead of falling back to Explorer', async () => {
    renderAt('/xampulse/logs');
    await screen.findByRole('grid', { name: 'Log lines' }, WAIT);
    const views = screen.getByRole('group', { name: 'Logs view' });
    for (const name of ['Noise', 'Patterns', 'Archive', 'Noise']) {
      fireEvent.click(within(views).getByRole('button', { name }));
      await new Promise((r) => setTimeout(r, 50)); // the URL update has happened
      expect(within(screen.getByRole('group', { name: 'Logs view' })).getByRole('button', { name })).toHaveAttribute('aria-pressed', 'true');
    }
    expect(await screen.findByRole('list', { name: 'Loops and noise' }, WAIT)).toBeInTheDocument();
  }, 20_000);
});

describe('Logs Explorer keeps its place (demo)', () => {
  it('shows the same lines at once after Patterns, Noise and Archive, without starting over', async () => {
    renderAt('/xampulse/logs');
    const grid = await screen.findByRole('grid', { name: 'Log lines' }, WAIT);
    const before = within(grid).getAllByRole('row').length;
    expect(before).toBeGreaterThan(0);
    const views = screen.getByRole('group', { name: 'Logs view' });
    for (const name of ['Patterns', 'Noise', 'Archive']) {
      fireEvent.click(within(views).getByRole('button', { name }));
      expect(screen.queryByRole('grid', { name: 'Log lines' })).toBeNull(); // kept, but hidden while another view is open
    }
    fireEvent.click(within(views).getByRole('button', { name: 'Explorer' }));
    const again = screen.getByRole('grid', { name: 'Log lines' }); // there at once: no reload, no skeleton
    expect(again).toBe(grid);
    expect(within(again).getAllByRole('row')).toHaveLength(before);
    expect(screen.queryByLabelText('Searching logs')).toBeNull();
  }, 20_000);
});

describe('a pattern opens its own lines', () => {
  it('searches for a literal part of the template, never a placeholder or a quote', () => {
    // As the server writes templates: '#' for numbers and ids.
    // Two parts, so the WARN line of a logger is not mixed with its INFO sibling that starts the same way.
    expect(templateToQuery('# #:#:#.# [NO-TENANT] [org.springframework.kafka.KafkaListenerEndpointContainer##-#-C-#] WARN  o.apache.kafka.clients.NetworkClient - [Consumer cl'))
      .toBe('"[NO-TENANT] [org.springframework.kafka.KafkaListenerEndpointContainer" "] WARN  o.apache.kafka.clients.NetworkClient - [Consumer cl"');
    expect(templateToQuery('#.#.#.# - - [#/Nov/#:#:#:# +#] "GET /healthz HTTP/#.#" # # "-" "ELB-HealthChecker/#.#"')).toBe('"GET /healthz HTTP/" "ELB-HealthChecker/"');
    expect(templateToQuery('payment <N> failed')).toBe('"payment" "failed"');
  });
});
