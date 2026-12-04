import { describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import AIOpsTenantsAdmin, { INITIAL_TENANTS } from '../AIOpsTenantsAdmin';

const setup = () => {
  const onNotice = vi.fn();
  render(<AIOpsTenantsAdmin onNotice={onNotice} />);
  return { onNotice, user: userEvent.setup() };
};
const row = (name: string) => within(screen.getByRole('table')).getByText(name).closest('tr')!;

describe('AIOpsTenantsAdmin (mock)', () => {
  it('lists every mock tenant with totals', () => {
    setup();
    for (const t of INITIAL_TENANTS) expect(screen.getByText(t.name)).toBeInTheDocument();
    const enabled = INITIAL_TENANTS.filter(t => t.observabilityEnabled).length;
    expect(screen.getByText(`${enabled} of ${INITIAL_TENANTS.length}`)).toBeInTheDocument();
  });

  it('toggles a tenant off and on, and keeps a suspended tenant locked off', async () => {
    const { user, onNotice } = setup();
    const toggle = within(row('Acme Retail')).getByRole('switch');
    expect(toggle).toHaveAttribute('aria-checked', 'true');
    await user.click(toggle);
    expect(toggle).toHaveAttribute('aria-checked', 'false');
    expect(onNotice).toHaveBeenCalledWith('Mock: observability disabled for Acme Retail');
    expect(within(row('Initech Finance')).getByRole('switch')).toBeDisabled();
  });

  it('filters by search text and by status', async () => {
    const { user } = setup();
    await user.type(screen.getByLabelText('Search tenants'), '742115');
    expect(screen.getByText('Northwind Logistics')).toBeInTheDocument();
    expect(screen.queryByText('Acme Retail')).not.toBeInTheDocument();
    await user.clear(screen.getByLabelText('Search tenants'));
    await user.selectOptions(screen.getByLabelText('Tenant status'), 'trial');
    expect(screen.getByText('Globex Health')).toBeInTheDocument();
    expect(screen.queryByText('Northwind Logistics')).not.toBeInTheDocument();
  });

  it('adds a tenant only with a name and a new 12-digit AWS account id', async () => {
    const { user, onNotice } = setup();
    await user.click(screen.getByRole('button', { name: /Add tenant/ }));
    await user.type(screen.getByLabelText('Tenant name'), 'Umbrella Corp');
    await user.type(screen.getByLabelText('AWS account id'), '123');
    expect(screen.getByRole('alert')).toHaveTextContent('12 digits');
    expect(screen.getByRole('button', { name: 'Save tenant' })).toBeDisabled();
    await user.clear(screen.getByLabelText('AWS account id'));
    await user.type(screen.getByLabelText('AWS account id'), '318204771930');
    expect(screen.getByRole('alert')).toHaveTextContent('already a tenant');
    await user.clear(screen.getByLabelText('AWS account id'));
    await user.type(screen.getByLabelText('AWS account id'), '123456789012');
    await user.click(screen.getByRole('button', { name: 'Save tenant' }));
    expect(within(row('Umbrella Corp')).getByText('Trial')).toBeInTheDocument();
    expect(onNotice).toHaveBeenCalledWith('Mock: Umbrella Corp added as a trial tenant');
  });

  it('edits a tenant plan in its settings panel, and suspending switches observability off', async () => {
    const { user } = setup();
    await user.click(row('Globex Health'));
    const panel = screen.getByLabelText('Globex Health settings');
    await user.selectOptions(within(panel).getByLabelText('Plan'), 'Growth');
    expect(within(row('Globex Health')).getByText('2 / 10')).toBeInTheDocument();
    await user.selectOptions(within(panel).getByLabelText('Status'), 'suspended');
    expect(within(row('Globex Health')).getByRole('switch')).toHaveAttribute('aria-checked', 'false');
  });
});
