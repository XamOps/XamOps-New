import { describe, it, expect, afterEach, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { installFetch, renderWithProviders, row } from '../../__tests__/helpers';
import { awsAdapter } from '../../adapters/awsAdapter';
import { describeState, settingsInForce } from '../groupState';
import StateBadge from '../StateBadge';
import ConfigTab from '../ConfigTab';
import HistoryTab from '../HistoryTab';
import ProgressTab from '../ProgressTab';
import type { GroupDetail, GroupStateView } from '../../../../api/autospottingApi';

afterEach(() => vi.unstubAllGlobals());

/** Group sf as UAT showed it: PAUSED from FALLBACK by DR2, with a stale FALLBACK config mode and a completed op. */
const view: GroupStateView = {
  state: 'PAUSED', configMode: 'FALLBACK', inFallback: true, pausedFromState: 'FALLBACK', pauseReason: 'DRIFT', lastOperationId: 'op-1',
};
const sf = row({ id: 'g-1', name: 'e2e-as-asg-sf', state: 'PAUSED', managed: true, stateView: view });
const detail = (over: Partial<GroupDetail> = {}): GroupDetail => ({
  group: sf,
  configMode: 'FALLBACK',
  driftStatus: 'MATERIAL',
  lastErrorCode: 'DRIFT',
  transitions: [{ fromState: 'ACTIVE', toState: 'PAUSED', reasonCode: 'DR2_MANAGED_FIELD', actorType: 'SYSTEM', operationId: null, occurredAt: '2026-12-24T10:00:00Z' }],
  currentOperation: null,
  ...over,
});
const SENTENCE = 'Paused. It was on On-Demand fallback. The settings were changed outside XamOps.';

describe('describeState: one wording of a group state', () => {
  it('reads a group paused from fallback the same everywhere', () => {
    expect(describeState(sf).sentence).toBe(SENTENCE);
    expect(describeState(detail()).sentence).toBe(SENTENCE);
    expect(describeState(sf).inFallback).toBe(true);
  });
  it('reads an active group as saving', () => {
    expect(describeState(row({ state: 'ACTIVE' })).sentence).toBe('Saving: running on Spot.');
  });
  it('reads a paused group that was active without the fallback sentence', () => {
    const v: GroupStateView = { ...view, configMode: 'MANAGED', inFallback: false, pausedFromState: 'ACTIVE' };
    expect(describeState(row({ state: 'PAUSED', stateView: v })).sentence).toBe('Paused. The settings were changed outside XamOps.');
  });
  it('the spine view wins over a stale state string', () => {
    const v: GroupStateView = { ...view, state: 'ACTIVE', inFallback: false, pausedFromState: null, pauseReason: null };
    expect(describeState(row({ state: 'PAUSED', stateView: v })).label).toBe('Active');
  });
  it('names a removed group', () => {
    expect(describeState(row({ state: 'GONE', removedFromAws: true })).label).toBe('Removed from AWS');
  });
  it('settings in force never shows the raw FALLBACK word', () => {
    expect(settingsInForce(detail())).toBe('On-Demand fallback settings');
    expect(settingsInForce(detail({ configMode: 'MANAGED', group: { ...sf, stateView: { ...view, configMode: 'MANAGED' } } }))).toBe('Spot settings');
  });
});

describe('the badge, Config, History and Progress tell one story for one group', () => {
  it('shows the same state sentence on the badge, the Config tab and the History tab', () => {
    render(<StateBadge row={sf} />);
    expect(screen.getByText('Paused')).toHaveAttribute('title', SENTENCE);
    const { unmount } = render(<ConfigTab detail={detail()} adapter={awsAdapter} />);
    expect(screen.getByText(SENTENCE)).toBeInTheDocument();
    expect(screen.getByText('On-Demand fallback settings')).toBeInTheDocument();
    expect(screen.queryByText('FALLBACK')).not.toBeInTheDocument();
    unmount();
    render(<HistoryTab detail={detail()} />);
    expect(screen.getByTestId('history-now')).toHaveTextContent(`Now: ${SENTENCE}`);
  });
  it('Progress says "Last operation: Completed" when the op is over and the group is not changing', async () => {
    installFetch([{ match: /\/operations\/op-1$/, responses: [{ body: { operationId: 'op-1', groupId: 'g-1', kind: 'ENABLE', status: 'SUCCEEDED', phase: 'FORWARD', step: 4, waitReason: null, progress: null, errorCode: null, errorMessage: null, dryRun: false, deadlineAt: null, finishedAt: '2026-12-24T09:00:00Z' } }] }]);
    renderWithProviders(<ProgressTab accountId={7} operationId="op-1" adapter={awsAdapter} groupState="PAUSED" />);
    expect(await screen.findByText('Last operation: Completed')).toBeInTheDocument();
  });
  it('Progress keeps the live headline while the group is still applying', async () => {
    installFetch([{ match: /\/operations\/op-1$/, responses: [{ body: { operationId: 'op-1', groupId: 'g-1', kind: 'ENABLE', status: 'SUCCEEDED', phase: 'FORWARD', step: 4, waitReason: null, progress: null, errorCode: null, errorMessage: null, dryRun: false, deadlineAt: null, finishedAt: '2026-12-24T09:00:00Z' } }] }]);
    renderWithProviders(<ProgressTab accountId={7} operationId="op-1" adapter={awsAdapter} groupState="APPLYING" />);
    expect(await screen.findByText('Completed')).toBeInTheDocument();
  });
});
