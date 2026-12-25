import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ATTENTION_PREVIEW, AttentionFeed, EstateStatus } from './OverviewTab';
import type { XpAttentionItem, XpOverview } from '../../types/xampulse';

vi.mock('../../hooks/xampulse/useViewContext', () => ({ useViewContext: () => ({ link: (path: string) => path }) }));
afterEach(cleanup);

const item = (i: number): XpAttentionItem => ({
  id: `a${i}`, severity: 'MEDIUM', title: `i-${i} needs attention`, detail: `${i} errors per minute`,
  accountId: 1, instanceId: `i-${i}`, since: '2026-12-02T18:10:57Z', confidence: 'HIGH', evidence: [],
});
const renderFeed = (items: XpAttentionItem[]) => render(<MemoryRouter><AttentionFeed items={items} accountName={() => 'XAMMER-UAT'} /></MemoryRouter>);

describe('AttentionFeed', () => {
  it('shows only the worst few and every finding in the side panel, worst first', () => {
    renderFeed(Array.from({ length: 8 }, (_, i) => item(i + 1)));
    expect(screen.getAllByRole('listitem')).toHaveLength(ATTENTION_PREVIEW);
    expect(screen.getByText(`Showing the worst ${ATTENTION_PREVIEW} of 8`)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'View all 8' }));
    const panel = screen.getByRole('dialog', { name: 'Needs attention now' });
    const rows = within(panel).getAllByRole('listitem');
    expect(rows).toHaveLength(8);
    expect(within(rows[0]).getByText('i-1 needs attention')).toBeInTheDocument();
    expect(within(rows[7]).getByLabelText('Priority 8')).toBeInTheDocument();
    fireEvent.click(within(panel).getByRole('button', { name: 'Close panel' }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });
  it('has no View all when everything fits', () => {
    renderFeed([item(1), item(2)]);
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(screen.queryByRole('button', { name: /View all/ })).toBeNull();
  });
  it('says so when nothing needs attention', () => {
    renderFeed([]);
    expect(screen.getByText('Nothing needs attention')).toBeInTheDocument();
  });
});

describe('EstateStatus', () => {
  const base: XpOverview = {
    demo: false, state: 'CONNECTED', lastDataAt: '2026-12-24T10:00:00Z', healthScore: 100,
    kpis: { hostsReporting: 1, hostsTotal: 5, errorsPerMin: 0, ingestBytes24h: 0, openIncidents: 5, coveragePct: 20 },
    narrative: ['All quiet.'], attention: [], tiles: [],
  };
  const renderEstate = (overview: XpOverview) => render(<MemoryRouter><EstateStatus overview={overview} accountLabel="XAMMER-UAT" /></MemoryRouter>);

  it('keeps the score and shows what it covers, with no-data hosts as unknown', () => {
    renderEstate({
      ...base,
      scoreCoverage: { hostsScored: 1, hostsTotal: 5, hostsNoData: 4, partial: true, openCriticalIncidents: 2 },
      scoreReasons: ['Score covers 1 of 5 hosts; 4 with no data are unknown and not counted.', '2 open critical incidents are not counted in the score.'],
    });
    expect(screen.getByText('100 / 100')).toBeInTheDocument();
    expect(screen.getByText('Partial view')).toBeInTheDocument();
    expect(screen.getByTestId('xp-score-coverage')).toHaveTextContent('1 of 5 hosts in the score · 4 unknown (no data) · 2 open critical incidents');
    const why = screen.getByRole('list', { name: 'Why this score' });
    expect(within(why).getAllByRole('listitem')).toHaveLength(2);
  });

  it('has no partial-view flag when every host is in the score', () => {
    renderEstate({ ...base, scoreCoverage: { hostsScored: 5, hostsTotal: 5, hostsNoData: 0, partial: false, openCriticalIncidents: 0 }, scoreReasons: ['Score covers all 5 hosts.'] });
    expect(screen.queryByText('Partial view')).toBeNull();
    expect(screen.getByTestId('xp-score-coverage')).toHaveTextContent('5 of 5 hosts in the score');
    expect(screen.getByTestId('xp-score-coverage')).not.toHaveTextContent('unknown');
  });

  it('still renders from an older server without the added fields', () => {
    renderEstate(base);
    expect(screen.getByText('100 / 100')).toBeInTheDocument();
    expect(screen.queryByTestId('xp-score-coverage')).toBeNull();
  });
});
