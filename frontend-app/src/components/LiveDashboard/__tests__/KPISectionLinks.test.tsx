import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import KPISection from '../KPISection';

const kpi = { mtdSpend: 100, forecastedSpend: 120, lastMonthSpend: 90, potentialSavings: 9593 } as never;

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
  vi.stubGlobal('fetch', vi.fn(async () => new Response('{}', { status: 200 })));
});
afterEach(() => vi.unstubAllGlobals());

describe('KPISection Potential Savings link', () => {
  it('opens Azure FinOps on Azure, where the same waste + rightsizing total is shown', () => {
    render(<MemoryRouter><KPISection kpiData={kpi} isLoading={false} provider="Azure" /></MemoryRouter>);
    const links = screen.getAllByRole('link', { name: /View more/ }).map(a => a.getAttribute('href'));
    expect(links).toContain('/azure-finops');
    expect(links).not.toContain('/azure-rightsizing');
  });

  it('is unchanged on AWS', () => {
    render(<MemoryRouter><KPISection kpiData={kpi} isLoading={false} provider="AWS" /></MemoryRouter>);
    const links = screen.getAllByRole('link', { name: /View more/ }).map(a => a.getAttribute('href'));
    expect(links).toContain('/rightsizing');
    expect(links).not.toContain('/azure-finops');
  });
});
