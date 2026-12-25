import React, { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { useLocation, useSearchParams } from 'react-router-dom';
import { useOptionalAccounts } from '../../contexts/AccountContext';
import { XP_ACCOUNT_PARAM } from '../../constants/xampulseTabs';
import { inPageState } from '../../utils/inPageNavigation';
import type { XpScope } from '../../types/xampulse';
import { parseCompare, type CompareMode } from '../../utils/xampulse/compare';
import { isRangePreset, rangeMs, type RangePreset } from '../../utils/xampulse/format';
import { useXpAccounts } from './useXamPulseQueries';

/**
 * The shared view context (accounts, range, query, live, compare). It lives in the URL so links and refreshes
 * keep it. Keys: accounts, region, range (preset) or from/to (absolute ISO), live, q, compare.
 */
export interface ViewState {
  accountIds: number[];
  region: string | null;
  range: RangePreset | null;
  absFrom: string | null;
  absTo: string | null;
  live: boolean;
  q: string;
  compare: CompareMode;
}

export const DEFAULT_RANGE: RangePreset = '1h';

export function parseViewState(sp: URLSearchParams): ViewState {
  const accounts = (sp.get('accounts') ?? '').split(',').map((s) => Number(s)).filter((n) => Number.isInteger(n) && n > 0);
  const from = sp.get('from');
  const to = sp.get('to');
  const absolute = !!from && !!to && !Number.isNaN(Date.parse(from)) && !Number.isNaN(Date.parse(to)) && Date.parse(to) > Date.parse(from);
  const rangeParam = sp.get('range');
  return {
    accountIds: accounts.slice(0, 20),
    region: sp.get('region'),
    range: absolute ? null : isRangePreset(rangeParam) ? rangeParam : DEFAULT_RANGE,
    absFrom: absolute ? from : null,
    absTo: absolute ? to : null,
    live: sp.get('live') === '1',
    q: sp.get('q') ?? '',
    compare: parseCompare(sp.get('compare')),
  };
}

export function serializeViewState(s: Partial<ViewState>, base?: URLSearchParams): URLSearchParams {
  const sp = new URLSearchParams(base);
  const setOrDelete = (k: string, v: string | null) => { if (v) sp.set(k, v); else sp.delete(k); };
  if ('accountIds' in s) setOrDelete('accounts', s.accountIds && s.accountIds.length ? s.accountIds.join(',') : null);
  if ('region' in s) setOrDelete('region', s.region ?? null);
  if ('range' in s || 'absFrom' in s || 'absTo' in s) {
    if (s.absFrom && s.absTo) {
      sp.set('from', s.absFrom); sp.set('to', s.absTo); sp.delete('range');
    } else {
      sp.delete('from'); sp.delete('to');
      if (s.range) sp.set('range', s.range);
    }
  }
  if ('live' in s) setOrDelete('live', s.live ? '1' : null);
  if ('q' in s) setOrDelete('q', s.q ? s.q : null);
  if ('compare' in s) setOrDelete('compare', s.compare && s.compare !== 'off' ? s.compare : null);
  return sp;
}

export interface ViewContextValue extends ViewState {
  /** Resolved accounts: sidebar selection, else URL selection, else the first account. Empty while accounts are loading. */
  effectiveAccountIds: number[];
  /** XamPulse accounts matched from the sidebar selection alone (empty when it matches none). */
  sidebarAccountIds: number[];
  /** False until the XamPulse account list has loaded or failed. */
  accountsSettled: boolean;
  from: string;
  to: string;
  fromMs: number;
  toMs: number;
  scope: XpScope;
  update: (patch: Partial<ViewState>) => void;
  refresh: () => void;
  /** How many times the user pressed refresh: tells a refresh apart from the window moving on each minute. */
  refreshes: number;
  /** Builds an in-app link that keeps the context (everything except q, unless given). */
  link: (path: string, extra?: Partial<ViewState>) => string;
}

const Ctx = createContext<ViewContextValue | null>(null);

/** "now" snapped to the minute so query keys stay stable between renders. */
const snap = (ms: number): number => Math.floor(ms / 60_000) * 60_000;

export const ViewContextProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [sp, setSp] = useSearchParams();
  const location = useLocation();
  const state = useMemo(() => parseViewState(sp), [sp]);
  const accounts = useXpAccounts();
  const sidebar = useOptionalAccounts();
  const sidebarAccounts = sidebar?.accounts;
  const selectedAccountIds = sidebar?.selectedAccountIds;
  const queryClient = useQueryClient();
  const [anchor, setAnchor] = useState<number>(() => snap(Date.now()));
  const [refreshes, setRefreshes] = useState(0);

  useEffect(() => {
    if (state.absFrom) return undefined;
    const id = window.setInterval(() => setAnchor(snap(Date.now())), 60_000);
    return () => window.clearInterval(id);
  }, [state.absFrom]);

  // An in-page navigation (utils/inPageNavigation): the app layout keys each page by its location, so without it every
  // range, search or view change remounted the whole XamPulse page (and the Logs page fell back to Explorer).
  const update = useCallback((patch: Partial<ViewState>) => {
    setSp((prev) => serializeViewState(patch, prev), { replace: true, state: inPageState(location) });
    if ('range' in patch) setAnchor(snap(Date.now()));
  }, [setSp, location]);

  const refresh = useCallback(() => {
    setAnchor(Date.now());
    setRefreshes((n) => n + 1);
    void queryClient.invalidateQueries({ queryKey: ['xp'] });
  }, [queryClient]);

  // The sidebar account selection wins (XamPulse has no account picker of its own). Sidebar ids are AWS account ids,
  // so match on the cloud_account id (dbId) when present, since one AWS id can be connected more than once.
  const sidebarAccountIds = useMemo(() => {
    const xp = accounts.data ?? [];
    if (!xp.length || !selectedAccountIds?.length || !sidebarAccounts) return [];
    const picked = selectedAccountIds
      .map((id) => sidebarAccounts.find((a) => a.id === id))
      .filter((a): a is NonNullable<typeof a> => !!a);
    return xp
      .filter((x) => picked.some((a) => (a.dbId != null ? a.dbId === x.cloudAccountId
        : a.id === (x.provider === 'AZURE' ? x.azureSubscriptionId : x.awsAccountId))))
      .map((x) => x.cloudAccountId);
  }, [accounts.data, selectedAccountIds, sidebarAccounts]);

  const effectiveAccountIds = useMemo(() => {
    if (sidebarAccountIds.length) return sidebarAccountIds;
    if (state.accountIds.length) return state.accountIds;
    const first = accounts.data?.[0];
    return first ? [first.cloudAccountId] : [];
  }, [sidebarAccountIds, state.accountIds, accounts.data]);

  const accountsSettled = accounts.data !== undefined || accounts.isError;
  const value = useMemo<ViewContextValue>(() => {
    const toMs = state.absTo ? Date.parse(state.absTo) : anchor;
    const fromMs = state.absFrom ? Date.parse(state.absFrom) : toMs - rangeMs(state.range ?? DEFAULT_RANGE);
    const from = new Date(fromMs).toISOString();
    const to = new Date(toMs).toISOString();
    const scope: XpScope = { accountIds: effectiveAccountIds, from, to, ...(state.region ? { regions: [state.region] } : {}) };
    const link = (path: string, extra?: Partial<ViewState>): string => {
      const [pathname, own] = path.split('?');
      const merged = serializeViewState({}, sp);
      merged.delete('q');
      // A resource page's own account stays on that page; a resource link sets its own. `accountId` is dropped too:
      // links made before the rename carried XamPulse's id there, which the sidebar reads as an AWS account id.
      merged.delete(XP_ACCOUNT_PARAM);
      merged.delete('accountId');
      // Parameters already on the target (for example q and range from an evidence link) win over the current context.
      new URLSearchParams(own ?? '').forEach((v, k) => { merged.set(k, v); });
      if (new URLSearchParams(own ?? '').has('range')) { merged.delete('from'); merged.delete('to'); }
      const result = extra ? serializeViewState(extra, merged) : merged;
      const qs = result.toString();
      return qs ? `${pathname}?${qs}` : pathname;
    };
    return { ...state, effectiveAccountIds, sidebarAccountIds, accountsSettled, from, to, fromMs, toMs, scope, update, refresh, refreshes, link };
  }, [state, anchor, effectiveAccountIds, sidebarAccountIds, accountsSettled, update, refresh, refreshes, sp]);

  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
};

export function useViewContext(): ViewContextValue {
  const v = useContext(Ctx);
  if (!v) throw new Error('useViewContext must be used inside ViewContextProvider');
  return v;
}
