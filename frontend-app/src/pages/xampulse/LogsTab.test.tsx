import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { pageKeyOf } from '../../utils/inPageNavigation';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import XamPulsePage from '../XamPulsePage';
import { templateToQuery } from '../../components/XamPulse/logs/PatternList';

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
  it('names the container of each line and offers it as a facet', async () => {
    renderAt('/xampulse/logs');
    const facets = await screen.findByRole('complementary', { name: 'Facets' }, WAIT);
    const container = await within(facets).findByRole('region', { name: 'Container' }, WAIT);
    expect(within(container).getByRole('button', { name: /^Include Container api, \d+ lines/ })).toBeInTheDocument();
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
