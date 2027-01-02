/**
 * Page-aware setup for the XamAI drawer: which suggestions to offer and what context chip to show for the page the
 * user is on. Suggestions are limited to questions XamAI's tools can answer with real data, so a click never ends in
 * "I can't see that". Pages XamAI cannot read yet say so instead of offering questions about them.
 */

export interface Suggestion {
  title: string;
  description: string;
}

export type PageArea =
  | 'overview' | 'cost' | 'waste' | 'xampulse' | 'sre' | 'autospotting'
  | 'security' | 'reservations' | 'inventory' | 'kubernetes' | 'compliance' | 'tickets';

export interface PageInfo {
  area: PageArea;
  /** Shown in the context chip and sent with the question, e.g. "Autospotting > e2e-as-asg-sf". Null: no chip. */
  context: string | null;
  suggestions: Suggestion[];
  /** Set on tabs XamAI cannot read yet, e.g. "DBOps"; the drawer says so above the suggestions. */
  unsupported?: string;
}

const SUGGESTIONS: Record<PageArea, Suggestion[]> = {
  overview: [
    { title: 'Why is my cost up this month?', description: 'Services and anomalies behind the change' },
    { title: 'What did each account spend last month?', description: 'Totals for every account you can open' },
    { title: 'Which servers logged errors in the last hour?', description: 'Error lines from hosts XamPulse monitors' },
    { title: 'Find idle resources', description: 'Unused disks, addresses and stopped instances' },
    { title: 'Are there any cost anomalies?', description: 'Services spending above their usual level' },
  ],
  cost: [
    { title: 'Show my top 5 cost drivers', description: 'The services that cost the most this month' },
    { title: 'Compare this month with last month', description: 'Month to date, forecast and last month' },
    { title: 'Why is my cost up this month?', description: 'Services and anomalies behind the change' },
    { title: 'Find idle resources', description: 'Resources you pay for but do not use' },
    { title: 'How do I reduce compute spend?', description: 'Steps from the XamOps playbooks' },
  ],
  waste: [
    { title: 'Find idle resources', description: 'Unused disks, addresses and stopped instances' },
    { title: 'Which idle resource costs the most?', description: 'Rank waste by monthly cost' },
    { title: 'How much could I save by removing waste?', description: 'Total monthly saving across all findings' },
    { title: 'How do I clean up unattached disks safely?', description: 'Checks to run before you delete' },
    { title: 'When should I rightsize instead of delete?', description: 'Guidance from the rightsizing playbook' },
  ],
  xampulse: [
    { title: 'What is going wrong on my servers?', description: 'Recurring error patterns across hosts' },
    { title: 'Show errors from the last hour', description: 'Warning and error lines, newest first' },
    { title: 'Which hosts are reporting to XamPulse?', description: 'Hosts and their instance ids' },
    { title: 'Find disk space warnings', description: 'Log lines about full or filling disks' },
    { title: 'Which incidents are still open?', description: 'Open incidents with severity and hosts' },
  ],
  sre: [
    { title: 'Which incidents are still open?', description: 'Open incidents with severity and probable cause' },
    { title: 'Show errors around the latest incident', description: 'Log lines from the affected host' },
    { title: 'How do I fix disk storage pressure?', description: 'Steps from the disk-full runbook' },
    { title: 'What does the runbook say about high CPU?', description: 'Checks and fixes for CPU saturation' },
    { title: 'Why would a host stop reporting?', description: 'Causes from the host-unreachable runbook' },
  ],
  autospotting: [
    { title: 'How are my Spot groups doing?', description: 'Groups, their state and savings' },
    { title: 'What did this account spend on compute?', description: 'This month so far and last month' },
    { title: 'Did compute spend rise above normal?', description: 'Cost anomalies for this account' },
    { title: 'Find stopped or idle instances', description: 'Instances you pay for but do not use' },
    { title: 'How do I rightsize compute?', description: 'Guidance from the rightsizing playbook' },
  ],
  security: [
    { title: 'What are my most serious security findings?', description: 'Findings by severity, worst first' },
    { title: 'Which findings should I fix first?', description: 'Severity and what each one exposes' },
    { title: 'Are any resources open to the internet?', description: 'Findings about public access' },
    { title: 'How does my compliance look?', description: 'The ComplianceOps report for this account' },
    { title: 'Explain my top finding', description: 'What it means and how to fix it' },
  ],
  reservations: [
    { title: 'How well are my reservations used?', description: 'Use and coverage of reservations and plans' },
    { title: 'Should I buy more reservations?', description: 'Recommendations with their savings' },
    { title: 'Which reservations expire soon?', description: 'End dates of what you have' },
    { title: 'Show my top 5 cost drivers', description: 'The services that cost the most this month' },
    { title: 'Find idle resources', description: 'Resources you pay for but do not use' },
  ],
  inventory: [
    { title: 'What resources do I have?', description: 'Counts by type and region' },
    { title: 'Which instances can I rightsize?', description: 'Rightsizing recommendations' },
    { title: 'Find idle resources', description: 'Unused disks, addresses and stopped instances' },
    { title: 'Which servers logged errors in the last hour?', description: 'Error lines from hosts XamPulse monitors' },
    { title: 'Show my top 5 cost drivers', description: 'The services that cost the most this month' },
  ],
  kubernetes: [
    { title: 'Which Kubernetes clusters do I have?', description: 'Clusters with version and node counts' },
    { title: 'How do I reduce Kubernetes cost?', description: 'Steps from the XamOps playbooks' },
    { title: 'Show my top 5 cost drivers', description: 'The services that cost the most this month' },
    { title: 'Which incidents are still open?', description: 'Open incidents with severity and hosts' },
    { title: 'Find idle resources', description: 'Resources you pay for but do not use' },
  ],
  compliance: [
    { title: 'How does my compliance look?', description: 'The ComplianceOps report for this account' },
    { title: 'Which controls are failing?', description: 'Failed checks, worst first' },
    { title: 'What are my most serious security findings?', description: 'Findings by severity, worst first' },
    { title: 'How do I fix my top failing control?', description: 'What it checks and how to pass it' },
    { title: 'Are any resources open to the internet?', description: 'Findings about public access' },
  ],
  tickets: [
    { title: 'Which of my tickets are still open?', description: 'Open tickets, newest first' },
    { title: 'Summarise my recent tickets', description: 'Subject, status and severity' },
    { title: 'Which incidents are still open?', description: 'Open incidents with severity and hosts' },
    { title: 'Why is my cost up this month?', description: 'Services and anomalies behind the change' },
    { title: 'Find idle resources', description: 'Resources you pay for but do not use' },
  ],
};

