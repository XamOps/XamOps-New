/**
 * EnableAutomationDrawer (FEAT-002, Phase-2 gated) — NET-NEW, distinct from
 * shared/EnableAutomationPanel.tsx (that one is a read-only capabilities checklist). This drawer
 * drives the Phase-2 flow (design §9.4):
 *   1. getPermissions({ phase: 'AUTOMATION', features }) → PermissionList, plus the phase-2
 *      feature choices with their availability; changing the choice re-fetches the manifest,
 *      because node removal (and so the AWS policy and the hash) depends on it.
 *   2. runPreflight(clusterName, region, 'AUTOMATION') → PreflightList
 *   3. "Get command" is enabled only when nothing blocks, at least one feature is chosen and the
 *      user ticked "I've reviewed these permissions". It calls issueConnectToken with the chosen
 *      features and the reviewed manifest's `hash`, and shows the returned `command` VERBATIM.
 *      A 409 PERMISSIONS_CHANGED reloads the manifest and unticks the review box.
 * The read role is not chosen here: the server keeps whatever the read-only connect created.
 *
 * Composes around shared/DetailDrawer. The hook holds no state, so this drawer owns a loading/error
 * slice per call. NEVER emits a long-lived API key flag or env var.
 */
import { useState } from 'react';
import { TITLE, BODY } from '../shared/typeScale';
import { DetailDrawer } from '../shared/DetailDrawer';
import {
  useK8sOnboarding,
  type ConnectTokenResponse,
  type PermissionManifest,
  type PreflightResult,
} from '../../../hooks/useK8sOnboarding';
import { PermissionList } from './PermissionList';
import { PreflightList } from './PreflightList';
import { ConnectCommand } from './ConnectClusterDrawer';

export interface EnableAutomationDrawerProps {
  open: boolean;
  onClose: () => void;
  clusterName: string;
  region: string;
  accountId: string;
}

const PERMISSIONS_CHANGED = 'PERMISSIONS_CHANGED';

/** Why a phase-2 feature can't be chosen, in words (the server sends a reason code). */
function unavailableText(reason: string | null): string {
  switch (reason) {
    case 'READ_ONLY_CONNECTION':
      return 'Workload autoscaling needs a read-write account connection.';
    case 'PF_COMPUTE':
      return 'Node consolidation needs EKS managed nodegroups, and the cluster must not use EKS Auto Mode.';
    default:
      return reason ? `Not available (${reason}).` : 'Not available on this cluster.';
  }
}

const BUTTON =
  'self-start rounded-[6px] bg-[color:var(--chrome-ink)] px-4 py-2 text-[13px] font-semibold text-[color:var(--chrome-card)] outline-none hover:opacity-90 focus-visible:ring-2 focus-visible:ring-[color:var(--chrome-ink)] disabled:opacity-50';
const MUTED = `${BODY} text-[color:var(--chrome-muted)]`;

