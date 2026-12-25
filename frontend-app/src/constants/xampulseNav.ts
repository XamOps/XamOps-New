/**
 * The XamPulse sidebar area: XamPulse and SRE in one place, in four groups (Observe, Respond, Reliability, Configure).
 *
 * Labels and grouping only. Every link goes to a page that already exists, by its existing route, and each item is
 * shown under the same access check that gated its old sidebar entry: XamPulse tabs need the xampulse module and the
 * tab's xp-* key, SRE incidents need the sre module and sre-dashboard, Agent Observability needs what its CloudOps
 * entry needs. No new access keys.
 */
import { XAMPULSE_TABS, type XamPulseNavGroup, type XamPulseTab, type XamPulseTabDef } from './xampulseTabs';

/** The area's label in the sidebar. Kept as the product name; the groups say what each part is for. */
export const XAMPULSE_AREA_LABEL = 'XamPulse';

export const XAMPULSE_NAV_GROUPS: { id: XamPulseNavGroup; label: string }[] = [
  { id: 'observe', label: 'Observe' },
  { id: 'respond', label: 'Respond' },
  { id: 'reliability', label: 'Reliability' },
  { id: 'configure', label: 'Configure' },
];

/** The SRE incident list (also matched by /sre/incidents/:id). */
export const SRE_INCIDENTS_PATH = '/sre';
export const AGENT_OBSERVABILITY_PATH = '/aiops/agent-observability';
const ALERTS_PATH = '/xampulse/alerts';

const groupLabel = (id: XamPulseNavGroup): string => XAMPULSE_NAV_GROUPS.find((g) => g.id === id)?.label ?? id;
const crumb = (group: XamPulseNavGroup, label: string): string => `${groupLabel(group)} \u203a ${label}`;

export const RESPOND_INCIDENTS_TITLE = crumb('respond', 'Incidents');

/** Alerts sub-views listed under Configure, each opening the Alerts tab on that view. */
const ALERT_VIEWS: { view: 'rules' | 'silences' | 'channels'; label: string; icon: string }[] = [
  { view: 'rules', label: 'Alert rules', icon: 'fas fa-bell' },
  { view: 'silences', label: 'Silences', icon: 'fas fa-bell-slash' },
  { view: 'channels', label: 'Channels', icon: 'fas fa-paper-plane' },
];

/** Observe, in the order of the mockup. */
const OBSERVE_ORDER: XamPulseTab[] = ['overview', 'apm', 'hosts', 'containers', 'logs', 'metrics', 'infrastructure'];

/** The access checks the sidebar already has. */
export interface XamPulseNavAccess {
  isModuleAllowed: (moduleKey: string) => boolean;
  isTabAllowed: (tabKey: string) => boolean;
  /** Whether CloudOps > AIOps > Agent Observability is listed for this user (AIOps visible and Kytte admits them). */
  agentObservability: boolean;
}

export interface XamPulseNavItem {
  id: string;
  label: string;
  icon: string;
  href: string;
  tooltip?: string;
  isActive: (pathname: string, search: string) => boolean;
}

export interface XamPulseNavGroupView {
  id: XamPulseNavGroup;
  label: string;
  items: XamPulseNavItem[];
}

const tabDef = (id: XamPulseTab): XamPulseTabDef => XAMPULSE_TABS.find((t) => t.id === id)!;
const viewOf = (search: string): string | null => new URLSearchParams(search).get('view');

/** Same condition as the old SRE > Incidents entry. Also decides whether Alerts > Incidents hands over to SRE. */
export const canOpenSreIncidents = (access: Pick<XamPulseNavAccess, 'isModuleAllowed' | 'isTabAllowed'>): boolean =>
  access.isModuleAllowed('sre') && access.isTabAllowed('sre-dashboard');

const tabItem = (t: XamPulseTabDef): XamPulseNavItem => ({
  id: t.id,
  label: t.navLabel ?? t.label,
  icon: t.icon,
  href: `/xampulse/${t.id}`,
  isActive: (pathname) => pathname.startsWith(`/xampulse/${t.id}`),
});

