import React, { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { XpApiError, isXpDemo } from '../../../api/xampulseApi';
import { xampulseHostSecurityApi } from '../../../api/xampulseHostSecurityApi';
import { Card, ErrorState, friendlyError } from '../ui/ui';
import type { XpHostSecurityAllowEntry, XpHostSecurityAllowList, XpHostSecurityHostStatus } from '../../../types/xampulse';

const STATUS_WORDS: Record<XpHostSecurityHostStatus, string> = {
  COVERED: 'Covered',
  NO_AUTH_LOGS: 'No auth logs in the last 24 hours',
  NOT_COVERED_T0: 'Not covered (collection level T0)',
  AGENT_NOT_REPORTING: 'Agent not reporting',
  NOT_AWS: 'Not covered (AWS accounts only)',
  RULES_NOT_RUN: 'Rules could not run',
  UNKNOWN: 'Unknown',
};

type Row = { value: string; note: string };

const toRows = (entries: XpHostSecurityAllowEntry[] | undefined): Row[] => (entries ?? []).map((e) => ({ value: e.value, note: e.note ?? '' }));
const toEntries = (rows: Row[]): XpHostSecurityAllowEntry[] => rows
  .filter((r) => r.value.trim() !== '')
  .map((r) => ({ value: r.value.trim(), note: r.note.trim() === '' ? null : r.note.trim() }));

/** The server lists every validation error in details.errors; fall back to the single message. */
const saveErrors = (e: unknown): string[] => {
  if (e instanceof XpApiError && Array.isArray(e.details?.errors)) {
    const all = (e.details.errors as unknown[]).filter((x): x is string => typeof x === 'string');
    if (all.length > 0) return all;
  }
  return [friendlyError(e)];
};

const AllowRows: React.FC<{ label: string; placeholder: string; rows: Row[]; admin: boolean; onChange: (rows: Row[]) => void }> = ({ label, placeholder, rows, admin, onChange }) => {
  if (!admin) {
    return rows.length === 0 ? <p className="xp-muted">None.</p> : (
      <ul aria-label={label} style={{ listStyle: 'none', margin: 0, padding: 0 }}>
        {rows.map((r) => <li key={r.value}><span className="xp-mono">{r.value}</span>{r.note ? <span className="xp-muted"> · {r.note}</span> : null}</li>)}
      </ul>
    );
  }
  const set = (i: number, patch: Partial<Row>) => onChange(rows.map((r, k) => (k === i ? { ...r, ...patch } : r)));
  return (
    <div role="group" aria-label={label}>
      {rows.map((r, i) => (
        <div className="xp-row" key={i} style={{ gap: 6, marginBottom: 6 }}>
          <input className="xp-input xp-mono" aria-label={`${label} ${i + 1}`} placeholder={placeholder} maxLength={64} value={r.value}
            onChange={(e) => set(i, { value: e.target.value })} style={{ flex: '1 1 160px', minWidth: 0 }} />
          <input className="xp-input" aria-label={`${label} ${i + 1} note`} placeholder="Note (optional)" maxLength={200} value={r.note}
            onChange={(e) => set(i, { note: e.target.value })} style={{ flex: '2 1 200px', minWidth: 0 }} />
          <button type="button" className="xp-btn xp-btn--ghost xp-btn--sm" aria-label={`Remove ${label} ${i + 1}`}
            onClick={() => onChange(rows.filter((_, k) => k !== i))}>Remove</button>
        </div>
      ))}
      <button type="button" className="xp-btn xp-btn--sm" onClick={() => onChange([...rows, { value: '', note: '' }])}>Add</button>
    </div>
  );
};

/**
 * Setup > Sources: the built-in host security rules (SSH brute force, logins, new users, admin groups, crontab) over
 * the auth logs the agent collects. Hidden while the rules are off. Shows the observe period, the rules, which hosts the
 * rules can judge, and the allow-lists (editable by administrators).
 */
export const HostSecurityCard: React.FC<{ accountId: number; admin: boolean }> = ({ accountId, admin }) => {
  const client = useQueryClient();
  const key = ['xp', isXpDemo() ? 'demo' : 'live', 'host-security', accountId];
  const q = useQuery({ queryKey: key, queryFn: () => xampulseHostSecurityApi.get(accountId), retry: false, refetchOnWindowFocus: false });
  const [draft, setDraft] = useState<{ cidrs: Row[]; users: Row[] } | null>(null);
  const save = useMutation({
    mutationFn: (body: XpHostSecurityAllowList) => xampulseHostSecurityApi.saveAllowList(accountId, body),
    onSuccess: () => { setDraft(null); void client.invalidateQueries({ queryKey: key }); },
  });

  if (q.isLoading) return null;
  if (q.error) {
    if (q.error instanceof XpApiError && q.error.status === 404) return null;
    return <Card title="Host security rules" id="xp-host-security"><ErrorState error={q.error} onRetry={() => { void q.refetch(); }} compact title="Could not load host security rules." /></Card>;
  }
  const data = q.data;
  if (!data || !data.enabled) return null;

  const cov = data.coverage;
  const rows = draft ?? { cidrs: toRows(data.allowList?.cidrs), users: toRows(data.allowList?.users) };
  const edit = (patch: Partial<{ cidrs: Row[]; users: Row[] }>) => { save.reset(); setDraft({ ...rows, ...patch }); };

  return (
    <Card title="Host security rules" id="xp-host-security">
      <p className="xp-muted" style={{ marginTop: 0 }}>
        XamOps checks the auth logs your agents already collect and records each hit in Security Center.
      </p>
      {data.notificationsEnabled === false && (
        <div className="xp-banner" role="status" style={{ marginBottom: 12 }}>
          Observe period: findings and incidents are recorded; no email or chat is sent.
        </div>
      )}
      <h3 className="xp-label" style={{ margin: '12px 0 6px' }}>Rules</h3>
      <ul aria-label="Host security rules list" style={{ listStyle: 'none', margin: 0, padding: 0 }}>
        {(data.rules ?? []).map((r) => (
          <li key={r.key} className="xp-row" style={{ gap: 8, padding: '2px 0' }}>
            <span className="xp-mono xp-muted" style={{ minWidth: 70 }}>{r.severity}</span><span>{r.title}</span>
          </li>
        ))}
      </ul>
      {cov && (
        <>
          <h3 className="xp-label" style={{ margin: '16px 0 6px' }}>Coverage</h3>
          <p style={{ margin: '0 0 6px' }}>{cov.message}</p>
          {cov.rulesRun && cov.rulesRun !== 'OK' && cov.rulesRunMessage && <p className="xp-err" role="alert">{cov.rulesRunMessage}</p>}
          {cov.ipRules === 'CANNOT_JUDGE' && cov.ipRulesMessage && <p className="xp-err" role="note">{cov.ipRulesMessage}</p>}
          {cov.hosts.length > 0 && (
            <ul aria-label="Host coverage" style={{ listStyle: 'none', margin: 0, padding: 0 }}>
              {cov.hosts.map((h) => (
                <li key={h.instanceId} className="xp-row" style={{ gap: 8, padding: '2px 0' }} title={h.message}>
                  <span className="xp-mono">{h.instanceId}</span>
                  <span className={h.status === 'COVERED' ? 'xp-muted' : undefined}>{STATUS_WORDS[h.status] ?? h.status}</span>
                </li>
              ))}
            </ul>
          )}
        </>
      )}
      <h3 className="xp-label" style={{ margin: '16px 0 6px' }}>Allowed source networks</h3>
      <p className="xp-muted" style={{ margin: '0 0 6px' }}>SSH from these networks never raises an SSH finding. An IP address or a CIDR, at least /8 (IPv6 /32).</p>
      <AllowRows label="Allowed network" placeholder="203.0.113.0/24" rows={rows.cidrs} admin={admin} onChange={(cidrs) => edit({ cidrs })} />
      <h3 className="xp-label" style={{ margin: '16px 0 6px' }}>Allowed users</h3>
      <p className="xp-muted" style={{ margin: '0 0 6px' }}>Logins, new users, admin groups and crontab changes of these users are expected.</p>
      <AllowRows label="Allowed user" placeholder="deploy" rows={rows.users} admin={admin} onChange={(users) => edit({ users })} />
      {admin && (
        <div className="xp-row" style={{ marginTop: 12, gap: 8 }}>
          <button type="button" className="xp-btn xp-btn--primary" disabled={!draft || save.isPending}
            onClick={() => save.mutate({ cidrs: toEntries(rows.cidrs), users: toEntries(rows.users) })}>Save allow-lists</button>
          {draft && <button type="button" className="xp-btn xp-btn--ghost" onClick={() => { save.reset(); setDraft(null); }}>Cancel</button>}
        </div>
      )}
      {save.error && (
        <div className="xp-err" role="alert">
          {saveErrors(save.error).map((m) => <p key={m} style={{ margin: '4px 0' }}>{m}</p>)}
        </div>
      )}
      {!admin && <p className="xp-muted" style={{ marginTop: 12 }}>Only administrators can change the allow-lists.</p>}
    </Card>
  );
};