export function EnableAutomationDrawer({ open, onClose, clusterName, region, accountId }: EnableAutomationDrawerProps) {
  const { getPermissions, runPreflight, issueConnectToken } = useK8sOnboarding({ accountId });

  const [selected, setSelected] = useState<string[]>([]);
  const [agreed, setAgreed] = useState(false);
  const [manifest, setManifest] = useState<PermissionManifest | null>(null);
  const [preflight, setPreflight] = useState<PreflightResult | null>(null);
  const [token, setToken] = useState<ConnectTokenResponse | null>(null);

  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [connecting, setConnecting] = useState(false);
  const [connectError, setConnectError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const loadManifest = (features: string[]) =>
    getPermissions({ clusterName, region, phase: 'AUTOMATION', createReadRole: false, features });

  const review = async () => {
    setLoading(true);
    setError(null);
    setToken(null);
    try {
      const [nextManifest, nextPreflight] = await Promise.all([
        loadManifest(selected),
        runPreflight(clusterName, region, 'AUTOMATION'),
      ]);
      setManifest(nextManifest);
      setPreflight(nextPreflight);
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load the automation review.');
    } finally {
      setLoading(false);
    }
  };

  const toggleFeature = async (id: string) => {
    const next = selected.includes(id) ? selected.filter((f) => f !== id) : [...selected, id];
    setSelected(next);
    // A different selection is a different permission set, so the review starts over.
    setAgreed(false);
    setToken(null);
    setNotice(null);
    setLoading(true);
    setError(null);
    try {
      setManifest(await loadManifest(next));
    } catch (e) {
      setError(e instanceof Error ? e.message : 'Could not load the permissions.');
    } finally {
      setLoading(false);
    }
  };

  const connect = async () => {
    if (!manifest) return;
    setConnecting(true);
    setConnectError(null);
    setNotice(null);
    try {
      const result = await issueConnectToken(clusterName, {
        region,
        phase: 'AUTOMATION',
        createReadRole: false,
        features: selected,
        permissionHash: manifest.hash,
      });
      setToken(result);
    } catch (e) {
      const message = e instanceof Error ? e.message : '';
      if (message.includes(PERMISSIONS_CHANGED)) {
        setAgreed(false);
        setNotice('Permissions changed since you opened this. Review them again.');
        try {
          setManifest(await loadManifest(selected));
        } catch {
          // The notice already tells the user to review again.
        }
      } else {
        setConnectError(message || 'Could not generate a connect command.');
      }
    } finally {
      setConnecting(false);
    }
  };

  const blocking = preflight?.blocking ?? false;
  const loaded = manifest !== null && preflight !== null;
  const choices = (manifest?.features ?? []).filter((f) => f.phase === 2);
  const blockedReason = blocking
    ? 'Resolve the blocking checks above before enabling automation.'
    : selected.length === 0
      ? 'Choose at least one feature.'
      : !agreed
        ? 'Tick "I\'ve reviewed these permissions" first.'
        : null;

  return (
    <DetailDrawer open={open} onClose={onClose} title="Enable automation" subtitle={clusterName}>
      <div className="flex flex-col gap-5 px-5 py-4" data-enable-automation-drawer="">
        <p className={`${BODY} leading-[1.5]`}>
          Choose the features, review the permissions and preflight checks, then generate the connect command. The agent
          installs in simulate mode: nothing acts until you switch each feature on.
        </p>

        {!loaded ? (
          <button type="button" onClick={review} disabled={loading} data-enable-review="" className={BUTTON}>
            {loading ? 'Loading…' : 'Review permissions & preflight'}
          </button>
        ) : null}

        {error ? (
          <p className={MUTED} role="alert" data-enable-error="">
            {error}
          </p>
        ) : null}

        {loaded ? (
          <section className="flex flex-col gap-2" data-enable-features="">
            <h3 className={TITLE}>Choose features</h3>
            {choices.map((f) => (
              <div key={f.id} className="flex flex-col gap-0.5">
                <label className="flex items-center gap-2" data-feature-choice={f.id}>
                  <input
                    type="checkbox"
                    checked={selected.includes(f.id)}
                    disabled={!f.available || loading}
                    onChange={() => void toggleFeature(f.id)}
                    className="h-4 w-4"
                  />
                  <span className={BODY}>{f.label}</span>
                </label>
                {!f.available ? <span className={`${MUTED} pl-6`}>{unavailableText(f.reason)}</span> : null}
              </div>
            ))}
          </section>
        ) : null}

        {manifest ? (
          <section className="flex flex-col gap-3" data-enable-permissions="">
            <h3 className={TITLE}>Permissions</h3>
            <PermissionList manifest={manifest} />
          </section>
        ) : null}

        {preflight ? (
          <section className="flex flex-col gap-3" data-enable-preflight="">
            <h3 className={TITLE}>Preflight</h3>
            <PreflightList result={preflight} />
          </section>
        ) : null}

        {loaded && !token ? (
          <label className="flex items-center gap-2" data-enable-reviewed="">
            <input
              type="checkbox"
              checked={agreed}
              disabled={selected.length === 0 || loading}
              onChange={(e) => setAgreed(e.target.checked)}
              className="h-4 w-4"
            />
            <span className={BODY}>I&apos;ve reviewed these permissions</span>
          </label>
        ) : null}

        {loaded && !token ? (
          <button
            type="button"
            onClick={connect}
            disabled={blockedReason !== null || connecting || loading}
            aria-describedby={blockedReason ? 'enable-automation-reason' : undefined}
            data-enable-connect=""
            className={BUTTON}
          >
            {connecting ? 'Generating…' : 'Generate connect command'}
          </button>
        ) : null}

        {loaded && !token && blockedReason ? (
          <p id="enable-automation-reason" className={MUTED} data-enable-blocked={blocking ? '' : undefined}>
            {blockedReason}
          </p>
        ) : null}

        {notice ? (
          <p className={MUTED} role="status" data-enable-notice="">
            {notice}
          </p>
        ) : null}

        {token ? <ConnectCommand token={token} /> : null}

        {connectError ? (
          <p className={MUTED} role="alert" data-enable-connect-error="">
            {connectError}
          </p>
        ) : null}
      </div>
    </DetailDrawer>
  );
}

export default EnableAutomationDrawer;
