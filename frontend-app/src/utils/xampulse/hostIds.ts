import type { XpAccountRef } from '../../types/xampulse';

/**
 * Host ids as the server writes them (HostIds.java): an EC2 instance id (`i-…`), or `az-<vmId>` for an Azure VM, the
 * vmId being the lower-case GUID Azure gives the VM.
 */
export const AZURE_HOST_RE = /^az-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export const isAzureHost = (hostId: string): boolean => AZURE_HOST_RE.test(hostId);

/** An Azure connection. Older servers send no provider: those accounts are AWS ones. */
export const isAzureAccount = (a: Pick<XpAccountRef, 'provider'> | undefined): boolean => a?.provider === 'AZURE';
