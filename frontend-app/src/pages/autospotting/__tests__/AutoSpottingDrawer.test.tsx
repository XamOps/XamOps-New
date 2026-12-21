import { describe, it, expect, afterEach, vi } from 'vitest';
import { screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { installFetch, renderWithProviders, row } from './helpers';
vi.mock('../../../contexts/AccountContext', () => ({
  useAccounts: () => ({
    accounts: [{ id: '123456789012', dbId: 7, name: 'Prod', provider: 'AWS', status: 'CONNECTED' }],
    selectedAccountIds: ['123456789012'],
  }),
}));
import AutoSpottingPage from '../AutoSpottingPage';
import { useLocation } from 'react-router-dom';
afterEach(() => vi.unstubAllGlobals());
const cfg = {
  shellEnabled: true,
  dryRun: false,
  engagedSwitches: [],
  providers: { AWS: { enabled: true, conversionsEnabled: true, allowlistOnly: false, v2MutationsEnabled: true, beta: true } },
};
const detail = {
  group: row(),
  configMode: null,
  driftStatus: null,
  lastErrorCode: null,
  transitions: [],
  currentOperation: null,
};
const Search: React.FC = () => <output data-testid="search">{useLocation().search}</output>;
const mount = (route = '/autospotting') => {
  installFetch([
    { match: /\/v2\/config$/, responses: [{ body: cfg }] },
    {
      match: /\/accounts\/7\/groups$/,
      responses: [{ body: { items: [row()], partial: false, failedLocations: [], asOf: '2026-11-17T00:00:00Z' } }],
    },
    { match: /\/accounts\/7\/groups\/g-1$/, responses: [{ body: detail }] },
  ]);
  return renderWithProviders(
    <>
      <AutoSpottingPage />
      <Search />
    </>,
    route,
  );
};
describe('AutoSpotting detail drawer', () => {
  it('opens a labelled dialog from a row, focuses its close button and writes ?group=', async () => {
    mount();
    const user = userEvent.setup();
    await user.click(await screen.findByRole('button', { name: 'web-asg' }));
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    expect(drawer).toHaveAttribute('aria-modal', 'true');
    expect(drawer).toHaveAttribute('aria-labelledby');
    expect(within(drawer).getAllByRole('tab').map(t => t.textContent)).toEqual([
      'Config', 'Progress', 'History', 'Savings', 'Audit',
    ]);
    expect(within(drawer).getByRole('button', { name: 'Close' })).toHaveFocus();
    expect(screen.getByTestId('search')).toHaveTextContent('group=');
  });
  it('opens on load from ?group= and closes with the X, clearing the param and returning focus to the row', async () => {
    mount('/autospotting?group=g-1');
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    await user.click(within(drawer).getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog')).toBeNull();
    expect(screen.getByTestId('search')).not.toHaveTextContent('group=');
    expect(screen.getByRole('button', { name: 'web-asg' })).toHaveFocus();
  });
  it('closes on Escape and returns focus to the row that opened it', async () => {
    mount();
    const user = userEvent.setup();
    const opener = await screen.findByRole('button', { name: 'web-asg' });
    await user.click(opener);
    await screen.findByRole('dialog', { name: 'web-asg' });
    await user.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull());
    expect(opener).toHaveFocus();
    expect(screen.getByTestId('search')).not.toHaveTextContent('group=');
  });
  it('closes when the backdrop is clicked', async () => {
    mount('/autospotting?group=g-1');
    const user = userEvent.setup();
    await screen.findByRole('dialog', { name: 'web-asg' });
    const backdrop = document.body.querySelector<HTMLElement>('div.fixed.inset-0[aria-hidden="true"]');
    await user.click(backdrop!);
    expect(screen.queryByRole('dialog')).toBeNull();
  });
  it('opens a plan dialog above the drawer; Escape closes only the dialog and focus returns to the action', async () => {
    mount('/autospotting?group=g-1');
    const user = userEvent.setup();
    const drawer = await screen.findByRole('dialog', { name: 'web-asg' });
    const enable = within(drawer).getByRole('button', { name: 'Enable' });
    await user.click(enable);
    const plan = await screen.findByRole('dialog', { name: /Review plan: web-asg/ });
    expect(plan).toBeInTheDocument();
    expect(plan.closest('[class*="z-[90]"]')).not.toBeNull();
    expect(drawer).toBeInTheDocument();
    await user.keyboard('{Escape}');
    await waitFor(() => expect(screen.queryByRole('dialog', { name: /Review plan: web-asg/ })).toBeNull());
    expect(screen.getByRole('dialog', { name: 'web-asg' })).toBeInTheDocument();
    expect(screen.getByTestId('search')).toHaveTextContent('group=');
    await waitFor(() => expect(enable).toHaveFocus());
  });
});
