import React, { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { isXpDemo } from '../../../api/xampulseApi';
import { xampulseChangesApi } from '../../../api/xampulseChangesApi';
import { Card, EmptyState, ErrorState, SkeletonBlock, friendlyError } from '../ui/ui';
import { formatAgo, formatDateTime } from '../../../utils/xampulse/format';
import { SNIPPET_KINDS, curlExample, ingestUrl, snippet, type SnippetKind } from './changeSnippets';
import type { XpChangeToken } from '../../../types/xampulse';

const CopyButton: React.FC<{ label: string; value: string }> = ({ label, value }) => {
  const [copied, setCopied] = useState(false);
  const copy = () => {
    void navigator.clipboard?.writeText(value).then(() => {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    }).catch(() => setCopied(false));
  };
  return <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" aria-label={label} onClick={copy}>{copied ? 'Copied' : 'Copy'}</button>;
};

const TokenRow: React.FC<{ t: XpChangeToken; onRevoke: (id: number) => void; busy: boolean }> = ({ t, onRevoke, busy }) => {
  const [confirming, setConfirming] = useState(false);
  return (
    <li className="xp-row" style={{ justifyContent: 'space-between', padding: '8px 0', borderBottom: '1px solid var(--xp-line)' }}>
      <span className="xp-row" style={{ gap: 8, minWidth: 0 }}>
        <strong style={{ overflowWrap: 'anywhere' }}>{t.name}</strong>
        <span className="xp-mono xp-muted">xpc_{t.prefix}…</span>
        <span className="xp-muted">Created {formatDateTime(t.createdAt)}{t.createdBy ? ` by ${t.createdBy}` : ''} · Last used {formatAgo(t.lastUsedAt)}</span>
      </span>
      {confirming ? (
        <span className="xp-row" style={{ gap: 6 }}>
          <span className="xp-muted">Pipelines using it stop sending.</span>
          <button type="button" className="xp-btn xp-btn--danger xp-btn--sm" disabled={busy} onClick={() => onRevoke(t.id)} aria-label={`Confirm revoke ${t.name}`}>Revoke</button>
          <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" onClick={() => setConfirming(false)}>Cancel</button>
        </span>
      ) : (
        <button type="button" className="xp-btn xp-btn--sm" onClick={() => setConfirming(true)} aria-label={`Revoke ${t.name}`}>Revoke</button>
      )}
    </li>
  );
};

/**
 * Setup > Sources: tokens a CI/CD pipeline uses to send deploys to XamOps, and copy-paste steps for common tools.
 * A new token is shown once, right after it is created; the list only shows its prefix.
 */
export const ChangeEventsCard: React.FC<{ accountId: number; admin: boolean }> = ({ accountId, admin }) => {
  const client = useQueryClient();
  const key = ['xp', isXpDemo() ? 'demo' : 'live', 'change-tokens', accountId];
  const tokens = useQuery({ queryKey: key, queryFn: () => xampulseChangesApi.tokens(accountId), enabled: admin, retry: false, refetchOnWindowFocus: false });
  const [name, setName] = useState('');
  const [created, setCreated] = useState<XpChangeToken | null>(null);
  const [kind, setKind] = useState<SnippetKind>('github');
  const create = useMutation({
    mutationFn: (n: string) => xampulseChangesApi.createToken({ accountId, name: n }),
    onSuccess: (t) => { setCreated(t); setName(''); void client.invalidateQueries({ queryKey: key }); },
  });
  const revoke = useMutation({
    mutationFn: (id: number) => xampulseChangesApi.revokeToken(id),
    onSuccess: () => { void client.invalidateQueries({ queryKey: key }); },
  });
  if (!admin) {
    return <Card title="Deploy and change events" id="xp-changes"><EmptyState title="Change tokens are administrator-only" body="Only administrators can create or revoke the tokens pipelines use to send deploys." /></Card>;
  }
  const url = ingestUrl(window.location.origin);
  const shown = created && created.accountId === accountId ? created : null;
  const list = Array.isArray(tokens.data) ? tokens.data : [];
  return (
    <Card title="Deploy and change events" id="xp-changes">
      <p className="xp-muted" style={{ marginTop: 0 }}>
        Send each deploy from your pipeline, so incidents can show what changed shortly before they started. A token belongs to this account only.
      </p>
      {tokens.isLoading ? <SkeletonBlock height={60} label="Loading change tokens" />
        : tokens.error ? <ErrorState error={tokens.error} onRetry={() => { void tokens.refetch(); }} compact title="Could not load change tokens." />
          : list.length === 0 ? <p className="xp-muted">No change tokens yet.</p>
            : <ul aria-label="Change tokens" style={{ listStyle: 'none', margin: 0, padding: 0 }}>
              {list.map((t) => <TokenRow key={t.id} t={t} busy={revoke.isPending} onRevoke={(id) => revoke.mutate(id)} />)}
            </ul>}
      {revoke.error && <p className="xp-err" role="alert">{friendlyError(revoke.error)}</p>}
      <form className="xp-row" style={{ marginTop: 12 }} onSubmit={(e) => { e.preventDefault(); if (name.trim()) create.mutate(name.trim()); }}>
        <label className="xp-sr" htmlFor={`xp-change-token-name-${accountId}`}>Token name</label>
        <input id={`xp-change-token-name-${accountId}`} className="xp-input" placeholder="Token name, for example GitHub Actions" maxLength={80}
          value={name} onChange={(e) => setName(e.target.value)} style={{ flex: '1 1 200px', minWidth: 0 }} />
        <button type="submit" className="xp-btn xp-btn--primary" disabled={!name.trim() || create.isPending}>Create token</button>
      </form>
      {create.error && <p className="xp-err" role="alert">{friendlyError(create.error)}</p>}
      {shown?.token && (
        <div className="xp-banner" role="status" style={{ marginTop: 12 }}>
          <strong>Token for {shown.name}</strong>
          <p style={{ margin: '6px 0' }}>Copy it now. It is not shown again.</p>
          <pre className="xp-code" aria-label="New change token">{shown.token}</pre>
          <div className="xp-row" style={{ marginTop: 8 }}>
            <CopyButton label="Copy token" value={shown.token} />
            <button type="button" className="xp-btn xp-btn--sm" onClick={() => setCreated(null)}>Done</button>
          </div>
        </div>
      )}
      <h3 className="xp-label" style={{ margin: '16px 0 8px' }}>Send deploys from your pipeline</h3>
      <div className="xp-seg" role="group" aria-label="Pipeline tool">
        {SNIPPET_KINDS.map(([k, label]) => <button key={k} type="button" aria-pressed={kind === k} onClick={() => setKind(k)}>{label}</button>)}
      </div>
      <pre className="xp-code" aria-label={`${SNIPPET_KINDS.find(([k]) => k === kind)?.[1] ?? ''} snippet`} style={{ marginTop: 8, maxHeight: 320 }}>{snippet(kind, url)}</pre>
      <div className="xp-row" style={{ marginTop: 6 }}><CopyButton label="Copy snippet" value={snippet(kind, url)} /></div>
      <p className="xp-muted" style={{ margin: '12px 0 6px' }}>Or test from a terminal, with the token in XAMOPS_CHANGE_TOKEN:</p>
      <pre className="xp-code" aria-label="curl example">{curlExample(url)}</pre>
    </Card>
  );
};
