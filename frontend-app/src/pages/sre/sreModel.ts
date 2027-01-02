import { xamPulseHostPath, xamPulsePath } from '../../constants/xampulseTabs';
import { isInProgress, SreIncident, SreInvestigation } from './sreApi';

/** The list's default filter: every incident that still needs someone (sent as one comma-separated state). */
export const ACTIVE_STATES = 'OPEN,ACKED,SNOOZED';

export type ChipTone = 'red' | 'green' | 'amber' | 'grey';

/** One chip per state: red open, amber acknowledged or snoozed (still needs attention), green resolved, grey no data. */
export const stateChip = (state: string | null | undefined): { label: string; tone: ChipTone } => {
  switch ((state || '').toUpperCase()) {
    case 'OPEN': return { label: 'Open', tone: 'red' };
    case 'ACKED': return { label: 'Acknowledged', tone: 'amber' };
    case 'RESOLVED': return { label: 'Resolved', tone: 'green' };
    case 'SNOOZED': return { label: 'Snoozed', tone: 'amber' };
    default: return { label: 'No data', tone: 'grey' };
  }
};

const MINUTE = 60_000;
const HOUR = 60 * MINUTE;
const DAY = 24 * HOUR;

/** A short duration: "under a minute", "12m", "3h 5m", "2d 4h". */
export const formatDuration = (ms: number): string => {
  const v = Math.max(0, ms);
  if (v < MINUTE) return 'under a minute';
  if (v < HOUR) return `${Math.floor(v / MINUTE)}m`;
  if (v < DAY) {
    const m = Math.floor((v % HOUR) / MINUTE);
    return `${Math.floor(v / HOUR)}h${m ? ` ${m}m` : ''}`;
  }
  const h = Math.floor((v % DAY) / HOUR);
  return `${Math.floor(v / DAY)}d${h ? ` ${h}h` : ''}`;
};

/** How long an incident has been open, or how long it took to close. */
export const ageText = (incident: Pick<SreIncident, 'state' | 'openedAt' | 'resolvedAt'>, nowMs: number): string => {
  const opened = Date.parse(incident.openedAt);
  if (incident.state === 'RESOLVED') {
    const resolved = incident.resolvedAt ? Date.parse(incident.resolvedAt) : NaN;
    if (Number.isNaN(resolved) || Number.isNaN(opened)) return 'resolved';
    return `closed in ${formatDuration(resolved - opened)}`;
  }
  if (Number.isNaN(opened)) return 'open';
  return `open ${formatDuration(nowMs - opened)}`;
};

/** The investigation's status in words, with the time it applies to. */
export const investigationStatus = (inv: SreInvestigation | null | undefined, resolved: boolean): { label: string; at: string | null } => {
  if (!inv && resolved) return { label: 'Not investigated', at: null };
  if (!inv || inv.status === 'PENDING') return { label: 'Queued', at: null };
  if (inv.status === 'RUNNING') return { label: 'Running', at: inv.startedAt ?? null };
  if (inv.status === 'DONE') return { label: inv.probableCause ? 'Done' : 'Inconclusive', at: inv.finishedAt ?? null };
  if (inv.status === 'FAILED') return { label: 'Failed', at: inv.finishedAt ?? null };
  return { label: 'Skipped', at: inv.finishedAt ?? null };
};

export const hasCause = (inv: SreInvestigation | null | undefined): boolean => !!inv && inv.status === 'DONE' && !!inv.probableCause;

/** One plain sentence saying what a person should do next, from the incident's real state. */
export const nextStep = (incident: Pick<SreIncident, 'state'>, inv: SreInvestigation | null | undefined): string => {
  if (incident.state === 'RESOLVED') return 'Nothing to do. This incident is resolved.';
  if (incident.state === 'OPEN' || incident.state === 'SNOOZED') {
    return 'Acknowledge this incident so others know someone is on it, then follow How to fix below.';
  }
  if (isInProgress(inv)) return "Start with the standard steps in How to fix. XamAI is reading this incident's metrics, logs and history.";
  if (hasCause(inv)) return 'Follow How to fix below, then check that it worked. XamPulse resolves the incident once it has stayed clear for 15 minutes.';
  return 'XamAI did not find a cause. Follow the standard steps in How to fix, check the signals, or use Investigate again.';
};

export type StepStatus = 'done' | 'current' | 'todo' | 'unavailable';
export interface ProgressStep { id: string; label: string; status: StepStatus }

