import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import RegionCoverageList, { agoText } from '../RegionCoverageList';
const chip = () => screen.getByRole('button', { name: /^Event coverage/ });
describe('RegionCoverageList (the top-bar coverage chip)', () => {
  it('shows each region and the Update stack fix in the popover when one is not covered', async () => {
    render(<RegionCoverageList coverage={{ applicable: true, regions: [
      { region: 'ap-south-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
      { region: 'us-east-1', status: 'UNKNOWN', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
    ] }} />);
    expect(chip()).toHaveTextContent('1 of 2 regions');
    expect(chip()).toHaveAccessibleName(/1 need attention/);
    await userEvent.click(chip());
    const pop = screen.getByRole('dialog', { name: 'Event coverage' });
    expect(within(pop).getByText('1 of 2 regions: Rules installed, 1 need attention', { exact: false })).toBeInTheDocument();
    expect(within(pop).getByText('ap-south-1: Rules installed')).toBeInTheDocument();
    expect(within(pop).getByText('us-east-1: Unknown')).toBeInTheDocument();
    expect(within(pop).getByText(/Update stack to cover them/)).toBeInTheDocument();
  });
  it('is hidden for a read-only connection or before the first check', () => {
    const { container, rerender } = render(<RegionCoverageList coverage={{ applicable: false, regions: [] }} />);
    expect(container).toBeEmptyDOMElement();
    rerender(<RegionCoverageList coverage={undefined} />);
    expect(container).toBeEmptyDOMElement();
  });
  it('keeps 17 covered regions in one chip until it is opened', async () => {
    const regions = Array.from({ length: 17 }, (_, i) => ({
      region: `region-${i}`, status: 'COVERED' as const, checkedAt: '2026-11-09T00:00:00Z', lastEventAt: i === 3 ? '2026-11-09T06:30:00Z' : null,
    }));
    render(<RegionCoverageList coverage={{ applicable: true, regions }} />);
    expect(chip()).toHaveTextContent('17 of 17 regions');
    expect(chip()).toHaveTextContent(/last event .* ago/);
    expect(screen.queryByText('region-0: Rules installed')).not.toBeInTheDocument();
    expect(chip()).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(chip());
    expect(chip()).toHaveAttribute('aria-expanded', 'true');
    const pop = screen.getByRole('dialog', { name: 'Event coverage' });
    expect(within(pop).getAllByText(/: Rules installed/)).toHaveLength(18);
    expect(within(pop).getAllByText(/No events yet/)).toHaveLength(16);
    expect(within(pop).getAllByText(/12:00/).length).toBeGreaterThan(0);
  });
  it('says no events yet in the chip when no region has had one', () => {
    render(<RegionCoverageList coverage={{ applicable: true, regions: [
      { region: 'ap-south-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
    ] }} />);
    expect(chip()).toHaveTextContent('no events yet');
  });
  it('a quiet region is not a gap, and Escape closes the popover', async () => {
    render(<RegionCoverageList coverage={{ applicable: true, regions: [
      { region: 'ap-south-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: '2026-11-09T06:30:00Z' },
      { region: 'eu-west-1', status: 'COVERED', checkedAt: '2026-11-09T00:00:00Z', lastEventAt: null },
    ] }} />);
    await userEvent.click(chip());
    const pop = screen.getByRole('dialog', { name: 'Event coverage' });
    expect(within(pop).getByText(/Last event:/)).toBeInTheDocument();
    expect(within(pop).queryByText(/Update stack to cover them/)).not.toBeInTheDocument();
    expect(within(pop).queryByText(/Covered/)).not.toBeInTheDocument();
    await userEvent.keyboard('{Escape}');
    expect(screen.queryByRole('dialog', { name: 'Event coverage' })).not.toBeInTheDocument();
  });
  it('words the age of the last event compactly', () => {
    const now = Date.parse('2026-11-09T12:00:00Z');
    expect(agoText('2026-11-09T11:59:40Z', now)).toBe('just now');
    expect(agoText('2026-11-09T11:15:00Z', now)).toBe('45 min ago');
    expect(agoText('2026-11-09T10:00:00Z', now)).toBe('2 h ago');
    expect(agoText('2026-11-05T12:00:00Z', now)).toBe('4 d ago');
  });
});
