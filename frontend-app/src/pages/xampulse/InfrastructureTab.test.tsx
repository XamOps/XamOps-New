import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import XamPulsePage from '../XamPulsePage';
import { pageWindow } from './InfrastructureTab';

vi.mock('../../contexts/AuthContext', () => ({ useAuth: () => ({ hasAnyRole: () => true }) }));

// Page-level demo tests get 5 s waits: they flake under a loaded full-suite run otherwise.
const WAIT = { timeout: 5000 };

const Where = () => { const l = useLocation(); return <div data-testid="where">{l.pathname}{l.search}</div>; };

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/xampulse/setup" element={<Where />} />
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

describe('pageWindow', () => {
  it('keeps the first, last and two pages either side of the current one, with gaps between', () => {
    expect(pageWindow(0, 1)).toEqual([0]);
    expect(pageWindow(0, 4)).toEqual([0, 1, 2, 3]);
    expect(pageWindow(0, 27)).toEqual([0, 1, 2, null, 26]);
    expect(pageWindow(13, 27)).toEqual([0, null, 11, 12, 13, 14, 15, null, 26]);
    expect(pageWindow(26, 27)).toEqual([0, null, 24, 25, 26]);
  });
});

describe('Infrastructure (demo)', () => {
  it('shows coverage per category and every visibility state, never health without telemetry', async () => {
    renderAt('/xampulse/infrastructure');
    const kpis = await screen.findByLabelText('Monitoring coverage', undefined, WAIT);
    expect(within(kpis).getByText('60%')).toBeInTheDocument(); // 6 of 10 discovered demo instances
    expect(within(kpis).getByText(/1 can be enabled now/)).toBeInTheDocument();
    expect(within(kpis).getByText('Connections seen by agents')).toBeInTheDocument();
    const cov = screen.getByRole('region', { name: 'What XamPulse sees, by category' });
    expect(within(cov).getByText('Managed databases and caches')).toBeInTheDocument();
    expect(within(cov).queryByText('n/a')).toBeNull(); // no percentage where XamPulse cannot monitor, and words instead
    expect(within(cov).getAllByText('Inventory only').length).toBeGreaterThan(0);

    const legacy = screen.getByRole('button', { name: 'demo-legacy-1' }).closest('tr') as HTMLElement;
    expect(within(legacy).getByText('Discovered')).toBeInTheDocument();
    expect(within(legacy).getByText('Not known')).toBeInTheDocument();
    expect(within(legacy).queryByText(/CPU/)).toBeNull();
    const quiet = screen.getByRole('button', { name: 'demo-api-3' }).closest('tr') as HTMLElement;
    expect(within(quiet).getByText('Stale')).toBeInTheDocument();
  });

  it('sends the instances that can take the agent now from the EC2 row straight to Setup', async () => {
    renderAt('/xampulse/infrastructure');
    const cov = await screen.findByRole('region', { name: 'What XamPulse sees, by category' }, WAIT);
    const ec2 = within(cov).getByRole('row', { name: /EC2 instances/ });
    expect(within(ec2).getByText('60%')).toBeInTheDocument();
    fireEvent.click(within(ec2).getByRole('button', { name: /Enable 1 now/ }));
    expect((await screen.findByTestId('where', undefined, WAIT)).textContent).toMatch(/\/xampulse\/setup\?.*view=connect&enable=i-demo0007$/);
  });

  it('filters, explains a resource in its side panel, and sends a discovered instance to Setup', async () => {
    renderAt('/xampulse/infrastructure');
    await screen.findByLabelText('Monitoring coverage', undefined, WAIT);
    fireEvent.click(within(screen.getByRole('group', { name: 'Show resources' })).getByRole('button', { name: /^Discovered/ }));
    expect(screen.queryByRole('button', { name: 'demo-api-1' })).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: 'demo-etl-1' }));
    const panel = await screen.findByRole('dialog', undefined, WAIT);
    expect(within(panel).getByText(/no XamPulse agent is installed/)).toBeInTheDocument();
    expect(within(panel).getByText(/Not known: XamPulse has no telemetry/)).toBeInTheDocument();
    expect(within(panel).getByText('Host metrics (CPU, memory, disk, network)')).toBeInTheDocument();
    fireEvent.click(within(panel).getByRole('button', { name: /Enable deep monitoring/ }));
    expect((await screen.findByTestId('where', undefined, WAIT)).textContent).toMatch(/\/xampulse\/setup\?.*view=connect&enable=i-demo0007/);
  });

  it('opens the map on a summary of networks, each with its own coverage, instead of every resource at once', async () => {
    renderAt('/xampulse/infrastructure?view=topology');
    const nets = await screen.findByRole('list', { name: 'Networks' }, WAIT);
    const prod = within(nets).getByRole('button', { name: 'Open demo-prod' });
    expect(prod).toHaveTextContent('6 of 10 instances monitored');
    expect(prod).toHaveTextContent('2 not monitored');
    expect(prod).toHaveTextContent('1 stale');
    expect(prod).toHaveTextContent('1 stopped');
    expect(prod).toHaveTextContent('3 containers');
    expect(screen.queryByRole('group', { name: 'Show resources' })).toBeNull(); // explorer-only filters are hidden on the map
    fireEvent.click(prod);
    const instances = await screen.findByRole('region', { name: 'Instances' }, WAIT);
    const api1 = within(instances).getByRole('button', { name: 'demo-api-1' }).closest('li') as HTMLElement;
    expect(within(within(api1).getByRole('list', { name: 'Containers on demo-api-1' })).getByRole('button', { name: /^api/ })).toBeInTheDocument();
    const etl = within(instances).getByRole('button', { name: 'demo-etl-1' }).closest('li') as HTMLElement;
    expect(within(etl).getByText('AWS metadata only: no agent.')).toBeInTheDocument();
    expect(within(etl).getByRole('button', { name: /Enable deep monitoring/ })).toBeInTheDocument();
    expect(within(screen.getByRole('region', { name: 'Databases and load balancers' })).getByRole('button', { name: 'demo-orders-db' })).toBeInTheDocument();
  });

  it('shows what runs on what, tier by tier, with open incidents and the stack of the selected item', async () => {
    renderAt('/xampulse/infrastructure?view=layers&canvas=list');
    const rail = await screen.findByRole('navigation', { name: 'Layers' }, WAIT);
    const hostsTier = within(rail).getByRole('button', { name: /^Hosts/ });
    expect(hostsTier).toHaveAttribute('aria-pressed', 'true');
    expect(hostsTier).toHaveTextContent('1 of 10 with open incidents');
    fireEvent.click(within(screen.getByRole('region', { name: 'Hosts' })).getByRole('button', { name: /demo-api-2/ }));
    const stack = screen.getByRole('complementary', { name: 'Selected item' });
    // The demo incident is the predefined memory incident (renamed in "expose predefined incidents").
    expect(within(stack).getByRole('link', { name: 'Memory usage spike on demo-api-2' })).toBeInTheDocument();
    expect(within(within(stack).getByRole('region', { name: 'Runs on' })).getByRole('button', { name: 'us-east-1b' })).toBeInTheDocument();
    const runsHere = within(stack).getByRole('region', { name: 'Runs here' });
    expect(within(runsHere).getByRole('list', { name: 'Processes on demo-api-2' })).toBeInTheDocument();
    expect(within(runsHere).getByRole('list', { name: 'Containers on demo-api-2' })).toBeInTheDocument();
    // What it talks to and what talks to it, from the connections agents saw; an idle one says when it was last seen.
    const talks = within(stack).getByRole('region', { name: 'Egress from demo-api-2' });
    expect(within(talks).getByRole('button', { name: 'demo-orders-db' })).toBeInTheDocument();
    expect(within(talks).getByText(/idle, last seen/)).toBeInTheDocument();
    expect(within(within(stack).getByRole('region', { name: 'Ingress to demo-api-2' })).getByRole('button', { name: /demo-web-2/ })).toBeInTheDocument();
    const trafficFilters = within(stack).getByRole('region', { name: 'Traffic filters' });
    fireEvent.change(within(trafficFilters).getByLabelText('Direction'), { target: { value: 'egress' } });
    expect(within(stack).queryByRole('region', { name: 'Ingress to demo-api-2' })).toBeNull();
    expect(within(stack).getByRole('region', { name: 'Egress from demo-api-2' })).toBeInTheDocument();

    // A host without an agent: nothing is shown running on it, and that is said.
    fireEvent.click(within(screen.getByRole('region', { name: 'Hosts' })).getByRole('button', { name: /demo-etl-1/ }));
    expect(within(screen.getByRole('complementary', { name: 'Selected item' })).getByText(/No agent is reporting from this host/)).toBeInTheDocument();

    fireEvent.click(within(rail).getByRole('button', { name: /^Processes/ }));
    const procs = screen.getByRole('region', { name: 'Processes' });
    expect(within(procs).getAllByRole('button').filter((b) => !['Traffic', 'List', 'Stack'].includes(b.textContent ?? ''))).toHaveLength(48); // the busiest 8 on each of the 6 monitored hosts
  });

  it('draws the stack of the selected host: what runs on it above, its zone below, its incident in red', async () => {
    renderAt('/xampulse/infrastructure?view=layers&canvas=list');
    await screen.findByRole('navigation', { name: 'Layers' }, WAIT);
    fireEvent.click(within(screen.getByRole('region', { name: 'Hosts' })).getByRole('button', { name: /demo-api-2/ }));
    fireEvent.click(within(screen.getByRole('group', { name: 'Layers view' })).getByRole('button', { name: 'Stack' }));
    const stack = await screen.findByRole('group', { name: 'Stack of demo-api-2' }, WAIT);
    expect(within(stack).getByRole('button', { name: 'Host: demo-api-2, 1 open incident' })).toHaveAttribute('aria-pressed', 'true');
    expect(within(stack).getByRole('button', { name: 'Zone: us-east-1b, 1 open incident' })).toBeInTheDocument(); // its host's incident
    expect(within(stack).getByRole('button', { name: 'Container: api' })).toBeInTheDocument();
    expect(within(stack).getAllByRole('button', { name: /^Process group:/ })).toHaveLength(8);
    fireEvent.click(within(stack).getByRole('button', { name: /^Zone: us-east-1b/ })); // centre on the zone
    expect(await screen.findByRole('group', { name: 'Stack of us-east-1b' }, WAIT)).toBeInTheDocument();
  });

  it('opens an APM cross-link on the matching infrastructure traffic and preserves the peer filter', async () => {
    renderAt('/xampulse/infrastructure?view=layers&traffic=orders-api&trafficAccount=1&peer=demo-orders-db');
    const rail = await screen.findByRole('navigation', { name: 'Layers' }, WAIT);
    expect(within(rail).getByRole('button', { name: /^Containers/ })).toHaveAttribute('aria-pressed', 'true');
    const stack = screen.getByRole('complementary', { name: 'Selected item' });
    expect(within(stack).getByRole('heading', { name: 'api' })).toBeInTheDocument();
    expect(within(within(stack).getByRole('region', { name: 'Traffic filters' })).getByLabelText('Peer')).toHaveValue('demo-orders-db');
    expect(within(stack).getByRole('region', { name: 'Egress from api' })).toHaveTextContent('demo-orders-db');
    expect(within(stack).getByRole('link', { name: 'Open in APM' })).toHaveAttribute('href', expect.stringMatching(/service=orders-api.*serviceAccount=1/));
  });

  it('opens Stack before anything is selected: it lists the tier to pick from, then draws the picked item', async () => {
    renderAt('/xampulse/infrastructure?view=layers');
    await screen.findByRole('navigation', { name: 'Layers' }, WAIT);
    const stackBtn = within(screen.getByRole('group', { name: 'Layers view' })).getByRole('button', { name: 'Stack' });
    expect(stackBtn).toBeEnabled();
    fireEvent.click(stackBtn);
    expect(stackBtn).toHaveAttribute('aria-pressed', 'true');
    const hosts = screen.getByRole('region', { name: 'Hosts' });
    expect(within(hosts).getByText(/Select one of these hosts to draw its stack/)).toBeInTheDocument();
    fireEvent.click(within(hosts).getByRole('button', { name: /demo-api-2/ }));
    expect(await screen.findByRole('group', { name: 'Stack of demo-api-2' }, WAIT)).toBeInTheDocument();
  });

  it('scrolls to the resources section when the view is switched, not when the page first opens', async () => {
    const scroll = vi.fn();
    const original = Element.prototype.scrollIntoView;
    Element.prototype.scrollIntoView = scroll;
    try {
      renderAt('/xampulse/infrastructure');
      await screen.findByLabelText('Monitoring coverage', undefined, WAIT);
      expect(scroll).not.toHaveBeenCalled();
      fireEvent.click(within(screen.getByRole('group', { name: 'Infrastructure view' })).getByRole('button', { name: 'Layers' }));
      await screen.findByRole('navigation', { name: 'Layers' }, WAIT);
      expect(scroll).toHaveBeenCalledTimes(1);
      expect(scroll.mock.contexts[0]).toBe(screen.getByRole('region', { name: 'Resources' }));
    } finally {
      Element.prototype.scrollIntoView = original;
    }
  });

  it('shows 15 resources a page and switches pages', async () => {
    renderAt('/xampulse/infrastructure');
    await screen.findByLabelText('Monitoring coverage', undefined, WAIT);
    fireEvent.change(screen.getByLabelText('Show'), { target: { value: '' } }); // everything, so there is more than one page
    const pager = screen.getByRole('navigation', { name: 'Resource pages' });
    const total = Number(/of (\d+)/.exec(pager.textContent ?? '')![1]);
    expect(total).toBeGreaterThan(15);
    const bodyRows = () => screen.getByRole('table', { name: /Discovered and monitored resources/ }).querySelectorAll('tbody tr');
    expect(bodyRows()).toHaveLength(15);
    expect(within(pager).getByRole('button', { name: 'Page 1' })).toHaveAttribute('aria-current', 'page');
    const first = bodyRows()[0].textContent;
    fireEvent.click(within(pager).getByRole('button', { name: 'Page 2' }));
    expect(within(pager).getByRole('button', { name: 'Page 2' })).toHaveAttribute('aria-current', 'page');
    expect(pager).toHaveTextContent(`16–${Math.min(30, total)} of ${total}`);
    expect(bodyRows()[0].textContent).not.toBe(first);
  });

  it('selects several instances for deep monitoring, but only those Systems Manager can reach', async () => {
    renderAt('/xampulse/infrastructure');
    await screen.findByLabelText('Monitoring coverage', undefined, WAIT);
    expect(screen.queryByLabelText('Select demo-legacy-1 for deep monitoring')).toBeNull();
    fireEvent.click(screen.getByLabelText('Select demo-etl-1 for deep monitoring'));
    expect(within(screen.getByRole('region', { name: 'Selected instances' })).getByText('1 instance selected')).toBeInTheDocument();
  });
});
