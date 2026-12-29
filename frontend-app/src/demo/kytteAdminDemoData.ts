import type { Capabilities, CustomerDetail, KytteCustomer, Overview } from '../api/kytteAdminApi';

/**
 * BillOps admin > AIOps Admin > Customers in demo mode. Invented customers only; the demo BillOps login is a
 * real ROLE_BILLOPS_ADMIN user, so none of these reads may reach the backend, and every write is refused.
 */
const caps: Capabilities = {
  createKey: true, revokeKey: true, createGroup: false, assignKeyToGroup: false, inviteMember: false,
  waitingOn: {
    createGroup: 'POST /v2/groups',
    assignKeyToGroup: 'POST /v2/agent-keys with group_id (or PUT /v2/groups/{id}/keys)',
    inviteMember: 'POST /v2/groups/{id}/members (or a user invite endpoint)',
  },
};

const ago = (h: number) => new Date(Date.now() - h * 3600_000).toISOString();

const CUSTOMERS: KytteCustomer[] = [
  { id: 1, name: 'Acme Retail', awsAccountId: '318204771930', contactEmail: 'platform@acme.example', plan: 'GROWTH', status: 'ACTIVE', agentLimit: 10, activeKeys: 3, groupState: 'LINKED', kytteGroupId: 'demo-group-acme', lastUsedAt: ago(2), createdAt: ago(24 * 40), onboarding: { customer: true, group: true, key: true, sending: true } },
  { id: 2, name: 'Globex Health', awsAccountId: '209981345067', contactEmail: null, plan: 'STARTER', status: 'TRIAL', agentLimit: 3, activeKeys: 1, groupState: 'NOT_CREATED', kytteGroupId: null, lastUsedAt: null, createdAt: ago(30), onboarding: { customer: true, group: false, key: true, sending: false } },
  { id: 3, name: 'Northwind Logistics', awsAccountId: null, contactEmail: 'ai-team@northwind.example', plan: 'ENTERPRISE', status: 'TRIAL', agentLimit: 50, activeKeys: 0, groupState: 'NOT_CREATED', kytteGroupId: null, lastUsedAt: null, createdAt: ago(3), onboarding: { customer: true, group: false, key: false, sending: false } },
];

export const demoKytteAdminOverview = (): Overview => ({
  kytteConfigured: true, kytteError: null, ingestUrl: 'https://connect.kytte.ai', capabilities: caps,
  customers: CUSTOMERS, unlinkedKeys: [],
});

export const demoKytteAdminCustomer = (id: number): CustomerDetail | null => {
  const c = CUSTOMERS.find(x => x.id === id);
  if (!c) return null;
  const agent = `${c.name.toLowerCase().replace(/[^a-z0-9]+/g, '-')}-agent`;
  return {
    ...c,
    kytteError: null,
    capabilities: caps,
    keys: Array.from({ length: c.activeKeys }, (_, i) => ({
      id: c.id * 10 + i, name: `agent-${i + 1}`, prefix: 'kyt_a_demo', agentName: `${agent}-${i + 1}`,
      createdAt: ago(24 * (10 + i)), revokedAt: null, lastUsedAt: c.lastUsedAt, inKytte: true,
    })),
    setup: {
      ingestUrl: 'https://connect.kytte.ai', agentName: agent, install: 'pip install aigie==0.14.4',
      env: `KYTTE_URL=https://connect.kytte.ai\nKYTTE_TOKEN=<agent key shown once when it was created>\nKYTTE_AGENT_NAME=${agent}`,
      python: 'import os\nfrom aigie import Aigie\n\nclient = Aigie(\n    kytte_url=os.environ["KYTTE_URL"],\n    kytte_token=os.environ["KYTTE_TOKEN"],\n    agent_name=os.environ.get("KYTTE_AGENT_NAME"),\n)\nawait client.initialize()',
    },
  };
};
