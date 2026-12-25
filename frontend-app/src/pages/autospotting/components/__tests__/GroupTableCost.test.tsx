import { describe, it, expect, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import GroupTable from '../GroupTable';
import { shortName } from '../ShortName';
import { awsAdapter as AWS_ADAPTER } from '../../adapters/awsAdapter';
import { row } from '../../__tests__/helpers';
import { costView } from './costFixture';
const rows = [row({ state: 'ACTIVE', managed: true, id: 'g-1', name: 'web-asg' }), row({ state: 'ACTIVE', managed: true, id: 'g-2', name: 'api-asg', monthlySavings: 100 })];
const noop = () => undefined;
describe('GroupTable columns', () => {
  it('has Group, State, On Spot, Interr. 7d, Saved MTD, Saves/mo est. and a next-step column', () => {
    render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} cost={costView()} interruptions={new Map()} />);
    for (const name of ['Group', 'State', 'On Spot', 'Interr. 7d', 'Saved MTD']) {
      expect(screen.getByRole('columnheader', { name })).toBeInTheDocument();
    }
    expect(screen.getByRole('columnheader', { name: /Saves\/mo est\./ })).toBeInTheDocument();
    expect(screen.getByRole('columnheader', { name: 'Next step' })).toBeInTheDocument();
    expect(screen.queryByRole('columnheader', { name: /On-Demand MTD|You pay MTD|You save MTD|Instance type/ })).not.toBeInTheDocument();
  });
  it('shows Saved MTD from the cost map by group id, and Not priced with the reason as a tooltip, never 0', () => {
    render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} cost={costView()} />);
    const web = screen.getByRole('row', { name: /web-asg/ });
    expect(within(web).getByTestId('cost-save')).toHaveTextContent('USD 21.60');
    const api = screen.getByRole('row', { name: /api-asg/ });
    const cell = within(api).getByTestId('cost-save');
    expect(cell).toHaveTextContent('Not priced');
    expect(within(cell).getByText('Not priced')).toHaveAttribute('title', 'No Spot price for c5a.large in ap-south-1a');
  });
  it('shows -- while the estimate loads and no Saved column without a cost prop (GCP)', () => {
    const { rerender } = render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} cost={null} />);
    expect(screen.getAllByTestId('cost-save')[0]).toHaveTextContent('--');
    rerender(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} />);
    expect(screen.queryByRole('columnheader', { name: 'Saved MTD' })).not.toBeInTheDocument();
  });
  it('shows the Spot share bar from live counts, and Not tracked when there are none', () => {
    const counts = new Map([['g-1', { spotNow: 3, onDemandNow: 1 }]]);
    render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} spotCounts={counts} />);
    const web = screen.getByRole('row', { name: /web-asg/ });
    expect(within(web).getByRole('img', { name: '75 percent on Spot' })).toBeInTheDocument();
    expect(within(web).getByTestId('on-spot')).toHaveTextContent('3/4');
    expect(within(screen.getByRole('row', { name: /api-asg/ })).getByTestId('on-spot')).toHaveTextContent('Not tracked');
  });
  it('shows interruptions per group, and Not tracked for a group the read does not cover', () => {
    render(<GroupTable rows={rows} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} interruptions={new Map([['g-1', 2]])} />);
    expect(within(screen.getByRole('row', { name: /web-asg/ })).getByTestId('interr-7d')).toHaveTextContent('2');
    expect(within(screen.getByRole('row', { name: /api-asg/ })).getByTestId('interr-7d')).toHaveTextContent('Not tracked');
  });
  it('#2: a group that is not managed shows "Not managed", no savings and no cost figures, and sorts last', () => {
    const mix = [
      row({ id: 'g-1', name: 'web-asg', state: 'ACTIVE', managed: true, monthlySavings: 10 }),
      row({ id: 'g-4', name: 'search-asg', state: 'UNMANAGED', managed: false, monthlySavings: 120 }),
    ];
    render(<GroupTable rows={mix} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} cost={costView()} />);
    const r = screen.getByRole('row', { name: /search-asg/ });
    expect(within(r).getByTestId('est-unmanaged')).toHaveTextContent('Not managed');
    expect(within(r).getByTestId('cost-save')).toHaveTextContent('--');
    expect(r).not.toHaveTextContent('USD 120');
    expect(screen.getAllByRole('row')[2]).toBe(r);
  });
});
describe('GroupTable names and next steps', () => {
  it('shows a long group name short, with the full name as the tooltip and a copy button', async () => {
    const long = 'eks-system-e0d144af-aaaa-bbbb-cccc-ddddeeeeffff';
    const writeText = vi.fn();
    Object.assign(navigator, { clipboard: { writeText } });
    render(<GroupTable rows={[row({ id: 'g-1', name: long, groupKey: `us-east-1/${long}` })]} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} />);
    const btn = screen.getByRole('button', { name: shortName(long) });
    expect(btn).toHaveAttribute('title', long);
    expect(shortName(long).length).toBeLessThan(long.length);
    expect(shortName('web-asg')).toBe('web-asg');
    await userEvent.click(screen.getByRole('button', { name: `Copy group name ${long}` }));
    expect(writeText).toHaveBeenCalledWith(long);
  });
  it('each row offers its own next step, and a row action is handed to the page (never an AWS call)', async () => {
    const onRowAction = vi.fn();
    render(
      <GroupTable
        rows={[row({ id: 'g-1', name: 'a', state: 'UNMANAGED' }), row({ id: 'g-2', name: 'b', state: 'ACTIVE', managed: true })]}
        adapter={AWS_ADAPTER}
        selectedKey={null}
        onSelect={noop}
        onRowAction={onRowAction}
      />,
    );
    await userEvent.click(within(screen.getByRole('row', { name: /^a\b/ })).getByRole('button', { name: 'Review plan' }));
    expect(onRowAction).toHaveBeenCalledWith(expect.objectContaining({ id: 'g-1' }), expect.objectContaining({ kind: 'plan', planKind: 'ENABLE' }));
    expect(within(screen.getByRole('row', { name: /^b\b/ })).getByRole('button', { name: 'View' })).toBeInTheDocument();
  });
});
describe('GroupTable ineligible reason', () => {
  it('shows the fix reason under the state, with every blocker in the tooltip, and a How to fix step', () => {
    const blocked = row({
      id: 'g-9',
      name: 'blocked-asg',
      enableAllowed: false,
      blockers: [
        { id: 'b1', code: 'DESIRED_TOO_SMALL', text: 'Needs at least 2 instances' },
        { id: 'b2', code: 'OTHER', text: 'Second reason' },
      ],
    });
    render(<GroupTable rows={[blocked, row({ id: 'g-1', name: 'ok-asg' })]} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} />);
    const reason = screen.getByTestId('ineligible-reason');
    expect(reason).toHaveTextContent('Needs 2 or more instances');
    expect(reason).toHaveAttribute('title', expect.stringContaining('Second reason'));
    expect(screen.getAllByTestId('ineligible-reason')).toHaveLength(1);
    expect(within(screen.getByRole('row', { name: /blocked-asg/ })).getByRole('button', { name: 'How to fix' })).toBeInTheDocument();
    expect(within(screen.getByRole('row', { name: /blocked-asg/ })).getByText('Not supported')).toBeInTheDocument();
  });
  it('EKS node groups say they are managed by nk8, with no link', () => {
    const eks = row({ id: 'g-8', name: 'eks-1', enableAllowed: false, blockers: [{ id: 'b', code: 'KUBERNETES_NODES', text: 'Kubernetes nodes' }] });
    render(<GroupTable rows={[eks]} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} />);
    expect(screen.getByText('Kubernetes node groups are managed by nk8.')).toBeInTheDocument();
    expect(screen.queryByRole('link')).toBeNull();
  });
  it('F9: a group in fallback shows Saves/mo USD 0 with the paused label and the forecast apart', () => {
    const fb = [row({ id: 'g-1', name: 'sl', state: 'FALLBACK', managed: true, monthlySavings: 29.86 }), row({ state: 'ACTIVE', managed: true, id: 'g-2', name: 'api-asg', monthlySavings: 100 })];
    render(<GroupTable rows={fb} adapter={AWS_ADAPTER} selectedKey={null} onSelect={noop} cost={costView()} />);
    const cell = within(screen.getByRole('row', { name: /^sl\b/ })).getByTestId('est-paused');
    expect(cell).toHaveTextContent('USD 0.00');
    expect(cell).toHaveTextContent('Paused: in fallback');
    expect(cell).toHaveTextContent('Expected when back on Spot: USD 29.86/mo');
    const names = screen.getAllByRole('row').slice(1).map(r => r.textContent ?? '');
    expect(names[0]).toMatch(/api-asg/);
  });
});
