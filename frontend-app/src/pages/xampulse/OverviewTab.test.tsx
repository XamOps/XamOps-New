import { afterEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ATTENTION_PREVIEW, AttentionFeed, CHANGES_PER_PAGE, ChangedList, EstateStatus, KpiStrip, overviewStates } from './OverviewTab';
import type { XpAttentionItem, XpChangeFeedItem, XpOverview } from '../../types/xampulse';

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

describe('KpiStrip status chips', () => {
  const tile = (health: 'OK' | 'WARN' | 'CRIT' | 'NO_DATA', n: number) => ({ accountId: 1, instanceId: `i-${n}`, name: `host-${n}`, health, score: null, cpuPct: null, memPct: null }) as unknown as XpOverview['tiles'][number];
  const base: XpOverview = {
    demo: false, state: 'CONNECTED', lastDataAt: '2026-12-24T10:00:00Z', healthScore: 100,
    kpis: { hostsReporting: 6, hostsTotal: 6, errorsPerMin: 0, ingestBytes24h: 0, openIncidents: 0, coveragePct: 100 },
    narrative: [], attention: [], tiles: [tile('OK', 1), tile('OK', 2)],
    scoreCoverage: { hostsScored: 2, hostsTotal: 2, hostsNoData: 0, partial: false, openCriticalIncidents: 0 },
  };
  const tiles = (overview: XpOverview) => {
    const { container } = render(<KpiStrip overview={overview} />);
    return Array.from(container.querySelectorAll('.xp-kpi'));
  };
  const tileNamed = (all: Element[], name: string) => all.find((el) => el.textContent?.includes(name)) as HTMLElement;
  it('gives every tile at most one status chip, and colours the value with that same state', () => {
    const all = tiles({ ...base, tiles: [tile('CRIT', 1), tile('WARN', 2)], kpis: { ...base.kpis, hostsReporting: 5, openIncidents: 2 } });
    expect(all).toHaveLength(6);
    all.forEach((el) => {
      expect(el.querySelectorAll('.xp-kpi__status').length).toBeLessThanOrEqual(1);
      expect(el.querySelectorAll('.xp-pill').length).toBe(0);
    });
    const crit = tileNamed(all, 'Critical hosts');
    expect(crit.querySelector('.xp-kpi__status')).toHaveTextContent('Critical');
    expect((crit.querySelector('.xp-kpi__v') as HTMLElement).style.color).toBe('var(--xp-crit)');
    expect(tileNamed(all, 'Reporting hosts').querySelector('.xp-kpi__status')).toHaveTextContent('Partial');
    expect(tileNamed(all, 'Log errors').querySelector('.xp-kpi__status')).toBeNull();
    expect((tileNamed(all, 'Log errors').querySelector('.xp-kpi__v') as HTMLElement).style.color).toBe('');
  });
  it('uses no state colour on tile icons', () => {
    tiles(base).forEach((el) => expect((el.querySelector('.xp-kpi__icon') as HTMLElement).style.color).toBe('var(--xp-muted)'));
  });
  it('never says Healthy while incidents are open, and agrees with the open-incident tile', () => {
    const overview = { ...base, kpis: { ...base.kpis, openIncidents: 2 }, scoreCoverage: { ...base.scoreCoverage!, openCriticalIncidents: 1 } };
    const all = tiles(overview);
    all.forEach((el) => expect(el.querySelector('.xp-kpi__status')?.textContent ?? '').not.toMatch(/healthy/i));
    expect(tileNamed(all, 'Open incidents').querySelector('.xp-kpi__status')).toHaveTextContent('Critical');
    expect(tileNamed(all, 'Critical hosts').querySelector('.xp-kpi__status')).toHaveTextContent('Needs attention');
    expect(tileNamed(all, 'Critical hosts')).toHaveTextContent('None by host health · 2 open incidents');
    const st = overviewStates(overview);
    expect(st.estate).toBe('CRIT');
    expect([st.criticalHosts, st.warningHosts].every((s) => s.health !== 'OK')).toBe(true);
  });
  it('calls an open non-critical incident Open, not Critical', () => {
    const all = tiles({ ...base, kpis: { ...base.kpis, openIncidents: 1 } });
    expect(tileNamed(all, 'Open incidents').querySelector('.xp-kpi__status')).toHaveTextContent('Open');
    expect(overviewStates({ ...base, kpis: { ...base.kpis, openIncidents: 1 } }).estate).toBe('WARN');
  });
  it('says Healthy only when nothing is open and no host is unhealthy', () => {
    const all = tiles(base);
    expect(tileNamed(all, 'Critical hosts').querySelector('.xp-kpi__status')).toHaveTextContent('Healthy');
    expect(tileNamed(all, 'Open incidents').querySelector('.xp-kpi__status')).toHaveTextContent('None open');
    expect(tileNamed(all, 'Reporting hosts').querySelector('.xp-kpi__status')).toHaveTextContent('All reporting');
    expect(overviewStates(base).estate).toBe('OK');
  });
  it('shows the estate chip as Critical while a critical incident is open, even at score 100', () => {
    render(<MemoryRouter><EstateStatus overview={{ ...base, kpis: { ...base.kpis, openIncidents: 1 }, scoreCoverage: { ...base.scoreCoverage!, openCriticalIncidents: 1 } }} accountLabel="A" /></MemoryRouter>);
    expect(screen.getByText('100 / 100')).toBeInTheDocument();
    expect(screen.getAllByText('Critical').length).toBeGreaterThan(0);
    expect(screen.queryByText('Healthy')).toBeNull();
  });
});

