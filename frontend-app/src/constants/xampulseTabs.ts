/**
 * XamPulse (Observability 1.0) tab catalog: single source of truth for the page router, sidebar and command palette.
 * `accessKey` is the xp-* key checked with isXamTabAllowed.
 */
export type XamPulseTab = 'overview' | 'infrastructure' | 'hosts' | 'containers' | 'apm' | 'logs' | 'metrics' | 'alerts' | 'insights' | 'setup';

/** The sidebar group a tab is listed under (constants/xampulseNav.ts). Display only: ids, routes and access keys stay. */
export type XamPulseNavGroup = 'observe' | 'respond' | 'reliability' | 'configure';

export interface XamPulseTabDef {
  id: XamPulseTab;
  label: string;
  icon: string;
  accessKey: string;
  blurb: string;
  /** Sidebar group. Alerts has none: its sub-views are listed one by one under Respond and Configure. */
  group?: XamPulseNavGroup;
  /** Label in the sidebar and page title when it differs from `label`. */
  navLabel?: string;
}

export const XAMPULSE_TABS: XamPulseTabDef[] = [
  { id: 'overview', label: 'Overview', icon: 'fas fa-heart-pulse', accessKey: 'xp-overview', blurb: 'Fleet health at a glance', group: 'observe' },
  // Same access key as Hosts: it shows the same estate, adding what has no agent yet.
  { id: 'infrastructure', label: 'Infrastructure', icon: 'fas fa-sitemap', accessKey: 'xp-hosts', blurb: 'Every AWS resource, monitored or not, and coverage', group: 'observe' },
  { id: 'hosts', label: 'Hosts', icon: 'fas fa-server', accessKey: 'xp-hosts', blurb: 'Every EC2 instance, with Host 360', group: 'observe' },
  { id: 'containers', label: 'Containers', icon: 'fas fa-cubes', accessKey: 'xp-containers', blurb: 'Docker containers across hosts', group: 'observe' },
  // Same access key as Logs: traces carry application data (URLs, queries, errors) as log lines do.
  { id: 'apm', label: 'APM', icon: 'fas fa-route', accessKey: 'xp-logs', blurb: 'Services, endpoints and traces across them', group: 'observe', navLabel: 'Services' },
  { id: 'logs', label: 'Logs', icon: 'fas fa-stream', accessKey: 'xp-logs', blurb: 'Search, live tail and patterns', group: 'observe' },
  { id: 'metrics', label: 'Metrics', icon: 'fas fa-chart-line', accessKey: 'xp-metrics', blurb: 'Explore CPU, memory, disk, network', group: 'observe' },
  { id: 'alerts', label: 'Alerts', icon: 'fas fa-bell', accessKey: 'xp-alerts', blurb: 'Incidents, rules, silences and channels' },
  { id: 'insights', label: 'Insights', icon: 'fas fa-lightbulb', accessKey: 'xp-insights', blurb: 'Evidence-backed findings and forecasts', group: 'reliability' },
  { id: 'setup', label: 'Setup & Storage', icon: 'fas fa-plug', accessKey: 'xp-setup', blurb: 'Connect AWS, retention, trust', group: 'configure', navLabel: 'Setup' },
];

export const VALID_XAMPULSE_TABS = new Set<string>(XAMPULSE_TABS.map((t) => t.id));
export const XAMPULSE_BASE_PATH = '/xampulse';
export const xamPulsePath = (tab: XamPulseTab, search = ''): string => `${XAMPULSE_BASE_PATH}/${tab}${search}`;

/**
 * URL parameter of a resource link's XamPulse account (the cloud_account id). Not `accountId`: the app-wide account
 * context (contexts/AccountContext) reads that one as the sidebar's AWS account and would switch the sidebar to it.
 */
export const XP_ACCOUNT_PARAM = 'xpAccount';

/** The account a resource link asks for: xpAccount, else `accountId` from links made before the rename (bookmarks). */
export function requestedXpAccount(search: string): number {
  const params = new URLSearchParams(search);
  return Number(params.get(XP_ACCOUNT_PARAM) ?? params.get('accountId'));
}

function resourceSearch(accountId: number, search = ''): string {
  const params = new URLSearchParams(search.replace(/^\?/, ''));
  params.delete('accountId');
  params.set(XP_ACCOUNT_PARAM, String(accountId));
  return `?${params.toString()}`;
}

/** Resource links always include the authorized cloud-account identity to disambiguate duplicate AWS ids. */
export const xamPulseHostPath = (instanceId: string, accountId: number, search = ''): string =>
  `${XAMPULSE_BASE_PATH}/hosts/${encodeURIComponent(instanceId)}${resourceSearch(accountId, search)}`;

/** A trace in the APM tab, opened around a known time (a log line, a list row) so it is found fast. */
export const xamPulseTracePath = (traceId: string, accountId: number, at?: string): string => {
  const p = new URLSearchParams({ trace: traceId, traceAccount: String(accountId) });
  if (at) p.set('at', at);
  return `${XAMPULSE_BASE_PATH}/apm?${p.toString()}`;
};

/** The APM tab narrowed to some hosts: their services, and calls to and from other hosts drawn as those hosts. */
export const xamPulseApmHostsPath = (instanceIds: readonly string[]): string =>
  `${XAMPULSE_BASE_PATH}/apm?${new URLSearchParams({ hosts: instanceIds.join(',') }).toString()}`;

/** A service's page in the APM tab. */
export const xamPulseServicePath = (service: string, accountId: number, host?: string): string => {
  const p = new URLSearchParams({ service, serviceAccount: String(accountId) });
  if (host) p.set('host', host);
  return `${XAMPULSE_BASE_PATH}/apm?${p.toString()}`;
};

/** Path of a container's own page, by name on one host so it survives redeploys. */
export const xamPulseContainerPath = (instanceId: string, name: string, accountId: number, search = ''): string =>
  `${XAMPULSE_BASE_PATH}/containers/${encodeURIComponent(instanceId)}/${encodeURIComponent(name)}${resourceSearch(accountId, search)}`;
