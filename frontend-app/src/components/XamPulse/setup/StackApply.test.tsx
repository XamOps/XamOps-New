import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StackApply, applyPhase } from './StackApply';
import type { XpStackLink } from '../../../types/xampulse';
import { XpApiError } from '../../../api/xampulseErrors';

const mocks = vi.hoisted(() => ({ applyStack: vi.fn(), stackStatus: vi.fn() }));
vi.mock('../../../api/xampulseSetupApi', () => ({
  xampulseSetupApi: { applyStack: mocks.applyStack, stackStatus: mocks.stackStatus },
}));

const link: XpStackLink = {
  region: 'ap-south-1', kind: 'GLOBAL', stackName: 'XamOpsXamPulse-uat-605134457560', action: 'UPDATE',
  updateUrl: 'https://ap-south-1.console.aws.amazon.com/cloudformation/home', templateUrl: 'https://templates.example.com/t.yml',
  parameters: { TargetMode: 'Tag', InstanceIds: 'i-09e0d0e2039cce0cd,i-056a54676c53bbd0f' },
};

const status = (s: string, events: string[] = []) => [{ region: 'ap-south-1', kind: 'GLOBAL', stackName: link.stackName, status: s, events }];

function draw(onApplied = vi.fn()) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  render(<QueryClientProvider client={client}>
    <StackApply accountId={42} link={link} onApplied={onApplied} pollMs={5}
      manual={(l) => <div data-testid="manual">console steps · {l.parameters?.XamOpsConnectionRoleName ?? 'no grant'}</div>} />
  </QueryClientProvider>);
  return onApplied;
}

beforeEach(() => {
  mocks.applyStack.mockReset();
  mocks.stackStatus.mockReset();
});
afterEach(() => cleanup());

describe('applyPhase', () => {
  it('waits for the update to be seen running before trusting a terminal status', () => {
    expect(applyPhase('UPDATE_COMPLETE', false, 1)).toBe('running');
    expect(applyPhase('UPDATE_ROLLBACK_COMPLETE', false, 1)).toBe('running');
    expect(applyPhase('UPDATE_IN_PROGRESS', true, 2)).toBe('running');
    expect(applyPhase('UPDATE_COMPLETE', true, 2)).toBe('done');
    expect(applyPhase('UPDATE_COMPLETE', false, 3)).toBe('done');
    expect(applyPhase('UPDATE_ROLLBACK_IN_PROGRESS', true, 2)).toBe('failed');
    expect(applyPhase('UPDATE_ROLLBACK_COMPLETE', true, 3)).toBe('failed');
    expect(applyPhase(undefined, true, 5)).toBe('running');
  });
});

