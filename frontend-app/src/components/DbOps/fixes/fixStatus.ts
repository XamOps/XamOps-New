/**
 * Per-account finding status (Snoozed / Done), shared by everyone on the account.
 *
 * The marks live on the server (/finding-status), so a teammate sees what someone else marked.
 * This browser keeps a copy so the page shows marks at once and keeps them if the server cannot be
 * reached; marks made before the server kept them are uploaded once, then the server's copy wins.
 *
 * Findings are recomputed from live data, so a problem that is really fixed simply stops being
 * produced. "Done" therefore only has to cover the gap until the next collection: if the same
 * finding is still produced from data collected after it was marked, it shows as open again,
 * flagged "still detected". "Snoozed" hides a finding until a date, then it is open again.
 */
import { useCallback, useEffect, useState } from 'react';
import apiClient from '../../../utils/apiClient';
import { fetchResult } from '../../../hooks/useDbOpsData';
import type { Fix } from './dbOpsFixes';

export type StoredStatus = 'done' | 'snoozed';
export interface FixStatusEntry { status: StoredStatus; at: string; until?: string; by?: string }
export type FixStatusMap = Record<string, FixStatusEntry>;

export type ShownStatus = 'open' | 'done' | 'snoozed';

export const SNOOZE_DAYS = 7;
const KEY = (accountId: string) => `xamops.dbops.findingStatus.v2:${accountId || 'none'}`;
const EVENT = 'xamops-dbops-fix-status';
const MIGRATED = (accountId: string) => `xamops.dbops.findingStatus.migrated:${accountId || 'none'}`;
/** The agent collects every few minutes; data younger than this after marking is not proof. */
const RECHECK_GRACE_MS = 15 * 60_000;

export function readFixStatuses(accountId: string): FixStatusMap {
  try {
    const raw = localStorage.getItem(KEY(accountId));
    const parsed = raw ? JSON.parse(raw) : {};
    return parsed && typeof parsed === 'object' ? parsed as FixStatusMap : {};
  } catch {
    return {};
  }
}

export function writeFixStatus(accountId: string, fixId: string, status: StoredStatus | null, now = new Date()): FixStatusMap {
  const next = { ...readFixStatuses(accountId) };
  if (status === 'snoozed') next[fixId] = { status, at: now.toISOString(), until: new Date(now.getTime() + SNOOZE_DAYS * 86_400_000).toISOString() };
  else if (status) next[fixId] = { status, at: now.toISOString() };
  else delete next[fixId];
  try {
    localStorage.setItem(KEY(accountId), JSON.stringify(next));
  } catch {
    // Storage full or blocked: the change still applies for this page view.
  }
  window.dispatchEvent(new CustomEvent(EVENT, { detail: accountId }));
  return next;
}

/** What to show for a finding that the current data still produces. */
export function shownStatus(fix: Fix, map: FixStatusMap, now: number = Date.now()): { status: ShownStatus; stillDetected: boolean; at?: string; until?: string } {
  const e = map[fix.id];
  if (!e) return { status: 'open', stillDetected: false };
  if (e.status === 'snoozed') {
    const until = e.until ? Date.parse(e.until) : NaN;
    if (!Number.isNaN(until) && now >= until) return { status: 'open', stillDetected: false };
    return { status: 'snoozed', stillDetected: false, at: e.at, until: e.until };
  }
  const marked = Date.parse(e.at);
  const seen = fix.collectedAt ? Date.parse(fix.collectedAt) : NaN;
  if (!Number.isNaN(seen) && !Number.isNaN(marked) && seen > marked + RECHECK_GRACE_MS) {
    return { status: 'open', stillDetected: true, at: e.at };
  }
  return { status: 'done', stillDetected: false, at: e.at };
}

interface ServerStatus { fixId: string; status: string; at?: string; until?: string; by?: string }

function fromServer(rows: ServerStatus[]): FixStatusMap {
  const map: FixStatusMap = {};
  for (const r of rows) {
    if ((r.status === 'done' || r.status === 'snoozed') && r.fixId && r.at) {
      map[r.fixId] = { status: r.status, at: r.at, until: r.until ?? undefined, by: r.by ?? undefined };
    }
  }
  return map;
}

