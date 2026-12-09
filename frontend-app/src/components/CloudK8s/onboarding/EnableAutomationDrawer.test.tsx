import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import { EnableAutomationDrawer } from './EnableAutomationDrawer';
import type {
  ConnectTokenResponse,
  PermissionManifest,
  PreflightResult,
} from '../../../hooks/useK8sOnboarding';
import type { OnboardingFeatureWire } from './featureCatalogPresentation';

const getPermissions = vi.fn();
const runPreflight = vi.fn();
const issueConnectToken = vi.fn();

vi.mock('../../../hooks/useK8sOnboarding', () => ({
  useK8sOnboarding: () => ({ getPermissions, runPreflight, issueConnectToken }),
}));

const FEATURES: OnboardingFeatureWire[] = [
  { id: 'COST_INSIGHTS', label: 'Cost insights', phase: 1, available: true, reason: null, selected: true },
  { id: 'NODE_CONSOLIDATION', label: 'Node consolidation', phase: 2, available: true, reason: null, selected: false },
  {
    id: 'WORKLOAD_AUTOSCALING',
    label: 'Workload autoscaling',
    phase: 2,
    available: false,
    reason: 'READ_ONLY_CONNECTION',
    selected: false,
  },
];

function manifest(): PermissionManifest {
  return {
    version: '3',
    phase: 'AUTOMATION',
    clusterName: 'prod-eks',
    region: 'us-east-1',
    accountId: '123456789',
    identityMode: 'IRSA',
    nodeScaler: 'karpenter',
    kubernetes: [],
    aws: [
      {
        role: 'write',
        boundTo: 'arn:aws:iam::123456789012:role/xamops-write',
        policy: {
          Version: '2012-10-17',
          Statement: [{ Sid: 'XamOpsWrite', Effect: 'Allow', Action: ['ec2:TerminateInstances'], Resource: '*' }],
        },
      },
    ],
    adminPermissions: [],
    features: FEATURES,
    nodeRemoval: true,
    notes: [],
    hash: 'def456',
  };
}

function preflight(overrides: Partial<PreflightResult> = {}): PreflightResult {
  return {
    ranAt: '2026-11-04T10:00:00Z',
    blocking: false,
    identityMode: 'IRSA',
    nodeScaler: 'karpenter',
    checks: [{ id: 'oidc', result: 'PASS', blocksPhases: [], title: 'OIDC provider present' }],
    ...overrides,
  };
}

const TOKEN: ConnectTokenResponse = {
  token: 'tok_auto',
  tokenPrefix: 'tok_',
  expiresAt: '2026-11-04T10:15:00Z',
  ttlSeconds: 900,
  purpose: 'connect',
  command:
    'curl -fsSL https://app.xamops.io/agentinstall/agent_install.sh | sudo bash -s -- --connect-token tok_auto --create-iam',
};

beforeEach(() => {
  getPermissions.mockReset();
  runPreflight.mockReset();
  issueConnectToken.mockReset();
});

function renderDrawer() {
  return render(
    <EnableAutomationDrawer open onClose={() => {}} clusterName="prod-eks" region="us-east-1" accountId="123456789" />,
  );
}

async function reviewAndChoose(user: ReturnType<typeof userEvent.setup>, container: HTMLElement) {
  await user.click(screen.getByRole('button', { name: 'Review permissions & preflight' }));
  await waitFor(() => expect(container.querySelector('[data-feature-choice="NODE_CONSOLIDATION"]')).not.toBeNull());
  await user.click(screen.getByRole('checkbox', { name: 'Node consolidation' }));
  await waitFor(() => expect(getPermissions).toHaveBeenCalledTimes(2));
}

