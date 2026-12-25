/**
 * The chat apps a user connects for support messages and ticket updates: Slack and Google Chat.
 *
 * Shared by the Accounts page (its Apps tab lists and disconnects them) and the Add account page
 * (which connects them). Both connections are per user. Returns results instead of raising
 * browser alerts, so each page can say what happened in its own place.
 */
import { useCallback, useEffect, useState } from 'react';

export type AppId = 'slack' | 'gchat';

export interface AppConnection {
  connected: boolean;
  /** Slack workspace. */
  workspaceId?: string | null;
  /** Google Chat space. */
  spaceName?: string | null;
  updatedAt?: string | null;
}

export interface AppActionResult {
  ok: boolean;
  /** What to tell the user: an error, or a note such as "check your email for the invitation". */
  message?: string;
}

const NOT_CONNECTED: AppConnection = { connected: false };

export function useAppIntegrations() {
  const [slack, setSlack] = useState<AppConnection>(NOT_CONNECTED);
  const [gchat, setGchat] = useState<AppConnection>(NOT_CONNECTED);
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState<AppId | null>(null);

  const load = useCallback(async () => {
    try {
      const [slackRes, gchatRes] = await Promise.all([
        fetch('/api/billops/slack/oauth/my-status', { credentials: 'include' }),
        fetch('/api/billops/user/integrations/gchat/status', { credentials: 'include' }),
      ]);
      if (slackRes.ok) setSlack(await slackRes.json());
      if (gchatRes.ok) setGchat(await gchatRes.json());
    } catch (err) {
      console.error('Failed to load app integration status:', err);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => { void load(); }, [load]);

  /** Starts Slack's OAuth flow, which leaves the page; resolves only when it does not. */
  const connectSlack = useCallback(async (): Promise<AppActionResult> => {
    setBusy('slack');
    try {
      const res = await fetch('/api/billops/slack/oauth/connect', { credentials: 'include' });
      const data = await res.json().catch(() => ({}));
      if (data.alreadyConnected) {
        setSlack({ connected: true, workspaceId: data.workspaceId });
        return { ok: true, message: 'Slack is already connected.' };
      }
      if (data.installUrl) {
        window.location.href = data.installUrl;
        return { ok: true };
      }
      return { ok: false, message: data.error || 'Could not start the Slack connection.' };
    } catch {
      return { ok: false, message: 'Could not start the Slack connection.' };
    } finally {
      setBusy(null);
    }
  }, []);

  const connectGchat = useCallback(async (): Promise<AppActionResult> => {
    setBusy('gchat');
    try {
      const res = await fetch('/api/billops/user/integrations/gchat/connect', { method: 'POST', credentials: 'include' });
      const data = await res.json().catch(() => ({}));
      if (data.connected) {
        setGchat({ connected: true, spaceName: data.spaceName });
        return {
          ok: true,
          message: data.alreadyConnected
            ? 'Google Chat is already connected.'
            : data.message || 'Google Chat is connected. Check your email for the space invitation.',
        };
      }
      return { ok: false, message: data.error || 'Could not connect Google Chat.' };
    } catch {
      return { ok: false, message: 'Could not connect Google Chat.' };
    } finally {
      setBusy(null);
    }
  }, []);

  const disconnect = useCallback(async (app: AppId): Promise<AppActionResult> => {
    setBusy(app);
    const url = app === 'slack' ? '/api/billops/slack/oauth/disconnect' : '/api/billops/user/integrations/gchat/disconnect';
    try {
      const res = await fetch(url, { method: 'DELETE', credentials: 'include' });
      if (!res.ok) return { ok: false, message: `Could not disconnect (status ${res.status}).` };
      if (app === 'slack') setSlack(NOT_CONNECTED);
      else setGchat(NOT_CONNECTED);
      return { ok: true };
    } catch {
      return { ok: false, message: 'Could not reach XamOps to disconnect.' };
    } finally {
      setBusy(null);
    }
  }, []);

  return { slack, gchat, loading, busy, connectSlack, connectGchat, disconnect, reload: load };
}