/** Signal → Alert → Incident → Root cause → Fix → Postmortem. Fix is done once its knowledge entry is approved; Postmortem has no data. */
export const progressSteps = (
  incident: Pick<SreIncident, 'state'>, inv: SreInvestigation | null | undefined, knowledge?: { status: string } | null,
): ProgressStep[] => {
  const resolved = incident.state === 'RESOLVED';
  const handled = incident.state === 'ACKED' || resolved;
  let rootCause: StepStatus = 'todo';
  if (hasCause(inv)) rootCause = 'done';
  else if (!resolved && isInProgress(inv)) rootCause = 'current';
  return [
    { id: 'signal', label: 'Signal', status: 'done' },
    { id: 'alert', label: 'Alert', status: 'done' },
    { id: 'incident', label: 'Incident', status: handled ? 'done' : 'current' },
    { id: 'rootCause', label: 'Root cause', status: rootCause },
    { id: 'fix', label: 'Fix', status: knowledge?.status === 'APPROVED' ? 'done' : knowledge?.status === 'DRAFT' ? 'current' : 'unavailable' },
    { id: 'postmortem', label: 'Postmortem', status: 'unavailable' },
  ];
};

export interface TimelineEntry { ts: string; kind: string; text: string }
/**
 * What EC2 said about the incident's silent hosts: the CONTEXT events XamPulse records when a host-down incident
 * opens ("EC2 status for web-1 (i-…): …" or "EC2 status could not be read for …"), the latest per host, newest first.
 */
export const ec2StatusLines = (entries: TimelineEntry[] | null | undefined, max = 3): string[] => {
  const latest = new Map<string, string>();
  for (const e of entries ?? []) {
    if (e.kind !== 'CONTEXT' || !e.text?.startsWith('EC2 status')) continue;
    const host = e.text.split(': ')[0].replace(/^EC2 status (could not be read )?for /, '');
    latest.delete(host);
    latest.set(host, e.text);
  }
  return [...latest.values()].reverse().slice(0, max);
};
export type TimelineRow =
  | { type: 'event'; entry: TimelineEntry }
  | { type: 'folded'; kind: string; headline: string; count: number; firstTs: string; lastTs: string; entries: TimelineEntry[] };

const FOLDABLE = new Set(['FIRING', 'RECOVERED']);
const headlineOf = (text: string): string => (text || '').split(': ')[0];

/** A standalone number: not part of an id such as i-056a5467 or a name such as web-1. */
const NUMBER = /(?<![\w.-])-?\d+(?:\.\d+)?(?![\w.])/g;

/** The headline with every standalone number replaced, so "Load averaged 5.1" and "Load averaged 4.0" group. */
const shapeOf = (headline: string): string => headline.replace(NUMBER, '#');

const fmtNum = (n: number): string => (Number.isInteger(n) ? String(n) : String(Math.round(n * 100) / 100));

/**
 * One headline for a group whose entries differ only in their numbers: a number that never changes is kept,
 * one that changes is shown as its range ("Load averaged 3.2–5.7 over 10 minutes on 2 CPU cores").
 */
export const mergedHeadline = (headlines: string[]): string => {
  const first = headlines[0] ?? '';
  const slots: number[][] = [];
  for (const h of headlines) {
    (h.match(NUMBER) ?? []).forEach((v, i) => (slots[i] ??= []).push(Number(v)));
  }
  let i = 0;
  return first.replace(NUMBER, (v) => {
    const vals = slots[i++] ?? [];
    const lo = Math.min(...vals);
    const hi = Math.max(...vals);
    return vals.length === 0 || lo === hi ? v : `${fmtNum(lo)}–${fmtNum(hi)}`;
  });
};

/**
 * Folds repeated alert events into one row. Only FIRING and RECOVERED fold, grouped by kind and the text before
 * the first ": " (the rule and host) with its numbers ignored, so the same alert with a new value joins its group;
 * any other event (state changes, comments) is its own row and splits groups.
 */