describe('StackApply', () => {
  it('updates the stack in one click and follows AWS until it is done', async () => {
    mocks.applyStack.mockResolvedValue({
      status: 'APPLYING', region: 'ap-south-1', stackName: link.stackName,
      changes: [{ logicalId: 'AssociationIds1', action: 'Modify', what: 'the install job for instances added by ID (list 1)' }],
    });
    mocks.stackStatus.mockResolvedValueOnce(status('UPDATE_IN_PROGRESS')).mockResolvedValue(status('UPDATE_COMPLETE'));
    const onApplied = draw();

    fireEvent.click(screen.getByRole('button', { name: 'Update stack in ap-south-1' }));

    expect(await screen.findByText(/AWS is changing: update the install job for instances added by ID \(list 1\)/)).toBeInTheDocument();
    expect(await screen.findByText(/AWS updated the stack/)).toBeInTheDocument();
    expect(mocks.applyStack).toHaveBeenCalledWith(42, 'ap-south-1');
    expect(mocks.stackStatus).toHaveBeenCalledWith(42, 'ap-south-1');
    expect(onApplied).toHaveBeenCalledTimes(1);
    expect(screen.queryByTestId('manual')).not.toBeInTheDocument();
  });

  it('shows why and the console steps (with the one-time grant) when XamOps may not apply it', async () => {
    mocks.applyStack.mockResolvedValue({
      status: 'APPROVE_IN_AWS', region: 'ap-south-1', stackName: link.stackName, changes: [],
      reason: 'XamOps cannot change this stack yet. Approve this update in AWS once.',
      stackLink: { ...link, parameters: { ...link.parameters, XamOpsConnectionRoleName: 'XamOpsReadOnlyRole' } },
    });
    draw();

    fireEvent.click(screen.getByRole('button', { name: 'Update stack in ap-south-1' }));

    expect(await screen.findByText('XamOps cannot change this stack yet. Approve this update in AWS once.')).toBeInTheDocument();
    expect(screen.getByTestId('manual')).toHaveTextContent('XamOpsReadOnlyRole');
    expect(mocks.stackStatus).not.toHaveBeenCalled();
  });

  it('reports a rollback with AWS events and offers the console and a retry', async () => {
    mocks.applyStack.mockResolvedValue({ status: 'APPLYING', region: 'ap-south-1', stackName: link.stackName, changes: [] });
    mocks.stackStatus.mockResolvedValueOnce(status('UPDATE_IN_PROGRESS'))
      .mockResolvedValue(status('UPDATE_ROLLBACK_COMPLETE', ['AssociationIds1 UPDATE_FAILED: not authorized to perform: ssm:UpdateAssociation']));
    const onApplied = draw();

    fireEvent.click(screen.getByRole('button', { name: 'Update stack in ap-south-1' }));

    expect(await screen.findByText(/AWS could not apply the change and rolled the stack back/)).toBeInTheDocument();
    expect(screen.getByText(/not authorized to perform: ssm:UpdateAssociation/)).toBeInTheDocument();
    expect(screen.getByTestId('manual')).toBeInTheDocument();
    expect(onApplied).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole('button', { name: 'try again' }));
    expect(screen.getByRole('button', { name: 'Update stack in ap-south-1' })).toBeEnabled();
  });

  it('says so when AWS already runs the target, and keeps the console one click away without calling XamOps', async () => {
    mocks.applyStack.mockResolvedValue({ status: 'ALREADY_APPLIED', region: 'ap-south-1', stackName: link.stackName, changes: [] });
    draw();
    fireEvent.click(screen.getByRole('button', { name: 'Do it in the AWS console instead' }));
    expect(screen.getByTestId('manual')).toHaveTextContent('no grant');
    expect(mocks.applyStack).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Update stack in ap-south-1' }));
    expect(await screen.findByText('AWS already runs this. Nothing needed changing.')).toBeInTheDocument();
  });

  it('keeps asking with the change set while AWS prepares it, then follows the update to the end', async () => {
    const preparing = { status: 'PREPARING', region: 'ap-south-1', stackName: link.stackName, changes: [], changeSet: 'xamops-xampulse-1' };
    mocks.applyStack.mockResolvedValueOnce(preparing).mockResolvedValueOnce(preparing)
      .mockResolvedValueOnce({ status: 'APPLYING', region: 'ap-south-1', stackName: link.stackName, changes: [] });
    mocks.stackStatus.mockResolvedValueOnce(status('UPDATE_IN_PROGRESS')).mockResolvedValue(status('UPDATE_COMPLETE'));
    const onApplied = draw();

    fireEvent.click(screen.getByRole('button', { name: 'Update stack in ap-south-1' }));
    expect(await screen.findByText('AWS is preparing the change. This can take a minute.')).toBeInTheDocument();

    expect(await screen.findByText(/AWS updated the stack/)).toBeInTheDocument();
    expect(mocks.applyStack).toHaveBeenCalledTimes(3);
    expect(mocks.applyStack).toHaveBeenNthCalledWith(1, 42, 'ap-south-1');
    expect(mocks.applyStack).toHaveBeenNthCalledWith(2, 42, 'ap-south-1', 'xamops-xampulse-1');
    expect(mocks.applyStack).toHaveBeenNthCalledWith(3, 42, 'ap-south-1', 'xamops-xampulse-1');
    expect(onApplied).toHaveBeenCalledTimes(1);
  });

  it('asks again with the same change set when a request gets no answer at all', async () => {
    mocks.applyStack
      .mockResolvedValueOnce({ status: 'PREPARING', region: 'ap-south-1', stackName: link.stackName, changes: [], changeSet: 'xamops-xampulse-1' })
      .mockRejectedValueOnce(new XpApiError('XP_STORE_UNAVAILABLE', 'Could not reach XamPulse.', 0))
      .mockResolvedValueOnce({ status: 'ALREADY_APPLIED', region: 'ap-south-1', stackName: link.stackName, changes: [] });
    draw();

    fireEvent.click(screen.getByRole('button', { name: 'Update stack in ap-south-1' }));

    expect(await screen.findByText('AWS already runs this. Nothing needed changing.')).toBeInTheDocument();
    expect(mocks.applyStack).toHaveBeenNthCalledWith(3, 42, 'ap-south-1', 'xamops-xampulse-1');
  });

  it('stops asking and shows the reason when XamOps refuses while preparing', async () => {
    mocks.applyStack
      .mockResolvedValueOnce({ status: 'PREPARING', region: 'ap-south-1', stackName: link.stackName, changes: [], changeSet: 'xamops-xampulse-1' })
      .mockRejectedValueOnce(new XpApiError('XP_UNKNOWN', 'The AWS stack in ap-south-1 is UPDATE_IN_PROGRESS.', 409));
    draw();

    fireEvent.click(screen.getByRole('button', { name: 'Update stack in ap-south-1' }));

    expect(await screen.findByText(/The AWS stack in ap-south-1 is UPDATE_IN_PROGRESS/)).toBeInTheDocument();
    expect(mocks.applyStack).toHaveBeenCalledTimes(2);
    expect(mocks.stackStatus).not.toHaveBeenCalled();
  });
});
