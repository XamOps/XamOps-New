/**
 * Page-aware setup for the XamAI drawer: which suggestions to offer and what context chip to show for the page the
 * user is on. Suggestions are limited to questions XamAI's tools can answer with real data (spend, anomalies, waste,
 * XamPulse logs and hosts, playbooks), so a click never ends in "I can't see that".
 */

export interface Suggestion {
  title: string;
  description: string;
}

export type PageArea = 'overview' | 'cost' | 'waste' | 'xampulse' | 'sre' | 'autospotting';

export interface PageInfo {
  area: PageArea;
  /** Shown in the context chip and sent with the question, e.g. "Autospotting > e2e-as-asg-sf". Null: no chip. */
  context: string | null;
  suggestions: Suggestion[];
}

const SUGGESTIONS: Record<PageArea, Suggestion[]> = {
  overview: [
    { title: 'Why did my cost go up this week?', description: 'Find the services and days behind the change' },
    { title: 'What did each account spend last month?', description: 'Totals for every account you can open' },
    { title: 'Which servers logged errors in the last hour?', description: 'Error lines from hosts XamPulse monitors' },
    { title: 'Find idle resources', description: 'Unused disks, addresses and stopped instances' },
    { title: 'Are there any cost anomalies?', description: 'Unusual daily spend in the last 30 days' },
  ],
  cost: [
    { title: 'Show my top 5 cost drivers', description: 'The services that cost the most this month' },
    { title: 'Compare this month with last month', description: 'Month to date, forecast and last month' },
    { title: 'Why did my cost go up this week?', description: 'Find the services and days behind the change' },
    { title: 'Find idle resources', description: 'Resources you pay for but do not use' },
    { title: 'How do I reduce compute spend?', description: 'Steps from the XamOps playbooks' },
  ],
  waste: [
    { title: 'Find idle resources', description: 'Unused disks, addresses and stopped instances' },
    { title: 'Which idle resource costs the most?', description: 'Rank waste by monthly cost' },
    { title: 'How much could I save by removing waste?', description: 'Total monthly saving across findings' },
    { title: 'How do I clean up unattached disks safely?', description: 'Checks to run before you delete' },
    { title: 'When should I rightsize instead of delete?', description: 'Guidance from the rightsizing playbook' },
  ],
  xampulse: [
    { title: 'What is going wrong on my servers?', description: 'Recurring error patterns across hosts' },
    { title: 'Show errors from the last hour', description: 'Warning and error lines, newest first' },
    { title: 'Which hosts are reporting to XamPulse?', description: 'Hosts and their instance ids' },
    { title: 'Find disk space warnings', description: 'Log lines about full or filling disks' },
    { title: 'What caused the last Host down alert?', description: 'Logs before the host stopped reporting' },
  ],
  sre: [
    { title: 'How do I fix disk storage pressure?', description: 'Steps from the disk-full runbook' },
    { title: 'Show errors around the latest incident', description: 'Log lines from the affected host' },
    { title: 'What does the runbook say about high CPU?', description: 'Checks and fixes for CPU saturation' },
    { title: 'Which hosts logged errors today?', description: 'Hosts with warning or error lines' },
    { title: 'Why would a host stop reporting?', description: 'Causes from the host-unreachable runbook' },
  ],
  autospotting: [
    { title: 'What did this account spend on compute?', description: 'This month so far and last month' },
    { title: 'Did compute spend spike recently?', description: 'Unusual daily spend in the last 30 days' },
    { title: 'Find stopped or idle instances', description: 'Instances you pay for but do not use' },
    { title: 'How do I rightsize compute?', description: 'Guidance from the rightsizing playbook' },
    { title: 'Which hosts logged errors in the last hour?', description: 'Error lines from hosts XamPulse monitors' },
  ],
};

const AREA_LABEL: Record<PageArea, string> = {
  overview: 'Overview',
  cost: 'Cost',
  waste: 'Waste',
  xampulse: 'XamPulse',
  sre: 'SRE',
  autospotting: 'Autospotting',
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
  { test: /^\/sre(?:\/incidents\/([^/]+))?/, area: 'sre', detail: (m) => (m[1] ? `Incident ${m[1]}` : undefined) },
  { test: /^\/xampulse(?:\/(hosts)\/([^/]+)|\/([a-z-]+))?/, area: 'xampulse', detail: (m) => m[2] ?? titleCase(m[3]) },
  { test: /^\/(gcp-|azure-)?alerts/, area: 'xampulse', detail: () => 'Alerts' },
  { test: /^\/(gcp-|azure-)?(waste|rightsizing|ebs-rightsizing|disk-rightsizing)/, area: 'waste' },
  { test: /^\/(azure-|gcp-)disk-rightsizing/, area: 'waste' },
  { test: /^\/(gcp-|azure-)?(cost|finops)/, area: 'cost' },
  { test: /^\/(unified-|gcp-|azure-)?dashboard/, area: 'overview' },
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
  for (const rule of RULES) {
    const m = pathname.match(rule.test);
    if (!m) continue;
    const detail = rule.detail?.(m);
    const context = detail ? `${AREA_LABEL[rule.area]} > ${safeDecode(detail)}` : AREA_LABEL[rule.area];
    return { area: rule.area, context, suggestions: SUGGESTIONS[rule.area] };
  }
  return { area: 'overview', context: null, suggestions: SUGGESTIONS.overview };
}
