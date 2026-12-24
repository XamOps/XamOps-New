import React from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import XamPulsePage from '../XamPulsePage';
import { TopbarProvider, useTopbar } from '../../contexts/TopbarContext';
import { FleetHoneycomb } from '../../components/XamPulse/charts/Visuals';
import { Drawer, EmptyState, ErrorState } from '../../components/XamPulse/ui/ui';
import { XpApiError } from '../../api/xampulseErrors';

vi.mock('../../contexts/AuthContext', () => ({ useAuth: () => ({ hasAnyRole: () => true }) }));

/**
 * NOT RUN in the authoring environment (no node_modules, registry unreachable). Written against the real
 * Testing Library / react-router / react-query APIs. Demo mode is switched on through localStorage, which the
 * api client honours only under Vite's DEV flag (true under vitest).
 */
function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
      <QueryClientProvider client={client}>
        <MemoryRouter initialEntries={[path]}>
          <Routes>
            <Route path="/xampulse" element={<div>redirect</div>} />
            <Route path="/xampulse/hosts/:instanceId" element={<XamPulsePage />} />
            <Route path="/xampulse/:tab" element={<XamPulsePage />} />
          </Routes>
        </MemoryRouter>
      </QueryClientProvider>
  );
}


// Node's experimental localStorage shadows jsdom's and has no methods; install a working in-memory Storage.
function installStorage() {
  const map = new Map<string, string>();
  const s = {
    get length() { return map.size; },
    clear: () => map.clear(),
    getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
    key: (i: number) => Array.from(map.keys())[i] ?? null,
    removeItem: (k: string) => void map.delete(k),
    setItem: (k: string, v: string) => void map.set(k, String(v)),
  } as Storage;
  Object.defineProperty(window, 'localStorage', { configurable: true, value: s });
}
beforeEach(() => { installStorage(); window.localStorage.setItem('xp:demo', '1'); });
afterEach(() => { cleanup(); window.localStorage.clear(); });

