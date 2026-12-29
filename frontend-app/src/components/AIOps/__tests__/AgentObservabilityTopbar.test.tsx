import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import { TopbarProvider, useTopbar } from '../../../contexts/TopbarContext';
import { DEMO_MODE_KEY, DEMO_ROLE_KEY } from '../../../demo/demoConfig';
import { demoKytteIssues, resetKytteDemo } from '../../../demo/kytteDemoData';
import AgentObservabilityTab from '../AgentObservabilityTab';

/**
 * Agent Observability inside XamOps: each page's title, subtitle, badge and controls go to the XamOps top bar,
 * and the page draws no header of its own (no Kytte breadcrumb, no second title). Runs on the demo data, which
 * apiFetch answers without the network.
 */
const BASE = '/aiops/agent-observability';

/** Stands in for the XamOps top bar: shows what the pages put there. */
const Bar = () => {
  const { title, subtitle, titleAdornment, actions } = useTopbar();
  return (
    <header data-testid="topbar">
      <h1>{title}</h1>
      {subtitle && <p data-testid="topbar-subtitle">{subtitle}</p>}
      <div data-testid="topbar-adornment">{titleAdornment}</div>
      <div data-testid="topbar-actions">{actions}</div>
      <Link to="/elsewhere">Leave</Link>
    </header>
  );
};

const renderAt = (path: string) => render(
  <TopbarProvider>
    <MemoryRouter initialEntries={[path]}>
      <Bar />
      <main data-testid="page">
        <Routes>
          <Route path={`${BASE}/*`} element={<AgentObservabilityTab />} />
          <Route path="/elsewhere" element={<p>Another page</p>} />
        </Routes>
      </main>
    </MemoryRouter>
  </TopbarProvider>,
);

const bar = () => screen.getByTestId('topbar');
const page = () => screen.getByTestId('page');

beforeEach(() => {
  sessionStorage.setItem(DEMO_MODE_KEY, 'true');
  sessionStorage.setItem(DEMO_ROLE_KEY, 'ROLE_XAMOPS');
  resetKytteDemo();
});
afterEach(() => sessionStorage.clear());

describe('Agent Observability in the XamOps top bar', () => {
  it('puts a list page title, subtitle and controls in the top bar, and draws no header in the page', async () => {
    renderAt(`${BASE}/executions`);
    await waitFor(() => expect(within(bar()).getByRole('heading', { level: 1 })).toHaveTextContent('Executions'));
    expect(screen.getByTestId('topbar-subtitle')).toHaveTextContent(/did the run finish/);
    const actions = screen.getByTestId('topbar-actions');
    expect(within(actions).getByRole('button', { name: 'Refresh agent data' })).toBeInTheDocument();
    expect(within(actions).getByText(/^Updated /)).toBeInTheDocument();
    // The page has no title, breadcrumb or "Dashboard" link of its own any more.
    expect(within(page()).queryByRole('heading', { level: 1 })).not.toBeInTheDocument();
    expect(within(page()).queryByRole('navigation', { name: 'Breadcrumb' })).not.toBeInTheDocument();
    expect(within(page()).queryByText('Dashboard')).not.toBeInTheDocument();
    expect(within(page()).queryByRole('button', { name: /Refresh/ })).not.toBeInTheDocument();
  });

  it("keeps a page's own controls working from the top bar", async () => {
    const user = userEvent.setup();
    renderAt(`${BASE}/executions`);
    const actions = await screen.findByTestId('topbar-actions');
    const range = await within(actions).findByRole('combobox');
    await user.selectOptions(range, within(range).getAllByRole('option')[0]);
    await waitFor(() => expect(within(screen.getByTestId('topbar-actions')).getByRole('combobox'))
      .toHaveValue((within(range).getAllByRole('option')[0] as HTMLOptionElement).value));
  });

  it('titles every page in the top bar, Home included', async () => {
    for (const [path, title] of [
      ['', 'Agent Observability'], ['/workflows', 'Workflows'], ['/analytics', 'Analytics'], ['/issues', 'Issues'],
      ['/detectors', 'Detectors'], ['/clustering', 'Clustering'], ['/remediation', 'Remediation'],
    ] as const) {
      const { unmount } = renderAt(`${BASE}${path}`);
      await waitFor(() => expect(within(bar()).getByRole('heading', { level: 1 })).toHaveTextContent(title));
      expect(within(page()).queryByRole('heading', { level: 1, name: title })).not.toBeInTheDocument();
      unmount();
    }
  });

  it('titles a detail page with the item, and keeps a link back to its list in the page', async () => {
    const issue = demoKytteIssues().issues.find(i => i.id === 'class_tool_error')!;
    renderAt(`${BASE}/issues/${issue.id}`);
    await waitFor(() => expect(within(bar()).getByRole('heading', { level: 1 })).toHaveTextContent(issue.title));
    const back = within(page()).getByRole('link', { name: 'Issues' });
    expect(back).toHaveAttribute('href', `${BASE}/issues`);
    expect(within(page()).queryByRole('heading', { level: 1 })).not.toBeInTheDocument();
  });

  it('clears the top bar when leaving Agent Observability', async () => {
    const user = userEvent.setup();
    renderAt(`${BASE}/detectors`);
    await waitFor(() => expect(within(bar()).getByRole('heading', { level: 1 })).toHaveTextContent('Detectors'));
    await user.click(within(bar()).getByRole('link', { name: 'Leave' }));
    expect(await screen.findByText('Another page')).toBeInTheDocument();
    expect(within(bar()).getByRole('heading', { level: 1 })).toBeEmptyDOMElement();
    expect(screen.queryByTestId('topbar-subtitle')).not.toBeInTheDocument();
    expect(screen.getByTestId('topbar-actions')).toBeEmptyDOMElement();
    expect(screen.getByTestId('topbar-adornment')).toBeEmptyDOMElement();
  });
});