function writeCache(accountId: string, map: FixStatusMap) {
  try {
    localStorage.setItem(KEY(accountId), JSON.stringify(map));
  } catch {
    // Storage full or blocked: the server still has the marks.
  }
  window.dispatchEvent(new CustomEvent(EVENT, { detail: accountId }));
}

function putStatus(accountId: string, fixId: string, status: StoredStatus | 'open'): Promise<ServerStatus> {
  return apiClient.put<ServerStatus>(`/api/dbops/aws/${encodeURIComponent(accountId)}/finding-status`, { fixId, status });
}

export interface FixStatusSync {
  /** The server copy was read; false while loading or when the server could not be reached. */
  shared: boolean;
  /** A change could not be saved; it was undone. */
  error: string | null;
}

/**
 * The account's finding marks: the server's copy, with this browser's copy shown until it loads.
 * Setting a mark updates the page at once and saves it on the server; if saving fails, the mark is
 * undone and `error` says so.
 */
export function useFixStatuses(accountId: string): [FixStatusMap, (fixId: string, status: StoredStatus | null) => void, FixStatusSync] {
  const [map, setMap] = useState<FixStatusMap>(() => readFixStatuses(accountId));
  const [sync, setSync] = useState<FixStatusSync>({ shared: false, error: null });

  useEffect(() => {
    setMap(readFixStatuses(accountId));
    const onChange = () => setMap(readFixStatuses(accountId));
    window.addEventListener(EVENT, onChange);
    window.addEventListener('storage', onChange);
    return () => { window.removeEventListener(EVENT, onChange); window.removeEventListener('storage', onChange); };
  }, [accountId]);

  useEffect(() => {
    if (!accountId) return;
    let live = true;
    setSync({ shared: false, error: null });
    (async () => {
      const res = await fetchResult<ServerStatus[]>(`/api/dbops/aws/${encodeURIComponent(accountId)}/finding-status`);
      if (!live || !res.ok) return;
      const server = fromServer(res.data ?? []);
      // Upload marks this browser made before the server kept them, once per account.
      let migrated = false;
      try { migrated = localStorage.getItem(MIGRATED(accountId)) === '1'; } catch { migrated = true; }
      if (!migrated) {
        const local = readFixStatuses(accountId);
        const missing = Object.entries(local).filter(([id]) => !server[id]);
        for (const [id, e] of missing) {
          if (e.status === 'snoozed' && e.until && Date.parse(e.until) <= Date.now()) continue;
          try {
            const saved = await putStatus(accountId, id, e.status);
            if (!saved || saved.fixId !== id) continue;
            const one = fromServer([saved]);
            if (one[id]) server[id] = one[id];
          } catch {
            // Keep going; the mark stays in this browser only.
          }
        }
        try { localStorage.setItem(MIGRATED(accountId), '1'); } catch { /* ignore */ }
      }
      if (!live) return;
      writeCache(accountId, server);
      setMap(server);
      setSync({ shared: true, error: null });
    })();
    return () => { live = false; };
  }, [accountId]);

  const set = useCallback((fixId: string, status: StoredStatus | null) => {
    const before = readFixStatuses(accountId);
    setMap(writeFixStatus(accountId, fixId, status));
    setSync(s => ({ ...s, error: null }));
    putStatus(accountId, fixId, status ?? 'open')
      .then(saved => {
        if (!saved || saved.fixId !== fixId) return; // nothing to merge (e.g. demo mode); keep the change
        const next = { ...readFixStatuses(accountId) };
        const one = fromServer([saved]);
        if (one[fixId]) next[fixId] = one[fixId]; else delete next[fixId];
        writeCache(accountId, next);
        setMap(next);
      })
      .catch(() => {
        writeCache(accountId, before);
        setMap(before);
        setSync(s => ({ ...s, error: 'The change could not be saved, so it was undone. Try again.' }));
      });
  }, [accountId]);

  return [map, set, sync];
}