const AREA_LABEL: Record<PageArea, string> = {
  overview: 'Overview',
  cost: 'Cost',
  waste: 'Waste',
  xampulse: 'XamPulse',
  sre: 'SRE',
  autospotting: 'Autospotting',
  security: 'Security',
  reservations: 'Reservations',
  inventory: 'CloudList',
  kubernetes: 'CloudK8s',
  compliance: 'Compliance',
  tickets: 'Tickets',
};

interface Rule {
  test: RegExp;
  area: PageArea;
  /** Sub-section label from the path match (e.g. the group id), if any. */
  detail?: (m: RegExpMatchArray) => string | undefined;
}

const RULES: Rule[] = [
  { test: /^\/(gcp-|azure-)?autospotting(?:\/groups\/([^/]+))?/, area: 'autospotting', detail: (m) => m[2] },
  { test: /^\/(spot-automation|asg-detail|asg-config)/, area: 'autospotting' },
  { test: /^\/sre(?:\/incidents\/(\d+))?/, area: 'sre', detail: (m) => (m[1] ? `Incident ${m[1]}` : undefined) },
  { test: /^\/xampulse(?:\/(hosts)\/([^/]+)|\/([a-z-]+))?/, area: 'xampulse', detail: (m) => m[2] ?? titleCase(m[3]) },
  { test: /^\/(gcp-|azure-)?alerts/, area: 'xampulse', detail: () => 'Alerts' },
  { test: /^\/(gcp-|azure-)?(waste|rightsizing|ebs-rightsizing|disk-rightsizing)/, area: 'waste' },
  { test: /^\/(azure-|gcp-)disk-rightsizing/, area: 'waste' },
  { test: /^\/(gcp-|azure-)?(cost|finops)/, area: 'cost' },
  { test: /^\/(gcp-|azure-)?security/, area: 'security' },
  { test: /^\/(gcp-|azure-)?reservations?/, area: 'reservations' },
  { test: /^\/(gcp-|azure-)?cloudlist/, area: 'inventory' },
  { test: /^\/(gcp-|azure-)?cloudk8s/, area: 'kubernetes' },
  { test: /^\/complianceops/, area: 'compliance' },
  { test: /^\/tickets/, area: 'tickets' },
  { test: /^\/(unified-|gcp-|azure-)?dashboard/, area: 'overview' },
];

/** Tabs XamAI has no tools for yet. The drawer names the tab instead of offering questions about it. */
const UNSUPPORTED: { test: RegExp; name: string }[] = [
  { test: /^\/(gcp-|azure-)?dataops/, name: 'DBOps' },
  { test: /^\/aiops\/agent-observability/, name: 'Agent Observability' },
];

function titleCase(s?: string): string | undefined {
  if (!s) return undefined;
  return s.charAt(0).toUpperCase() + s.slice(1).replace(/-/g, ' ');
}

function safeDecode(s: string): string {
  try {
    return decodeURIComponent(s);
  } catch {
    return s;
  }
}

/** The drawer setup for a path. Unknown pages get the overview suggestions and no chip. */
export function pageInfo(pathname: string): PageInfo {
  for (const u of UNSUPPORTED) {
    if (u.test.test(pathname)) {
      return { area: 'overview', context: null, suggestions: SUGGESTIONS.overview, unsupported: u.name };
    }
  }
  for (const rule of RULES) {
    const m = pathname.match(rule.test);
    if (!m) continue;
    const detail = rule.detail?.(m);
    const context = detail ? `${AREA_LABEL[rule.area]} > ${safeDecode(detail)}` : AREA_LABEL[rule.area];
    return { area: rule.area, context, suggestions: SUGGESTIONS[rule.area] };
  }
  return { area: 'overview', context: null, suggestions: SUGGESTIONS.overview };
}
