import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import RegionCoverageList from '../RegionCoverageList';

describe('RegionCoverageList', () => {
  it('shows each region and the Update stack fix when one is not covered', async () => {
    render(<RegionCoverageList coverage={{ applicable: true, regions: [
      { region: 'ap-south-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
      { region: 'us-east-1', status: 'UNKNOWN', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
    ] }} />);
    expect(screen.getByText('1 of 2 regions: Rules installed, 1 need attention')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Details' }));
    expect(screen.getByText('ap-south-1: Rules installed')).toBeInTheDocument();
    expect(screen.getByText('us-east-1: Unknown')).toBeInTheDocument();
    expect(screen.getByText(/Update stack to cover them/)).toBeInTheDocument();
  });

  it('is hidden for a read-only connection or before the first check', () => {
    const { container, rerender } = render(<RegionCoverageList coverage={{ applicable: false, regions: [] }} />);
    expect(container).toBeEmptyDOMElement();
    rerender(<RegionCoverageList coverage={undefined} />);
    expect(container).toBeEmptyDOMElement();
  });
  it('shows 17 covered regions as one summary row until Details is opened', async () => {
    const regions = Array.from({ length: 17 }, (_, i) => ({
      region: `region-${i}`, status: 'COVERED' as const, checkedAt: '2026-11-09T00:00:00Z', lastEventAt: i === 3 ? '2026-11-09T06:30:00Z' : null,
    }));
    render(<RegionCoverageList coverage={{ applicable: true, regions }} />);
    expect(screen.getByText('17 of 17 regions: Rules installed')).toBeInTheDocument();
    expect(screen.getByText(/12:00/)).toBeInTheDocument();
    expect(screen.queryByText('region-0: Rules installed')).not.toBeInTheDocument();
    const details = screen.getByRole('button', { name: 'Details' });
    expect(details).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(details);
    expect(details).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getAllByText(/: Rules installed/)).toHaveLength(18);
    expect(screen.getAllByText(/No events yet/)).toHaveLength(16);
  });
  it('says No events yet in the summary when no region has had one', () => {
    render(<RegionCoverageList coverage={{ applicable: true, regions: [
      { region: 'ap-south-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
    ] }} />);
    expect(screen.getByText('No events yet')).toBeInTheDocument();
  });
  it('keeps the list collapsed when a region is not covered, with the gap in the summary', async () => {
    render(<RegionCoverageList coverage={{ applicable: true, regions: [
      { region: 'ap-south-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
      { region: 'us-east-1', status: 'MISSING', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
    ] }} />);
    expect(screen.getByRole('button', { name: 'Details' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByText(/1 need attention/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Details' }));
    expect(screen.getByText('us-east-1: Missing')).toBeInTheDocument();
  });
  it('shows the last event in IST, or No events yet, and a quiet region is not a gap', async () => {
    render(<RegionCoverageList coverage={{ applicable: true, regions: [
      { region: 'ap-south-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: '2026-11-09T06:30:00Z' },
      { region: 'eu-west-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
    ] }} />);
    await userEvent.click(screen.getByRole('button', { name: 'Details' }));
    expect(screen.getByText(/Last event:/)).toBeInTheDocument();
    expect(screen.getAllByText(/12:00/).length).toBeGreaterThan(0);
    expect(screen.getByText(/No events yet/)).toBeInTheDocument();
    expect(screen.queryByText(/Update stack to cover them/)).not.toBeInTheDocument();
    expect(screen.queryByText(/Covered/)).not.toBeInTheDocument();
  });
});