export const foldTimeline = (entries: TimelineEntry[] | null | undefined): TimelineRow[] => {
  type Group = { kind: string; headline: string; entries: TimelineEntry[] };
  const out: (TimelineRow | Group)[] = [];
  let segment = new Map<string, Group>();
  for (const entry of entries ?? []) {
    if (!FOLDABLE.has(entry.kind)) {
      out.push({ type: 'event', entry });
      segment = new Map();
      continue;
    }
    const headline = headlineOf(entry.text);
    const key = `${entry.kind}\u0000${shapeOf(headline)}`;
    const group = segment.get(key);
    if (group) {
      group.entries.push(entry);
    } else {
      const g: Group = { kind: entry.kind, headline, entries: [entry] };
      segment.set(key, g);
      out.push(g);
    }
  }
  return out.map((r): TimelineRow => {
    if ('type' in r) return r;
    if (r.entries.length === 1) return { type: 'event', entry: r.entries[0] };
    return {
      type: 'folded', kind: r.kind, headline: mergedHeadline(r.entries.map((e) => headlineOf(e.text))), count: r.entries.length,
      firstTs: r.entries[0].ts, lastTs: r.entries[r.entries.length - 1].ts, entries: r.entries,
    };
  });
};

const clock = (d: Date): string => d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });

/** "Host down is firing on web-1, 5 times between 08:16 and 12:08" (dates added when the days differ). */
export const foldedLabel = (row: Extract<TimelineRow, { type: 'folded' }>): string => {
  const a = new Date(row.firstTs);
  const b = new Date(row.lastTs);
  const sameDay = a.toDateString() === b.toDateString();
  const first = sameDay ? clock(a) : `${a.toLocaleDateString()} ${clock(a)}`;
  const last = sameDay ? clock(b) : `${b.toLocaleDateString()} ${clock(b)}`;
  return `${row.headline}, ${row.count} times between ${first} and ${last}`;
};

/** The bullet lines of the report's "Evidence:" section, stopping at the next "Heading words:" line. */
export const parseEvidence = (report: string | null | undefined): string[] => {
  if (!report) return [];
  const lines = report.split(/\r?\n/);
  const start = lines.findIndex((l) => /^\s*\**\s*evidence\s*\**\s*:/i.test(l));
  if (start < 0) return [];
  const out: string[] = [];
  for (const raw of lines.slice(start + 1)) {
    const l = raw.trim();
    if (/^\**[A-Z][A-Za-z]*( [A-Za-z]+)*\**\s*:/.test(l)) break;
    const m = /^[-*•]\s+(.*)$/.exec(l);
    if (m && m[1].trim()) out.push(m[1].trim());
  }
  return out;
};

/** The bullet lines of the report's "Suggested remediation:" section (text only), stopping at the next "Heading:" line. */
export const parseRemediation = (report: string | null | undefined): string[] => {
  if (!report) return [];
  const lines = report.split(/\r?\n/);
  const start = lines.findIndex((l) => /^\s*\**\s*suggested remediation\s*\**\s*:/i.test(l));
  if (start < 0) return [];
  const out: string[] = [];
  for (const raw of lines.slice(start + 1)) {
    const l = raw.trim();
    if (/^\**[A-Z][A-Za-z]*( [A-Za-z]+)*\**\s*:/.test(l)) break;
    const m = /^[-*•]\s+(.*)$/.exec(l);
    if (m && m[1].trim()) out.push(m[1].trim());
  }
  return out;
};

const escapeRegExp = (text: string): string => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
/** The bullet lines under the report's "Heading:" line, stopping at the next "Heading words:" line (as parseEvidence). */
export const reportSection = (report: string | null | undefined, heading: string): string[] => {
  if (!report) return [];
  const lines = report.split(/\r?\n/);
  const head = new RegExp(`^\\s*\\**\\s*${escapeRegExp(heading.trim()).replace(/ +/g, '\\s+')}\\s*\\**\\s*:`, 'i');
  const start = lines.findIndex((l) => head.test(l));
  if (start < 0) return [];
  const out: string[] = [];
  for (const raw of lines.slice(start + 1)) {
    const l = raw.trim();
    if (/^\**[A-Z][A-Za-z]*( [A-Za-z]+)*\**\s*:/.test(l)) break;
    const m = /^[-*•]\s+(.*)$/.exec(l);
    if (m && m[1].trim()) out.push(m[1].trim());
  }
  return out;
};
const HEADING = /^\**[A-Z][A-Za-z]*( [A-Za-z]+)*\**\s*:/;
/**
 * The text on a one-line report heading ("Summary: …"), with any plain lines that follow it up to the next heading,
 * bullet or blank line. Null when the report has no such heading or it is empty.
 */
