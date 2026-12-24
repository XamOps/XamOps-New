import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { xampulseApi } from '../../../api/xampulseApi';
import { LogDetailDrawer } from './LogDetailDrawer';
import type { XpLogRow } from '../../../types/xampulse';

const PREFIX = '2026-12-24 13:17:58.304 [NO-TENANT] [ledger-pool-3] ERROR com.xam.payments.LedgerClient - ';
const row: XpLogRow = {
  id: 'r1', ts: '2026-12-24T07:47:58.304Z', accountId: 1, region: 'ap-south-1', instanceId: 'i-0c41d2e7a9b8f3015', service: 'payments-worker', source: 'docker',
  severity: 'ERROR', body: `${PREFIX}ledger write timed out after 5000 ms (order 48211)`, attrs: {},
};
const before: XpLogRow = { ...row, id: 'r0', ts: '2026-12-24T07:47:57.000Z', severity: 'INFO', body: '2026-12-24 13:17:57.000 [NO-TENANT] [ledger-pool-3] INFO  com.xam.payments.LedgerClient - writing order 48211' };

const open = (props: Partial<React.ComponentProps<typeof LogDetailDrawer>> = {}) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <MemoryRouter>
      <LogDetailDrawer row={row} onClose={() => undefined} onFilter={() => undefined} onShowPattern={() => undefined} permalink="https://x/logs?q=a" {...props} />
    </MemoryRouter>
  </QueryClientProvider>,
);
const field = (name: string) => screen.getByText(name, { selector: 'dt' }).nextElementSibling?.textContent;

describe('LogDetailDrawer', () => {
  beforeEach(() => {
    vi.spyOn(xampulseApi, 'logContext').mockResolvedValue({ before: [before], anchor: row, after: [] });
  });
  afterEach(() => { cleanup(); vi.restoreAllMocks(); });

  it('greys the prefix the app wrote in the raw line, and lists what it held as fields', () => {
    open({ hostName: 'payments-worker-2', repeat: { count: 14, oldestTs: '2026-12-24T07:47:06.118Z', newestTs: row.ts } });
    const raw = screen.getByLabelText('Raw log line');
    expect(raw).toHaveTextContent(row.body);
    expect(raw.querySelector('.xp-muted')).toHaveTextContent(PREFIX.trim());
    expect(screen.getByText(/The grey part is what the app wrote before its message/)).toBeInTheDocument();
    expect(field('Host')).toBe('payments-worker-2 (i-0c41d2e7a9b8f3015)');
    expect(field('Logger')).toBe('com.xam.payments.LedgerClient');
    expect(field('Thread')).toBe('ledger-pool-3');
    expect(field('Tenant')).toBe('none');
    expect(field('Repeats')).toMatch(/^14 lines like this, \d\d:\d\d:\d\d to \d\d:\d\d:\d\d$/);
  });

  it('copies the line itself, and the link apart from it', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });
    open();
    fireEvent.click(screen.getByRole('button', { name: 'Copy line' }));
    expect(writeText).toHaveBeenLastCalledWith(row.body);
    expect(await screen.findByRole('button', { name: 'Line copied' })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Copy link' }));
    expect(writeText).toHaveBeenLastCalledWith('https://x/logs?q=a');
  });

  it('shows the lines around it by their message, without each one repeating its prefix', async () => {
    open();
    const around = screen.getByRole('region', { name: 'Surrounding lines' });
    await waitFor(() => expect(within(around).getByText(/writing order 48211/)).toBeInTheDocument());
    expect(around).not.toHaveTextContent('NO-TENANT');
    expect(around).toHaveTextContent('LedgerClient writing order 48211');
  });

  it("names a JSON line's keys as fields, and says how the list shows it", () => {
    open({ row: { ...row, body: '{"level":"warn","msg":"sending queue is 82% full","exporter":"otlp/clickhouse"}' } });
    expect(screen.getByText('A JSON line: the list shows its msg first, then its other keys.')).toBeInTheDocument();
    expect(field('exporter')).toBe('otlp/clickhouse');
    expect(screen.queryByText('Logger', { selector: 'dt' })).toBeNull();
  });
});