describe('What changed', () => {
  const at = (minutesAgo: number) => new Date(Date.now() - minutesAgo * 60_000).toISOString();
  const host = (i: number, minutesAgo: number): XpChangeFeedItem => ({
    ts: at(minutesAgo), accountId: 1, origin: 'HOST', kind: 'RESTART', title: `Container restarted ${i}`, instanceId: `i-0abc1234def56789${i}`, source: 'AGENT',
  });
  const deploy: XpChangeFeedItem = {
    ts: at(3), accountId: 1, origin: 'EXTERNAL', kind: 'DEPLOY', title: 'Deploy checkout-api v1.42', service: 'checkout-api', version: 'v1.42',
    status: 'SUCCEEDED', source: 'DEPLOY_API', actor: 'github-actions', url: 'https://github.com/acme/shop/actions/runs/123', changeId: 'run-123',
  };
  const renderChanges = (items: XpChangeFeedItem[]) => render(<MemoryRouter><ChangedList items={items} accountName={() => 'XAMMER-UAT'} /></MemoryRouter>);
  it('lists stored and host changes merged, newest first', () => {
    renderChanges([host(1, 30), deploy, host(2, 1)]);
    const rows = screen.getAllByRole('listitem');
    expect(rows.map((r) => r.querySelector('.xp-timeline__title')?.textContent)).toEqual(['Container restarted 2', 'Deploy checkout-api v1.42', 'Container restarted 1']);
    expect(within(rows[1]).getByText(/XAMMER-UAT · checkout-api v1.42 · github-actions · /)).toBeInTheDocument();
  });
  it('pages by five', () => {
    renderChanges(Array.from({ length: 7 }, (_, i) => host(i, i + 1)));
    expect(screen.getAllByRole('listitem')).toHaveLength(CHANGES_PER_PAGE);
    expect(screen.getByText('1–5 of 7')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Next' }));
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
    expect(screen.getByText('6–7 of 7')).toBeInTheDocument();
  });
  it('links a host change to its host page', () => {
    renderChanges([host(1, 5)]);
    const link = screen.getByRole('link', { name: /Container restarted 1/ });
    expect(link.getAttribute('href')).toContain('i-0abc1234def567891');
  });
  it("shows 'View run' only for stored changes with an https url", () => {
    renderChanges([
      deploy,
      { ...deploy, changeId: 'plain', title: 'Deploy over http', url: 'http://ci.example.com/run/1' },
      { ...deploy, changeId: 'js', title: 'Deploy with script url', url: 'javascript:alert(1)' },
      { ...host(1, 5), url: 'https://example.com/host' },
    ]);
    const runs = screen.getAllByRole('link', { name: /View run/ });
    expect(runs).toHaveLength(1);
    expect(runs[0]).toHaveAttribute('href', 'https://github.com/acme/shop/actions/runs/123');
    expect(runs[0]).toHaveAttribute('rel', 'noopener noreferrer');
  });
  it('shows the empty state', () => {
    renderChanges([]);
    expect(screen.getByText('No recorded changes')).toBeInTheDocument();
    expect(screen.getByText('No deploys, configuration changes or host changes were recorded in this range. Send deploy events from CI in Setup > Sources, or widen the time range.')).toBeInTheDocument();
  });
  it('never renders alerts or anomalies, which are not in the feed', () => {
    renderChanges([deploy, host(1, 5)]);
    expect(screen.queryByText(/Alert fired/)).toBeNull();
    expect(screen.queryByText(/New ERROR pattern/)).toBeNull();
    expect(screen.getAllByRole('listitem')).toHaveLength(2);
  });
});