/** The groups and items this user can see. A group with no allowed item is left out; so is the whole area. */
export function visibleXamPulseNav(access: XamPulseNavAccess): XamPulseNavGroupView[] {
  const xampulse = access.isModuleAllowed('xampulse');
  const tabAllowed = (t: XamPulseTabDef): boolean => xampulse && access.isTabAllowed(t.accessKey);
  const alertsAllowed = tabAllowed(tabDef('alerts'));
  const sre = canOpenSreIncidents(access);
  const items: Record<XamPulseNavGroup, XamPulseNavItem[]> = { observe: [], respond: [], reliability: [], configure: [] };

  OBSERVE_ORDER.map(tabDef).filter(tabAllowed).forEach((t) => items.observe.push(tabItem(t)));

  // One incident list: SRE's. A user who can open Alerts but not SRE keeps the Alerts incident list they had.
  if (sre) {
    items.respond.push({
      id: 'incidents', label: 'Incidents', icon: 'fas fa-search', href: SRE_INCIDENTS_PATH,
      tooltip: "Incidents with XamAI's investigation of each one",
      isActive: (pathname) => pathname === SRE_INCIDENTS_PATH || pathname.startsWith('/sre/incidents'),
    });
  } else if (alertsAllowed) {
    items.respond.push({
      id: 'incidents', label: 'Incidents', icon: 'fas fa-search', href: `${ALERTS_PATH}?view=incidents`,
      isActive: (pathname, search) => pathname.startsWith(ALERTS_PATH) && (viewOf(search) ?? 'incidents') === 'incidents',
    });
  }

  if (tabAllowed(tabDef('insights'))) items.reliability.push(tabItem(tabDef('insights')));

  if (alertsAllowed) {
    ALERT_VIEWS.forEach((v) => items.configure.push({
      id: `alerts-${v.view}`, label: v.label, icon: v.icon, href: `${ALERTS_PATH}?view=${v.view}`,
      isActive: (pathname, search) => pathname.startsWith(ALERTS_PATH) && viewOf(search) === v.view,
    }));
  }
  if (tabAllowed(tabDef('setup'))) items.configure.push(tabItem(tabDef('setup')));

  // Only inside an area the user already has: Agent Observability's own entry stays under CloudOps.
  const hasArea = Object.values(items).some((list) => list.length > 0);
  if (hasArea && access.agentObservability) {
    items.reliability.push({
      id: 'agent-observability', label: 'Agent Observability', icon: 'fas fa-satellite-dish', href: AGENT_OBSERVABILITY_PATH,
      tooltip: "Xammer's agent traces, issues and detectors from Kytte (CloudOps > AIOps)",
      isActive: (pathname) => pathname.startsWith(AGENT_OBSERVABILITY_PATH),
    });
  }

  return XAMPULSE_NAV_GROUPS
    .map((g) => ({ ...g, items: items[g.id] }))
    .filter((g) => g.items.length > 0);
}

/**
 * Page title for a page in the area, as "Group › Page", or null when the page is not one (or is a resource page,
 * such as a host or an incident, which is titled by the resource itself).
 */
export function xamPulseNavTitle(pathname: string, search: string): string | null {
  if (pathname === SRE_INCIDENTS_PATH || pathname === `${SRE_INCIDENTS_PATH}/`) return RESPOND_INCIDENTS_TITLE;
  const match = /^\/xampulse\/([^/]+)\/?$/.exec(pathname);
  if (!match) return null;
  if (match[1] === 'alerts') {
    const view = ALERT_VIEWS.find((v) => v.view === viewOf(search));
    return view ? crumb('configure', view.label) : RESPOND_INCIDENTS_TITLE;
  }
  const t = XAMPULSE_TABS.find((x) => x.id === match[1]);
  return t?.group ? crumb(t.group, t.navLabel ?? t.label) : null;
}
