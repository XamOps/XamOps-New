import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { CloudAccount } from '../../types/accountManager';

const apiFetch = vi.fn();
vi.mock('../../utils/apiClient', () => ({ apiFetch: (...args: unknown[]) => apiFetch(...args) }));
vi.mock('goey-toast', () => ({ gooeyToast: { success: vi.fn(), error: vi.fn() } }));

import AwsFlow from './AwsFlow';

const response = (body: unknown, ok = true, status = 200) =>
  ({ ok, status, headers: new Headers(), text: async () => JSON.stringify(body), json: async () => body }) as unknown as Response;

const STACK = {
  url: 'https://console.aws.amazon.com/cloudformation/home?region=ap-south-1#/stacks/create/review'
    + '?templateURL=https://bucket.s3.amazonaws.com/xamops-readonly-role.yml&stackName=XamOps-Connection-Payments'
    + '&param_XamOpsAccountId=999999999999&param_ExternalId=ext-123',
  externalId: 'ext-123',
  eventBridgeEnabled: 'false',
  roleName: 'XamOpsReadOnlyRole',
};

const existing: CloudAccount[] = [
  { id: '418273650921', dbId: 1, name: 'Xammer Production', provider: 'AWS', status: 'CONNECTED' },
];

const fillDetails = async () => {
  await userEvent.type(screen.getByLabelText('Account name'), 'Payments');
  await userEvent.type(screen.getByLabelText('AWS account ID'), '1111-2222-3333');
  await userEvent.click(screen.getByRole('button', { name: 'Continue' }));
};

describe('AwsFlow', () => {
  beforeEach(() => apiFetch.mockReset());

  it('asks for the account ID first and refuses one that is already connected', async () => {
    render(<AwsFlow existingAccounts={existing} onAddAnother={vi.fn()} />);
    await userEvent.type(screen.getByLabelText('Account name'), 'Prod again');
    await userEvent.type(screen.getByLabelText('AWS account ID'), '418273650921');
    expect(screen.getByText('This account is already connected as Xammer Production.')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(screen.getByRole('heading', { name: 'Account details' })).toBeInTheDocument();
    expect(apiFetch).not.toHaveBeenCalled();
  });

  it('ticks only finished steps, and creates the stack when it reaches the role step', async () => {
    apiFetch.mockResolvedValueOnce(response(STACK));
    render(<AwsFlow existingAccounts={existing} onAddAnother={vi.fn()} />);

    const steps = screen.getByRole('list', { name: 'Setup steps' });
    expect(within(steps).getByText('Account details').closest('li')).toHaveAttribute('aria-current', 'step');
    expect(within(steps).queryByText('✓')).not.toBeInTheDocument();

    await fillDetails();
    expect(screen.getByRole('heading', { name: 'Cost data' })).toBeInTheDocument();
    expect(within(steps).getAllByText('✓')).toHaveLength(1);
    expect(apiFetch).not.toHaveBeenCalled();

    await userEvent.click(screen.getByRole('button', { name: 'Continue' }));
    expect(await screen.findByText('XamOps-Connection-Payments', { selector: 'span' })).toBeInTheDocument();
    expect(apiFetch).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('link', { name: /Open CloudFormation in AWS/ })).toHaveAttribute('href', STACK.url);

    await userEvent.click(screen.getByRole('tab', { name: 'AWS CLI' }));
    expect(screen.getByText(/aws cloudformation create-stack/)).toHaveTextContent('ParameterKey=ExternalId,ParameterValue=ext-123');
    await userEvent.click(screen.getByRole('tab', { name: 'Terraform' }));
    expect(screen.getByText(/aws_cloudformation_stack/)).toBeInTheDocument();
  });

  it('explains a failed test, then connects on the next try', async () => {
    apiFetch
      .mockResolvedValueOnce(response(STACK))
      .mockResolvedValueOnce(response({ error: 'Account verification failed', message: 'Role assumption failed.' }, false, 400))
      .mockResolvedValueOnce(response({ message: 'Account Payments connected successfully!' }));
    render(<AwsFlow existingAccounts={existing} onAddAnother={vi.fn()} />);

    await fillDetails();
    await userEvent.click(screen.getByRole('button', { name: 'Continue' }));
    await screen.findByRole('link', { name: /Open CloudFormation in AWS/ });
    await userEvent.click(screen.getByRole('button', { name: 'Continue' }));

    await userEvent.click(screen.getByRole('button', { name: 'Test and connect' }));
    expect(await screen.findByText('XamOps couldn’t sign in with the role')).toBeInTheDocument();
    expect(screen.getByText('Role assumption failed.')).toBeInTheDocument();
    expect(JSON.parse(apiFetch.mock.calls[1][1].body)).toEqual({
      awsAccountId: '111122223333',
      roleName: 'XamOpsReadOnlyRole',
      externalId: 'ext-123',
    });

    await userEvent.click(screen.getByRole('button', { name: 'Test again' }));
    expect(await screen.findByRole('heading', { name: 'Payments is connected' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to accounts' })).toHaveAttribute('href', '/account-manager');
  });
});
