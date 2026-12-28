/**
 * Per-account finding status (Snoozed / Done), kept in this browser.
 *
 * Findings are recomputed from live data, so a problem that is really fixed simply stops being
 * produced. "Done" therefore only has to cover the gap until the next collection: if the same
 * finding is still produced from data collected after it was marked, it shows as open again,
 * flagged "still detected". "Snoozed" hides a finding until a date, then it is open again.
 */
import { useCallback, useEffect, useState } from 'react';
import type { Fix } from './dbOpsFixes';

export type StoredStatus = 'done' | 'snoozed';
export interface FixStatusEntry { status: StoredStatus; at: string; until?: string }
export type FixStatusMap = Record<string, FixStatusEntry>;

export type ShownStatus = 'open' | 'done' | 'snoozed';

export const SNOOZE_DAYS = 7;
const KEY = (accountId: string) => `xamops.dbops.findingStatus.v2:${accountId || 'none'}`;
const EVENT = 'xamops-dbops-fix-status';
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

export function useFixStatuses(accountId: string): [FixStatusMap, (fixId: string, status: StoredStatus | null) => void] {
  const [map, setMap] = useState<FixStatusMap>(() => readFixStatuses(accountId));
  useEffect(() => {
    setMap(readFixStatuses(accountId));
    const sync = () => setMap(readFixStatuses(accountId));
    window.addEventListener(EVENT, sync);
    window.addEventListener('storage', sync);
    return () => { window.removeEventListener(EVENT, sync); window.removeEventListener('storage', sync); };
  }, [accountId]);
  const set = useCallback((fixId: string, status: StoredStatus | null) => setMap(writeFixStatus(accountId, fixId, status)), [accountId]);
  return [map, set];
}