describe('XamPulsePage in demo mode', () => {
  it('shows the DEMO banner and landmarks, and leaves section links and account choice to the sidebar', async () => {
    renderAt('/xampulse/overview');
    expect(await screen.findByText(/DEMO DATA: generated sample data/)).toBeInTheDocument();
    expect(screen.getByRole('main')).toBeInTheDocument();
    expect(screen.queryByRole('navigation', { name: 'XamPulse sections' })).not.toBeInTheDocument();
    expect(screen.queryByLabelText('AWS account')).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Skip to content' })).toBeInTheDocument();
  });

  it('puts the view controls in the app top bar with the theme switch hidden and no density switch', async () => {
    const TopbarActions: React.FC = () => <div data-testid="topbar">{useTopbar().actions}</div>;
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    render(
      <QueryClientProvider client={client}>
        <TopbarProvider>
          <TopbarActions />
          <MemoryRouter initialEntries={['/xampulse/overview']}>
            <Routes><Route path="/xampulse/:tab" element={<XamPulsePage />} /></Routes>
          </MemoryRouter>
        </TopbarProvider>
      </QueryClientProvider>
    );
    const bar = await screen.findByTestId('topbar');
    expect(await within(bar).findByRole('group', { name: 'Time range' })).toBeInTheDocument();
    expect(within(bar).queryByRole('group', { name: 'Density' })).not.toBeInTheDocument();
    expect(within(bar).queryByRole('button', { name: 'Roomy' })).not.toBeInTheDocument();
    expect(within(bar).getByRole('button', { name: 'Refresh data' })).toBeInTheDocument();
    expect(within(bar).queryByRole('group', { name: 'Theme' })).not.toBeInTheDocument();
    expect(bar.querySelector('[aria-label="Theme"]')).toHaveAttribute('hidden');
  });

  it('renders Mission Control with the narrative and a health score', async () => {
    renderAt('/xampulse/overview');
    expect(await screen.findByText('74 / 100')).toBeInTheDocument();
    expect(screen.getByText(/^Current estate health/)).toBeInTheDocument();
  });

  it('every tab leaves its title to the top bar and has no unlabeled buttons or inputs', async () => {
    for (const tab of ['overview', 'infrastructure', 'hosts', 'containers', 'apm', 'logs', 'metrics', 'alerts', 'insights', 'setup']) {
      const { unmount } = renderAt(`/xampulse/${tab}`);
      await waitFor(() => expect(document.querySelector('.xp-pagehead'), `intro row on ${tab}`).not.toBeNull(), { timeout: 5000 });
      // The app's top bar renders the section name as the page's h1, so the page adds no heading of its own.
      expect(screen.queryByRole('heading', { level: 1 }), `in-page title on ${tab}`).toBeNull();
      document.querySelectorAll('button').forEach((b) => {
        const name = (b.textContent ?? '').trim() || b.getAttribute('aria-label') || b.getAttribute('title');
        expect(name, `unnamed button on ${tab}`).toBeTruthy();
      });
      document.querySelectorAll('input:not([type="hidden"]), select, textarea').forEach((el) => {
        const id = el.getAttribute('id');
        const labelled = el.getAttribute('aria-label') || el.closest('label') || (id && document.querySelector(`label[for="${id}"]`));
        expect(labelled, `unlabelled control #${id ?? '?'} on ${tab}`).toBeTruthy();
      });
      unmount();
    }
  }, 30_000);

  it('opens the Host 360 page from the hosts table with the throttle check on top', async () => {
    renderAt('/xampulse/hosts');
    const hostLink = await screen.findByRole('link', { name: 'demo-api-2' }, { timeout: 5000 });
    fireEvent.click(hostLink);
    expect(await screen.findByRole('heading', { level: 1, name: 'demo-api-2' }, { timeout: 5000 })).toBeInTheDocument();
    const radar = await screen.findByRole('region', { name: /What can throttle this host/ }, { timeout: 5000 });
    // The critical finding is announced; the measured evidence is shown with it.
    const alert = await within(radar).findByRole('alert', {}, { timeout: 5000 });
    expect(alert).toHaveTextContent(/stalled on memory/);
    expect(alert).toHaveTextContent(/stalled share: 12%/);
    expect(within(radar).getByRole('list', { name: 'Limit checks' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'All hosts' })).toBeInTheDocument();
  }, 15_000);

  it('shows disk space: the fleet in numbers and bars, each host\'s size and status, and a host\'s filesystems', async () => {
    renderAt('/xampulse/hosts');
    const fleet = await screen.findByRole('region', { name: /Disk space/ }, { timeout: 5000 }).catch(() => null)
      ?? (await screen.findByText('Servers by status', {}, { timeout: 5000 })).closest('section') as HTMLElement;
    const byStatus = within(fleet).getByRole('list', { name: 'Servers by disk status' });
    const count = (label: string) => within(byStatus).getAllByRole('listitem').find((li) => li.textContent?.includes(label))?.textContent?.match(/(\d+)$/)?.[1];
    expect(count('Fully utilized')).toBe('1');
    expect(count('Filling up')).toBe('1');
    expect(count('Under-utilized')).toBe('2');
    expect(count('Healthy')).toBe('8');
    expect(within(fleet).getByText(/^\d+% used · .+ unused$/)).toBeInTheDocument();
    expect(within(fleet).getByRole('img', { name: /^Fleet disk space: .+ used of .+$/ })).toBeInTheDocument();
    const toLook = within(fleet).getByRole('list', { name: 'Hosts that need a look' });
    expect(within(toLook).getByRole('link', { name: 'demo-search-1' })).toBeInTheDocument(); // fully utilized
    expect(within(fleet).getByText('and 1 more: see the Disk column below')).toBeInTheDocument();

    const table = screen.getByRole('table', { name: /Hosts, with account/ });
    const rowOf = (name: string) => within(table).getAllByRole('row').find((r) => r.textContent?.includes(name))!;
    expect(rowOf('demo-db-1')).toHaveTextContent('Filling up');
    expect(rowOf('demo-db-1')).toHaveTextContent(/\d+(\.\d+)? GB of \d+(\.\d+)? GB/);
    expect(rowOf('demo-cache-1')).toHaveTextContent('Under-utilized');
    expect(rowOf('demo-web-1')).not.toHaveTextContent(/Fully utilized|Filling up|Under-utilized/); // healthy: size, no label

    cleanup();
    renderAt('/xampulse/hosts/i-demo0016#storage');
    const disks = await screen.findByRole('list', { name: 'Filesystems, with their size and use' }, { timeout: 5000 });
    const rows = within(disks).getAllByRole('listitem');
    expect(rows[0]).toHaveTextContent('/');
    expect(rows[1]).toHaveTextContent('/var');
    expect(rows[1]).toHaveTextContent('Fully utilized');
    expect(rows[1]).toHaveTextContent(/93% in use/);
    expect(within(rows[1]).getByRole('img', { name: /\/var: .+ used of .+, 93% in use/ })).toBeInTheDocument();
    expect(screen.getByText('Space used')).toBeInTheDocument();
  }, 20_000);

  it('shows how fast the disks answer on Storage, and network health and connections on Network', async () => {
    renderAt('/xampulse/hosts/i-demo0006#storage');
    const perf = await screen.findByRole('region', { name: 'Disk latency and load' }, { timeout: 5000 });
    const rows = within(within(perf).getByRole('table')).getAllByRole('row');
    expect(rows.map((r) => r.querySelector('td')?.textContent ?? '')).toEqual(['', 'nvme0n1', 'nvme1n1']);
    // The data volume PostgreSQL writes to is the busiest, so it is the one charted.
    expect(within(rows[2]).getByRole('button', { name: 'nvme1n1' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(perf).getByText('Time per operation, nvme1n1')).toBeInTheDocument();

    cleanup();
    renderAt('/xampulse/hosts/i-demo0005#network');
    const net = await screen.findByRole('region', { name: 'Network health' }, { timeout: 5000 });
    const refused = within(net).getByText('Connections refused', { selector: '.xp-depth-tile__label' }).closest('.xp-depth-tile');
    expect(refused).toHaveAttribute('data-tone', 'warn');
    expect(refused).toHaveTextContent('because the accept queue was full');
    const conns = await screen.findByRole('region', { name: 'Talks to and called by' }, { timeout: 5000 });
    expect(within(conns).getByRole('table', { name: 'Talks to' })).toHaveTextContent('demo-orders-db');
    expect(within(conns).getByRole('table', { name: 'Called by' })).toHaveTextContent('demo-web-2');
    expect(within(within(conns).getByRole('table', { name: 'Called by' })).getByRole('link', { name: 'demo-web-2' })).toHaveAttribute('href', expect.stringContaining('/xampulse/hosts/i-demo0002'));
  }, 20_000);

  it('shows swapping on Memory, and the price split over the containers on AWS', async () => {
    renderAt('/xampulse/hosts/i-demo0005#memory');
    const swap = (await screen.findByRole('heading', { name: 'Swap activity' }, { timeout: 5000 })).closest('section') as HTMLElement;
    expect(within(swap).getByRole('img', { name: /Read back from swap: min/ })).toBeInTheDocument();
    expect(within(swap).getByRole('img', { name: /Written to swap: min/ })).toBeInTheDocument();

    cleanup();
    renderAt('/xampulse/hosts/i-demo0005#aws');
    const costs = await screen.findByRole('region', { name: 'Cost per container' }, { timeout: 5000 });
    const rows = within(within(costs).getByRole('table')).getAllByRole('row');
    expect(within(rows[1]).getByRole('link', { name: 'api' })).toHaveAttribute('href', expect.stringContaining('/xampulse/containers/i-demo0005/api'));
    expect(rows[2]).toHaveTextContent('Host programs and unused capacity');
    expect(within(costs).getByText(/for CPU and .* for memory at OpenCost's default rates/)).toBeInTheDocument();
  }, 20_000);

  it("charts the host's own log activity on Logs & events, errors and warnings below the line, and opens the same lines in Logs", async () => {
    renderAt('/xampulse/hosts/i-demo0005#activity');
    const card = await screen.findByRole('region', { name: 'Log activity' }, { timeout: 5000 });
    const chart = await within(card).findByRole('img', { name: /^Log activity: \S+ lines, \S+ errors and \S+ warnings; at most \S+ lines in one interval$/ }, { timeout: 5000 });
    expect(chart.querySelector('rect[fill="var(--xp-fill-volume)"]')).not.toBeNull();
    expect(chart.querySelector('rect[fill="var(--xp-fill-crit)"], rect[fill="var(--xp-fill-warn)"]')).not.toBeNull();
    expect(within(card).getByText('error').closest('.xp-legend__item')).toHaveTextContent(/^error \S+$/);
    expect(within(card).getByRole('link', { name: 'Open in Logs' })).toHaveAttribute('href', expect.stringContaining(`q=${encodeURIComponent('instance:i-demo0005')}`));
    // The recent errors and events still follow it.
    expect(screen.getByRole('heading', { name: 'Recent errors' })).toBeInTheDocument();
  }, 20_000);

  it('opens Host 360 from the deep link, switches sections by click and arrow keys, and labels every control', async () => {
    renderAt('/xampulse/hosts/i-demo0006');
    expect(await screen.findByRole('heading', { level: 1, name: 'demo-db-1' })).toBeInTheDocument();
    const tabs = screen.getByRole('tablist', { name: 'Host sections' });
    const overview = within(tabs).getByRole('tab', { name: 'Overview' });
    expect(overview).toHaveAttribute('aria-selected', 'true');
    fireEvent.click(within(tabs).getByRole('tab', { name: 'CPU' }));
    expect(await screen.findByText('CPU per core')).toBeInTheDocument();
    fireEvent.keyDown(within(tabs).getByRole('tab', { name: 'CPU' }), { key: 'ArrowRight' });
    expect(within(tabs).getByRole('tab', { name: 'Memory' })).toHaveAttribute('aria-selected', 'true');
    expect(await screen.findByText('Memory pressure')).toBeInTheDocument();
    document.querySelectorAll('button').forEach((b) => {
      const name = (b.textContent ?? '').trim() || b.getAttribute('aria-label') || b.getAttribute('title');
      expect(name, 'unnamed button on the host page').toBeTruthy();
    });
  });

  it('explains a CPU peak: what grew against the hour before, with the container it runs in', async () => {
    renderAt('/xampulse/hosts/i-demo0005');
    expect(await screen.findByRole('heading', { level: 1, name: 'demo-api-2' })).toBeInTheDocument();
    const cpu = (await screen.findByRole('heading', { name: 'CPU' })).closest('section') as HTMLElement;
    fireEvent.click(within(cpu).getByRole('button', { name: /Explain the peak/ }));
    const drawer = await screen.findByRole('dialog', { name: 'Explain the CPU peak' });
    expect(await within(drawer).findByText(/^CPU reached/, undefined, { timeout: 5000 })).toHaveTextContent(/^CPU reached [\d.]+% \(usually [\d.]+%\)\. The biggest change: java in api went from/);
    const grew = within(drawer).getByRole('table', { name: /used more than usual/ });
    const java = within(grew).getAllByRole('row').find((row) => /Process java/.test(row.textContent ?? '')) as HTMLElement;
    expect(within(java).getByRole('link', { name: 'Container api' })).toHaveAttribute('href', expect.stringContaining('/xampulse/containers/i-demo0005/api'));
    expect(within(grew).getByText('% of one CPU')).toBeInTheDocument(); // the api container too
    fireEvent.click(within(drawer).getByRole('button', { name: 'Close panel' }));
    expect(screen.queryByRole('dialog', { name: 'Explain the CPU peak' })).not.toBeInTheDocument();
  }, 20_000);

  it('shows where each top process runs and what it usually uses', async () => {
    renderAt('/xampulse/hosts/i-demo0005#processes');
    const table = await screen.findByRole('table', { name: 'Top processes by CPU' });
    expect(within(table).getByRole('columnheader', { name: 'Usually' })).toBeInTheDocument();
    const java = within(table).getAllByRole('row').find((row) => /^java/.test(row.textContent ?? '')) as HTMLElement;
    expect(within(java).getByRole('link', { name: 'api' })).toBeInTheDocument();
    const sshd = within(table).getAllByRole('row').find((row) => /^sshd/.test(row.textContent ?? '')) as HTMLElement;
    expect(sshd).toHaveTextContent('ssh.service');
  }, 20_000);

  it('APM: lists services, opens one, and follows a failed request through every service it touched', async () => {
    renderAt('/xampulse/apm');
    const services = await screen.findByRole('table', { name: /Services with requests/ }, { timeout: 5000 });
    expect(within(services).getAllByRole('row').map((r) => r.textContent ?? '').join('\n')).toMatch(/orders-api[\s\S]*payments/);
    // The map in words (shown when the drawing cannot be made, as in jsdom; for screen readers always).
    expect(within(screen.getByRole('list', { name: 'Calls seen between services' })).getByText(/^storefront → orders-api: /)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /^storefront: / }));
    const selectedService = screen.getByRole('region', { name: 'Selected: storefront' });
    expect(within(selectedService).getByRole('link', { name: /View network traffic/ })).toHaveAttribute('href', expect.stringMatching(/view=layers.*traffic=storefront.*trafficAccount=1/));
    fireEvent.click(within(selectedService).getByRole('button', { name: 'Clear selection' }));
    fireEvent.click(within(services).getByRole('button', { name: 'payments' }));
    expect(await screen.findByRole('heading', { level: 1, name: 'payments' })).toBeInTheDocument();
    expect(within(await screen.findByRole('table', { name: /Endpoints and jobs/ })).getByText('POST /charge')).toBeInTheDocument();
    expect(within(screen.getByRole('table', { name: /Calls this service made/ })).getByText(/api\.stripe\.com/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Failed' }));
    const failed = await screen.findByRole('table', { name: 'Failed requests, newest first' });
    expect(within(failed).getAllByText(/^502 ApiConnectionException$/).length).toBeGreaterThan(0);
    fireEvent.click(within(failed).getAllByRole('button', { name: 'POST /charge' })[0]);
    const drawer = await screen.findByRole('dialog', { name: 'Trace' });
    const tree = await within(drawer).findByRole('tree', { name: /Spans of this trace/ }, { timeout: 5000 });
    const items = within(tree).getAllByRole('treeitem');
    expect(items[0]).toHaveTextContent('GET /checkout');
    expect(items.some((i) => /POST \/charge/.test(i.textContent ?? '') && i.getAttribute('aria-level') === '5')).toBe(true);
    // The first failed span is selected: its error says what failed.
    expect(within(drawer).getByRole('alert')).toHaveTextContent(/^Failed: com\.demo\.orders\.PaymentFailedException|^Failed/);
    expect(within(drawer).getByRole('link', { name: 'Logs with this trace id' })).toHaveAttribute('href', expect.stringContaining('trace_id%3Adec0de'));
    // One click to the server and its logs at that minute, which needs no trace id in the logs.
    expect(within(drawer).getByRole('link', { name: 'Server at that time' })).toHaveAttribute('href', expect.stringMatching(/\/xampulse\/hosts\/i-demo\d+.*from=.*to=/));
    const logsThen = within(drawer).getByRole('link', { name: /^Logs (of .+|on that server) then$/ }).getAttribute('href') ?? '';
    expect(logsThen).toMatch(/^\/xampulse\/logs\?/);
    expect(logsThen).toMatch(/[?&]q=(container|instance)%3A/);
    expect(logsThen).toMatch(/[?&]from=/);
    fireEvent.click(within(drawer).getByRole('button', { name: 'Close panel' }));
    expect(screen.queryByRole('dialog', { name: 'Trace' })).not.toBeInTheDocument();
  }, 20_000);

  it('APM: a service page compares with the same hours yesterday and marks what changed where it runs', async () => {
    renderAt('/xampulse/apm?service=storefront&serviceAccount=1');
    const endpoints = await screen.findByRole('table', { name: /Endpoints and jobs/ }, { timeout: 5000 });
    expect(within(endpoints).getByRole('columnheader', { name: 'vs yesterday' })).toBeInTheDocument();
    expect(screen.getByText('Changed most against the same hours yesterday:')).toBeInTheDocument();
    expect(screen.getByText('GET /checkout fails more: 0.8% → 3.2% of requests')).toBeInTheDocument();
    expect(screen.getByText(/^GET \/checkout is 50% slower \(p95 /)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'vs last week' }));
    expect(await screen.findByRole('columnheader', { name: 'vs last week' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'No comparison' }));
    await waitFor(() => expect(screen.queryByRole('columnheader', { name: /^vs / })).toBeNull());

    cleanup();
    renderAt('/xampulse/apm?service=orders-api&serviceAccount=1');
    const list = await screen.findByRole('list', { name: 'Changes, newest first' }, { timeout: 5000 });
    // A rolling deploy: once on each of its two servers.
    expect(within(list).getAllByText('Container api deployed demo/api:2.14.0')).toHaveLength(2);
    expect(within(list).queryByText(/Container worker/)).toBeNull(); // the neighbouring container's changes are not this service's
    expect(screen.getByText('What changed where it runs')).toBeInTheDocument();
  }, 20_000);

  it('APM: a service page ranks its slowest endpoints against the p95 alert that watches it, and draws no line without one', async () => {
    renderAt('/xampulse/apm?service=storefront&serviceAccount=1');
    const slow = await screen.findByRole('table', { name: 'Slowest endpoints of this service by p95, slowest first, against the p95 alert at 1 s' }, { timeout: 5000 });
    const rows = within(slow).getAllByRole('row').slice(1);
    expect(rows.map((r) => within(r).getByRole('button').textContent)).toEqual(['GET /checkout', 'GET /products/{id}', 'GET /']);
    expect(within(rows[0]).getByText('3.30 s')).toHaveAttribute('data-status', 'critical');
    expect(within(rows[1]).getByText('120 ms')).not.toHaveAttribute('data-status');
    expect(within(slow).getByText('p95 alert 1 s')).toBeInTheDocument();
    expect(screen.getByText("p95 of each endpoint with at least 5 requests in the range · the red dashes are the service's p95 alert, 1 s")).toBeInTheDocument();
    fireEvent.click(within(rows[0]).getByRole('button', { name: 'GET /checkout' }));
    expect(await screen.findByRole('dialog', { name: 'Endpoint GET /checkout' }, { timeout: 5000 })).toBeInTheDocument();

    cleanup();
    renderAt('/xampulse/apm?service=orders-api&serviceAccount=1');
    expect(await screen.findByText('p95 of each endpoint with at least 5 requests in the range · no p95 alert watches this service, so no line is drawn', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.queryByText(/^p95 alert /)).toBeNull();
  }, 20_000);

  it('APM: an endpoint opens a drawer with what its errors are, related logs, where it ran and its requests', async () => {
    renderAt('/xampulse/apm?service=payments&serviceAccount=1');
    const endpoints = await screen.findByRole('table', { name: /Endpoints and jobs/ }, { timeout: 5000 });
    fireEvent.click(within(endpoints).getByRole('button', { name: 'POST /charge' }));

    let drawer = await screen.findByRole('dialog', { name: 'Endpoint POST /charge' });
    expect(await within(drawer).findByText(/^\d[\d.,]*k? of [\d.,]+k? failed \(3\.9%\), mostly 502 ApiConnectionException; p95 .+ vs yesterday; last failure /, {},
      { timeout: 5000 })).toBeInTheDocument();
    const failures = within(drawer).getByRole('list', { name: 'Failures, grouped by what they say' });
    expect(within(failures).getByText('Read timed out after # ms')).toBeInTheDocument();
    expect(within(failures).getByText(/\(100% of failures\) · i-demo0004 · first /)).toBeInTheDocument();
    // The demo app writes no trace ids into its logs: the drawer says so instead of showing nothing.
    expect(await within(drawer).findByText(/None of these requests' trace ids appear in the logs/, {}, { timeout: 5000 })).toBeInTheDocument();
    expect(within(drawer).getByRole('heading', { name: 'Warnings and errors from the host it ran on' })).toBeInTheDocument();
    expect(within(within(drawer).getByRole('table', { name: /Hosts and containers/ })).getByRole('link', { name: 'i-demo0004' })).toBeInTheDocument();
    expect(within(drawer).getAllByRole('button', { name: 'POST /charge' }).length).toBeGreaterThan(0); // the latest failed requests

    // A request opens its trace over the page; closing it brings the endpoint back.
    fireEvent.click(within(failures).getByRole('button', { name: 'The latest one' }));
    expect(await screen.findByRole('dialog', { name: 'Trace' })).toBeInTheDocument();
    expect(screen.queryByRole('dialog', { name: 'Endpoint POST /charge' })).toBeNull();
    fireEvent.click(within(screen.getByRole('dialog', { name: 'Trace' })).getByRole('button', { name: 'Close panel' }));
    drawer = await screen.findByRole('dialog', { name: 'Endpoint POST /charge' });
    fireEvent.click(within(drawer).getByRole('button', { name: 'Close panel' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Endpoint POST /charge' })).toBeNull());
  }, 20_000);

  it('APM: a call out opens a drawer with what it sent, which endpoints make it and why it failed', async () => {
    renderAt('/xampulse/apm?service=payments&serviceAccount=1');
    const calls = await screen.findByRole('table', { name: /Calls this service made/ }, { timeout: 5000 });
    fireEvent.click(within(calls).getByRole('button', { name: 'POST' }));

    let drawer = await screen.findByRole('dialog', { name: 'Call POST to api.stripe.com' });
    expect(await within(drawer).findByText(/^\d[\d.,]*k? of [\d.,]+k? failed \(3\.9%\), mostly Read timed out; p95 /, {}, { timeout: 5000 })).toBeInTheDocument();
    expect(within(drawer).getByText('/v1/charges')).toBeInTheDocument();
    const callers = within(drawer).getByRole('table', { name: /Endpoints and jobs this call was made in/ });
    expect(within(callers).getByText('100%')).toBeInTheDocument();
    expect(within(drawer).getByRole('heading', { name: 'Where it was called from' })).toBeInTheDocument();
    expect(within(within(drawer).getByRole('list', { name: 'Failures, grouped by what they say' })).getByText('Read timed out')).toBeInTheDocument();
    expect(within(drawer).getByRole('columnheader', { name: 'Call' })).toBeInTheDocument();

    // The endpoint that makes the call opens in the drawer in its place.
    fireEvent.click(within(callers).getByRole('button', { name: 'POST /charge' }));
    drawer = await screen.findByRole('dialog', { name: 'Endpoint POST /charge' });
    expect(screen.queryByRole('dialog', { name: 'Call POST to api.stripe.com' })).toBeNull();
    fireEvent.click(within(drawer).getByRole('button', { name: 'Close panel' }));
    await waitFor(() => expect(screen.queryByRole('dialog', { name: 'Endpoint POST /charge' })).toBeNull());

    // A database call: its statement, as the tracer recorded it.
    cleanup();
    renderAt('/xampulse/apm?service=orders-api&serviceAccount=1&op=INSERT+xamops.orders&opKind=CLIENT&opDb=postgresql&opPeer=demo-orders-db');
    drawer = await screen.findByRole('dialog', { name: 'Call INSERT xamops.orders to postgresql on demo-orders-db' }, { timeout: 5000 });
    expect(await within(drawer).findByText('INSERT INTO orders (customer_id, total, status) VALUES (?, ?, ?)', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(within(drawer).getByText(/^No failures in [\d.,]+k? calls; p95 /)).toBeInTheDocument();
  }, 20_000);

  it('APM: an AWS service opens like any outside host, region by region, with why calls failed', async () => {
    renderAt('/xampulse/apm');
    fireEvent.click(await screen.findByRole('button', { name: /^AWS APIs \(2 services\): / }, { timeout: 5000 }));
    const panel = await screen.findByRole('region', { name: 'Selected: AWS APIs (2 services)' });
    fireEvent.click(within(panel).getByRole('button', { name: 'sqs \u00b7 2 regions' }));
    const table = await within(panel).findByRole('table', { name: 'Requests made, endpoint by endpoint, failed first' }, { timeout: 5000 });
    const rows = within(table).getAllByRole('row').slice(1);
    expect(rows[0]).toHaveTextContent('sqs.eu-west-1.amazonaws.com');
    expect(rows[0]).toHaveTextContent(/failed \(403\)/);
    expect(rows[0]).toHaveTextContent(/not authorized to perform sqs:SendMessage/);
    expect(within(rows[0]).getByRole('button', { name: 'A failed one' })).toBeInTheDocument();
    expect(within(rows[0]).getByRole('link', { name: "orders-api's logs then" })).toHaveAttribute('href', expect.stringMatching(/q=container%3Aorders-api/));
    expect(rows[1]).toHaveTextContent('sqs.us-east-1.amazonaws.com');
    expect(within(panel).getByRole('heading', { name: 'What was asked of AWS sqs, endpoint by endpoint' })).toBeInTheDocument();
  }, 20_000);

  it('APM: an outside card says what was called on it and opens a failed example', async () => {
    renderAt('/xampulse/apm');
    const stripe = await screen.findByRole('button', { name: /^api\.stripe\.com: / }, { timeout: 5000 });
    fireEvent.click(stripe);
    expect(stripe).toHaveAccessibleName(/^api\.stripe\.com: 2 addresses · /); // named from DNS, reached at two IPs
    const panel = await screen.findByRole('region', { name: 'Selected: api.stripe.com' });
    expect(panel).toHaveTextContent('Remote API (named from the DNS lookups on its callers\' hosts)');
    expect(within(panel).getByRole('heading', { name: 'Reached at' })).toBeInTheDocument();
    expect(within(panel).getByText('192.0.2.10')).toBeInTheDocument();
    const table = await within(panel).findByRole('table', { name: 'Requests made to this address, most first' }, { timeout: 5000 });
    const row = within(table).getAllByRole('row')[1];
    expect(row).toHaveTextContent('payments');
    expect(row).toHaveTextContent('POST /v1/charges');
    expect(row).toHaveTextContent(/failed \(200, 504\)/);
    expect(within(row).getByRole('link', { name: "payments's logs then" })).toHaveAttribute('href', expect.stringContaining('container%3Apayments'));
    fireEvent.click(within(row).getByRole('button', { name: 'A failed one' }));
    expect(await screen.findByRole('dialog', { name: 'Trace' })).toBeInTheDocument();
  }, 20_000);

  it('never shows a limit check it could not measure as healthy', async () => {
    renderAt('/xampulse/hosts/i-demo0006');
    const checks = await screen.findByRole('list', { name: 'Limit checks' });
    const ebs = within(checks).getByText('EBS volume and instance limits').closest('li') as HTMLElement;
    expect(ebs).toHaveTextContent(/not measured here/);
    expect(ebs.className).toContain('xp-radar__signal--nodata');
    expect(screen.getByText(/not measurable here: why/)).toBeInTheDocument();
  });

  it('sends an invalid tab back to Mission Control', async () => {
    renderAt('/xampulse/traces');
    expect(await screen.findByText(/DEMO DATA/)).toBeInTheDocument();
  });

  it('filters logs when a value is picked under "Add filter", and keeps the other values listed', async () => {
    renderAt('/xampulse/logs');
    const add = await screen.findByRole('button', { name: 'Add filter' });
    await waitFor(() => expect(add).toBeEnabled());
    fireEvent.click(add);
    fireEvent.click(within(screen.getByRole('dialog', { name: 'Add filter' })).getByRole('button', { name: 'Service' }));
    const values = () => within(screen.getByRole('list', { name: 'Service values' })).getAllByRole('checkbox');
    const before = values().length;
    fireEvent.click(within(screen.getByRole('list', { name: 'Service values' })).getByRole('checkbox', { name: /^nginx\s*[\d,]+$/ }));
    expect(await screen.findByRole('button', { name: 'Remove filter service:nginx' })).toBeInTheDocument();
    expect(values()).toHaveLength(before);
  });

  it('shows the archive cost estimate before anything is run', async () => {
    renderAt('/xampulse/logs');
    fireEvent.click(await screen.findByRole('button', { name: 'Archive' }));
    fireEvent.click(await screen.findByRole('button', { name: /Estimate cost/ }));
    expect(await screen.findByText(/would cost about/)).toHaveTextContent(/\$0\.07/);
    expect(screen.getByRole('button', { name: 'Run archive search' })).toBeDisabled();
  });

  it('Setup shows the trust panel on the Trust section', async () => {
    renderAt('/xampulse/setup');
    fireEvent.click(await screen.findByRole('button', { name: 'Trust' }));
    expect(await screen.findByText('Your data, your rules')).toBeInTheDocument();
  });

  it('Setup turns automatic application tracing off and on again from Sources', async () => {
    renderAt('/xampulse/setup?view=sources');
    const box = await screen.findByRole('checkbox', { name: /Trace apps automatically \(eBPF\)/ }, { timeout: 5000 });
    expect(box).toBeChecked();
    expect(screen.getByText(/Request and response\s+bodies are never read into XamPulse/)).toBeInTheDocument();
    fireEvent.click(box);
    await vi.waitFor(() => expect(screen.getByRole('checkbox', { name: /Trace apps automatically/ })).not.toBeChecked(), { timeout: 5000 });
    fireEvent.click(screen.getByRole('checkbox', { name: /Trace apps automatically/ }));
    await vi.waitFor(() => expect(screen.getByRole('checkbox', { name: /Trace apps automatically/ })).toBeChecked(), { timeout: 5000 });
  });

  it('Setup turns connected traces on and off, and only while application tracing is on', async () => {
    renderAt('/xampulse/setup?view=sources');
    const headers = await screen.findByRole('checkbox', { name: /Connect traces across services/ }, { timeout: 5000 });
    expect(headers).not.toBeChecked();
    expect(screen.getByText(/adds a standard W3C/)).toBeInTheDocument();
    const box = () => screen.getByRole('checkbox', { name: /Connect traces across services/ });
    // Each change is waited for until it is saved (the box is enabled again), not just shown.
    fireEvent.click(headers);
    await vi.waitFor(() => { expect(box()).toBeChecked(); expect(box()).toBeEnabled(); }, { timeout: 5000 });
    fireEvent.click(screen.getByRole('checkbox', { name: /Trace apps automatically/ }));
    expect(await screen.findByText('Turn on application tracing first.', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(box()).toBeDisabled();
    expect(box()).not.toBeChecked();
    // Back as the demo started, for the tests that follow.
    fireEvent.click(screen.getByRole('checkbox', { name: /Trace apps automatically/ }));
    await vi.waitFor(() => { expect(box()).toBeEnabled(); expect(box()).toBeChecked(); }, { timeout: 5000 });
    fireEvent.click(box());
    await vi.waitFor(() => { expect(box()).not.toBeChecked(); expect(box()).toBeEnabled(); }, { timeout: 5000 });
  });

  it('Setup shows whether application tracing runs on each server, and APM says how many are traced', async () => {
    renderAt('/xampulse/setup?view=agents');
    const db = (await screen.findByText('demo-db-1', {}, { timeout: 5000 })).closest('tr') as HTMLElement;
    expect(within(db).getByText('not supported')).toBeInTheDocument();
    expect(within(db).getByText(/kernel 4\.14\.336 has no BTF/)).toBeInTheDocument();
    const web = screen.getByText('demo-web-1').closest('tr') as HTMLElement;
    expect(within(web).getByText('running')).toBeInTheDocument();
    cleanup();

    renderAt('/xampulse/apm');
    expect(await screen.findByText('Application tracing runs on 11 of 12 servers.', {}, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.getByText(/demo-db-1 \(i-demo0006\): not supported, kernel 4\.14\.336 has no BTF/)).toBeInTheDocument();
  });

  it('Alerts shows a predefined incident and can acknowledge then unacknowledge', async () => {
    renderAt('/xampulse/alerts?view=incidents');
    const title = await screen.findByText('Memory usage spike on demo-api-2', {}, { timeout: 5000 });
    expect(title.closest('section')).toHaveTextContent('XamPulse predefined');
    expect(screen.queryByText(/OutOfMemoryError|log error/i)).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Acknowledge' }));
    expect(await screen.findByRole('button', { name: 'Unacknowledge' }, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Acknowledge' })).not.toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Unacknowledge' }));
    expect(await screen.findByRole('button', { name: 'Acknowledge' }, { timeout: 5000 })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Unacknowledge' })).not.toBeInTheDocument();
  }, 15_000);

  it('Alerts lists the built-in alerts in Rules, where a threshold, on/off and email can be changed and reset', async () => {
    renderAt('/xampulse/alerts?view=rules');
    const builtIn = await screen.findByRole('table', { name: /Built-in alerts/ }, { timeout: 5000 });
    const row = (title: string) => within(builtIn).getAllByRole('row').find((r) => r.textContent?.includes(title))!;
    expect(within(builtIn).getAllByRole('row')).toHaveLength(21); // header + 20
    expect(row('Spot interruption or scheduled maintenance')).toHaveTextContent('opens an incident at once');
    expect(row('Load above core count')).toHaveTextContent('1-minute load above 1.5 times the CPU cores');
    expect(within(row('Sustained resource pressure')).queryByRole('spinbutton')).toBeNull(); // no threshold to set
    expect(row('High CPU usage')).toHaveTextContent('CPU busy above 90% (5-minute average)');
    expect(row('Container down')).toHaveTextContent('opens an incident at once');

    const cpu = within(row('High CPU usage')).getByRole('spinbutton', { name: 'High CPU usage threshold in %' });
    fireEvent.change(cpu, { target: { value: '100' } });
    expect(within(row('High CPU usage')).getByRole('alert')).toHaveTextContent('50–99 %'); // out of range: no Save
    expect(within(row('High CPU usage')).queryByRole('button', { name: 'Save' })).toBeNull();
    fireEvent.change(cpu, { target: { value: '80' } });
    fireEvent.click(within(row('High CPU usage')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(row('High CPU usage')).toHaveTextContent('CPU busy above 80%'), { timeout: 5000 });
    expect(row('High CPU usage')).toHaveTextContent('changed');

    const email = within(row('Disk storage pressure')).getByRole('switch', { name: 'Email for Disk storage pressure' });
    expect(email).toHaveAttribute('aria-checked', 'true');
    fireEvent.click(email);
    await waitFor(() => expect(within(row('Disk storage pressure')).getByRole('switch', { name: 'Email for Disk storage pressure' })).toHaveAttribute('aria-checked', 'false'), { timeout: 5000 });
    fireEvent.click(within(row('Unusual CPU spike')).getByRole('switch', { name: 'Unusual CPU spike on' }));
    await waitFor(() => expect(within(row('Unusual CPU spike')).getByRole('switch', { name: 'Unusual CPU spike on' })).toHaveAttribute('aria-checked', 'false'), { timeout: 5000 });

    // Back to the defaults, for the tests that follow.
    for (const title of ['High CPU usage', 'Disk storage pressure', 'Unusual CPU spike']) {
      fireEvent.click(within(row(title)).getByRole('button', { name: 'Reset' }));
      await waitFor(() => expect(within(row(title)).queryByRole('button', { name: 'Reset' })).toBeNull(), { timeout: 5000 });
    }
    expect(row('High CPU usage')).toHaveTextContent('CPU busy above 90%');
    expect(screen.getByRole('heading', { name: 'Your rules' })).toBeInTheDocument();
  }, 20_000);

  it('Alerts turns email on and off for a rule from the list', async () => {
    renderAt('/xampulse/alerts?view=rules');
    // The switches appear only once the rules and the channel list have both arrived (no "off" shown while unknown).
    const memory = await screen.findByRole('switch', { name: 'Email for Memory used above 90%' }, { timeout: 5000 });
    expect(memory).toHaveAttribute('aria-checked', 'false');
    expect(screen.getByRole('switch', { name: 'Email for CPU busy above 90%' })).toHaveAttribute('aria-checked', 'true');
    // The rules read as the form wrote them, not as raw metric comparisons.
    expect(screen.getByText(/cpu busy is above 90% \(averaged over 5 minutes\) for 10 minutes/)).toBeInTheDocument();
    fireEvent.click(memory);
    await vi.waitFor(() => expect(screen.getByRole('switch', { name: 'Email for Memory used above 90%' })).toHaveAttribute('aria-checked', 'true'), { timeout: 5000 });
    fireEvent.click(screen.getByRole('switch', { name: 'Email for Memory used above 90%' }));
    await vi.waitFor(() => expect(screen.getByRole('switch', { name: 'Email for Memory used above 90%' })).toHaveAttribute('aria-checked', 'false'), { timeout: 5000 });
  });

  it('Setup explains each collection level and asks before health only stops logs and tracing', async () => {
    renderAt('/xampulse/setup?view=agents');
    const select = await screen.findByRole('combobox', { name: 'Collection level for demo-web-1' }, { timeout: 5000 });
    // Each row says what its level collects; the panel above the table explains all three.
    const row = select.closest('tr') as HTMLElement;
    expect(within(row).getByText('Health every 30 s, logs, containers and APM.')).toBeInTheDocument();
    fireEvent.click(screen.getByText('What each collection level collects'));
    const levels = screen.getByRole('table', { name: 'Collection levels' });
    expect(within(levels).getByText(/Server health every 60 seconds/)).toBeInTheDocument();
    expect(within(levels).getByText(/with every process on the server, idle ones included/)).toBeInTheDocument();

    // Health only is confirmed in the row first; cancelling sends nothing.
    fireEvent.change(select, { target: { value: 'T0' } });
    const confirm = within(row).getByRole('group', { name: 'Switch demo-web-1 to health only' });
    expect(confirm).toHaveTextContent('Health only stops logs and application tracing on this server.');
    fireEvent.click(within(confirm).getByRole('button', { name: 'Cancel' }));
    expect(within(row).getByRole('combobox', { name: 'Collection level for demo-web-1' })).toHaveValue('T1');

    fireEvent.change(within(row).getByRole('combobox', { name: 'Collection level for demo-web-1' }), { target: { value: 'T0' } });
    fireEvent.click(within(row).getByRole('button', { name: 'Switch to T0' }));
    await vi.waitFor(() => expect(within(row).getByRole('combobox', { name: 'Collection level for demo-web-1' })).toHaveValue('T0'), { timeout: 5000 });
    expect(within(row).getByText('Saved. The server applies it within 30 seconds.')).toBeInTheDocument();

    // A server with no agent has nothing to set.
    const batch = screen.getByText('demo-batch-1').closest('tr') as HTMLElement;
    expect(within(batch).queryByRole('combobox')).toBeNull();
    expect(within(batch).getByText('Set once an agent reports')).toBeInTheDocument();
  });
});

describe('shared UI states', () => {
  it('ErrorState shows the request id and a retry button', () => {
    let retried = false;
    render(<ErrorState error={new XpApiError('XP_STORE_UNAVAILABLE', 'down', 503, 'req-42')} onRetry={() => { retried = true; }} />);
    expect(screen.getByRole('alert')).toHaveTextContent('req-42');
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(retried).toBe(true);
  });

  it('EmptyState renders a guided checklist', () => {
    render(<EmptyState title="Nothing" steps={['One', 'Two']} />);
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
  });

  it('Drawer traps focus, closes on Esc and returns focus to the opener', () => {
    function Harness() {
      const [open, setOpen] = React.useState(false);
      return (<><button type="button" onClick={() => setOpen(true)}>open</button>{open && <Drawer title="t" label="Panel" onClose={() => setOpen(false)}><button type="button">inside</button></Drawer>}</>);
    }
    render(<Harness />);
    const opener = screen.getByRole('button', { name: 'open' });
    opener.focus();
    fireEvent.click(opener);
    expect(screen.getByRole('dialog', { name: 'Panel' })).toBeInTheDocument();
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
    expect(document.activeElement).toBe(opener);
  });

  it('honeycomb cells carry text status in their accessible names and support arrow keys', () => {
    const tiles = [
      { accountId: 1, instanceId: 'i-1', name: 'web-1', health: 'OK' as const, score: 90, cpuPct: 10, memPct: 20 },
      { accountId: 1, instanceId: 'i-2', name: 'web-2', health: 'CRIT' as const, score: 20, cpuPct: 99, memPct: 90 },
      { accountId: 1, instanceId: 'i-3', name: 'web-3', health: 'NO_DATA' as const, score: null, cpuPct: null, memPct: null },
    ];
    render(<MemoryRouter><FleetHoneycomb tiles={tiles} hrefFor={(t) => `/h/${t.instanceId}`} /></MemoryRouter>);
    expect(screen.getByRole('link', { name: /web-2, Critical/ })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /web-3, No data/ })).toBeInTheDocument();
    const first = screen.getByRole('link', { name: /web-1, Healthy/ });
    first.focus();
    fireEvent.keyDown(first, { key: 'ArrowRight' });
    expect(document.activeElement).toBe(screen.getByRole('link', { name: /web-2, Critical/ }));
  });
});