describe('EnableAutomationDrawer', () => {
  it('renders the feature choices, PermissionList and PreflightList after review', async () => {
    getPermissions.mockResolvedValue(manifest());
    runPreflight.mockResolvedValue(preflight());
    const user = userEvent.setup();
    const { container } = renderDrawer();
    await user.click(screen.getByRole('button', { name: 'Review permissions & preflight' }));
    await waitFor(() => {
      expect(container.querySelector('[data-permission-list]')).not.toBeNull();
      expect(container.querySelector('[data-preflight-list]')).not.toBeNull();
    });
    // Only phase-2 features are choices; cost insights is always on.
    expect(container.querySelector('[data-feature-choice="NODE_CONSOLIDATION"]')).not.toBeNull();
    expect(container.querySelector('[data-feature-choice="COST_INSIGHTS"]')).toBeNull();
    expect(screen.getByText('OIDC provider present')).toBeInTheDocument();
  });

  it('disables an unavailable feature and says why', async () => {
    getPermissions.mockResolvedValue(manifest());
    runPreflight.mockResolvedValue(preflight());
    const user = userEvent.setup();
    renderDrawer();
    await user.click(screen.getByRole('button', { name: 'Review permissions & preflight' }));
    const box = await screen.findByRole('checkbox', { name: 'Workload autoscaling' });
    expect(box).toBeDisabled();
    expect(screen.getByText('Workload autoscaling needs a read-write account connection.')).toBeInTheDocument();
  });

  it('keeps the connect action disabled while preflight is blocking', async () => {
    getPermissions.mockResolvedValue(manifest());
    runPreflight.mockResolvedValue(preflight({ blocking: true }));
    const user = userEvent.setup();
    const { container } = renderDrawer();
    await user.click(screen.getByRole('button', { name: 'Review permissions & preflight' }));
    await waitFor(() => expect(container.querySelector('[data-enable-connect]')).not.toBeNull());
    expect(container.querySelector('[data-enable-connect]')).toBeDisabled();
    expect(container.querySelector('[data-enable-blocked]')).not.toBeNull();
  });

  it('needs a chosen feature and the review tick before it issues a command', async () => {
    getPermissions.mockResolvedValue(manifest());
    runPreflight.mockResolvedValue(preflight());
    const user = userEvent.setup();
    const { container } = renderDrawer();
    await user.click(screen.getByRole('button', { name: 'Review permissions & preflight' }));
    await waitFor(() => expect(container.querySelector('[data-enable-connect]')).not.toBeNull());
    expect(container.querySelector('[data-enable-connect]')).toBeDisabled();
    expect(screen.getByText('Choose at least one feature.')).toBeInTheDocument();

    await user.click(screen.getByRole('checkbox', { name: 'Node consolidation' }));
    await waitFor(() => expect(getPermissions).toHaveBeenCalledTimes(2));
    expect(getPermissions).toHaveBeenLastCalledWith(expect.objectContaining({ features: ['NODE_CONSOLIDATION'] }));
    expect(container.querySelector('[data-enable-connect]')).toBeDisabled();

    await user.click(screen.getByRole('checkbox', { name: "I've reviewed these permissions" }));
    expect(container.querySelector('[data-enable-connect]')).not.toBeDisabled();
  });

  it('shows the verbatim command, issued for the reviewed features and manifest hash', async () => {
    getPermissions.mockResolvedValue(manifest());
    runPreflight.mockResolvedValue(preflight());
    issueConnectToken.mockResolvedValue(TOKEN);
    const user = userEvent.setup();
    const { container } = renderDrawer();
    await reviewAndChoose(user, container);
    await user.click(screen.getByRole('checkbox', { name: "I've reviewed these permissions" }));
    await user.click(screen.getByRole('button', { name: 'Generate connect command' }));
    await waitFor(() => expect(screen.getByText(TOKEN.command)).toBeInTheDocument());
    expect(issueConnectToken).toHaveBeenCalledWith('prod-eks', {
      region: 'us-east-1',
      phase: 'AUTOMATION',
      createReadRole: false,
      features: ['NODE_CONSOLIDATION'],
      permissionHash: 'def456',
    });
    const text = container.textContent ?? '';
    // Assembled from fragments so this test file itself stays clean under the directory grep gate.
    expect(text).not.toContain(['api', 'key'].join('-'));
    expect(text).not.toContain(['XAMOPS', 'API', 'KEY'].join('_'));
  });

  it('on PERMISSIONS_CHANGED reloads the manifest and asks for a fresh review', async () => {
    getPermissions.mockResolvedValue(manifest());
    runPreflight.mockResolvedValue(preflight());
    issueConnectToken.mockRejectedValue(new Error('HTTP 409: {"error":"PERMISSIONS_CHANGED","message":"…"}'));
    const user = userEvent.setup();
    const { container } = renderDrawer();
    await reviewAndChoose(user, container);
    const reviewedBox = screen.getByRole('checkbox', { name: "I've reviewed these permissions" });
    await user.click(reviewedBox);
    await user.click(screen.getByRole('button', { name: 'Generate connect command' }));

    expect(await screen.findByText('Permissions changed since you opened this. Review them again.')).toBeInTheDocument();
    expect(reviewedBox).not.toBeChecked();
    expect(getPermissions).toHaveBeenCalledTimes(3);
    expect(container.querySelector('[data-enable-connect]')).toBeDisabled();
  });
});