export const reportLine = (report: string | null | undefined, heading: string): string | null => {
  if (!report) return null;
  const lines = report.split(/\r?\n/);
  const head = new RegExp(`^\\s*\\**\\s*${escapeRegExp(heading.trim()).replace(/ +/g, '\\s+')}\\s*\\**\\s*:\\s*\\**\\s*(.*)$`, 'i');
  const start = lines.findIndex((l) => head.test(l));
  if (start < 0) return null;
  const parts = [(head.exec(lines[start])?.[1] ?? '').replace(/\*+/g, '').trim()];
  for (const raw of lines.slice(start + 1)) {
    const l = raw.trim();
    if (!l || HEADING.test(l) || /^([-*•]|\d+[.)])\s+/.test(l)) break;
    parts.push(l);
  }
  const text = parts.filter(Boolean).join(' ').trim();
  return text || null;
};
/** The bullet or numbered lines under a report heading ("- x", "* x", "1. x"), up to the next heading. */
export const reportSteps = (report: string | null | undefined, heading: string): string[] => {
  if (!report) return [];
  const lines = report.split(/\r?\n/);
  const head = new RegExp(`^\\s*\\**\\s*${escapeRegExp(heading.trim()).replace(/ +/g, '\\s+')}\\s*\\**\\s*:`, 'i');
  const start = lines.findIndex((l) => head.test(l));
  if (start < 0) return [];
  const out: string[] = [];
  for (const raw of lines.slice(start + 1)) {
    const l = raw.trim();
    if (HEADING.test(l)) break;
    const m = /^(?:[-*•]|\d+[.)])\s+(.*)$/.exec(l);
    if (m && m[1].trim()) out.push(m[1].trim());
  }
  return out;
};
/** XamAI's fix steps: the "Fix steps:" section, or an older report's "Suggested remediation:" bullets. */
export const fixSteps = (report: string | null | undefined): string[] => {
  const steps = reportSteps(report, 'Fix steps');
  return steps.length > 0 ? steps : parseRemediation(report);
};
/** XamOps' standard guidance for one kind of incident, from the detail response's `playbook`. */
export interface SrePlaybook { key: string; title: string; meaning: string; causes: string[]; steps: string[]; verify: string[] }
/** The steps a person can take now, from a security report's "Contain now:" section. XamAI never runs them. */
export const containNowSteps = (report: string | null | undefined): string[] => reportSection(report, 'Contain now');
/** The Evidence lines XamAI wrote from CloudTrail (each starts "CloudTrail"). */
export const citedCloudTrailEvents = (report: string | null | undefined): string[] =>
  parseEvidence(report).filter((l) => /^cloudtrail\b/i.test(l));
/** Whether the incident was opened by a security finding. */
export const isSecurityIncident = (incident: Pick<SreIncident, 'origin'> | null | undefined): boolean =>
  (incident?.origin || '').toUpperCase() === 'SECURITY';
const MAX_WINDOW_MS = 7 * DAY;

/** The time range to chart: 30 minutes before it opened to 15 minutes after it closed (or now), at most 7 days. */
export const incidentWindow = (
  incident: Pick<SreIncident, 'state' | 'openedAt' | 'resolvedAt'>, nowMs: number,
): { from: string; to: string; fromMs: number; toMs: number } => {
  const opened = Date.parse(incident.openedAt);
  const resolved = incident.state === 'RESOLVED' && incident.resolvedAt ? Date.parse(incident.resolvedAt) : NaN;
  const end = Number.isNaN(resolved) ? nowMs : Math.min(resolved + 15 * MINUTE, nowMs);
  const toMs = Math.ceil(end / MINUTE) * MINUTE;
  let fromMs = Math.floor(((Number.isNaN(opened) ? nowMs : opened) - 30 * MINUTE) / MINUTE) * MINUTE;
  if (toMs - fromMs > MAX_WINDOW_MS) fromMs = toMs - MAX_WINDOW_MS;
  return { from: new Date(fromMs).toISOString(), to: new Date(toMs).toISOString(), fromMs, toMs };
};

/** Links to XamPulse Logs (filtered to the host) and the host page, both for the incident window. */
export const signalLinks = (instanceId: string, accountId: number, win: { from: string; to: string }): { logs: string; host: string } => ({
  logs: xamPulsePath('logs', `?${new URLSearchParams({ q: `instance:${instanceId}`, from: win.from, to: win.to })}`),
  host: xamPulseHostPath(instanceId, accountId, `?${new URLSearchParams({ from: win.from, to: win.to })}`),
});
