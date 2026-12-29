import { xpGet, xpRequest } from './xampulseApi';
import type { XpHostSecurity, XpHostSecurityAllowList } from '../types/xampulse';

/** Built-in host security rules of one account: rules, observe period, allow-lists and coverage. */
export const xampulseHostSecurityApi = {
  get: (accountId: number) => xpGet<XpHostSecurity>(`/accounts/${accountId}/host-security`),
  /** Replaces both lists (admin only); returns the stored, normalised entries. */
  saveAllowList: (accountId: number, body: XpHostSecurityAllowList) =>
    xpRequest<XpHostSecurityAllowList>('PUT', `/accounts/${accountId}/host-security/allowlist`, { body }),
};
