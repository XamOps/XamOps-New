import { xpGet, xpPost, xpRequest } from './xampulseApi';
import type { XpChangeToken } from '../types/xampulse';

/** Change awareness: the tokens CI/CD pipelines use to send deploys (admin only). */
export const xampulseChangesApi = {
  tokens: (accountId: number) => xpGet<XpChangeToken[]>('/change-tokens', { accountId }),
  /** The response carries the raw token once; it is never returned again. */
  createToken: (input: { accountId: number; name: string }) => xpPost<XpChangeToken>('/change-tokens', input),
  revokeToken: (id: number) => xpRequest<Record<string, never>>('DELETE', `/change-tokens/${id}`),
};
