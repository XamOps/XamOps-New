import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import RealizedSavingsPanel from '../RealizedSavingsPanel';
import type { RealizedRightsizingSummary } from '../../../api/realizedRightsizingApi';

const june: RealizedRightsizingSummary = {
  month: '2026-06',
  totalMonthlySavings: 47.75,
  items: [
    {
      instanceId: 'i-02b5d70927a0a3b36',
      instanceName: 'matters-assist-x86',
      region: 'ap-south-1',
      oldType: 't3.xlarge',
      newType: 'r6i.large',
      oldMonthlyCost: 130.82,
      newMonthlyCost: 94.9,
      monthlySavings: 35.92,
      detectedAt: '2026-06-12T08:30:00Z',
    },
    {
      instanceId: 'i-09e0d0e2030ccc0cd',
      instanceName: null,
      region: 'ap-south-1',
      oldType: 'm5.large',
      newType: 'c7i-flex.large',
      oldMonthlyCost: 73.73,
      newMonthlyCost: 61.9,
      monthlySavings: 11.83,
      detectedAt: '2026-06-03T02:00:00Z',
    },
  ],
};

describe('RealizedSavingsPanel', () => {
  it('shows the month, the total and each rightsized instance', () => {
    render(<RealizedSavingsPanel summary={june} isLoading={false} />);

    expect(screen.getByText(/June 2026/)).toBeInTheDocument();
    expect(screen.getByTestId('realized-savings-total')).toHaveTextContent('$47.75/mo');
    expect(screen.getByText('2 instances rightsized')).toBeInTheDocument();
    expect(screen.getByText('matters-assist-x86')).toBeInTheDocument();
    expect(screen.getByText('$35.92/mo')).toBeInTheDocument();
    expect(screen.getByText('Detected Jun 12')).toBeInTheDocument();
    // No name: the instance id stands in.
    expect(screen.getByText('i-09e0d0e2030ccc0cd')).toBeInTheDocument();
  });

  it('shows $0.00 when nothing was applied this month', () => {
    render(
      <RealizedSavingsPanel summary={{ month: '2026-07', totalMonthlySavings: 0, items: [] }} isLoading={false} />,
    );

    expect(screen.getByTestId('realized-savings-total')).toHaveTextContent('$0.00/mo');
    expect(screen.getByText('0 instances rightsized')).toBeInTheDocument();
  });

  it('shows $0.00 when the summary could not be loaded', () => {
    render(<RealizedSavingsPanel summary={null} isLoading={false} />);

    expect(screen.getByTestId('realized-savings-total')).toHaveTextContent('$0.00/mo');
  });
});
