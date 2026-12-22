import { describe, it, expect, vi } from 'vitest';
import React, { useState } from 'react';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { TypeChoice } from '../../../../api/autospottingApi';
import InstanceTypePicker, { ATTRIBUTE_BASED_NOTE, FEW_TYPES_HINT, sameTypes } from '../InstanceTypePicker';

const choice = (type: string, over: Partial<TypeChoice> = {}): TypeChoice => ({
  type,
  vcpu: 1,
  memoryMib: 2048,
  architecture: 'arm64',
  burstable: false,
  spotPerHour: 0.012,
  onDemandPerHour: 0.0363,
  selected: true,
  current: false,
  original: false,
  ...over,
});
const CHOICES = [
  choice('c7g.medium', { original: true, current: true }),
  choice('c6g.medium'),
  choice('m6g.medium', { memoryMib: 4096, onDemandPerHour: null }),
  choice('c8g.medium', { selected: false }),
];

const Harness: React.FC<{ initial: string[]; onReset?: () => void; spy?: (t: string[]) => void }> = ({ initial, onReset, spy }) => {
  const [sel, setSel] = useState(initial);
  return (
    <InstanceTypePicker
      choices={CHOICES}
      selected={sel}
      onChange={t => {
        spy?.(t);
        setSel(t);
      }}
      originalType="c7g.medium"
      onReset={onReset}
    />
  );
};

describe('InstanceTypePicker', () => {
  it('shows every candidate with vCPU, memory, architecture, Spot and On-Demand price and the saving', () => {
    render(<Harness initial={['c7g.medium', 'c6g.medium', 'm6g.medium']} />);
    const headers = screen.getAllByRole('columnheader').map(h => h.textContent);
    expect(headers).toEqual(['Use', 'Type', 'vCPU', 'Memory', 'Architecture', 'Spot', 'On-Demand', 'Saving']);
    const c6g = screen.getByRole('row', { name: /c6g\.medium/ });
    expect(within(c6g).getByText('2 GiB')).toBeInTheDocument();
    expect(within(c6g).getByText('arm64')).toBeInTheDocument();
    expect(within(c6g).getByText('USD 0.0120/h')).toBeInTheDocument();
    expect(within(c6g).getByText('USD 0.0363/h')).toBeInTheDocument();
    expect(within(c6g).getByText('67%')).toBeInTheDocument();
    const m6g = screen.getByRole('row', { name: /m6g\.medium/ });
    expect(within(m6g).getByText('Not priced')).toBeInTheDocument();
    expect(screen.getByText('3 of 4 types selected')).toBeInTheDocument();
    expect(screen.getByText(/Interruption frequency is not shown/)).toBeInTheDocument();
  });
  it('keeps the original ticked and disabled, and unticks and ticks the others', async () => {
    const user = userEvent.setup();
    const spy = vi.fn();
    render(<Harness initial={['c7g.medium', 'c6g.medium', 'm6g.medium']} spy={spy} />);
    const original = screen.getByRole('checkbox', { name: /c7g\.medium current, stays On-Demand/ });
    expect(original).toBeChecked();
    expect(original).toBeDisabled();
    await user.click(screen.getByRole('checkbox', { name: 'm6g.medium' }));
    expect(spy).toHaveBeenLastCalledWith(['c7g.medium', 'c6g.medium']);
    await user.click(screen.getByRole('checkbox', { name: 'c8g.medium' }));
    expect(spy).toHaveBeenLastCalledWith(['c7g.medium', 'c6g.medium', 'c8g.medium']);
  });
  it('hints when fewer than 3 types are kept', async () => {
    const user = userEvent.setup();
    render(<Harness initial={['c7g.medium', 'c6g.medium', 'm6g.medium']} />);
    expect(screen.queryByText(FEW_TYPES_HINT)).not.toBeInTheDocument();
    await user.click(screen.getByRole('checkbox', { name: 'm6g.medium' }));
    expect(screen.getByText(FEW_TYPES_HINT)).toBeInTheDocument();
  });
  it('offers Reset to recommended when asked', async () => {
    const user = userEvent.setup();
    const onReset = vi.fn();
    render(<Harness initial={['c7g.medium', 'c6g.medium']} onReset={onReset} />);
    await user.click(screen.getByRole('button', { name: 'Reset to recommended' }));
    expect(onReset).toHaveBeenCalled();
  });
  it('compares selections as sets', () => {
    expect(sameTypes(['a', 'b'], ['b', 'a'])).toBe(true);
    expect(sameTypes(['a'], ['a', 'b'])).toBe(false);
    expect(sameTypes(null, ['a'])).toBe(false);
  });
  it('is read-only with the AWS-chooses note for an attribute-based group', () => {
    render(
      <InstanceTypePicker choices={CHOICES} selected={['c7g.medium']} onChange={vi.fn()} originalType="c7g.medium"
        onReset={vi.fn()} attributeBased />,
    );
    expect(screen.getByText(ATTRIBUTE_BASED_NOTE)).toBeInTheDocument();
    for (const c of screen.getAllByRole('checkbox')) expect(c).toBeDisabled();
    expect(screen.queryByRole('button', { name: 'Reset to recommended' })).not.toBeInTheDocument();
    expect(screen.queryByText(FEW_TYPES_HINT)).not.toBeInTheDocument();
  });
});
