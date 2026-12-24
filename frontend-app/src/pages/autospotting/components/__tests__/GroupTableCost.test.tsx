import { describe, it, expect } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import GroupTable from '../GroupTable';
import { awsAdapter as AWS_ADAPTER } from '../../adapters/awsAdapter';
import { row } from '../../__tests__/helpers';
import { costView } from './costFixture';

const rows = [row({ state: 'ACTIVE', managed: true, id: 'g-1', name: 'web-asg' }), row({ state: 'ACTIVE', managed: true, id: 'g-2', name: 'api-asg', monthlySavings: 100 })];

describe('GroupTable cost columns', () => {
  it('adds On-Demand MTD, You pay MTD and You save MTD from the cost map by group id', () => {
    render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} />);
    expect(screen.getByRole('columnheader', { name: 'On-Demand MTD' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'You pay MTD' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'You save MTD' })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: /Est\.\/mo/ })).toBeInTheDocument();
    const web = screen.getByRole('row', { name: /web-asg/ });
    expect(within(web).getByTestId('cost-od')).toHaveTextContent('USD 40.00');
    expect(within(web).getByTestId('cost-pay')).toHaveTextContent('USD 18.40');
    expect(within(web).getByTestId('cost-save')).toHaveTextContent('USD 21.60');
  });

  it('has no toggle and no estimate note of its own: the summary card owns both', () => {
    render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} />);
    expect(screen.queryByRole('button', { name: 'Today' })).not.toBeInTheDocument();
    expect(screen.queryByTestId('cost-estimate-note')).not.toBeInTheDocument();
  });
  it('follows the period it is given and shows the saved percentage with the amount', () => {
    const { rerender } = render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} />);
    const web = screen.getByRole('row', { name: /web-asg/ });
    expect(within(web).getByTestId('cost-save')).toHaveTextContent(/\(\d+\.\d%\)/);
    rerender(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} period="PROJECTED_MONTH" />);
    expect(screen.getByRole('columnheader', { name: 'You save projected' })).toBeInTheDocument();
    rerender(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} period="TODAY" />);
    expect(screen.getByRole('columnheader', { name: 'You pay today' })).toBeInTheDocument();
  });
  it('#2: a group that is not managed shows "Not managed", no savings and no cost figures, and sorts last', () => {
    const mix = [
      row({ id: 'g-1', name: 'web-asg', state: 'ACTIVE', managed: true, monthlySavings: 10 }),
      row({ id: 'g-4', name: 'search-asg', state: 'UNMANAGED', managed: false, monthlySavings: 120 }),
    ];
    render(<GroupTable rows={mix} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} />);
    const r = screen.getByRole('row', { name: /search-asg/ });
    expect(within(r).getByTestId('est-unmanaged')).toHaveTextContent('Not managed');
    expect(r).not.toHaveTextContent('120');
    expect(within(r).getByTestId('cost-save')).toHaveTextContent('--');
    expect(screen.getAllByRole('row')[2]).toBe(r);
  });
  it('shows Not priced with the reason as a tooltip, never 0', () => {
    render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} />);
    const api = screen.getByRole('row', { name: /api-asg/ });
    const cell = within(api).getByTestId('cost-od');
    expect(cell).toHaveTextContent('Not priced');
    expect(within(cell).getByText('Not priced')).toHaveAttribute('title', 'No Spot price for c5a.large in ap-south-1a');
  });

  it('shows -- while the estimate loads and no columns without a cost prop', () => {
    const { rerender } = render(
      <GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={null} />,
    );
    expect(screen.getAllByTestId('cost-od')[0]).toHaveTextContent('--');
    rerender(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} />);
    expect(screen.queryByRole('columnheader', { name: 'You pay MTD' })).not.toBeInTheDocument();
  });
});
describe('GroupTable ineligible reason', () => {
  it('shows the first blocker under the badge with every blocker in the tooltip', () => {
    const blocked = row({
      id: 'g-9',
      name: 'blocked-asg',
      enableAllowed: false,
      blockers: [
        { id: 'b1', code: 'MIXED', text: 'Group already uses a mixed instances policy' },
        { id: 'b2', code: 'OTHER', text: 'Second reason' },
      ],
    });
    render(<GroupTable rows={[blocked, row({ id: 'g-1', name: 'ok-asg' })]} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} />);
    const reason = screen.getByTestId('ineligible-reason');
    expect(reason).toHaveTextContent('Group already uses a mixed instances policy');
    expect(reason).toHaveAttribute('title', expect.stringContaining('Second reason'));
    expect(screen.getAllByTestId('ineligible-reason')).toHaveLength(1);
  });
  it('F9: a group in fallback shows EST./MO USD 0 with the paused label and the forecast apart', () => {
    const fb = [row({ id: 'g-1', name: 'sl', state: 'FALLBACK', managed: true, monthlySavings: 29.86 }), row({ state: 'ACTIVE', managed: true, id: 'g-2', name: 'api-asg', monthlySavings: 100 })];
    render(<GroupTable rows={fb} adapter={AWS_ADAPTER} selectedKey={null} onSelect={() => undefined} cost={costView()} />);
    const cell = within(screen.getByRole('row', { name: /sl/ })).getByTestId('est-paused');
    expect(cell).toHaveTextContent('USD 0.00');
    expect(cell).toHaveTextContent('Paused: in fallback');
    expect(cell).toHaveTextContent('Expected when back on Spot: USD 29.86/mo');
    const names = screen.getAllByRole('row').slice(1).map(r => r.textContent ?? '');
    expect(names[0]).toMatch(/api-asg/);
  });
});
