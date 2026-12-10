import React from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import XamPulsePage from '../XamPulsePage';
import { AccountProvider, useOptionalAccounts } from '../../contexts/AccountContext';

vi.mock('../../contexts/AuthContext', () => ({ useAuth: () => ({ hasAnyRole: () => true, authReady: true }) }));

// The sidebar's account (AWS id) for the demo XamPulse account (cloud_account id 1).
const SIDEBAR_ACCOUNT = { id: '111122223333', dbId: 1, name: 'DEMO Production', provider: 'AWS', status: 'CONNECTED' };
vi.mock('../../utils/apiClient', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../utils/apiClient')>();
  return { ...actual, default: { ...actual.default, get: async () => [SIDEBAR_ACCOUNT] } };
});

const WAIT = { timeout: 5000 };

function memoryStorage(): Storage {
  const map = new Map<string, string>();
  return {
    get length() { return map.size; }, clear: () => map.clear(), getItem: (k: string) => (map.has(k) ? map.get(k)! : null),
    key: (i: number) => Array.from(map.keys())[i] ?? null, removeItem: (k: string) => void map.delete(k), setItem: (k: string, v: string) => void map.set(k, String(v)),
  } as Storage;
}

const Probe: React.FC = () => {
  const accounts = useOptionalAccounts();
  const location = useLocation();
  return <output data-testid="probe" data-selected={(accounts?.selectedAccountIds ?? []).join(',')} data-url={`${location.pathname}${location.search}`} />;
};

function renderAt(path: string) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <AccountProvider>
          <Probe />
          <Routes>
            <Route path="/xampulse/hosts/:instanceId" element={<XamPulsePage />} />
            <Route path="/xampulse/:tab" element={<XamPulsePage />} />
          </Routes>
        </AccountProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  Object.defineProperty(window, 'localStorage', { configurable: true, value: memoryStorage() });
  Object.defineProperty(window, 'sessionStorage', { configurable: true, value: memoryStorage() });
  window.localStorage.setItem('xp:demo', '1');
  window.sessionStorage.setItem('selectedAccountIds', JSON.stringify([SIDEBAR_ACCOUNT.id]));
});
afterEach(() => { cleanup(); });

// The sidebar's account context switches the sidebar to any `accountId` in the URL. XamPulse's resource links once put
// their own cloud_account id there (accountId=69), so opening a host turned the sidebar into "Selected Account / 69".
describe('XamPulse keeps the sidebar account', () => {
  it('opening a host from the Hosts list and going back to the list keeps the selected account', async () => {
    renderAt('/xampulse/hosts');
    fireEvent.click(await screen.findByRole('link', { name: 'demo-api-2' }, WAIT));
    expect(await screen.findByRole('heading', { level: 1, name: 'demo-api-2' }, WAIT)).toBeInTheDocument();
    const probe = screen.getByTestId('probe');
    expect(probe.dataset.selected).toBe(SIDEBAR_ACCOUNT.id);
    expect(window.sessionStorage.getItem('selectedAccountIds')).toBe(JSON.stringify([SIDEBAR_ACCOUNT.id]));
    expect(probe.dataset.url).toMatch(/^\/xampulse\/hosts\/i-demo\d+\?xpAccount=1/);

    fireEvent.click(screen.getByRole('link', { name: 'All hosts' }));
    await screen.findByRole('link', { name: 'demo-api-2' }, WAIT);
    expect(screen.getByTestId('probe').dataset.url).not.toMatch(/xpAccount|accountId/);
    expect(screen.getByTestId('probe').dataset.selected).toBe(SIDEBAR_ACCOUNT.id);
  }, 15_000); // two page loads: past the 5 s default on a busy CI runner
});
